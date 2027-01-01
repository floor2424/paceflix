package io.github.paceflix;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class CatalogClient {
    public static final String ONE_PACE_BASE = "https://onepace.net";
    public static final String ONE_PACE_WATCH_URL = ONE_PACE_BASE + "/en/watch";
    public static final String MUHN_ROOT_FOLDER_ID = "1OiT81U_kJulO9ptcBJA0wdZTSQAq83Sl";
    public static final String USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64; rv:130.0) Gecko/20100101 Firefox/130.0";

    public static final String[][] SAGA_ORDER = new String[][]{
            {"East Blue Saga", "romance-dawn", "orange-town", "syrup-village", "gaimon",
                    "baratie", "arlong-park", "the-adventures-of-buggys-crew", "loguetown"},
            {"Alabasta Saga", "reverse-mountain", "whisky-peak", "the-trials-of-koby-meppo",
                    "little-garden", "drum-island", "alabasta"},
            {"Sky Island Saga", "jaya", "skypiea"},
            {"Water 7 Saga", "long-ring-long-land", "water-seven", "enies-lobby", "post-enies-lobby"},
            {"Thriller Bark Saga", "thriller-bark"},
            {"Summit War Saga", "sabaody-archipelago", "amazon-lily", "impel-down",
                    "if-you-could-go-anywhere-the-adventures-of-the-straw-hats", "marineford", "post-war"},
            {"Fish-Man Island Saga", "return-to-sabaody", "fishman-island"},
            {"Dressrosa Saga", "punk-hazard", "dressrosa"},
            {"Whole Cake Island Saga", "zou", "whole-cake-island", "reverie"},
            {"Wano Country Saga", "wano"},
            {"Final Saga", "egghead"},
    };

    private static final Map<String, String> SLUG_TO_SAGA = new HashMap<>();
    static {
        for (String[] row : SAGA_ORDER) {
            for (int i = 1; i < row.length; i++) {
                SLUG_TO_SAGA.put(row[i], row[0]);
            }
        }
    }

    private CatalogClient() {}

    public static String httpGetString(String urlStr, int timeoutMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setInstanceFollowRedirects(true);
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code + " for " + urlStr);
            return readAll(conn.getInputStream());
        } finally {
            conn.disconnect();
        }
    }

    static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String cleanVal(String s) {
        if (s == null || "$undefined".equals(s) || "null".equals(s)) return "";
        return s;
    }

    private static String absUrl(String src) {
        String c = cleanVal(src);
        if (c.isEmpty()) return "";
        if (c.startsWith("http://") || c.startsWith("https://")) return c;
        if (c.startsWith("/")) return ONE_PACE_BASE + c;
        return ONE_PACE_BASE + "/" + c;
    }

    private static String formatTerms(JSONObject obj) {
        if (obj == null) return "";
        JSONArray terms = obj.optJSONArray("terms");
        if (terms == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < terms.length(); i++) {
            JSONObject t = terms.optJSONObject(i);
            if (t == null) continue;
            String part = "";
            String text = cleanVal(t.optString("text", ""));
            if (!text.isEmpty()) {
                part = text;
            } else {
                String frm = cleanVal(t.optString("from", ""));
                String to = cleanVal(t.optString("to", ""));
                if (!frm.isEmpty() && !to.isEmpty()) {
                    part = frm.equals(to) ? frm : (frm + "-" + to);
                } else if (!frm.isEmpty()) {
                    part = frm;
                }
            }
            if (!part.isEmpty()) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(part);
            }
        }
        return sb.toString();
    }

    public static double parseDurationSeconds(String label) {
        if (label == null || label.isEmpty()) return 0.0;
        double total = 0.0;
        Matcher mHr = Pattern.compile("(\\d+)\\s*(?:hr|hour|h)", Pattern.CASE_INSENSITIVE).matcher(label);
        if (mHr.find()) total += Integer.parseInt(mHr.group(1)) * 3600.0;
        Matcher mMin = Pattern.compile("(\\d+)\\s*(?:min|m)", Pattern.CASE_INSENSITIVE).matcher(label);
        if (mMin.find()) total += Integer.parseInt(mMin.group(1)) * 60.0;
        Matcher mSec = Pattern.compile("(\\d+)\\s*(?:sec|s)", Pattern.CASE_INSENSITIVE).matcher(label);
        if (mSec.find()) total += Integer.parseInt(mSec.group(1));
        return total;
    }

    public static String normalizeArcKey(String name) {
        String cleaned = name.trim().replaceAll("^\\s*\\d+[_\\s.-]+", "");
        return cleaned.toLowerCase(Locale.US).replaceAll("[^a-z0-9]", "");
    }

    public static int parseEpisodeNumber(String filename, int fallback) {
        String stem = filename.replaceAll("(?i)\\.(?:mp4|mkv|webm|mov)$", "");
        stem = stem.replaceAll("\\[[^\\]]*\\]", "").replaceAll("\\([^\\)]*\\)", "");
        stem = stem.replaceAll("(?i)\\s*v\\d+\\s*$", "").trim();
        Matcher m = Pattern.compile("(\\d+)\\s*$").matcher(stem);
        if (m.find()) {
            try { return Integer.parseInt(m.group(1)); } catch (Exception ignored) {}
        }
        return fallback;
    }

    // ---------- One Pace Next.js RSC parser ----------
    public static List<Models.Arc> fetchAndCacheOnePace(PaceDb db) throws Exception {
        String html = httpGetString(ONE_PACE_WATCH_URL, 30000);
        String jsonStr = extractTimelineJson(html);
        if (jsonStr == null) throw new Exception("Could not locate One Pace timeline payload");
        List<Models.Arc> arcs = parseTimelineJson(jsonStr);
        db.setCache("onepace_timeline_json", jsonStr);
        return arcs;
    }

    public static List<Models.Arc> loadCachedOnePace(PaceDb db) {
        String cached = db.getCache("onepace_timeline_json", 0);
        if (cached == null || cached.isEmpty()) return new ArrayList<>();
        try {
            return parseTimelineJson(cached);
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private static String extractTimelineJson(String html) {
        Pattern scriptPat = Pattern.compile("<script[^>]*>(.*?)</script>", Pattern.DOTALL);
        Matcher sm = scriptPat.matcher(html);
        while (sm.find()) {
            String body = sm.group(1);
            if (!body.contains("self.__next_f.push(") || !body.contains("timeline")) continue;
            int qStart = body.indexOf("[1,\"");
            if (qStart == -1) continue;
            int qEnd = body.lastIndexOf("\"])");
            if (qEnd <= qStart + 4) continue;
            String quoted = body.substring(qStart + 3, qEnd + 1);
            try {
                // Parse the JS string literal using JSONArray trick
                String payload = new JSONArray("[" + quoted + "]").getString(0);
                int idx = payload.indexOf("{\"data\":");
                if (idx == -1) continue;
                int objEnd = findBalancedJsonEnd(payload, idx);
                if (objEnd <= idx) continue;
                String candidate = payload.substring(idx, objEnd);
                JSONObject root = new JSONObject(candidate);
                JSONObject tl = root.optJSONObject("data");
                if (tl != null && tl.optJSONObject("timeline") != null) {
                    return tl.getJSONObject("timeline").toString();
                }
            } catch (Exception ignored) {}
        }
        return null;
    }

    private static int findBalancedJsonEnd(String s, int start) {
        int depth = 0;
        boolean inStr = false;
        boolean esc = false;
        for (int i = start; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (inStr) {
                if (esc) {
                    esc = false;
                } else if (ch == '\\') {
                    esc = true;
                } else if (ch == '"') {
                    inStr = false;
                }
            } else {
                if (ch == '"') inStr = true;
                else if (ch == '{') depth++;
                else if (ch == '}') {
                    depth--;
                    if (depth == 0) return i + 1;
                }
            }
        }
        return -1;
    }

    public static List<Models.Arc> parseTimelineJson(String timelineJson) throws Exception {
        JSONObject tl = new JSONObject(timelineJson);
        JSONArray segs = tl.optJSONArray("segments");
        List<Models.Arc> arcs = new ArrayList<>();
        if (segs == null) return arcs;

        for (int i = 0; i < segs.length(); i++) {
            JSONObject seg = segs.optJSONObject(i);
            if (seg == null) continue;
            Models.Arc arc = new Models.Arc();
            arc.order = i;
            arc.slug = cleanVal(seg.optString("slug", "arc-" + i));
            arc.title = cleanVal(seg.optString("title", arc.slug));
            arc.special = seg.optBoolean("special", false);
            arc.unfinished = seg.optBoolean("unfinished", false);
            arc.saga = arc.special ? "Specials" : SLUG_TO_SAGA.getOrDefault(arc.slug, "Other Arcs");
            arc.description = cleanVal(seg.optString("description", ""));
            arc.chapters = formatTerms(seg.optJSONObject("chapters"));
            arc.episodesCovered = formatTerms(seg.optJSONObject("episodes"));
            arc.durationLabel = cleanVal(seg.optString("duration", ""));

            JSONArray backdrops = seg.optJSONArray("backdrops");
            if (backdrops != null && backdrops.length() > 0 && backdrops.optJSONObject(0) != null) {
                arc.backdropUrl = absUrl(backdrops.optJSONObject(0).optString("src", ""));
            } else {
                JSONArray covers = seg.optJSONArray("covers");
                if (covers != null && covers.length() > 0 && covers.optJSONObject(0) != null) {
                    arc.backdropUrl = absUrl(covers.optJSONObject(0).optString("src", ""));
                }
            }

            JSONArray parts = seg.optJSONArray("parts");
            if (parts != null) {
                for (int j = 0; j < parts.length(); j++) {
                    JSONObject p = parts.optJSONObject(j);
                    if (p == null) continue;
                    Models.Part pt = new Models.Part();
                    pt.slug = cleanVal(p.optString("slug", arc.slug + "-" + (j + 1)));
                    pt.episodeNum = p.optInt("part", j + 1);
                    String rawTitle = cleanVal(p.optString("title", arc.title + " " + pt.episodeNum));
                    pt.title = p.optBoolean("titleRepeatsArc", false)
                            ? String.format(Locale.US, "%s %02d", arc.title, pt.episodeNum)
                            : rawTitle;
                    pt.description = cleanVal(p.optString("description", ""));
                    pt.chapters = formatTerms(p.optJSONObject("chapters"));
                    pt.episodes = formatTerms(p.optJSONObject("episodes"));
                    pt.durationLabel = cleanVal(p.optString("duration", ""));
                    pt.durationSec = parseDurationSeconds(pt.durationLabel);
                    pt.special = p.optBoolean("special", false);

                    JSONArray stills = p.optJSONArray("stills");
                    if (stills != null && stills.length() > 0 && stills.optJSONObject(0) != null) {
                        pt.stillUrl = absUrl(stills.optJSONObject(0).optString("src", ""));
                    }
                    if (pt.stillUrl.isEmpty()) pt.stillUrl = arc.backdropUrl;

                    JSONArray fgs = p.optJSONArray("fileGroups");
                    if (fgs != null) {
                        for (int k = 0; k < fgs.length(); k++) {
                            JSONObject fg = fgs.optJSONObject(k);
                            if (fg == null) continue;
                            String dub = cleanVal(fg.optString("dub", ""));
                            String sub = cleanVal(fg.optString("sub", ""));
                            String subType = cleanVal(fg.optString("sub_type", ""));
                            Map<Integer, String> target = null;
                            if ("en".equals(dub) && sub.isEmpty()) target = pt.dubStreams;
                            else if ("en".equals(dub) && "cc".equals(subType)) target = pt.ccStreams;
                            else if ("en".equals(sub) && "ja".equals(dub)) target = pt.subStreams;
                            if (target == null) continue;

                            JSONArray items = fg.optJSONArray("items");
                            if (items != null) {
                                for (int m = 0; m < items.length(); m++) {
                                    JSONObject it = items.optJSONObject(m);
                                    if (it == null) continue;
                                    int res = it.optInt("resolution", 0);
                                    String href = cleanVal(it.optString("href", ""));
                                    if (res > 0 && !href.isEmpty()) target.put(res, href);
                                }
                            }
                        }
                    }
                    if (pt.dubStreams.isEmpty() && !pt.ccStreams.isEmpty()) {
                        pt.dubStreams = new HashMap<>(pt.ccStreams);
                        pt.isCc = true;
                    }
                    pt.hasDub = !pt.dubStreams.isEmpty();
                    pt.hasSub = !pt.subStreams.isEmpty();
                    arc.onePaceParts.add(pt);
                }
            }
            arcs.add(arc);
        }
        return arcs;
    }

    // ---------- Muhn Pace Google Drive folder parser ----------
    public static void refreshMuhnRoot(PaceDb db, List<Models.Arc> arcs) throws Exception {
        String html = httpGetString("https://drive.google.com/drive/folders/" + MUHN_ROOT_FOLDER_ID, 25000);
        List<String[]> items = parseGdriveFolderHtml(html);

        Map<String, String> keyToSlug = new HashMap<>();
        for (Models.Arc a : arcs) {
            keyToSlug.put(normalizeArcKey(a.title), a.slug);
            keyToSlug.put(normalizeArcKey(a.slug), a.slug);
        }
        keyToSlug.put("postenieslobby", "post-enies-lobby");
        keyToSlug.put("postwar", "post-war");
        keyToSlug.put("fishmanisland", "fishman-island");
        keyToSlug.put("punkhazard", "punk-hazard");
        keyToSlug.put("thrillerbark", "thriller-bark");
        keyToSlug.put("wholecakeisland", "whole-cake-island");
        keyToSlug.put("sabaodyarchipelago", "sabaody-archipelago");
        keyToSlug.put("amazonlily", "amazon-lily");
        keyToSlug.put("impeldown", "impel-down");
        keyToSlug.put("returntosabaody", "return-to-sabaody");

        for (String[] item : items) {
            String id = item[0], name = item[1], mime = item[2];
            if (!"application/vnd.google-apps.folder".equals(mime)) continue;
            String key = normalizeArcKey(name);
            String slug = keyToSlug.get(key);
            if (slug == null) {
                for (Map.Entry<String, String> e : keyToSlug.entrySet()) {
                    if (!e.getKey().isEmpty() && (e.getKey().contains(key) || key.contains(e.getKey()))) {
                        slug = e.getValue();
                        break;
                    }
                }
            }
            if (slug != null) {
                db.saveMuhnFolderMeta(slug, id, name);
            }
        }
        // Standalone Muhn Pace arc folders not listed inside the root Drive folder
        db.saveMuhnFolderMeta("enies-lobby", "1wFttMBg7Mm5QPUXu3eTXw70tKnOhlP01", "Enies Lobby");
    }

    public static List<Models.MuhnFile> fetchMuhnArcFiles(PaceDb db, String arcSlug, String folderId, String folderName) throws Exception {
        String html = httpGetString("https://drive.google.com/drive/folders/" + folderId, 25000);
        List<String[]> items = parseGdriveFolderHtml(html);
        List<String[]> videos = new ArrayList<>();
        List<String[]> subdirs = new ArrayList<>();
        for (String[] it : items) {
            if (it[2].startsWith("video/")) videos.add(it);
            else if ("application/vnd.google-apps.folder".equals(it[2])) subdirs.add(it);
        }
        for (String[] sub : subdirs) {
            try {
                String subHtml = httpGetString("https://drive.google.com/drive/folders/" + sub[0], 20000);
                for (String[] si : parseGdriveFolderHtml(subHtml)) {
                    if (si[2].startsWith("video/")) videos.add(si);
                }
            } catch (Exception ignored) {}
        }

        List<Models.MuhnFile> files = new ArrayList<>();
        for (int i = 0; i < videos.size(); i++) {
            String[] v = videos.get(i);
            Models.MuhnFile mf = new Models.MuhnFile();
            mf.id = v[0];
            mf.filename = v[1];
            mf.mime = v[2];
            mf.episodeNum = parseEpisodeNumber(v[1], i + 1);
            mf.downloadUrl = "https://drive.usercontent.google.com/download?id=" + v[0] + "&export=download&confirm=t";
            files.add(mf);
        }
        Collections.sort(files, new Comparator<Models.MuhnFile>() {
            @Override
            public int compare(Models.MuhnFile a, Models.MuhnFile b) {
                int c = Integer.compare(a.episodeNum, b.episodeNum);
                return c != 0 ? c : a.filename.compareTo(b.filename);
            }
        });
        db.saveMuhnFolderFiles(arcSlug, folderId, folderName, files);
        return files;
    }

    private static List<String[]> parseGdriveFolderHtml(String html) {
        List<String[]> results = new ArrayList<>();
        Pattern blockPat = Pattern.compile("AF_initDataCallback\\((\\{.*?\\})\\);", Pattern.DOTALL);
        Matcher bm = blockPat.matcher(html);
        List<String> candidates = new ArrayList<>();
        while (bm.find()) {
            String b = bm.group(1);
            if (b.contains("key: 'ds:3'") || b.contains("key:\"ds:3\"")) candidates.add(0, b);
            else if (b.contains("application/vnd.google-apps.folder") || b.contains("video/")) candidates.add(b);
        }
        JSONArray obj = null;
        for (String b : candidates) {
            int idx = b.indexOf("data:");
            if (idx == -1) continue;
            String raw = b.substring(idx + 5).trim();
            Matcher scM = Pattern.compile(",\\s*sideChannel\\s*:").matcher(raw);
            int sc = -1;
            while (scM.find()) sc = scM.start();
            if (sc != -1) raw = raw.substring(0, sc).trim();
            else if (raw.endsWith("}")) raw = raw.substring(0, raw.length() - 1).trim();
            try {
                obj = new JSONArray(raw);
                break;
            } catch (Exception ignored) {}
        }
        if (obj == null) return results;

        JSONArray rawItems = null;
        try {
            rawItems = obj.getJSONArray(27).getJSONArray(7).getJSONArray(0).getJSONArray(0);
        } catch (Exception ignored) {}

        List<JSONArray> found = new ArrayList<>();
        if (rawItems != null) {
            for (int i = 0; i < rawItems.length(); i++) {
                JSONArray arr = rawItems.optJSONArray(i);
                if (arr != null) found.add(arr);
            }
        } else {
            walkGdriveArrays(obj, found);
        }

        Set<String> seen = new HashSet<>();
        Pattern idPat = Pattern.compile("\\[\\[null,\"([A-Za-z0-9_-]{20,60})\"\\]\\]\\]");
        Pattern idPat2 = Pattern.compile("\\[\"([A-Za-z0-9_-]{25,60})\",\"(application/vnd\\.google-apps\\.folder|video/[^\"]+)\"\\]");
        for (JSONArray item : found) {
            if (item.length() < 5) continue;
            String mime = item.optString(4, "");
            if (!"application/vnd.google-apps.folder".equals(mime) && !mime.startsWith("video/")) continue;
            String ser = item.toString().replace("\\/", "/");
            Matcher m1 = idPat.matcher(ser);
            String id = null;
            if (m1.find()) id = m1.group(1);
            else {
                Matcher m2 = idPat2.matcher(ser);
                if (m2.find()) id = m2.group(1);
            }
            if (id == null || seen.contains(id)) continue;

            List<String> strs = new ArrayList<>();
            collectStrings(item, mime, id, strs);
            String name = "";
            if (mime.startsWith("video/")) {
                for (String s : strs) {
                    if (s.toLowerCase(Locale.US).matches(".*\\.(mp4|mkv|webm|mov)$")) {
                        name = s;
                        break;
                    }
                }
            }
            if (name.isEmpty()) {
                for (String s : strs) {
                    if (s.matches("^\\d+[_\\s-].*") || s.toLowerCase(Locale.US).contains("muhn")) {
                        name = s;
                        break;
                    }
                }
            }
            if (name.isEmpty()) {
                for (String s : strs) {
                    if (!s.equals("1") && !s.equals("0") && !s.equals("—") && !s.equals("Size not available")
                            && !s.matches("^(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\\s+\\d+.*")) {
                        name = s;
                        break;
                    }
                }
            }
            if (!name.isEmpty()) {
                seen.add(id);
                results.add(new String[]{id, name, mime});
            }
        }
        return results;
    }

    private static void walkGdriveArrays(Object node, List<JSONArray> out) {
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            if (a.length() >= 5) {
                String m = a.optString(4, "");
                if ("application/vnd.google-apps.folder".equals(m) || m.startsWith("video/")) {
                    out.add(a);
                    return;
                }
            }
            for (int i = 0; i < a.length(); i++) {
                Object child = a.opt(i);
                if (child != null) walkGdriveArrays(child, out);
            }
        }
    }

    private static void collectStrings(Object node, String mime, String id, List<String> out) {
        if (node instanceof String) {
            String s = (String) node;
            if (!s.isEmpty() && !s.equals(mime) && !s.equals(id) && !s.startsWith("http")
                    && !s.equals("Drive") && !s.equals("Shared folder") && !s.equals("Shared")
                    && !s.equals("Modified") && !s.equals("Video") && s.length() < 220) {
                out.add(s);
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                Object child = a.opt(i);
                if (child != null) collectStrings(child, mime, id, out);
            }
        }
    }

    // ---------- Unified Episode Builder ----------
    public static int pickBestResolution(Map<Integer, String> streams, int preferredRes) {
        if (streams == null || streams.isEmpty()) return 0;
        List<Integer> resList = new ArrayList<>(streams.keySet());
        Collections.sort(resList);
        if (streams.containsKey(preferredRes)) return preferredRes;
        int bestBelow = 0;
        for (int r : resList) {
            if (r <= preferredRes) bestBelow = r;
        }
        return bestBelow > 0 ? bestBelow : resList.get(0);
    }

    public static List<Models.Episode> buildArcEpisodes(
            Models.Arc arc,
            List<Models.MuhnFile> muhnFiles,
            String sourceMode,
            int preferredRes,
            boolean showSubFallback) {
        Map<Integer, Models.Part> opByNum = new HashMap<>();
        for (Models.Part p : arc.onePaceParts) opByNum.put(p.episodeNum, p);
        Map<Integer, Models.MuhnFile> muhnByNum = new HashMap<>();
        if (muhnFiles != null) {
            for (Models.MuhnFile f : muhnFiles) muhnByNum.put(f.episodeNum, f);
        }

        if ("muhn".equals(sourceMode)) {
            List<Models.Episode> out = new ArrayList<>();
            if (muhnFiles != null) {
                for (Models.MuhnFile f : muhnFiles) out.add(makeMuhnEp(arc, f, opByNum, muhnFiles.size()));
            }
            return out;
        }
        if ("onepace".equals(sourceMode)) {
            List<Models.Episode> out = new ArrayList<>();
            for (Models.Part p : arc.onePaceParts) {
                if (p.hasDub) out.add(makeOnePaceEp(arc, p, "dub", preferredRes));
                else if (p.hasSub) out.add(makeOnePaceEp(arc, p, "sub", preferredRes));
            }
            return out;
        }

        // Auto (Best Dub)
        int opDubCount = 0;
        for (Models.Part p : arc.onePaceParts) if (p.hasDub) opDubCount++;

        if (opDubCount == 0 && muhnFiles != null && !muhnFiles.isEmpty()) {
            List<Models.Episode> out = new ArrayList<>();
            for (Models.MuhnFile f : muhnFiles) out.add(makeMuhnEp(arc, f, opByNum, muhnFiles.size()));
            return out;
        }

        if (muhnFiles != null && !muhnFiles.isEmpty() && opDubCount < arc.onePaceParts.size()) {
            TreeSet<Integer> nums = new TreeSet<>();
            nums.addAll(opByNum.keySet());
            nums.addAll(muhnByNum.keySet());
            List<Models.Episode> out = new ArrayList<>();
            for (int n : nums) {
                Models.Part p = opByNum.get(n);
                Models.MuhnFile mf = muhnByNum.get(n);
                if (p != null && p.hasDub) out.add(makeOnePaceEp(arc, p, "dub", preferredRes));
                else if (mf != null) out.add(makeMuhnEp(arc, mf, opByNum, muhnFiles.size()));
                else if (p != null && p.hasSub && showSubFallback) out.add(makeOnePaceEp(arc, p, "sub", preferredRes));
            }
            return out;
        }

        List<Models.Episode> out = new ArrayList<>();
        for (Models.Part p : arc.onePaceParts) {
            if (p.hasDub) out.add(makeOnePaceEp(arc, p, "dub", preferredRes));
            else if (p.hasSub && showSubFallback) out.add(makeOnePaceEp(arc, p, "sub", preferredRes));
        }
        return out;
    }

    private static Models.Episode makeOnePaceEp(Models.Arc arc, Models.Part p, String audioKind, int preferredRes) {
        Models.Episode ep = new Models.Episode();
        Map<Integer, String> streams = "dub".equals(audioKind) ? p.dubStreams : p.subStreams;
        int res = pickBestResolution(streams, preferredRes);
        ep.episodeKey = String.format(Locale.US, "onepace:%s:%02d", arc.slug, p.episodeNum);
        ep.arcSlug = arc.slug;
        ep.arcTitle = arc.title;
        ep.episodeNum = p.episodeNum;
        ep.title = p.title;
        ep.description = p.description.isEmpty() ? arc.description : p.description;
        ep.chapters = p.chapters;
        ep.episodes = p.episodes;
        ep.durationLabel = p.durationLabel;
        ep.durationSec = p.durationSec;
        ep.stillUrl = p.stillUrl.isEmpty() ? arc.backdropUrl : p.stillUrl;
        ep.source = "onepace";
        ep.audioKind = audioKind;
        ep.isDub = "dub".equals(audioKind);
        ep.sourceLabel = ep.isDub ? (p.isCc ? "One Pace CC" : "One Pace Dub") : "One Pace Sub";
        ep.resolution = res;
        ep.streams = new HashMap<>(streams);
        List<Integer> avail = new ArrayList<>(streams.keySet());
        Collections.sort(avail);
        ep.availableResolutions = avail;
        ep.goHref = res > 0 ? streams.get(res) : "";
        return ep;
    }

    private static Models.Episode makeMuhnEp(Models.Arc arc, Models.MuhnFile f, Map<Integer, Models.Part> opByNum, int muhnCount) {
        Models.Episode ep = new Models.Episode();
        Models.Part matched = opByNum.get(f.episodeNum);
        boolean aligned = matched != null && !arc.onePaceParts.isEmpty() && muhnCount == arc.onePaceParts.size();
        ep.episodeKey = String.format(Locale.US, "muhn:%s:%02d", arc.slug, f.episodeNum);
        ep.arcSlug = arc.slug;
        ep.arcTitle = arc.title;
        ep.episodeNum = f.episodeNum;
        ep.title = aligned ? matched.title : String.format(Locale.US, "%s %02d", arc.title, f.episodeNum);
        ep.description = (aligned && !matched.description.isEmpty()) ? matched.description : arc.description;
        ep.chapters = aligned ? matched.chapters : "";
        ep.episodes = aligned ? matched.episodes : "";
        ep.durationLabel = aligned ? matched.durationLabel : "";
        ep.durationSec = aligned ? matched.durationSec : 0.0;
        ep.stillUrl = (aligned && !matched.stillUrl.isEmpty()) ? matched.stillUrl : arc.backdropUrl;
        ep.source = "muhn";
        ep.audioKind = "dub";
        ep.isDub = true;
        ep.sourceLabel = "Muhn Pace Dub";
        ep.resolution = 1080;
        ep.availableResolutions = new ArrayList<>(Arrays.asList(1080));
        ep.gdriveId = f.id;
        ep.directUrl = f.downloadUrl;
        ep.filename = f.filename;
        return ep;
    }

    // ---------- Stream resolution & /go/verify handling ----------
    public static Models.ResolvedLink resolveStreamSource(
            PaceDb db, Models.Episode ep, String apiKey, boolean forceRefresh) throws Exception {
        if ("muhn".equals(ep.source)) {
            Models.ResolvedLink rl = new Models.ResolvedLink();
            rl.provider = "gdrive";
            rl.fileId = ep.gdriveId;
            rl.fileUrl = !ep.directUrl.isEmpty()
                    ? ep.directUrl
                    : ("https://drive.usercontent.google.com/download?id=" + ep.gdriveId + "&export=download&confirm=t");
            rl.fileName = ep.filename.isEmpty() ? (ep.title + ".mp4") : ep.filename;
            return rl;
        }

        if (ep.goHref == null || ep.goHref.isEmpty()) {
            throw new Exception("No stream link is available for this episode.");
        }
        if (!forceRefresh) {
            Models.ResolvedLink cached = db.getResolvedLink(ep.goHref, 86400_000L);
            if (cached != null) {
                if ((cached.fileUrl.startsWith("http://") || cached.fileUrl.startsWith("https://"))
                        && !cached.fileUrl.contains("/go/verify")) {
                    cached.apiKey = apiKey;
                    return cached;
                }
                db.clearResolvedLink(ep.goHref);
            }
        }

        String goUrl = absUrl(ep.goHref);
        HttpURLConnection conn = (HttpURLConnection) new URL(goUrl).openConnection();
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setInstanceFollowRedirects(false);
        String location;
        int code;
        try {
            code = conn.getResponseCode();
            location = conn.getHeaderField("Location");
        } finally {
            conn.disconnect();
        }
        if (location == null || location.isEmpty()) {
            throw new Exception("One Pace did not return a video link (HTTP " + code + ").");
        }

        String absLoc = location.startsWith("http://") || location.startsWith("https://")
                ? location
                : absUrl(location);

        if (absLoc.contains("/go/verify")) {
            throw new Models.VerificationRequiredException(
                    "One Pace is asking for verification in your browser before releasing this episode link. "
                            + "Open it in your browser, complete the check yourself, then paste the resulting Pixeldrain link below.",
                    absLoc);
        }

        Matcher mPd = Pattern.compile("https?://([^/]+)/(?:u|api/file)/([A-Za-z0-9_-]+)").matcher(absLoc);
        if (!mPd.find() || !mPd.group(1).toLowerCase(Locale.US).contains("pixeldrain")) {
            if ((!absLoc.startsWith("http://") && !absLoc.startsWith("https://")) || absLoc.contains("onepace.net/go/")) {
                throw new Exception("Unexpected redirect from One Pace: " + absLoc);
            }
            db.saveResolvedLink(ep.goHref, "direct", "", absLoc, ep.title + ".mp4", 0);
            Models.ResolvedLink rl = new Models.ResolvedLink();
            rl.provider = "direct";
            rl.fileUrl = absLoc;
            rl.fileName = ep.title + ".mp4";
            return rl;
        }

        String host = mPd.group(1);
        String fileId = mPd.group(2);
        return savePixeldrainLink(db, ep.goHref, host, fileId, ep.title + ".mp4", apiKey);
    }

    public static Models.ResolvedLink saveManualPixeldrainLink(
            PaceDb db, Models.Episode ep, String pastedUrl, String apiKey) throws Exception {
        String raw = pastedUrl == null ? "" : pastedUrl.trim();
        Matcher mPd = Pattern.compile("https?://([^/]+)/(?:u|api/file)/([A-Za-z0-9_-]+)").matcher(raw);
        if (!mPd.find()) {
            throw new Exception("Paste a valid Pixeldrain URL (e.g. https://pixeldrain.net/u/XXXXXXXX).");
        }
        String host = mPd.group(1);
        if (!host.toLowerCase(Locale.US).contains("pixeldrain")) {
            throw new Exception("URL must be a pixeldrain.net or pixeldrain.com link.");
        }
        return savePixeldrainLink(db, ep.goHref, host, mPd.group(2), ep.title + ".mp4", apiKey);
    }

    private static Models.ResolvedLink savePixeldrainLink(
            PaceDb db, String goHref, String host, String fileId, String fallbackName, String apiKey) {
        String fileUrl = "https://" + host + "/api/file/" + fileId;
        String fileName = fallbackName;
        long fileSize = 0L;
        try {
            HttpURLConnection infoConn = (HttpURLConnection) new URL(fileUrl + "/info").openConnection();
            infoConn.setConnectTimeout(15000);
            infoConn.setReadTimeout(15000);
            infoConn.setRequestProperty("User-Agent", USER_AGENT);
            if (apiKey != null && !apiKey.isEmpty()) {
                String auth = Base64.encodeToString((":" + apiKey).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                infoConn.setRequestProperty("Authorization", "Basic " + auth);
            }
            if (infoConn.getResponseCode() == 200) {
                JSONObject info = new JSONObject(readAll(infoConn.getInputStream()));
                if (info.optBoolean("success", false)) {
                    String n = info.optString("name", "");
                    if (!n.isEmpty()) fileName = n;
                    fileSize = info.optLong("size", 0L);
                }
            }
            infoConn.disconnect();
        } catch (Exception ignored) {}

        if (goHref != null && !goHref.isEmpty()) {
            db.saveResolvedLink(goHref, "pixeldrain", fileId, fileUrl, fileName, fileSize);
        }
        Models.ResolvedLink rl = new Models.ResolvedLink();
        rl.provider = "pixeldrain";
        rl.fileId = fileId;
        rl.fileUrl = fileUrl;
        rl.fallbackUrl = "https://pixeldrain.com/api/file/" + fileId;
        rl.fileName = fileName;
        rl.fileSize = fileSize;
        rl.apiKey = apiKey == null ? "" : apiKey;
        return rl;
    }

    // ---------- Series progress (counts all episodes before furthest watched/in-progress) ----------
    public static Models.SeriesProgress computeSeriesProgress(
            List<Models.Arc> arcs,
            Map<String, Models.MuhnFolder> muhnFolders,
            Map<String, Models.Progress> progressMap,
            int preferredRes,
            boolean showSubFallback) {
        Models.SeriesProgress sp = new Models.SeriesProgress();
        List<String> keys = new ArrayList<>();
        List<String> slugs = new ArrayList<>();
        List<String> titles = new ArrayList<>();
        List<Integer> epNums = new ArrayList<>();
        List<Double> durs = new ArrayList<>();
        List<Models.Progress> progs = new ArrayList<>();
        Set<String> arcSet = new HashSet<>();

        for (Models.Arc arc : arcs) {
            if (arc.special) continue;
            Models.MuhnFolder mf = muhnFolders.get(arc.slug);
            List<Models.MuhnFile> mFiles = mf != null ? mf.files : Collections.<Models.MuhnFile>emptyList();
            List<Models.Episode> eps = buildArcEpisodes(arc, mFiles, "auto", preferredRes, showSubFallback);
            if (eps.isEmpty()) continue;
            arcSet.add(arc.slug);
            double arcDur = parseDurationSeconds(arc.durationLabel);
            double fallback = arcDur > 0 ? (arcDur / eps.size()) : 1500.0;
            for (Models.Episode ep : eps) {
                Models.Progress p = progressMap.get(ep.episodeKey);
                double d = (p != null && p.durationSec > 60.0) ? p.durationSec
                        : (ep.durationSec > 60.0 ? ep.durationSec : fallback);
                keys.add(ep.episodeKey);
                slugs.add(arc.slug);
                titles.add(arc.title);
                epNums.add(ep.episodeNum);
                durs.add(d);
                progs.add(p);
            }
        }

        sp.totalEpisodes = keys.size();
        sp.totalArcs = arcSet.size();
        if (sp.totalEpisodes == 0) return sp;

        double totalDur = 0.0;
        int frontier = -1;
        int earliest = -1;
        for (int i = 0; i < keys.size(); i++) {
            totalDur += durs.get(i);
            Models.Progress p = progs.get(i);
            if (p != null && (p.completed || p.positionSec >= 5.0)) {
                frontier = i;
                if (earliest == -1) earliest = i;
            }
        }
        sp.totalDurationLabel = "~" + Models.formatHoursMinutes(totalDur);
        if (frontier == -1) {
            sp.episodesLeft = sp.totalEpisodes;
            sp.arcsLeft = sp.totalArcs;
            sp.timeLeftLabel = "~" + Models.formatHoursMinutes(totalDur) + " left";
            sp.currentArcTitle = titles.get(0);
            sp.currentEpisodeNum = epNums.get(0);
            return sp;
        }

        Models.Progress fp = progs.get(frontier);
        boolean fDone = fp != null && fp.completed;
        sp.hasProgress = true;
        sp.completedEpisodes = frontier + (fDone ? 1 : 0);
        sp.episodesLeft = Math.max(0, sp.totalEpisodes - sp.completedEpisodes);
        sp.currentArcTitle = titles.get(frontier);
        sp.currentEpisodeNum = epNums.get(frontier);

        double watched = 0.0;
        for (int i = 0; i < frontier; i++) watched += durs.get(i);
        if (fDone) watched += durs.get(frontier);
        else watched += Math.min(durs.get(frontier), Math.max(0.0, fp.positionSec));

        double rem = Math.max(0.0, totalDur - watched);
        sp.progressFraction = totalDur > 0 ? Math.min(1.0, watched / totalDur) : 0.0;
        sp.percentComplete = Math.round(sp.progressFraction * 1000.0) / 10.0;
        sp.timeWatchedLabel = "~" + Models.formatHoursMinutes(watched);
        sp.timeLeftLabel = rem >= 60.0 ? ("~" + Models.formatHoursMinutes(rem) + " left") : "Caught up!";

        int prior = Math.max(0, earliest);
        for (int i = earliest; i < frontier; i++) {
            Models.Progress p = progs.get(i);
            if (p == null || !p.completed) prior++;
        }
        sp.priorAssumedCount = prior;

        Map<String, int[]> arcCounts = new LinkedHashMap<>();
        for (int i = 0; i < keys.size(); i++) {
            String s = slugs.get(i);
            int[] pair = arcCounts.get(s);
            if (pair == null) { pair = new int[]{0, 0}; arcCounts.put(s, pair); }
            if (i < sp.completedEpisodes) pair[0]++;
            pair[1]++;
        }
        int arcsDone = 0;
        for (int[] pair : arcCounts.values()) {
            if (pair[1] > 0 && pair[0] >= pair[1]) arcsDone++;
        }
        sp.arcsCompleted = arcsDone;
        sp.arcsLeft = Math.max(0, arcCounts.size() - arcsDone);
        sp.isCaughtUp = sp.episodesLeft == 0;
        return sp;
    }
}
