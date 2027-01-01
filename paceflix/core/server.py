"""Localhost HTTP/1.1 server streaming sparse EpisodeStream files and HLS playlists to QtMultimedia."""

from __future__ import annotations

import base64
import hashlib
import re
import secrets
import shutil
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any
from urllib.parse import parse_qs, urljoin, urlparse

import requests

from .config import CACHE_DIR, USER_AGENT
from .downloader import EpisodeStream

READ_SLICE = 256 * 1024  # 256 KiB per write
HLS_TEMP_ROOT = CACHE_DIR / "hls_tmp"
HLS_TEMP_ROOT.mkdir(parents=True, exist_ok=True)


def _b64_encode(url: str) -> str:
    return base64.urlsafe_b64encode(url.encode("utf-8")).decode("ascii").rstrip("=")


def _b64_decode(raw: str) -> str:
    pad = "=" * ((4 - (len(raw) % 4)) % 4)
    return base64.urlsafe_b64decode((raw + pad).encode("ascii")).decode("utf-8")


class HlsProxySession:
    """Proxies an upstream HLS stream with custom Referer/Origin headers & auto-deleting segment cache."""

    def __init__(
        self,
        token: str,
        episode_key: str,
        root_url: str,
        headers: dict[str, str] | None = None,
    ) -> None:
        self.token = token
        self.episode_key = episode_key
        self.root_url = root_url
        self.headers: dict[str, str] = {"User-Agent": USER_AGENT}
        for k, v in (headers or {}).items():
            if k and v:
                self.headers[str(k)] = str(v)
        self.cache_dir = HLS_TEMP_ROOT / token
        self.cache_dir.mkdir(parents=True, exist_ok=True)
        self._local = threading.local()
        self._closed = False
        self._lock = threading.Lock()
        self._cached_bytes = 0
        self._cached_segs = 0

    def _session(self) -> requests.Session:
        sess = getattr(self._local, "session", None)
        if sess is None:
            sess = requests.Session()
            sess.headers.update(self.headers)
            self._local.session = sess
        return sess

    def rewrite_playlist(self, base_url: str, text: str, port: int) -> str:
        prefix_m3u8 = f"http://127.0.0.1:{port}/hls/{self.token}/manifest.m3u8?u="
        prefix_seg = f"http://127.0.0.1:{port}/hls/{self.token}/seg"

        def _wrap(raw_uri: str, force_playlist: bool = False) -> str:
            abs_u = urljoin(base_url, raw_uri)
            low = abs_u.split("?", 1)[0].lower()
            is_pl = force_playlist or low.endswith(".m3u8") or low.endswith(".m3u")
            if is_pl:
                return prefix_m3u8 + _b64_encode(abs_u)
            # FFmpeg 8.x HLS demuxer checks URL path extension; keep known media ext or default .ts
            ext = ".ts"
            for cand in (".m4s", ".mp4", ".aac", ".mp3", ".ac3", ".key", ".ts"):
                if low.endswith(cand):
                    ext = cand
                    break
            return f"{prefix_seg}{ext}?u={_b64_encode(abs_u)}"

        def _replace_attr_uri(match: re.Match[str]) -> str:
            uri_val = match.group(1)
            return f'URI="{_wrap(uri_val)}"'

        out_lines: list[str] = []
        expect_variant = False
        for line in text.splitlines():
            stripped = line.strip()
            if not stripped:
                out_lines.append("")
                continue
            if stripped.startswith("#"):
                if stripped.startswith("#EXT-X-STREAM-INF"):
                    expect_variant = True
                if 'URI="' in stripped:
                    stripped = re.sub(r'URI="([^"]+)"', _replace_attr_uri, stripped)
                out_lines.append(stripped)
            else:
                out_lines.append(_wrap(stripped, force_playlist=expect_variant))
                expect_variant = False
        return "\n".join(out_lines) + "\n"

    def fetch_bytes(self, url: str, range_hdr: str | None = None) -> tuple[int, dict[str, str], bytes]:
        # Serve cached full segments immediately for smooth backward/repeat seeking
        seg_key = hashlib.sha1(url.encode("utf-8")).hexdigest()
        seg_path = self.cache_dir / f"{seg_key}.bin"
        meta_path = self.cache_dir / f"{seg_key}.ct"
        if not range_hdr and seg_path.exists() and seg_path.stat().st_size > 0:
            ct = meta_path.read_text(encoding="utf-8") if meta_path.exists() else "application/octet-stream"
            return 200, {"Content-Type": ct}, seg_path.read_bytes()

        hdrs = {}
        if range_hdr:
            hdrs["Range"] = range_hdr
        resp = self._session().get(url, headers=hdrs, timeout=25.0)
        ct = resp.headers.get("Content-Type") or "application/octet-stream"
        data = resp.content
        resp_hdrs: dict[str, str] = {"Content-Type": ct}
        if "Content-Range" in resp.headers:
            resp_hdrs["Content-Range"] = resp.headers["Content-Range"]

        # Cache non-playlist full 200 media segments briefly in temp dir (auto-deleted on close/leave)
        is_pl = ("mpegurl" in ct.lower()) or data.lstrip()[:7] == b"#EXTM3U"
        if (
            not self._closed
            and resp.status_code == 200
            and not range_hdr
            and not is_pl
            and 0 < len(data) <= 20 * 1024 * 1024
        ):
            try:
                tmp = seg_path.with_suffix(".tmp")
                tmp.write_bytes(data)
                tmp.replace(seg_path)
                meta_path.write_text(ct, encoding="utf-8")
                with self._lock:
                    self._cached_bytes += len(data)
                    self._cached_segs += 1
            except OSError:
                pass
        return resp.status_code, resp_hdrs, data

    def cleanup(self) -> int:
        self._closed = True
        freed = 0
        if self.cache_dir.exists():
            for f in self.cache_dir.rglob("*"):
                if f.is_file():
                    try:
                        freed += f.stat().st_size
                    except OSError:
                        pass
            shutil.rmtree(self.cache_dir, ignore_errors=True)
        return freed


class _StreamHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server: "LocalStreamServer"

    def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
        return

    def _resolve_stream(self) -> EpisodeStream | None:
        path = self.path.split("?", 1)[0]
        if not path.startswith("/stream/"):
            return None
        token = path[len("/stream/") :].strip("/")
        return self.server.get_stream(token)

    def _handle_hls(self, head_only: bool = False) -> bool:
        parsed = urlparse(self.path)
        if not parsed.path.startswith("/hls/"):
            return False
        parts = parsed.path[len("/hls/") :].split("/", 1)
        if not parts:
            self.send_error(404, "HLS stream not found")
            return True
        token = parts[0]
        kind = parts[1] if len(parts) > 1 else "manifest.m3u8"
        hls = self.server.get_hls(token)
        if hls is None or hls._closed:
            self.send_error(404, "HLS stream closed")
            return True

        qs = parse_qs(parsed.query)
        target_url = hls.root_url
        if "u" in qs and qs["u"]:
            try:
                target_url = _b64_decode(qs["u"][0])
            except Exception:
                self.send_error(400, "Bad URL parameter")
                return True

        if not target_url.startswith(("http://", "https://")):
            self.send_error(400, "Invalid upstream URL")
            return True

        try:
            range_hdr = self.headers.get("Range")
            status, resp_hdrs, data = hls.fetch_bytes(target_url, range_hdr=range_hdr)
            ct = resp_hdrs.get("Content-Type", "application/octet-stream")
            is_playlist = (
                kind.endswith(".m3u8")
                or "mpegurl" in ct.lower()
                or data.lstrip()[:7] == b"#EXTM3U"
            )
            if is_playlist and status == 200:
                text = data.decode("utf-8", errors="replace")
                rewritten = hls.rewrite_playlist(target_url, text, self.server.port)
                data = rewritten.encode("utf-8")
                ct = "application/vnd.apple.mpegurl"

            self.send_response(status)
            self.send_header("Content-Type", ct)
            self.send_header("Content-Length", str(len(data)))
            if "Content-Range" in resp_hdrs:
                self.send_header("Content-Range", resp_hdrs["Content-Range"])
            self.send_header("Cache-Control", "no-store")
            self.send_header("Connection", "close")
            self.end_headers()
            if not head_only and data:
                self.wfile.write(data)
        except (BrokenPipeError, ConnectionResetError):
            pass
        except Exception as exc:
            try:
                self.send_error(502, f"Upstream HLS error: {exc}")
            except Exception:
                pass
        return True

    def _parse_range(self, total_size: int) -> tuple[int, int, bool] | None:
        hdr = self.headers.get("Range")
        if not hdr:
            return 0, total_size - 1, False
        m = re.match(r"bytes=(\d*)-(\d*)", hdr.strip())
        if not m:
            return None
        s_str, e_str = m.group(1), m.group(2)
        if not s_str and not e_str:
            return None
        if not s_str:
            suffix = int(e_str)
            if suffix <= 0:
                return None
            start = max(0, total_size - suffix)
            return start, total_size - 1, True
        start = int(s_str)
        end = int(e_str) if e_str else total_size - 1
        if start >= total_size:
            return None
        end = min(total_size - 1, end)
        if end < start:
            return None
        return start, end, True

    def do_HEAD(self) -> None:
        if self._handle_hls(head_only=True):
            return
        stream = self._resolve_stream()
        if stream is None or stream.total_size <= 0:
            self.send_error(404, "Stream not found")
            return
        self.send_response(200)
        self.send_header("Content-Type", stream.mime_type)
        self.send_header("Content-Length", str(stream.total_size))
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Connection", "close")
        self.end_headers()

    def do_GET(self) -> None:
        if self._handle_hls(head_only=False):
            return
        stream = self._resolve_stream()
        if stream is None or stream.total_size <= 0:
            self.send_error(404, "Stream not found")
            return

        total = stream.total_size
        parsed = self._parse_range(total)
        if parsed is None:
            self.send_response(416)
            self.send_header("Content-Range", f"bytes */{total}")
            self.send_header("Content-Length", "0")
            self.send_header("Connection", "close")
            self.end_headers()
            return

        start, end, is_partial = parsed
        content_len = end - start + 1

        if is_partial:
            self.send_response(206)
            self.send_header("Content-Range", f"bytes {start}-{end}/{total}")
        else:
            self.send_response(200)
        self.send_header("Content-Type", stream.mime_type)
        self.send_header("Content-Length", str(content_len))
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Connection", "close")
        self.end_headers()

        pos = start
        csize = stream.chunk_size
        with stream._lock:
            stream.active_readers += 1
        try:
            while pos <= end and not stream._cancelled and not stream._closed:
                chunk_idx = pos // csize
                if not stream.has_chunk(chunk_idx):
                    ahead = [chunk_idx + i for i in range(4) if chunk_idx + i < stream.num_chunks]
                    is_tail_probe = (chunk_idx >= stream.num_chunks - 2 and stream.num_chunks > 8)
                    stream.request_chunks(ahead, update_cursor=not is_tail_probe)
                    ready = stream.wait_for_chunk(chunk_idx, timeout=45.0)
                    if not ready:
                        break

                chunk_end = min(end, (chunk_idx + 1) * csize - 1)
                slice_end = min(chunk_end, pos + READ_SLICE - 1)
                data = stream.read_bytes(pos, slice_end - pos + 1)
                if not data:
                    break
                self.wfile.write(data)
                pos += len(data)
        except (BrokenPipeError, ConnectionResetError, OSError):
            return
        finally:
            with stream._lock:
                stream.active_readers = max(0, stream.active_readers - 1)


class LocalStreamServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True

    def __init__(self) -> None:
        super().__init__(("127.0.0.1", 0), _StreamHandler)
        self._tokens_lock = threading.Lock()
        self._tokens: dict[str, EpisodeStream] = {}
        self._hls: dict[str, HlsProxySession] = {}
        self._thread = threading.Thread(
            target=self.serve_forever, name="paceflix-http", daemon=True
        )
        self._thread.start()

    @property
    def port(self) -> int:
        return int(self.server_address[1])

    def register(self, stream: EpisodeStream) -> str:
        with self._tokens_lock:
            for existing_tok, existing_stream in self._tokens.items():
                if existing_stream is stream:
                    return f"http://127.0.0.1:{self.port}/stream/{existing_tok}"
            token = secrets.token_urlsafe(12)
            self._tokens[token] = stream
            return f"http://127.0.0.1:{self.port}/stream/{token}"

    def unregister(self, episode_key: str) -> None:
        with self._tokens_lock:
            drop = [t for t, s in self._tokens.items() if s.episode_key == episode_key]
            for t in drop:
                self._tokens.pop(t, None)

    def get_stream(self, token: str) -> EpisodeStream | None:
        with self._tokens_lock:
            return self._tokens.get(token)

    def register_hls(
        self, episode_key: str, root_url: str, headers: dict[str, str] | None = None
    ) -> str:
        # Clean up any previous HLS session for this key first
        self.unregister_hls(episode_key)
        token = secrets.token_urlsafe(12)
        sess = HlsProxySession(token, episode_key, root_url, headers=headers)
        with self._tokens_lock:
            self._hls[token] = sess
        return f"http://127.0.0.1:{self.port}/hls/{token}/manifest.m3u8"

    def unregister_hls(self, episode_key: str = "") -> int:
        freed = 0
        to_clean: list[HlsProxySession] = []
        with self._tokens_lock:
            drop = [
                t
                for t, h in self._hls.items()
                if (not episode_key) or h.episode_key == episode_key
            ]
            for t in drop:
                to_clean.append(self._hls.pop(t))
        for h in to_clean:
            freed += h.cleanup()
        return freed

    def get_hls(self, token: str) -> HlsProxySession | None:
        with self._tokens_lock:
            return self._hls.get(token)

    def stop(self) -> None:
        self.unregister_hls("")
        shutil.rmtree(HLS_TEMP_ROOT, ignore_errors=True)
        self.shutdown()
        self.server_close()
