"""Normal One Piece episode catalog & server resolver backed by animesuge.cz."""

from __future__ import annotations

import html as htmllib
import re
import threading
import time
from typing import Any

import requests

from .config import ARTWORK_CACHE_DIR, USER_AGENT
from .database import Database

ANIME_ID = "1642"
SERIES_URL = "https://animesuge.cz/anime/one-piece-odmau"
EPISODE_LIST_URL = f"https://animesuge.cz/ajax/episode/list/{ANIME_ID}"
SERVER_LIST_URL = "https://animesuge.cz/ajax/server/list"
SERVER_GET_URL = "https://animesuge.cz/ajax/server"
MAPPER_API_BASE = "https://mapper.nekostream.site/api/mal"
BACKDROP_URL = "https://image.tmdb.org/t/p/original/a6ptrTUH1c5OdWanjyYtAkOuYD0.jpg"
SERIES_DESC = (
    "Barely surviving in a barrel after passing through a terrible whirlpool at sea, "
    "carefree Monkey D. Luffy ends up aboard a ship under attack by fearsome pirates — "
    "and sets sail to become King of the Pirates."
)

_EP_TAG_RE = re.compile(
    r'<a\b[^>]*data-id="([^"]+)"[^>]*title="([^"]*)"[^>]*'
    r'data-mal="([^"]*)"[^>]*data-timestamp="([^"]*)"[^>]*'
    r'data-slug="([^"]+)"[^>]*data-sub="([^"]*)"[^>]*'
    r'data-dub="([^"]*)"[^>]*data-ids="([^"]+)"',
    re.S,
)


def parse_episode_list_html(fragment: str) -> list[dict[str, Any]]:
    """Parse animesuge.cz /ajax/episode/list/1642 HTML fragment into episode dicts."""
    episodes: list[dict[str, Any]] = []
    seen_nums: set[float] = set()
    for m in _EP_TAG_RE.finditer(fragment):
        ep_id, raw_title, mal, ts, slug, sub_flag, dub_flag, data_ids = m.groups()
        try:
            num = float(slug)
        except ValueError:
            continue
        if num in seen_nums:
            continue
        seen_nums.add(num)
        num_label = str(int(num)) if num.is_integer() else f"{num:g}"
        title = htmllib.unescape(raw_title).strip() or f"Episode {num_label}"
        episodes.append(
            {
                "number": num,
                "number_label": num_label,
                "id": ep_id,
                "title": title,
                "mal_id": mal or "21",
                "timestamp": ts,
                "has_sub": sub_flag == "1",
                "has_dub": dub_flag == "1",
                "data_ids": data_ids,
                "page_url": f"{SERIES_URL}/ep-{num_label}",
            }
        )
    episodes.sort(key=lambda e: e["number"])
    return episodes


def parse_server_list_html(fragment: str) -> list[dict[str, str]]:
    """Parse animesuge.cz /ajax/server/list HTML into [{type, name, link_id}]."""
    out: list[dict[str, str]] = []
    for m_sec in re.finditer(r'data-type="(sub|dub)"(.*?)(?=data-type="|\Z)', fragment, re.S):
        kind = m_sec.group(1)
        body = m_sec.group(2)
        for lid, name in re.findall(r'data-link-id="([^"]+)"[^>]*>\s*<div><span>([^<]+)</span>', body):
            out.append({"type": kind, "name": htmllib.unescape(name).strip(), "link_id": lid})
    return out


class NormalOnePieceService:
    """Fetches normal One Piece episodes, embed servers, and KiwiSub download links."""

    def __init__(self, db: Database) -> None:
        self.db = db
        self._local = threading.local()

    def _session(self) -> requests.Session:
        sess = getattr(self._local, "session", None)
        if sess is None:
            sess = requests.Session()
            sess.headers.update(
                {
                    "User-Agent": USER_AGENT,
                    "X-Requested-With": "XMLHttpRequest",
                    "Referer": f"{SERIES_URL}/ep-1",
                }
            )
            self._local.session = sess
        return sess

    def _cache_backdrop(self) -> str:
        dest = ARTWORK_CACHE_DIR / "normal_onepiece_backdrop.jpg"
        if dest.exists() and dest.stat().st_size > 2000:
            return dest.as_uri()
        try:
            r = requests.get(BACKDROP_URL, headers={"User-Agent": USER_AGENT}, timeout=15.0)
            if r.status_code == 200 and r.content:
                tmp = dest.with_suffix(".jpg.tmp")
                tmp.write_bytes(r.content)
                tmp.replace(dest)
                return dest.as_uri()
        except Exception:
            pass
        return BACKDROP_URL

    def load_cached(self) -> dict[str, Any] | None:
        cached = self.db.get_cache("normal_op_v1")
        if isinstance(cached, dict) and cached.get("episodes"):
            return cached
        return None

    def refresh(self, force: bool = False, timeout: float = 20.0) -> dict[str, Any]:
        if not force:
            cached = self.db.get_cache("normal_op_v1", max_age_sec=6 * 3600.0)
            if isinstance(cached, dict) and cached.get("episodes"):
                return cached
        sess = self._session()
        resp = sess.get(EPISODE_LIST_URL, timeout=timeout)
        resp.raise_for_status()
        data = resp.json()
        fragment = str(data.get("result") or "")
        episodes = parse_episode_list_html(fragment)
        if not episodes:
            raise ValueError("animesuge.cz returned an empty One Piece episode list")

        dub_count = sum(1 for e in episodes if e["has_dub"])
        sub_count = sum(1 for e in episodes if e["has_sub"])
        info = {
            "title": "ONE PIECE",
            "series_url": SERIES_URL,
            "description": SERIES_DESC,
            "backdrop_url": BACKDROP_URL,
            "backdrop_local": self._cache_backdrop(),
            "total_episodes": len(episodes),
            "dub_count": dub_count,
            "sub_count": sub_count,
            "latest_label": episodes[-1]["number_label"],
        }
        payload = {"info": info, "episodes": episodes, "updated_at": time.time()}
        self.db.set_cache("normal_op_v1", payload)
        return payload

    def fetch_servers(self, episode: dict[str, Any], timeout: float = 15.0) -> list[dict[str, str]]:
        sess = self._session()
        resp = sess.get(
            SERVER_LIST_URL,
            params={"servers": episode["data_ids"]},
            headers={"Referer": episode["page_url"]},
            timeout=timeout,
        )
        resp.raise_for_status()
        fragment = str(resp.json().get("result") or "")
        return parse_server_list_html(fragment)

    def resolve_server_url(
        self, episode: dict[str, Any], link_id: str, timeout: float = 15.0
    ) -> dict[str, Any]:
        sess = self._session()
        resp = sess.get(
            SERVER_GET_URL,
            params={"get": link_id},
            headers={"Referer": episode["page_url"]},
            timeout=timeout,
        )
        resp.raise_for_status()
        res = resp.json().get("result") or {}
        url = str(res.get("url") or "")
        if not url.startswith(("http://", "https://")):
            raise ValueError("Server did not return a playable stream URL")
        return {"url": url, "skip_data": res.get("skip_data") or {}}

    def fetch_kiwisub_downloads(
        self, episode: dict[str, Any], timeout: float = 10.0
    ) -> list[dict[str, str]]:
        mal = str(episode.get("mal_id") or "21")
        slug = str(episode.get("number_label") or "")
        ts = str(episode.get("timestamp") or "")
        if not (mal and slug and ts):
            return []
        url = f"{MAPPER_API_BASE}/{mal}/{slug}/{ts}"
        try:
            r = requests.get(
                url,
                headers={"User-Agent": USER_AGENT, "Referer": "https://animesuge.cz/"},
                timeout=timeout,
            )
            if r.status_code != 200:
                return []
            data = r.json()
            kiwi = (data.get("Kiwi") or {}).get("sub") or {}
            dl_map = kiwi.get("download") or {}
            out: list[dict[str, str]] = []
            for q in ("1080p", "720p", "480p", "360p"):
                link = dl_map.get(q)
                if isinstance(link, str) and link.startswith(("http://", "https://")):
                    out.append({"quality": q, "url": link})
            for q, link in dl_map.items():
                if q not in ("1080p", "720p", "480p", "360p") and isinstance(link, str) and link.startswith(("http://", "https://")):
                    out.append({"quality": str(q), "url": link})
            return out
        except Exception:
            return []
