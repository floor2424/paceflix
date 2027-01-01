"""Application paths, defaults, and saga metadata for PaceFlix."""

from __future__ import annotations

import os
import sys
from pathlib import Path
from typing import Any

APP_NAME = "PaceFlix"
APP_ID = "io.github.paceflix.player"
APP_VERSION = "1.2.0"

ONE_PACE_BASE = "https://onepace.net"
ONE_PACE_WATCH_URL = f"{ONE_PACE_BASE}/en/watch"
MUHN_PACE_ROOT_FOLDER_ID = "1OiT81U_kJulO9ptcBJA0wdZTSQAq83Sl"
# Standalone Muhn Pace Google Drive arc folders not listed inside the root folder
MUHN_EXTRA_FOLDERS: dict[str, tuple[str, str]] = {
    "enies-lobby": ("1wFttMBg7Mm5QPUXu3eTXw70tKnOhlP01", "Enies Lobby"),
}
GDRIVE_FOLDER_URL = "https://drive.google.com/drive/folders/{folder_id}"
GDRIVE_DOWNLOAD_URL = (
    "https://drive.usercontent.google.com/download?id={file_id}&export=download&confirm=t"
)
USER_AGENT = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:130.0) Gecko/20100101 Firefox/130.0"
    if sys.platform == "win32"
    else "Mozilla/5.0 (X11; Linux x86_64; rv:130.0) Gecko/20100101 Firefox/130.0"
)

CHUNK_SIZE = 1024 * 1024  # 1 MiB sparse chunk granularity


def xdg_data_dir() -> Path:
    if sys.platform == "win32":
        base = Path(os.environ.get("APPDATA", Path.home() / "AppData" / "Roaming"))
        path = base / "PaceFlix"
    else:
        base = Path(os.environ.get("XDG_DATA_HOME", Path.home() / ".local" / "share"))
        path = base / "paceflix"
    path.mkdir(parents=True, exist_ok=True)
    return path


def xdg_cache_dir() -> Path:
    if sys.platform == "win32":
        base = Path(os.environ.get("LOCALAPPDATA", Path.home() / "AppData" / "Local"))
        path = base / "PaceFlix" / "Cache"
    else:
        base = Path(os.environ.get("XDG_CACHE_HOME", Path.home() / ".cache"))
        path = base / "paceflix"
    path.mkdir(parents=True, exist_ok=True)
    return path


DATA_DIR = xdg_data_dir()
CACHE_DIR = xdg_cache_dir()
DB_PATH = DATA_DIR / "paceflix.db"
ARTWORK_CACHE_DIR = CACHE_DIR / "artwork"
DEFAULT_EPISODES_CACHE_DIR = CACHE_DIR / "episodes"

ARTWORK_CACHE_DIR.mkdir(parents=True, exist_ok=True)
DEFAULT_EPISODES_CACHE_DIR.mkdir(parents=True, exist_ok=True)

DEFAULT_SETTINGS: dict[str, Any] = {
    "source_mode": "auto",          # auto | onepace | muhn
    "onepace_host": "pixeldrain",   # pixeldrain | fallback | magnet
    "torrent_max_upload_kbps": 500, # 0 = unlimited
    "preferred_resolution": 1080,   # 1080 | 720 | 480
    "auto_delete_finished": True,
    "completion_threshold": 0.94,   # fraction (0.90 - 0.98)
    "auto_next_enabled": True,
    "auto_next_countdown": 8,       # seconds
    "outro_early_trigger_enabled": False,  # default False: show Next Episode only at real end (or custom marked Outro)
    "outro_trigger_seconds": 90,    # fallback countdown trigger before EOF when early trigger is enabled
    "auto_skip_intro": False,
    "quick_skip_seconds": 85,       # default Skip Intro jump if no timestamps set
    "preload_next_episode": True,
    "preload_trigger_fraction": 0.72,
    "cache_dir": str(DEFAULT_EPISODES_CACHE_DIR),
    "prefetch_workers": 2,
    "pixeldrain_api_key": "",
    "show_sub_fallback": True,      # offer Sub if neither One Pace nor Muhn has Dub
    "playback_volume": 0.9,
    "playback_rate": 1.0,
    "last_selected_episode_key": "",
    "subtitles_enabled": True,
    "subtitle_prefer_cc": True,     # prefer English CC dubtitles on One Pace Dub
    "subtitle_size": 28,            # 22 | 28 | 36 | 44
    "subtitle_bg_box": False,       # False = outlined Netflix text, True = dark pill box
}

SAGA_ORDER: list[tuple[str, list[str]]] = [
    ("East Blue Saga", [
        "romance-dawn", "orange-town", "syrup-village", "gaimon",
        "baratie", "arlong-park", "the-adventures-of-buggys-crew", "loguetown",
    ]),
    ("Alabasta Saga", [
        "reverse-mountain", "whisky-peak", "the-trials-of-koby-meppo",
        "little-garden", "drum-island", "alabasta",
    ]),
    ("Sky Island Saga", [
        "jaya", "skypiea",
    ]),
    ("Water 7 Saga", [
        "long-ring-long-land", "water-seven", "enies-lobby", "post-enies-lobby",
    ]),
    ("Thriller Bark Saga", [
        "thriller-bark",
    ]),
    ("Summit War Saga", [
        "sabaody-archipelago", "amazon-lily", "impel-down",
        "if-you-could-go-anywhere-the-adventures-of-the-straw-hats",
        "marineford", "post-war",
    ]),
    ("Fish-Man Island Saga", [
        "return-to-sabaody", "fishman-island",
    ]),
    ("Dressrosa Saga", [
        "punk-hazard", "dressrosa",
    ]),
    ("Whole Cake Island Saga", [
        "zou", "whole-cake-island", "reverie",
    ]),
    ("Wano Country Saga", [
        "wano",
    ]),
    ("Final Saga", [
        "egghead",
    ]),
]

SLUG_TO_SAGA: dict[str, str] = {}
for _saga_name, _slugs in SAGA_ORDER:
    for _slug in _slugs:
        SLUG_TO_SAGA[_slug] = _saga_name
