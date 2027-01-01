"""Thread-safe SQLite persistence for PaceFlix state, progress, skips, and cache."""

from __future__ import annotations

import json
import sqlite3
import threading
import time
from pathlib import Path
from typing import Any

from .config import DB_PATH, DEFAULT_SETTINGS


class Database:
    def __init__(self, path: Path | str = DB_PATH) -> None:
        self.path = Path(path)
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self._lock = threading.RLock()
        self._conn = sqlite3.connect(str(self.path), check_same_thread=False)
        self._conn.row_factory = sqlite3.Row
        with self._lock:
            self._conn.execute("PRAGMA journal_mode=WAL;")
            self._conn.execute("PRAGMA foreign_keys=ON;")
            self._init_schema()

    def close(self) -> None:
        with self._lock:
            self._conn.close()

    def _init_schema(self) -> None:
        self._conn.executescript(
            """
            CREATE TABLE IF NOT EXISTS settings (
                key TEXT PRIMARY KEY,
                value_json TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS kv_cache (
                key TEXT PRIMARY KEY,
                value_json TEXT NOT NULL,
                updated_at REAL NOT NULL
            );

            CREATE TABLE IF NOT EXISTS watch_progress (
                episode_key TEXT PRIMARY KEY,
                arc_slug TEXT NOT NULL,
                source TEXT NOT NULL,
                episode_num INTEGER NOT NULL,
                title TEXT NOT NULL DEFAULT '',
                position_sec REAL NOT NULL DEFAULT 0.0,
                duration_sec REAL NOT NULL DEFAULT 0.0,
                completed INTEGER NOT NULL DEFAULT 0,
                last_watched_at REAL NOT NULL
            );

            CREATE INDEX IF NOT EXISTS idx_progress_arc
                ON watch_progress (arc_slug, episode_num);

            CREATE INDEX IF NOT EXISTS idx_progress_recent
                ON watch_progress (last_watched_at DESC);

            CREATE TABLE IF NOT EXISTS arc_skip_rules (
                arc_slug TEXT PRIMARY KEY,
                intro_start REAL,
                intro_end REAL,
                outro_start REAL,
                outro_from_end REAL,
                quick_skip_seconds REAL
            );

            CREATE TABLE IF NOT EXISTS episode_skip_rules (
                episode_key TEXT PRIMARY KEY,
                intro_start REAL,
                intro_end REAL,
                outro_start REAL
            );

            CREATE TABLE IF NOT EXISTS resolved_links (
                go_href TEXT PRIMARY KEY,
                provider TEXT NOT NULL,
                file_id TEXT NOT NULL,
                file_url TEXT NOT NULL,
                file_name TEXT NOT NULL DEFAULT '',
                file_size INTEGER NOT NULL DEFAULT 0,
                resolved_at REAL NOT NULL
            );

            CREATE TABLE IF NOT EXISTS pinned_episodes (
                episode_key TEXT PRIMARY KEY,
                pinned_at REAL NOT NULL
            );

            CREATE TABLE IF NOT EXISTS episode_meta (
                episode_key TEXT PRIMARY KEY,
                total_size INTEGER NOT NULL DEFAULT 0,
                duration_sec REAL NOT NULL DEFAULT 0.0,
                chapters_json TEXT NOT NULL DEFAULT '[]',
                updated_at REAL NOT NULL
            );

            CREATE TABLE IF NOT EXISTS muhn_folders (
                arc_slug TEXT PRIMARY KEY,
                folder_id TEXT NOT NULL,
                folder_name TEXT NOT NULL,
                files_json TEXT NOT NULL DEFAULT '[]',
                updated_at REAL NOT NULL
            );

            CREATE TABLE IF NOT EXISTS subtitle_prefs (
                episode_key TEXT PRIMARY KEY,
                offset_sec REAL NOT NULL DEFAULT 0.0,
                track_id TEXT NOT NULL DEFAULT ''
            );

            CREATE TABLE IF NOT EXISTS manga_progress (
                chapter_id TEXT PRIMARY KEY,
                chapter_num REAL NOT NULL,
                page_index INTEGER NOT NULL DEFAULT 0,
                page_count INTEGER NOT NULL DEFAULT 0,
                completed INTEGER NOT NULL DEFAULT 0,
                last_read_at REAL NOT NULL
            );

            CREATE TABLE IF NOT EXISTS normal_op_progress (
                episode_num REAL PRIMARY KEY,
                position_sec REAL NOT NULL DEFAULT 0.0,
                duration_sec REAL NOT NULL DEFAULT 0.0,
                completed INTEGER NOT NULL DEFAULT 0,
                last_watched_at REAL NOT NULL
            );
            """
        )
        # Safe migration for older normal_op_progress tables lacking position/duration
        cols = {
            row["name"]
            for row in self._conn.execute("PRAGMA table_info(normal_op_progress)").fetchall()
        }
        if "position_sec" not in cols:
            self._conn.execute(
                "ALTER TABLE normal_op_progress ADD COLUMN position_sec REAL NOT NULL DEFAULT 0.0"
            )
        if "duration_sec" not in cols:
            self._conn.execute(
                "ALTER TABLE normal_op_progress ADD COLUMN duration_sec REAL NOT NULL DEFAULT 0.0"
            )
        self._conn.commit()

    # ---------- Settings ----------
    def get_settings(self) -> dict[str, Any]:
        result = dict(DEFAULT_SETTINGS)
        with self._lock:
            rows = self._conn.execute("SELECT key, value_json FROM settings").fetchall()
        for row in rows:
            try:
                result[row["key"]] = json.loads(row["value_json"])
            except Exception:
                pass
        return result

    def set_setting(self, key: str, value: Any) -> None:
        with self._lock:
            self._conn.execute(
                "INSERT INTO settings (key, value_json) VALUES (?, ?) "
                "ON CONFLICT(key) DO UPDATE SET value_json = excluded.value_json",
                (key, json.dumps(value)),
            )
            self._conn.commit()

    # ---------- Generic KV cache ----------
    def get_cache(self, key: str, max_age_sec: float | None = None) -> Any | None:
        with self._lock:
            row = self._conn.execute(
                "SELECT value_json, updated_at FROM kv_cache WHERE key = ?", (key,)
            ).fetchone()
        if not row:
            return None
        if max_age_sec is not None and (time.time() - row["updated_at"]) > max_age_sec:
            return None
        try:
            return json.loads(row["value_json"])
        except Exception:
            return None

    def set_cache(self, key: str, value: Any) -> None:
        with self._lock:
            self._conn.execute(
                "INSERT INTO kv_cache (key, value_json, updated_at) VALUES (?, ?, ?) "
                "ON CONFLICT(key) DO UPDATE SET value_json = excluded.value_json, "
                "updated_at = excluded.updated_at",
                (key, json.dumps(value), time.time()),
            )
            self._conn.commit()

    # ---------- Muhn Pace folders ----------
    def save_muhn_folder_meta(self, arc_slug: str, folder_id: str, folder_name: str) -> None:
        with self._lock:
            self._conn.execute(
                "INSERT INTO muhn_folders (arc_slug, folder_id, folder_name, updated_at) "
                "VALUES (?, ?, ?, 0.0) "
                "ON CONFLICT(arc_slug) DO UPDATE SET folder_id = excluded.folder_id, "
                "folder_name = excluded.folder_name",
                (arc_slug, folder_id, folder_name),
            )
            self._conn.commit()

    def save_muhn_folder_files(
        self, arc_slug: str, folder_id: str, folder_name: str, files: list[dict[str, Any]]
    ) -> None:
        with self._lock:
            self._conn.execute(
                "INSERT INTO muhn_folders (arc_slug, folder_id, folder_name, files_json, updated_at) "
                "VALUES (?, ?, ?, ?, ?) "
                "ON CONFLICT(arc_slug) DO UPDATE SET folder_id = excluded.folder_id, "
                "folder_name = excluded.folder_name, files_json = excluded.files_json, "
                "updated_at = excluded.updated_at",
                (arc_slug, folder_id, folder_name, json.dumps(files), time.time()),
            )
            self._conn.commit()

    def get_all_muhn_folders(self) -> dict[str, dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute("SELECT * FROM muhn_folders").fetchall()
        out: dict[str, dict[str, Any]] = {}
        for row in rows:
            try:
                files = json.loads(row["files_json"])
            except Exception:
                files = []
            out[row["arc_slug"]] = {
                "folder_id": row["folder_id"],
                "folder_name": row["folder_name"],
                "files": files,
                "updated_at": row["updated_at"],
            }
        return out

    # ---------- Resolved links ----------
    def get_resolved_link(self, go_href: str, max_age_sec: float = 86400.0) -> dict[str, Any] | None:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM resolved_links WHERE go_href = ?", (go_href,)
            ).fetchone()
        if not row:
            return None
        if (time.time() - row["resolved_at"]) > max_age_sec:
            return None
        return dict(row)

    def save_resolved_link(
        self,
        go_href: str,
        provider: str,
        file_id: str,
        file_url: str,
        file_name: str = "",
        file_size: int = 0,
    ) -> None:
        with self._lock:
            self._conn.execute(
                "INSERT INTO resolved_links "
                "(go_href, provider, file_id, file_url, file_name, file_size, resolved_at) "
                "VALUES (?, ?, ?, ?, ?, ?, ?) "
                "ON CONFLICT(go_href) DO UPDATE SET provider = excluded.provider, "
                "file_id = excluded.file_id, file_url = excluded.file_url, "
                "file_name = excluded.file_name, file_size = excluded.file_size, "
                "resolved_at = excluded.resolved_at",
                (go_href, provider, file_id, file_url, file_name, int(file_size), time.time()),
            )
            self._conn.commit()

    def clear_resolved_link(self, go_href: str) -> None:
        with self._lock:
            self._conn.execute("DELETE FROM resolved_links WHERE go_href = ?", (go_href,))
            self._conn.commit()

    # ---------- Watch progress ----------
    def save_progress(
        self,
        episode_key: str,
        arc_slug: str,
        source: str,
        episode_num: int,
        title: str,
        position_sec: float,
        duration_sec: float,
        completed: bool,
    ) -> None:
        with self._lock:
            self._conn.execute(
                "INSERT INTO watch_progress "
                "(episode_key, arc_slug, source, episode_num, title, position_sec, "
                " duration_sec, completed, last_watched_at) "
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) "
                "ON CONFLICT(episode_key) DO UPDATE SET "
                "arc_slug = excluded.arc_slug, source = excluded.source, "
                "episode_num = excluded.episode_num, title = excluded.title, "
                "position_sec = excluded.position_sec, duration_sec = excluded.duration_sec, "
                "completed = excluded.completed, last_watched_at = excluded.last_watched_at",
                (
                    episode_key,
                    arc_slug,
                    source,
                    int(episode_num),
                    title,
                    max(0.0, float(position_sec)),
                    max(0.0, float(duration_sec)),
                    1 if completed else 0,
                    time.time(),
                ),
            )
            self._conn.commit()

    def get_progress(self, episode_key: str) -> dict[str, Any] | None:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM watch_progress WHERE episode_key = ?", (episode_key,)
            ).fetchone()
        return dict(row) if row else None

    def get_all_progress(self) -> dict[str, dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM watch_progress ORDER BY last_watched_at DESC"
            ).fetchall()
        return {row["episode_key"]: dict(row) for row in rows}

    def get_recent_progress(self, limit: int = 20) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM watch_progress ORDER BY last_watched_at DESC LIMIT ?",
                (int(limit),),
            ).fetchall()
        return [dict(row) for row in rows]

    def set_completed(
        self,
        episode_key: str,
        arc_slug: str,
        source: str,
        episode_num: int,
        title: str,
        completed: bool,
        duration_sec: float = 0.0,
    ) -> None:
        pos = duration_sec if completed else 0.0
        self.save_progress(
            episode_key=episode_key,
            arc_slug=arc_slug,
            source=source,
            episode_num=episode_num,
            title=title,
            position_sec=pos,
            duration_sec=duration_sec,
            completed=completed,
        )

    def clear_progress(self, episode_key: str) -> None:
        with self._lock:
            self._conn.execute(
                "DELETE FROM watch_progress WHERE episode_key = ?", (episode_key,)
            )
            self._conn.commit()

    # ---------- Skip rules ----------
    def get_arc_skip_rule(self, arc_slug: str) -> dict[str, Any]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM arc_skip_rules WHERE arc_slug = ?", (arc_slug,)
            ).fetchone()
        if not row:
            return {
                "arc_slug": arc_slug,
                "intro_start": None,
                "intro_end": None,
                "outro_start": None,
                "outro_from_end": None,
                "quick_skip_seconds": None,
            }
        return dict(row)

    def save_arc_skip_rule(
        self,
        arc_slug: str,
        intro_start: float | None = None,
        intro_end: float | None = None,
        outro_start: float | None = None,
        outro_from_end: float | None = None,
        quick_skip_seconds: float | None = None,
    ) -> None:
        with self._lock:
            self._conn.execute(
                "INSERT INTO arc_skip_rules "
                "(arc_slug, intro_start, intro_end, outro_start, outro_from_end, quick_skip_seconds) "
                "VALUES (?, ?, ?, ?, ?, ?) "
                "ON CONFLICT(arc_slug) DO UPDATE SET "
                "intro_start = excluded.intro_start, intro_end = excluded.intro_end, "
                "outro_start = excluded.outro_start, outro_from_end = excluded.outro_from_end, "
                "quick_skip_seconds = excluded.quick_skip_seconds",
                (arc_slug, intro_start, intro_end, outro_start, outro_from_end, quick_skip_seconds),
            )
            self._conn.commit()

    def clear_arc_skip_rule(self, arc_slug: str) -> None:
        with self._lock:
            self._conn.execute(
                "DELETE FROM arc_skip_rules WHERE arc_slug = ?", (arc_slug,)
            )
            self._conn.commit()

    def get_episode_skip_rule(self, episode_key: str) -> dict[str, Any]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM episode_skip_rules WHERE episode_key = ?", (episode_key,)
            ).fetchone()
        if not row:
            return {
                "episode_key": episode_key,
                "intro_start": None,
                "intro_end": None,
                "outro_start": None,
            }
        return dict(row)

    def save_episode_skip_rule(
        self,
        episode_key: str,
        intro_start: float | None = None,
        intro_end: float | None = None,
        outro_start: float | None = None,
    ) -> None:
        with self._lock:
            self._conn.execute(
                "INSERT INTO episode_skip_rules "
                "(episode_key, intro_start, intro_end, outro_start) VALUES (?, ?, ?, ?) "
                "ON CONFLICT(episode_key) DO UPDATE SET "
                "intro_start = excluded.intro_start, intro_end = excluded.intro_end, "
                "outro_start = excluded.outro_start",
                (episode_key, intro_start, intro_end, outro_start),
            )
            self._conn.commit()

    # ---------- Pinned episodes (skip auto-delete) ----------
    def is_pinned(self, episode_key: str) -> bool:
        with self._lock:
            row = self._conn.execute(
                "SELECT 1 FROM pinned_episodes WHERE episode_key = ?", (episode_key,)
            ).fetchone()
        return row is not None

    def set_pinned(self, episode_key: str, pinned: bool) -> None:
        with self._lock:
            if pinned:
                self._conn.execute(
                    "INSERT INTO pinned_episodes (episode_key, pinned_at) VALUES (?, ?) "
                    "ON CONFLICT(episode_key) DO UPDATE SET pinned_at = excluded.pinned_at",
                    (episode_key, time.time()),
                )
            else:
                self._conn.execute(
                    "DELETE FROM pinned_episodes WHERE episode_key = ?", (episode_key,)
                )
            self._conn.commit()

    def get_pinned_keys(self) -> set[str]:
        with self._lock:
            rows = self._conn.execute("SELECT episode_key FROM pinned_episodes").fetchall()
        return {row["episode_key"] for row in rows}

    # ---------- Episode probed metadata (chapters/duration/size) ----------
    def save_episode_meta(
        self, episode_key: str, total_size: int, duration_sec: float, chapters: list[dict[str, Any]]
    ) -> None:
        with self._lock:
            self._conn.execute(
                "INSERT INTO episode_meta (episode_key, total_size, duration_sec, chapters_json, updated_at) "
                "VALUES (?, ?, ?, ?, ?) "
                "ON CONFLICT(episode_key) DO UPDATE SET "
                "total_size = excluded.total_size, duration_sec = excluded.duration_sec, "
                "chapters_json = excluded.chapters_json, updated_at = excluded.updated_at",
                (episode_key, int(total_size), float(duration_sec), json.dumps(chapters), time.time()),
            )
            self._conn.commit()

    def get_episode_meta(self, episode_key: str) -> dict[str, Any] | None:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM episode_meta WHERE episode_key = ?", (episode_key,)
            ).fetchone()
        if not row:
            return None
        try:
            chapters = json.loads(row["chapters_json"])
        except Exception:
            chapters = []
        return {
            "episode_key": row["episode_key"],
            "total_size": row["total_size"],
            "duration_sec": row["duration_sec"],
            "chapters": chapters,
            "updated_at": row["updated_at"],
        }

    # ---------- Per-episode subtitle preferences ----------
    def get_subtitle_pref(self, episode_key: str) -> dict[str, Any]:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM subtitle_prefs WHERE episode_key = ?", (episode_key,)
            ).fetchone()
        if not row:
            return {"episode_key": episode_key, "offset_sec": 0.0, "track_id": ""}
        return dict(row)

    def save_subtitle_pref(
        self, episode_key: str, offset_sec: float, track_id: str
    ) -> None:
        with self._lock:
            self._conn.execute(
                "INSERT INTO subtitle_prefs (episode_key, offset_sec, track_id) VALUES (?, ?, ?) "
                "ON CONFLICT(episode_key) DO UPDATE SET offset_sec = excluded.offset_sec, "
                "track_id = excluded.track_id",
                (episode_key, round(float(offset_sec), 2), track_id),
            )
            self._conn.commit()

    # ---------- One Piece Manga reading progress ----------
    def save_manga_progress(
        self,
        chapter_id: str,
        chapter_num: float,
        page_index: int,
        page_count: int,
        completed: bool,
    ) -> None:
        with self._lock:
            self._conn.execute(
                "INSERT INTO manga_progress "
                "(chapter_id, chapter_num, page_index, page_count, completed, last_read_at) "
                "VALUES (?, ?, ?, ?, ?, ?) "
                "ON CONFLICT(chapter_id) DO UPDATE SET "
                "chapter_num = excluded.chapter_num, "
                "page_index = excluded.page_index, "
                "page_count = excluded.page_count, "
                "completed = excluded.completed, "
                "last_read_at = excluded.last_read_at",
                (
                    chapter_id,
                    float(chapter_num),
                    max(0, int(page_index)),
                    max(0, int(page_count)),
                    1 if completed else 0,
                    time.time(),
                ),
            )
            self._conn.commit()

    def get_all_manga_progress(self) -> dict[str, dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM manga_progress ORDER BY last_read_at DESC"
            ).fetchall()
        return {row["chapter_id"]: dict(row) for row in rows}

    # ---------- Normal One Piece (miruro.cx) isolated progress ----------
    def save_normal_op_progress(
        self,
        episode_num: float,
        completed: bool,
        position_sec: float = 0.0,
        duration_sec: float = 0.0,
    ) -> None:
        with self._lock:
            self._conn.execute(
                "INSERT INTO normal_op_progress "
                "(episode_num, position_sec, duration_sec, completed, last_watched_at) "
                "VALUES (?, ?, ?, ?, ?) "
                "ON CONFLICT(episode_num) DO UPDATE SET "
                "position_sec = excluded.position_sec, "
                "duration_sec = excluded.duration_sec, "
                "completed = excluded.completed, "
                "last_watched_at = excluded.last_watched_at",
                (
                    float(episode_num),
                    max(0.0, float(position_sec)),
                    max(0.0, float(duration_sec)),
                    1 if completed else 0,
                    time.time(),
                ),
            )
            self._conn.commit()

    def get_normal_op_progress(self, episode_num: float) -> dict[str, Any] | None:
        with self._lock:
            row = self._conn.execute(
                "SELECT * FROM normal_op_progress WHERE episode_num = ?",
                (float(episode_num),),
            ).fetchone()
        return dict(row) if row else None

    def get_all_normal_op_progress(self) -> dict[float, dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM normal_op_progress ORDER BY last_watched_at DESC"
            ).fetchall()
        return {float(row["episode_num"]): dict(row) for row in rows}
