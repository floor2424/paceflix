package io.github.paceflix;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class PaceDb extends SQLiteOpenHelper {
    private static final String DB_NAME = "paceflix.db";
    private static final int DB_VERSION = 2;
    private static PaceDb instance;

    public static synchronized PaceDb get(Context ctx) {
        if (instance == null) {
            instance = new PaceDb(ctx.getApplicationContext());
        }
        return instance;
    }

    private PaceDb(Context ctx) {
        super(ctx, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS settings (key TEXT PRIMARY KEY, value TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS kv_cache (key TEXT PRIMARY KEY, value TEXT NOT NULL, updated_at INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS watch_progress ("
                + "episode_key TEXT PRIMARY KEY, arc_slug TEXT NOT NULL, source TEXT NOT NULL, "
                + "episode_num INTEGER NOT NULL, title TEXT NOT NULL DEFAULT '', "
                + "position_sec REAL NOT NULL DEFAULT 0.0, duration_sec REAL NOT NULL DEFAULT 0.0, "
                + "completed INTEGER NOT NULL DEFAULT 0, last_watched_at INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_prog_recent ON watch_progress (last_watched_at DESC)");
        db.execSQL("CREATE TABLE IF NOT EXISTS arc_skip_rules ("
                + "arc_slug TEXT PRIMARY KEY, intro_start REAL, intro_end REAL, "
                + "outro_start REAL, outro_from_end REAL, quick_skip_seconds REAL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS resolved_links ("
                + "go_href TEXT PRIMARY KEY, provider TEXT NOT NULL, file_id TEXT NOT NULL, "
                + "file_url TEXT NOT NULL, file_name TEXT NOT NULL DEFAULT '', "
                + "file_size INTEGER NOT NULL DEFAULT 0, resolved_at INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS pinned_episodes (episode_key TEXT PRIMARY KEY, pinned_at INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS muhn_folders ("
                + "arc_slug TEXT PRIMARY KEY, folder_id TEXT NOT NULL, folder_name TEXT NOT NULL, "
                + "files_json TEXT NOT NULL DEFAULT '[]', updated_at INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS subtitle_prefs ("
                + "episode_key TEXT PRIMARY KEY, offset_sec REAL NOT NULL DEFAULT 0.0, track_id TEXT NOT NULL DEFAULT '')");
        db.execSQL("CREATE TABLE IF NOT EXISTS manga_progress ("
                + "chapter_id TEXT PRIMARY KEY, chapter_num REAL NOT NULL, "
                + "page_index INTEGER NOT NULL DEFAULT 0, page_count INTEGER NOT NULL DEFAULT 0, "
                + "completed INTEGER NOT NULL DEFAULT 0, last_read_at INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS normal_op_progress ("
                + "episode_num REAL PRIMARY KEY, completed INTEGER NOT NULL DEFAULT 0, "
                + "last_watched_at INTEGER NOT NULL)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        onCreate(db);
    }

    // ---------- Settings ----------
    public synchronized String getString(String key, String def) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT value FROM settings WHERE key=?", new String[]{key})) {
            if (c.moveToFirst()) return c.getString(0);
        }
        return def;
    }

    public synchronized void putString(String key, String value) {
        ContentValues cv = new ContentValues();
        cv.put("key", key);
        cv.put("value", value);
        getWritableDatabase().insertWithOnConflict("settings", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public boolean getBool(String key, boolean def) {
        String v = getString(key, null);
        if (v == null) return def;
        return "1".equals(v) || "true".equalsIgnoreCase(v);
    }

    public void putBool(String key, boolean val) {
        putString(key, val ? "1" : "0");
    }

    public int getInt(String key, int def) {
        String v = getString(key, null);
        if (v == null) return def;
        try { return Integer.parseInt(v); } catch (Exception e) { return def; }
    }

    public void putInt(String key, int val) {
        putString(key, String.valueOf(val));
    }

    public float getFloat(String key, float def) {
        String v = getString(key, null);
        if (v == null) return def;
        try { return Float.parseFloat(v); } catch (Exception e) { return def; }
    }

    public void putFloat(String key, float val) {
        putString(key, String.valueOf(val));
    }

    // ---------- KV cache ----------
    public synchronized String getCache(String key, long maxAgeMs) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT value, updated_at FROM kv_cache WHERE key=?", new String[]{key})) {
            if (!c.moveToFirst()) return null;
            long ts = c.getLong(1);
            if (maxAgeMs > 0 && (System.currentTimeMillis() - ts) > maxAgeMs) return null;
            return c.getString(0);
        }
    }

    public synchronized void setCache(String key, String value) {
        ContentValues cv = new ContentValues();
        cv.put("key", key);
        cv.put("value", value);
        cv.put("updated_at", System.currentTimeMillis());
        getWritableDatabase().insertWithOnConflict("kv_cache", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    // ---------- Muhn Pace folders ----------
    public synchronized void saveMuhnFolderMeta(String arcSlug, String folderId, String folderName) {
        SQLiteDatabase db = getWritableDatabase();
        try (Cursor c = db.rawQuery("SELECT files_json, updated_at FROM muhn_folders WHERE arc_slug=?", new String[]{arcSlug})) {
            String filesJson = "[]";
            long updated = 0L;
            if (c.moveToFirst()) {
                filesJson = c.getString(0);
                updated = c.getLong(1);
            }
            ContentValues cv = new ContentValues();
            cv.put("arc_slug", arcSlug);
            cv.put("folder_id", folderId);
            cv.put("folder_name", folderName);
            cv.put("files_json", filesJson);
            cv.put("updated_at", updated);
            db.insertWithOnConflict("muhn_folders", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        }
    }

    public synchronized void saveMuhnFolderFiles(String arcSlug, String folderId, String folderName, List<Models.MuhnFile> files) {
        JSONArray arr = new JSONArray();
        for (Models.MuhnFile f : files) {
            try {
                JSONObject o = new JSONObject();
                o.put("id", f.id);
                o.put("filename", f.filename);
                o.put("episode_num", f.episodeNum);
                o.put("mime", f.mime);
                o.put("download_url", f.downloadUrl);
                arr.put(o);
            } catch (Exception ignored) {}
        }
        ContentValues cv = new ContentValues();
        cv.put("arc_slug", arcSlug);
        cv.put("folder_id", folderId);
        cv.put("folder_name", folderName);
        cv.put("files_json", arr.toString());
        cv.put("updated_at", System.currentTimeMillis());
        getWritableDatabase().insertWithOnConflict("muhn_folders", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public synchronized Map<String, Models.MuhnFolder> getAllMuhnFolders() {
        Map<String, Models.MuhnFolder> out = new HashMap<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT arc_slug, folder_id, folder_name, files_json, updated_at FROM muhn_folders", null)) {
            while (c.moveToNext()) {
                Models.MuhnFolder mf = new Models.MuhnFolder();
                mf.arcSlug = c.getString(0);
                mf.folderId = c.getString(1);
                mf.folderName = c.getString(2);
                mf.updatedAt = c.getLong(4);
                try {
                    JSONArray arr = new JSONArray(c.getString(3));
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.getJSONObject(i);
                        Models.MuhnFile f = new Models.MuhnFile();
                        f.id = o.optString("id");
                        f.filename = o.optString("filename");
                        f.episodeNum = o.optInt("episode_num", i + 1);
                        f.mime = o.optString("mime", "video/mp4");
                        f.downloadUrl = o.optString("download_url");
                        mf.files.add(f);
                    }
                } catch (Exception ignored) {}
                out.put(mf.arcSlug, mf);
            }
        }
        return out;
    }

    // ---------- Resolved links ----------
    public synchronized Models.ResolvedLink getResolvedLink(String goHref, long maxAgeMs) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT provider, file_id, file_url, file_name, file_size, resolved_at FROM resolved_links WHERE go_href=?",
                new String[]{goHref})) {
            if (!c.moveToFirst()) return null;
            if ((System.currentTimeMillis() - c.getLong(5)) > maxAgeMs) return null;
            Models.ResolvedLink rl = new Models.ResolvedLink();
            rl.provider = c.getString(0);
            rl.fileId = c.getString(1);
            rl.fileUrl = c.getString(2);
            rl.fileName = c.getString(3);
            rl.fileSize = c.getLong(4);
            if ("pixeldrain".equals(rl.provider) && !rl.fileId.isEmpty()) {
                rl.fallbackUrl = "https://pixeldrain.com/api/file/" + rl.fileId;
            }
            return rl;
        }
    }

    public synchronized void saveResolvedLink(String goHref, String provider, String fileId, String fileUrl, String fileName, long fileSize) {
        ContentValues cv = new ContentValues();
        cv.put("go_href", goHref);
        cv.put("provider", provider);
        cv.put("file_id", fileId);
        cv.put("file_url", fileUrl);
        cv.put("file_name", fileName);
        cv.put("file_size", fileSize);
        cv.put("resolved_at", System.currentTimeMillis());
        getWritableDatabase().insertWithOnConflict("resolved_links", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public synchronized void clearResolvedLink(String goHref) {
        getWritableDatabase().delete("resolved_links", "go_href=?", new String[]{goHref});
    }

    // ---------- Watch progress ----------
    public synchronized void saveProgress(String key, String arcSlug, String source, int epNum,
                                          String title, double posSec, double durSec, boolean completed) {
        ContentValues cv = new ContentValues();
        cv.put("episode_key", key);
        cv.put("arc_slug", arcSlug);
        cv.put("source", source);
        cv.put("episode_num", epNum);
        cv.put("title", title == null ? "" : title);
        cv.put("position_sec", Math.max(0.0, posSec));
        cv.put("duration_sec", Math.max(0.0, durSec));
        cv.put("completed", completed ? 1 : 0);
        cv.put("last_watched_at", System.currentTimeMillis());
        getWritableDatabase().insertWithOnConflict("watch_progress", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public synchronized Models.Progress getProgress(String key) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT episode_key, arc_slug, source, episode_num, title, position_sec, duration_sec, completed, last_watched_at "
                        + "FROM watch_progress WHERE episode_key=?", new String[]{key})) {
            if (!c.moveToFirst()) return null;
            return readProgress(c);
        }
    }

    public synchronized Map<String, Models.Progress> getAllProgress() {
        Map<String, Models.Progress> out = new HashMap<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT episode_key, arc_slug, source, episode_num, title, position_sec, duration_sec, completed, last_watched_at "
                        + "FROM watch_progress ORDER BY last_watched_at DESC", null)) {
            while (c.moveToNext()) {
                Models.Progress p = readProgress(c);
                out.put(p.episodeKey, p);
            }
        }
        return out;
    }

    public synchronized List<Models.Progress> getRecentProgress(int limit) {
        List<Models.Progress> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT episode_key, arc_slug, source, episode_num, title, position_sec, duration_sec, completed, last_watched_at "
                        + "FROM watch_progress ORDER BY last_watched_at DESC LIMIT ?", new String[]{String.valueOf(limit)})) {
            while (c.moveToNext()) out.add(readProgress(c));
        }
        return out;
    }

    private Models.Progress readProgress(Cursor c) {
        Models.Progress p = new Models.Progress();
        p.episodeKey = c.getString(0);
        p.arcSlug = c.getString(1);
        p.source = c.getString(2);
        p.episodeNum = c.getInt(3);
        p.title = c.getString(4);
        p.positionSec = c.getDouble(5);
        p.durationSec = c.getDouble(6);
        p.completed = c.getInt(7) != 0;
        p.lastWatchedAt = c.getLong(8);
        return p;
    }

    // ---------- Skip rules ----------
    public synchronized Models.SkipRule getArcSkipRule(String arcSlug) {
        Models.SkipRule r = new Models.SkipRule();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT intro_start, intro_end, outro_start, outro_from_end, quick_skip_seconds "
                        + "FROM arc_skip_rules WHERE arc_slug=?", new String[]{arcSlug})) {
            if (c.moveToFirst()) {
                r.introStart = c.isNull(0) ? null : c.getDouble(0);
                r.introEnd = c.isNull(1) ? null : c.getDouble(1);
                r.outroStart = c.isNull(2) ? null : c.getDouble(2);
                r.outroFromEnd = c.isNull(3) ? null : c.getDouble(3);
                r.quickSkipSeconds = c.isNull(4) ? null : c.getDouble(4);
            }
        }
        return r;
    }

    public synchronized void saveArcSkipRule(String arcSlug, Models.SkipRule r) {
        ContentValues cv = new ContentValues();
        cv.put("arc_slug", arcSlug);
        if (r.introStart == null) cv.putNull("intro_start"); else cv.put("intro_start", r.introStart);
        if (r.introEnd == null) cv.putNull("intro_end"); else cv.put("intro_end", r.introEnd);
        if (r.outroStart == null) cv.putNull("outro_start"); else cv.put("outro_start", r.outroStart);
        if (r.outroFromEnd == null) cv.putNull("outro_from_end"); else cv.put("outro_from_end", r.outroFromEnd);
        if (r.quickSkipSeconds == null) cv.putNull("quick_skip_seconds"); else cv.put("quick_skip_seconds", r.quickSkipSeconds);
        getWritableDatabase().insertWithOnConflict("arc_skip_rules", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public synchronized void clearArcSkipRule(String arcSlug) {
        getWritableDatabase().delete("arc_skip_rules", "arc_slug=?", new String[]{arcSlug});
    }

    // ---------- Pinned episodes ----------
    public synchronized boolean isPinned(String key) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT 1 FROM pinned_episodes WHERE episode_key=?", new String[]{key})) {
            return c.moveToFirst();
        }
    }

    public synchronized void setPinned(String key, boolean pinned) {
        if (pinned) {
            ContentValues cv = new ContentValues();
            cv.put("episode_key", key);
            cv.put("pinned_at", System.currentTimeMillis());
            getWritableDatabase().insertWithOnConflict("pinned_episodes", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        } else {
            getWritableDatabase().delete("pinned_episodes", "episode_key=?", new String[]{key});
        }
    }

    public synchronized Set<String> getPinnedKeys() {
        Set<String> out = new HashSet<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT episode_key FROM pinned_episodes", null)) {
            while (c.moveToNext()) out.add(c.getString(0));
        }
        return out;
    }

    // ---------- Subtitle prefs ----------
    public synchronized Models.SubtitlePref getSubtitlePref(String key) {
        Models.SubtitlePref p = new Models.SubtitlePref();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT offset_sec, track_id FROM subtitle_prefs WHERE episode_key=?", new String[]{key})) {
            if (c.moveToFirst()) {
                p.offsetSec = c.getDouble(0);
                p.trackId = c.getString(1);
            }
        }
        return p;
    }

    public synchronized void saveSubtitlePref(String key, double offsetSec, String trackId) {
        ContentValues cv = new ContentValues();
        cv.put("episode_key", key);
        cv.put("offset_sec", Math.round(offsetSec * 100.0) / 100.0);
        cv.put("track_id", trackId == null ? "" : trackId);
        getWritableDatabase().insertWithOnConflict("subtitle_prefs", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    // ---------- One Piece Manga progress ----------
    public synchronized void saveMangaProgress(String chapterId, double chapterNum, int pageIndex, int pageCount, boolean completed) {
        ContentValues cv = new ContentValues();
        cv.put("chapter_id", chapterId);
        cv.put("chapter_num", chapterNum);
        cv.put("page_index", Math.max(0, pageIndex));
        cv.put("page_count", Math.max(0, pageCount));
        cv.put("completed", completed ? 1 : 0);
        cv.put("last_read_at", System.currentTimeMillis());
        getWritableDatabase().insertWithOnConflict("manga_progress", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public synchronized Map<String, Models.MangaProgress> getAllMangaProgress() {
        Map<String, Models.MangaProgress> out = new HashMap<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT chapter_id, chapter_num, page_index, page_count, completed, last_read_at "
                        + "FROM manga_progress ORDER BY last_read_at DESC", null)) {
            while (c.moveToNext()) {
                Models.MangaProgress mp = new Models.MangaProgress();
                mp.chapterId = c.getString(0);
                mp.chapterNum = c.getDouble(1);
                mp.pageIndex = c.getInt(2);
                mp.pageCount = c.getInt(3);
                mp.completed = c.getInt(4) != 0;
                mp.lastReadAt = c.getLong(5);
                out.put(mp.chapterId, mp);
            }
        }
        return out;
    }

    // ---------- Normal One Piece (animesuge.cz) progress ----------
    public synchronized void saveNormalOpProgress(double episodeNum, boolean completed) {
        ContentValues cv = new ContentValues();
        cv.put("episode_num", episodeNum);
        cv.put("completed", completed ? 1 : 0);
        cv.put("last_watched_at", System.currentTimeMillis());
        getWritableDatabase().insertWithOnConflict("normal_op_progress", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public synchronized Map<Double, Models.NormalOpProgress> getAllNormalOpProgress() {
        Map<Double, Models.NormalOpProgress> out = new HashMap<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT episode_num, completed, last_watched_at "
                        + "FROM normal_op_progress ORDER BY last_watched_at DESC", null)) {
            while (c.moveToNext()) {
                Models.NormalOpProgress np = new Models.NormalOpProgress();
                np.episodeNum = c.getDouble(0);
                np.completed = c.getInt(1) != 0;
                np.lastWatchedAt = c.getLong(2);
                out.put(np.episodeNum, np);
            }
        }
        return out;
    }
}
