package io.github.paceflix;

import android.content.Context;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class SubtitleEngine {
    private static final String TREE_URL =
            "https://api.github.com/repos/one-pace/one-pace-public-subtitles/git/trees/main?recursive=1";
    private static final String RAW_BASE =
            "https://raw.githubusercontent.com/one-pace/one-pace-public-subtitles/main/";

    private static final Map<String, String> ARC_MAP = new HashMap<>();
    static {
        ARC_MAP.put("romancedawn", "romance-dawn");
        ARC_MAP.put("orangetown", "orange-town");
        ARC_MAP.put("syrupvillage", "syrup-village");
        ARC_MAP.put("gaimon", "gaimon");
        ARC_MAP.put("baratie", "baratie");
        ARC_MAP.put("arlongpark", "arlong-park");
        ARC_MAP.put("theadventuresofbuggyscrew", "the-adventures-of-buggys-crew");
        ARC_MAP.put("loguetown", "loguetown");
        ARC_MAP.put("reversemountain", "reverse-mountain");
        ARC_MAP.put("whiskypeak", "whisky-peak");
        ARC_MAP.put("whiskeypeak", "whisky-peak");
        ARC_MAP.put("thetrialsofkobymeppo", "the-trials-of-koby-meppo");
        ARC_MAP.put("littlegarden", "little-garden");
        ARC_MAP.put("drumisland", "drum-island");
        ARC_MAP.put("alabasta", "alabasta");
        ARC_MAP.put("arabasta", "alabasta");
        ARC_MAP.put("jaya", "jaya");
        ARC_MAP.put("skypiea", "skypiea");
        ARC_MAP.put("longringlongland", "long-ring-long-land");
        ARC_MAP.put("davybackfight", "long-ring-long-land");
        ARC_MAP.put("waterseven", "water-seven");
        ARC_MAP.put("enieslobby", "enies-lobby");
        ARC_MAP.put("postenieslobby", "post-enies-lobby");
        ARC_MAP.put("thrillerbark", "thriller-bark");
        ARC_MAP.put("sabaodyarchipelago", "sabaody-archipelago");
        ARC_MAP.put("amazonlily", "amazon-lily");
        ARC_MAP.put("impeldown", "impel-down");
        ARC_MAP.put("ifyoucouldgoanywheretheadventuresofthestrawhats",
                "if-you-could-go-anywhere-the-adventures-of-the-straw-hats");
        ARC_MAP.put("marineford", "marineford");
        ARC_MAP.put("postwar", "post-war");
        ARC_MAP.put("returntosabaody", "return-to-sabaody");
        ARC_MAP.put("fishmanisland", "fishman-island");
        ARC_MAP.put("punkhazard", "punk-hazard");
        ARC_MAP.put("dressrosa", "dressrosa");
        ARC_MAP.put("zou", "zou");
        ARC_MAP.put("wholecakeisland", "whole-cake-island");
        ARC_MAP.put("reverie", "reverie");
        ARC_MAP.put("wano", "wano");
        ARC_MAP.put("egghead", "egghead");
        ARC_MAP.put("onepiecefanletter", "one-piece-fan-letter");
    }

    private static final Pattern NON_EN = Pattern.compile(
            "(?:^|[\\s._\\[(-])(arabic|deutsch|german|italian|french|spanish|portuguese|polish|russian|"
                    + "turkish|finnish|hebrew|czech|japanese|chinese|catalan|indonesian|vietnamese|thai|"
                    + "dutch|swedish|greek|romanian|hungarian|korean|ukrainian|persian|hindi|malay|tagalog|"
                    + "pt-br|ptbr|es-419|zh-hans|zh-hant|ar|de|fr|it|es|pt|pl|ru|tr|fi|he|cs|cz|ja|zh)"
                    + "(?=$|[\\s._\\])-])", Pattern.CASE_INSENSITIVE);
    private static final Pattern SKIP_STYLE = Pattern.compile(
            "\\b(warning|karaoke|credit|credits|ed\\s*kara|op\\s*kara|sign\\s*fx)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern TOP_STYLE = Pattern.compile(
            "\\b(narrator|note|lyrics|top|title)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ITALIC_STYLE = Pattern.compile(
            "\\b(flashback|thought|thoughts|narrator|note|internal)\\b", Pattern.CASE_INSENSITIVE);

    private SubtitleEngine() {}

    public static File getSubCacheDir(Context ctx) {
        File dir = new File(ctx.getCacheDir(), "subtitles");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static void refreshIndexIfNeeded(PaceDb db, boolean force) throws Exception {
        if (!force) {
            String cached = db.getCache("subtitle_index_json", 86400_000L);
            if (cached != null && cached.length() > 10) return;
        }
        String raw = CatalogClient.httpGetString(TREE_URL, 25000);
        JSONObject root = new JSONObject(raw);
        JSONArray tree = root.optJSONArray("tree");
        if (tree == null) return;

        Map<String, Map<String, String>> idx = new HashMap<>();
        Map<String, Integer> scores = new HashMap<>();

        for (int i = 0; i < tree.length(); i++) {
            JSONObject item = tree.optJSONObject(i);
            if (item == null || !"blob".equals(item.optString("type"))) continue;
            String path = item.optString("path", "");
            if (!path.endsWith(".ass") && !path.endsWith(".srt")) continue;
            String low = path.toLowerCase(Locale.US);
            int slash = path.lastIndexOf('/');
            String name = slash >= 0 ? path.substring(slash + 1) : path;

            if (path.startsWith("main/Release/Final Subs/")) {
                if (NON_EN.matcher(name).find()) continue;
                Matcher m = Pattern.compile("\\]\\s*([A-Za-z0-9\\s'-]+?)\\s+(\\d{1,3})\\b").matcher(name);
                if (!m.find()) continue;
                String slug = arcSlugFromName(m.group(1));
                if (slug == null) continue;
                int epNum = Integer.parseInt(m.group(2));
                int score = 0;
                if (low.contains("1080p")) score += 30;
                else if (low.contains("720p")) score += 20;
                else if (low.contains("480p")) score += 10;
                if (low.contains("extended")) score -= 25;
                putIndexed(idx, scores, String.format(Locale.US, "%s:%02d", slug, epNum), "en_sub", path, score);
                continue;
            }

            String[] parts = path.split("/");
            if (parts.length < 4 || !"main".equals(parts[0]) || "Other".equals(parts[1]) || "Release".equals(parts[1])) {
                continue;
            }
            if (low.contains("alternate")) continue;
            String slug;
            int epNum;
            if (parts[1].startsWith("00 ")) {
                slug = arcSlugFromName(name.replace("en cc.ass", "").replace("en dub.ass", "").replace("en.ass", ""));
                epNum = 1;
            } else {
                slug = arcSlugFromName(parts[1]);
                Matcher me = Pattern.compile("^(\\d+)").matcher(parts[2]);
                if (!me.find()) continue;
                epNum = Integer.parseInt(me.group(1));
            }
            if (slug == null) continue;
            String key = String.format(Locale.US, "%s:%02d", slug, epNum);
            if (low.matches(".*\\ben[\\s._-]+cc\\.(ass|srt)$")) putIndexed(idx, scores, key, "en_cc", path, 10);
            else if (low.matches(".*\\ben[\\s._-]+dub\\.(ass|srt)$")) putIndexed(idx, scores, key, "en_dub_signs", path, 10);
            else if (low.matches(".*\\ben\\.(ass|srt)$")) putIndexed(idx, scores, key, "en_sub", path, 5);
        }

        JSONObject out = new JSONObject();
        for (Map.Entry<String, Map<String, String>> e : idx.entrySet()) {
            JSONObject b = new JSONObject();
            for (Map.Entry<String, String> t : e.getValue().entrySet()) {
                b.put(t.getKey(), t.getValue());
            }
            out.put(e.getKey(), b);
        }
        db.setCache("subtitle_index_json", out.toString());
    }

    private static void putIndexed(Map<String, Map<String, String>> idx, Map<String, Integer> scores,
                                   String key, String kind, String path, int score) {
        Map<String, String> b = idx.get(key);
        if (b == null) { b = new HashMap<>(); idx.put(key, b); }
        String sk = key + ":" + kind;
        Integer cur = scores.get(sk);
        if (!b.containsKey(kind) || cur == null || score > cur) {
            b.put(kind, path);
            scores.put(sk, score);
        }
    }

    private static String arcSlugFromName(String raw) {
        String cleaned = raw.trim().replaceAll("^\\s*\\d+[\\s._-]+", "");
        String key = cleaned.toLowerCase(Locale.US).replaceAll("[^a-z0-9]", "");
        String exact = ARC_MAP.get(key);
        if (exact != null) return exact;
        for (Map.Entry<String, String> e : ARC_MAP.entrySet()) {
            if (e.getKey().length() >= 6 && key.contains(e.getKey())) return e.getValue();
        }
        return null;
    }

    public static List<Models.SubtitleTrack> availableTracks(PaceDb db, String arcSlug, int epNum, String source) {
        List<Models.SubtitleTrack> out = new ArrayList<>();
        String raw = db.getCache("subtitle_index_json", 0);
        if (raw == null || raw.isEmpty()) return out;
        try {
            JSONObject root = new JSONObject(raw);
            String key = String.format(Locale.US, "%s:%02d", arcSlug, epNum);
            JSONObject b = root.optJSONObject(key);
            if (b == null) return out;
            if ("onepace".equals(source)) {
                if (b.has("en_cc")) out.add(new Models.SubtitleTrack("en_cc", "English CC (Dub)", "en_cc", b.optString("en_cc")));
                if (b.has("en_sub")) out.add(new Models.SubtitleTrack("en_sub", "English (JP Sub)", "en_sub", b.optString("en_sub")));
                if (b.has("en_dub_signs")) out.add(new Models.SubtitleTrack("en_dub_signs", "English Dub (Signs & Songs)", "en_dub_signs", b.optString("en_dub_signs")));
            } else {
                if (b.has("en_cc")) out.add(new Models.SubtitleTrack("en_cc", "English CC (One Pace timing)", "en_cc", b.optString("en_cc")));
                if (b.has("en_sub")) out.add(new Models.SubtitleTrack("en_sub", "English (One Pace timing)", "en_sub", b.optString("en_sub")));
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static List<Models.SubtitleCue> fetchAndParse(Context ctx, String repoPath) throws Exception {
        String hash = sha1(repoPath);
        String ext = repoPath.toLowerCase(Locale.US).endsWith(".srt") ? ".srt" : ".ass";
        File dest = new File(getSubCacheDir(ctx), hash + ext);
        if (!dest.exists() || dest.length() == 0) {
            StringBuilder urlSb = new StringBuilder(RAW_BASE);
            String[] segs = repoPath.split("/");
            for (int i = 0; i < segs.length; i++) {
                if (i > 0) urlSb.append('/');
                urlSb.append(URLEncoder.encode(segs[i], "UTF-8").replace("+", "%20"));
            }
            byte[] data = null;
            Exception lastErr = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                HttpURLConnection conn = null;
                try {
                    conn = (HttpURLConnection) new URL(urlSb.toString()).openConnection();
                    conn.setConnectTimeout(20000);
                    conn.setReadTimeout(20000);
                    conn.setRequestProperty("User-Agent", CatalogClient.USER_AGENT);
                    int code = conn.getResponseCode();
                    if (code != 200) throw new Exception("HTTP " + code);
                    String ct = conn.getContentType();
                    if (ct != null && ct.toLowerCase(Locale.US).contains("text/html")) {
                        throw new Exception("Received HTML instead of subtitle file");
                    }
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int n;
                    InputStream in = conn.getInputStream();
                    while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
                    data = bos.toByteArray();
                    if (data.length > 0) break;
                } catch (Exception e) {
                    lastErr = e;
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
            if (data == null || data.length == 0) {
                throw new Exception("Subtitle download failed: " + (lastErr != null ? lastErr.getMessage() : "empty"));
            }
            File tmp = new File(dest.getParentFile(), dest.getName() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(data);
            }
            tmp.renameTo(dest);
        }
        return parseFile(dest);
    }

    public static List<Models.SubtitleCue> parseFile(File file) throws Exception {
        byte[] bytes = new byte[(int) Math.min(file.length(), 8 * 1024 * 1024)];
        try (FileInputStream fis = new FileInputStream(file)) {
            int off = 0, n;
            while (off < bytes.length && (n = fis.read(bytes, off, bytes.length - off)) != -1) off += n;
        }
        String content = new String(bytes, StandardCharsets.UTF_8);
        if (content.startsWith("\uFEFF")) content = content.substring(1);
        return parseContent(content, file.getName());
    }

    public static List<Models.SubtitleCue> parseStream(InputStream in, String nameHint) throws Exception {
        String content = CatalogClient.readAll(in);
        if (content.startsWith("\uFEFF")) content = content.substring(1);
        return parseContent(content, nameHint);
    }

    public static List<Models.SubtitleCue> parseContent(String content, String nameHint) {
        String low = nameHint == null ? "" : nameHint.toLowerCase(Locale.US);
        if (low.endsWith(".ass") || low.endsWith(".ssa") || content.contains("[Events]")) {
            return parseAss(content);
        }
        return parseSrtOrVtt(content);
    }

    private static double parseTime(String ts) {
        Matcher m = Pattern.compile("^(\\d+):(\\d{1,2}):(\\d{1,2})[.,](\\d{1,3})$").matcher(ts.trim());
        if (!m.find()) return 0.0;
        int h = Integer.parseInt(m.group(1));
        int mn = Integer.parseInt(m.group(2));
        int s = Integer.parseInt(m.group(3));
        String f = m.group(4);
        int ms = f.length() == 2 ? Integer.parseInt(f) * 10
                : (f.length() == 1 ? Integer.parseInt(f) * 100 : Integer.parseInt(f.substring(0, 3)));
        return h * 3600.0 + mn * 60.0 + s + ms / 1000.0;
    }

    private static String stripTransforms(String inner) {
        StringBuilder sb = new StringBuilder();
        int i = 0, n = inner.length();
        while (i < n) {
            if (inner.charAt(i) == '\\' && i + 2 < n && inner.charAt(i + 1) == 't' && inner.charAt(i + 2) == '(') {
                int depth = 1, j = i + 3;
                while (j < n && depth > 0) {
                    char ch = inner.charAt(j);
                    if (ch == '(') depth++;
                    else if (ch == ')') depth--;
                    j++;
                }
                i = j;
                continue;
            }
            sb.append(inner.charAt(i));
            i++;
        }
        return sb.toString();
    }

    public static List<Models.SubtitleCue> parseAss(String content) {
        Map<String, Boolean> styleItalic = new HashMap<>();
        Map<String, Boolean> styleTop = new HashMap<>();
        String section = "";
        List<String> fmt = new ArrayList<>();
        List<Models.SubtitleCue> cues = new ArrayList<>();

        String[] lines = content.split("\\r?\\n");
        for (String line : lines) {
            String s = line.trim();
            if (s.isEmpty() || s.startsWith(";")) continue;
            if (s.startsWith("[") && s.endsWith("]")) {
                section = s.substring(1, s.length() - 1).trim().toLowerCase(Locale.US);
                fmt.clear();
                continue;
            }
            if (s.startsWith("Format:")) {
                fmt.clear();
                for (String col : s.substring(7).split(",")) fmt.add(col.trim().toLowerCase(Locale.US));
                continue;
            }
            if ((section.equals("v4+ styles") || section.equals("v4 styles")) && s.startsWith("Style:")) {
                String[] vals = s.substring(6).split(",");
                int nameIdx = fmt.indexOf("name");
                if (nameIdx < 0 || nameIdx >= vals.length) continue;
                String sname = vals[nameIdx].trim();
                int itIdx = fmt.indexOf("italic");
                int alIdx = fmt.indexOf("alignment");
                boolean itFlag = false;
                int align = 2;
                if (itIdx >= 0 && itIdx < vals.length) {
                    try { itFlag = Integer.parseInt(vals[itIdx].trim()) != 0; } catch (Exception ignored) {}
                }
                if (alIdx >= 0 && alIdx < vals.length) {
                    try { align = Integer.parseInt(vals[alIdx].trim()); } catch (Exception ignored) {}
                }
                styleItalic.put(sname, itFlag || ITALIC_STYLE.matcher(sname).find());
                styleTop.put(sname, (align >= 7 && align <= 9) || TOP_STYLE.matcher(sname).find());
                continue;
            }
            if (section.equals("events") && s.startsWith("Dialogue:")) {
                int cols = fmt.isEmpty() ? 10 : fmt.size();
                String[] vals = s.substring(9).split(",", cols);
                if (vals.length < 10) continue;
                int startIdx = fmt.isEmpty() ? 1 : fmt.indexOf("start");
                int endIdx = fmt.isEmpty() ? 2 : fmt.indexOf("end");
                int styleIdx = fmt.isEmpty() ? 3 : fmt.indexOf("style");
                int effIdx = fmt.isEmpty() ? 8 : fmt.indexOf("effect");
                int txtIdx = fmt.isEmpty() ? 9 : fmt.indexOf("text");
                if (startIdx < 0 || endIdx < 0 || styleIdx < 0 || effIdx < 0 || txtIdx < 0) continue;

                String style = vals[styleIdx].trim();
                String eff = vals[effIdx].trim();
                if ("fx".equalsIgnoreCase(eff)) continue;
                if (SKIP_STYLE.matcher(style).find()) continue;
                if (style.toLowerCase(Locale.US).contains("furigana")) continue;

                double start = parseTime(vals[startIdx]);
                double end = parseTime(vals[endIdx]);
                if (end <= start + 0.05) continue;

                boolean defIt = Boolean.TRUE.equals(styleItalic.get(style)) || ITALIC_STYLE.matcher(style).find();
                boolean defTop = Boolean.TRUE.equals(styleTop.get(style)) || TOP_STYLE.matcher(style).find();
                String rawText = vals[txtIdx];
                String[] cleaned = cleanAssText(rawText, defIt);
                if (cleaned == null) continue;
                boolean isTop = defTop || "1".equals(cleaned[1]);
                cues.add(new Models.SubtitleCue(start, end, cleaned[0], isTop));
            }
        }
        return dedupeAndSort(cues);
    }

    private static String[] cleanAssText(String raw, boolean defaultItalic) {
        if (raw == null || raw.isEmpty()) return null;
        if (raw.contains("\\clip(0,0,0,0)")) return null;
        if (Pattern.compile("^\\s*\\{[^}]*\\\\p[1-9][^}]*\\}").matcher(raw).find()) return null;

        boolean isTop = Pattern.compile("\\\\an[789]\\b").matcher(raw).find();
        boolean italic = defaultItalic;
        boolean bold = false;
        boolean hidden = false;
        StringBuilder out = new StringBuilder();

        Matcher m = Pattern.compile("\\{[^}]*\\}").matcher(raw);
        int last = 0;
        while (m.find()) {
            if (m.start() > last && !hidden) {
                appendStyled(out, raw.substring(last, m.start()), italic, bold);
            }
            String inner = m.group().substring(1, m.group().length() - 1);
            boolean hasFadeIn = Pattern.compile("\\\\t\\([^)]*\\\\(?:alpha|1a)&?H0[0-9A-Fa-f]&?").matcher(inner).find();
            String stat = stripTransforms(inner);
            if (Pattern.compile("\\\\r(?:$|[^a-zA-Z])").matcher(stat).find()) {
                italic = defaultItalic;
                bold = false;
                hidden = false;
            }
            Matcher am = Pattern.compile("\\\\(?:alpha|1a)&?H([0-9A-Fa-f]{2})&?").matcher(stat);
            while (am.find()) {
                int alpha = Integer.parseInt(am.group(1), 16);
                if (alpha >= 0xF0 && !hasFadeIn) hidden = true;
                else if (alpha < 0xF0) hidden = false;
            }
            if (Pattern.compile("\\\\i1\\b").matcher(stat).find()) italic = true;
            else if (Pattern.compile("\\\\i0\\b").matcher(stat).find()) italic = false;
            if (Pattern.compile("\\\\b1\\b|\\\\b[6-9]\\d\\d\\b").matcher(stat).find()) bold = true;
            else if (Pattern.compile("\\\\b0\\b|\\\\b[1-5]\\d\\d\\b").matcher(stat).find()) bold = false;
            last = m.end();
        }
        if (last < raw.length() && !hidden) {
            appendStyled(out, raw.substring(last), italic, bold);
        }

        String res = out.toString().replaceAll("^(?:<br/>\\s*)+|(?:<br/>\\s*)+$", "").trim();
        String plain = res.replaceAll("<[^>]+>", "").trim();
        if (plain.isEmpty()) return null;
        return new String[]{res, isTop ? "1" : "0"};
    }

    private static void appendStyled(StringBuilder out, String chunk, boolean italic, boolean bold) {
        String s = chunk.replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ");
        String esc = TextUtils.htmlEncode(s).replace("\n", "<br/>");
        if (bold) esc = "<b>" + esc + "</b>";
        if (italic) esc = "<i>" + esc + "</i>";
        out.append(esc);
    }

    public static List<Models.SubtitleCue> parseSrtOrVtt(String content) {
        String norm = content.replace("\r\n", "\n").replace("\r", "\n");
        norm = norm.replaceFirst("^WEBVTT[^\\n]*\\n+", "");
        String[] blocks = norm.trim().split("\\n{2,}");
        List<Models.SubtitleCue> cues = new ArrayList<>();
        Pattern tsPat = Pattern.compile("(\\d{1,2}:)?(\\d{1,2}:\\d{2}[.,]\\d{1,3})\\s*-->\\s*(\\d{1,2}:)?(\\d{1,2}:\\d{2}[.,]\\d{1,3})");

        for (String block : blocks) {
            String[] lines = block.split("\\n");
            int tsIdx = -1;
            Matcher m = null;
            for (int i = 0; i < Math.min(3, lines.length); i++) {
                Matcher cand = tsPat.matcher(lines[i]);
                if (cand.find()) { tsIdx = i; m = cand; break; }
            }
            if (tsIdx < 0 || m == null) continue;
            double start = parseTime((m.group(1) != null ? m.group(1) : "0:") + m.group(2));
            double end = parseTime((m.group(3) != null ? m.group(3) : "0:") + m.group(4));
            if (end <= start + 0.05) continue;

            StringBuilder body = new StringBuilder();
            for (int i = tsIdx + 1; i < lines.length; i++) {
                String ln = lines[i].trim();
                if (!ln.isEmpty()) {
                    if (body.length() > 0) body.append('\n');
                    body.append(ln);
                }
            }
            String joined = body.toString();
            if (joined.isEmpty()) continue;
            boolean isTop = joined.contains("{\\an7}") || joined.contains("{\\an8}") || joined.contains("{\\an9}");
            joined = joined.replaceAll("\\{[^}]*\\}", "");
            joined = TextUtils.htmlEncode(joined)
                    .replace("&lt;i&gt;", "<i>").replace("&lt;/i&gt;", "</i>")
                    .replace("&lt;b&gt;", "<b>").replace("&lt;/b&gt;", "</b>")
                    .replace("&lt;u&gt;", "<u>").replace("&lt;/u&gt;", "</u>")
                    .replace("\n", "<br/>");
            cues.add(new Models.SubtitleCue(start, end, joined, isTop));
        }
        return dedupeAndSort(cues);
    }

    private static List<Models.SubtitleCue> dedupeAndSort(List<Models.SubtitleCue> cues) {
        Collections.sort(cues, new Comparator<Models.SubtitleCue>() {
            @Override
            public int compare(Models.SubtitleCue a, Models.SubtitleCue b) {
                int c = Double.compare(a.start, b.start);
                if (c != 0) return c;
                c = Double.compare(a.end, b.end);
                return c != 0 ? c : Boolean.compare(a.top, b.top);
            }
        });
        List<Models.SubtitleCue> out = new ArrayList<>(cues.size());
        Set<String> seen = new HashSet<>();
        for (Models.SubtitleCue c : cues) {
            String k = Math.round(c.start * 10) + ":" + Math.round(c.end * 10) + ":" + c.top + ":" + c.htmlText;
            if (seen.add(k)) out.add(c);
        }
        return out;
    }

    private static String sha1(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] dig = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : dig) sb.append(String.format(Locale.US, "%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(s.hashCode());
        }
    }
}
