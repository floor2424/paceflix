"""Subtitle index, fetcher, and ASS/SRT/VTT parser for One Pace & Muhn Pace."""

from __future__ import annotations

import hashlib
import html
import os
import re
import threading
from pathlib import Path
from typing import Any
from urllib.parse import quote

import requests

from .config import CACHE_DIR, USER_AGENT
from .database import Database

SUBTITLES_CACHE_DIR = CACHE_DIR / "subtitles"
SUBTITLES_CACHE_DIR.mkdir(parents=True, exist_ok=True)

GITHUB_TREE_URL = (
    "https://api.github.com/repos/one-pace/one-pace-public-subtitles/git/trees/main?recursive=1"
)
RAW_BASE_URL = (
    "https://raw.githubusercontent.com/one-pace/one-pace-public-subtitles/main/"
)

# Map One Pace public subtitle repo folder names / Final Subs names -> canonical One Pace arc slug
_ARC_NAME_MAP: dict[str, str] = {
    "romancedawn": "romance-dawn",
    "orangetown": "orange-town",
    "syrupvillage": "syrup-village",
    "gaimon": "gaimon",
    "baratie": "baratie",
    "arlongpark": "arlong-park",
    "theadventuresofbuggyscrew": "the-adventures-of-buggys-crew",
    "loguetown": "loguetown",
    "reversemountain": "reverse-mountain",
    "whiskypeak": "whisky-peak",
    "whiskeypeak": "whisky-peak",
    "thetrialsofkobymeppo": "the-trials-of-koby-meppo",
    "littlegarden": "little-garden",
    "drumisland": "drum-island",
    "alabasta": "alabasta",
    "arabasta": "alabasta",
    "jaya": "jaya",
    "skypiea": "skypiea",
    "longringlongland": "long-ring-long-land",
    "davybackfight": "long-ring-long-land",
    "waterseven": "water-seven",
    "enieslobby": "enies-lobby",
    "postenieslobby": "post-enies-lobby",
    "thrillerbark": "thriller-bark",
    "sabaodyarchipelago": "sabaody-archipelago",
    "amazonlily": "amazon-lily",
    "impeldown": "impel-down",
    "ifyoucouldgoanywheretheadventuresofthestrawhats": "if-you-could-go-anywhere-the-adventures-of-the-straw-hats",
    "marineford": "marineford",
    "postwar": "post-war",
    "returntosabaody": "return-to-sabaody",
    "fishmanisland": "fishman-island",
    "punkhazard": "punk-hazard",
    "dressrosa": "dressrosa",
    "zou": "zou",
    "wholecakeisland": "whole-cake-island",
    "reverie": "reverie",
    "wano": "wano",
    "egghead": "egghead",
    "onepiecefanletter": "one-piece-fan-letter",
}

_NON_ENGLISH_RE = re.compile(
    r"(?:^|[\s._\[(-])("
    r"arabic|deutsch|german|italian|french|spanish|portuguese|polish|russian|"
    r"turkish|finnish|hebrew|czech|japanese|chinese|catalan|indonesian|"
    r"vietnamese|thai|dutch|swedish|greek|romanian|hungarian|korean|"
    r"ukrainian|persian|hindi|malay|tagalog|bulgarian|serbian|croatian|"
    r"slovak|slovenian|norwegian|danish|espanol|francais|italiano|polski|"
    r"pt-br|ptbr|es-419|zh-hans|zh-hant|ar|de|fr|it|es|pt|pl|ru|tr|fi|he|cs|cz|ja|zh"
    r")(?=$|[\s._\])-])",
    re.I,
)

_SKIP_STYLE_RE = re.compile(r"\b(warning|karaoke|credit|credits|ed\s*kara|op\s*kara|sign\s*fx)\b", re.I)
_TOP_STYLE_RE = re.compile(r"\b(narrator|note|lyrics|top|title)\b", re.I)
_ITALIC_STYLE_RE = re.compile(r"\b(flashback|thought|thoughts|narrator|note|internal)\b", re.I)


def _norm_key(text: str) -> str:
    return re.sub(r"[^a-z0-9]", "", text.lower())


def _arc_slug_from_name(raw: str) -> str | None:
    cleaned = re.sub(r"^\s*\d+[\s._-]+", "", raw.strip())
    key = _norm_key(cleaned)
    if key in _ARC_NAME_MAP:
        return _ARC_NAME_MAP[key]
    for k, slug in _ARC_NAME_MAP.items():
        if k and (k == key or (len(k) >= 6 and k in key)):
            return slug
    return None


def _parse_ass_time(ts: str) -> float:
    ts = ts.strip()
    m = re.match(r"^(\d+):(\d{1,2}):(\d{1,2})[.,](\d{1,3})$", ts)
    if not m:
        return 0.0
    h, mn, s, frac = m.groups()
    if len(frac) == 2:
        ms = int(frac) * 10
    elif len(frac) == 1:
        ms = int(frac) * 100
    else:
        ms = int(frac[:3])
    return int(h) * 3600.0 + int(mn) * 60.0 + int(s) + (ms / 1000.0)


def _strip_ass_transforms(inner: str) -> str:
    """Remove balanced \\t(...) animation blocks so animated fades don't hide static text."""
    out: list[str] = []
    i = 0
    n = len(inner)
    while i < n:
        if inner[i] == "\\" and i + 2 < n and inner[i + 1] == "t" and inner[i + 2] == "(":
            depth = 1
            j = i + 3
            while j < n and depth > 0:
                if inner[j] == "(":
                    depth += 1
                elif inner[j] == ")":
                    depth -= 1
                j += 1
            i = j
            continue
        out.append(inner[i])
        i += 1
    return "".join(out)


def _clean_ass_text(raw: str, default_italic: bool = False) -> tuple[str, bool]:
    """Strip ASS override tags (honoring static \\alpha&HFF&, \\i1, \\b1, \\an8) -> Qt StyledText HTML."""
    if not raw:
        return "", False
    if r"\clip(0,0,0,0)" in raw or r"\p1" in raw:
        stripped_tags = re.sub(r"\{[^}]*\}", "", raw).strip()
        if r"\clip(0,0,0,0)" in raw:
            return "", False
        if re.match(r"^\s*\{[^}]*\\p[1-9][^}]*\}", raw):
            return "", False
        if not stripped_tags:
            return "", False

    # Detect top-alignment override
    is_top = bool(re.search(r"\\an[789]\b", raw))

    # Walk tokens separating {...} tag blocks and visible text
    tokens = re.split(r"(\{[^}]*\})", raw)
    italic = default_italic
    bold = False
    hidden = False
    parts: list[str] = []

    for tok in tokens:
        if not tok:
            continue
        if tok.startswith("{") and tok.endswith("}"):
            inner = tok[1:-1]
            has_fade_in_alpha = bool(
                re.search(r"\\t\([^)]*\\(?:alpha|1a)&?H0[0-9A-Fa-f]&?", inner)
            )
            static_inner = _strip_ass_transforms(inner)
            if re.search(r"\\r(?:$|[^a-zA-Z])", static_inner):
                italic = default_italic
                bold = False
                hidden = False
            # Static alpha tracking (used for progressive reveal lines like Wealth... Fame... Power...)
            for am in re.finditer(r"\\(?:alpha|1a)&?H([0-9A-Fa-f]{2})&?", static_inner):
                alpha_val = int(am.group(1), 16)
                if alpha_val >= 0xF0 and not has_fade_in_alpha:
                    hidden = True
                elif alpha_val < 0xF0:
                    hidden = False
            if re.search(r"\\i1\b", static_inner):
                italic = True
            elif re.search(r"\\i0\b", static_inner):
                italic = False
            if re.search(r"\\b1\b|\\b[6-9]\d\d\b", static_inner):
                bold = True
            elif re.search(r"\\b0\b|\\b[1-5]\d\d\b", static_inner):
                bold = False
            continue

        if hidden:
            continue

        # Convert ASS line breaks & hard spaces
        chunk = tok.replace(r"\N", "\n").replace(r"\n", "\n").replace(r"\h", " ")
        escaped = html.escape(chunk, quote=False)
        if bold:
            escaped = f"<b>{escaped}</b>"
        if italic:
            escaped = f"<i>{escaped}</i>"
        parts.append(escaped)

    joined = "".join(parts)
    # Remove empty formatting tags and collapse extra blank lines
    joined = re.sub(r"</?(?:i|b)>\s*</?(?:i|b)>", "", joined)
    plain_check = re.sub(r"<[^>]+>", "", joined).strip()
    if not plain_check:
        return "", is_top
    joined = joined.replace("\n", "<br/>").strip()
    # Trim leading/trailing <br/>
    joined = re.sub(r"^(?:<br/>\s*)+|(?:<br/>\s*)+$", "", joined)
    return joined, is_top


def parse_ass(content: str) -> list[dict[str, Any]]:
    """Parse an ASS/SSA subtitle script into sorted cues: {start, end, text, top}."""
    style_italic: dict[str, bool] = {}
    style_top: dict[str, bool] = {}
    section = ""
    fmt_fields: list[str] = []
    cues: list[dict[str, Any]] = []

    for line in content.splitlines():
        s = line.strip()
        if not s or s.startswith(";"):
            continue
        if s.startswith("[") and s.endswith("]"):
            section = s[1:-1].strip().lower()
            fmt_fields = []
            continue

        if s.startswith("Format:"):
            fmt_fields = [f.strip().lower() for f in s[7:].split(",")]
            continue

        if section in ("v4+ styles", "v4 styles") and s.startswith("Style:"):
            vals = [v.strip() for v in s[6:].split(",")]
            if not fmt_fields:
                continue
            row = dict(zip(fmt_fields, vals))
            sname = row.get("name") or ""
            if not sname:
                continue
            try:
                it_flag = int(row.get("italic") or "0") != 0
            except ValueError:
                it_flag = False
            try:
                align = int(row.get("alignment") or "2")
            except ValueError:
                align = 2
            style_italic[sname] = it_flag or bool(_ITALIC_STYLE_RE.search(sname))
            style_top[sname] = align in (7, 8, 9) or bool(_TOP_STYLE_RE.search(sname))
            continue

        if section == "events" and s.startswith("Dialogue:"):
            num_cols = len(fmt_fields) if fmt_fields else 10
            vals = s[9:].split(",", num_cols - 1)
            if len(vals) < 10:
                continue
            if fmt_fields:
                row = dict(zip(fmt_fields, vals))
                start_s = row.get("start", "")
                end_s = row.get("end", "")
                style = row.get("style", "").strip()
                effect = row.get("effect", "").strip()
                text_raw = row.get("text", "")
            else:
                start_s, end_s, style, effect, text_raw = (
                    vals[1], vals[2], vals[3].strip(), vals[8].strip(), vals[9]
                )

            if effect.lower() == "fx":
                continue
            if _SKIP_STYLE_RE.search(style):
                continue
            # Also skip pure sign-positioned credit fragments with no words
            start = _parse_ass_time(start_s)
            end = _parse_ass_time(end_s)
            if end <= start + 0.05:
                continue

            is_it = style_italic.get(style, bool(_ITALIC_STYLE_RE.search(style)))
            is_top_style = style_top.get(style, bool(_TOP_STYLE_RE.search(style)))
            # Don't show tiny Japanese sign translations duplicated on credits unless meaningful
            if "furigana" in style.lower():
                continue

            cleaned, tag_top = _clean_ass_text(text_raw, default_italic=is_it)
            if not cleaned:
                continue
            cues.append(
                {
                    "start": round(start, 3),
                    "end": round(end, 3),
                    "text": cleaned,
                    "top": is_top_style or tag_top,
                }
            )

    return _dedupe_and_sort_cues(cues)


def parse_srt_or_vtt(content: str) -> list[dict[str, Any]]:
    """Parse SRT or WebVTT subtitle content into sorted cues."""
    text = content.replace("\r\n", "\n").replace("\r", "\n")
    text = re.sub(r"^WEBVTT[^\n]*\n+", "", text.lstrip("\ufeff"))
    blocks = re.split(r"\n{2,}", text.strip())
    cues: list[dict[str, Any]] = []

    for block in blocks:
        lines = [ln.strip() for ln in block.splitlines() if ln.strip()]
        if not lines:
            continue
        ts_idx = -1
        for i, ln in enumerate(lines[:3]):
            if "-->" in ln:
                ts_idx = i
                break
        if ts_idx == -1:
            continue
        m = re.match(
            r"(\d{1,2}:)?(\d{1,2}:\d{2}[.,]\d{1,3})\s*-->\s*(\d{1,2}:)?(\d{1,2}:\d{2}[.,]\d{1,3})",
            lines[ts_idx],
        )
        if not m:
            continue
        s_str = (m.group(1) or "0:") + m.group(2)
        e_str = (m.group(3) or "0:") + m.group(4)
        start = _parse_ass_time(s_str)
        end = _parse_ass_time(e_str)
        if end <= start + 0.05:
            continue
        body_lines = lines[ts_idx + 1 :]
        if not body_lines:
            continue
        joined = "\n".join(body_lines)
        is_top = bool(re.search(r"\{\\an[789]\}", joined))
        # Preserve basic <i>/<b> tags while stripping unknown HTML/ASS tags
        joined = re.sub(r"\{[^}]*\}", "", joined)
        # Escape safely then restore basic italic/bold tags
        joined = html.escape(joined, quote=False)
        for tag in ("i", "b", "u"):
            joined = joined.replace(f"&lt;{tag}&gt;", f"<{tag}>").replace(
                f"&lt;/{tag}&gt;", f"</{tag}>"
            )
        joined = joined.replace("\n", "<br/>").strip()
        if joined:
            cues.append(
                {
                    "start": round(start, 3),
                    "end": round(end, 3),
                    "text": joined,
                    "top": is_top,
                }
            )
    return _dedupe_and_sort_cues(cues)


def _dedupe_and_sort_cues(cues: list[dict[str, Any]]) -> list[dict[str, Any]]:
    cues.sort(key=lambda c: (c["start"], c["end"], c["top"]))
    seen: set[tuple[int, int, str, bool]] = set()
    out: list[dict[str, Any]] = []
    for c in cues:
        key = (round(c["start"] * 10), round(c["end"] * 10), c["text"], bool(c["top"]))
        if key in seen:
            continue
        seen.add(key)
        out.append(c)
    return out


def parse_subtitle_file(path: Path) -> list[dict[str, Any]]:
    raw = path.read_text(encoding="utf-8-sig", errors="replace")
    if path.suffix.lower() in (".ass", ".ssa") or "[Events]" in raw[:8000]:
        return parse_ass(raw)
    return parse_srt_or_vtt(raw)


def _extract_index_from_paths(paths: list[str]) -> dict[str, dict[str, str]]:
    """Build lookup: { 'arc_slug:ep_num': { 'en_cc': path, 'en_dub_signs': path, 'en_sub': path } }."""
    index: dict[str, dict[str, str]] = {}
    final_scores: dict[str, int] = {}

    def _put(key: str, kind: str, path: str, score: int = 0) -> None:
        bucket = index.setdefault(key, {})
        score_key = f"{key}:{kind}"
        if kind not in bucket or score > final_scores.get(score_key, -999):
            bucket[kind] = path
            final_scores[score_key] = score

    for path in paths:
        if not path.endswith((".ass", ".srt")):
            continue
        low = path.lower()
        name = path.rsplit("/", 1)[-1]

        # Case 1: Official merged Final Subs folder
        if path.startswith("main/Release/Final Subs/"):
            if _NON_ENGLISH_RE.search(name):
                continue
            m = re.search(r"\]\s*([A-Za-z0-9\s\'-]+?)\s+(\d{1,3})\b", name)
            if not m:
                continue
            slug = _arc_slug_from_name(m.group(1))
            if not slug:
                continue
            ep_num = int(m.group(2))
            score = 0
            if "1080p" in low:
                score += 30
            elif "720p" in low:
                score += 20
            elif "480p" in low:
                score += 10
            if "extended" in low:
                score -= 25
            _put(f"{slug}:{ep_num:02d}", "en_sub", path, score)
            continue

        # Case 2: Per-arc folders (contains English CC dubtitles & Dub signs!)
        parts = path.split("/")
        if len(parts) < 4 or parts[0] != "main" or parts[1] in ("Other", "Release"):
            continue

        folder_name = parts[1]
        sub_part = parts[2]

        # Specials live under "00 Cover Stories and Specials"
        if folder_name.startswith("00 "):
            slug = _arc_slug_from_name(name.replace("en cc.ass", "").replace("en dub.ass", "").replace("en.ass", ""))
            ep_num = 1
        else:
            slug = _arc_slug_from_name(folder_name)
            m_ep = re.match(r"^(\d+)", sub_part)
            if not m_ep:
                continue
            ep_num = int(m_ep.group(1))
        if not slug:
            continue

        key = f"{slug}:{ep_num:02d}"
        if "alternate" in low:
            continue
        if re.search(r"\ben[\s._-]+cc\.(?:ass|srt)$", low):
            _put(key, "en_cc", path, 10)
        elif re.search(r"\ben[\s._-]+dub\.(?:ass|srt)$", low):
            _put(key, "en_dub_signs", path, 10)
        elif re.search(r"\ben\.(?:ass|srt)$", low):
            # Per-episode raw en.ass (slightly lower priority than merged Final Subs)
            _put(key, "en_sub", path, 5)

    return index


class SubtitleService:
    """Fetches and caches subtitle tracks from One Pace's public subtitle repository."""

    def __init__(self, db: Database, cache_dir: Path = SUBTITLES_CACHE_DIR) -> None:
        self.db = db
        self.cache_dir = Path(cache_dir)
        self.cache_dir.mkdir(parents=True, exist_ok=True)
        self._lock = threading.RLock()
        self._local = threading.local()
        cached = self.db.get_cache("subtitle_index")
        self._index: dict[str, dict[str, str]] = cached if isinstance(cached, dict) else {}

    def _get_session(self) -> requests.Session:
        sess = getattr(self._local, "session", None)
        if sess is None:
            sess = requests.Session()
            sess.headers.update({"User-Agent": USER_AGENT})
            self._local.session = sess
        return sess

    def has_index(self) -> bool:
        with self._lock:
            return bool(self._index)

    def refresh_index(self, force: bool = False, timeout: float = 25.0) -> int:
        if not force:
            cached = self.db.get_cache("subtitle_index", max_age_sec=86400.0)
            if isinstance(cached, dict) and cached:
                with self._lock:
                    self._index = cached
                return len(cached)

        resp = self._get_session().get(GITHUB_TREE_URL, timeout=timeout)
        resp.raise_for_status()
        payload = resp.json()
        paths = [
            item["path"]
            for item in (payload.get("tree") or [])
            if item.get("type") == "blob" and item.get("path", "").endswith((".ass", ".srt"))
        ]
        index = _extract_index_from_paths(paths)
        self.db.set_cache("subtitle_index", index)
        with self._lock:
            self._index = index
        return len(index)

    def available_tracks(self, arc_slug: str, episode_num: int, source: str) -> list[dict[str, str]]:
        """Return ordered subtitle track options for an episode."""
        key = f"{arc_slug}:{int(episode_num):02d}"
        with self._lock:
            bucket = dict(self._index.get(key) or {})

        tracks: list[dict[str, str]] = []
        if source == "onepace":
            if "en_cc" in bucket:
                tracks.append(
                    {
                        "id": "en_cc",
                        "label": "English CC (Dub)",
                        "kind": "en_cc",
                        "repo_path": bucket["en_cc"],
                    }
                )
            if "en_sub" in bucket:
                tracks.append(
                    {
                        "id": "en_sub",
                        "label": "English (JP Sub)",
                        "kind": "en_sub",
                        "repo_path": bucket["en_sub"],
                    }
                )
            if "en_dub_signs" in bucket:
                tracks.append(
                    {
                        "id": "en_dub_signs",
                        "label": "English Dub (Signs & Songs)",
                        "kind": "en_dub_signs",
                        "repo_path": bucket["en_dub_signs"],
                    }
                )
        else:
            # Muhn Pace uses One Pace cuts as a base; label timing transparently
            if "en_cc" in bucket:
                tracks.append(
                    {
                        "id": "en_cc",
                        "label": "English CC (One Pace timing)",
                        "kind": "en_cc",
                        "repo_path": bucket["en_cc"],
                    }
                )
            if "en_sub" in bucket:
                tracks.append(
                    {
                        "id": "en_sub",
                        "label": "English (One Pace timing)",
                        "kind": "en_sub",
                        "repo_path": bucket["en_sub"],
                    }
                )
        return tracks

    def fetch_and_parse(self, repo_path: str, timeout: float = 20.0) -> list[dict[str, Any]]:
        digest = hashlib.sha1(repo_path.encode("utf-8")).hexdigest()
        ext = Path(repo_path).suffix.lower() or ".ass"
        dest = self.cache_dir / f"{digest}{ext}"
        if not dest.exists() or dest.stat().st_size == 0:
            url = RAW_BASE_URL + quote(repo_path, safe="/")
            last_exc: Exception | None = None
            content = b""
            for attempt in range(2):
                try:
                    resp = self._get_session().get(url, timeout=timeout)
                    resp.raise_for_status()
                    ctype = (resp.headers.get("Content-Type") or "").lower()
                    if "text/html" in ctype:
                        raise RuntimeError("Received HTML instead of subtitle data")
                    if not resp.content:
                        raise RuntimeError("Empty subtitle file received")
                    content = resp.content
                    break
                except Exception as exc:
                    last_exc = exc
            if not content:
                raise RuntimeError(f"Subtitle download failed: {last_exc}")
            tmp = dest.with_suffix(dest.suffix + ".tmp")
            tmp.write_bytes(content)
            os.replace(tmp, dest)
        return parse_subtitle_file(dest)
