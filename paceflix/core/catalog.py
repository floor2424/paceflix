"""Catalog fetcher, parser, and link resolver for One Pace and Muhn Pace."""

from __future__ import annotations

import json
import re
from typing import Any
from urllib.parse import urljoin

import requests

from .config import (
    GDRIVE_DOWNLOAD_URL,
    GDRIVE_FOLDER_URL,
    MUHN_EXTRA_FOLDERS,
    MUHN_PACE_ROOT_FOLDER_ID,
    ONE_PACE_BASE,
    ONE_PACE_WATCH_URL,
    SLUG_TO_SAGA,
    USER_AGENT,
)
from .database import Database


def _clean_val(val: Any) -> Any:
    if val == "$undefined":
        return None
    return val


def _format_terms(obj: Any) -> str:
    if not isinstance(obj, dict):
        return ""
    terms = obj.get("terms") or []
    parts: list[str] = []
    for term in terms:
        if not isinstance(term, dict):
            continue
        if term.get("text"):
            parts.append(str(term["text"]))
        else:
            frm = _clean_val(term.get("from"))
            to = _clean_val(term.get("to"))
            if frm is not None and to is not None:
                parts.append(f"{frm}" if frm == to else f"{frm}-{to}")
            elif frm is not None:
                parts.append(f"{frm}")
    return ", ".join(parts)


def _abs_url(src: str | None) -> str:
    if not src or src == "$undefined":
        return ""
    if src.startswith("http://") or src.startswith("https://"):
        return src
    return urljoin(ONE_PACE_BASE, src)


def parse_duration_seconds(label: str) -> float:
    """Convert One Pace labels like '1 hr, 25 min' or '17 min' to seconds."""
    if not label:
        return 0.0
    total = 0.0
    m_hr = re.search(r"(\d+)\s*(?:hr|hour|h)", label, re.I)
    m_min = re.search(r"(\d+)\s*(?:min|m)", label, re.I)
    m_sec = re.search(r"(\d+)\s*(?:sec|s)", label, re.I)
    if m_hr:
        total += int(m_hr.group(1)) * 3600
    if m_min:
        total += int(m_min.group(1)) * 60
    if m_sec:
        total += int(m_sec.group(1))
    return total


def normalize_arc_key(name: str) -> str:
    """Normalize arc titles and Muhn Pace folder names for matching."""
    cleaned = re.sub(r"^\s*\d+[_\s.-]+", "", name.strip())
    return re.sub(r"[^a-z0-9]", "", cleaned.lower())


def parse_episode_number(filename: str, fallback: int) -> int:
    """Extract episode number from a Muhn Pace video filename."""
    stem = re.sub(r"\.(?:mp4|mkv|webm|mov)$", "", filename, flags=re.I)
    # Remove version suffixes like v2, [1080p], [En Dub], etc.
    stem = re.sub(r"\[[^\]]*\]", "", stem)
    stem = re.sub(r"\([^\)]*\)", "", stem)
    stem = re.sub(r"\s*v\d+\s*$", "", stem, flags=re.I).strip()
    m = re.search(r"(\d+)\s*$", stem)
    if m:
        return int(m.group(1))
    return fallback


def _extract_crc32(*values: str | None) -> str:
    for val in values:
        if not val:
            continue
        m = re.search(r"crc32=([0-9A-Fa-f]{8})", val)
        if m:
            return m.group(1).upper()
        m = re.search(r"\[([0-9A-Fa-f]{8})\]", val)
        if m:
            return m.group(1).upper()
    return ""


def _pick_torrent_entry(
    entries: list[dict[str, Any]], preferred_res: int
) -> dict[str, Any] | None:
    """Pick best torrent/magnet entry: prefer current, non-extended, matching preferred_res."""
    if not entries:
        return None
    usable = [e for e in entries if e.get("magnet_href")]
    if not usable:
        return None

    def _sort_key(e: dict[str, Any]) -> tuple[int, int, int, int]:
        is_current = 0 if e.get("status") == "current" else 1
        is_std = 0 if not e.get("cut") else 1
        res = int(e.get("resolution") or 0)
        if res == preferred_res:
            res_rank = 0
            res_dist = 0
        elif 0 < res <= preferred_res:
            res_rank = 1
            res_dist = preferred_res - res
        else:
            res_rank = 2
            res_dist = abs(res - preferred_res)
        return (is_current, is_std, res_rank, res_dist)

    return sorted(usable, key=_sort_key)[0]


def parse_onepace_watch_html(html: str) -> list[dict[str, Any]]:
    """Parse Next.js App Router RSC payload from onepace.net/en/watch."""
    decoder = json.JSONDecoder()
    timeline_data: dict[str, Any] | None = None

    for script_body in re.findall(r"<script[^>]*>(.*?)</script>", html, re.S):
        if "self.__next_f.push(" not in script_body or "timeline" not in script_body:
            continue
        m = re.match(r"\s*self\.__next_f\.push\(\[1,(\".*\")\]\)\s*;?\s*$", script_body, re.S)
        if not m:
            continue
        try:
            payload = json.loads(m.group(1))
        except Exception:
            continue
        idx = payload.find('{"data":')
        if idx == -1:
            continue
        try:
            obj, _ = decoder.raw_decode(payload[idx:])
        except Exception:
            continue
        timeline = (obj.get("data") or {}).get("timeline")
        if isinstance(timeline, dict) and isinstance(timeline.get("segments"), list):
            timeline_data = timeline
            break

    if timeline_data is None:
        raise ValueError("Could not locate One Pace timeline payload in HTML")

    arcs: list[dict[str, Any]] = []
    for order_idx, seg in enumerate(timeline_data["segments"]):
        slug = seg.get("slug") or f"arc-{order_idx}"
        title = seg.get("title") or slug
        special = bool(seg.get("special"))
        saga = "Specials" if special else SLUG_TO_SAGA.get(slug, "Other Arcs")

        backdrops = [
            _abs_url(b.get("src"))
            for b in (seg.get("backdrops") or [])
            if isinstance(b, dict) and _clean_val(b.get("src"))
        ]
        covers = [
            _abs_url(c.get("src"))
            for c in (seg.get("covers") or [])
            if isinstance(c, dict) and _clean_val(c.get("src"))
        ]
        backdrop_url = backdrops[0] if backdrops else (covers[0] if covers else "")

        arc_torrents: list[dict[str, Any]] = []
        arc_downloads_by_id: dict[str, dict[str, Any]] = {}
        for dl in (seg.get("downloads") or []):
            if not isinstance(dl, dict):
                continue
            dl_id = str(_clean_val(dl.get("id")) or "")
            mag = str(_clean_val(dl.get("magnetHref")) or "")
            tor = _abs_url(_clean_val(dl.get("torrentHref")))
            nyaa = str(_clean_val(dl.get("nyaaHref")) or "")
            res = _clean_val(dl.get("resolution"))
            entry = {
                "id": dl_id,
                "resolution": int(res) if res else 0,
                "cut": str(_clean_val(dl.get("cut")) or ""),
                "status": str(_clean_val(dl.get("status")) or "current"),
                "magnet_href": mag,
                "torrent_url": tor,
                "nyaa_url": nyaa,
                "size_label": str(_clean_val(dl.get("sizeLabel")) or ""),
                "is_batch": True,
            }
            if dl_id:
                arc_downloads_by_id[dl_id] = entry
            if nyaa or mag or tor:
                arc_torrents.append(entry)

        parts_out: list[dict[str, Any]] = []
        for part_idx, p in enumerate(seg.get("parts") or []):
            if not isinstance(p, dict):
                continue
            p_slug = p.get("slug") or f"{slug}-{part_idx + 1:02d}"
            p_num = int(p.get("part") or (part_idx + 1))
            p_title = p.get("title") or f"{title} {p_num:02d}"
            if p.get("titleRepeatsArc"):
                display_title = f"{title} {p_num:02d}"
            else:
                display_title = p_title

            stills = [
                _abs_url(st.get("src"))
                for st in (p.get("stills") or [])
                if isinstance(st, dict) and _clean_val(st.get("src"))
            ]

            dub_streams: dict[str, str] = {}
            cc_streams: dict[str, str] = {}
            sub_streams: dict[str, str] = {}
            for fg in (p.get("fileGroups") or []):
                if not isinstance(fg, dict):
                    continue
                dub_lang = _clean_val(fg.get("dub"))
                sub_lang = _clean_val(fg.get("sub"))
                sub_type = _clean_val(fg.get("sub_type"))
                items = fg.get("items") or []
                target: dict[str, str] | None = None
                if dub_lang == "en" and sub_lang is None:
                    target = dub_streams
                elif dub_lang == "en" and sub_type == "cc":
                    target = cc_streams
                elif sub_lang == "en" and dub_lang == "ja":
                    target = sub_streams
                if target is None:
                    continue
                for it in items:
                    if not isinstance(it, dict):
                        continue
                    res = _clean_val(it.get("resolution"))
                    href = _clean_val(it.get("href"))
                    if res and href:
                        target[str(int(res))] = str(href)

            # Parse torrent/magnet options (direct part magnet OR batchHref referencing arc.downloads)
            part_torrents: list[dict[str, Any]] = []
            for dl in (p.get("downloads") or []):
                if not isinstance(dl, dict):
                    continue
                res = _clean_val(dl.get("resolution"))
                cut = str(_clean_val(dl.get("cut")) or "")
                status = str(_clean_val(dl.get("status")) or "current")
                pd_href = str(_clean_val(dl.get("pixeldrainHref")) or "")
                size_label = str(_clean_val(dl.get("sizeLabel")) or "")
                mag = str(_clean_val(dl.get("magnetHref")) or "")
                tor = _abs_url(_clean_val(dl.get("torrentHref")))
                nyaa = str(_clean_val(dl.get("nyaaHref")) or "")
                batch_href = str(_clean_val(dl.get("batchHref")) or "")
                crc32 = _extract_crc32(pd_href, mag)
                is_batch = False
                if not mag and batch_href.startswith("#download-"):
                    batch_id = batch_href[len("#download-") :]
                    batch_dl = arc_downloads_by_id.get(batch_id)
                    if batch_dl:
                        mag = batch_dl.get("magnet_href") or ""
                        tor = tor or batch_dl.get("torrent_url") or ""
                        nyaa = nyaa or batch_dl.get("nyaa_url") or ""
                        is_batch = True
                if mag or tor or nyaa:
                    part_torrents.append(
                        {
                            "resolution": int(res) if res else 0,
                            "cut": cut,
                            "status": status,
                            "magnet_href": mag,
                            "torrent_url": tor,
                            "nyaa_url": nyaa,
                            "crc32": crc32,
                            "size_label": size_label,
                            "is_batch": is_batch,
                        }
                    )

            # Prefer plain English dub, keep cc if no plain dub exists
            final_dub = dub_streams if dub_streams else cc_streams
            duration_label = _clean_val(p.get("duration")) or ""
            parts_out.append(
                {
                    "slug": p_slug,
                    "episode_num": p_num,
                    "title": display_title,
                    "description": _clean_val(p.get("description")) or "",
                    "chapters": _format_terms(p.get("chapters")),
                    "episodes": _format_terms(p.get("episodes")),
                    "duration_label": duration_label,
                    "duration_sec": parse_duration_seconds(duration_label),
                    "still_url": stills[0] if stills else backdrop_url,
                    "dub_streams": final_dub,
                    "cc_streams": cc_streams,
                    "sub_streams": sub_streams,
                    "torrents": part_torrents,
                    "has_dub": bool(final_dub),
                    "has_sub": bool(sub_streams),
                    "is_cc": (not dub_streams and bool(cc_streams)),
                    "special": bool(p.get("special")),
                }
            )

        arcs.append(
            {
                "order": order_idx,
                "slug": slug,
                "title": title,
                "saga": saga,
                "special": special,
                "unfinished": bool(seg.get("unfinished")),
                "description": _clean_val(seg.get("description")) or "",
                "chapters": _format_terms(seg.get("chapters")),
                "episodes": _format_terms(seg.get("episodes")),
                "duration_label": _clean_val(seg.get("duration")) or "",
                "backdrop_url": backdrop_url,
                "backdrops": backdrops,
                "torrents": arc_torrents,
                "onepace_parts": parts_out,
            }
        )
    return arcs


def _extract_gdrive_ds3(html: str) -> Any:
    """Extract the AF_initDataCallback ds:3 JSON payload from a Drive folder page."""
    blocks = re.findall(r"AF_initDataCallback\((\{.*?\})\);", html, re.S)
    candidate_blocks: list[str] = []
    for block in blocks:
        if "key: 'ds:3'" in block or 'key:"ds:3"' in block:
            candidate_blocks.insert(0, block)
        elif "application/vnd.google-apps.folder" in block or "video/" in block:
            candidate_blocks.append(block)

    for block in candidate_blocks:
        idx = block.find("data:")
        if idx == -1:
            continue
        raw = block[idx + 5 :].strip()
        sc = raw.rfind(", sideChannel:")
        if sc != -1:
            raw = raw[:sc].strip()
        elif raw.endswith("}"):
            raw = raw[:-1].strip()
        try:
            return json.loads(raw)
        except Exception:
            continue
    return None


def _parse_gdrive_item(it: Any) -> dict[str, Any] | None:
    if not isinstance(it, list) or len(it) < 5 or not isinstance(it[4], str):
        return None
    mime = it[4]
    if not (mime == "application/vnd.google-apps.folder" or mime.startswith("video/")):
        return None

    serialized = json.dumps(it)
    m_id = re.search(r'\[\[null,\s*"([A-Za-z0-9_-]{20,60})"\]\]\]', serialized)
    if not m_id:
        m_id = re.search(r'\["([A-Za-z0-9_-]{25,60})",\s*"' + re.escape(mime) + r'"\]', serialized)
    if not m_id:
        return None
    item_id = m_id.group(1)

    strings: list[str] = []

    def _collect(node: Any) -> None:
        if isinstance(node, str):
            if (
                node
                and node != mime
                and node != item_id
                and not node.startswith("http")
                and node not in {"Drive", "Shared folder", "Shared", "Modified", "Video"}
                and len(node) < 220
            ):
                strings.append(node)
        elif isinstance(node, list):
            for child in node:
                _collect(child)

    _collect(it)

    name = ""
    if mime.startswith("video/"):
        for s in strings:
            if re.search(r"\.(?:mp4|mkv|webm|mov)$", s, re.I):
                name = s
                break
    if not name:
        # Folder names typically look like "16_Skypiea" or "[Muhn Pace] ..."
        for s in strings:
            if re.match(r"^\d+[_\s-]", s) or "muhn" in s.lower() or "pace" in s.lower():
                name = s
                break
    if not name:
        for s in strings:
            if s not in {"1", "0", "—", "Size not available"} and not re.match(
                r"^(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\s+\d+", s
            ):
                name = s
                break

    if not name:
        return None

    return {"id": item_id, "name": name, "mime": mime}


def parse_gdrive_folder_html(html: str) -> list[dict[str, Any]]:
    """Parse public Google Drive folder HTML into a list of {id, name, mime} items."""
    obj = _extract_gdrive_ds3(html)
    if obj is None:
        return []

    raw_items: list[Any] = []
    try:
        candidate = obj[27][7][0][0]
        if isinstance(candidate, list):
            raw_items = candidate
    except (IndexError, KeyError, TypeError):
        raw_items = []

    if not raw_items:
        # Defensive walk in case Google alters array depth
        def _walk(node: Any) -> None:
            if isinstance(node, list):
                if len(node) >= 5 and isinstance(node[4], str) and (
                    node[4] == "application/vnd.google-apps.folder"
                    or node[4].startswith("video/")
                ):
                    raw_items.append(node)
                    return
                for child in node:
                    _walk(child)

        _walk(obj)

    results: list[dict[str, Any]] = []
    seen_ids: set[str] = set()
    for item in raw_items:
        parsed = _parse_gdrive_item(item)
        if parsed and parsed["id"] not in seen_ids:
            seen_ids.add(parsed["id"])
            results.append(parsed)
    return results


def pick_best_stream(
    streams: dict[str, str], preferred_res: int
) -> tuple[str, int]:
    """Return (href, resolution) picking preferred_res or closest available."""
    if not streams:
        return "", 0
    available = sorted((int(k), v) for k, v in streams.items() if v)
    if not available:
        return "", 0
    # Prefer exact match, else highest resolution <= preferred_res, else lowest above
    for res, href in available:
        if res == preferred_res:
            return href, res
    below = [(res, href) for res, href in available if res <= preferred_res]
    if below:
        res, href = below[-1]
        return href, res
    res, href = available[0]
    return href, res


class VerificationRequiredError(RuntimeError):
    """Raised when One Pace requires human verification in a browser before redirecting."""

    def __init__(self, message: str, verify_url: str) -> None:
        super().__init__(message)
        self.verify_url = verify_url


class CatalogService:
    def __init__(self, db: Database) -> None:
        self.db = db
        self.session = requests.Session()
        self.session.headers.update({"User-Agent": USER_AGENT})

    def load_cached_arcs(self) -> list[dict[str, Any]]:
        cached = self.db.get_cache("onepace_arcs")
        if isinstance(cached, list):
            return cached
        return []

    def refresh_onepace_catalog(self, timeout: float = 25.0) -> list[dict[str, Any]]:
        resp = self.session.get(ONE_PACE_WATCH_URL, timeout=timeout)
        resp.raise_for_status()
        arcs = parse_onepace_watch_html(resp.text)
        self.db.set_cache("onepace_arcs", arcs)
        return arcs

    def refresh_muhn_root(
        self, arcs: list[dict[str, Any]], timeout: float = 20.0
    ) -> dict[str, dict[str, str]]:
        """Fetch Muhn Pace top-level Drive folder and map subfolders to One Pace arc slugs."""
        url = GDRIVE_FOLDER_URL.format(folder_id=MUHN_PACE_ROOT_FOLDER_ID)
        resp = self.session.get(url, timeout=timeout)
        resp.raise_for_status()
        items = parse_gdrive_folder_html(resp.text)

        arc_key_to_slug = {normalize_arc_key(a["title"]): a["slug"] for a in arcs}
        for a in arcs:
            arc_key_to_slug[normalize_arc_key(a["slug"])] = a["slug"]
        # Common Muhn Pace spelling variants
        aliases = {
            "postenieslobby": "post-enies-lobby",
            "postwar": "post-war",
            "fishmanisland": "fishman-island",
            "punkhazard": "punk-hazard",
            "thrillerbark": "thriller-bark",
            "wholecakeisland": "whole-cake-island",
            "sabaodyarchipelago": "sabaody-archipelago",
            "amazonlily": "amazon-lily",
            "impeldown": "impel-down",
            "returntosabaody": "return-to-sabaody",
        }
        arc_key_to_slug.update(aliases)

        mapped: dict[str, dict[str, str]] = {}
        for item in items:
            if item["mime"] != "application/vnd.google-apps.folder":
                continue
            key = normalize_arc_key(item["name"])
            slug = arc_key_to_slug.get(key)
            if not slug:
                # Substring fallback for slightly different folder names
                for a_key, a_slug in arc_key_to_slug.items():
                    if a_key and (a_key in key or key in a_key):
                        slug = a_slug
                        break
            if slug:
                self.db.save_muhn_folder_meta(slug, item["id"], item["name"])
                mapped[slug] = {"folder_id": item["id"], "folder_name": item["name"]}

        # Include standalone community-provided Muhn Pace arc folders (e.g. Enies Lobby)
        for extra_slug, (extra_id, extra_name) in MUHN_EXTRA_FOLDERS.items():
            if extra_slug not in mapped:
                self.db.save_muhn_folder_meta(extra_slug, extra_id, extra_name)
                mapped[extra_slug] = {"folder_id": extra_id, "folder_name": extra_name}
        return mapped

    def fetch_muhn_arc_files(
        self, arc_slug: str, folder_id: str, folder_name: str, timeout: float = 20.0
    ) -> list[dict[str, Any]]:
        """Fetch and cache video files inside a Muhn Pace Google Drive arc folder."""
        url = GDRIVE_FOLDER_URL.format(folder_id=folder_id)
        resp = self.session.get(url, timeout=timeout)
        resp.raise_for_status()
        items = parse_gdrive_folder_html(resp.text)

        videos: list[dict[str, Any]] = []
        subfolders: list[dict[str, Any]] = []
        for item in items:
            if item["mime"].startswith("video/"):
                videos.append(item)
            elif item["mime"] == "application/vnd.google-apps.folder":
                subfolders.append(item)

        # Handle occasional nested subfolders inside a Muhn Pace arc
        for sub in subfolders:
            try:
                sub_resp = self.session.get(
                    GDRIVE_FOLDER_URL.format(folder_id=sub["id"]), timeout=timeout
                )
                sub_resp.raise_for_status()
                for sub_item in parse_gdrive_folder_html(sub_resp.text):
                    if sub_item["mime"].startswith("video/"):
                        videos.append(sub_item)
            except Exception:
                continue

        files_out: list[dict[str, Any]] = []
        for idx, vid in enumerate(videos, start=1):
            ep_num = parse_episode_number(vid["name"], idx)
            files_out.append(
                {
                    "id": vid["id"],
                    "filename": vid["name"],
                    "episode_num": ep_num,
                    "mime": vid["mime"],
                    "download_url": GDRIVE_DOWNLOAD_URL.format(file_id=vid["id"]),
                }
            )
        files_out.sort(key=lambda x: (x["episode_num"], x["filename"]))
        self.db.save_muhn_folder_files(arc_slug, folder_id, folder_name, files_out)
        return files_out

    def build_arc_episodes(
        self,
        arc: dict[str, Any],
        muhn_files: list[dict[str, Any]],
        source_mode: str = "auto",
        preferred_res: int = 1080,
        show_sub_fallback: bool = True,
    ) -> list[dict[str, Any]]:
        """Build unified episode entries for an arc according to source_mode."""
        slug = arc["slug"]
        title = arc["title"]
        backdrop = arc.get("backdrop_url") or ""
        op_parts = arc.get("onepace_parts") or []
        op_by_num = {int(p["episode_num"]): p for p in op_parts}
        muhn_by_num = {int(f["episode_num"]): f for f in muhn_files}

        def _make_onepace_ep(p: dict[str, Any], audio_kind: str) -> dict[str, Any]:
            if audio_kind == "dub":
                href, res = pick_best_stream(p.get("dub_streams") or {}, preferred_res)
                available_res = sorted(int(k) for k in (p.get("dub_streams") or {}).keys())
                is_dub = True
                is_cc = bool(p.get("is_cc"))
                source_label = "One Pace CC" if is_cc else "One Pace Dub"
            else:
                href, res = pick_best_stream(p.get("sub_streams") or {}, preferred_res)
                available_res = sorted(int(k) for k in (p.get("sub_streams") or {}).keys())
                is_dub = False
                is_cc = False
                source_label = "One Pace Sub"
            ep_num = int(p["episode_num"])
            part_torrents = p.get("torrents") or []
            picked_tor = _pick_torrent_entry(part_torrents, preferred_res)
            return {
                "episode_key": f"onepace:{slug}:{ep_num:02d}",
                "arc_slug": slug,
                "arc_title": title,
                "episode_num": ep_num,
                "title": p["title"],
                "description": p.get("description") or arc.get("description") or "",
                "chapters": p.get("chapters") or "",
                "episodes": p.get("episodes") or "",
                "duration_label": p.get("duration_label") or "",
                "duration_sec": float(p.get("duration_sec") or 0.0),
                "still_url": p.get("still_url") or backdrop,
                "source": "onepace",
                "source_label": source_label,
                "audio_kind": audio_kind,
                "is_dub": is_dub,
                "resolution": res,
                "available_resolutions": available_res,
                "go_href": href,
                "streams": (p.get("dub_streams") if audio_kind == "dub" else p.get("sub_streams")) or {},
                "torrents": part_torrents,
                "has_magnet": bool(picked_tor and picked_tor.get("magnet_href")),
                "magnet_uri": (picked_tor or {}).get("magnet_href") or "",
                "torrent_url": (picked_tor or {}).get("torrent_url") or "",
                "nyaa_url": (picked_tor or {}).get("nyaa_url") or "",
                "torrent_crc32": (picked_tor or {}).get("crc32") or "",
                "torrent_is_batch": bool((picked_tor or {}).get("is_batch")),
                "torrent_size_label": (picked_tor or {}).get("size_label") or "",
                "torrent_res": int((picked_tor or {}).get("resolution") or 0),
                "gdrive_id": "",
                "direct_url": "",
                "filename": "",
            }

        def _make_muhn_ep(f: dict[str, Any]) -> dict[str, Any]:
            ep_num = int(f["episode_num"])
            matched = op_by_num.get(ep_num)
            # Only borrow One Pace episode synopsis/still when total counts are close
            counts_aligned = (
                bool(matched)
                and bool(op_parts)
                and len(muhn_files) == len(op_parts)
            )
            ep_title = (
                matched["title"]
                if (counts_aligned and matched)
                else f"{title} {ep_num:02d}"
            )
            return {
                "episode_key": f"muhn:{slug}:{ep_num:02d}",
                "arc_slug": slug,
                "arc_title": title,
                "episode_num": ep_num,
                "title": ep_title,
                "description": (
                    matched["description"]
                    if (counts_aligned and matched and matched.get("description"))
                    else arc.get("description") or ""
                ),
                "chapters": (matched["chapters"] if (counts_aligned and matched) else ""),
                "episodes": (matched["episodes"] if (counts_aligned and matched) else ""),
                "duration_label": (matched["duration_label"] if (counts_aligned and matched) else ""),
                "duration_sec": float(matched["duration_sec"]) if (counts_aligned and matched) else 0.0,
                "still_url": (matched["still_url"] if (counts_aligned and matched and matched.get("still_url")) else backdrop),
                "source": "muhn",
                "source_label": "Muhn Pace Dub",
                "audio_kind": "dub",
                "is_dub": True,
                "resolution": 1080,
                "available_resolutions": [1080],
                "go_href": "",
                "streams": {},
                "torrents": [],
                "has_magnet": False,
                "magnet_uri": "",
                "torrent_url": "",
                "nyaa_url": "",
                "torrent_crc32": "",
                "torrent_is_batch": False,
                "torrent_size_label": "",
                "torrent_res": 0,
                "gdrive_id": f["id"],
                "direct_url": f["download_url"],
                "filename": f["filename"],
            }

        if source_mode == "muhn":
            return [_make_muhn_ep(f) for f in muhn_files]

        if source_mode == "onepace":
            eps: list[dict[str, Any]] = []
            for p in op_parts:
                if p.get("has_dub"):
                    eps.append(_make_onepace_ep(p, "dub"))
                elif p.get("has_sub"):
                    eps.append(_make_onepace_ep(p, "sub"))
            return eps

        # Auto (Best Dub) mode:
        op_dub_count = sum(1 for p in op_parts if p.get("has_dub"))
        # If One Pace has zero dubs and Muhn Pace covers the arc, show Muhn Pace's exact episode list
        # (avoids mismatched episode counts like Dressrosa 48 vs 38).
        if op_dub_count == 0 and muhn_files:
            return [_make_muhn_ep(f) for f in muhn_files]

        # If Muhn Pace exists and episode counts match (or Muhn fills gaps in a partial dub arc like Wano),
        # merge episode-by-episode preferring One Pace official dub first!
        if muhn_files and (op_dub_count < len(op_parts)):
            if len(muhn_files) != len(op_parts) and slug == "wano":
                # Wano: One Pace has 1-37 dubbed, Muhn Pace covers 1-30 and 41-54
                merged: list[dict[str, Any]] = []
                all_nums = sorted(set(op_by_num.keys()) | set(muhn_by_num.keys()))
                for num in all_nums:
                    p = op_by_num.get(num)
                    mf = muhn_by_num.get(num)
                    if p and p.get("has_dub"):
                        merged.append(_make_onepace_ep(p, "dub"))
                    elif mf:
                        merged.append(_make_muhn_ep(mf))
                    elif p and p.get("has_sub") and show_sub_fallback:
                        merged.append(_make_onepace_ep(p, "sub"))
                return merged
            # Other partial arcs: merge by number, preferring One Pace dub -> Muhn -> One Pace sub
            merged = []
            all_nums = sorted(set(op_by_num.keys()) | set(muhn_by_num.keys()))
            for num in all_nums:
                p = op_by_num.get(num)
                mf = muhn_by_num.get(num)
                if p and p.get("has_dub"):
                    merged.append(_make_onepace_ep(p, "dub"))
                elif mf:
                    merged.append(_make_muhn_ep(mf))
                elif p and p.get("has_sub") and show_sub_fallback:
                    merged.append(_make_onepace_ep(p, "sub"))
            return merged

        # Default: One Pace parts (dub preferred, optional sub fallback)
        eps = []
        for p in op_parts:
            if p.get("has_dub"):
                eps.append(_make_onepace_ep(p, "dub"))
            elif p.get("has_sub") and show_sub_fallback:
                eps.append(_make_onepace_ep(p, "sub"))
        return eps

    def resolve_stream_source(
        self,
        episode: dict[str, Any],
        pixeldrain_api_key: str = "",
        force_refresh: bool = False,
    ) -> dict[str, Any]:
        """Resolve an episode dict into a concrete downloadable HTTP URL + metadata."""
        if episode["source"] == "muhn":
            return {
                "provider": "gdrive",
                "file_id": episode["gdrive_id"],
                "file_url": episode["direct_url"] or GDRIVE_DOWNLOAD_URL.format(file_id=episode["gdrive_id"]),
                "file_name": episode.get("filename") or f"{episode['title']}.mp4",
                "file_size": 0,
                "headers": {"User-Agent": USER_AGENT},
            }

        go_href = episode.get("go_href") or ""
        if not go_href:
            raise RuntimeError("No stream link is available for this episode.")

        if not force_refresh:
            cached = self.db.get_resolved_link(go_href)
            if cached:
                cached_url = str(cached.get("file_url") or "")
                if cached_url.startswith(("http://", "https://")) and "/go/verify" not in cached_url:
                    return self._build_pixeldrain_result(cached, pixeldrain_api_key)
                self.db.clear_resolved_link(go_href)

        go_url = _abs_url(go_href)
        resp = self.session.get(go_url, allow_redirects=False, timeout=20.0)
        location = resp.headers.get("Location") or ""
        if not location:
            raise RuntimeError(
                f"One Pace did not return a video link for this episode (HTTP {resp.status_code})."
            )

        abs_loc = urljoin(go_url, location)
        if "/go/verify" in abs_loc:
            raise VerificationRequiredError(
                "One Pace is asking for verification in your browser before releasing this episode link. "
                "Open it in your browser, complete the check yourself, then paste the resulting Pixeldrain link below.",
                abs_loc,
            )

        m_pd = re.search(r"https?://([^/]+)/(?:u|api/file)/([A-Za-z0-9_-]+)", abs_loc)
        if not m_pd:
            if not abs_loc.startswith(("http://", "https://")) or "onepace.net/go/" in abs_loc:
                raise RuntimeError(
                    f"One Pace returned an unexpected redirect instead of a video link: {abs_loc}"
                )
            self.db.save_resolved_link(go_href, "direct", "", abs_loc)
            return {
                "provider": "direct",
                "file_id": "",
                "file_url": abs_loc,
                "file_name": f"{episode['title']}.mp4",
                "file_size": 0,
                "headers": {"User-Agent": USER_AGENT},
            }

        host, file_id = m_pd.group(1), m_pd.group(2)
        file_url = f"https://{host}/api/file/{file_id}"
        file_name = f"{episode['title']}.mp4"
        file_size = 0

        # Fetch lightweight metadata from Pixeldrain
        try:
            info_headers = {"User-Agent": USER_AGENT}
            info_resp = self.session.get(
                f"https://{host}/api/file/{file_id}/info",
                headers=info_headers,
                auth=("", pixeldrain_api_key) if pixeldrain_api_key else None,
                timeout=15.0,
            )
            if info_resp.status_code == 200:
                info = info_resp.json()
                if info.get("success"):
                    file_name = info.get("name") or file_name
                    file_size = int(info.get("size") or 0)
        except Exception:
            pass

        self.db.save_resolved_link(go_href, "pixeldrain", file_id, file_url, file_name, file_size)
        return self._build_pixeldrain_result(
            {
                "provider": "pixeldrain",
                "file_id": file_id,
                "file_url": file_url,
                "file_name": file_name,
                "file_size": file_size,
            },
            pixeldrain_api_key,
        )

    def save_manual_pixeldrain_link(
        self,
        episode: dict[str, Any],
        pasted_url: str,
        pixeldrain_api_key: str = "",
    ) -> dict[str, Any]:
        """Validate and cache a Pixeldrain link supplied by the user after browser verification."""
        raw = pasted_url.strip()
        m_pd = re.search(r"https?://([^/]+)/(?:u|api/file)/([A-Za-z0-9_-]+)", raw)
        if not m_pd:
            raise ValueError(
                "Please paste a valid Pixeldrain URL (for example: https://pixeldrain.net/u/XXXXXXXX)."
            )
        host, file_id = m_pd.group(1), m_pd.group(2)
        if "pixeldrain" not in host.lower():
            raise ValueError("URL must be a pixeldrain.net or pixeldrain.com episode link.")
        file_url = f"https://{host}/api/file/{file_id}"
        file_name = f"{episode['title']}.mp4"
        file_size = 0
        try:
            info_resp = self.session.get(
                f"https://{host}/api/file/{file_id}/info",
                headers={"User-Agent": USER_AGENT},
                auth=("", pixeldrain_api_key) if pixeldrain_api_key else None,
                timeout=15.0,
            )
            if info_resp.status_code == 200:
                info = info_resp.json()
                if info.get("success"):
                    file_name = info.get("name") or file_name
                    file_size = int(info.get("size") or 0)
        except Exception:
            pass
        go_href = episode.get("go_href") or ""
        if go_href:
            self.db.save_resolved_link(go_href, "pixeldrain", file_id, file_url, file_name, file_size)
        return self._build_pixeldrain_result(
            {
                "provider": "pixeldrain",
                "file_id": file_id,
                "file_url": file_url,
                "file_name": file_name,
                "file_size": file_size,
            },
            pixeldrain_api_key,
        )

    def _build_pixeldrain_result(
        self, row: dict[str, Any], pixeldrain_api_key: str
    ) -> dict[str, Any]:
        headers = {"User-Agent": USER_AGENT}
        auth = ("", pixeldrain_api_key) if pixeldrain_api_key else None
        return {
            "provider": row["provider"],
            "file_id": row["file_id"],
            "file_url": row["file_url"],
            "file_name": row.get("file_name") or "episode.mp4",
            "file_size": int(row.get("file_size") or 0),
            "headers": headers,
            "auth": auth,
            "fallback_url": (
                f"https://pixeldrain.com/api/file/{row['file_id']}"
                if row["provider"] == "pixeldrain" and row["file_id"]
                else ""
            ),
        }
