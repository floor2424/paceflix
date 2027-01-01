"""Localhost HTTP/1.1 Range server streaming sparse EpisodeStream files to QtMultimedia."""

from __future__ import annotations

import re
import secrets
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any

from .downloader import EpisodeStream

READ_SLICE = 256 * 1024  # 256 KiB per write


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
            # Suffix range bytes=-N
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
                    # Prioritize current + next few chunks for smooth playback
                    ahead = [chunk_idx + i for i in range(4) if chunk_idx + i < stream.num_chunks]
                    # Only bump sequential cursor for non-tiny tail seeks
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

    def stop(self) -> None:
        self.shutdown()
        self.server_close()
