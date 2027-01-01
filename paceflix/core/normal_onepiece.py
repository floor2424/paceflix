"""Normal One Piece catalog & native HLS stream resolver backed by miruro.cx."""

from __future__ import annotations

import json
import threading
import time
from typing import Any

import requests

from .config import ARTWORK_CACHE_DIR, USER_AGENT
from .database import Database

SERIES_ID = "o8FU9Se7l1zWPEIo28kel7S1tthb6ldF"
SERIES_URL = f"https://miruro.cx/watch/{SERIES_ID}/one-piece"
DATA_JSON_URL = f"{SERIES_URL}/__data.json"
CACHE_KEY = "normal_op_miruro_v1"

# Reliable H.264/AAC HLS providers ranked first (plays natively in QtMultimedia everywhere)
_PROVIDER_RANK = {"bee": 0, "hop": 1, "sun": 2}
_SERVER_RANK = {"vidstream-1": 0, "hd-2": 1, "vidplay": 2, "cat": 0, "vid": 0}


def _unflatten_devalue(arr: list[Any]) -> Any:
    """Decode a SvelteKit devalue-flattened JSON array into plain Python objects."""
    memo: dict[int, Any] = {}

    def _rev(idx: Any) -> Any:
        if isinstance(idx, bool) or not isinstance(idx, int):
            return idx
        if idx < 0 or idx >= len(arr):
            return None
        if idx in memo:
            return memo[idx]
        val = arr[idx]
        if isinstance(val, list):
            if (
                val
                and isinstance(val[0], str)
                and val[0] in ("Date", "Set", "Map", "RegExp", "BigInt", "URL")
            ):
                res = val[1] if len(val) > 1 else None
                memo[idx] = res
                return res
            out_list: list[Any] = []
            memo[idx] = out_list
            for item in val:
                out_list.append(_rev(item))
            return out_list
        if isinstance(val, dict):
            out_dict: dict[str, Any] = {}
            memo[idx] = out_dict
            for k, v in val.items():
                out_dict[k] = _rev(v)
            return out_dict
        return val

    return _rev(0) if arr else None


def parse_miruro_ndjson(raw_bytes: bytes) -> dict[str, Any]:
    """Decode Miruro's SvelteKit NDJSON stream into media, episodes, and stream tracks.

    Splits strictly on '\\n' (not str.splitlines()) because episode descriptions can
    contain U+2028/U+2029 line separator characters inside JSON strings.
    """
    text = raw_bytes.decode("utf-8", errors="replace")
    lines = [ln for ln in text.split("\n") if ln.strip()]
    if not lines:
        raise ValueError("Empty response from miruro.cx")

    first = json.loads(lines[0])
    nodes = first.get("nodes") or []
    media: dict[str, Any] = {}
    if len(nodes) > 1 and isinstance(nodes[1], dict) and nodes[1].get("data"):
        n1 = _unflatten_devalue(nodes[1]["data"])
        if isinstance(n1, dict) and isinstance(n1.get("media"), dict):
            media = n1["media"]

    episodes_raw: list[dict[str, Any]] = []
    tracks_raw: list[dict[str, Any]] = []
    for ln in lines[1:]:
        try:
            obj = json.loads(ln)
        except Exception:
            continue
        if not isinstance(obj, dict) or obj.get("type") != "chunk":
            continue
        cid = obj.get("id")
        dec = _unflatten_devalue(obj.get("data") or [])
        if cid == 4 and isinstance(dec, dict) and isinstance(dec.get("episodes"), list):
            episodes_raw = dec["episodes"]
        elif cid == 5 and isinstance(dec, dict) and isinstance(dec.get("tracks"), list):
            tracks_raw = dec["tracks"]

    return {"media": media, "episodes": episodes_raw, "tracks": tracks_raw}


def _extract_skip_times(skip_list: list[dict[str, Any]] | None) -> dict[str, float | None]:
    intro_start: float | None = None
    intro_end: float | None = None
    outro_start: float | None = None
    outro_end: float | None = None
    for item in skip_list or []:
        if not isinstance(item, dict):
            continue
        kind = str(item.get("kind") or "").lower()
        s = item.get("start")
        e = item.get("end")
        if s is None or e is None:
            continue
        try:
            sf, ef = float(s), float(e)
        except (TypeError, ValueError):
            continue
        if ef <= sf + 2.0:
            continue
        if kind == "intro" and intro_start is None:
            intro_start, intro_end = sf, ef
        elif kind == "outro" and outro_start is None:
            outro_start, outro_end = sf, ef
    return {
        "intro_start": intro_start,
        "intro_end": intro_end,
        "outro_start": outro_start,
        "outro_end": outro_end,
    }


def parse_episode_streams(tracks: list[dict[str, Any]]) -> dict[str, Any]:
    """Flatten Miruro tracks into playable HLS servers, skip times, and subtitles."""
    servers: list[dict[str, Any]] = []
    subs_by_key: dict[str, dict[str, Any]] = {}
    best_skip: dict[str, float | None] = {
        "intro_start": None,
        "intro_end": None,
        "outro_start": None,
        "outro_end": None,
    }

    for tr in tracks or []:
        if not isinstance(tr, dict):
            continue
        raw_track = str(tr.get("track") or "").lower()
        if raw_track == "dub":
            audio_type = "dub"
        elif raw_track == "ssub":
            audio_type = "sub"
        elif raw_track == "sub":
            audio_type = "hardsub"
        else:
            continue

        for prov in tr.get("providers") or []:
            if not isinstance(prov, dict):
                continue
            prov_name = str(prov.get("provider") or "").lower()
            skips = _extract_skip_times(prov.get("skipTimes"))
            if best_skip["intro_start"] is None and skips["intro_start"] is not None:
                best_skip = dict(skips)

            # Grab first server headers for this provider so its subtitle CDN accepts our request
            prov_hdrs: dict[str, str] = {}
            for _s in prov.get("servers") or []:
                if isinstance(_s, dict) and isinstance(_s.get("headers"), dict) and _s["headers"]:
                    prov_hdrs = {str(k): str(v) for k, v in _s["headers"].items() if k and v}
                    break

            # Collect subtitles (primarily for softsub 'sub' track)
            prov_subs: list[dict[str, Any]] = []
            for sub in prov.get("subtitles") or []:
                if not isinstance(sub, dict):
                    continue
                f_url = str(sub.get("file") or "")
                if not f_url.startswith(("http://", "https://")):
                    continue
                lang = str(sub.get("language") or "").lower()
                label = str(sub.get("label") or lang or "Subtitle").strip()
                fmt = str(sub.get("format") or "vtt").lower()
                sub_entry: dict[str, Any] = {
                    "id": f"miruro:{prov_name}:{lang}:{len(prov_subs)}",
                    "language": lang,
                    "label": label,
                    "url": f_url,
                    "format": fmt,
                    "headers": prov_hdrs,
                    "provider": prov_name,
                    "default": "1" if sub.get("default") else "0",
                    "_rank": _PROVIDER_RANK.get(prov_name, 9),
                }
                prov_subs.append(sub_entry)
                if audio_type == "sub" and (lang.startswith("en") or "english" in label.lower()):
                    dedupe_key = f"{prov_name}:{label}"
                    subs_by_key.setdefault(dedupe_key, sub_entry)

            for srv in prov.get("servers") or []:
                if not isinstance(srv, dict):
                    continue
                streams = srv.get("streams") or []
                hls_url = ""
                for st in streams:
                    if isinstance(st, dict) and str(st.get("url") or "").startswith(("http://", "https://")):
                        hls_url = str(st["url"])
                        break
                if not hls_url:
                    continue
                raw_name = str(srv.get("server") or prov_name or "Server").strip()
                short_name = raw_name if len(raw_name) <= 18 else (raw_name.split("-")[0] + " " + prov_name.upper())
                headers = srv.get("headers") if isinstance(srv.get("headers"), dict) else {}
                clean_hdrs = {str(k): str(v) for k, v in headers.items() if k and v}
                servers.append(
                    {
                        "id": f"{audio_type}:{prov_name}:{raw_name}",
                        "audio_type": "sub" if audio_type == "hardsub" else audio_type,
                        "is_hardsub": audio_type == "hardsub",
                        "provider": prov_name,
                        "name": short_name,
                        "url": hls_url,
                        "headers": clean_hdrs,
                        "skip_times": skips,
                        "subtitles": prov_subs,
                        "_sort": (
                            0 if audio_type != "hardsub" else 1,
                            _PROVIDER_RANK.get(prov_name, 9),
                            _SERVER_RANK.get(raw_name.lower(), 5),
                        ),
                    }
                )

    servers.sort(key=lambda s: s["_sort"])
    for s in servers:
        s.pop("_sort", None)

    ordered_subs = sorted(subs_by_key.values(), key=lambda x: x.get("_rank", 9))
    for sub_e in ordered_subs:
        sub_e.pop("_rank", None)
    return {
        "servers": servers,
        "skip_times": best_skip,
        "subtitles": ordered_subs,
    }


def _normalize_episodes(
    episodes_raw: list[dict[str, Any]], dub_count: int
) -> list[dict[str, Any]]:
    out: list[dict[str, Any]] = []
    seen: set[float] = set()
    for e in episodes_raw:
        if not isinstance(e, dict):
            continue
        try:
            num = float(e.get("number"))
        except (TypeError, ValueError):
            continue
        if num in seen:
            continue
        seen.add(num)
        label = str(int(num)) if num.is_integer() else f"{num:g}"
        title = str(e.get("title") or f"Episode {label}").strip()
        dur = float(e.get("duration") or 1440.0)
        if dur <= 60.0:
            dur = 1440.0
        has_dub = (dub_count <= 0) or (num <= dub_count)
        out.append(
            {
                "number": num,
                "number_label": label,
                "id": str(e.get("id") or label),
                "title": title,
                "description": str(e.get("description") or "").strip(),
                "still_url": str(e.get("image") or ""),
                "air_date": str(e.get("airDate") or ""),
                "duration_sec": dur,
                "duration_label": f"{int(round(dur / 60.0))} min",
                "filler": bool(e.get("filler")),
                "has_sub": True,
                "has_dub": has_dub,
                "page_url": f"{SERIES_URL}?ep={label}&audio={'dub' if has_dub else 'sub'}",
            }
        )
    out.sort(key=lambda x: x["number"])
    return out


class NormalOnePieceService:
    """Fetches normal One Piece episodes, direct HLS streams, subtitles & skipTimes from miruro.cx."""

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
                    "Referer": SERIES_URL,
                }
            )
            self._local.session = sess
        return sess

    def _cache_backdrop(self, url: str) -> str:
        if not url:
            return ""
        dest = ARTWORK_CACHE_DIR / "normal_onepiece_backdrop.jpg"
        if dest.exists() and dest.stat().st_size > 2000:
            return dest.as_uri()
        try:
            r = requests.get(url, headers={"User-Agent": USER_AGENT}, timeout=15.0)
            if r.status_code == 200 and r.content:
                tmp = dest.with_suffix(".jpg.tmp")
                tmp.write_bytes(r.content)
                tmp.replace(dest)
                return dest.as_uri()
        except Exception:
            pass
        return url

    def load_cached(self) -> dict[str, Any] | None:
        cached = self.db.get_cache(CACHE_KEY)
        if isinstance(cached, dict) and cached.get("episodes"):
            return cached
        return None

    def refresh(self, force: bool = False, timeout: float = 22.0) -> dict[str, Any]:
        if not force:
            cached = self.db.get_cache(CACHE_KEY, max_age_sec=6 * 3600.0)
            if isinstance(cached, dict) and cached.get("episodes"):
                return cached
        sess = self._session()
        resp = sess.get(DATA_JSON_URL, params={"ep": "1", "audio": "sub"}, timeout=timeout)
        resp.raise_for_status()
        parsed = parse_miruro_ndjson(resp.content)
        media = parsed["media"]
        ep_counts = media.get("episodeCounts") if isinstance(media.get("episodeCounts"), dict) else {}
        dub_count = int(ep_counts.get("dub") or 0)
        episodes = _normalize_episodes(parsed["episodes"], dub_count=dub_count)
        if not episodes:
            raise ValueError("miruro.cx returned an empty One Piece episode list")

        if dub_count <= 0:
            dub_count = sum(1 for e in episodes if e["has_dub"])

        backdrop_url = (
            str(media.get("backgroundImage") or "")
            or str(media.get("bannerImage") or "")
            or "https://image.tmdb.org/t/p/original/a6ptrTUH1c5OdWanjyYtAkOuYD0.jpg"
        )
        raw_desc = str(media.get("description") or "").split("\n\n*This includes")[0].strip()
        title_obj = media.get("title")
        title = (
            str(title_obj.get("english") or title_obj.get("romaji") or "ONE PIECE")
            if isinstance(title_obj, dict)
            else str(title_obj or "ONE PIECE")
        )
        info = {
            "title": title,
            "series_url": SERIES_URL,
            "description": raw_desc,
            "backdrop_url": backdrop_url,
            "backdrop_local": self._cache_backdrop(backdrop_url),
            "total_episodes": len(episodes),
            "dub_count": min(dub_count, len(episodes)),
            "sub_count": len(episodes),
            "latest_label": episodes[-1]["number_label"],
        }
        payload = {"info": info, "episodes": episodes, "updated_at": time.time()}
        self.db.set_cache(CACHE_KEY, payload)
        return payload

    def fetch_episode_streams(
        self, ep_num_label: str, audio_mode: str = "dub", timeout: float = 20.0
    ) -> dict[str, Any]:
        sess = self._session()
        resp = sess.get(
            DATA_JSON_URL,
            params={"ep": str(ep_num_label), "audio": "dub" if audio_mode == "dub" else "sub"},
            timeout=timeout,
        )
        resp.raise_for_status()
        parsed = parse_miruro_ndjson(resp.content)
        return parse_episode_streams(parsed["tracks"])

    def fetch_subtitle_text(
        self, url: str, headers: dict[str, str] | None = None, timeout: float = 15.0
    ) -> str:
        hdrs = {"User-Agent": USER_AGENT}
        for k, v in (headers or {}).items():
            if k and v:
                hdrs[str(k)] = str(v)
        r = self._session().get(url, headers=hdrs, timeout=timeout)
        r.raise_for_status()
        return r.content.decode("utf-8-sig", errors="replace")
