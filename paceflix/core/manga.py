"""One Piece manga client restricted to atsu.moe/manga/sVC2A."""

from __future__ import annotations

from datetime import datetime, timezone
import json
import re
import shutil
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from typing import Any, Callable

import requests

from .config import CACHE_DIR, USER_AGENT
from .database import Database

MANGA_ID = "sVC2A"
MANGA_PAGE_URL = f"https://atsu.moe/manga/{MANGA_ID}"
ALL_CHAPTERS_URL = f"https://atsu.moe/api/manga/allChapters?mangaId={MANGA_ID}"
READ_CHAPTER_URL = "https://atsu.moe/api/read/chapter"
CDN_BASE = "https://cdn.atsu.moe"
MANGA_CACHE_DIR = CACHE_DIR / "manga"
MANGA_CACHE_DIR.mkdir(parents=True, exist_ok=True)


def _cdn_url(rel: str | None) -> str:
    if not rel:
        return ""
    s = str(rel).strip()
    if s.startswith("http://") or s.startswith("https://"):
        return s
    if s.startswith("/static/"):
        return f"{CDN_BASE}{s}"
    if s.startswith("static/"):
        return f"{CDN_BASE}/{s}"
    if s.startswith("/"):
        return f"{CDN_BASE}/static{s}"
    return f"{CDN_BASE}/static/{s}"


def parse_manga_page_html(html: str) -> dict[str, Any]:
    """Parse window.mangaPage metadata from https://atsu.moe/manga/sVC2A."""
    m = re.search(r"window\.mangaPage\s*=\s*(.*?);\s*</script>", html, re.S)
    if not m:
        raise ValueError("Could not locate mangaPage JSON in atsu.moe HTML")
    raw = json.loads(m.group(1))
    mp = raw.get("mangaPage") if isinstance(raw, dict) else None
    if not isinstance(mp, dict):
        raise ValueError("Unexpected mangaPage payload structure")
    if mp.get("id") and mp["id"] != MANGA_ID:
        raise ValueError(f"Unexpected manga ID: {mp['id']} (restricted to {MANGA_ID})")

    poster_obj = mp.get("poster") or {}
    banner_obj = mp.get("banner") or {}
    scanlators: dict[str, str] = {}
    for sc in mp.get("scanlators") or []:
        if isinstance(sc, dict) and sc.get("id"):
            scanlators[str(sc["id"])] = str(sc.get("name") or "Unknown")

    authors = [str(a.get("name") or a) if isinstance(a, dict) else str(a) for a in (mp.get("authors") or [])]
    genres = [str(g.get("name") or g) if isinstance(g, dict) else str(g) for g in (mp.get("genres") or [])]

    raw_rel = mp.get("released")
    released_year = ""
    if isinstance(raw_rel, (int, float)) and raw_rel > 10000:
        released_year = str(datetime.fromtimestamp(raw_rel / 1000.0, tz=timezone.utc).year)
    elif isinstance(raw_rel, str) and raw_rel.strip():
        if raw_rel.strip().isdigit() and len(raw_rel.strip()) >= 10:
            released_year = str(datetime.fromtimestamp(int(raw_rel.strip()) / 1000.0, tz=timezone.utc).year)
        else:
            released_year = raw_rel.strip()

    return {
        "id": MANGA_ID,
        "url": MANGA_PAGE_URL,
        "title": str(mp.get("title") or "ONE PIECE"),
        "synopsis": str(mp.get("synopsis") or "").strip(),
        "status": str(mp.get("status") or ""),
        "released": released_year,
        "authors": authors,
        "genres": genres,
        "poster_url": _cdn_url(poster_obj.get("image") or poster_obj.get("largeImage") or ""),
        "banner_url": _cdn_url(banner_obj.get("url") or ""),
        "total_chapters": int(mp.get("distinctChapterCount") or mp.get("totalChapterCount") or 0),
        "scanlators": scanlators,
    }


def parse_chapters_payload(
    data: dict[str, Any], scanlators: dict[str, str] | None = None
) -> list[dict[str, Any]]:
    """Deduplicate and normalize chapter entries, preferring official releases."""
    sc_map = scanlators or {}
    raw_chs = data.get("chapters") or []
    grouped: dict[float, list[dict[str, Any]]] = {}

    for ch in raw_chs:
        if not isinstance(ch, dict) or not ch.get("id"):
            continue
        try:
            num = float(ch.get("number"))
        except (TypeError, ValueError):
            continue
        sc_id = str(ch.get("scanlationMangaId") or "")
        entry = {
            "id": str(ch["id"]),
            "number": num,
            "number_label": str(int(num)) if num.is_integer() else f"{num:g}",
            "title": str(ch.get("title") or f"Chapter {int(num) if num.is_integer() else num}").strip(),
            "page_count": int(ch.get("pageCount") or 0),
            "official": bool(ch.get("official")),
            "scanlator_id": sc_id,
            "scanlator_name": sc_map.get(sc_id, "Official" if ch.get("official") else "Scan"),
            "created_at": int(ch.get("createdAt") or 0),
        }
        grouped.setdefault(num, []).append(entry)

    # Prefer official -> Alpha primary group -> most pages -> newest upload
    primary_sc = "cmgzkjxs70k8hm191srm4qxf9"
    out: list[dict[str, Any]] = []
    for num in sorted(grouped.keys()):
        cands = grouped[num]
        cands.sort(
            key=lambda c: (
                0 if c["official"] else 1,
                0 if c["scanlator_id"] == primary_sc else 1,
                -c["page_count"],
                -c["created_at"],
            )
        )
        best = dict(cands[0])
        best["chapter_url"] = f"https://atsu.moe/read/{MANGA_ID}/{best['id']}"
        out.append(best)
    return out


def parse_read_chapter_payload(data: dict[str, Any]) -> list[dict[str, Any]]:
    rc = data.get("readChapter") if isinstance(data, dict) else None
    if not isinstance(rc, dict):
        raise ValueError("Unexpected readChapter payload")
    pages: list[dict[str, Any]] = []
    for idx, p in enumerate(rc.get("pages") or []):
        if not isinstance(p, dict) or not p.get("image"):
            continue
        w = int(p.get("width") or 0)
        h = int(p.get("height") or 0)
        ar = float(p.get("aspectRatio") or ((w / h) if (w > 0 and h > 0) else 0.667))
        pages.append(
            {
                "index": idx,
                "number": int(p.get("number") if p.get("number") is not None else idx),
                "url": _cdn_url(p["image"]),
                "width": w,
                "height": h,
                "aspect_ratio": round(ar, 5),
                "spread_start": bool(p.get("spreadStart")),
            }
        )
    return pages


class MangaService:
    """Fetches and caches One Piece manga metadata, chapters, and pages from atsu.moe."""

    def __init__(
        self,
        db: Database,
        on_page_ready: Callable[[str, int, str], None] | None = None,
    ) -> None:
        self.db = db
        self._on_page_ready = on_page_ready
        self._local = threading.local()
        self._pool = ThreadPoolExecutor(max_workers=4, thread_name_prefix="paceflix-manga")
        self._lock = threading.Lock()
        self._in_flight: set[str] = set()
        self._closed = False

    def _session(self) -> requests.Session:
        sess = getattr(self._local, "session", None)
        if sess is None:
            sess = requests.Session()
            sess.headers.update({"User-Agent": USER_AGENT, "Referer": f"{MANGA_PAGE_URL}"})
            self._local.session = sess
        return sess

    def load_cached(self) -> dict[str, Any] | None:
        cached = self.db.get_cache("manga_onepiece_v1")
        if isinstance(cached, dict) and cached.get("info") and cached.get("chapters"):
            return cached
        return None

    def refresh(self, force: bool = False, timeout: float = 20.0) -> dict[str, Any]:
        if not force:
            cached = self.db.get_cache("manga_onepiece_v1", max_age_sec=6 * 3600.0)
            if isinstance(cached, dict) and cached.get("info") and cached.get("chapters"):
                return cached
        sess = self._session()
        resp = sess.get(MANGA_PAGE_URL, timeout=timeout)
        resp.raise_for_status()
        info = parse_manga_page_html(resp.text)

        ch_resp = sess.get(ALL_CHAPTERS_URL, timeout=timeout)
        ch_resp.raise_for_status()
        chapters = parse_chapters_payload(ch_resp.json(), info.get("scanlators"))
        if not chapters:
            raise ValueError("atsu.moe returned an empty chapter list")

        # Keep local banner/poster cached for instant UI rendering
        info["banner_local"] = self._cache_static_image("banner", info.get("banner_url") or "")
        info["poster_local"] = self._cache_static_image("poster", info.get("poster_url") or "")
        info["total_chapters"] = len(chapters)

        payload = {"info": info, "chapters": chapters, "updated_at": time.time()}
        self.db.set_cache("manga_onepiece_v1", payload)
        return payload

    def _cache_static_image(self, kind: str, url: str) -> str:
        if not url:
            return ""
        ext = ".jpg"
        low = url.lower()
        if ".webp" in low:
            ext = ".webp"
        elif ".png" in low:
            ext = ".png"
        dest = MANGA_CACHE_DIR / f"onepiece_{kind}{ext}"
        if dest.exists() and dest.stat().st_size > 1000:
            return dest.as_uri()
        try:
            r = self._session().get(url, timeout=15.0)
            if r.status_code == 200 and r.content:
                tmp = dest.with_suffix(ext + ".tmp")
                tmp.write_bytes(r.content)
                tmp.replace(dest)
                return dest.as_uri()
        except Exception:
            pass
        return url

    def fetch_chapter_pages(self, chapter_id: str, timeout: float = 20.0) -> list[dict[str, Any]]:
        ch_dir = MANGA_CACHE_DIR / chapter_id
        meta_path = ch_dir / "pages.json"
        if meta_path.exists():
            try:
                pages = json.loads(meta_path.read_text(encoding="utf-8"))
                if isinstance(pages, list) and pages:
                    return self._annotate_local_pages(chapter_id, pages)
            except Exception:
                pass

        sess = self._session()
        resp = sess.get(
            READ_CHAPTER_URL,
            params={"mangaId": MANGA_ID, "chapterId": chapter_id},
            headers={"Referer": f"https://atsu.moe/read/{MANGA_ID}/{chapter_id}"},
            timeout=timeout,
        )
        resp.raise_for_status()
        pages = parse_read_chapter_payload(resp.json())
        if not pages:
            raise ValueError("No pages returned for this chapter")
        ch_dir.mkdir(parents=True, exist_ok=True)
        tmp = meta_path.with_suffix(".json.tmp")
        tmp.write_text(json.dumps(pages), encoding="utf-8")
        tmp.replace(meta_path)
        return self._annotate_local_pages(chapter_id, pages)

    def _page_dest(self, chapter_id: str, idx: int, url: str) -> Path:
        ext = ".webp"
        low = url.lower()
        if low.endswith(".jpg") or low.endswith(".jpeg"):
            ext = ".jpg"
        elif low.endswith(".png"):
            ext = ".png"
        return MANGA_CACHE_DIR / chapter_id / f"page_{idx:03d}{ext}"

    def _annotate_local_pages(
        self, chapter_id: str, pages: list[dict[str, Any]]
    ) -> list[dict[str, Any]]:
        out: list[dict[str, Any]] = []
        for p in pages:
            dest = self._page_dest(chapter_id, int(p["index"]), str(p["url"]))
            local_url = dest.as_uri() if (dest.exists() and dest.stat().st_size > 256) else ""
            out.append({**p, "local_url": local_url, "loading": not bool(local_url)})
        return out

    def prefetch_pages(self, chapter_id: str, pages: list[dict[str, Any]], start_idx: int = 0) -> None:
        """Download chapter pages starting from start_idx so reading feels instant."""
        if self._closed:
            return
        ordered = sorted(
            pages,
            key=lambda p: (0 if int(p["index"]) >= start_idx else 1, abs(int(p["index"]) - start_idx)),
        )
        for p in ordered:
            idx = int(p["index"])
            url = str(p["url"])
            dest = self._page_dest(chapter_id, idx, url)
            if dest.exists() and dest.stat().st_size > 256:
                continue
            key = f"{chapter_id}:{idx}"
            with self._lock:
                if key in self._in_flight:
                    continue
                self._in_flight.add(key)
            self._pool.submit(self._download_one_page, chapter_id, idx, url, dest, key)

    def _download_one_page(
        self, chapter_id: str, idx: int, url: str, dest: Path, key: str
    ) -> None:
        try:
            dest.parent.mkdir(parents=True, exist_ok=True)
            sess = self._session()
            for attempt in range(2):
                if self._closed:
                    return
                try:
                    r = sess.get(
                        url,
                        headers={"Referer": f"https://atsu.moe/read/{MANGA_ID}/{chapter_id}"},
                        timeout=25.0,
                    )
                    if r.status_code == 200 and r.content and len(r.content) > 256:
                        tmp = dest.with_suffix(dest.suffix + ".tmp")
                        tmp.write_bytes(r.content)
                        tmp.replace(dest)
                        if self._on_page_ready:
                            self._on_page_ready(chapter_id, idx, dest.as_uri())
                        return
                except Exception:
                    if attempt == 0:
                        time.sleep(0.35)
            if self._on_page_ready:
                self._on_page_ready(chapter_id, idx, "")
        finally:
            with self._lock:
                self._in_flight.discard(key)

    def clear_pages_cache(self) -> int:
        freed = 0
        if not MANGA_CACHE_DIR.exists():
            return 0
        for p in MANGA_CACHE_DIR.iterdir():
            if p.is_dir():
                for f in p.rglob("*"):
                    if f.is_file():
                        try:
                            freed += f.stat().st_size
                        except OSError:
                            pass
                shutil.rmtree(p, ignore_errors=True)
        return freed

    def shutdown(self) -> None:
        self._closed = True
        self._pool.shutdown(wait=False, cancel_futures=True)
