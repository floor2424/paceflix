"""Asynchronous disk-cached image downloader for One Pace backdrops and episode stills."""

from __future__ import annotations

import hashlib
import os
import threading
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from typing import Callable

import requests

from .config import ARTWORK_CACHE_DIR, USER_AGENT


def _cache_filename(url: str) -> str:
    digest = hashlib.sha1(url.encode("utf-8")).hexdigest()
    lower = url.lower().split("?", 1)[0]
    ext = ".jpg"
    for cand in (".png", ".webp", ".jpeg", ".jpg"):
        if lower.endswith(cand):
            ext = cand
            break
    return f"{digest}{ext}"


class ArtworkCache:
    def __init__(
        self,
        cache_dir: Path = ARTWORK_CACHE_DIR,
        on_ready: Callable[[str, str], None] | None = None,
        max_workers: int = 4,
    ) -> None:
        self.cache_dir = Path(cache_dir)
        self.cache_dir.mkdir(parents=True, exist_ok=True)
        self._on_ready = on_ready
        self._executor = ThreadPoolExecutor(max_workers=max_workers, thread_name_prefix="paceflix-art")
        self._lock = threading.Lock()
        self._inflight: set[str] = set()
        self._failed: set[str] = set()
        self._session = requests.Session()
        self._session.headers.update({"User-Agent": USER_AGENT})

    def get_local_url(self, remote_url: str, prefetch: bool = True) -> str:
        """Return file:// URL immediately if cached; otherwise queue async fetch and return ''."""
        if not remote_url:
            return ""
        if remote_url.startswith("file://"):
            return remote_url
        dest = self.cache_dir / _cache_filename(remote_url)
        if dest.exists() and dest.stat().st_size > 0:
            return dest.as_uri()
        if prefetch:
            self._queue(remote_url, dest)
        return ""

    def _queue(self, remote_url: str, dest: Path) -> None:
        with self._lock:
            if remote_url in self._inflight or remote_url in self._failed:
                return
            self._inflight.add(remote_url)
        self._executor.submit(self._download, remote_url, dest)

    def _download(self, remote_url: str, dest: Path) -> None:
        tmp = dest.with_suffix(dest.suffix + ".tmp")
        try:
            resp = self._session.get(remote_url, timeout=20.0)
            if resp.status_code != 200 or not resp.content:
                raise RuntimeError(f"HTTP {resp.status_code}")
            tmp.write_bytes(resp.content)
            os.replace(tmp, dest)
            if self._on_ready:
                self._on_ready(remote_url, dest.as_uri())
        except Exception:
            try:
                if tmp.exists():
                    tmp.unlink()
            except OSError:
                pass
            with self._lock:
                self._failed.add(remote_url)
        finally:
            with self._lock:
                self._inflight.discard(remote_url)

    def shutdown(self) -> None:
        self._executor.shutdown(wait=False, cancel_futures=True)
