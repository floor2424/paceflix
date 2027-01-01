package io.github.paceflix;

import android.text.Html;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class NormalOnePieceClient {
    public static final String ANIME_ID = "1642";
    public static final String SERIES_URL = "https://animesuge.cz/anime/one-piece-odmau";
    private static final String EPISODE_LIST_URL = "https://animesuge.cz/ajax/episode/list/" + ANIME_ID;
    private static final String SERVER_LIST_URL = "https://animesuge.cz/ajax/server/list";
    private static final String SERVER_GET_URL = "https://animesuge.cz/ajax/server";
    private static final String MAPPER_API_BASE = "https://mapper.nekostream.site/api/mal";
    public static final String BACKDROP_URL = "https://image.tmdb.org/t/p/original/a6ptrTUH1c5OdWanjyYtAkOuYD0.jpg";
    private static final String SERIES_DESC =
            "Barely surviving in a barrel after passing through a terrible whirlpool at sea, "
                    + "carefree Monkey D. Luffy ends up aboard a ship under attack by fearsome pirates — "
                    + "and sets sail to become King of the Pirates.";
    private static final String CACHE_KEY = "normal_op_v1";

    private static final Pattern EP_TAG_RE = Pattern.compile(
            "<a\\b[^>]*data-id=\"([^\"]+)\"[^>]*title=\"([^\"]*)\"[^>]*data-mal=\"([^\"]*)\"[^>]*"
                    + "data-timestamp=\"([^\"]*)\"[^>]*data-slug=\"([^\"]+)\"[^>]*data-sub=\"([^\"]*)\"[^>]*"
                    + "data-dub=\"([^\"]*)\"[^>]*data-ids=\"([^\"]+)\"",
            Pattern.DOTALL);

    private NormalOnePieceClient() {}

    public static String rangeKeyFor(double epNum) {
        int idx = Math.max(0, (int) Math.floor((Math.max(1.0, epNum) - 1.0) / 100.0));
        int start = idx * 100 + 1;
        return start + "-" + (start + 99);
    }

    private static String unescapeHtml(String s) {
        if (s == null) return "";
        return Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString().trim();
    }

    private static String httpGetAjax(String urlStr, String referer, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setRequestProperty("User-Agent", CatalogClient.USER_AGENT);
        conn.setRequestProperty("X-Requested-With", "XMLHttpRequest");
        conn.setRequestProperty("Referer", referer);
        conn.setInstanceFollowRedirects(true);
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code);
            return CatalogClient.readAll(conn.getInputStream());
        } finally {
            conn.disconnect();
        }
    }

    public static final class CatalogBundle {
        public Models.NormalOpInfo info = new Models.NormalOpInfo();
        public List<Models.NormalOpEpisode> episodes = new ArrayList<>();
    }

    public static CatalogBundle loadCached(PaceDb db) {
        String raw = db.getCache(CACHE_KEY, 0L);
        if (raw == null || raw.isEmpty()) return null;
        try {
            JSONObject root = new JSONObject(raw);
            JSONObject infoObj = root.optJSONObject("info");
            JSONArray epArr = root.optJSONArray("episodes");
            if (infoObj == null || epArr == null || epArr.length() == 0) return null;
            CatalogBundle b = new CatalogBundle();
            b.info.title = infoObj.optString("title", "ONE PIECE");
            b.info.seriesUrl = infoObj.optString("series_url", SERIES_URL);
            b.info.description = infoObj.optString("description", SERIES_DESC);
            b.info.backdropUrl = infoObj.optString("backdrop_url", BACKDROP_URL);
            b.info.totalEpisodes = infoObj.optInt("total_episodes", epArr.length());
            b.info.dubCount = infoObj.optInt("dub_count", 0);
            b.info.subCount = infoObj.optInt("sub_count", 0);
            b.info.latestLabel = infoObj.optString("latest_label", "");
            for (int i = 0; i < epArr.length(); i++) {
                JSONObject o = epArr.getJSONObject(i);
                Models.NormalOpEpisode ep = new Models.NormalOpEpisode();
                ep.number = o.optDouble("number", i + 1);
                ep.numberLabel = o.optString("number_label", MangaClient.numLabel(ep.number));
                ep.id = o.optString("id");
                ep.title = o.optString("title", "Episode " + ep.numberLabel);
                ep.malId = o.optString("mal_id", "21");
                ep.timestamp = o.optString("timestamp", "");
                ep.hasSub = o.optBoolean("has_sub", true);
                ep.hasDub = o.optBoolean("has_dub", false);
                ep.dataIds = o.optString("data_ids", "");
                ep.pageUrl = o.optString("page_url", SERIES_URL + "/ep-" + ep.numberLabel);
                ep.rangeKey = rangeKeyFor(ep.number);
                b.episodes.add(ep);
            }
            return b;
        } catch (Exception e) {
            return null;
        }
    }

    public static CatalogBundle refresh(PaceDb db, boolean force) throws Exception {
        if (!force) {
            CatalogBundle c = loadCached(db);
            if (c != null && !c.episodes.isEmpty()) return c;
        }
        String raw = httpGetAjax(EPISODE_LIST_URL, SERIES_URL + "/ep-1", 20000);
        JSONObject obj = new JSONObject(raw);
        String fragment = obj.optString("result", "");
        List<Models.NormalOpEpisode> eps = new ArrayList<>();
        Set<Double> seen = new HashSet<>();
        Matcher m = EP_TAG_RE.matcher(fragment);
        while (m.find()) {
            double num;
            try {
                num = Double.parseDouble(m.group(5));
            } catch (Exception e) {
                continue;
            }
            if (seen.contains(num)) continue;
            seen.add(num);
            String nl = MangaClient.numLabel(num);
            String title = unescapeHtml(m.group(2));
            if (title.isEmpty()) title = "Episode " + nl;
            Models.NormalOpEpisode ep = new Models.NormalOpEpisode();
            ep.id = m.group(1);
            ep.title = title;
            ep.malId = m.group(3).isEmpty() ? "21" : m.group(3);
            ep.timestamp = m.group(4);
            ep.number = num;
            ep.numberLabel = nl;
            ep.hasSub = "1".equals(m.group(6));
            ep.hasDub = "1".equals(m.group(7));
            ep.dataIds = m.group(8);
            ep.pageUrl = SERIES_URL + "/ep-" + nl;
            ep.rangeKey = rangeKeyFor(num);
            eps.add(ep);
        }
        if (eps.isEmpty()) throw new Exception("animesuge.cz returned an empty One Piece episode list");
        Collections.sort(eps, new Comparator<Models.NormalOpEpisode>() {
            @Override public int compare(Models.NormalOpEpisode a, Models.NormalOpEpisode b) {
                return Double.compare(a.number, b.number);
            }
        });

        CatalogBundle b = new CatalogBundle();
        int dubs = 0, subs = 0;
        for (Models.NormalOpEpisode e : eps) {
            if (e.hasDub) dubs++;
            if (e.hasSub) subs++;
        }
        b.info.title = "ONE PIECE";
        b.info.seriesUrl = SERIES_URL;
        b.info.description = SERIES_DESC;
        b.info.backdropUrl = BACKDROP_URL;
        b.info.totalEpisodes = eps.size();
        b.info.dubCount = dubs;
        b.info.subCount = subs;
        b.info.latestLabel = eps.get(eps.size() - 1).numberLabel;
        b.episodes = eps;

        JSONObject root = new JSONObject();
        JSONObject infoObj = new JSONObject();
        infoObj.put("title", b.info.title);
        infoObj.put("series_url", b.info.seriesUrl);
        infoObj.put("description", b.info.description);
        infoObj.put("backdrop_url", b.info.backdropUrl);
        infoObj.put("total_episodes", b.info.totalEpisodes);
        infoObj.put("dub_count", b.info.dubCount);
        infoObj.put("sub_count", b.info.subCount);
        infoObj.put("latest_label", b.info.latestLabel);
        JSONArray epArr = new JSONArray();
        for (Models.NormalOpEpisode e : eps) {
            JSONObject o = new JSONObject();
            o.put("number", e.number);
            o.put("number_label", e.numberLabel);
            o.put("id", e.id);
            o.put("title", e.title);
            o.put("mal_id", e.malId);
            o.put("timestamp", e.timestamp);
            o.put("has_sub", e.hasSub);
            o.put("has_dub", e.hasDub);
            o.put("data_ids", e.dataIds);
            o.put("page_url", e.pageUrl);
            epArr.put(o);
        }
        root.put("info", infoObj);
        root.put("episodes", epArr);
        db.setCache(CACHE_KEY, root.toString());
        return b;
    }

    public static List<Models.NormalOpServer> fetchServers(Models.NormalOpEpisode ep) throws Exception {
        String url = SERVER_LIST_URL + "?servers=" + URLEncoder.encode(ep.dataIds, "UTF-8");
        String raw = httpGetAjax(url, ep.pageUrl, 15000);
        String fragment = new JSONObject(raw).optString("result", "");
        List<Models.NormalOpServer> out = new ArrayList<>();
        Pattern secRe = Pattern.compile("data-type=\"(sub|dub)\"(.*?)(?=data-type=\"|\\z)", Pattern.DOTALL);
        Pattern itemRe = Pattern.compile("data-link-id=\"([^\"]+)\"[^>]*>\\s*<div><span>([^<]+)</span>");
        Matcher sm = secRe.matcher(fragment);
        while (sm.find()) {
            String kind = sm.group(1);
            Matcher im = itemRe.matcher(sm.group(2));
            while (im.find()) {
                Models.NormalOpServer srv = new Models.NormalOpServer();
                srv.type = kind;
                srv.linkId = im.group(1);
                srv.name = unescapeHtml(im.group(2));
                out.add(srv);
            }
        }
        return out;
    }

    public static String resolveServerUrl(Models.NormalOpEpisode ep, String linkId) throws Exception {
        String url = SERVER_GET_URL + "?get=" + URLEncoder.encode(linkId, "UTF-8");
        String raw = httpGetAjax(url, ep.pageUrl, 15000);
        JSONObject res = new JSONObject(raw).optJSONObject("result");
        String embed = res != null ? res.optString("url", "") : "";
        if (!embed.startsWith("http://") && !embed.startsWith("https://")) {
            throw new Exception("Server did not return a playable stream URL");
        }
        return embed;
    }

    public static List<Models.KiwiLink> fetchKiwiSubDownloads(Models.NormalOpEpisode ep) {
        List<Models.KiwiLink> out = new ArrayList<>();
        if (ep.malId.isEmpty() || ep.numberLabel.isEmpty() || ep.timestamp.isEmpty()) return out;
        try {
            String url = MAPPER_API_BASE + "/" + ep.malId + "/" + ep.numberLabel + "/" + ep.timestamp;
            String raw = httpGetAjax(url, "https://animesuge.cz/", 10000);
            JSONObject kiwi = new JSONObject(raw).optJSONObject("Kiwi");
            if (kiwi == null) return out;
            JSONObject sub = kiwi.optJSONObject("sub");
            if (sub == null) return out;
            JSONObject dl = sub.optJSONObject("download");
            if (dl == null) return out;
            String[] order = new String[]{"1080p", "720p", "480p", "360p"};
            Set<String> used = new HashSet<>();
            for (String q : order) {
                String link = dl.optString(q, "");
                if (link.startsWith("http://") || link.startsWith("https://")) {
                    Models.KiwiLink kl = new Models.KiwiLink();
                    kl.quality = q;
                    kl.url = link;
                    out.add(kl);
                    used.add(q);
                }
            }
            Iterator<String> it = dl.keys();
            while (it.hasNext()) {
                String q = it.next();
                if (used.contains(q)) continue;
                String link = dl.optString(q, "");
                if (link.startsWith("http://") || link.startsWith("https://")) {
                    Models.KiwiLink kl = new Models.KiwiLink();
                    kl.quality = q;
                    kl.url = link;
                    out.add(kl);
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static Models.NormalOpProgressSummary computeSummary(
            List<Models.NormalOpEpisode> eps, Map<Double, Models.NormalOpProgress> progMap) {
        Models.NormalOpProgressSummary s = new Models.NormalOpProgressSummary();
        int total = eps.size();
        s.totalEpisodes = total;
        if (total == 0) return s;

        int dubs = 0, subs = 0, frontier = -1, earliest = -1;
        for (int i = 0; i < total; i++) {
            Models.NormalOpEpisode e = eps.get(i);
            if (e.hasDub) dubs++;
            if (e.hasSub) subs++;
            if (progMap.containsKey(e.number)) {
                frontier = i;
                if (earliest == -1) earliest = i;
            }
        }
        s.dubEpisodes = dubs;
        s.subEpisodes = subs;
        Models.NormalOpEpisode latest = eps.get(total - 1);
        s.latestEpisodeNum = latest.number;
        s.latestEpisodeLabel = latest.numberLabel;

        if (frontier == -1) {
            Models.NormalOpEpisode first = eps.get(0);
            s.resumeEpisodeNum = first.number;
            s.resumeEpisodeLabel = first.numberLabel;
            s.episodesLeft = total;
            return s;
        }
        s.hasProgress = true;
        Models.NormalOpEpisode fEp = eps.get(frontier);
        Models.NormalOpProgress fp = progMap.get(fEp.number);
        boolean fDone = fp != null && fp.completed;
        int completed = frontier + (fDone ? 1 : 0);
        int prior = Math.max(0, earliest);
        for (int i = earliest; i < frontier; i++) {
            Models.NormalOpProgress ip = progMap.get(eps.get(i).number);
            if (ip == null || !ip.completed) prior++;
        }
        Models.NormalOpEpisode resume = (fDone && frontier + 1 < total) ? eps.get(frontier + 1) : fEp;
        s.resumeEpisodeNum = resume.number;
        s.resumeEpisodeLabel = resume.numberLabel;
        s.completedEpisodes = completed;
        s.episodesLeft = Math.max(0, total - completed);
        s.priorAssumedCount = prior;
        s.progressFraction = (double) completed / total;
        s.percentComplete = Math.round(s.progressFraction * 1000.0) / 10.0;
        s.isCaughtUp = s.episodesLeft == 0;
        return s;
    }
}
