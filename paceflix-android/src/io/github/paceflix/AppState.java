package io.github.paceflix;

import android.content.Context;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class AppState {
    private static AppState instance;

    public List<Models.Arc> arcs = new ArrayList<>();
    public Map<String, Models.Arc> arcsBySlug = new HashMap<>();
    public Map<String, Models.MuhnFolder> muhnFolders = new HashMap<>();
    public Map<String, Models.Episode> episodeIndex = new HashMap<>();
    public Map<String, SparseStream> streams = new HashMap<>();
    public String selectedEpisodeKey = "";
    public String activePlaybackKey = "";
    public String selectedArcModeOverride = "";

    public static synchronized AppState get() {
        if (instance == null) instance = new AppState();
        return instance;
    }

    public synchronized void rebuildIndexes(PaceDb db) {
        arcsBySlug.clear();
        episodeIndex.clear();
        muhnFolders = db.getAllMuhnFolders();
        int prefRes = db.getInt("preferred_resolution", 1080);
        boolean subFb = db.getBool("show_sub_fallback", true);
        String srcMode = db.getString("source_mode", "auto");

        for (Models.Arc a : arcs) {
            arcsBySlug.put(a.slug, a);
            Models.MuhnFolder mf = muhnFolders.get(a.slug);
            List<Models.MuhnFile> mFiles = mf != null ? mf.files : Collections.<Models.MuhnFile>emptyList();
            for (Models.Episode ep : CatalogClient.buildArcEpisodes(a, mFiles, srcMode, prefRes, subFb)) {
                episodeIndex.put(ep.episodeKey, ep);
            }
            for (Models.Episode ep : CatalogClient.buildArcEpisodes(a, mFiles, "auto", prefRes, subFb)) {
                if (!episodeIndex.containsKey(ep.episodeKey)) episodeIndex.put(ep.episodeKey, ep);
            }
            if (!mFiles.isEmpty()) {
                for (Models.Episode ep : CatalogClient.buildArcEpisodes(a, mFiles, "muhn", prefRes, subFb)) {
                    if (!episodeIndex.containsKey(ep.episodeKey)) episodeIndex.put(ep.episodeKey, ep);
                }
            }
            for (Models.Episode ep : CatalogClient.buildArcEpisodes(a, Collections.<Models.MuhnFile>emptyList(), "onepace", prefRes, true)) {
                if (!episodeIndex.containsKey(ep.episodeKey)) episodeIndex.put(ep.episodeKey, ep);
            }
        }
    }

    public synchronized Models.Episode findNextEpisode(PaceDb db, String episodeKey) {
        Models.Episode ep = episodeIndex.get(episodeKey);
        if (ep == null) return null;
        Models.Arc curArc = arcsBySlug.get(ep.arcSlug);
        if (curArc == null) return null;
        Models.MuhnFolder mf = muhnFolders.get(curArc.slug);
        List<Models.MuhnFile> mFiles = mf != null ? mf.files : Collections.<Models.MuhnFile>emptyList();
        int prefRes = db.getInt("preferred_resolution", 1080);
        boolean subFb = db.getBool("show_sub_fallback", true);

        String[] modes = new String[]{
                selectedArcModeOverride.isEmpty() ? db.getString("source_mode", "auto") : selectedArcModeOverride,
                "auto", ep.source
        };
        for (String m : modes) {
            List<Models.Episode> seq = CatalogClient.buildArcEpisodes(curArc, mFiles, m, prefRes, subFb);
            for (int i = 0; i < seq.size(); i++) {
                if (seq.get(i).episodeKey.equals(episodeKey)) {
                    if (i + 1 < seq.size()) return seq.get(i + 1);
                    break;
                }
            }
        }

        for (Models.Arc a : arcs) {
            if (a.order > curArc.order && !a.special) {
                Models.MuhnFolder nmf = muhnFolders.get(a.slug);
                List<Models.MuhnFile> nFiles = nmf != null ? nmf.files : Collections.<Models.MuhnFile>emptyList();
                List<Models.Episode> nextEps = CatalogClient.buildArcEpisodes(a, nFiles, "auto", prefRes, subFb);
                if (!nextEps.isEmpty()) return nextEps.get(0);
            }
        }
        return null;
    }

    public synchronized Models.Episode findPrevEpisode(PaceDb db, String episodeKey) {
        Models.Episode ep = episodeIndex.get(episodeKey);
        if (ep == null) return null;
        Models.Arc curArc = arcsBySlug.get(ep.arcSlug);
        if (curArc == null) return null;
        Models.MuhnFolder mf = muhnFolders.get(curArc.slug);
        List<Models.MuhnFile> mFiles = mf != null ? mf.files : Collections.<Models.MuhnFile>emptyList();
        int prefRes = db.getInt("preferred_resolution", 1080);
        boolean subFb = db.getBool("show_sub_fallback", true);
        String[] modes = new String[]{
                selectedArcModeOverride.isEmpty() ? db.getString("source_mode", "auto") : selectedArcModeOverride,
                "auto", ep.source
        };
        for (String m : modes) {
            List<Models.Episode> seq = CatalogClient.buildArcEpisodes(curArc, mFiles, m, prefRes, subFb);
            for (int i = 0; i < seq.size(); i++) {
                if (seq.get(i).episodeKey.equals(episodeKey)) {
                    return i > 0 ? seq.get(i - 1) : null;
                }
            }
        }
        return null;
    }

    public synchronized SparseStream getOrCreateStream(Context ctx, PaceDb db, Models.Episode ep, Models.ResolvedLink info) {
        SparseStream existing = streams.get(ep.episodeKey);
        if (existing != null && !existing.closed) {
            existing.url = info.fileUrl;
            return existing;
        }
        int workers = db.getInt("prefetch_workers", 2);
        SparseStream s = new SparseStream(ctx.getApplicationContext(), ep, info, workers);
        streams.put(ep.episodeKey, s);
        return s;
    }

    public synchronized long deleteStreamAndFiles(Context ctx, String episodeKey) {
        SparseStream s = streams.remove(episodeKey);
        try { LocalRangeServer.get().unregisterKey(episodeKey); } catch (Exception ignored) {}
        if (s != null) return s.deleteFiles();
        return SparseStream.deleteEpisodeByKey(ctx, episodeKey);
    }

    public synchronized long clearAllCache(Context ctx) {
        for (SparseStream s : new ArrayList<>(streams.values())) {
            try { LocalRangeServer.get().unregisterKey(s.episodeKey); } catch (Exception ignored) {}
            s.close();
        }
        streams.clear();
        return SparseStream.clearAllCache(ctx);
    }
}
