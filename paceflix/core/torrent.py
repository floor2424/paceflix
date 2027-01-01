"""Sequential BitTorrent magnet streaming engine backed by libtorrent."""

from __future__ import annotations

import ctypes
import json
import os
import re
import shutil
import sys
import threading
import time
from pathlib import Path
from typing import Any, Callable

import requests

from .config import CHUNK_SIZE, USER_AGENT, xdg_data_dir
from .downloader import StreamError, merge_intervals, probe_media_info, safe_cache_stem

_LT_MODULE: Any = None
_LT_LOAD_ERROR: str = ""
_LT_LOCK = threading.Lock()
VIDEO_EXTS = (".mkv", ".mp4", ".webm", ".mov")


def _vendor_libtorrent_roots() -> list[Path]:
    if not sys.platform.startswith("linux"):
        return []
    candidates = [
        xdg_data_dir() / "vendor" / "libtorrent" / "usr" / "lib64",
        Path.home() / ".local" / "share" / "paceflix" / "vendor" / "libtorrent" / "usr" / "lib64",
    ]
    out: list[Path] = []
    for c in candidates:
        if c not in out:
            out.append(c)
    return out


def load_libtorrent() -> Any:
    """Import system libtorrent, or fall back to vendored Fedora RPM extraction."""
    global _LT_MODULE, _LT_LOAD_ERROR
    with _LT_LOCK:
        if _LT_MODULE is not None:
            return _LT_MODULE
        try:
            import libtorrent as lt  # type: ignore[import-not-found]

            _LT_MODULE = lt
            _LT_LOAD_ERROR = ""
            return lt
        except Exception as sys_exc:
            last_vend_exc: Exception | None = None
            for root in _vendor_libtorrent_roots():
                py_dir = root / f"python{sys.version_info.major}.{sys.version_info.minor}" / "site-packages"
                if root.is_dir() and py_dir.is_dir():
                    try:
                        # Preload dependent shared libs in order so dlopen resolves them without LD_LIBRARY_PATH
                        for pattern in ("libboost_graph.so.*", "libboost_python*.so.*", "libtorrent-rasterbar.so.*.*"):
                            for so_path in sorted(root.glob(pattern)):
                                if so_path.is_file():
                                    ctypes.CDLL(str(so_path), mode=ctypes.RTLD_GLOBAL)
                        sp = str(py_dir)
                        if sp not in sys.path:
                            sys.path.insert(0, sp)
                        import libtorrent as lt  # type: ignore[import-not-found]

                        _LT_MODULE = lt
                        _LT_LOAD_ERROR = ""
                        return lt
                    except Exception as vend_exc:
                        last_vend_exc = vend_exc
            if last_vend_exc is not None:
                _LT_LOAD_ERROR = f"Could not load vendored libtorrent: {last_vend_exc}"
            else:
                hint = (
                    "Install libtorrent (e.g. `pip install libtorrent` on Python 3.12) to enable BitTorrent magnet streaming."
                    if sys.platform == "win32"
                    else "Install rb_libtorrent-python3 on Fedora to enable BitTorrent magnet streaming."
                )
                _LT_LOAD_ERROR = f"libtorrent is not installed ({sys_exc}). {hint}"
            raise StreamError(_LT_LOAD_ERROR)


def is_libtorrent_available() -> bool:
    try:
        load_libtorrent()
        return True
    except Exception:
        return False


def libtorrent_version_label() -> str:
    try:
        lt = load_libtorrent()
        return f"libtorrent {lt.version}"
    except Exception:
        return "Not installed"


def pick_torrent_file_index(
    files: list[tuple[int, str, int]],
    episode_num: int,
    crc32: str = "",
) -> int:
    """Select the target episode file index from [(index, path, size), ...]."""
    videos = [
        (idx, path, size)
        for idx, path, size in files
        if path.lower().endswith(VIDEO_EXTS)
    ]
    if not videos:
        return files[0][0] if files else 0
    if len(videos) == 1:
        return videos[0][0]

    # 1. Exact CRC32 match (e.g. [BAFD9522]) from One Pace metadata
    if crc32:
        needle = crc32.upper()
        for idx, path, _ in videos:
            if needle in path.upper():
                return idx

    # 2. Match episode number in filename (e.g. "Romance Dawn 01 [1080p]")
    ep_int = int(episode_num)
    pats = [
        re.compile(rf"(?:^|[\s._-])0*{ep_int}(?:[\s._\[]|$)"),
        re.compile(rf"\bep(?:isode)?\s*0*{ep_int}\b", re.I),
    ]
    for pat in pats:
        matches = []
        for idx, path, size in videos:
            stem = Path(path).name
            stem_no_brackets = re.sub(r"\[[^\]]*\]", " ", stem)
            if pat.search(stem_no_brackets):
                matches.append((idx, path, size))
        if len(matches) == 1:
            return matches[0][0]
        if matches:
            return max(matches, key=lambda x: x[2])[0]

    # 3. Fallback: largest video file
    return max(videos, key=lambda x: x[2])[0]


def _folder_actual_bytes(path: Path) -> int:
    if not path.exists():
        return 0
    total = 0
    for root, _, names in os.walk(path):
        for n in names:
            fp = Path(root) / n
            try:
                st = fp.stat()
                actual = getattr(st, "st_blocks", 0) * 512
                total += actual if actual > 0 else st.st_size
            except OSError:
                pass
    return total


class TorrentSessionManager:
    """Lazy shared libtorrent session (only opens listening sockets when a magnet is played)."""

    def __init__(self, upload_limit_kbps: int = 500) -> None:
        self._lock = threading.RLock()
        self._session: Any = None
        self._upload_limit_kbps = max(0, int(upload_limit_kbps))

    def ensure_session(self) -> Any:
        lt = load_libtorrent()
        with self._lock:
            if self._session is None:
                settings: dict[str, Any] = {
                    "listen_interfaces": "0.0.0.0:0,[::]:0",
                    "enable_dht": True,
                    "enable_lsd": True,
                    "enable_upnp": True,
                    "enable_natpmp": True,
                    "dht_bootstrap_nodes": (
                        "router.bittorrent.com:6881,"
                        "router.utorrent.com:6881,"
                        "dht.transmissionbt.com:6881"
                    ),
                    "upload_rate_limit": self._upload_limit_kbps * 1024 if self._upload_limit_kbps > 0 else 0,
                    "connections_limit": 200,
                    "user_agent": "PaceFlix/1.0",
                    "alert_mask": 0,
                }
                self._session = lt.session(settings)
            return self._session

    def set_upload_limit_kbps(self, kbps: int) -> None:
        self._upload_limit_kbps = max(0, int(kbps))
        with self._lock:
            if self._session is not None:
                try:
                    self._session.apply_settings(
                        {"upload_rate_limit": self._upload_limit_kbps * 1024 if self._upload_limit_kbps > 0 else 0}
                    )
                except Exception:
                    pass

    def remove_handle(self, handle: Any, delete_data: bool = False) -> None:
        with self._lock:
            if self._session is None or handle is None:
                return
            try:
                if not handle.is_valid():
                    return
                if delete_data:
                    lt = load_libtorrent()
                    self._session.remove_torrent(handle, lt.session.delete_files)
                else:
                    self._session.remove_torrent(handle)
            except Exception:
                pass

    def shutdown(self) -> None:
        with self._lock:
            self._session = None


class TorrentEpisodeStream:
    """Streams a single episode from a BitTorrent magnet/.torrent through LocalStreamServer."""

    def __init__(
        self,
        session_mgr: TorrentSessionManager,
        episode_key: str,
        title: str,
        arc_slug: str,
        episode_num: int,
        magnet_uri: str,
        torrent_url: str,
        crc32: str,
        cache_dir: Path,
        chunk_size: int = CHUNK_SIZE,
        on_update: Callable[[str], None] | None = None,
        on_ready_meta: Callable[[str, int, float, list[dict[str, Any]]], None] | None = None,
    ) -> None:
        self.session_mgr = session_mgr
        self.episode_key = episode_key
        self.title = title
        self.arc_slug = arc_slug
        self.episode_num = int(episode_num)
        self.source = "onepace"
        self.provider = "torrent"
        self.magnet_uri = magnet_uri
        self.torrent_url = torrent_url
        self.crc32 = crc32
        self.remote_filename = f"{title}.mkv"
        self.mime_type = "video/x-matroska"

        self.cache_dir = Path(cache_dir)
        self.cache_dir.mkdir(parents=True, exist_ok=True)
        self.chunk_size = chunk_size
        self.prefetch_workers = 1
        self._on_update = on_update
        self._on_ready_meta = on_ready_meta

        self.stem = safe_cache_stem(episode_key)
        self.save_dir = self.cache_dir / f"torrent_{self.stem}"
        self.state_path = self.cache_dir / f"{self.stem}.torrent.json"

        self._lock = threading.RLock()
        self._cond = threading.Condition(self._lock)
        self._handle: Any = None
        self._torrent_info: Any = None
        self._file_index: int = 0
        self._file_path: Path | None = None
        self._fd: int | None = None
        self._piece_len: int = 0
        self._first_piece: int = 0
        self._last_piece: int = 0
        self._tail_pieces: list[int] = []
        self._window_center: int = -1
        self._last_anchor_piece: int = -1
        self._tail_ready: bool = False

        self._monitor: threading.Thread | None = None
        self._bootstrapped = False
        self._paused = False
        self._cancelled = False
        self._closed = False
        self._last_error = ""
        self._last_update_emit = 0.0

        self.total_size: int = 0
        self.num_chunks: int = 0
        self.moov_ready: bool = False
        self.complete: bool = False
        self.duration_sec: float = 0.0
        self.chapters: list[dict[str, Any]] = []
        self.cursor_chunk: int = 0
        self.active_readers: int = 0
        self.is_active_playback: bool = False
        self.speed_bps: float = 0.0
        self.num_peers: int = 0
        self.num_seeds: int = 0

    def _emit_update(self, force: bool = False) -> None:
        if not self._on_update:
            return
        now = time.monotonic()
        if not force and (now - self._last_update_emit) < 0.35:
            return
        self._last_update_emit = now
        try:
            self._on_update(self.episode_key)
        except Exception:
            pass

    def _fetch_torrent_info(self, lt: Any) -> Any | None:
        """Fetch .torrent metadata over HTTPS if available (instant vs DHT wait)."""
        if not self.torrent_url:
            return None
        try:
            resp = requests.get(
                self.torrent_url,
                headers={"User-Agent": USER_AGENT},
                timeout=10.0,
            )
            if resp.status_code != 200 or not resp.content:
                return None
            if not resp.content.startswith(b"d"):
                return None
            return lt.torrent_info(resp.content)
        except Exception:
            return None

    def _byte_range_to_pieces(self, start: int, end_inclusive: int) -> list[int]:
        if not self._torrent_info or self.total_size <= 0:
            return []
        safe_start = max(0, min(start, self.total_size - 1))
        safe_end = max(safe_start, min(end_inclusive, self.total_size - 1))
        length = safe_end - safe_start + 1
        req = self._torrent_info.map_file(self._file_index, safe_start, length)
        p_first = int(req.piece)
        p_last = int((int(req.piece) * self._piece_len + int(req.start) + int(req.length) - 1) // self._piece_len)
        return list(range(max(0, p_first), min(self._torrent_info.num_pieces() - 1, p_last) + 1))

    def _chunk_pieces(self, chunk_idx: int) -> list[int]:
        start = chunk_idx * self.chunk_size
        end = min(self.total_size - 1, start + self.chunk_size - 1)
        return self._byte_range_to_pieces(start, end)

    def _configure_selected_file(self, lt: Any, ti: Any) -> None:
        fs = ti.files()
        files = [
            (i, fs.file_path(i), int(fs.file_size(i)))
            for i in range(fs.num_files())
        ]
        chosen = pick_torrent_file_index(files, self.episode_num, self.crc32)
        self._torrent_info = ti
        self._file_index = chosen
        self._piece_len = int(ti.piece_length())
        self.total_size = int(fs.file_size(chosen))
        self.num_chunks = (self.total_size + self.chunk_size - 1) // self.chunk_size
        rel_path = fs.file_path(chosen)
        self._file_path = self.save_dir / rel_path
        self.remote_filename = Path(rel_path).name
        ext = Path(rel_path).suffix.lower()
        if ext == ".mp4":
            self.mime_type = "video/mp4"
        elif ext == ".webm":
            self.mime_type = "video/webm"
        else:
            self.mime_type = "video/x-matroska"

        # Disable all other files in multi-file batch torrents so zero wasted bandwidth
        priorities = [4 if i == chosen else 0 for i in range(fs.num_files())]
        self._handle.prioritize_files(priorities)
        edge_pieces = self._byte_range_to_pieces(0, self.total_size - 1)
        self._first_piece = edge_pieces[0] if edge_pieces else 0
        self._last_piece = edge_pieces[-1] if edge_pieces else 0

        tail_start = max(0, self.total_size - 2 * 1024 * 1024)
        self._tail_pieces = self._byte_range_to_pieces(tail_start, self.total_size - 1)
        self._tail_ready = False
        self._window_center = -1
        self._apply_sequential_window_locked(lt, 0, reset_deadlines=True)

        self._save_state_locked()

    def _apply_sequential_window_locked(
        self, lt: Any, start_chunk: int, reset_deadlines: bool = False
    ) -> None:
        """Strictly prioritize a sliding 36 MiB window ahead of start_chunk; mask everything else to 0."""
        ti = self._torrent_info
        h = self._handle
        if ti is None or h is None or not h.is_valid() or self.num_chunks <= 0:
            return
        num_pieces = int(ti.num_pieces())
        c_start = max(0, min(int(start_chunk), self.num_chunks - 1))

        # Find the first missing piece at or after c_start so the window always stays full ahead
        cursor_pieces = self._byte_range_to_pieces(
            c_start * self.chunk_size,
            min(self.total_size - 1, (c_start + 1) * self.chunk_size - 1),
        )
        p_cursor = cursor_pieces[0] if cursor_pieces else self._first_piece
        anchor_piece = None
        for p in range(p_cursor, self._last_piece + 1):
            if not h.have_piece(p):
                anchor_piece = p
                break
        if anchor_piece is None:
            # Everything from playback cursor to end is done — wrap around to fill earlier gaps
            for p in range(self._first_piece, p_cursor):
                if not h.have_piece(p):
                    anchor_piece = p
                    break
        if anchor_piece is None:
            return

        if not self._tail_ready and self._tail_pieces:
            self._tail_ready = all(h.have_piece(p) for p in self._tail_pieces)

        # Skip redundant prioritize_pieces/set_piece_deadline churn if window anchor hasn't moved
        if (
            not reset_deadlines
            and self._window_center == c_start
            and self._last_anchor_piece == anchor_piece
        ):
            return

        win_urgent = max(1, (12 * 1024 * 1024 + self._piece_len - 1) // self._piece_len)
        win_mid = max(1, (12 * 1024 * 1024 + self._piece_len - 1) // self._piece_len)
        win_far = max(1, (12 * 1024 * 1024 + self._piece_len - 1) // self._piece_len)
        end_urgent = min(self._last_piece, anchor_piece + win_urgent - 1)
        end_mid = min(self._last_piece, end_urgent + win_mid)
        end_far = min(self._last_piece, end_mid + win_far)

        # Mask EVERY piece to 0 except the active sequential window (+ tail Cues until ready)
        piece_prios = [0] * num_pieces
        for p in range(anchor_piece, end_urgent + 1):
            piece_prios[p] = 7
        for p in range(end_urgent + 1, end_mid + 1):
            piece_prios[p] = 5
        for p in range(end_mid + 1, end_far + 1):
            piece_prios[p] = 3
        if not self._tail_ready:
            for p in self._tail_pieces:
                if self._first_piece <= p <= self._last_piece and not h.have_piece(p):
                    if piece_prios[p] < 6:
                        piece_prios[p] = 6

        if reset_deadlines:
            try:
                h.clear_piece_deadlines()
            except Exception:
                pass

        h.prioritize_pieces(piece_prios)

        # Assign ascending deadlines across the urgent window so pieces land strictly left-to-right
        deadline_ms = 0
        for p in range(anchor_piece, end_urgent + 1):
            if not h.have_piece(p):
                h.set_piece_deadline(p, deadline_ms, lt.deadline_flags_t.alert_when_available)
                deadline_ms += 160
        if not self._tail_ready:
            t_dl = 400
            for p in self._tail_pieces:
                if not h.have_piece(p):
                    h.set_piece_deadline(p, t_dl, lt.deadline_flags_t.alert_when_available)
                    t_dl += 200

        self._window_center = c_start
        self._last_anchor_piece = anchor_piece

    def _save_state_locked(self) -> None:
        if self._closed:
            return
        dl = self._downloaded_bytes_locked()
        payload = {
            "episode_key": self.episode_key,
            "title": self.title,
            "arc_slug": self.arc_slug,
            "source": self.source,
            "provider": "torrent",
            "filename": self.remote_filename,
            "total_size": self.total_size,
            "downloaded_bytes": dl,
            "chunk_size": self.chunk_size,
            "moov_ready": self.moov_ready,
            "complete": self.complete,
            "duration_sec": self.duration_sec,
            "save_dir": str(self.save_dir),
            "updated_at": time.time(),
        }
        tmp = self.state_path.with_suffix(".json.tmp")
        try:
            tmp.write_text(json.dumps(payload), encoding="utf-8")
            os.replace(tmp, self.state_path)
        except OSError:
            pass

    def _open_fd_locked(self) -> int | None:
        if self._fd is not None:
            return self._fd
        if not self._file_path or not self._file_path.exists():
            return None
        try:
            self._fd = os.open(str(self._file_path), os.O_RDONLY | getattr(os, "O_BINARY", 0))
            return self._fd
        except OSError:
            return None

    def _close_fd_locked(self) -> None:
        if self._fd is not None:
            try:
                os.close(self._fd)
            except OSError:
                pass
            self._fd = None

    def bootstrap(self) -> None:
        lt = load_libtorrent()
        with self._lock:
            self._cancelled = False
            self._last_error = ""
            if self._bootstrapped and self.moov_ready and self._handle and self._handle.is_valid():
                self._paused = False
                self._handle.resume()
                self._start_monitor_locked()
                return

        self.save_dir.mkdir(parents=True, exist_ok=True)
        sess = self.session_mgr.ensure_session()
        ti = self._fetch_torrent_info(lt)

        if ti is not None:
            params = lt.add_torrent_params()
            params.ti = ti
            params.save_path = str(self.save_dir)
            params.storage_mode = lt.storage_mode_t.storage_mode_sparse
            params.flags = lt.torrent_flags.default_dont_download | lt.torrent_flags.sequential_download
        else:
            if not self.magnet_uri:
                raise StreamError("No BitTorrent magnet link is available for this episode.")
            params = lt.parse_magnet_uri(self.magnet_uri)
            params.save_path = str(self.save_dir)
            params.storage_mode = lt.storage_mode_t.storage_mode_sparse
            params.flags |= lt.torrent_flags.default_dont_download | lt.torrent_flags.sequential_download

        with self._lock:
            if self._cancelled or self._closed:
                raise StreamError("Download cancelled.")
            if self._handle is None or not self._handle.is_valid():
                self._handle = sess.add_torrent(params)
                self._handle.resume()

        # Wait for metadata (instant if .torrent succeeded; up to 60s via DHT/peers if magnet-only)
        meta_deadline = time.monotonic() + 60.0
        while not self._handle.status().has_metadata:
            with self._lock:
                if self._cancelled or self._closed:
                    raise StreamError("Download cancelled.")
            st = self._handle.status()
            self.num_peers = int(st.num_peers)
            self.num_seeds = int(st.num_seeds)
            self.speed_bps = float(st.download_rate)
            if time.monotonic() >= meta_deadline:
                raise StreamError(
                    "Timed out fetching torrent metadata from peers. "
                    "Check your connection or try Pixeldrain / Muhn Pace."
                )
            time.sleep(0.25)

        with self._lock:
            self._configure_selected_file(lt, self._handle.torrent_file())
            self._start_monitor_locked()

        # Wait for initial 2 logical MiB so FFmpeg/QtMultimedia opens cleanly
        head_chunks = list(range(min(2, self.num_chunks)))
        start_deadline = time.monotonic() + 60.0
        for idx in head_chunks:
            rem = max(1.0, start_deadline - time.monotonic())
            if not self.wait_for_chunk(idx, timeout=rem):
                if self._cancelled or self._closed:
                    raise StreamError("Download cancelled.")
                raise StreamError(
                    "Timed out waiting for initial BitTorrent pieces from peers (no active seeders yet)."
                )

        # Give tail index (MKV Cues / MP4 moov) up to 8s so seeking & duration work immediately
        if self.num_chunks > 2:
            self.wait_for_chunk(self.num_chunks - 1, timeout=8.0)

        with self._lock:
            self.moov_ready = True
            self._bootstrapped = True
            self._save_state_locked()

        self._ensure_probed_meta()
        self._emit_update(force=True)

    def _ensure_probed_meta(self) -> None:
        if not self._file_path or not self._file_path.exists():
            return
        duration, chapters = probe_media_info(self._file_path)
        with self._lock:
            if duration > 0:
                self.duration_sec = duration
            self.chapters = chapters
            self._save_state_locked()
        if self._on_ready_meta and (duration > 0 or chapters):
            self._on_ready_meta(
                self.episode_key, self.total_size, self.duration_sec, self.chapters
            )

    def _start_monitor_locked(self) -> None:
        if self._monitor and self._monitor.is_alive():
            return
        self._monitor = threading.Thread(
            target=self._monitor_loop,
            name="paceflix-bt-mon",
            daemon=True,
        )
        self._monitor.start()

    def _monitor_loop(self) -> None:
        last_save = 0.0
        while True:
            with self._cond:
                if self._closed or self._cancelled:
                    return
                h = self._handle
                ti = self._torrent_info
            if not h or not h.is_valid():
                return
            try:
                lt = load_libtorrent()
                st = h.status()
                self.speed_bps = float(st.download_rate)
                self.num_peers = int(st.num_peers)
                self.num_seeds = int(st.num_seeds)
                if st.errc and st.errc.value() != 0:
                    with self._cond:
                        self._last_error = str(st.errc.message())
                        self._cond.notify_all()
                if ti is not None and not self._paused:
                    # Slide strict sequential window forward as pieces complete or cursor advances
                    with self._lock:
                        self._apply_sequential_window_locked(lt, self.cursor_chunk, reset_deadlines=False)

                    # Check completion of selected episode file only
                    all_done = all(
                        h.have_piece(p) for p in range(self._first_piece, self._last_piece + 1)
                    )
                    with self._cond:
                        if all_done and not self.complete:
                            self.complete = True
                            self._save_state_locked()
                        self._cond.notify_all()
                else:
                    with self._cond:
                        self._cond.notify_all()

                now = time.monotonic()
                if now - last_save >= 3.0:
                    last_save = now
                    with self._lock:
                        self._save_state_locked()
                self._emit_update(force=self.complete)
                if self.complete:
                    return
            except Exception:
                pass
            time.sleep(0.35)

    def has_chunk(self, idx: int) -> bool:
        with self._lock:
            if self._handle is None or not self._handle.is_valid() or self._torrent_info is None:
                return False
            if idx < 0 or idx >= self.num_chunks:
                return False
            if self.complete:
                return True
            pieces = self._chunk_pieces(idx)
            return bool(pieces) and all(self._handle.have_piece(p) for p in pieces)

    def request_chunks(self, chunk_indices: list[int], update_cursor: bool = True) -> None:
        with self._cond:
            if self._cancelled or self._closed or self.complete or not self._handle or not self._torrent_info:
                return
            jumped = False
            if update_cursor and chunk_indices:
                new_cursor = max(0, min(chunk_indices[0], max(0, self.num_chunks - 1)))
                jumped = self._window_center < 0 or abs(new_cursor - self._window_center) > 4
                self.cursor_chunk = new_cursor
            try:
                lt = load_libtorrent()
                if jumped:
                    self._apply_sequential_window_locked(lt, self.cursor_chunk, reset_deadlines=True)
                seen: set[int] = set()
                deadline_ms = 0
                for idx in chunk_indices:
                    if 0 <= idx < self.num_chunks:
                        for p in self._chunk_pieces(idx):
                            if p not in seen and not self._handle.have_piece(p):
                                seen.add(p)
                                self._handle.piece_priority(p, 7)
                                self._handle.set_piece_deadline(p, deadline_ms, lt.deadline_flags_t.alert_when_available)
                                deadline_ms += 100
            except Exception:
                pass
            self._cond.notify_all()

    def wait_for_chunk(self, chunk_idx: int, timeout: float = 45.0) -> bool:
        deadline = time.monotonic() + timeout
        with self._cond:
            while True:
                if self.has_chunk(chunk_idx):
                    return True
                if self._cancelled or self._closed:
                    return False
                if self._last_error:
                    return False
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    return False
                self._cond.wait(timeout=min(0.35, remaining))

    def read_bytes(self, offset: int, length: int) -> bytes:
        with self._lock:
            if self._closed or self.total_size <= 0:
                return b""
            fd = self._open_fd_locked()
            if fd is None:
                return b""
            safe_len = min(length, max(0, self.total_size - offset))
            if safe_len <= 0:
                return b""
            try:
                if hasattr(os, "pread"):
                    return os.pread(fd, safe_len, offset)
                os.lseek(fd, offset, os.SEEK_SET)
                parts: list[bytes] = []
                rem = safe_len
                while rem > 0:
                    chunk = os.read(fd, rem)
                    if not chunk:
                        break
                    parts.append(chunk)
                    rem -= len(chunk)
                return b"".join(parts)
            except OSError:
                return b""

    def _downloaded_bytes_locked(self) -> int:
        if self._handle is None or not self._handle.is_valid() or self._torrent_info is None:
            return 0
        if self.complete:
            return self.total_size
        done = 0
        for idx in range(self.num_chunks):
            pieces = self._chunk_pieces(idx)
            if pieces and all(self._handle.have_piece(p) for p in pieces):
                s = idx * self.chunk_size
                e = min(self.total_size, (idx + 1) * self.chunk_size)
                done += e - s
        return min(self.total_size, done)

    def normalized_ranges(self) -> list[list[float]]:
        with self._lock:
            if self.total_size <= 0 or self.num_chunks <= 0 or self._handle is None or self._torrent_info is None:
                return []
            if self.complete:
                return [[0.0, 1.0]]
            intervals: list[list[int]] = []
            for idx in range(self.num_chunks):
                pieces = self._chunk_pieces(idx)
                if pieces and all(self._handle.have_piece(p) for p in pieces):
                    intervals.append([idx, idx])
            merged = merge_intervals(intervals)
            return [
                [
                    round((a * self.chunk_size) / self.total_size, 4),
                    round(min(self.total_size, (b + 1) * self.chunk_size) / self.total_size, 4),
                ]
                for a, b in merged
            ]

    def snapshot(self) -> dict[str, Any]:
        with self._lock:
            dl = self._downloaded_bytes_locked()
            frac = (dl / self.total_size) if self.total_size > 0 else 0.0
            if self.complete:
                status = "completed"
            elif self._last_error:
                status = "error"
            elif self._paused:
                status = "paused"
            elif self._handle and self._handle.is_valid():
                status = "downloading"
            else:
                status = "queued"
            return {
                "episode_key": self.episode_key,
                "title": self.title,
                "arc_slug": self.arc_slug,
                "source": self.source,
                "provider": "torrent",
                "status": status,
                "error": self._last_error,
                "total_size": self.total_size,
                "downloaded_bytes": dl,
                "progress": round(frac, 4),
                "speed_bps": 0.0 if (self.complete or self._paused) else self.speed_bps,
                "peers": self.num_peers,
                "seeds": self.num_seeds,
                "complete": self.complete,
                "moov_ready": self.moov_ready,
                "ranges": self.normalized_ranges(),
                "is_active_playback": self.is_active_playback,
                "duration_sec": self.duration_sec,
            }

    def pause(self) -> None:
        with self._cond:
            self._paused = True
            if self._handle and self._handle.is_valid():
                try:
                    self._handle.pause()
                except Exception:
                    pass
            self._save_state_locked()
            self._cond.notify_all()
        self._emit_update(force=True)

    def resume(self) -> None:
        with self._cond:
            self._paused = False
            self._cancelled = False
            self._last_error = ""
            if self._handle and self._handle.is_valid():
                try:
                    self._handle.resume()
                except Exception:
                    pass
            self._start_monitor_locked()
            self._cond.notify_all()
        self._emit_update(force=True)

    def close(self) -> None:
        with self._cond:
            self._cancelled = True
            self._closed = True
            self._save_state_locked()
            self._close_fd_locked()
            handle = self._handle
            self._handle = None
            self._cond.notify_all()
        if handle is not None:
            self.session_mgr.remove_handle(handle, delete_data=False)

    def delete_files(self) -> int:
        freed = _folder_actual_bytes(self.save_dir)
        with self._cond:
            self._cancelled = True
            self._closed = True
            self._close_fd_locked()
            handle = self._handle
            self._handle = None
            self._cond.notify_all()
        if handle is not None:
            self.session_mgr.remove_handle(handle, delete_data=True)
        if self.save_dir.exists():
            shutil.rmtree(self.save_dir, ignore_errors=True)
        if self.state_path.exists():
            try:
                freed += self.state_path.stat().st_size
                self.state_path.unlink()
            except OSError:
                pass
        return freed
