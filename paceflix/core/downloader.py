"""Sparse-file progressive chunk downloader with MP4 moov bootstrap and chapter probing."""

from __future__ import annotations

import hashlib
import json
import os
import re
import shutil
import struct
import subprocess
import threading
import time
from collections import deque
from pathlib import Path
from typing import Any, Callable

import requests

from .config import CHUNK_SIZE, USER_AGENT


class StreamError(RuntimeError):
    """User-friendly streaming/download error."""


def safe_cache_stem(episode_key: str) -> str:
    slug = re.sub(r"[^a-zA-Z0-9._-]+", "_", episode_key).strip("_")
    digest = hashlib.sha1(episode_key.encode("utf-8")).hexdigest()[:8]
    return f"{slug[:60]}_{digest}"


def parse_mp4_moov_range(head_bytes: bytes, total_size: int) -> list[tuple[int, int]]:
    """Inspect initial MP4 bytes and return byte ranges [start, end] needed for moov."""
    if len(head_bytes) < 16 or total_size <= 0:
        return []
    # Check for MP4 'ftyp' box near the start
    first_type = head_bytes[4:8]
    if first_type not in (b"ftyp", b"free", b"moov", b"mdat", b"wide", b"skip"):
        return []

    off = 0
    while off + 8 <= len(head_bytes):
        size32, box_type = struct.unpack(">I4s", head_bytes[off : off + 8])
        hdr_len = 8
        if size32 == 1:
            if off + 16 > len(head_bytes):
                break
            box_size = struct.unpack(">Q", head_bytes[off + 8 : off + 16])[0]
            hdr_len = 16
        elif size32 == 0:
            box_size = total_size - off
        else:
            box_size = size32

        if box_size < hdr_len:
            break
        box_end = off + box_size
        if box_type == b"moov":
            end = min(total_size - 1, box_end - 1)
            return [(off, end)]
        if box_type == b"mdat" and box_end < total_size:
            # In standard non-faststart MP4s, moov lives immediately after mdat
            return [(box_end, total_size - 1)]
        off = box_end
        if off >= total_size:
            break
    return []


def merge_intervals(intervals: list[list[int]]) -> list[list[int]]:
    if not intervals:
        return []
    ordered = sorted((int(a), int(b)) for a, b in intervals)
    merged = [[ordered[0][0], ordered[0][1]]]
    for start, end in ordered[1:]:
        if start <= merged[-1][1] + 1:
            if end > merged[-1][1]:
                merged[-1][1] = end
        else:
            merged.append([start, end])
    return merged


def interval_contains(intervals: list[list[int]], idx: int) -> bool:
    for a, b in intervals:
        if a <= idx <= b:
            return True
        if a > idx:
            return False
    return False


def _extract_error_message(resp: requests.Response, provider: str) -> str:
    if resp.status_code == 429:
        if provider == "pixeldrain":
            return (
                "Pixeldrain bandwidth/rate limit reached (429). "
                "Try 720p/480p, switch to Muhn Pace if available, or add a Pixeldrain API key in Settings."
            )
        return "The server rate-limited this download (HTTP 429). Please try again shortly."
    if resp.status_code == 403:
        if provider == "pixeldrain":
            try:
                body = resp.json()
                val = body.get("value") or ""
                msg = body.get("message") or ""
                if "rate_limited" in val or "captcha" in val or "limit" in msg.lower():
                    return (
                        "Pixeldrain free bandwidth limit reached. "
                        "Try a lower resolution, Muhn Pace, or add a Pixeldrain API key in Settings."
                    )
                if msg:
                    return f"Pixeldrain rejected the download: {msg}"
            except Exception:
                pass
        return "Access denied (HTTP 403). The host may have blocked or expired this link."
    if resp.status_code == 404:
        return "Episode file was not found (HTTP 404). Try refreshing the catalog."
    return f"Download failed with HTTP {resp.status_code}."


def _fd_pwrite(fd: int, data: bytes, offset: int) -> None:
    if hasattr(os, "pwrite"):
        os.pwrite(fd, data, offset)
        return
    os.lseek(fd, offset, os.SEEK_SET)
    view = memoryview(data)
    written = 0
    while written < len(view):
        n = os.write(fd, view[written:])
        if n <= 0:
            raise OSError("Short write to sparse file")
        written += n


def _fd_pread(fd: int, length: int, offset: int) -> bytes:
    if hasattr(os, "pread"):
        return os.pread(fd, length, offset)
    os.lseek(fd, offset, os.SEEK_SET)
    chunks: list[bytes] = []
    remaining = length
    while remaining > 0:
        b = os.read(fd, remaining)
        if not b:
            break
        chunks.append(b)
        remaining -= len(b)
    return b"".join(chunks)


def probe_media_info(file_path: Path) -> tuple[float, list[dict[str, Any]]]:
    """Use ffprobe on the local sparse file (with moov ready) to extract duration & chapters."""
    ffprobe = shutil.which("ffprobe")
    if not ffprobe or not file_path.exists():
        return 0.0, []
    try:
        kwargs: dict[str, Any] = {"capture_output": True, "text": True, "timeout": 10}
        if os.name == "nt":
            kwargs["creationflags"] = getattr(subprocess, "CREATE_NO_WINDOW", 0x08000000)
        proc = subprocess.run(
            [
                ffprobe,
                "-v",
                "error",
                "-print_format",
                "json",
                "-show_format",
                "-show_chapters",
                str(file_path),
            ],
            **kwargs,
        )
        if proc.returncode != 0 or not proc.stdout.strip():
            return 0.0, []
        data = json.loads(proc.stdout)
        duration = float((data.get("format") or {}).get("duration") or 0.0)
        chapters: list[dict[str, Any]] = []
        for ch in (data.get("chapters") or []):
            tags = ch.get("tags") or {}
            title = str(tags.get("title") or "").strip()
            start = float(ch.get("start_time") or 0.0)
            end = float(ch.get("end_time") or start)
            chapters.append({"title": title, "start": start, "end": end})
        return duration, chapters
    except Exception:
        return 0.0, []


class EpisodeStream:
    """Manages a single episode's sparse file, chunk map, and background/priority downloads."""

    def __init__(
        self,
        episode_key: str,
        title: str,
        arc_slug: str,
        source: str,
        source_info: dict[str, Any],
        cache_dir: Path,
        chunk_size: int = CHUNK_SIZE,
        prefetch_workers: int = 2,
        on_update: Callable[[str], None] | None = None,
        on_ready_meta: Callable[[str, int, float, list[dict[str, Any]]], None] | None = None,
    ) -> None:
        self.episode_key = episode_key
        self.title = title
        self.arc_slug = arc_slug
        self.source = source
        self.provider = source_info.get("provider") or "direct"
        self.url = source_info["file_url"]
        self.fallback_url = source_info.get("fallback_url") or ""
        self.headers = dict(source_info.get("headers") or {"User-Agent": USER_AGENT})
        self.auth = source_info.get("auth")
        self.remote_filename = source_info.get("file_name") or f"{title}.mp4"
        self.mime_type = "video/mp4"
        if self.remote_filename.lower().endswith(".mkv"):
            self.mime_type = "video/x-matroska"
        elif self.remote_filename.lower().endswith(".webm"):
            self.mime_type = "video/webm"

        self.cache_dir = Path(cache_dir)
        self.cache_dir.mkdir(parents=True, exist_ok=True)
        self.chunk_size = chunk_size
        self.prefetch_workers = max(1, min(4, int(prefetch_workers)))
        self._on_update = on_update
        self._on_ready_meta = on_ready_meta

        stem = safe_cache_stem(episode_key)
        ext = Path(self.remote_filename).suffix.lower()
        if ext not in (".mp4", ".mkv", ".webm", ".mov"):
            ext = ".mp4"
        self.ext = ext
        self.part_path = self.cache_dir / f"{stem}{ext}.part"
        self.final_path = self.cache_dir / f"{stem}{ext}"
        self.state_path = self.cache_dir / f"{stem}.chunks.json"

        self._lock = threading.RLock()
        self._cond = threading.Condition(self._lock)
        self._fd: int | None = None
        self._in_flight: set[int] = set()
        self._priority_queue: deque[int] = deque()
        self._workers: list[threading.Thread] = []
        self._started = False
        self._bootstrapped = False
        self._cancelled = False
        self._closed = False
        self._last_error: str = ""
        self._last_update_emit = 0.0
        self._dirty_chunks = 0

        self.total_size: int = int(source_info.get("file_size") or 0)
        self.num_chunks: int = 0
        self.intervals: list[list[int]] = []
        self.moov_ready: bool = False
        self.complete: bool = False
        self.duration_sec: float = 0.0
        self.chapters: list[dict[str, Any]] = []
        self.cursor_chunk: int = 0
        self.active_readers: int = 0
        self.is_active_playback: bool = False

        # Bandwidth metering (rolling bytes/sec)
        self._bytes_window: deque[tuple[float, int]] = deque()
        self._total_session_bytes: int = 0
        self.speed_bps: float = 0.0

        self._load_existing_state()

    @property
    def active_path(self) -> Path:
        if self.final_path.exists():
            return self.final_path
        return self.part_path

    def _load_existing_state(self) -> None:
        if not self.state_path.exists():
            return
        try:
            data = json.loads(self.state_path.read_text(encoding="utf-8"))
        except Exception:
            return
        target = self.final_path if self.final_path.exists() else self.part_path
        if not target.exists():
            return
        saved_size = int(data.get("total_size") or 0)
        saved_chunk = int(data.get("chunk_size") or self.chunk_size)
        if saved_size <= 0 or saved_chunk != self.chunk_size:
            return
        # Update URL in case a refreshed Google Drive / Pixeldrain link arrived
        self.total_size = saved_size
        self.num_chunks = (self.total_size + self.chunk_size - 1) // self.chunk_size
        self.intervals = merge_intervals(data.get("downloaded") or [])
        self.moov_ready = bool(data.get("moov_ready"))
        self.complete = bool(data.get("complete")) and self._all_chunks_present()
        self.duration_sec = float(data.get("duration_sec") or 0.0)
        self.chapters = list(data.get("chapters") or [])
        if self.complete and self.part_path.exists() and not self.final_path.exists():
            try:
                os.replace(self.part_path, self.final_path)
            except OSError:
                pass
        if self.moov_ready and self.num_chunks > 0:
            self._bootstrapped = True

    def _save_state_locked(self, force: bool = False) -> None:
        if not force and self._dirty_chunks < 2:
            return
        self._dirty_chunks = 0
        payload = {
            "episode_key": self.episode_key,
            "title": self.title,
            "arc_slug": self.arc_slug,
            "source": self.source,
            "url": self.url,
            "filename": self.remote_filename,
            "total_size": self.total_size,
            "chunk_size": self.chunk_size,
            "downloaded": self.intervals,
            "moov_ready": self.moov_ready,
            "complete": self.complete,
            "duration_sec": self.duration_sec,
            "chapters": self.chapters,
            "updated_at": time.time(),
        }
        tmp = self.state_path.with_suffix(".json.tmp")
        try:
            tmp.write_text(json.dumps(payload), encoding="utf-8")
            os.replace(tmp, self.state_path)
        except OSError:
            pass

    def _all_chunks_present(self) -> bool:
        if self.num_chunks <= 0:
            return False
        return self.intervals == [[0, self.num_chunks - 1]]

    def _chunk_bounds(self, chunk_idx: int) -> tuple[int, int]:
        start = chunk_idx * self.chunk_size
        end = min(self.total_size - 1, start + self.chunk_size - 1)
        return start, end

    def _open_fd_locked(self) -> int:
        if self._fd is not None:
            return self._fd
        target = self.final_path if self.final_path.exists() else self.part_path
        flags = os.O_RDWR | os.O_CREAT | getattr(os, "O_BINARY", 0)
        fd = os.open(str(target), flags, 0o644)
        if self.total_size > 0 and target == self.part_path:
            cur_size = os.fstat(fd).st_size
            if cur_size != self.total_size:
                os.ftruncate(fd, self.total_size)
        self._fd = fd
        return fd

    def _close_fd_locked(self) -> None:
        if self._fd is not None:
            try:
                os.close(self._fd)
            except OSError:
                pass
            self._fd = None

    def _record_bytes_locked(self, count: int) -> None:
        now = time.monotonic()
        self._total_session_bytes += count
        self._bytes_window.append((now, count))
        cutoff = now - 3.0
        while self._bytes_window and self._bytes_window[0][0] < cutoff:
            self._bytes_window.popleft()
        span = max(0.5, now - self._bytes_window[0][0]) if self._bytes_window else 1.0
        self.speed_bps = sum(n for _, n in self._bytes_window) / span

    def _emit_update(self, force: bool = False) -> None:
        if not self._on_update:
            return
        now = time.monotonic()
        if not force and (now - self._last_update_emit) < 0.25:
            return
        self._last_update_emit = now
        try:
            self._on_update(self.episode_key)
        except Exception:
            pass

    def _fetch_range(self, start: int, end: int) -> tuple[bytes, int, str]:
        """Download byte range [start, end] inclusive. Returns (data, total_size, content_type)."""
        urls = [self.url]
        if self.fallback_url and self.fallback_url != self.url:
            urls.append(self.fallback_url)

        last_exc: Exception | None = None
        for attempt_url in urls:
            for retry in range(2):
                if self._cancelled:
                    raise StreamError("Download cancelled.")
                req_headers = dict(self.headers)
                req_headers["Range"] = f"bytes={start}-{end}"
                try:
                    with requests.get(
                        attempt_url,
                        headers=req_headers,
                        auth=self.auth,
                        stream=True,
                        timeout=(15.0, 40.0),
                        allow_redirects=True,
                    ) as resp:
                        if resp.status_code not in (200, 206):
                            msg = _extract_error_message(resp, self.provider)
                            # Retry transient 5xx once
                            if resp.status_code >= 500 and retry == 0:
                                time.sleep(0.8)
                                continue
                            raise StreamError(msg)

                        ctype = (resp.headers.get("Content-Type") or "").lower()
                        if "text/html" in ctype:
                            if self.provider == "gdrive":
                                raise StreamError(
                                    "Google Drive returned a warning/quota page instead of video. "
                                    "The file may have hit Google Drive's temporary download quota."
                                )
                            raise StreamError(
                                "The server returned an HTML page instead of video data."
                            )

                        total = self.total_size
                        cr = resp.headers.get("Content-Range") or ""
                        m_cr = re.match(r"bytes\s+\d+-\d+/(\d+)", cr)
                        if m_cr:
                            total = int(m_cr.group(1))
                        elif resp.status_code == 200:
                            cl = resp.headers.get("Content-Length")
                            if cl and cl.isdigit():
                                total = int(cl)

                        # Support server ignoring Range (200 OK): slice requested bytes carefully
                        expected_len = end - start + 1
                        buf = bytearray()
                        if resp.status_code == 200 and start > 0:
                            skipped = 0
                            for block in resp.iter_content(chunk_size=131072):
                                if self._cancelled:
                                    raise StreamError("Download cancelled.")
                                if not block:
                                    continue
                                if skipped + len(block) <= start:
                                    skipped += len(block)
                                    continue
                                slice_start = max(0, start - skipped)
                                skipped += len(block)
                                take = block[slice_start:]
                                need = expected_len - len(buf)
                                buf.extend(take[:need])
                                with self._lock:
                                    self._record_bytes_locked(len(take[:need]))
                                if len(buf) >= expected_len:
                                    break
                        else:
                            for block in resp.iter_content(chunk_size=131072):
                                if self._cancelled:
                                    raise StreamError("Download cancelled.")
                                if not block:
                                    continue
                                need = expected_len - len(buf)
                                if need <= 0:
                                    break
                                piece = block[:need]
                                buf.extend(piece)
                                with self._lock:
                                    self._record_bytes_locked(len(piece))
                                if len(buf) >= expected_len:
                                    break

                        if not buf:
                            raise StreamError("Received empty response from server.")
                        # Use the working fallback URL going forward
                        self.url = attempt_url
                        return bytes(buf), total, ctype
                except StreamError:
                    raise
                except requests.RequestException as exc:
                    last_exc = exc
                    if retry == 0:
                        time.sleep(0.5)
                        continue
        raise StreamError(f"Network error while streaming episode: {last_exc}")

    def _write_chunk(self, chunk_idx: int, data: bytes) -> None:
        offset = chunk_idx * self.chunk_size
        with self._cond:
            if self._closed or self._cancelled:
                return
            fd = self._open_fd_locked()
            _fd_pwrite(fd, data, offset)
            self.intervals.append([chunk_idx, chunk_idx])
            self.intervals = merge_intervals(self.intervals)
            self._dirty_chunks += 1
            if self._all_chunks_present():
                self.complete = True
                if self.part_path.exists() and not self.final_path.exists():
                    # Windows requires closing the handle before renaming .part -> final
                    if os.name == "nt" and self._fd is not None:
                        try:
                            os.close(self._fd)
                        except OSError:
                            pass
                        self._fd = None
                    try:
                        os.replace(self.part_path, self.final_path)
                    except OSError:
                        pass
                self._save_state_locked(force=True)
            else:
                self._save_state_locked(force=False)
            self._cond.notify_all()
        self._emit_update(force=self.complete)

    def _download_chunk_sync(self, chunk_idx: int) -> None:
        with self._cond:
            if interval_contains(self.intervals, chunk_idx) or self._cancelled:
                return
            if chunk_idx in self._in_flight:
                # Wait for the worker already fetching this chunk
                while (
                    chunk_idx in self._in_flight
                    and not interval_contains(self.intervals, chunk_idx)
                    and not self._cancelled
                    and not self._last_error
                ):
                    self._cond.wait(timeout=0.5)
                return
            self._in_flight.add(chunk_idx)

        try:
            start, end = self._chunk_bounds(chunk_idx)
            data, total, ctype = self._fetch_range(start, end)
            if ctype and "video/" in ctype:
                self.mime_type = ctype.split(";")[0].strip()
            if total > 0 and self.total_size == 0:
                with self._lock:
                    self.total_size = total
                    self.num_chunks = (total + self.chunk_size - 1) // self.chunk_size
            self._write_chunk(chunk_idx, data)
        except Exception as exc:
            with self._cond:
                self._last_error = str(exc)
                self._cond.notify_all()
            self._emit_update(force=True)
            raise
        finally:
            with self._cond:
                self._in_flight.discard(chunk_idx)
                self._cond.notify_all()

    def bootstrap(self) -> None:
        """Ensure total_size, head chunk, and MP4 moov atom chunks are ready for playback."""
        with self._lock:
            self._cancelled = False
            self._last_error = ""
            if self.complete and self.final_path.exists():
                self.moov_ready = True
                self._bootstrapped = True
                self._ensure_probed_meta()
                return
            if self._bootstrapped and self.moov_ready and self.active_path.exists():
                self.start_workers()
                return

        # Probe head bytes (64 KiB) to determine total file size & MP4 atom layout
        probe_end = min(65535, self.total_size - 1) if self.total_size > 0 else 65535
        head_bytes, detected_total, ctype = self._fetch_range(0, probe_end)
        if ctype and "video/" in ctype:
            self.mime_type = ctype.split(";")[0].strip()
        if detected_total <= 0:
            raise StreamError("Could not determine episode file size from the server.")

        with self._lock:
            self.total_size = detected_total
            self.num_chunks = (detected_total + self.chunk_size - 1) // self.chunk_size
            self._open_fd_locked()
            self._save_state_locked(force=True)

        # Download chunk 0 first (opening frames + headers)
        self._download_chunk_sync(0)

        # Determine moov atom chunks and fetch them immediately before starting playback
        moov_ranges = parse_mp4_moov_range(head_bytes, self.total_size)
        moov_chunks: list[int] = []
        for rng_start, rng_end in moov_ranges:
            c_start = max(0, rng_start // self.chunk_size)
            c_end = min(self.num_chunks - 1, rng_end // self.chunk_size)
            # Safety cap: don't synchronously block on huge bogus atom size
            if (c_end - c_start) <= 16:
                moov_chunks.extend(range(c_start, c_end + 1))
            else:
                moov_chunks.extend([c_start, self.num_chunks - 1])

        if not moov_chunks and self.num_chunks > 1:
            # Non-MP4 or unusual atom ordering: grab tail chunk too
            moov_chunks.append(self.num_chunks - 1)

        for idx in sorted(set(moov_chunks)):
            if not self.has_chunk(idx):
                self._download_chunk_sync(idx)

        with self._lock:
            self.moov_ready = True
            self._bootstrapped = True
            self._dirty_chunks = 2
            self._save_state_locked(force=True)

        self._ensure_probed_meta()
        self.start_workers()
        self._emit_update(force=True)

    def _ensure_probed_meta(self) -> None:
        if self.duration_sec > 0 and self.chapters is not None:
            if self._on_ready_meta:
                self._on_ready_meta(
                    self.episode_key, self.total_size, self.duration_sec, self.chapters
                )
            return
        duration, chapters = probe_media_info(self.active_path)
        with self._lock:
            if duration > 0:
                self.duration_sec = duration
            self.chapters = chapters
            self._dirty_chunks = 2
            self._save_state_locked(force=True)
        if self._on_ready_meta:
            self._on_ready_meta(
                self.episode_key, self.total_size, self.duration_sec, self.chapters
            )

    def has_chunk(self, idx: int) -> bool:
        with self._lock:
            return interval_contains(self.intervals, idx)

    def start_workers(self) -> None:
        with self._lock:
            if self.complete or self._cancelled or self._closed:
                return
            alive = [w for w in self._workers if w.is_alive()]
            self._workers = alive
            if len(self._workers) >= self.prefetch_workers:
                return
            needed = self.prefetch_workers - len(self._workers)
            for i in range(needed):
                t = threading.Thread(
                    target=self._worker_loop,
                    name=f"paceflix-dl-{i}",
                    daemon=True,
                )
                self._workers.append(t)
                t.start()
            self._started = True

    def _pick_next_chunk_locked(self) -> int | None:
        if self.complete or self.num_chunks <= 0:
            return None
        # First serve urgent priority chunks needed by the active HTTP player reader
        while self._priority_queue:
            c = self._priority_queue.popleft()
            if 0 <= c < self.num_chunks and not interval_contains(self.intervals, c) and c not in self._in_flight:
                return c

        # Next sequentially prefetch starting from cursor_chunk, then wrap around
        start = max(0, min(self.cursor_chunk, self.num_chunks - 1))
        for offset in range(self.num_chunks):
            c = (start + offset) % self.num_chunks
            if not interval_contains(self.intervals, c) and c not in self._in_flight:
                return c
        return None

    def _worker_loop(self) -> None:
        while True:
            with self._cond:
                if self._cancelled or self._closed or self.complete:
                    return
                if self._last_error and not self._priority_queue:
                    return
                chunk_idx = self._pick_next_chunk_locked()
                if chunk_idx is None:
                    # All remaining chunks are in-flight
                    if not self._in_flight:
                        return
                    self._cond.wait(timeout=0.5)
                    continue
                self._in_flight.add(chunk_idx)

            try:
                start, end = self._chunk_bounds(chunk_idx)
                data, _, _ = self._fetch_range(start, end)
                self._write_chunk(chunk_idx, data)
            except Exception as exc:
                with self._cond:
                    if not self._cancelled:
                        self._last_error = str(exc)
                    self._in_flight.discard(chunk_idx)
                    self._cond.notify_all()
                self._emit_update(force=True)
                return
            finally:
                with self._cond:
                    self._in_flight.discard(chunk_idx)
                    self._cond.notify_all()

    def request_chunks(self, chunk_indices: list[int], update_cursor: bool = True) -> None:
        with self._cond:
            if self._cancelled or self._closed or self.complete:
                return
            if self._last_error:
                # Allow retrying when the player explicitly asks for data again
                self._last_error = ""
            if update_cursor and chunk_indices:
                self.cursor_chunk = max(0, min(chunk_indices[0], self.num_chunks - 1))
            for idx in reversed(chunk_indices):
                if 0 <= idx < self.num_chunks and not interval_contains(self.intervals, idx):
                    if idx not in self._priority_queue:
                        self._priority_queue.appendleft(idx)
            self._cond.notify_all()
        self.start_workers()

    def wait_for_chunk(self, chunk_idx: int, timeout: float = 45.0) -> bool:
        deadline = time.monotonic() + timeout
        with self._cond:
            while True:
                if interval_contains(self.intervals, chunk_idx):
                    return True
                if self._cancelled or self._closed:
                    return False
                if self._last_error and chunk_idx not in self._in_flight and chunk_idx not in self._priority_queue:
                    return False
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    return False
                self._cond.wait(timeout=min(0.4, remaining))

    def read_bytes(self, offset: int, length: int) -> bytes:
        with self._lock:
            if self._closed or self.total_size <= 0:
                return b""
            fd = self._open_fd_locked()
            safe_len = min(length, max(0, self.total_size - offset))
            if safe_len <= 0:
                return b""
            return _fd_pread(fd, safe_len, offset)

    def downloaded_bytes(self) -> int:
        with self._lock:
            if self.total_size <= 0 or self.num_chunks <= 0:
                return 0
            total = 0
            for a, b in self.intervals:
                start = a * self.chunk_size
                end = min(self.total_size, (b + 1) * self.chunk_size)
                if end > start:
                    total += end - start
            return min(self.total_size, total)

    def normalized_ranges(self) -> list[list[float]]:
        with self._lock:
            if self.total_size <= 0 or self.num_chunks <= 0:
                return []
            out: list[list[float]] = []
            for a, b in self.intervals:
                s = (a * self.chunk_size) / self.total_size
                e = min(self.total_size, (b + 1) * self.chunk_size) / self.total_size
                out.append([round(s, 4), round(e, 4)])
            return out

    def snapshot(self) -> dict[str, Any]:
        with self._lock:
            dl = self.downloaded_bytes()
            frac = (dl / self.total_size) if self.total_size > 0 else 0.0
            active_dl = any(w.is_alive() for w in self._workers) and not self.complete
            if self.complete:
                status = "completed"
            elif self._last_error:
                status = "error"
            elif active_dl:
                status = "downloading"
            elif dl > 0:
                status = "paused"
            else:
                status = "queued"
            return {
                "episode_key": self.episode_key,
                "title": self.title,
                "arc_slug": self.arc_slug,
                "source": self.source,
                "provider": self.provider,
                "status": status,
                "error": self._last_error,
                "total_size": self.total_size,
                "downloaded_bytes": dl,
                "progress": round(frac, 4),
                "speed_bps": self.speed_bps if active_dl else 0.0,
                "complete": self.complete,
                "moov_ready": self.moov_ready,
                "ranges": self.normalized_ranges(),
                "is_active_playback": self.is_active_playback,
                "duration_sec": self.duration_sec,
            }

    def pause(self) -> None:
        with self._cond:
            self._cancelled = True
            self._save_state_locked(force=True)
            self._cond.notify_all()
        for w in list(self._workers):
            if w.is_alive() and w is not threading.current_thread():
                w.join(timeout=2.0)
        with self._lock:
            self._workers = []
        self._emit_update(force=True)

    def resume(self) -> None:
        with self._cond:
            self._cancelled = False
            self._last_error = ""
            self._cond.notify_all()
        self.start_workers()
        self._emit_update(force=True)

    def close(self) -> None:
        with self._cond:
            self._cancelled = True
            self._closed = True
            self._save_state_locked(force=True)
            self._cond.notify_all()
        for w in list(self._workers):
            if w.is_alive() and w is not threading.current_thread():
                w.join(timeout=2.0)
        with self._lock:
            self._workers = []
            self._close_fd_locked()

    def delete_files(self) -> int:
        """Close workers/fd and delete cached files from disk. Returns bytes freed."""
        self.close()
        freed = 0
        for p in (self.final_path, self.part_path, self.state_path):
            if p.exists():
                try:
                    # Use st_blocks * 512 for actual sparse disk usage where available
                    st = p.stat()
                    actual = getattr(st, "st_blocks", 0) * 512
                    freed += actual if actual > 0 else st.st_size
                except OSError:
                    pass
                try:
                    p.unlink()
                except OSError:
                    pass
        return freed


class DownloadManager:
    """Tracks live EpisodeStream / TorrentEpisodeStream objects plus disk cache entries."""

    def __init__(
        self,
        cache_dir: Path,
        prefetch_workers: int = 2,
        torrent_upload_limit_kbps: int = 500,
        on_update: Callable[[str], None] | None = None,
        on_ready_meta: Callable[[str, int, float, list[dict[str, Any]]], None] | None = None,
    ) -> None:
        from .torrent import TorrentSessionManager

        self.cache_dir = Path(cache_dir)
        self.cache_dir.mkdir(parents=True, exist_ok=True)
        self.prefetch_workers = prefetch_workers
        self._torrent_session = TorrentSessionManager(upload_limit_kbps=torrent_upload_limit_kbps)
        self._on_update = on_update
        self._on_ready_meta = on_ready_meta
        self._lock = threading.RLock()
        self._streams: dict[str, Any] = {}

    def set_torrent_upload_limit(self, kbps: int) -> None:
        self._torrent_session.set_upload_limit_kbps(kbps)

    def set_cache_dir(self, path: Path) -> None:
        with self._lock:
            self.cache_dir = Path(path)
            self.cache_dir.mkdir(parents=True, exist_ok=True)

    def set_prefetch_workers(self, workers: int) -> None:
        with self._lock:
            self.prefetch_workers = max(1, min(4, int(workers)))
            for s in self._streams.values():
                s.prefetch_workers = self.prefetch_workers

    def get_stream(self, episode_key: str) -> Any | None:
        with self._lock:
            return self._streams.get(episode_key)

    def get_or_create_stream(
        self,
        episode: dict[str, Any],
        source_info: dict[str, Any],
    ) -> EpisodeStream:
        key = episode["episode_key"]
        old_to_close = None
        with self._lock:
            existing = self._streams.get(key)
            if existing and not existing._closed:
                if isinstance(existing, EpisodeStream):
                    # Refresh remote URL & auth in case expired
                    existing.url = source_info["file_url"]
                    existing.fallback_url = source_info.get("fallback_url") or existing.fallback_url
                    existing.auth = source_info.get("auth")
                    existing.headers = dict(source_info.get("headers") or existing.headers)
                    return existing
                old_to_close = self._streams.pop(key, None)
        if old_to_close is not None:
            old_to_close.close()

        with self._lock:
            stream = EpisodeStream(
                episode_key=key,
                title=episode.get("title") or key,
                arc_slug=episode.get("arc_slug") or "",
                source=episode.get("source") or "onepace",
                source_info=source_info,
                cache_dir=self.cache_dir,
                prefetch_workers=self.prefetch_workers,
                on_update=self._on_update,
                on_ready_meta=self._on_ready_meta,
            )
            self._streams[key] = stream
            return stream

    def get_or_create_torrent_stream(self, episode: dict[str, Any]) -> Any:
        from .torrent import TorrentEpisodeStream

        key = episode["episode_key"]
        old_to_close = None
        with self._lock:
            existing = self._streams.get(key)
            if existing and not existing._closed:
                if isinstance(existing, TorrentEpisodeStream):
                    return existing
                old_to_close = self._streams.pop(key, None)
        if old_to_close is not None:
            old_to_close.close()

        with self._lock:
            stream = TorrentEpisodeStream(
                session_mgr=self._torrent_session,
                episode_key=key,
                title=episode.get("title") or key,
                arc_slug=episode.get("arc_slug") or "",
                episode_num=int(episode.get("episode_num") or 1),
                magnet_uri=str(episode.get("magnet_uri") or ""),
                torrent_url=str(episode.get("torrent_url") or ""),
                crc32=str(episode.get("torrent_crc32") or ""),
                cache_dir=self.cache_dir,
                on_update=self._on_update,
                on_ready_meta=self._on_ready_meta,
            )
            self._streams[key] = stream
            return stream

    def mark_active_playback(self, episode_key: str | None) -> None:
        with self._lock:
            for k, s in self._streams.items():
                s.is_active_playback = (k == episode_key)

    def delete_episode(self, episode_key: str) -> int:
        with self._lock:
            stream = self._streams.pop(episode_key, None)
        if stream:
            return stream.delete_files()

        # Also clean up on-disk cache files/torrent folders not currently loaded in memory
        stem = safe_cache_stem(episode_key)
        freed = 0
        for p in self.cache_dir.glob(f"{stem}*"):
            if p.is_file():
                try:
                    st = p.stat()
                    actual = getattr(st, "st_blocks", 0) * 512
                    freed += actual if actual > 0 else st.st_size
                except OSError:
                    pass
                try:
                    p.unlink()
                except OSError:
                    pass
        tdir = self.cache_dir / f"torrent_{stem}"
        if tdir.is_dir():
            from .torrent import _folder_actual_bytes

            freed += _folder_actual_bytes(tdir)
            shutil.rmtree(tdir, ignore_errors=True)
        return freed

    def clear_all_cache(self, keep_keys: set[str] | None = None) -> int:
        keep = keep_keys or set()
        freed = 0
        with self._lock:
            to_drop = [k for k in self._streams if k not in keep]
            streams_to_delete = [self._streams.pop(k) for k in to_drop]
        for s in streams_to_delete:
            freed += s.delete_files()

        keep_stems = {safe_cache_stem(k) for k in keep}
        for p in self.cache_dir.iterdir():
            if p.is_file():
                if any(p.name.startswith(st) for st in keep_stems):
                    continue
                try:
                    st = p.stat()
                    actual = getattr(st, "st_blocks", 0) * 512
                    freed += actual if actual > 0 else st.st_size
                except OSError:
                    pass
                try:
                    p.unlink()
                except OSError:
                    pass
            elif p.is_dir() and p.name.startswith("torrent_"):
                if any(p.name == f"torrent_{st}" for st in keep_stems):
                    continue
                from .torrent import _folder_actual_bytes

                freed += _folder_actual_bytes(p)
                shutil.rmtree(p, ignore_errors=True)
        return freed

    def list_disk_entries(self) -> list[dict[str, Any]]:
        """Return snapshots for all active in-memory streams and saved disk cache entries."""
        entries: dict[str, dict[str, Any]] = {}
        with self._lock:
            for key, s in self._streams.items():
                entries[key] = s.snapshot()

        for state_file in self.cache_dir.glob("*.chunks.json"):
            try:
                data = json.loads(state_file.read_text(encoding="utf-8"))
                key = data.get("episode_key") or ""
                if not key or key in entries:
                    continue
                total = int(data.get("total_size") or 0)
                csize = int(data.get("chunk_size") or CHUNK_SIZE)
                intervals = merge_intervals(data.get("downloaded") or [])
                dl = 0
                ranges: list[list[float]] = []
                if total > 0:
                    for a, b in intervals:
                        s = a * csize
                        e = min(total, (b + 1) * csize)
                        if e > s:
                            dl += e - s
                            ranges.append([round(s / total, 4), round(e / total, 4)])
                complete = bool(data.get("complete"))
                entries[key] = {
                    "episode_key": key,
                    "title": data.get("title") or key,
                    "arc_slug": data.get("arc_slug") or "",
                    "source": data.get("source") or "onepace",
                    "provider": "http",
                    "status": "completed" if complete else "paused",
                    "error": "",
                    "total_size": total,
                    "downloaded_bytes": dl,
                    "progress": round((dl / total) if total > 0 else 0.0, 4),
                    "speed_bps": 0.0,
                    "complete": complete,
                    "moov_ready": bool(data.get("moov_ready")),
                    "ranges": ranges,
                    "is_active_playback": False,
                    "duration_sec": float(data.get("duration_sec") or 0.0),
                }
            except Exception:
                continue

        for state_file in self.cache_dir.glob("*.torrent.json"):
            try:
                data = json.loads(state_file.read_text(encoding="utf-8"))
                key = data.get("episode_key") or ""
                if not key or key in entries:
                    continue
                total = int(data.get("total_size") or 0)
                dl = int(data.get("downloaded_bytes") or 0)
                complete = bool(data.get("complete"))
                entries[key] = {
                    "episode_key": key,
                    "title": data.get("title") or key,
                    "arc_slug": data.get("arc_slug") or "",
                    "source": data.get("source") or "onepace",
                    "provider": "torrent",
                    "status": "completed" if complete else "paused",
                    "error": "",
                    "total_size": total,
                    "downloaded_bytes": dl,
                    "progress": round((dl / total) if total > 0 else 0.0, 4),
                    "speed_bps": 0.0,
                    "peers": 0,
                    "seeds": 0,
                    "complete": complete,
                    "moov_ready": bool(data.get("moov_ready")),
                    "ranges": [[0.0, 1.0]] if complete else [],
                    "is_active_playback": False,
                    "duration_sec": float(data.get("duration_sec") or 0.0),
                }
            except Exception:
                continue

        items = list(entries.values())
        items.sort(key=lambda x: (not x["is_active_playback"], x["status"] != "downloading", x["title"]))
        return items

    def total_disk_usage_bytes(self) -> int:
        total = 0
        if not self.cache_dir.exists():
            return 0
        for p in self.cache_dir.iterdir():
            if p.is_file():
                try:
                    st = p.stat()
                    actual = getattr(st, "st_blocks", 0) * 512
                    total += actual if actual > 0 else st.st_size
                except OSError:
                    pass
            elif p.is_dir() and p.name.startswith("torrent_"):
                from .torrent import _folder_actual_bytes

                total += _folder_actual_bytes(p)
        return total

    def shutdown(self) -> None:
        with self._lock:
            streams = list(self._streams.values())
            self._streams.clear()
        for s in streams:
            s.close()
        self._torrent_session.shutdown()
