package io.github.paceflix;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MangaClient {
    public static final String MANGA_ID = "sVC2A";
    public static final String MANGA_PAGE_URL = "https://atsu.moe/manga/" + MANGA_ID;
    public static final String ALL_CHAPTERS_URL = "https://atsu.moe/api/manga/allChapters?mangaId=" + MANGA_ID;
    public static final String READ_CHAPTER_URL = "https://atsu.moe/api/read/chapter";
    private static final String CDN_BASE = "https://cdn.atsu.moe";
    private static final String CACHE_KEY = "manga_onepiece_v1";

    private MangaClient() {}

    private static String cdnUrl(String rel) {
        if (rel == null) return "";
        String s = rel.trim();
        if (s.isEmpty()) return "";
        if (s.startsWith("http://") || s.startsWith("https://")) return s;
        if (s.startsWith("/static/")) return CDN_BASE + s;
        if (s.startsWith("static/")) return CDN_BASE + "/" + s;
        if (s.startsWith("/")) return CDN_BASE + "/static" + s;
        return CDN_BASE + "/static/" + s;
    }

    public static String numLabel(double num) {
        if (Math.abs(num - Math.rint(num)) < 1e-6) {
            return String.valueOf((long) Math.rint(num));
        }
        String s = String.format(Locale.US, "%.2f", num);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s;
    }

    private static String httpGet(String urlStr, String referer, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setRequestProperty("User-Agent", CatalogClient.USER_AGENT);
        conn.setRequestProperty("Accept", "application/json,text/html,*/*");
        if (referer != null && !referer.isEmpty()) {
            conn.setRequestProperty("Referer", referer);
        }
        conn.setInstanceFollowRedirects(true);
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code + " for " + urlStr);
            return CatalogClient.readAll(conn.getInputStream());
        } finally {
            conn.disconnect();
        }
    }

    public static final class CatalogBundle {
        public Models.MangaInfo info = new Models.MangaInfo();
        public List<Models.MangaChapter> chapters = new ArrayList<>();
    }

    public static CatalogBundle loadCached(PaceDb db) {
        String raw = db.getCache(CACHE_KEY, 0L);
        if (raw == null || raw.isEmpty()) return null;
        try {
            JSONObject root = new JSONObject(raw);
            JSONObject infoObj = root.optJSONObject("info");
            JSONArray chArr = root.optJSONArray("chapters");
            if (infoObj == null || chArr == null || chArr.length() == 0) return null;
            CatalogBundle b = new CatalogBundle();
            b.info.id = infoObj.optString("id", MANGA_ID);
            b.info.url = infoObj.optString("url", MANGA_PAGE_URL);
            b.info.title = infoObj.optString("title", "ONE PIECE");
            b.info.synopsis = infoObj.optString("synopsis", "");
            b.info.status = infoObj.optString("status", "");
            b.info.released = infoObj.optString("released", "");
            b.info.author = infoObj.optString("author", "");
            b.info.posterUrl = infoObj.optString("poster_url", "");
            b.info.bannerUrl = infoObj.optString("banner_url", "");
            b.info.totalChapters = infoObj.optInt("total_chapters", chArr.length());
            for (int i = 0; i < chArr.length(); i++) {
                JSONObject o = chArr.getJSONObject(i);
                Models.MangaChapter ch = new Models.MangaChapter();
                ch.id = o.optString("id");
                ch.number = o.optDouble("number", i + 1);
                ch.numberLabel = o.optString("number_label", numLabel(ch.number));
                ch.title = o.optString("title", "Chapter " + ch.numberLabel);
                ch.official = o.optBoolean("official", false);
                ch.pageCount = o.optInt("page_count", 0);
                ch.scanlator = o.optString("scanlator", "");
                b.chapters.add(ch);
            }
            return b;
        } catch (Exception e) {
            return null;
        }
    }

    public static CatalogBundle refresh(PaceDb db, boolean force) throws Exception {
        if (!force) {
            CatalogBundle c = loadCached(db);
            if (c != null && !c.chapters.isEmpty()) return c;
        }
        String html = httpGet(MANGA_PAGE_URL, "https://atsu.moe/", 20000);
        Pattern p = Pattern.compile("window\\.mangaPage\\s*=\\s*(.*?);\\s*</script>", Pattern.DOTALL);
        Matcher m = p.matcher(html);
        if (!m.find()) throw new Exception("Could not locate mangaPage metadata on atsu.moe");
        JSONObject raw = new JSONObject(m.group(1));
        JSONObject mp = raw.optJSONObject("mangaPage");
        if (mp == null) throw new Exception("Unexpected mangaPage payload");
        String gotId = mp.optString("id", MANGA_ID);
        if (!gotId.isEmpty() && !MANGA_ID.equals(gotId)) {
            throw new Exception("Unexpected manga ID: " + gotId);
        }

        CatalogBundle bundle = new CatalogBundle();
        bundle.info.id = MANGA_ID;
        bundle.info.url = MANGA_PAGE_URL;
        bundle.info.title = mp.optString("title", "ONE PIECE");
        bundle.info.synopsis = mp.optString("synopsis", "").trim();
        bundle.info.status = mp.optString("status", "");

        double rawRel = mp.optDouble("released", 0.0);
        if (rawRel > 10000.0) {
            Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
            cal.setTimeInMillis((long) rawRel);
            bundle.info.released = String.valueOf(cal.get(Calendar.YEAR));
        } else {
            String relStr = mp.optString("released", "").trim();
            if (relStr.matches("\\d{10,}")) {
                Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
                cal.setTimeInMillis(Long.parseLong(relStr));
                bundle.info.released = String.valueOf(cal.get(Calendar.YEAR));
            } else {
                bundle.info.released = relStr;
            }
        }

        JSONArray authors = mp.optJSONArray("authors");
        if (authors != null && authors.length() > 0) {
            Object a0 = authors.opt(0);
            if (a0 instanceof JSONObject) {
                bundle.info.author = ((JSONObject) a0).optString("name", "");
            } else if (a0 != null) {
                bundle.info.author = String.valueOf(a0);
            }
        }
        JSONObject poster = mp.optJSONObject("poster");
        if (poster != null) {
            String pi = poster.optString("image", "");
            if (pi.isEmpty()) pi = poster.optString("largeImage", "");
            bundle.info.posterUrl = cdnUrl(pi);
        }
        JSONObject banner = mp.optJSONObject("banner");
        if (banner != null) {
            bundle.info.bannerUrl = cdnUrl(banner.optString("url", ""));
        }

        Map<String, String> scanlators = new HashMap<>();
        JSONArray scArr = mp.optJSONArray("scanlators");
        if (scArr != null) {
            for (int i = 0; i < scArr.length(); i++) {
                JSONObject sc = scArr.optJSONObject(i);
                if (sc != null && !sc.optString("id").isEmpty()) {
                    scanlators.put(sc.optString("id"), sc.optString("name", "Unknown"));
                }
            }
        }

        String chRaw = httpGet(ALL_CHAPTERS_URL, MANGA_PAGE_URL, 20000);
        JSONObject chJson = new JSONObject(chRaw);
        JSONArray rawChs = chJson.optJSONArray("chapters");
        if (rawChs == null || rawChs.length() == 0) {
            throw new Exception("atsu.moe returned an empty chapter list");
        }

        Map<Double, List<Models.MangaChapter>> grouped = new HashMap<>();
        for (int i = 0; i < rawChs.length(); i++) {
            JSONObject o = rawChs.optJSONObject(i);
            if (o == null) continue;
            String cid = o.optString("id", "").trim();
            if (cid.isEmpty()) continue;
            double num = o.optDouble("number", -1.0);
            if (num < 0) continue;
            String scId = o.optString("scanlationMangaId", "");
            String scName = scanlators.containsKey(scId) ? scanlators.get(scId) : "";
            String title = o.optString("title", "").trim();
            String nl = numLabel(num);
            if (title.isEmpty()) title = "Chapter " + nl;

            Models.MangaChapter ch = new Models.MangaChapter();
            ch.id = cid;
            ch.number = num;
            ch.numberLabel = nl;
            ch.title = title;
            ch.scanlator = scName;
            ch.pageCount = o.optInt("pageCount", 0);
            String lowSc = scName.toLowerCase(Locale.US);
            ch.official = lowSc.contains("official") || lowSc.contains("viz") || lowSc.contains("manga plus");

            List<Models.MangaChapter> list = grouped.get(num);
            if (list == null) {
                list = new ArrayList<>();
                grouped.put(num, list);
            }
            list.add(ch);
        }

        List<Double> nums = new ArrayList<>(grouped.keySet());
        Collections.sort(nums);
        for (Double n : nums) {
            List<Models.MangaChapter> cands = grouped.get(n);
            Collections.sort(cands, new Comparator<Models.MangaChapter>() {
                @Override public int compare(Models.MangaChapter a, Models.MangaChapter b) {
                    if (a.official != b.official) return a.official ? -1 : 1;
                    return Integer.compare(b.pageCount, a.pageCount);
                }
            });
            bundle.chapters.add(cands.get(0));
        }
        bundle.info.totalChapters = bundle.chapters.size();

        // Persist compact JSON cache
        JSONObject saveRoot = new JSONObject();
        JSONObject infoObj = new JSONObject();
        infoObj.put("id", bundle.info.id);
        infoObj.put("url", bundle.info.url);
        infoObj.put("title", bundle.info.title);
        infoObj.put("synopsis", bundle.info.synopsis);
        infoObj.put("status", bundle.info.status);
        infoObj.put("released", bundle.info.released);
        infoObj.put("author", bundle.info.author);
        infoObj.put("poster_url", bundle.info.posterUrl);
        infoObj.put("banner_url", bundle.info.bannerUrl);
        infoObj.put("total_chapters", bundle.info.totalChapters);
        JSONArray chArr = new JSONArray();
        for (Models.MangaChapter ch : bundle.chapters) {
            JSONObject o = new JSONObject();
            o.put("id", ch.id);
            o.put("number", ch.number);
            o.put("number_label", ch.numberLabel);
            o.put("title", ch.title);
            o.put("official", ch.official);
            o.put("page_count", ch.pageCount);
            o.put("scanlator", ch.scanlator);
            chArr.put(o);
        }
        saveRoot.put("info", infoObj);
        saveRoot.put("chapters", chArr);
        db.setCache(CACHE_KEY, saveRoot.toString());
        return bundle;
    }

    public static List<String> fetchChapterPageUrls(Context ctx, String chapterId) throws Exception {
        File dir = new File(new File(ctx.getCacheDir(), "manga"), chapterId);
        File meta = new File(dir, "pages.json");
        if (meta.exists() && meta.length() > 4) {
            try {
                byte[] bytes = java.nio.file.Files.readAllBytes(meta.toPath());
                JSONArray arr = new JSONArray(new String(bytes, StandardCharsets.UTF_8));
                List<String> cached = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) cached.add(arr.getString(i));
                if (!cached.isEmpty()) return cached;
            } catch (Exception ignored) {}
        }
        String url = READ_CHAPTER_URL + "?mangaId=" + URLEncoder.encode(MANGA_ID, "UTF-8")
                + "&chapterId=" + URLEncoder.encode(chapterId, "UTF-8");
        String raw = httpGet(url, "https://atsu.moe/read/" + MANGA_ID + "/" + chapterId, 20000);
        JSONObject obj = new JSONObject(raw);
        JSONObject rc = obj.optJSONObject("readChapter");
        JSONArray pages = rc != null ? rc.optJSONArray("pages") : obj.optJSONArray("pages");
        if (pages == null || pages.length() == 0) {
            throw new Exception("No pages returned for this chapter");
        }
        List<String> urls = new ArrayList<>();
        JSONArray saveArr = new JSONArray();
        for (int i = 0; i < pages.length(); i++) {
            JSONObject p = pages.optJSONObject(i);
            String img = p != null ? p.optString("image", "") : pages.optString(i, "");
            String full = cdnUrl(img);
            if (!full.isEmpty()) {
                urls.add(full);
                saveArr.put(full);
            }
        }
        if (urls.isEmpty()) throw new Exception("Empty page URLs");
        dir.mkdirs();
        try (FileOutputStream fos = new FileOutputStream(meta)) {
            fos.write(saveArr.toString().getBytes(StandardCharsets.UTF_8));
        }
        return urls;
    }

    public static File downloadPageFile(Context ctx, String chapterId, int index, String imgUrl) throws Exception {
        String ext = ".webp";
        String low = imgUrl.toLowerCase(Locale.US);
        if (low.endsWith(".jpg") || low.endsWith(".jpeg")) ext = ".jpg";
        else if (low.endsWith(".png")) ext = ".png";
        File dir = new File(new File(ctx.getCacheDir(), "manga"), chapterId);
        dir.mkdirs();
        File dest = new File(dir, String.format(Locale.US, "page_%03d%s", index, ext));
        if (dest.exists() && dest.length() > 256) return dest;

        HttpURLConnection conn = (HttpURLConnection) new URL(imgUrl).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(25000);
        conn.setRequestProperty("User-Agent", CatalogClient.USER_AGENT);
        conn.setRequestProperty("Referer", "https://atsu.moe/read/" + MANGA_ID + "/" + chapterId);
        conn.setInstanceFollowRedirects(true);
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code);
            File tmp = new File(dir, dest.getName() + ".tmp");
            try (InputStream in = conn.getInputStream(); FileOutputStream fos = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) fos.write(buf, 0, n);
            }
            if (tmp.length() <= 256) {
                tmp.delete();
                throw new Exception("Empty page image");
            }
            tmp.renameTo(dest);
            return dest;
        } finally {
            conn.disconnect();
        }
    }

    public static Models.MangaProgressSummary computeSummary(
            List<Models.MangaChapter> chapters, Map<String, Models.MangaProgress> progMap) {
        Models.MangaProgressSummary s = new Models.MangaProgressSummary();
        int total = chapters.size();
        s.totalChapters = total;
        if (total == 0) return s;

        int frontier = -1;
        int earliest = -1;
        for (int i = 0; i < total; i++) {
            Models.MangaChapter ch = chapters.get(i);
            Models.MangaProgress p = progMap.get(ch.id);
            if (p != null && (p.completed || p.pageIndex > 0)) {
                frontier = i;
                if (earliest == -1) earliest = i;
            }
        }
        Models.MangaChapter latest = chapters.get(total - 1);
        s.latestChapterId = latest.id;
        s.latestChapterLabel = latest.numberLabel;

        if (frontier == -1) {
            Models.MangaChapter first = chapters.get(0);
            s.resumeChapterId = first.id;
            s.resumeChapterLabel = first.numberLabel;
            s.chaptersLeft = total;
            return s;
        }

        s.hasProgress = true;
        Models.MangaChapter fCh = chapters.get(frontier);
        Models.MangaProgress fP = progMap.get(fCh.id);
        boolean fDone = fP != null && fP.completed;
        int completed = frontier + (fDone ? 1 : 0);
        int prior = Math.max(0, earliest);
        for (int i = earliest; i < frontier; i++) {
            Models.MangaProgress ip = progMap.get(chapters.get(i).id);
            if (ip == null || !ip.completed) prior++;
        }
        if (fDone && frontier + 1 < total) {
            Models.MangaChapter next = chapters.get(frontier + 1);
            s.resumeChapterId = next.id;
            s.resumeChapterLabel = next.numberLabel;
            s.resumePage = 0;
        } else {
            s.resumeChapterId = fCh.id;
            s.resumeChapterLabel = fCh.numberLabel;
            s.resumePage = fDone ? 0 : (fP != null ? fP.pageIndex : 0);
        }
        s.completedChapters = completed;
        s.chaptersLeft = Math.max(0, total - completed);
        s.priorAssumedCount = prior;
        s.progressFraction = (double) completed / total;
        s.percentComplete = Math.round(s.progressFraction * 1000.0) / 10.0;
        s.isCaughtUp = s.chaptersLeft == 0;
        return s;
    }
}
