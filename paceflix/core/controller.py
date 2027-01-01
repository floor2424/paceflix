"""Main QObject controller bridging PaceFlix core services to the QML UI."""

from __future__ import annotations

import bisect
import re
import sys
import threading
import time
import webbrowser
from pathlib import Path
from typing import Any

from PySide6.QtCore import QObject, Property, QTimer, QUrl, Signal, Slot

from .artwork import ArtworkCache
from .catalog import (
    CatalogService,
    VerificationRequiredError,
    parse_duration_seconds,
    pick_best_stream,
)
from .config import APP_VERSION, SAGA_ORDER
from .database import Database
from .downloader import DownloadManager, StreamError
from .manga import MANGA_PAGE_URL, MangaService
from .normal_onepiece import SERIES_URL as NORMAL_OP_URL, NormalOnePieceService
from .server import LocalStreamServer
from .subtitles import SubtitleService, parse_ass, parse_srt_or_vtt, parse_subtitle_file
from .torrent import is_libtorrent_available, libtorrent_version_label

INTRO_CHAPTER_RE = re.compile(r"\b(opening|intro|op|theme\s*song|recap|previously)\b", re.I)
OUTRO_CHAPTER_RE = re.compile(r"\b(ending|outro|ed|credits|preview|next\s*episode)\b", re.I)


def format_bytes(num_bytes: float) -> str:
    val = float(max(0.0, num_bytes))
    for unit in ("B", "KB", "MB", "GB", "TB"):
        if val < 1024.0 or unit == "TB":
            if unit in ("B", "KB"):
                return f"{int(val)} {unit}"
            return f"{val:.1f} {unit}"
        val /= 1024.0
    return "0 B"


def format_time(seconds: float) -> str:
    s = max(0, int(round(seconds)))
    h, rem = divmod(s, 3600)
    m, sec = divmod(rem, 60)
    if h > 0:
        return f"{h}:{m:02d}:{sec:02d}"
    return f"{m}:{sec:02d}"


def format_hours_minutes(seconds: float) -> str:
    s = max(0, int(round(seconds)))
    h, rem = divmod(s, 3600)
    m = rem // 60
    if h > 0:
        return f"{h}h {m:02d}m"
    return f"{m}m"


def _extract_chapter_skips(chapters: list[dict[str, Any]]) -> dict[str, float | str | None]:
    intro_start: float | None = None
    intro_end: float | None = None
    intro_label: str = "Skip Intro"
    outro_start: float | None = None
    for ch in chapters or []:
        title = str(ch.get("title") or "").strip()
        start = float(ch.get("start") or 0.0)
        end = float(ch.get("end") or start)
        if intro_start is None and end > start + 5.0 and INTRO_CHAPTER_RE.search(title):
            intro_start = start
            intro_end = end
            if "recap" in title.lower() or "previously" in title.lower():
                intro_label = "Skip Recap"
            else:
                intro_label = "Skip Intro"
        elif outro_start is None and start > 60.0 and OUTRO_CHAPTER_RE.search(title):
            outro_start = start
    return {
        "intro_start": intro_start,
        "intro_end": intro_end,
        "intro_label": intro_label,
        "outro_start": outro_start,
    }


class PaceFlixController(QObject):
    catalogChanged = Signal()
    continueWatchingChanged = Signal()
    heroChanged = Signal()
    seriesProgressChanged = Signal()
    selectedArcChanged = Signal()
    filteredArcsChanged = Signal()
    activeEpisodeChanged = Signal()
    streamStateChanged = Signal()
    streamStatsChanged = Signal()
    skipInfoChanged = Signal()
    subtitleStateChanged = Signal()
    subtitleCueChanged = Signal()
    downloadsChanged = Signal()
    settingsChanged = Signal()
    searchChanged = Signal()
    loadingChanged = Signal()
    toastRequested = Signal(str, str)
    playbackStartRequested = Signal(str, float)
    playbackStopRequested = Signal()
    playbackSeekRequested = Signal(float)
    _dispatchArtwork = Signal(str, str)
    _dispatchDownloadUpdate = Signal(str)
    _dispatchMetaReady = Signal(str, int, float, list)
    _dispatchCatalogDone = Signal(bool, str)
    _dispatchMuhnArcDone = Signal(str, bool, str)
    _dispatchBootstrapDone = Signal(str, str, float, str, str)  # ep_key, url, start_pos, err, verify_url
    _dispatchSubtitlesReady = Signal(str, str, list, str)  # ep_key, track_id, cues, err
    _dispatchSubtitleIndexDone = Signal(bool)
    _dispatchToast = Signal(str, str)
    mangaCatalogChanged = Signal()
    mangaReaderChanged = Signal()
    mangaPageDownloaded = Signal(str, int, str)
    _dispatchMangaCatalogDone = Signal(bool, str)
    _dispatchMangaPagesReady = Signal(str, list, str)
    _dispatchMangaPageImage = Signal(str, int, str)
    normalOpCatalogChanged = Signal()
    normalOpPlayerChanged = Signal()
    _dispatchNormalOpCatalogDone = Signal(bool, str)
    _dispatchNormalOpStreamsDone = Signal(int, dict, str)
    _dispatchStartupUpdates = Signal(list)

    def __init__(self, parent: QObject | None = None) -> None:
        super().__init__(parent)
        self.db = Database()
        self._settings = self.db.get_settings()
        self.catalog = CatalogService(self.db)
        self.server = LocalStreamServer()

        self.downloads_mgr = DownloadManager(
            cache_dir=Path(self._settings["cache_dir"]),
            prefetch_workers=int(self._settings["prefetch_workers"]),
            torrent_upload_limit_kbps=int(self._settings.get("torrent_max_upload_kbps", 500)),
            on_update=lambda key: self._dispatchDownloadUpdate.emit(key),
            on_ready_meta=lambda key, sz, dur, ch: self._dispatchMetaReady.emit(key, sz, dur, ch),
        )
        self.artwork = ArtworkCache(
            on_ready=lambda remote, local: self._dispatchArtwork.emit(remote, local),
        )
        self.subtitles = SubtitleService(self.db)
        self.manga = MangaService(
            self.db,
            on_page_ready=lambda cid, idx, uri: self._dispatchMangaPageImage.emit(cid, idx, uri),
        )
        self.normal_op = NormalOnePieceService(self.db)

        # In-memory state
        self._arcs: list[dict[str, Any]] = self.catalog.load_cached_arcs()
        self._arcs_by_slug: dict[str, dict[str, Any]] = {a["slug"]: a for a in self._arcs}
        self._muhn_folders: dict[str, dict[str, Any]] = self.db.get_all_muhn_folders()
        self._episode_index: dict[str, dict[str, Any]] = {}
        self._arc_episodes_cache: dict[str, list[dict[str, Any]]] = {}

        self._loading_catalog = False
        self._catalog_error = ""
        self._catalog_status = ""
        self._search_query = ""
        self._active_filter = "all"

        self._selected_arc_slug = ""
        self._selected_arc_mode_override = ""
        self._selected_arc_payload: dict[str, Any] = {}

        self._active_episode: dict[str, Any] = {}
        self._active_stream_url = ""
        self._stream_state = "idle"
        self._stream_error = ""
        self._stream_verify_url = ""
        self._stream_progress = 0.0
        self._stream_speed_label = ""
        self._stream_bytes_label = ""
        self._stream_ranges: list[list[float]] = []
        self._stream_complete = False
        self._active_chapters: list[dict[str, Any]] = []
        self._play_request_seq = 0

        self._pending_auto_delete: set[str] = set()
        self._last_progress_save = 0.0
        self._preloaded_for_key = ""
        self._preloading_in_flight: set[str] = set()
        self._muhn_fetching: set[str] = set()
        self._art_refresh_pending = False

        self._sagas_model: list[dict[str, Any]] = []
        self._all_arcs_model: list[dict[str, Any]] = []
        self._filtered_arcs_model: list[dict[str, Any]] = []
        self._continue_model: list[dict[str, Any]] = []
        self._hero_item: dict[str, Any] = {}
        self._series_progress: dict[str, Any] = {}
        self._downloads_model: list[dict[str, Any]] = []
        self._skip_info: dict[str, Any] = self._empty_skip_info()
        self._sub_tracks: list[dict[str, str]] = []
        self._active_sub_track_id: str = "off"
        self._sub_cues: list[dict[str, Any]] = []
        self._sub_starts: list[float] = []
        self._sub_max_ends: list[float] = []
        self._sub_bottom_text: str = ""
        self._sub_top_text: str = ""
        self._sub_offset_sec: float = 0.0
        self._sub_loading: bool = False
        self._sub_status: str = ""
        self._sub_req_seq: int = 0
        self._sub_last_pos_sec: float = 0.0

        # One Piece Manga (atsu.moe/manga/sVC2A) state
        cached_manga = self.manga.load_cached() or {}
        self._manga_info: dict[str, Any] = dict(cached_manga.get("info") or {"id": "sVC2A", "url": MANGA_PAGE_URL, "title": "ONE PIECE"})
        self._manga_all_chapters: list[dict[str, Any]] = list(cached_manga.get("chapters") or [])
        self._manga_filtered_chapters: list[dict[str, Any]] = []
        self._manga_progress_summary: dict[str, Any] = {}
        self._manga_loading: bool = False
        self._manga_error: str = ""
        self._manga_search: str = ""
        self._manga_sort_asc: bool = True
        self._manga_reader_chapter: dict[str, Any] = {}
        self._manga_reader_pages: list[dict[str, Any]] = []
        self._manga_reader_loading: bool = False
        self._manga_reader_error: str = ""
        self._manga_reader_start_page: int = 0
        self._manga_req_seq: int = 0
        self._last_manga_save: float = 0.0

        # Normal One Piece (animesuge.cz + KiwiSub) state
        cached_nop = self.normal_op.load_cached() or {}
        self._normal_op_info: dict[str, Any] = dict(
            cached_nop.get("info")
            or {"title": "ONE PIECE", "series_url": NORMAL_OP_URL}
        )
        self._normal_op_all_eps: list[dict[str, Any]] = list(cached_nop.get("episodes") or [])
        self._normal_op_filtered_eps: list[dict[str, Any]] = []
        self._normal_op_ranges: list[dict[str, Any]] = []
        self._normal_op_selected_range: str = ""
        self._normal_op_progress_summary: dict[str, Any] = {}
        self._normal_op_loading: bool = False
        self._normal_op_error: str = ""
        self._normal_op_search: str = ""
        self._normal_op_audio_mode: str = "dub"
        self._normal_op_active_ep: dict[str, Any] = {}
        self._normal_op_servers: list[dict[str, Any]] = []
        self._normal_op_active_server_id: str = ""
        self._normal_op_skip_times: dict[str, float | None] = {}
        self._normal_op_subs: list[dict[str, str]] = []
        self._normal_op_req_seq: int = 0
        self._normal_op_last_pos_sec: float = 0.0
        self._shutting_down: bool = False
        self._startup_check_running: bool = False

        # Connect thread-safe internal signals -> main thread slots
        self._dispatchArtwork.connect(self._on_artwork_ready)
        self._dispatchDownloadUpdate.connect(self._on_download_update)
        self._dispatchMetaReady.connect(self._on_meta_ready)
        self._dispatchCatalogDone.connect(self._on_catalog_done)
        self._dispatchMuhnArcDone.connect(self._on_muhn_arc_done)
        self._dispatchBootstrapDone.connect(self._on_bootstrap_done)
        self._dispatchSubtitlesReady.connect(self._on_subtitles_ready)
        self._dispatchSubtitleIndexDone.connect(self._on_subtitle_index_done)
        self._dispatchToast.connect(self.toastRequested)
        self._dispatchMangaCatalogDone.connect(self._on_manga_catalog_done)
        self._dispatchMangaPagesReady.connect(self._on_manga_pages_ready)
        self._dispatchMangaPageImage.connect(self._on_manga_page_image)
        self._dispatchNormalOpCatalogDone.connect(self._on_normal_op_catalog_done)
        self._dispatchNormalOpStreamsDone.connect(self._on_normal_op_streams_done)
        self._dispatchStartupUpdates.connect(self._on_startup_updates_done)

        # Debounced artwork rebuild timer
        self._art_timer = QTimer(self)
        self._art_timer.setSingleShot(True)
        self._art_timer.setInterval(180)
        self._art_timer.timeout.connect(self._rebuild_all_views)

        # Periodic UI tick for active stream stats & download speed
        self._stats_timer = QTimer(self)
        self._stats_timer.setInterval(400)
        self._stats_timer.timeout.connect(self._tick_stream_stats)
        self._stats_timer.start()

        # Build initial state from disk cache immediately
        if self._arcs:
            self._rebuild_all_views()
        if self._manga_all_chapters:
            self._rebuild_manga_views()
        if self._normal_op_all_eps:
            self._rebuild_normal_op_views()

        # Silently check One Pace, Muhn Pace, One Piece, and Manga for new releases on launch
        QTimer.singleShot(600, self._startup_check_for_updates)

    def _empty_skip_info(self) -> dict[str, Any]:
        return {
            "hasIntro": False,
            "introStart": 0.0,
            "introEnd": 0.0,
            "introLabel": "Skip Intro",
            "isExactIntro": False,
            "hasOutro": False,
            "outroStart": 0.0,
            "outroFromEnd": float(self._settings["outro_trigger_seconds"]),
            "quickSkipSeconds": float(self._settings["quick_skip_seconds"]),
        }

    # ---------- Properties ----------
    @Property(str, constant=True)
    def appVersion(self) -> str:
        return APP_VERSION

    @Property(bool, constant=True)
    def torrentAvailable(self) -> bool:
        return is_libtorrent_available()

    @Property(str, constant=True)
    def torrentStatusLabel(self) -> str:
        return libtorrent_version_label()

    @Property(bool, notify=streamStateChanged)
    def streamHasMagnet(self) -> bool:
        return bool(self._active_episode.get("has_magnet"))

    @Property(bool, notify=loadingChanged)
    def loadingCatalog(self) -> bool:
        return self._loading_catalog

    @Property(str, notify=loadingChanged)
    def catalogError(self) -> str:
        return self._catalog_error

    @Property(str, notify=loadingChanged)
    def catalogStatus(self) -> str:
        return self._catalog_status

    @Property("QVariantList", notify=catalogChanged)
    def sagas(self) -> list[dict[str, Any]]:
        return self._sagas_model

    @Property("QVariantList", notify=catalogChanged)
    def allArcs(self) -> list[dict[str, Any]]:
        return self._all_arcs_model

    @Property("QVariantList", notify=filteredArcsChanged)
    def filteredArcs(self) -> list[dict[str, Any]]:
        return self._filtered_arcs_model

    @Property("QVariantList", notify=continueWatchingChanged)
    def continueWatching(self) -> list[dict[str, Any]]:
        return self._continue_model

    @Property("QVariantMap", notify=heroChanged)
    def heroItem(self) -> dict[str, Any]:
        return self._hero_item

    @Property("QVariantMap", notify=seriesProgressChanged)
    def seriesProgress(self) -> dict[str, Any]:
        return self._series_progress

    @Property("QVariantMap", notify=selectedArcChanged)
    def selectedArc(self) -> dict[str, Any]:
        return self._selected_arc_payload

    @Property("QVariantMap", notify=activeEpisodeChanged)
    def activeEpisode(self) -> dict[str, Any]:
        return self._active_episode

    @Property(str, notify=streamStateChanged)
    def streamUrl(self) -> str:
        return self._active_stream_url

    @Property(str, notify=streamStateChanged)
    def streamState(self) -> str:
        return self._stream_state

    @Property(str, notify=streamStateChanged)
    def streamError(self) -> str:
        return self._stream_error

    @Property(str, notify=streamStateChanged)
    def streamVerifyUrl(self) -> str:
        return self._stream_verify_url

    @Property(float, notify=streamStatsChanged)
    def streamProgress(self) -> float:
        return self._stream_progress

    @Property(str, notify=streamStatsChanged)
    def streamSpeedLabel(self) -> str:
        return self._stream_speed_label

    @Property(str, notify=streamStatsChanged)
    def streamBytesLabel(self) -> str:
        return self._stream_bytes_label

    @Property("QVariantList", notify=streamStatsChanged)
    def streamRanges(self) -> list[list[float]]:
        return self._stream_ranges

    @Property(bool, notify=streamStatsChanged)
    def streamComplete(self) -> bool:
        return self._stream_complete

    @Property("QVariantMap", notify=skipInfoChanged)
    def currentSkipInfo(self) -> dict[str, Any]:
        return self._skip_info

    @Property("QVariantList", notify=subtitleStateChanged)
    def subtitleTracks(self) -> list[dict[str, str]]:
        return self._sub_tracks

    @Property(str, notify=subtitleStateChanged)
    def activeSubtitleTrackId(self) -> str:
        return self._active_sub_track_id

    @Property(float, notify=subtitleStateChanged)
    def subtitleOffsetSec(self) -> float:
        return self._sub_offset_sec

    @Property(bool, notify=subtitleStateChanged)
    def subtitleLoading(self) -> bool:
        return self._sub_loading

    @Property(str, notify=subtitleStateChanged)
    def subtitleStatus(self) -> str:
        return self._sub_status

    @Property(str, notify=subtitleCueChanged)
    def subtitleBottomText(self) -> str:
        return self._sub_bottom_text

    @Property(str, notify=subtitleCueChanged)
    def subtitleTopText(self) -> str:
        return self._sub_top_text

    @Property("QVariantList", notify=downloadsChanged)
    def downloads(self) -> list[dict[str, Any]]:
        return self._downloads_model

    @Property(str, notify=downloadsChanged)
    def cacheUsageLabel(self) -> str:
        return format_bytes(self.downloads_mgr.total_disk_usage_bytes())

    @Property("QVariantMap", notify=settingsChanged)
    def settings(self) -> dict[str, Any]:
        return dict(self._settings)

    @Property(str, notify=searchChanged)
    def searchQuery(self) -> str:
        return self._search_query

    @Property(str, notify=searchChanged)
    def activeFilter(self) -> str:
        return self._active_filter

    # ---------- One Piece Manga Properties ----------
    @Property("QVariantMap", notify=mangaCatalogChanged)
    def mangaInfo(self) -> dict[str, Any]:
        return self._manga_info

    @Property("QVariantList", notify=mangaCatalogChanged)
    def mangaChapters(self) -> list[dict[str, Any]]:
        return self._manga_filtered_chapters

    @Property("QVariantMap", notify=mangaCatalogChanged)
    def mangaProgressSummary(self) -> dict[str, Any]:
        return self._manga_progress_summary

    @Property(bool, notify=mangaCatalogChanged)
    def mangaLoading(self) -> bool:
        return self._manga_loading

    @Property(str, notify=mangaCatalogChanged)
    def mangaError(self) -> str:
        return self._manga_error

    @Property(str, notify=mangaCatalogChanged)
    def mangaSearchQuery(self) -> str:
        return self._manga_search

    @Property(bool, notify=mangaCatalogChanged)
    def mangaSortAsc(self) -> bool:
        return self._manga_sort_asc

    @Property("QVariantMap", notify=mangaReaderChanged)
    def mangaReaderChapter(self) -> dict[str, Any]:
        return self._manga_reader_chapter

    @Property("QVariantList", notify=mangaReaderChanged)
    def mangaReaderPages(self) -> list[dict[str, Any]]:
        return self._manga_reader_pages

    @Property(bool, notify=mangaReaderChanged)
    def mangaReaderLoading(self) -> bool:
        return self._manga_reader_loading

    @Property(str, notify=mangaReaderChanged)
    def mangaReaderError(self) -> str:
        return self._manga_reader_error

    @Property(int, notify=mangaReaderChanged)
    def mangaReaderStartPage(self) -> int:
        return self._manga_reader_start_page

    # ---------- Normal One Piece (animesuge.cz) Properties ----------
    @Property("QVariantMap", notify=normalOpCatalogChanged)
    def normalOpInfo(self) -> dict[str, Any]:
        return self._normal_op_info

    @Property("QVariantList", notify=normalOpCatalogChanged)
    def normalOpEpisodes(self) -> list[dict[str, Any]]:
        return self._normal_op_filtered_eps

    @Property("QVariantList", notify=normalOpCatalogChanged)
    def normalOpRanges(self) -> list[dict[str, Any]]:
        return self._normal_op_ranges

    @Property(str, notify=normalOpCatalogChanged)
    def normalOpSelectedRange(self) -> str:
        return self._normal_op_selected_range

    @Property("QVariantMap", notify=normalOpCatalogChanged)
    def normalOpProgressSummary(self) -> dict[str, Any]:
        return self._normal_op_progress_summary

    @Property(bool, notify=normalOpCatalogChanged)
    def normalOpLoading(self) -> bool:
        return self._normal_op_loading

    @Property(str, notify=normalOpCatalogChanged)
    def normalOpError(self) -> str:
        return self._normal_op_error

    @Property(str, notify=normalOpCatalogChanged)
    def normalOpSearchQuery(self) -> str:
        return self._normal_op_search

    @Property(str, notify=normalOpCatalogChanged)
    def normalOpAudioMode(self) -> str:
        return self._normal_op_audio_mode

    @Property("QVariantMap", notify=normalOpPlayerChanged)
    def normalOpActiveEp(self) -> dict[str, Any]:
        return self._normal_op_active_ep

    @Property("QVariantList", notify=normalOpPlayerChanged)
    def normalOpServers(self) -> list[dict[str, Any]]:
        return self._normal_op_servers

    @Property(str, notify=normalOpPlayerChanged)
    def normalOpActiveServerId(self) -> str:
        return self._normal_op_active_server_id

    @Property(bool, notify=normalOpPlayerChanged)
    def normalOpActiveEpWatched(self) -> bool:
        if not self._normal_op_active_ep:
            return False
        num = float(self._normal_op_active_ep.get("number") or 0.0)
        prog = self.db.get_all_normal_op_progress().get(num)
        return bool(prog and prog.get("completed"))

    # ---------- Helpers ----------
    def _art_url(self, remote_url: str) -> str:
        return self.artwork.get_local_url(remote_url, prefetch=True)

    def _get_arc_episodes(self, arc: dict[str, Any], mode_override: str = "") -> list[dict[str, Any]]:
        slug = arc["slug"]
        mode = mode_override or str(self._settings["source_mode"])
        pref_res = int(self._settings["preferred_resolution"])
        show_sub = bool(self._settings["show_sub_fallback"])
        muhn_files = (self._muhn_folders.get(slug) or {}).get("files") or []
        eps = self.catalog.build_arc_episodes(
            arc=arc,
            muhn_files=muhn_files,
            source_mode=mode,
            preferred_res=pref_res,
            show_sub_fallback=show_sub,
        )
        return eps

    def _enrich_episode(
        self,
        ep: dict[str, Any],
        progress_map: dict[str, dict[str, Any]],
        disk_map: dict[str, dict[str, Any]],
        pinned_keys: set[str],
    ) -> dict[str, Any]:
        key = ep["episode_key"]
        prog = progress_map.get(key)
        disk = disk_map.get(key)
        dur = float((prog and prog.get("duration_sec")) or ep.get("duration_sec") or 0.0)
        pos = float((prog and prog.get("position_sec")) or 0.0)
        completed = bool(prog and prog.get("completed"))
        if completed and dur > 0:
            frac = 1.0
        elif dur > 0 and pos > 0:
            frac = min(1.0, pos / dur)
        else:
            frac = 0.0

        remaining_label = ""
        if not completed and dur > 0 and pos > 5:
            remaining_label = f"{format_time(dur - pos)} left"
        elif ep.get("duration_label"):
            remaining_label = ep["duration_label"]

        return {
            **ep,
            "still_local": self._art_url(ep.get("still_url") or ""),
            "position_sec": pos,
            "duration_sec": dur,
            "completed": completed,
            "progress_fraction": round(frac, 4),
            "remaining_label": remaining_label,
            "last_watched_at": float(prog["last_watched_at"]) if prog else 0.0,
            "download_status": disk["status"] if disk else "none",
            "download_progress": disk["progress"] if disk else 0.0,
            "downloaded_bytes": disk["downloaded_bytes"] if disk else 0,
            "total_size": disk["total_size"] if disk else 0,
            "is_pinned": key in pinned_keys,
        }

    def _enrich_arc(
        self,
        arc: dict[str, Any],
        progress_map: dict[str, dict[str, Any]],
        disk_map: dict[str, dict[str, Any]],
        pinned_keys: set[str],
    ) -> dict[str, Any]:
        slug = arc["slug"]
        eps = self._get_arc_episodes(arc)
        self._arc_episodes_cache[slug] = eps
        for ep in eps:
            self._episode_index[ep["episode_key"]] = ep

        op_parts = arc.get("onepace_parts") or []
        op_dub_count = sum(1 for p in op_parts if p.get("has_dub"))
        muhn_info = self._muhn_folders.get(slug)
        muhn_files = (muhn_info or {}).get("files") or []
        has_muhn = bool(muhn_info)

        watched_count = 0
        in_progress_count = 0
        downloaded_count = 0
        last_ts = 0.0
        for ep in eps:
            k = ep["episode_key"]
            p = progress_map.get(k)
            if p:
                last_ts = max(last_ts, float(p["last_watched_at"]))
                if p["completed"]:
                    watched_count += 1
                elif p["position_sec"] > 5:
                    in_progress_count += 1
            if k in disk_map:
                downloaded_count += 1

        total_eps = len(eps) if eps else len(op_parts)
        dub_eps = sum(1 for ep in eps if ep.get("is_dub"))
        if op_dub_count == len(op_parts) and op_parts:
            dub_badge = "One Pace Dub"
            source_tag = "onepace"
        elif op_dub_count == 0 and has_muhn:
            dub_badge = "Muhn Pace Dub"
            source_tag = "muhn"
        elif has_muhn:
            dub_badge = "One Pace + Muhn"
            source_tag = "hybrid"
        elif op_dub_count > 0:
            dub_badge = f"Dub {op_dub_count}/{len(op_parts)}"
            source_tag = "onepace"
        else:
            dub_badge = "Sub Only"
            source_tag = "sub"

        frac = (watched_count / total_eps) if total_eps > 0 else 0.0
        return {
            "slug": slug,
            "order": arc["order"],
            "title": arc["title"],
            "saga": arc["saga"],
            "special": bool(arc.get("special")),
            "unfinished": bool(arc.get("unfinished")),
            "description": arc.get("description") or "",
            "chapters": arc.get("chapters") or "",
            "episodes_covered": arc.get("episodes") or "",
            "duration_label": arc.get("duration_label") or "",
            "backdrop_url": arc.get("backdrop_url") or "",
            "backdrop_local": self._art_url(arc.get("backdrop_url") or ""),
            "episode_count": total_eps,
            "onepace_count": len(op_parts),
            "onepace_dub_count": op_dub_count,
            "muhn_count": len(muhn_files),
            "has_muhn": has_muhn,
            "dub_count": dub_eps,
            "dub_badge": dub_badge,
            "source_tag": source_tag,
            "watched_count": watched_count,
            "in_progress_count": in_progress_count,
            "downloaded_count": downloaded_count,
            "progress_fraction": round(frac, 4),
            "last_watched_at": last_ts,
        }

    def _rebuild_all_views(self) -> None:
        self._arcs_by_slug = {a["slug"]: a for a in self._arcs}
        self._episode_index.clear()
        progress_map = self.db.get_all_progress()
        disk_list = self.downloads_mgr.list_disk_entries()
        disk_map = {d["episode_key"]: d for d in disk_list}
        pinned_keys = self.db.get_pinned_keys()

        all_enriched = [
            self._enrich_arc(a, progress_map, disk_map, pinned_keys)
            for a in self._arcs
        ]
        # Also ensure Muhn-only / alternate-mode episodes are indexed if already loaded
        for arc in self._arcs:
            slug = arc["slug"]
            muhn_files = (self._muhn_folders.get(slug) or {}).get("files") or []
            if muhn_files:
                for ep in self.catalog.build_arc_episodes(arc, muhn_files, "muhn", int(self._settings["preferred_resolution"]), True):
                    self._episode_index.setdefault(ep["episode_key"], ep)
            for ep in self.catalog.build_arc_episodes(arc, [], "onepace", int(self._settings["preferred_resolution"]), True):
                self._episode_index.setdefault(ep["episode_key"], ep)

        self._all_arcs_model = all_enriched

        # Group into Netflix sagas
        saga_buckets: dict[str, list[dict[str, Any]]] = {}
        for item in all_enriched:
            saga_buckets.setdefault(item["saga"], []).append(item)

        sagas_out: list[dict[str, Any]] = []
        for saga_name, _ in SAGA_ORDER:
            bucket = saga_buckets.pop(saga_name, [])
            if bucket:
                sagas_out.append({"name": saga_name, "arcs": bucket})
        for remaining_name, bucket in saga_buckets.items():
            if bucket:
                sagas_out.append({"name": remaining_name, "arcs": bucket})
        self._sagas_model = sagas_out

        # Build Continue Watching shelf & Hero banner
        continue_items: list[dict[str, Any]] = []
        seen_continue_keys: set[str] = set()
        recent_rows = self.db.get_recent_progress(limit=25)

        for row in recent_rows:
            k = row["episode_key"]
            ep = self._episode_index.get(k)
            if not ep:
                continue
            if not row["completed"] and row["position_sec"] >= 3.0:
                enriched = self._enrich_episode(ep, progress_map, disk_map, pinned_keys)
                enriched["action_label"] = f"Resume at {format_time(row['position_sec'])}"
                continue_items.append(enriched)
                seen_continue_keys.add(k)
            elif row["completed"]:
                nxt = self._find_next_episode(k)
                if nxt and nxt["episode_key"] not in seen_continue_keys:
                    nxt_prog = progress_map.get(nxt["episode_key"])
                    if not (nxt_prog and nxt_prog["completed"]):
                        enriched = self._enrich_episode(nxt, progress_map, disk_map, pinned_keys)
                        enriched["action_label"] = "Next Episode"
                        continue_items.append(enriched)
                        seen_continue_keys.add(nxt["episode_key"])
            if len(continue_items) >= 12:
                break

        self._continue_model = continue_items

        # Hero Banner: top Continue Watching item, else Romance Dawn Ep 01
        if continue_items:
            top = dict(continue_items[0])
            arc = self._arcs_by_slug.get(top["arc_slug"]) or {}
            top["backdrop_local"] = self._art_url(arc.get("backdrop_url") or top.get("still_url") or "")
            top["arc_episodes_covered"] = arc.get("episodes") or ""
            top["arc_chapters"] = arc.get("chapters") or ""
            self._hero_item = top
        elif all_enriched:
            first_arc = self._arcs[0]
            first_eps = self._arc_episodes_cache.get(first_arc["slug"]) or []
            if first_eps:
                ep = self._enrich_episode(first_eps[0], progress_map, disk_map, pinned_keys)
                ep["backdrop_local"] = self._art_url(first_arc.get("backdrop_url") or "")
                ep["action_label"] = "Start Watching"
                ep["arc_episodes_covered"] = first_arc.get("episodes") or ""
                ep["arc_chapters"] = first_arc.get("chapters") or ""
                self._hero_item = ep
            else:
                self._hero_item = {}
        else:
            self._hero_item = {}

        self._downloads_model = disk_list
        self._series_progress = self._compute_series_progress(progress_map)
        self._apply_filters()

        if self._selected_arc_slug and self._selected_arc_slug in self._arcs_by_slug:
            self._rebuild_selected_arc()

        self.catalogChanged.emit()
        self.continueWatchingChanged.emit()
        self.heroChanged.emit()
        self.seriesProgressChanged.emit()
        self.downloadsChanged.emit()

    def _compute_series_progress(
        self, progress_map: dict[str, dict[str, Any]]
    ) -> dict[str, Any]:
        """Compute caught-up progress across all main-series One Pace / Muhn Pace arcs.

        Everything chronologically before the user's furthest watched/in-progress episode
        is counted automatically so mid-anime switchers see accurate remaining progress.
        """
        timeline: list[dict[str, Any]] = []
        main_arcs = [a for a in self._arcs if not a.get("special")]
        for arc in main_arcs:
            slug = arc["slug"]
            eps = self._arc_episodes_cache.get(slug)
            if eps is None:
                eps = self._get_arc_episodes(arc, mode_override="auto")
            if not eps:
                continue
            arc_dur = parse_duration_seconds(arc.get("duration_label") or "")
            per_ep_fallback = (arc_dur / len(eps)) if arc_dur > 0 else 1500.0
            for ep in eps:
                k = ep["episode_key"]
                prog = progress_map.get(k)
                ep_dur = float(
                    (prog and prog.get("duration_sec"))
                    or ep.get("duration_sec")
                    or per_ep_fallback
                )
                if ep_dur <= 60.0:
                    ep_dur = per_ep_fallback
                timeline.append(
                    {
                        "episode_key": k,
                        "arc_slug": slug,
                        "arc_title": arc["title"],
                        "episode_num": int(ep["episode_num"]),
                        "duration_sec": ep_dur,
                        "prog": prog,
                    }
                )

        total_eps = len(timeline)
        total_arcs = len(main_arcs)
        if total_eps == 0:
            return {
                "hasProgress": False,
                "totalEpisodes": 0,
                "completedEpisodes": 0,
                "episodesLeft": 0,
                "priorAssumedCount": 0,
                "currentArcTitle": "",
                "currentEpisodeNum": 0,
                "percentComplete": 0.0,
                "progressFraction": 0.0,
                "timeWatchedLabel": "0m",
                "timeLeftLabel": "0m left",
                "totalDurationLabel": "0m",
                "arcsCompleted": 0,
                "totalArcs": total_arcs,
                "arcsLeft": total_arcs,
                "isCaughtUp": False,
            }

        total_dur_sec = sum(item["duration_sec"] for item in timeline)
        frontier_idx = -1
        earliest_idx = -1
        for idx, item in enumerate(timeline):
            p = item["prog"]
            if p and (p.get("completed") or float(p.get("position_sec") or 0.0) >= 5.0):
                frontier_idx = idx
                if earliest_idx == -1:
                    earliest_idx = idx

        if frontier_idx == -1:
            return {
                "hasProgress": False,
                "totalEpisodes": total_eps,
                "completedEpisodes": 0,
                "episodesLeft": total_eps,
                "priorAssumedCount": 0,
                "currentArcTitle": timeline[0]["arc_title"],
                "currentEpisodeNum": timeline[0]["episode_num"],
                "percentComplete": 0.0,
                "progressFraction": 0.0,
                "timeWatchedLabel": "0m",
                "timeLeftLabel": f"~{format_hours_minutes(total_dur_sec)} left",
                "totalDurationLabel": f"~{format_hours_minutes(total_dur_sec)}",
                "arcsCompleted": 0,
                "totalArcs": total_arcs,
                "arcsLeft": total_arcs,
                "isCaughtUp": False,
            }

        # Everything before frontier_idx counts as watched; check frontier itself
        frontier_item = timeline[frontier_idx]
        fp = frontier_item["prog"] or {}
        frontier_done = bool(fp.get("completed"))
        completed_eps = frontier_idx + (1 if frontier_done else 0)
        episodes_left = max(0, total_eps - completed_eps)

        watched_sec = sum(item["duration_sec"] for item in timeline[:frontier_idx])
        if frontier_done:
            watched_sec += frontier_item["duration_sec"]
        else:
            watched_sec += min(
                frontier_item["duration_sec"], max(0.0, float(fp.get("position_sec") or 0.0))
            )
        remaining_sec = max(0.0, total_dur_sec - watched_sec)
        frac = min(1.0, watched_sec / total_dur_sec) if total_dur_sec > 0 else 0.0

        # Count how many episodes before frontier were implicitly assumed caught up
        prior_assumed = max(0, earliest_idx)
        for idx in range(earliest_idx, frontier_idx):
            p = timeline[idx]["prog"]
            if not (p and p.get("completed")):
                prior_assumed += 1

        # Count arcs completed (arcs strictly before frontier's arc, or frontier's arc if finished)
        arc_counts: dict[str, tuple[int, int]] = {}
        for idx, item in enumerate(timeline):
            s = item["arc_slug"]
            done, tot = arc_counts.get(s, (0, 0))
            is_done = idx < completed_eps
            arc_counts[s] = (done + (1 if is_done else 0), tot + 1)
        arcs_completed = sum(1 for done, tot in arc_counts.values() if tot > 0 and done >= tot)
        arcs_left = max(0, len(arc_counts) - arcs_completed)

        return {
            "hasProgress": True,
            "totalEpisodes": total_eps,
            "completedEpisodes": completed_eps,
            "episodesLeft": episodes_left,
            "priorAssumedCount": prior_assumed,
            "currentArcTitle": frontier_item["arc_title"],
            "currentEpisodeNum": frontier_item["episode_num"],
            "frontierCompleted": frontier_done,
            "percentComplete": round(frac * 100.0, 1),
            "progressFraction": round(frac, 4),
            "timeWatchedLabel": f"~{format_hours_minutes(watched_sec)}",
            "timeLeftLabel": f"~{format_hours_minutes(remaining_sec)} left" if remaining_sec >= 60 else "Caught up!",
            "totalDurationLabel": f"~{format_hours_minutes(total_dur_sec)}",
            "arcsCompleted": arcs_completed,
            "totalArcs": len(arc_counts),
            "arcsLeft": arcs_left,
            "isCaughtUp": episodes_left == 0,
        }

    def _apply_filters(self) -> None:
        q = self._search_query.strip().lower()
        flt = self._active_filter
        out: list[dict[str, Any]] = []
        for a in self._all_arcs_model:
            if q:
                hay = f"{a['title']} {a['saga']} {a['description']}".lower()
                if q not in hay:
                    continue
            if flt == "in_progress" and a["in_progress_count"] == 0 and not (0 < a["watched_count"] < a["episode_count"]):
                continue
            elif flt == "unwatched" and a["episode_count"] > 0 and a["watched_count"] >= a["episode_count"]:
                continue
            elif flt == "onepace" and a["onepace_dub_count"] == 0:
                continue
            elif flt == "muhn" and not a["has_muhn"]:
                continue
            elif flt == "downloaded" and a["downloaded_count"] == 0:
                continue
            out.append(a)
        self._filtered_arcs_model = out
        self.filteredArcsChanged.emit()

    def _rebuild_selected_arc(self) -> None:
        arc = self._arcs_by_slug.get(self._selected_arc_slug)
        if not arc:
            self._selected_arc_payload = {}
            self.selectedArcChanged.emit()
            return
        slug = arc["slug"]
        mode = self._selected_arc_mode_override or str(self._settings["source_mode"])
        eps = self._get_arc_episodes(arc, mode_override=mode)
        for ep in eps:
            self._episode_index[ep["episode_key"]] = ep

        progress_map = self.db.get_all_progress()
        disk_map = {d["episode_key"]: d for d in self.downloads_mgr.list_disk_entries()}
        pinned_keys = self.db.get_pinned_keys()
        enriched_eps = [self._enrich_episode(ep, progress_map, disk_map, pinned_keys) for ep in eps]

        # Determine next episode to resume/watch in this arc
        resume_key = ""
        for ep in enriched_eps:
            if not ep["completed"] and ep["position_sec"] > 3:
                resume_key = ep["episode_key"]
                break
        if not resume_key:
            for ep in enriched_eps:
                if not ep["completed"]:
                    resume_key = ep["episode_key"]
                    break
        if not resume_key and enriched_eps:
            resume_key = enriched_eps[0]["episode_key"]

        op_parts = arc.get("onepace_parts") or []
        op_dub_count = sum(1 for p in op_parts if p.get("has_dub"))
        muhn_info = self._muhn_folders.get(slug)
        muhn_files = (muhn_info or {}).get("files") or []
        skip_rule = self.db.get_arc_skip_rule(slug)

        self._selected_arc_payload = {
            "slug": slug,
            "title": arc["title"],
            "saga": arc["saga"],
            "description": arc.get("description") or "",
            "chapters": arc.get("chapters") or "",
            "episodes_covered": arc.get("episodes") or "",
            "duration_label": arc.get("duration_label") or "",
            "unfinished": bool(arc.get("unfinished")),
            "backdrop_local": self._art_url(arc.get("backdrop_url") or ""),
            "source_mode": mode,
            "has_muhn": bool(muhn_info),
            "muhn_loading": slug in self._muhn_fetching,
            "muhn_count": len(muhn_files),
            "onepace_count": len(op_parts),
            "onepace_dub_count": op_dub_count,
            "resume_episode_key": resume_key,
            "torrents": arc.get("torrents") or [],
            "skip_rule": skip_rule,
            "episodes": enriched_eps,
        }
        self.selectedArcChanged.emit()

    def _find_arc_sequence(self, episode_key: str) -> tuple[list[dict[str, Any]], int]:
        ep = self._episode_index.get(episode_key)
        if not ep:
            return [], -1
        slug = ep["arc_slug"]
        arc = self._arcs_by_slug.get(slug)
        if not arc:
            return [], -1

        # Prefer current arc episode list if it contains episode_key
        candidates = [
            self._get_arc_episodes(arc, mode_override=self._selected_arc_mode_override or ""),
            self._get_arc_episodes(arc, mode_override="auto"),
            self._get_arc_episodes(arc, mode_override=ep["source"]),
        ]
        for seq in candidates:
            for idx, item in enumerate(seq):
                if item["episode_key"] == episode_key:
                    return seq, idx
        return [], -1

    def _find_next_episode(self, episode_key: str) -> dict[str, Any] | None:
        seq, idx = self._find_arc_sequence(episode_key)
        if idx != -1 and idx + 1 < len(seq):
            return seq[idx + 1]
        # Cross into next arc chronologically!
        ep = self._episode_index.get(episode_key)
        if not ep:
            return None
        cur_arc = self._arcs_by_slug.get(ep["arc_slug"])
        if not cur_arc:
            return None
        cur_order = int(cur_arc["order"])
        for a in self._arcs:
            if int(a["order"]) > cur_order and not a.get("special"):
                next_eps = self._get_arc_episodes(a, mode_override="auto")
                if next_eps:
                    return next_eps[0]
        return None

    def _find_prev_episode(self, episode_key: str) -> dict[str, Any] | None:
        seq, idx = self._find_arc_sequence(episode_key)
        if idx > 0:
            return seq[idx - 1]
        return None

    def _recompute_skip_info(self) -> None:
        ep = self._active_episode
        if not ep:
            self._skip_info = self._empty_skip_info()
            self.skipInfoChanged.emit()
            return
        ep_key = ep["episode_key"]
        arc_slug = ep["arc_slug"]
        arc_rule = self.db.get_arc_skip_rule(arc_slug)
        ep_rule = self.db.get_episode_skip_rule(ep_key)
        ch_skips = _extract_chapter_skips(self._active_chapters)

        quick = float(
            arc_rule.get("quick_skip_seconds")
            if arc_rule.get("quick_skip_seconds") is not None
            else self._settings["quick_skip_seconds"]
        )
        outro_from_end = float(
            arc_rule.get("outro_from_end")
            if arc_rule.get("outro_from_end") is not None
            else self._settings["outro_trigger_seconds"]
        )

        # Priority: episode rule -> arc rule -> MP4 chapter -> Miruro skipTimes
        intro_start: float | None = None
        intro_end: float | None = None
        intro_label = "Skip Intro"
        if ep_rule.get("intro_end") is not None:
            intro_start = float(ep_rule.get("intro_start") or 0.0)
            intro_end = float(ep_rule["intro_end"])
        elif arc_rule.get("intro_end") is not None:
            intro_start = float(arc_rule.get("intro_start") or 0.0)
            intro_end = float(arc_rule["intro_end"])
        elif ch_skips["intro_end"] is not None:
            intro_start = float(ch_skips["intro_start"] or 0.0)
            intro_end = float(ch_skips["intro_end"])
            intro_label = str(ch_skips["intro_label"] or "Skip Intro")
        elif ep.get("source") == "normal_op" and self._normal_op_skip_times.get("intro_end") is not None:
            intro_start = float(self._normal_op_skip_times.get("intro_start") or 0.0)
            intro_end = float(self._normal_op_skip_times["intro_end"])

        outro_start: float | None = None
        if ep_rule.get("outro_start") is not None:
            outro_start = float(ep_rule["outro_start"])
        elif arc_rule.get("outro_start") is not None:
            outro_start = float(arc_rule["outro_start"])
        elif ch_skips["outro_start"] is not None:
            outro_start = float(ch_skips["outro_start"])
        elif ep.get("source") == "normal_op" and self._normal_op_skip_times.get("outro_start") is not None:
            outro_start = float(self._normal_op_skip_times["outro_start"])

        is_exact = intro_start is not None and intro_end is not None and intro_end > intro_start + 3.0
        self._skip_info = {
            "hasIntro": is_exact,
            "introStart": float(intro_start) if is_exact else 0.0,
            "introEnd": float(intro_end) if is_exact else 0.0,
            "introLabel": intro_label,
            "isExactIntro": is_exact,
            "hasOutro": outro_start is not None,
            "outroStart": float(outro_start) if outro_start is not None else 0.0,
            "outroFromEnd": outro_from_end,
            "quickSkipSeconds": quick,
        }
        self.skipInfoChanged.emit()

    # ---------- Internal signal slots ----------
    @Slot(str, str)
    def _on_artwork_ready(self, _remote: str, _local: str) -> None:
        if not self._art_timer.isActive():
            self._art_timer.start()

    @Slot(str)
    def _on_download_update(self, episode_key: str) -> None:
        self._downloads_model = self.downloads_mgr.list_disk_entries()
        self.downloadsChanged.emit()
        if self._active_episode and self._active_episode.get("episode_key") == episode_key:
            self._tick_stream_stats()

    @Slot(str, int, float, list)
    def _on_meta_ready(
        self, episode_key: str, total_size: int, duration_sec: float, chapters: list[Any]
    ) -> None:
        self.db.save_episode_meta(episode_key, total_size, duration_sec, chapters)
        if self._active_episode and self._active_episode.get("episode_key") == episode_key:
            if duration_sec > 0:
                self._active_episode["duration_sec"] = duration_sec
                self.activeEpisodeChanged.emit()
            self._active_chapters = list(chapters)
            self._recompute_skip_info()

    @Slot(list)
    def _on_startup_updates_done(self, notes: list[Any]) -> None:
        self._startup_check_running = False
        if self._shutting_down:
            return
        self._arcs = self.catalog.load_cached_arcs()
        self._muhn_folders = self.db.get_all_muhn_folders()
        if self._arcs:
            self._rebuild_all_views()
        cached_nop = self.normal_op.load_cached() or {}
        if cached_nop.get("episodes"):
            self._normal_op_info = dict(cached_nop.get("info") or self._normal_op_info)
            self._normal_op_all_eps = list(cached_nop.get("episodes") or [])
            self._rebuild_normal_op_views()
        cached_mg = self.manga.load_cached() or {}
        if cached_mg.get("chapters"):
            self._manga_info = dict(cached_mg.get("info") or self._manga_info)
            self._manga_all_chapters = list(cached_mg.get("chapters") or [])
            self._rebuild_manga_views()
        clean_notes = [str(n) for n in (notes or []) if n]
        if clean_notes:
            self.toastRequested.emit("New releases: " + ", ".join(clean_notes), "success")

    def _startup_check_for_updates(self) -> None:
        if self._shutting_down or self._startup_check_running or self._loading_catalog:
            return
        self._startup_check_running = True
        prev_op_total = sum(len(a.get("onepace_parts") or []) for a in self._arcs)
        prev_op_dub = sum(
            1 for a in self._arcs for p in (a.get("onepace_parts") or []) if p.get("has_dub")
        )
        prev_muhn_total = sum(len((m or {}).get("files") or []) for m in self._muhn_folders.values())
        prev_nop_total = len(self._normal_op_all_eps)
        prev_manga_total = len(self._manga_all_chapters)

        def _check() -> None:
            notes: list[str] = []
            try:
                if self._shutting_down:
                    return
                arcs = self.catalog.refresh_onepace_catalog(timeout=18.0)
                new_op_total = sum(len(a.get("onepace_parts") or []) for a in arcs)
                new_op_dub = sum(
                    1 for a in arcs for p in (a.get("onepace_parts") or []) if p.get("has_dub")
                )
                if prev_op_total > 0 and new_op_total > prev_op_total:
                    d = new_op_total - prev_op_total
                    notes.append(f"+{d} One Pace ep" if d == 1 else f"+{d} One Pace eps")
                elif prev_op_dub > 0 and new_op_dub > prev_op_dub:
                    d = new_op_dub - prev_op_dub
                    notes.append(f"+{d} One Pace dub")
                if arcs and not self._shutting_down:
                    mapped = self.catalog.refresh_muhn_root(arcs, timeout=18.0)
                    existing = self.db.get_all_muhn_folders()
                    now_ts = time.time()
                    for slug, meta in mapped.items():
                        if self._shutting_down:
                            return
                        cur = existing.get(slug)
                        stale = (not cur) or (not cur.get("files")) or (
                            (now_ts - float(cur.get("updated_at") or 0.0)) > 6 * 3600.0
                        )
                        if stale:
                            try:
                                self.catalog.fetch_muhn_arc_files(
                                    slug, meta["folder_id"], meta["folder_name"], timeout=15.0
                                )
                            except Exception:
                                pass
                    new_muhn_total = sum(
                        len((m or {}).get("files") or [])
                        for m in self.db.get_all_muhn_folders().values()
                    )
                    if prev_muhn_total > 0 and new_muhn_total > prev_muhn_total:
                        d = new_muhn_total - prev_muhn_total
                        notes.append(f"+{d} Muhn Pace ep" if d == 1 else f"+{d} Muhn Pace eps")
            except Exception:
                pass

            try:
                if not self._shutting_down:
                    self.subtitles.refresh_index(force=False)
            except Exception:
                pass

            try:
                if not self._shutting_down:
                    nop = self.normal_op.refresh(force=True, timeout=18.0)
                    new_nop = len(nop.get("episodes") or [])
                    if prev_nop_total > 0 and new_nop > prev_nop_total:
                        d = new_nop - prev_nop_total
                        notes.append(f"+{d} One Piece ep" if d == 1 else f"+{d} One Piece eps")
            except Exception:
                pass

            try:
                if not self._shutting_down:
                    mg = self.manga.refresh(force=True, timeout=18.0)
                    new_mg = len(mg.get("chapters") or [])
                    if prev_manga_total > 0 and new_mg > prev_manga_total:
                        d = new_mg - prev_manga_total
                        notes.append(f"+{d} Manga ch")
            except Exception:
                pass

            if not self._shutting_down:
                self._dispatchStartupUpdates.emit(notes)

        threading.Thread(target=_check, name="paceflix-startup-check", daemon=True).start()

    @Slot(bool, str)
    def _on_catalog_done(self, ok: bool, msg: str) -> None:
        self._loading_catalog = False
        self._catalog_error = "" if ok else msg
        self._catalog_status = msg if ok else ""
        self._arcs = self.catalog.load_cached_arcs()
        self._muhn_folders = self.db.get_all_muhn_folders()
        self._rebuild_all_views()
        cached_nop = self.normal_op.load_cached() or {}
        if cached_nop.get("episodes"):
            self._normal_op_info = dict(cached_nop.get("info") or self._normal_op_info)
            self._normal_op_all_eps = list(cached_nop.get("episodes") or [])
            self._rebuild_normal_op_views()
        cached_mg = self.manga.load_cached() or {}
        if cached_mg.get("chapters"):
            self._manga_info = dict(cached_mg.get("info") or self._manga_info)
            self._manga_all_chapters = list(cached_mg.get("chapters") or [])
            self._rebuild_manga_views()
        self.loadingChanged.emit()
        if ok:
            self.toastRequested.emit("Synced One Pace, Muhn Pace, One Piece & Manga", "success")
        else:
            self.toastRequested.emit(f"Catalog refresh issue: {msg}", "warning")

    @Slot(str, bool, str)
    def _on_muhn_arc_done(self, arc_slug: str, ok: bool, msg: str) -> None:
        self._muhn_fetching.discard(arc_slug)
        self._muhn_folders = self.db.get_all_muhn_folders()
        self._rebuild_all_views()
        if not ok and msg:
            self.toastRequested.emit(msg, "warning")

    @Slot(bool)
    def _on_subtitle_index_done(self, ok: bool) -> None:
        if ok and self._active_episode:
            self._prepare_subtitles_for_active(auto_select=True)

    @Slot(str, str, list, str)
    def _on_subtitles_ready(
        self, ep_key: str, track_id: str, cues: list[Any], err: str
    ) -> None:
        if not self._active_episode or self._active_episode.get("episode_key") != ep_key:
            return
        if self._active_sub_track_id != track_id:
            return
        self._sub_loading = False
        if err or not cues:
            reason = err or "No dialogue cues found in subtitle track"
            print(f"[PaceFlix subtitles] {ep_key} ({track_id}) failed: {reason}", file=sys.stderr, flush=True)
            # Automatically fall back from en_cc to en_sub if available
            if track_id == "en_cc" and any(t["id"] == "en_sub" for t in self._sub_tracks):
                self._load_subtitle_track("en_sub", persist=False)
                self.toastRequested.emit("English CC unavailable — switched to English Subs", "warning")
                return
            self._sub_cues = []
            self._sub_starts = []
            self._sub_max_ends = []
            self._sub_status = reason
            self._sub_bottom_text = ""
            self._sub_top_text = ""
            self.subtitleStateChanged.emit()
            self.subtitleCueChanged.emit()
            self.toastRequested.emit(f"Subtitles unavailable: {reason}", "warning")
            return
        self._set_loaded_cues(cues)
        self._sub_status = f"{len(cues)} cues loaded"
        self.subtitleStateChanged.emit()
        self._update_active_cue(self._sub_last_pos_sec)

    def _set_loaded_cues(self, cues: list[dict[str, Any]]) -> None:
        self._sub_cues = cues
        self._sub_starts = [float(c["start"]) for c in cues]
        max_ends: list[float] = []
        running = 0.0
        for c in cues:
            end = float(c["end"])
            if end > running:
                running = end
            max_ends.append(running)
        self._sub_max_ends = max_ends

    def _update_active_cue(self, pos_sec: float) -> None:
        self._sub_last_pos_sec = pos_sec
        if self._active_sub_track_id == "off" or not self._sub_cues:
            if self._sub_bottom_text or self._sub_top_text:
                self._sub_bottom_text = ""
                self._sub_top_text = ""
                self.subtitleCueChanged.emit()
            return
        t = pos_sec - self._sub_offset_sec
        hi = bisect.bisect_right(self._sub_starts, t) - 1
        top_lines: list[str] = []
        bot_lines: list[str] = []
        # Scan backwards while prefix max_end >= t (fast O(log N) + tiny active window)
        idx = hi
        while idx >= 0 and self._sub_max_ends[idx] >= t:
            c = self._sub_cues[idx]
            if c["start"] <= t <= c["end"]:
                if c.get("top"):
                    top_lines.append(c["text"])
                else:
                    bot_lines.append(c["text"])
            idx -= 1
        top_lines.reverse()
        bot_lines.reverse()
        new_top = "<br/>".join(top_lines)
        new_bot = "<br/>".join(bot_lines)
        if new_top != self._sub_top_text or new_bot != self._sub_bottom_text:
            self._sub_top_text = new_top
            self._sub_bottom_text = new_bot
            self.subtitleCueChanged.emit()

    def _prepare_subtitles_for_active(self, auto_select: bool = True) -> None:
        if not self._active_episode:
            self._sub_tracks = []
            self._active_sub_track_id = "off"
            self._sub_cues = []
            self._sub_starts = []
            self._sub_max_ends = []
            self._sub_bottom_text = ""
            self._sub_top_text = ""
            self._sub_loading = False
            self._sub_status = ""
            self.subtitleStateChanged.emit()
            self.subtitleCueChanged.emit()
            return

        ep = self._active_episode
        ep_key = ep["episode_key"]
        pref = self.db.get_subtitle_pref(ep_key)
        self._sub_offset_sec = float(pref.get("offset_sec") or 0.0)
        tracks = self.subtitles.available_tracks(
            ep["arc_slug"], int(ep["episode_num"]), ep["source"]
        )
        self._sub_tracks = tracks

        if not auto_select:
            self.subtitleStateChanged.emit()
            return

        saved_track = str(pref.get("track_id") or "")
        enabled = bool(self._settings.get("subtitles_enabled", True))
        chosen = "off"
        if saved_track == "off":
            chosen = "off"
        elif saved_track and any(t["id"] == saved_track for t in tracks):
            chosen = saved_track
        elif enabled and tracks:
            if bool(self._settings.get("subtitle_prefer_cc", True)) and any(t["id"] == "en_cc" for t in tracks):
                chosen = "en_cc"
            elif any(t["id"] == "en_sub" for t in tracks):
                chosen = "en_sub"
            else:
                chosen = tracks[0]["id"]

        if chosen == "off":
            self._active_sub_track_id = "off"
            self._sub_cues = []
            self._sub_starts = []
            self._sub_max_ends = []
            self._sub_bottom_text = ""
            self._sub_top_text = ""
            self._sub_loading = False
            self._sub_status = "Off" if tracks else "No tracks found"
            self.subtitleStateChanged.emit()
            self.subtitleCueChanged.emit()
        else:
            self._load_subtitle_track(chosen, persist=False)

        # If subtitle index hasn't been synced yet, fetch it in the background
        if not self.subtitles.has_index():
            threading.Thread(
                target=self._fetch_subtitle_index_bg,
                name="paceflix-sub-idx",
                daemon=True,
            ).start()

    def _fetch_subtitle_index_bg(self) -> None:
        try:
            self.subtitles.refresh_index(force=False)
            self._dispatchSubtitleIndexDone.emit(True)
        except Exception:
            self._dispatchSubtitleIndexDone.emit(False)

    def _load_subtitle_track(self, track_id: str, persist: bool = True) -> None:
        if not self._active_episode:
            return
        ep_key = self._active_episode["episode_key"]
        self._active_sub_track_id = track_id
        if persist:
            self.db.save_subtitle_pref(ep_key, self._sub_offset_sec, track_id)

        if track_id == "off":
            self._sub_loading = False
            self._sub_cues = []
            self._sub_starts = []
            self._sub_max_ends = []
            self._sub_bottom_text = ""
            self._sub_top_text = ""
            self._sub_status = "Off"
            self.subtitleStateChanged.emit()
            self.subtitleCueChanged.emit()
            return

        match = next((t for t in self._sub_tracks if t["id"] == track_id), None)
        if not match:
            self._sub_loading = False
            self._sub_status = "Track unavailable"
            self.subtitleStateChanged.emit()
            return

        self._sub_loading = True
        self._sub_status = "Loading..."
        self._sub_bottom_text = ""
        self._sub_top_text = ""
        self._sub_req_seq += 1
        req_seq = self._sub_req_seq
        repo_path = str(match.get("repo_path") or "")
        remote_url = str(match.get("url") or "")
        remote_hdrs = match.get("headers") if isinstance(match.get("headers"), dict) else None
        self.subtitleStateChanged.emit()
        self.subtitleCueChanged.emit()

        def _fetch() -> None:
            try:
                if remote_url.startswith(("http://", "https://")):
                    raw_sub = self.normal_op.fetch_subtitle_text(remote_url, headers=remote_hdrs)
                    if "[Events]" in raw_sub[:8000]:
                        cues = parse_ass(raw_sub)
                    else:
                        cues = parse_srt_or_vtt(raw_sub)
                else:
                    cues = self.subtitles.fetch_and_parse(repo_path)
                if req_seq != self._sub_req_seq:
                    return
                self._dispatchSubtitlesReady.emit(ep_key, track_id, cues, "")
            except Exception as exc:
                if req_seq != self._sub_req_seq:
                    return
                self._dispatchSubtitlesReady.emit(ep_key, track_id, [], str(exc))

        threading.Thread(target=_fetch, name="paceflix-sub-dl", daemon=True).start()

    @Slot(str, str, float, str, str)
    def _on_bootstrap_done(
        self, ep_key: str, stream_url: str, start_pos: float, err: str, verify_url: str
    ) -> None:
        if not self._active_episode or self._active_episode.get("episode_key") != ep_key:
            return
        if err:
            self._stream_state = "error"
            self._stream_error = err
            self._stream_verify_url = verify_url
            self._active_stream_url = ""
            self.streamStateChanged.emit()
            return
        self._active_stream_url = stream_url
        self._stream_state = "ready"
        self._stream_error = ""
        self._stream_verify_url = ""
        self.streamStateChanged.emit()
        self._tick_stream_stats()
        self.playbackStartRequested.emit(stream_url, start_pos)

    def _tick_stream_stats(self) -> None:
        ep_key = self._active_episode.get("episode_key") if self._active_episode else ""
        if not ep_key:
            return
        stream = self.downloads_mgr.get_stream(ep_key)
        if not stream:
            return
        snap = stream.snapshot()
        self._stream_progress = float(snap["progress"])
        self._stream_complete = bool(snap["complete"])
        self._stream_ranges = snap["ranges"]
        if snap["complete"]:
            self._stream_speed_label = "Cached"
        elif snap["status"] == "downloading":
            if snap.get("provider") == "torrent":
                peers = int(snap.get("peers") or 0)
                seeds = int(snap.get("seeds") or 0)
                self._stream_speed_label = f"{format_bytes(snap['speed_bps'])}/s · {seeds}S/{peers}P"
            else:
                self._stream_speed_label = f"{format_bytes(snap['speed_bps'])}/s"
        elif snap["status"] == "error":
            self._stream_speed_label = "Paused (Error)"
        else:
            self._stream_speed_label = "Paused"
        if snap["total_size"] > 0:
            self._stream_bytes_label = (
                f"{format_bytes(snap['downloaded_bytes'])} / {format_bytes(snap['total_size'])}"
            )
        else:
            self._stream_bytes_label = "Starting..."
        self.streamStatsChanged.emit()

    def _flush_pending_auto_deletes(self, exclude_key: str = "") -> None:
        if not bool(self._settings["auto_delete_finished"]):
            self._pending_auto_delete.clear()
            return
        pinned = self.db.get_pinned_keys()
        to_remove = [k for k in list(self._pending_auto_delete) if k != exclude_key and k not in pinned]
        if not to_remove:
            return

        def _cleanup() -> None:
            time.sleep(0.25)  # Give FFmpeg a moment to drop the loopback HTTP socket
            total_freed = 0
            removed_names: list[str] = []
            for key in to_remove:
                self._pending_auto_delete.discard(key)
                self.server.unregister(key)
                freed = self.downloads_mgr.delete_episode(key)
                if freed > 0:
                    total_freed += freed
                    ep = self._episode_index.get(key)
                    removed_names.append(ep["title"] if ep else key)
            if total_freed > 0:
                label = removed_names[0] if len(removed_names) == 1 else f"{len(removed_names)} episodes"
                self._dispatchToast.emit(
                    f"Auto-deleted {label} ({format_bytes(total_freed)} freed)", "info"
                )
            self._dispatchDownloadUpdate.emit("")

        threading.Thread(target=_cleanup, name="paceflix-cleanup", daemon=True).start()

    # ---------- Public Slots for QML ----------
    @Slot()
    def refreshCatalog(self) -> None:
        if self._loading_catalog:
            return
        self._loading_catalog = True
        self._catalog_error = ""
        self._catalog_status = "Syncing One Pace & Muhn Pace..."
        self.loadingChanged.emit()

        def _worker() -> None:
            errors: list[str] = []
            arcs = self.catalog.load_cached_arcs()
            try:
                arcs = self.catalog.refresh_onepace_catalog()
            except Exception as exc:
                errors.append(f"One Pace: {exc}")
            if arcs:
                try:
                    mapped = self.catalog.refresh_muhn_root(arcs)
                    existing = self.db.get_all_muhn_folders()
                    for slug, meta in mapped.items():
                        cur = existing.get(slug)
                        if not cur or not cur.get("files"):
                            try:
                                self.catalog.fetch_muhn_arc_files(
                                    slug, meta["folder_id"], meta["folder_name"]
                                )
                            except Exception:
                                pass
                except Exception as exc:
                    errors.append(f"Muhn Pace: {exc}")
            try:
                self.subtitles.refresh_index(force=False)
            except Exception as exc:
                errors.append(f"Subtitles: {exc}")
            try:
                self.normal_op.refresh(force=True)
            except Exception as exc:
                errors.append(f"One Piece: {exc}")
            try:
                self.manga.refresh(force=True)
            except Exception as exc:
                errors.append(f"Manga: {exc}")
            if errors and not arcs:
                self._dispatchCatalogDone.emit(False, " | ".join(errors))
            elif errors:
                self._dispatchCatalogDone.emit(True, "Partial sync: " + " | ".join(errors))
            else:
                self._dispatchCatalogDone.emit(True, "Up to date")

        threading.Thread(target=_worker, name="paceflix-catalog", daemon=True).start()

    @Slot(str)
    def setSearchQuery(self, query: str) -> None:
        if self._search_query != query:
            self._search_query = query
            self.searchChanged.emit()
            self._apply_filters()

    @Slot(str)
    def setActiveFilter(self, flt: str) -> None:
        if self._active_filter != flt:
            self._active_filter = flt
            self.searchChanged.emit()
            self._apply_filters()

    @Slot(str)
    @Slot(str, str)
    def openArc(self, arc_slug: str, mode_override: str = "") -> None:
        self._selected_arc_slug = arc_slug
        self._selected_arc_mode_override = mode_override
        self._rebuild_selected_arc()

        # Lazy-fetch Muhn Pace folder listing if folder exists and hasn't been loaded yet
        muhn_info = self._muhn_folders.get(arc_slug)
        if muhn_info and not muhn_info.get("files") and arc_slug not in self._muhn_fetching:
            self._muhn_fetching.add(arc_slug)
            self._rebuild_selected_arc()

            def _fetch() -> None:
                try:
                    self.catalog.fetch_muhn_arc_files(
                        arc_slug, muhn_info["folder_id"], muhn_info["folder_name"]
                    )
                    self._dispatchMuhnArcDone.emit(arc_slug, True, "")
                except Exception as exc:
                    self._dispatchMuhnArcDone.emit(
                        arc_slug, False, f"Could not load Muhn Pace folder: {exc}"
                    )

            threading.Thread(target=_fetch, name="paceflix-muhn", daemon=True).start()

    @Slot(str)
    def setArcSourceMode(self, mode: str) -> None:
        self._selected_arc_mode_override = mode
        if self._selected_arc_slug:
            self._rebuild_selected_arc()

    @Slot(str)
    @Slot(str, int)
    @Slot(str, int, bool)
    @Slot(str, int, bool, str)
    def playEpisode(
        self,
        episode_key: str,
        resolution_override: int = 0,
        start_at_zero: bool = False,
        force_transport: str = "",
    ) -> None:
        ep = self._episode_index.get(episode_key)
        if not ep:
            self.toastRequested.emit("Episode metadata not found.", "error")
            return
        ep = dict(ep)

        # Allow switching resolution on the fly for One Pace episodes
        if resolution_override > 0 and ep["source"] == "onepace" and ep.get("streams"):
            href, res = pick_best_stream(ep["streams"], int(resolution_override))
            if href:
                ep["go_href"] = href
                ep["resolution"] = res

        host_pref = force_transport or str(self._settings.get("onepace_host") or "pixeldrain")
        use_magnet_first = (
            ep["source"] == "onepace"
            and bool(ep.get("has_magnet"))
            and host_pref == "magnet"
        )
        allow_magnet_fallback = (
            ep["source"] == "onepace"
            and bool(ep.get("has_magnet"))
            and host_pref == "fallback"
        )
        ep["transport"] = "torrent" if use_magnet_first else "http"

        # First detach player from any previous episode & flush auto-delete queue
        prev_key = self._active_episode.get("episode_key") if self._active_episode else ""
        self.playbackStopRequested.emit()
        self.server.unregister_hls("")
        self._normal_op_skip_times = {}
        if prev_key and prev_key != episode_key and not prev_key.startswith("normal_op:"):
            self._flush_pending_auto_deletes(exclude_key=episode_key)

        self._play_request_seq += 1
        req_seq = self._play_request_seq

        prog = self.db.get_progress(episode_key)
        start_pos = 0.0
        if not start_at_zero and prog and not prog["completed"] and prog["position_sec"] > 3.0:
            start_pos = float(prog["position_sec"])

        meta = self.db.get_episode_meta(episode_key)
        self._active_chapters = list(meta["chapters"]) if meta else []

        self._active_episode = {
            **ep,
            "is_pinned": self.db.is_pinned(episode_key),
            "still_local": self._art_url(ep.get("still_url") or ""),
        }
        self._active_stream_url = ""
        self._stream_state = "resolving"
        self._stream_error = ""
        self._stream_verify_url = ""
        self._stream_progress = 0.0
        self._stream_speed_label = "Connecting to peers..." if use_magnet_first else "Connecting..."
        self._stream_bytes_label = ""
        self._stream_ranges = []
        self._stream_complete = False
        self._preloaded_for_key = ""

        self.db.set_setting("last_selected_episode_key", episode_key)
        self.downloads_mgr.mark_active_playback(episode_key)
        self._recompute_skip_info()
        self.activeEpisodeChanged.emit()
        self._prepare_subtitles_for_active(auto_select=True)
        self.streamStateChanged.emit()
        self.streamStatsChanged.emit()

        api_key = str(self._settings.get("pixeldrain_api_key") or "")

        def _is_pixeldrain_limit(msg: str) -> bool:
            low = msg.lower()
            return any(tok in low for tok in ("429", "rate limit", "bandwidth", "limit reached", "403"))

        def _run_torrent() -> None:
            if req_seq != self._play_request_seq:
                return
            self._active_episode["transport"] = "torrent"
            self.activeEpisodeChanged.emit()
            t_stream = self.downloads_mgr.get_or_create_torrent_stream(ep)
            t_stream.bootstrap()
            if req_seq != self._play_request_seq:
                return
            url = self.server.register(t_stream)
            self._dispatchBootstrapDone.emit(episode_key, url, start_pos, "", "")

        def _prepare() -> None:
            try:
                if use_magnet_first:
                    _run_torrent()
                    return
                source_info = self.catalog.resolve_stream_source(
                    ep, pixeldrain_api_key=api_key
                )
                stream = self.downloads_mgr.get_or_create_stream(ep, source_info)
                try:
                    stream.bootstrap()
                except StreamError as se:
                    if allow_magnet_fallback and _is_pixeldrain_limit(str(se)):
                        self._dispatchToast.emit(
                            "Pixeldrain limited — switching to BitTorrent magnet", "warning"
                        )
                        _run_torrent()
                        return
                    # Retry once with a fresh redirect resolution for One Pace links
                    if ep["source"] == "onepace" and ep.get("go_href"):
                        self.db.clear_resolved_link(ep["go_href"])
                        source_info = self.catalog.resolve_stream_source(
                            ep, pixeldrain_api_key=api_key, force_refresh=True
                        )
                        stream = self.downloads_mgr.get_or_create_stream(ep, source_info)
                        try:
                            stream.bootstrap()
                        except StreamError as se2:
                            if allow_magnet_fallback and _is_pixeldrain_limit(str(se2)):
                                self._dispatchToast.emit(
                                    "Pixeldrain limited — switching to BitTorrent magnet", "warning"
                                )
                                _run_torrent()
                                return
                            raise
                    else:
                        raise
                if req_seq != self._play_request_seq:
                    return
                url = self.server.register(stream)
                self._dispatchBootstrapDone.emit(episode_key, url, start_pos, "", "")
            except VerificationRequiredError as exc:
                if allow_magnet_fallback:
                    self._dispatchToast.emit(
                        "One Pace asked for verification — switching to BitTorrent magnet", "warning"
                    )
                    try:
                        _run_torrent()
                        return
                    except Exception as t_exc:
                        if req_seq != self._play_request_seq:
                            return
                        self._dispatchBootstrapDone.emit(episode_key, "", 0.0, str(t_exc), "")
                        return
                if req_seq != self._play_request_seq:
                    return
                self._dispatchBootstrapDone.emit(episode_key, "", 0.0, str(exc), exc.verify_url)
            except Exception as exc:
                if allow_magnet_fallback and _is_pixeldrain_limit(str(exc)):
                    self._dispatchToast.emit(
                        "Pixeldrain limited — switching to BitTorrent magnet", "warning"
                    )
                    try:
                        _run_torrent()
                        return
                    except Exception as t_exc:
                        if req_seq != self._play_request_seq:
                            return
                        self._dispatchBootstrapDone.emit(episode_key, "", 0.0, str(t_exc), "")
                        return
                if req_seq != self._play_request_seq:
                    return
                self._dispatchBootstrapDone.emit(episode_key, "", 0.0, str(exc), "")

        threading.Thread(target=_prepare, name="paceflix-boot", daemon=True).start()

    @Slot()
    def switchActiveToBitTorrent(self) -> None:
        if not self._active_episode:
            return
        if not self._active_episode.get("has_magnet"):
            self.toastRequested.emit("No BitTorrent magnet is available for this episode.", "warning")
            return
        ep_key = self._active_episode["episode_key"]
        res = int(self._active_episode.get("resolution") or 0)
        self.playEpisode(ep_key, res, False, "magnet")

    @Slot(str)
    def submitManualEpisodeUrl(self, pasted_url: str) -> None:
        if not self._active_episode:
            return
        ep = dict(self._active_episode)
        api_key = str(self._settings.get("pixeldrain_api_key") or "")
        try:
            self.catalog.save_manual_pixeldrain_link(ep, pasted_url, pixeldrain_api_key=api_key)
        except Exception as exc:
            self.toastRequested.emit(str(exc), "error")
            return
        self.toastRequested.emit("Saved Pixeldrain link — starting episode...", "success")
        self.playEpisode(ep["episode_key"], ep.get("resolution") or 0)

    @Slot(result=bool)
    def hasNextEpisode(self) -> bool:
        if not self._active_episode:
            return False
        if self._active_episode.get("source") == "normal_op":
            return self.hasNormalOpNext()
        return self._find_next_episode(self._active_episode["episode_key"]) is not None

    @Slot(result=bool)
    def hasPrevEpisode(self) -> bool:
        if not self._active_episode:
            return False
        if self._active_episode.get("source") == "normal_op":
            return self.hasNormalOpPrev()
        return self._find_prev_episode(self._active_episode["episode_key"]) is not None

    @Slot(result="QVariantMap")
    def getNextEpisodeInfo(self) -> dict[str, Any]:
        if not self._active_episode:
            return {}
        if self._active_episode.get("source") == "normal_op":
            cur = float(self._active_episode.get("episode_num") or 0.0)
            for i, ep in enumerate(self._normal_op_all_eps):
                if float(ep["number"]) == cur and i + 1 < len(self._normal_op_all_eps):
                    nxt = self._normal_op_all_eps[i + 1]
                    return {
                        "episode_key": f"normal_op:ep:{nxt['number_label']}",
                        "arc_title": "ONE PIECE",
                        "episode_num": int(float(nxt["number"])),
                        "title": nxt["title"],
                        "duration_sec": float(nxt.get("duration_sec") or 1440.0),
                        "still_local": self._art_url(nxt.get("still_url") or ""),
                    }
            return {}
        nxt = self._find_next_episode(self._active_episode["episode_key"])
        if not nxt:
            return {}
        return {
            **nxt,
            "still_local": self._art_url(nxt.get("still_url") or ""),
        }

    @Slot()
    def playNextEpisode(self) -> None:
        if not self._active_episode:
            return
        if self._active_episode.get("source") == "normal_op":
            self.openNormalOpNextEpisode()
            return
        cur_key = self._active_episode["episode_key"]
        nxt = self._find_next_episode(cur_key)
        if not nxt:
            self.toastRequested.emit("You've reached the end of available episodes!", "info")
            return
        self.playEpisode(nxt["episode_key"], start_at_zero=True)

    @Slot()
    def playPrevEpisode(self) -> None:
        if not self._active_episode:
            return
        if self._active_episode.get("source") == "normal_op":
            self.openNormalOpPrevEpisode()
            return
        prv = self._find_prev_episode(self._active_episode["episode_key"])
        if not prv:
            return
        self.playEpisode(prv["episode_key"], start_at_zero=True)

    @Slot(float, float, bool)
    def reportPlaybackPosition(
        self, position_sec: float, duration_sec: float, is_playing: bool
    ) -> None:
        self._update_active_cue(position_sec)
        if not self._active_episode or duration_sec <= 1.0:
            return
        ep = self._active_episode
        ep_key = ep["episode_key"]
        frac = min(1.0, max(0.0, position_sec / duration_sec))
        threshold = float(self._settings["completion_threshold"])
        completed = frac >= threshold

        # Normal One Piece progress is strictly isolated in normal_op_progress (never touches One Pace!)
        if ep.get("source") == "normal_op":
            self._normal_op_last_pos_sec = float(position_sec)
            now = time.monotonic()
            if completed or not is_playing or (now - self._last_progress_save) >= 2.5:
                self._last_progress_save = now
                self.db.save_normal_op_progress(
                    float(ep["episode_num"]),
                    completed=completed,
                    position_sec=position_sec,
                    duration_sec=duration_sec,
                )
            return

        if completed and bool(self._settings["auto_delete_finished"]):
            if not self.db.is_pinned(ep_key):
                self._pending_auto_delete.add(ep_key)

        now = time.monotonic()
        if completed or not is_playing or (now - self._last_progress_save) >= 2.5:
            self._last_progress_save = now
            self.db.save_progress(
                episode_key=ep_key,
                arc_slug=ep["arc_slug"],
                source=ep["source"],
                episode_num=int(ep["episode_num"]),
                title=ep["title"],
                position_sec=position_sec,
                duration_sec=duration_sec,
                completed=completed,
            )

        # Smart pre-load next episode when approaching end of current episode
        if (
            bool(self._settings["preload_next_episode"])
            and frac >= float(self._settings["preload_trigger_fraction"])
            and self._preloaded_for_key != ep_key
        ):
            self._preloaded_for_key = ep_key
            nxt = self._find_next_episode(ep_key)
            if nxt:
                self.preloadEpisode(nxt["episode_key"])

    @Slot(float)
    def reportPlaybackEnded(self, duration_sec: float) -> None:
        if not self._active_episode:
            return
        ep = self._active_episode
        ep_key = ep["episode_key"]
        dur = duration_sec if duration_sec > 1.0 else float(ep.get("duration_sec") or 0.0)
        if ep.get("source") == "normal_op":
            self.db.save_normal_op_progress(
                float(ep["episode_num"]),
                completed=True,
                position_sec=dur,
                duration_sec=dur,
            )
            self.server.unregister_hls(ep_key)
            self._rebuild_normal_op_views()
            return
        self.db.save_progress(
            episode_key=ep_key,
            arc_slug=ep["arc_slug"],
            source=ep["source"],
            episode_num=int(ep["episode_num"]),
            title=ep["title"],
            position_sec=dur,
            duration_sec=dur,
            completed=True,
        )
        if bool(self._settings["auto_delete_finished"]) and not self.db.is_pinned(ep_key):
            self._pending_auto_delete.add(ep_key)
        self._rebuild_all_views()

    @Slot(float, float)
    def leavePlayer(self, position_sec: float, duration_sec: float) -> None:
        is_normal_op = bool(self._active_episode and self._active_episode.get("source") == "normal_op")
        if self._active_episode and duration_sec > 1.0:
            ep = self._active_episode
            ep_key = ep["episode_key"]
            completed = (position_sec / duration_sec) >= float(self._settings["completion_threshold"])
            if is_normal_op:
                self.db.save_normal_op_progress(
                    float(ep["episode_num"]),
                    completed=completed,
                    position_sec=position_sec,
                    duration_sec=duration_sec,
                )
            else:
                self.db.save_progress(
                    episode_key=ep_key,
                    arc_slug=ep["arc_slug"],
                    source=ep["source"],
                    episode_num=int(ep["episode_num"]),
                    title=ep["title"],
                    position_sec=position_sec,
                    duration_sec=duration_sec,
                    completed=completed,
                )
                if completed and bool(self._settings["auto_delete_finished"]) and not self.db.is_pinned(ep_key):
                    self._pending_auto_delete.add(ep_key)

        self._play_request_seq += 1
        self._normal_op_req_seq += 1
        self._sub_req_seq += 1
        self.playbackStopRequested.emit()
        self.server.unregister_hls("")
        self.downloads_mgr.mark_active_playback(None)
        self._active_stream_url = ""
        self._stream_state = "idle"
        self._normal_op_skip_times = {}
        self._sub_loading = False
        self._sub_cues = []
        self._sub_starts = []
        self._sub_max_ends = []
        self._sub_bottom_text = ""
        self._sub_top_text = ""
        self.streamStateChanged.emit()
        self.subtitleCueChanged.emit()
        self.subtitleStateChanged.emit()
        if is_normal_op:
            self._rebuild_normal_op_views()
        else:
            self._flush_pending_auto_deletes()
            self._rebuild_all_views()

    @Slot(str)
    def toggleEpisodeWatched(self, episode_key: str) -> None:
        ep = self._episode_index.get(episode_key)
        if not ep:
            return
        prog = self.db.get_progress(episode_key)
        now_completed = not bool(prog and prog["completed"])
        dur = float((prog and prog["duration_sec"]) or ep.get("duration_sec") or 0.0)
        self.db.set_completed(
            episode_key=episode_key,
            arc_slug=ep["arc_slug"],
            source=ep["source"],
            episode_num=int(ep["episode_num"]),
            title=ep["title"],
            completed=now_completed,
            duration_sec=dur,
        )
        if now_completed and bool(self._settings["auto_delete_finished"]) and not self.db.is_pinned(episode_key):
            if not (self._active_episode and self._active_episode.get("episode_key") == episode_key):
                self.server.unregister(episode_key)
                freed = self.downloads_mgr.delete_episode(episode_key)
                if freed > 0:
                    self.toastRequested.emit(
                        f"Marked watched & freed {format_bytes(freed)}", "info"
                    )
        self._rebuild_all_views()

    @Slot(str)
    def toggleEpisodePinned(self, episode_key: str) -> None:
        currently = self.db.is_pinned(episode_key)
        self.db.set_pinned(episode_key, not currently)
        if not currently:
            self._pending_auto_delete.discard(episode_key)
        if self._active_episode and self._active_episode.get("episode_key") == episode_key:
            self._active_episode["is_pinned"] = not currently
            self.activeEpisodeChanged.emit()
        self.toastRequested.emit(
            "Episode kept downloaded (auto-delete skipped)"
            if not currently
            else "Episode will auto-delete after finishing",
            "info",
        )
        self._rebuild_all_views()

    # ---------- Subtitle Slots ----------
    @Slot(float)
    def updateSubtitlePosition(self, pos_sec: float) -> None:
        self._update_active_cue(pos_sec)

    @Slot(str)
    def selectSubtitleTrack(self, track_id: str) -> None:
        self._load_subtitle_track(track_id, persist=True)
        if track_id == "off":
            self.toastRequested.emit("Subtitles off", "info")
        else:
            match = next((t for t in self._sub_tracks if t["id"] == track_id), None)
            if match:
                self.toastRequested.emit(f"Subtitles: {match['label']}", "info")

    @Slot()
    def toggleSubtitles(self) -> None:
        if not self._active_episode:
            return
        if self._active_sub_track_id != "off":
            self.selectSubtitleTrack("off")
            return
        if not self._sub_tracks:
            self.toastRequested.emit("No subtitle tracks available for this episode yet", "warning")
            return
        prefer_cc = bool(self._settings.get("subtitle_prefer_cc", True))
        chosen = self._sub_tracks[0]["id"]
        if prefer_cc and any(t["id"] == "en_cc" for t in self._sub_tracks):
            chosen = "en_cc"
        elif any(t["id"] == "en_sub" for t in self._sub_tracks):
            chosen = "en_sub"
        self.selectSubtitleTrack(chosen)

    @Slot(float)
    def adjustSubtitleOffset(self, delta_sec: float) -> None:
        if not self._active_episode:
            return
        self._sub_offset_sec = round(self._sub_offset_sec + float(delta_sec), 2)
        self.db.save_subtitle_pref(
            self._active_episode["episode_key"], self._sub_offset_sec, self._active_sub_track_id
        )
        self.subtitleStateChanged.emit()
        self._update_active_cue(self._sub_last_pos_sec)
        sign = "+" if self._sub_offset_sec > 0 else ""
        self.toastRequested.emit(f"Subtitle timing: {sign}{self._sub_offset_sec:.1f}s", "info")

    @Slot()
    def resetSubtitleOffset(self) -> None:
        if not self._active_episode:
            return
        self._sub_offset_sec = 0.0
        self.db.save_subtitle_pref(
            self._active_episode["episode_key"], 0.0, self._active_sub_track_id
        )
        self.subtitleStateChanged.emit()
        self._update_active_cue(self._sub_last_pos_sec)
        self.toastRequested.emit("Subtitle timing reset to 0.0s", "info")

    @Slot(str)
    def loadExternalSubtitle(self, file_url_or_path: str) -> None:
        if not self._active_episode or not file_url_or_path:
            return
        p = Path(QUrl(file_url_or_path).toLocalFile() if file_url_or_path.startswith("file://") else file_url_or_path)
        if not p.exists():
            self.toastRequested.emit("Subtitle file not found.", "error")
            return
        try:
            cues = parse_subtitle_file(p)
        except Exception as exc:
            self.toastRequested.emit(f"Could not read subtitle file: {exc}", "error")
            return
        self._active_sub_track_id = "external"
        self._sub_loading = False
        self._set_loaded_cues(cues)
        self._sub_status = f"Loaded {p.name} ({len(cues)} cues)"
        self.subtitleStateChanged.emit()
        self._update_active_cue(self._sub_last_pos_sec)
        self.toastRequested.emit(f"Loaded subtitles: {p.name}", "success")

    # ---------- Skip Intro / Outro Rules ----------
    @Slot(float, bool)
    def setIntroStart(self, pos_sec: float, arc_wide: bool = True) -> None:
        if not self._active_episode:
            return
        pos = max(0.0, round(pos_sec, 1))
        if arc_wide:
            slug = self._active_episode["arc_slug"]
            cur = self.db.get_arc_skip_rule(slug)
            self.db.save_arc_skip_rule(
                slug,
                intro_start=pos,
                intro_end=cur.get("intro_end"),
                outro_start=cur.get("outro_start"),
                outro_from_end=cur.get("outro_from_end"),
                quick_skip_seconds=cur.get("quick_skip_seconds"),
            )
            self.toastRequested.emit(f"Arc intro start set to {format_time(pos)}", "success")
        else:
            key = self._active_episode["episode_key"]
            cur = self.db.get_episode_skip_rule(key)
            self.db.save_episode_skip_rule(key, pos, cur.get("intro_end"), cur.get("outro_start"))
            self.toastRequested.emit(f"Intro start set to {format_time(pos)}", "success")
        self._recompute_skip_info()
        if self._selected_arc_slug:
            self._rebuild_selected_arc()

    @Slot(float, bool)
    def setIntroEnd(self, pos_sec: float, arc_wide: bool = True) -> None:
        if not self._active_episode:
            return
        pos = max(0.0, round(pos_sec, 1))
        if arc_wide:
            slug = self._active_episode["arc_slug"]
            cur = self.db.get_arc_skip_rule(slug)
            start = cur.get("intro_start")
            if start is None or start >= pos:
                start = max(0.0, round(pos - float(self._settings["quick_skip_seconds"]), 1))
            self.db.save_arc_skip_rule(
                slug,
                intro_start=float(start),
                intro_end=pos,
                outro_start=cur.get("outro_start"),
                outro_from_end=cur.get("outro_from_end"),
                quick_skip_seconds=cur.get("quick_skip_seconds"),
            )
            self.toastRequested.emit(
                f"Arc Skip Intro saved: {format_time(float(start))} → {format_time(pos)}",
                "success",
            )
        else:
            key = self._active_episode["episode_key"]
            cur = self.db.get_episode_skip_rule(key)
            start = cur.get("intro_start")
            if start is None or start >= pos:
                start = max(0.0, round(pos - float(self._settings["quick_skip_seconds"]), 1))
            self.db.save_episode_skip_rule(key, float(start), pos, cur.get("outro_start"))
            self.toastRequested.emit(
                f"Episode Skip Intro saved: {format_time(float(start))} → {format_time(pos)}",
                "success",
            )
        self._recompute_skip_info()
        if self._selected_arc_slug:
            self._rebuild_selected_arc()

    @Slot(float, bool)
    def setOutroStart(self, pos_sec: float, arc_wide: bool = True) -> None:
        if not self._active_episode:
            return
        pos = max(0.0, round(pos_sec, 1))
        if arc_wide:
            slug = self._active_episode["arc_slug"]
            cur = self.db.get_arc_skip_rule(slug)
            self.db.save_arc_skip_rule(
                slug,
                intro_start=cur.get("intro_start"),
                intro_end=cur.get("intro_end"),
                outro_start=pos,
                outro_from_end=cur.get("outro_from_end"),
                quick_skip_seconds=cur.get("quick_skip_seconds"),
            )
            self.toastRequested.emit(f"Arc outro/credits start set to {format_time(pos)}", "success")
        else:
            key = self._active_episode["episode_key"]
            cur = self.db.get_episode_skip_rule(key)
            self.db.save_episode_skip_rule(key, cur.get("intro_start"), cur.get("intro_end"), pos)
            self.toastRequested.emit(f"Outro start set to {format_time(pos)}", "success")
        self._recompute_skip_info()
        if self._selected_arc_slug:
            self._rebuild_selected_arc()

    @Slot(str)
    def clearArcSkipRule(self, arc_slug: str) -> None:
        self.db.clear_arc_skip_rule(arc_slug)
        self._recompute_skip_info()
        if self._selected_arc_slug == arc_slug:
            self._rebuild_selected_arc()
        self.toastRequested.emit("Cleared custom intro/outro timestamps for arc", "info")

    @Slot(str, float, float, float, float)
    def saveArcSkipRule(
        self,
        arc_slug: str,
        intro_start: float,
        intro_end: float,
        outro_from_end: float,
        quick_skip: float,
    ) -> None:
        self.db.save_arc_skip_rule(
            arc_slug=arc_slug,
            intro_start=(intro_start if intro_start >= 0 else None),
            intro_end=(intro_end if intro_end > 0 else None),
            outro_start=None,
            outro_from_end=(outro_from_end if outro_from_end > 0 else None),
            quick_skip_seconds=(quick_skip if quick_skip > 0 else None),
        )
        self._recompute_skip_info()
        if self._selected_arc_slug == arc_slug:
            self._rebuild_selected_arc()
        self.toastRequested.emit("Saved arc skip rules", "success")

    # ---------- Downloads / Cache Slots ----------
    @Slot(str)
    def preloadEpisode(self, episode_key: str) -> None:
        if episode_key in self._preloading_in_flight:
            return
        ep = self._episode_index.get(episode_key)
        if not ep:
            return
        self._preloading_in_flight.add(episode_key)
        api_key = str(self._settings.get("pixeldrain_api_key") or "")
        host_pref = str(self._settings.get("onepace_host") or "pixeldrain")

        def _bg() -> None:
            try:
                if ep["source"] == "onepace" and ep.get("has_magnet") and host_pref == "magnet":
                    stream = self.downloads_mgr.get_or_create_torrent_stream(ep)
                    stream.bootstrap()
                else:
                    source_info = self.catalog.resolve_stream_source(ep, pixeldrain_api_key=api_key)
                    stream = self.downloads_mgr.get_or_create_stream(ep, source_info)
                    stream.bootstrap()
                self._dispatchToast.emit(f"Pre-loading {ep['title']} in background", "info")
                self._dispatchDownloadUpdate.emit(episode_key)
            except Exception as exc:
                self._dispatchToast.emit(f"Could not preload {ep['title']}: {exc}", "warning")
            finally:
                self._preloading_in_flight.discard(episode_key)

        threading.Thread(target=_bg, name="paceflix-preload", daemon=True).start()

    @Slot(str)
    def pauseDownload(self, episode_key: str) -> None:
        s = self.downloads_mgr.get_stream(episode_key)
        if s:
            s.pause()
        self._downloads_model = self.downloads_mgr.list_disk_entries()
        self.downloadsChanged.emit()

    @Slot(str)
    def resumeDownload(self, episode_key: str) -> None:
        s = self.downloads_mgr.get_stream(episode_key)
        if s:
            s.resume()
            self._downloads_model = self.downloads_mgr.list_disk_entries()
            self.downloadsChanged.emit()
        else:
            self.preloadEpisode(episode_key)

    @Slot(str)
    def deleteDownload(self, episode_key: str) -> None:
        if self._active_episode and self._active_episode.get("episode_key") == episode_key:
            self.playbackStopRequested.emit()
            self._active_stream_url = ""
            self._stream_state = "idle"
            self.streamStateChanged.emit()
        self.server.unregister(episode_key)
        freed = self.downloads_mgr.delete_episode(episode_key)
        self.toastRequested.emit(f"Deleted cached episode ({format_bytes(freed)} freed)", "info")
        self._rebuild_all_views()

    @Slot()
    def clearCache(self) -> None:
        keep = set()
        if self._active_episode and self._stream_state in ("buffering", "ready"):
            keep.add(self._active_episode["episode_key"])
        freed = self.downloads_mgr.clear_all_cache(keep_keys=keep)
        self.toastRequested.emit(f"Cache cleared ({format_bytes(freed)} freed)", "success")
        self._rebuild_all_views()

    # ---------- Settings & Utility ----------
    @Slot(str, "QVariant")
    def updateSetting(self, key: str, value: Any) -> None:
        self._settings[key] = value
        self.db.set_setting(key, value)
        if key == "cache_dir":
            self.downloads_mgr.set_cache_dir(Path(str(value)))
        elif key == "prefetch_workers":
            self.downloads_mgr.set_prefetch_workers(int(value))
        elif key == "torrent_max_upload_kbps":
            self.downloads_mgr.set_torrent_upload_limit(int(value))
        self.settingsChanged.emit()
        self._recompute_skip_info()
        if key in ("source_mode", "preferred_resolution", "show_sub_fallback"):
            self._rebuild_all_views()
        elif key in ("subtitles_enabled", "subtitle_prefer_cc") and self._active_episode:
            self._prepare_subtitles_for_active(auto_select=True)
        self.downloadsChanged.emit()

    @Slot(str)
    def openExternalUrl(self, url: str) -> None:
        if url.startswith("https://") or url.startswith("http://"):
            webbrowser.open(url)

    # ---------- One Piece Manga Slots ----------
    def _rebuild_manga_views(self) -> None:
        prog_map = self.db.get_all_manga_progress()
        total = len(self._manga_all_chapters)
        enriched: list[dict[str, Any]] = []
        frontier_idx = -1
        earliest_idx = -1
        for idx, ch in enumerate(self._manga_all_chapters):
            p = prog_map.get(ch["id"])
            read_done = bool(p and p.get("completed"))
            pg_idx = int(p.get("page_index") or 0) if p else 0
            pg_cnt = int((p and p.get("page_count")) or ch.get("page_count") or 0)
            if p and (read_done or pg_idx > 0):
                frontier_idx = idx
                if earliest_idx == -1:
                    earliest_idx = idx
            frac = 1.0 if read_done else ((pg_idx / max(1, pg_cnt - 1)) if (pg_cnt > 1 and pg_idx > 0) else 0.0)
            enriched.append(
                {
                    **ch,
                    "completed": read_done,
                    "page_index": pg_idx,
                    "progress_fraction": round(min(1.0, max(0.0, frac)), 4),
                    "last_read_at": float(p.get("last_read_at") or 0.0) if p else 0.0,
                }
            )

        if total == 0:
            self._manga_progress_summary = {
                "hasProgress": False,
                "totalChapters": 0,
                "completedChapters": 0,
                "chaptersLeft": 0,
                "priorAssumedCount": 0,
                "percentComplete": 0.0,
                "progressFraction": 0.0,
                "resumeChapterId": "",
                "resumeChapterLabel": "1",
                "resumePage": 0,
                "latestChapterId": "",
                "latestChapterLabel": "",
                "isCaughtUp": False,
            }
        else:
            latest_ch = enriched[-1]
            if frontier_idx == -1:
                completed_count = 0
                prior_assumed = 0
                resume_ch = enriched[0]
                resume_page = 0
                frac_total = 0.0
            else:
                f_ch = enriched[frontier_idx]
                f_done = bool(f_ch["completed"])
                completed_count = frontier_idx + (1 if f_done else 0)
                prior_assumed = max(0, earliest_idx)
                for i in range(earliest_idx, frontier_idx):
                    if not enriched[i]["completed"]:
                        prior_assumed += 1
                if f_done and frontier_idx + 1 < total:
                    resume_ch = enriched[frontier_idx + 1]
                    resume_page = 0
                else:
                    resume_ch = f_ch
                    resume_page = 0 if f_done else int(f_ch["page_index"])
                frac_total = completed_count / total if total > 0 else 0.0

            left = max(0, total - completed_count)
            self._manga_progress_summary = {
                "hasProgress": frontier_idx >= 0,
                "totalChapters": total,
                "completedChapters": completed_count,
                "chaptersLeft": left,
                "priorAssumedCount": prior_assumed,
                "percentComplete": round(frac_total * 100.0, 1),
                "progressFraction": round(frac_total, 4),
                "resumeChapterId": resume_ch["id"],
                "resumeChapterLabel": resume_ch["number_label"],
                "resumePage": resume_page,
                "latestChapterId": latest_ch["id"],
                "latestChapterLabel": latest_ch["number_label"],
                "isCaughtUp": left == 0,
            }

        q = self._manga_search.strip().lower()
        filtered = enriched
        if q:
            filtered = [
                c
                for c in enriched
                if q in c["title"].lower() or q in c["number_label"].lower()
            ]
        if not self._manga_sort_asc:
            filtered = list(reversed(filtered))
        self._manga_filtered_chapters = filtered
        self.mangaCatalogChanged.emit()

    @Slot(bool, str)
    def _on_manga_catalog_done(self, ok: bool, msg: str) -> None:
        self._manga_loading = False
        self._manga_error = "" if ok else msg
        if ok:
            cached = self.manga.load_cached() or {}
            self._manga_info = dict(cached.get("info") or self._manga_info)
            self._manga_all_chapters = list(cached.get("chapters") or [])
        self._rebuild_manga_views()
        if not ok and msg:
            self.toastRequested.emit(f"Manga load issue: {msg}", "warning")

    @Slot(str, list, str)
    def _on_manga_pages_ready(self, chapter_id: str, pages: list[Any], err: str) -> None:
        if self._manga_reader_chapter.get("id") != chapter_id:
            return
        self._manga_reader_loading = False
        if err:
            self._manga_reader_error = err
            self._manga_reader_pages = []
            self.mangaReaderChanged.emit()
            return
        self._manga_reader_error = ""
        self._manga_reader_pages = list(pages)
        self.mangaReaderChanged.emit()
        self.manga.prefetch_pages(chapter_id, pages, start_idx=self._manga_reader_start_page)

    @Slot(str, int, str)
    def _on_manga_page_image(self, chapter_id: str, page_idx: int, local_url: str) -> None:
        if self._manga_reader_chapter.get("id") != chapter_id:
            return
        if 0 <= page_idx < len(self._manga_reader_pages):
            self._manga_reader_pages[page_idx]["local_url"] = local_url
            self._manga_reader_pages[page_idx]["loading"] = False
        self.mangaPageDownloaded.emit(chapter_id, page_idx, local_url)

    @Slot()
    @Slot(bool)
    def loadMangaCatalog(self, force: bool = False) -> None:
        if self._manga_loading:
            return
        if not force and self._manga_all_chapters:
            self._rebuild_manga_views()
            return
        self._manga_loading = True
        self._manga_error = ""
        self.mangaCatalogChanged.emit()

        def _worker() -> None:
            try:
                self.manga.refresh(force=force)
                self._dispatchMangaCatalogDone.emit(True, "")
            except Exception as exc:
                self._dispatchMangaCatalogDone.emit(False, str(exc))

        threading.Thread(target=_worker, name="paceflix-manga-cat", daemon=True).start()

    @Slot(str)
    def setMangaSearchQuery(self, query: str) -> None:
        if self._manga_search != query:
            self._manga_search = query
            self._rebuild_manga_views()

    @Slot()
    def toggleMangaSort(self) -> None:
        self._manga_sort_asc = not self._manga_sort_asc
        self._rebuild_manga_views()

    @Slot(float, result=str)
    def findMangaChapterIdByNumber(self, num: float) -> str:
        target = float(num)
        for ch in self._manga_all_chapters:
            if float(ch["number"]) >= target:
                return str(ch["id"])
        return str(self._manga_all_chapters[-1]["id"]) if self._manga_all_chapters else ""

    @Slot(str)
    @Slot(str, int)
    def openMangaChapter(self, chapter_id: str, start_page: int = -1) -> None:
        ch = next((c for c in self._manga_all_chapters if c["id"] == chapter_id), None)
        if not ch:
            self.toastRequested.emit("Chapter not found.", "error")
            return
        prog = self.db.get_all_manga_progress().get(chapter_id)
        if start_page >= 0:
            pg = start_page
        elif prog and not prog.get("completed"):
            pg = int(prog.get("page_index") or 0)
        else:
            pg = 0

        self._manga_req_seq += 1
        req_seq = self._manga_req_seq
        self._manga_reader_chapter = dict(ch)
        self._manga_reader_pages = []
        self._manga_reader_loading = True
        self._manga_reader_error = ""
        self._manga_reader_start_page = max(0, pg)
        self.mangaReaderChanged.emit()

        def _fetch() -> None:
            try:
                pages = self.manga.fetch_chapter_pages(chapter_id)
                if req_seq != self._manga_req_seq:
                    return
                self._dispatchMangaPagesReady.emit(chapter_id, pages, "")
            except Exception as exc:
                if req_seq != self._manga_req_seq:
                    return
                self._dispatchMangaPagesReady.emit(chapter_id, [], str(exc))

        threading.Thread(target=_fetch, name="paceflix-manga-ch", daemon=True).start()

    @Slot(result=bool)
    def hasMangaNextChapter(self) -> bool:
        cid = self._manga_reader_chapter.get("id")
        if not cid:
            return False
        for i, ch in enumerate(self._manga_all_chapters):
            if ch["id"] == cid:
                return i + 1 < len(self._manga_all_chapters)
        return False

    @Slot(result=bool)
    def hasMangaPrevChapter(self) -> bool:
        cid = self._manga_reader_chapter.get("id")
        if not cid:
            return False
        for i, ch in enumerate(self._manga_all_chapters):
            if ch["id"] == cid:
                return i > 0
        return False

    @Slot()
    def openMangaNextChapter(self) -> None:
        cid = self._manga_reader_chapter.get("id")
        for i, ch in enumerate(self._manga_all_chapters):
            if ch["id"] == cid and i + 1 < len(self._manga_all_chapters):
                self.openMangaChapter(self._manga_all_chapters[i + 1]["id"], 0)
                return
        self.toastRequested.emit("You're on the latest chapter!", "info")

    @Slot()
    def openMangaPrevChapter(self) -> None:
        cid = self._manga_reader_chapter.get("id")
        for i, ch in enumerate(self._manga_all_chapters):
            if ch["id"] == cid and i > 0:
                self.openMangaChapter(self._manga_all_chapters[i - 1]["id"], 0)
                return

    @Slot(str, int, int)
    def reportMangaPage(self, chapter_id: str, page_index: int, page_count: int) -> None:
        if not chapter_id or page_count <= 0:
            return
        ch = next((c for c in self._manga_all_chapters if c["id"] == chapter_id), None)
        if not ch:
            return
        done = page_index >= max(0, page_count - 2)
        now = time.monotonic()
        if done or (now - self._last_manga_save) >= 1.2:
            self._last_manga_save = now
            self.db.save_manga_progress(
                chapter_id=chapter_id,
                chapter_num=float(ch["number"]),
                page_index=page_index,
                page_count=page_count,
                completed=done,
            )

    @Slot(str)
    def toggleMangaChapterRead(self, chapter_id: str) -> None:
        ch = next((c for c in self._manga_all_chapters if c["id"] == chapter_id), None)
        if not ch:
            return
        cur = self.db.get_all_manga_progress().get(chapter_id)
        now_done = not bool(cur and cur.get("completed"))
        cnt = int(ch.get("page_count") or 0)
        self.db.save_manga_progress(
            chapter_id=chapter_id,
            chapter_num=float(ch["number"]),
            page_index=(max(0, cnt - 1) if now_done else 0),
            page_count=cnt,
            completed=now_done,
        )
        self._rebuild_manga_views()

    @Slot()
    def leaveMangaReader(self) -> None:
        self._manga_req_seq += 1
        self._rebuild_manga_views()

    @Slot()
    def clearMangaCache(self) -> None:
        freed = self.manga.clear_pages_cache()
        self.toastRequested.emit(f"Cleared manga page cache ({format_bytes(freed)} freed)", "info")

    # ---------- Normal One Piece (miruro.cx native HLS) Slots ----------
    @staticmethod
    def _normal_op_range_key(ep_num: float) -> str:
        idx = max(0, int((max(1.0, ep_num) - 1.0) // 100.0))
        start = idx * 100 + 1
        end = start + 99
        return f"{start}-{end}"

    def _rebuild_normal_op_views(self) -> None:
        prog_map = self.db.get_all_normal_op_progress()
        total = len(self._normal_op_all_eps)
        enriched: list[dict[str, Any]] = []
        frontier_idx = -1
        earliest_idx = -1
        range_map: dict[str, list[int]] = {}
        dub_total = 0
        sub_total = 0

        for idx, ep in enumerate(self._normal_op_all_eps):
            num = float(ep["number"])
            p = prog_map.get(num)
            done = bool(p and p.get("completed"))
            pos = float(p.get("position_sec") or 0.0) if p else 0.0
            dur = float((p and p.get("duration_sec")) or ep.get("duration_sec") or 1440.0)
            started = bool(p)
            if started:
                frontier_idx = idx
                if earliest_idx == -1:
                    earliest_idx = idx
            if ep.get("has_dub"):
                dub_total += 1
            if ep.get("has_sub"):
                sub_total += 1
            rk = self._normal_op_range_key(num)
            bounds = range_map.get(rk)
            n_int = int(num)
            if bounds is None:
                range_map[rk] = [n_int, n_int, 1 if done else 0, 1]
            else:
                bounds[0] = min(bounds[0], n_int)
                bounds[1] = max(bounds[1], n_int)
                bounds[2] += 1 if done else 0
                bounds[3] += 1
            frac = 1.0 if done else (min(1.0, pos / dur) if (dur > 0 and pos > 5.0) else 0.0)
            enriched.append(
                {
                    **ep,
                    "range_key": rk,
                    "completed": done,
                    "started": started,
                    "position_sec": pos,
                    "progress_fraction": round(frac, 4),
                    "remaining_label": (
                        f"Resume {format_time(pos)}" if (not done and pos > 5.0) else ""
                    ),
                    "last_watched_at": float(p.get("last_watched_at") or 0.0) if p else 0.0,
                }
            )

        ranges_out: list[dict[str, Any]] = []
        for rk, (lo, hi, done_cnt, total_cnt) in sorted(
            range_map.items(), key=lambda kv: kv[1][0]
        ):
            ranges_out.append(
                {
                    "key": rk,
                    "label": f"{lo}–{hi}" if lo != hi else str(lo),
                    "count": total_cnt,
                    "watched_count": done_cnt,
                }
            )
        self._normal_op_ranges = ranges_out

        if total == 0:
            self._normal_op_progress_summary = {
                "hasProgress": False,
                "totalEpisodes": 0,
                "dubEpisodes": 0,
                "subEpisodes": 0,
                "completedEpisodes": 0,
                "episodesLeft": 0,
                "priorAssumedCount": 0,
                "percentComplete": 0.0,
                "progressFraction": 0.0,
                "resumeEpisodeNum": 1.0,
                "resumeEpisodeLabel": "1",
                "resumeTimeLabel": "",
                "latestEpisodeNum": 0.0,
                "latestEpisodeLabel": "",
                "isCaughtUp": False,
            }
        else:
            latest_ep = enriched[-1]
            if frontier_idx == -1:
                completed_count = 0
                prior_assumed = 0
                resume_ep = enriched[0]
                frac_total = 0.0
            else:
                f_ep = enriched[frontier_idx]
                f_done = bool(f_ep["completed"])
                completed_count = frontier_idx + (1 if f_done else 0)
                prior_assumed = max(0, earliest_idx)
                for i in range(earliest_idx, frontier_idx):
                    if not enriched[i]["completed"]:
                        prior_assumed += 1
                if f_done and frontier_idx + 1 < total:
                    resume_ep = enriched[frontier_idx + 1]
                else:
                    resume_ep = f_ep
                frac_total = completed_count / total if total > 0 else 0.0

            left = max(0, total - completed_count)
            r_pos = float(resume_ep.get("position_sec") or 0.0)
            self._normal_op_progress_summary = {
                "hasProgress": frontier_idx >= 0,
                "totalEpisodes": total,
                "dubEpisodes": dub_total,
                "subEpisodes": sub_total,
                "completedEpisodes": completed_count,
                "episodesLeft": left,
                "priorAssumedCount": prior_assumed,
                "percentComplete": round(frac_total * 100.0, 1),
                "progressFraction": round(frac_total, 4),
                "resumeEpisodeNum": float(resume_ep["number"]),
                "resumeEpisodeLabel": resume_ep["number_label"],
                "resumeTimeLabel": format_time(r_pos) if (not resume_ep["completed"] and r_pos > 5.0) else "",
                "latestEpisodeNum": float(latest_ep["number"]),
                "latestEpisodeLabel": latest_ep["number_label"],
                "isCaughtUp": left == 0,
            }

            valid_keys = {r["key"] for r in ranges_out}
            if self._normal_op_selected_range not in valid_keys:
                self._normal_op_selected_range = resume_ep["range_key"]

        q = self._normal_op_search.strip().lower()
        if q:
            filtered = [
                e
                for e in enriched
                if q in e["title"].lower() or q in e["number_label"].lower()
            ]
        elif self._normal_op_selected_range:
            filtered = [
                e for e in enriched if e["range_key"] == self._normal_op_selected_range
            ]
        else:
            filtered = enriched
        self._normal_op_filtered_eps = filtered
        self.normalOpCatalogChanged.emit()

    @Slot(bool, str)
    def _on_normal_op_catalog_done(self, ok: bool, msg: str) -> None:
        self._normal_op_loading = False
        self._normal_op_error = "" if ok else msg
        if ok:
            cached = self.normal_op.load_cached() or {}
            self._normal_op_info = dict(cached.get("info") or self._normal_op_info)
            self._normal_op_all_eps = list(cached.get("episodes") or [])
        self._rebuild_normal_op_views()
        if not ok and msg:
            self.toastRequested.emit(f"One Piece catalog error: {msg}", "warning")

    def _activate_normal_op_server(
        self, srv: dict[str, Any], resume_sec: float
    ) -> None:
        ep = self._active_episode
        if not ep:
            return
        ep_key = ep["episode_key"]
        audio_type = str(srv.get("audio_type") or "sub")
        self._normal_op_active_server_id = str(srv["id"])
        skips = srv.get("skip_times") or {}
        if skips.get("intro_end") is not None:
            self._normal_op_skip_times = dict(skips)
        self._active_episode["source_label"] = (
            f"One Piece {'Dub' if audio_type == 'dub' else 'Sub'} · {srv['name']}"
        )
        self._active_episode["is_dub"] = audio_type == "dub"
        self._active_episode["audio_kind"] = audio_type
        self._recompute_skip_info()
        self.activeEpisodeChanged.emit()

        # Load Miruro subtitle tracks directly into PaceFlix's native subtitle overlay
        pref_subs = srv.get("subtitles") or self._normal_op_subs
        en_subs = [
            s
            for s in pref_subs
            if str(s.get("language") or "").lower().startswith("en")
            or "english" in str(s.get("label") or "").lower()
        ]
        if not en_subs:
            en_subs = [
                s
                for s in self._normal_op_subs
                if str(s.get("language") or "").lower().startswith("en")
                or "english" in str(s.get("label") or "").lower()
            ]
        # Attach server Referer headers so subtitle CDNs (e.g. mysubsplay / ultracloud) succeed
        srv_hdrs = srv.get("headers") if isinstance(srv.get("headers"), dict) else {}
        tracks: list[dict[str, Any]] = []
        for idx, s in enumerate(en_subs[:5]):
            sub_hdrs = s.get("headers") if isinstance(s.get("headers"), dict) else srv_hdrs
            tracks.append(
                {
                    "id": str(s.get("id") or f"miruro_en_{idx}"),
                    "label": str(s.get("label") or "English"),
                    "kind": "en_sub",
                    "repo_path": "",
                    "url": str(s["url"]),
                    "headers": sub_hdrs,
                }
            )
        self._sub_tracks = tracks
        self._sub_offset_sec = float((self.db.get_subtitle_pref(ep_key) or {}).get("offset_sec") or 0.0)
        if audio_type == "sub" and not srv.get("is_hardsub") and bool(self._settings["subtitles_enabled"]) and tracks:
            self._load_subtitle_track(tracks[0]["id"], persist=False)
        else:
            self._active_sub_track_id = "off"
            self._sub_cues = []
            self._sub_starts = []
            self._sub_max_ends = []
            self._sub_bottom_text = ""
            self._sub_top_text = ""
            self._sub_loading = False
            self._sub_status = "Off" if tracks else "No softsubs on this server"
            self.subtitleStateChanged.emit()
            self.subtitleCueChanged.emit()

        local_hls_url = self.server.register_hls(
            ep_key, str(srv["url"]), headers=srv_hdrs
        )
        self.normalOpPlayerChanged.emit()
        self._dispatchBootstrapDone.emit(ep_key, local_hls_url, max(0.0, resume_sec), "", "")

    @Slot(int, dict, str)
    def _on_normal_op_streams_done(
        self, req_seq: int, data: dict[str, Any], err: str
    ) -> None:
        if req_seq != self._normal_op_req_seq:
            return
        ep = self._active_episode
        if not ep or ep.get("source") != "normal_op":
            return
        ep_key = ep["episode_key"]
        servers = list(data.get("servers") or [])
        if err or not servers:
            self._dispatchBootstrapDone.emit(
                ep_key,
                "",
                0.0,
                err or "No direct HLS streams found for this episode on miruro.cx.",
                "",
            )
            return
        self._normal_op_servers = servers
        self._normal_op_skip_times = dict(data.get("skip_times") or {})
        self._normal_op_subs = list(data.get("subtitles") or [])
        pref = self._normal_op_audio_mode
        chosen = next((s for s in servers if s.get("audio_type") == pref), None) or servers[0]
        resume_sec = float(self._normal_op_last_pos_sec or 0.0)
        self._activate_normal_op_server(chosen, resume_sec)

    @Slot()
    @Slot(bool)
    def loadNormalOpCatalog(self, force: bool = False) -> None:
        if self._normal_op_loading:
            return
        if not force and self._normal_op_all_eps:
            self._rebuild_normal_op_views()
            return
        self._normal_op_loading = True
        self._normal_op_error = ""
        self.normalOpCatalogChanged.emit()

        def _worker() -> None:
            try:
                self.normal_op.refresh(force=force)
                self._dispatchNormalOpCatalogDone.emit(True, "")
            except Exception as exc:
                self._dispatchNormalOpCatalogDone.emit(False, str(exc))

        threading.Thread(target=_worker, name="paceflix-nop-cat", daemon=True).start()

    @Slot(str)
    def setNormalOpRange(self, range_key: str) -> None:
        if self._normal_op_selected_range != range_key or self._normal_op_search:
            self._normal_op_selected_range = range_key
            self._normal_op_search = ""
            self._rebuild_normal_op_views()

    @Slot(str)
    def setNormalOpSearchQuery(self, query: str) -> None:
        if self._normal_op_search != query:
            self._normal_op_search = query
            self._rebuild_normal_op_views()

    @Slot(str)
    def setNormalOpAudioMode(self, mode: str) -> None:
        clean = "sub" if str(mode).lower() == "sub" else "dub"
        if self._normal_op_audio_mode != clean:
            self._normal_op_audio_mode = clean
            self.normalOpCatalogChanged.emit()
            if (
                self._active_episode
                and self._active_episode.get("source") == "normal_op"
                and self._normal_op_servers
            ):
                match = next((s for s in self._normal_op_servers if s.get("audio_type") == clean), None)
                if match:
                    self.selectNormalOpServer(str(match["id"]))
                else:
                    self.toastRequested.emit(f"{clean.upper()} stream not available for this episode.", "warning")

    @Slot(float)
    def toggleNormalOpWatched(self, ep_num: float) -> None:
        target = float(ep_num)
        cur = self.db.get_normal_op_progress(target)
        now_done = not bool(cur and cur.get("completed"))
        dur = float((cur and cur.get("duration_sec")) or 0.0)
        self.db.save_normal_op_progress(
            target,
            completed=now_done,
            position_sec=(dur if now_done else 0.0),
            duration_sec=dur,
        )
        self._rebuild_normal_op_views()
        if self._normal_op_active_ep and float(self._normal_op_active_ep["number"]) == target:
            self.normalOpPlayerChanged.emit()

    @Slot(float)
    @Slot(float, bool)
    def openNormalOpEpisode(self, ep_num: float, start_at_zero: bool = False) -> None:
        target = float(ep_num)
        ep = next((e for e in self._normal_op_all_eps if float(e["number"]) == target), None)
        if not ep:
            self.toastRequested.emit("Episode not found.", "error")
            return

        # Stop any previous One Pace or Normal One Piece playback cleanly
        prev_key = self._active_episode.get("episode_key") if self._active_episode else ""
        self.playbackStopRequested.emit()
        self.server.unregister_hls("")
        if prev_key and not prev_key.startswith("normal_op:"):
            self._flush_pending_auto_deletes(exclude_key="")

        cur_prog = self.db.get_normal_op_progress(target)
        resume_sec = 0.0
        if not start_at_zero and cur_prog and not cur_prog.get("completed") and float(cur_prog.get("position_sec") or 0.0) > 3.0:
            resume_sec = float(cur_prog["position_sec"])
        if not cur_prog:
            self.db.save_normal_op_progress(
                target,
                completed=False,
                position_sec=0.0,
                duration_sec=float(ep.get("duration_sec") or 1440.0),
            )

        self._play_request_seq += 1
        self._normal_op_req_seq += 1
        req_seq = self._normal_op_req_seq
        ep_key = f"normal_op:ep:{ep['number_label']}"

        self._normal_op_active_ep = dict(ep)
        self._normal_op_servers = []
        self._normal_op_active_server_id = ""
        self._normal_op_skip_times = {}
        self._normal_op_subs = []
        self._normal_op_last_pos_sec = resume_sec
        self._normal_op_selected_range = self._normal_op_range_key(target)

        self._active_episode = {
            "episode_key": ep_key,
            "arc_slug": "normal-one-piece",
            "arc_title": "ONE PIECE",
            "episode_num": int(float(ep["number"])) if float(ep["number"]).is_integer() else float(ep["number"]),
            "number_label": ep["number_label"],
            "title": ep["title"],
            "description": ep.get("description") or "",
            "duration_sec": float(ep.get("duration_sec") or 1440.0),
            "duration_label": ep.get("duration_label") or "",
            "still_url": ep.get("still_url") or "",
            "still_local": self._art_url(ep.get("still_url") or ""),
            "source": "normal_op",
            "source_label": f"One Piece {'Dub' if self._normal_op_audio_mode == 'dub' else 'Sub'}",
            "is_dub": self._normal_op_audio_mode == "dub",
            "audio_kind": self._normal_op_audio_mode,
            "transport": "hls",
            "has_magnet": False,
            "is_pinned": False,
            "available_resolutions": [],
            "page_url": ep.get("page_url") or "",
        }
        self._active_stream_url = ""
        self._stream_state = "resolving"
        self._stream_error = ""
        self._stream_verify_url = ""
        self._stream_progress = 0.0
        self._stream_speed_label = ""
        self._stream_bytes_label = ""
        self._stream_ranges = []
        self._stream_complete = False
        self._active_chapters = []
        self._recompute_skip_info()
        self.activeEpisodeChanged.emit()
        self.streamStateChanged.emit()
        self.streamStatsChanged.emit()
        self.normalOpPlayerChanged.emit()
        self._rebuild_normal_op_views()

        label = str(ep["number_label"])
        pref_mode = self._normal_op_audio_mode

        def _fetch_streams() -> None:
            try:
                data = self.normal_op.fetch_episode_streams(label, audio_mode=pref_mode)
                self._dispatchNormalOpStreamsDone.emit(req_seq, data, "")
            except Exception as exc:
                self._dispatchNormalOpStreamsDone.emit(req_seq, {}, str(exc))

        threading.Thread(target=_fetch_streams, name="paceflix-nop-hls", daemon=True).start()

    @Slot(str)
    def selectNormalOpServer(self, server_id: str) -> None:
        if not self._active_episode or self._active_episode.get("source") != "normal_op":
            return
        match = next((s for s in self._normal_op_servers if s.get("id") == server_id), None)
        if not match:
            return
        self.playbackStopRequested.emit()
        resume_sec = max(0.0, float(self._normal_op_last_pos_sec or 0.0))
        self._activate_normal_op_server(match, resume_sec)

    @Slot(result=bool)
    def hasNormalOpNext(self) -> bool:
        if not self._normal_op_active_ep:
            return False
        cur = float(self._normal_op_active_ep["number"])
        for i, ep in enumerate(self._normal_op_all_eps):
            if float(ep["number"]) == cur:
                return i + 1 < len(self._normal_op_all_eps)
        return False

    @Slot(result=bool)
    def hasNormalOpPrev(self) -> bool:
        if not self._normal_op_active_ep:
            return False
        cur = float(self._normal_op_active_ep["number"])
        for i, ep in enumerate(self._normal_op_all_eps):
            if float(ep["number"]) == cur:
                return i > 0
        return False

    @Slot()
    def openNormalOpNextEpisode(self) -> None:
        if not self._normal_op_active_ep:
            return
        cur = float(self._normal_op_active_ep["number"])
        dur = float(self._normal_op_active_ep.get("duration_sec") or 1440.0)
        self.db.save_normal_op_progress(cur, completed=True, position_sec=dur, duration_sec=dur)
        for i, ep in enumerate(self._normal_op_all_eps):
            if float(ep["number"]) == cur and i + 1 < len(self._normal_op_all_eps):
                self.openNormalOpEpisode(float(self._normal_op_all_eps[i + 1]["number"]), start_at_zero=True)
                return
        self.server.unregister_hls("")
        self._rebuild_normal_op_views()
        self.toastRequested.emit("You're caught up on One Piece!", "success")

    @Slot()
    def openNormalOpPrevEpisode(self) -> None:
        if not self._normal_op_active_ep:
            return
        cur = float(self._normal_op_active_ep["number"])
        for i, ep in enumerate(self._normal_op_all_eps):
            if float(ep["number"]) == cur and i > 0:
                self.openNormalOpEpisode(float(self._normal_op_all_eps[i - 1]["number"]), start_at_zero=True)
                return

    @Slot()
    def leaveNormalOpPlayer(self) -> None:
        self.leavePlayer(self._normal_op_last_pos_sec, float((self._active_episode or {}).get("duration_sec") or 0.0))

    @Slot()
    def shutdown(self) -> None:
        self._shutting_down = True
        self._stats_timer.stop()
        self.downloads_mgr.shutdown()
        self.server.stop()
        self.artwork.shutdown()
        self.manga.shutdown()
        self.db.close()
