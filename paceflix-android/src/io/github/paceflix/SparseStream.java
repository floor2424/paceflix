package io.github.paceflix;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class SparseStream {
    public static final int CHUNK_SIZE = 1024 * 1024; // 1 MiB

    public final String episodeKey;
    public final String title;
    public final String source;
    public final String provider;
    public volatile String url;
    public final String fallbackUrl;
    public final String apiKey;
    public final String remoteFilename;
    public String mimeType = "video/mp4";

    public final File cacheDir;
    public final File partFile;
    public final File finalFile;
    public final File stateFile;

    private final Object lock = new Object();
    private RandomAccessFile raf;
    private final List<int[]> intervals = new ArrayList<>();
    private final Set<Integer> inFlight = new HashSet<>();
    private final Deque<Integer> priorityQueue = new ArrayDeque<>();
    private final List<Thread> workers = new ArrayList<>();
    private final Deque<long[]> speedWindow = new ArrayDeque<>(); // [timeMs, bytes]

    public volatile long totalSize = 0L;
    public volatile int numChunks = 0;
    public volatile boolean moovReady = false;
    public volatile boolean complete = false;
    public volatile boolean cancelled = false;
    public volatile boolean closed = false;
    public volatile String lastError = "";
    public volatile int cursorChunk = 0;
    public volatile double speedBps = 0.0;
    private int dirtyChunks = 0;
    private int maxWorkers = 2;

    public SparseStream(Context ctx, Models.Episode ep, Models.ResolvedLink info, int workers) {
        this.episodeKey = ep.episodeKey;
        this.title = ep.title;
        this.source = ep.source;
        this.provider = info.provider;
        this.url = info.fileUrl;
        this.fallbackUrl = info.fallbackUrl == null ? "" : info.fallbackUrl;
        this.apiKey = info.apiKey == null ? "" : info.apiKey;
        this.remoteFilename = info.fileName == null || info.fileName.isEmpty() ? (ep.title + ".mp4") : info.fileName;
        this.totalSize = info.fileSize;
        this.maxWorkers = Math.max(1, Math.min(3, workers));

        String lower = remoteFilename.toLowerCase(Locale.US);
        String ext = ".mp4";
        if (lower.endsWith(".mkv")) { ext = ".mkv"; mimeType = "video/x-matroska"; }
        else if (lower.endsWith(".webm")) { ext = ".webm"; mimeType = "video/webm"; }

        this.cacheDir = getEpisodesCacheDir(ctx);
        String stem = safeStem(episodeKey);
        this.partFile = new File(cacheDir, stem + ext + ".part");
        this.finalFile = new File(cacheDir, stem + ext);
        this.stateFile = new File(cacheDir, stem + ".chunks.json");
        loadExistingState();
    }

    public static File getEpisodesCacheDir(Context ctx) {
        File dir = new File(ctx.getCacheDir(), "episodes");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static String safeStem(String key) {
        String clean = key.replaceAll("[^a-zA-Z0-9._-]+", "_");
        if (clean.length() > 48) clean = clean.substring(0, 48);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] dig = md.digest(key.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 4; i++) sb.append(String.format(Locale.US, "%02x", dig[i]));
            return clean + "_" + sb;
        } catch (Exception e) {
            return clean + "_" + Math.abs(key.hashCode());
        }
    }

    private void loadExistingState() {
        if (!stateFile.exists()) return;
        File target = finalFile.exists() ? finalFile : partFile;
        if (!target.exists()) return;
        try {
            byte[] b = new byte[(int) Math.min(stateFile.length(), 1024 * 1024)];
            try (FileInputStream fis = new FileInputStream(stateFile)) {
                int r = fis.read(b);
                if (r <= 0) return;
                JSONObject o = new JSONObject(new String(b, 0, r, StandardCharsets.UTF_8));
                long savedTotal = o.optLong("total_size", 0L);
                int savedChunk = o.optInt("chunk_size", CHUNK_SIZE);
                if (savedTotal <= 0 || savedChunk != CHUNK_SIZE) return;
                if (finalFile.exists() && finalFile.length() != savedTotal) return;
                this.totalSize = savedTotal;
                this.numChunks = (int) ((totalSize + CHUNK_SIZE - 1) / CHUNK_SIZE);
                JSONArray arr = o.optJSONArray("downloaded");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONArray pair = arr.getJSONArray(i);
                        intervals.add(new int[]{pair.getInt(0), pair.getInt(1)});
                    }
                    mergeIntervalsLocked();
                }
                this.moovReady = o.optBoolean("moov_ready", false);
                this.complete = o.optBoolean("complete", false) && allChunksPresentLocked();
            }
        } catch (Exception ignored) {}
    }

    private void saveStateLocked(boolean force) {
        if (!force && dirtyChunks < 2) return;
        dirtyChunks = 0;
        try {
            JSONObject o = new JSONObject();
            o.put("episode_key", episodeKey);
            o.put("title", title);
            o.put("source", source);
            o.put("total_size", totalSize);
            o.put("chunk_size", CHUNK_SIZE);
            o.put("moov_ready", moovReady);
            o.put("complete", complete);
            o.put("updated_at", System.currentTimeMillis());
            JSONArray arr = new JSONArray();
            for (int[] pair : intervals) {
                JSONArray p = new JSONArray();
                p.put(pair[0]);
                p.put(pair[1]);
                arr.put(p);
            }
            o.put("downloaded", arr);
            File tmp = new File(stateFile.getParentFile(), stateFile.getName() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(o.toString().getBytes(StandardCharsets.UTF_8));
            }
            tmp.renameTo(stateFile);
        } catch (Exception ignored) {}
    }

    private void mergeIntervalsLocked() {
        if (intervals.size() <= 1) return;
        Collections.sort(intervals, new Comparator<int[]>() {
            @Override
            public int compare(int[] a, int[] b) {
                return Integer.compare(a[0], b[0]);
            }
        });
        List<int[]> merged = new ArrayList<>();
        int[] cur = new int[]{intervals.get(0)[0], intervals.get(0)[1]};
        for (int i = 1; i < intervals.size(); i++) {
            int[] nxt = intervals.get(i);
            if (nxt[0] <= cur[1] + 1) {
                if (nxt[1] > cur[1]) cur[1] = nxt[1];
            } else {
                merged.add(cur);
                cur = new int[]{nxt[0], nxt[1]};
            }
        }
        merged.add(cur);
        intervals.clear();
        intervals.addAll(merged);
    }

    private boolean containsLocked(int idx) {
        for (int[] p : intervals) {
            if (idx >= p[0] && idx <= p[1]) return true;
            if (p[0] > idx) return false;
        }
        return false;
    }

    private boolean allChunksPresentLocked() {
        return numChunks > 0 && intervals.size() == 1
                && intervals.get(0)[0] == 0 && intervals.get(0)[1] == numChunks - 1;
    }

    private RandomAccessFile openRafLocked() throws Exception {
        if (raf != null) return raf;
        File target = finalFile.exists() ? finalFile : partFile;
        RandomAccessFile r = new RandomAccessFile(target, "rw");
        if (totalSize > 0 && target.equals(partFile) && r.length() != totalSize) {
            r.setLength(totalSize);
        }
        raf = r;
        return raf;
    }

    private void closeRafLocked() {
        if (raf != null) {
            try { raf.close(); } catch (Exception ignored) {}
            raf = null;
        }
    }

    private void recordBytesLocked(int count) {
        long now = System.currentTimeMillis();
        speedWindow.addLast(new long[]{now, count});
        long cutoff = now - 3000L;
        while (!speedWindow.isEmpty() && speedWindow.peekFirst()[0] < cutoff) {
            speedWindow.pollFirst();
        }
        long total = 0L;
        for (long[] e : speedWindow) total += e[1];
        double spanSec = speedWindow.isEmpty() ? 1.0 : Math.max(0.5, (now - speedWindow.peekFirst()[0]) / 1000.0);
        speedBps = total / spanSec;
    }

    private static final class FetchResult {
        byte[] data;
        long totalSize;
        String contentType;
    }

    private FetchResult fetchRange(long start, long end) throws Exception {
        List<String> urls = new ArrayList<>();
        urls.add(url);
        if (!fallbackUrl.isEmpty() && !fallbackUrl.equals(url)) urls.add(fallbackUrl);

        Exception lastExc = null;
        for (String attemptUrl : urls) {
            for (int retry = 0; retry < 2; retry++) {
                if (cancelled || closed) throw new Exception("Cancelled");
                HttpURLConnection conn = null;
                try {
                    String currentUrl = attemptUrl;
                    int code = 0;
                    for (int hop = 0; hop < 6; hop++) {
                        conn = (HttpURLConnection) new URL(currentUrl).openConnection();
                        conn.setConnectTimeout(15000);
                        conn.setReadTimeout(40000);
                        conn.setInstanceFollowRedirects(false);
                        conn.setRequestProperty("User-Agent", CatalogClient.USER_AGENT);
                        conn.setRequestProperty("Range", "bytes=" + start + "-" + end);
                        if (!apiKey.isEmpty() && currentUrl.contains("pixeldrain")) {
                            String auth = Base64.encodeToString((":" + apiKey).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                            conn.setRequestProperty("Authorization", "Basic " + auth);
                        }
                        code = conn.getResponseCode();
                        if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                            String loc = conn.getHeaderField("Location");
                            conn.disconnect();
                            conn = null;
                            if (loc == null || loc.isEmpty()) break;
                            currentUrl = new URL(new URL(currentUrl), loc).toString();
                            continue;
                        }
                        break;
                    }
                    if (conn == null) throw new Exception("Redirect failed");
                    if (code != 200 && code != 206) {
                        if (code == 429) {
                            throw new Exception("Pixeldrain bandwidth limit reached (429). Try 720p/480p, Muhn Pace, or add a Pixeldrain API key in Settings.");
                        }
                        if (code == 403) {
                            throw new Exception("Download rejected (HTTP 403). Bandwidth limit may be active or link expired.");
                        }
                        if (code == 404) {
                            throw new Exception("Episode file not found (HTTP 404). Try refreshing the catalog.");
                        }
                        if (code >= 500 && retry == 0) {
                            Thread.sleep(700);
                            continue;
                        }
                        throw new Exception("Download failed (HTTP " + code + ").");
                    }

                    String ct = conn.getContentType();
                    if (ct != null && ct.toLowerCase(Locale.US).contains("text/html")) {
                        if ("gdrive".equals(provider)) {
                            throw new Exception("Google Drive returned a temporary quota/warning page instead of video.");
                        }
                        throw new Exception("Server returned an HTML page instead of video.");
                    }

                    long detectedTotal = totalSize;
                    String cr = conn.getHeaderField("Content-Range");
                    if (cr != null) {
                        Matcher m = Pattern.compile("bytes\\s+\\d+-\\d+/(\\d+)").matcher(cr);
                        if (m.find()) detectedTotal = Long.parseLong(m.group(1));
                    } else if (code == 200) {
                        long cl = conn.getContentLengthLong();
                        if (cl > 0) detectedTotal = cl;
                    }

                    int expected = (int) (end - start + 1);
                    ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.min(expected, CHUNK_SIZE));
                    InputStream in = conn.getInputStream();
                    byte[] buf = new byte[65536];
                    long skipped = 0L;
                    while (bos.size() < expected) {
                        if (cancelled || closed) throw new Exception("Cancelled");
                        int n = in.read(buf);
                        if (n == -1) break;
                        int writeOff = 0;
                        int writeLen = n;
                        if (code == 200 && start > 0 && skipped < start) {
                            if (skipped + n <= start) {
                                skipped += n;
                                continue;
                            }
                            writeOff = (int) (start - skipped);
                            writeLen = n - writeOff;
                            skipped += n;
                        }
                        int need = expected - bos.size();
                        int take = Math.min(writeLen, need);
                        if (take > 0) {
                            bos.write(buf, writeOff, take);
                            synchronized (lock) {
                                recordBytesLocked(take);
                            }
                        }
                    }
                    if (bos.size() == 0) throw new Exception("Empty server response");
                    if (bos.size() < expected && (detectedTotal <= 0 || start + bos.size() < detectedTotal)) {
                        throw new Exception("Incomplete range response (" + bos.size() + "/" + expected + " bytes)");
                    }
                    this.url = attemptUrl;
                    FetchResult fr = new FetchResult();
                    fr.data = bos.toByteArray();
                    fr.totalSize = detectedTotal;
                    fr.contentType = ct == null ? "" : ct;
                    return fr;
                } catch (Exception e) {
                    lastExc = e;
                    if (e.getMessage() != null && (e.getMessage().contains("limit") || e.getMessage().contains("403")
                            || e.getMessage().contains("404") || e.getMessage().contains("quota")
                            || e.getMessage().contains("Cancelled"))) {
                        throw e;
                    }
                    if (retry == 0) {
                        try { Thread.sleep(400); } catch (InterruptedException ignored) {}
                    }
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        }
        throw new Exception("Network error: " + (lastExc != null ? lastExc.getMessage() : "unknown"));
    }

    private void writeChunk(int idx, byte[] data) throws Exception {
        long offset = (long) idx * CHUNK_SIZE;
        synchronized (lock) {
            if (closed || cancelled) return;
            RandomAccessFile r = openRafLocked();
            r.seek(offset);
            r.write(data);
            intervals.add(new int[]{idx, idx});
            mergeIntervalsLocked();
            dirtyChunks++;
            if (allChunksPresentLocked()) {
                complete = true;
                closeRafLocked();
                if (partFile.exists() && !finalFile.exists()) {
                    partFile.renameTo(finalFile);
                }
                saveStateLocked(true);
            } else {
                saveStateLocked(false);
            }
            lock.notifyAll();
        }
    }

    private void downloadChunkSync(int idx) throws Exception {
        synchronized (lock) {
            if (containsLocked(idx) || cancelled || closed) return;
            if (inFlight.contains(idx)) {
                while (inFlight.contains(idx) && !containsLocked(idx) && !cancelled && !closed && lastError.isEmpty()) {
                    lock.wait(400);
                }
                return;
            }
            inFlight.add(idx);
        }
        try {
            long start = (long) idx * CHUNK_SIZE;
            long end = Math.min(totalSize - 1, start + CHUNK_SIZE - 1);
            FetchResult fr = fetchRange(start, end);
            if (!fr.contentType.isEmpty() && fr.contentType.contains("video/")) {
                mimeType = fr.contentType.split(";")[0].trim();
            }
            writeChunk(idx, fr.data);
        } catch (Exception e) {
            synchronized (lock) {
                if (!cancelled) lastError = e.getMessage() == null ? "Download error" : e.getMessage();
                lock.notifyAll();
            }
            throw e;
        } finally {
            synchronized (lock) {
                inFlight.remove(idx);
                lock.notifyAll();
            }
        }
    }

    /** Parse MP4 top-level boxes in headBytes to locate moov atom range when moov is at the end. */
    public static List<long[]> parseMp4MoovRanges(byte[] head, long total) {
        List<long[]> out = new ArrayList<>();
        if (head == null || head.length < 16 || total <= 0) return out;
        String first = new String(head, 4, 4, StandardCharsets.ISO_8859_1);
        if (!first.equals("ftyp") && !first.equals("free") && !first.equals("moov")
                && !first.equals("mdat") && !first.equals("wide") && !first.equals("skip")) {
            return out;
        }
        ByteBuffer bb = ByteBuffer.wrap(head);
        long off = 0L;
        while (off + 8 <= head.length) {
            long sz32 = bb.getInt((int) off) & 0xFFFFFFFFL;
            String type = new String(head, (int) off + 4, 4, StandardCharsets.ISO_8859_1);
            int hdr = 8;
            long boxSize;
            if (sz32 == 1L) {
                if (off + 16 > head.length) break;
                boxSize = bb.getLong((int) off + 8);
                hdr = 16;
            } else if (sz32 == 0L) {
                boxSize = total - off;
            } else {
                boxSize = sz32;
            }
            if (boxSize < hdr) break;
            long boxEnd = off + boxSize;
            if ("moov".equals(type)) {
                out.add(new long[]{off, Math.min(total - 1, boxEnd - 1)});
                return out;
            }
            if ("mdat".equals(type) && boxEnd < total) {
                out.add(new long[]{boxEnd, total - 1});
                return out;
            }
            off = boxEnd;
            if (off >= total) break;
        }
        return out;
    }

    public void bootstrap() throws Exception {
        synchronized (lock) {
            cancelled = false;
            lastError = "";
            if (complete && finalFile.exists()) {
                moovReady = true;
                return;
            }
            if (moovReady && numChunks > 0 && (finalFile.exists() || partFile.exists())) {
                startWorkersLocked();
                return;
            }
        }

        long probeEnd = totalSize > 0 ? Math.min(65535L, totalSize - 1) : 65535L;
        FetchResult head = fetchRange(0, probeEnd);
        if (head.totalSize <= 0) throw new Exception("Could not determine video file size.");
        synchronized (lock) {
            totalSize = head.totalSize;
            numChunks = (int) ((totalSize + CHUNK_SIZE - 1) / CHUNK_SIZE);
            openRafLocked();
            saveStateLocked(true);
        }

        // Chunk 0 (opening frames)
        downloadChunkSync(0);

        // Fetch tail/moov atom immediately so MediaPlayer starts playback in ~1-3s!
        List<long[]> moovRanges = parseMp4MoovRanges(head.data, totalSize);
        Set<Integer> moovChunks = new HashSet<>();
        for (long[] r : moovRanges) {
            int cs = (int) Math.max(0, r[0] / CHUNK_SIZE);
            int ce = (int) Math.min(numChunks - 1, r[1] / CHUNK_SIZE);
            if (ce - cs <= 16) {
                for (int c = cs; c <= ce; c++) moovChunks.add(c);
            } else {
                moovChunks.add(cs);
                if (numChunks > 2) moovChunks.add(numChunks - 2);
                moovChunks.add(numChunks - 1);
            }
        }
        if (moovChunks.isEmpty() && numChunks > 1) moovChunks.add(numChunks - 1);
        List<Integer> ordered = new ArrayList<>(moovChunks);
        Collections.sort(ordered);
        for (int c : ordered) {
            if (!hasChunk(c)) downloadChunkSync(c);
        }

        synchronized (lock) {
            moovReady = true;
            dirtyChunks = 2;
            saveStateLocked(true);
            startWorkersLocked();
        }
    }

    public boolean hasChunk(int idx) {
        synchronized (lock) {
            return containsLocked(idx);
        }
    }

    public void requestChunks(int[] chunks, boolean updateCursor) {
        synchronized (lock) {
            if (cancelled || closed || complete) return;
            if (!lastError.isEmpty()) lastError = "";
            if (updateCursor && chunks.length > 0) {
                cursorChunk = Math.max(0, Math.min(chunks[0], Math.max(0, numChunks - 1)));
            }
            for (int i = chunks.length - 1; i >= 0; i--) {
                int c = chunks[i];
                if (c >= 0 && c < numChunks && !containsLocked(c) && !priorityQueue.contains(c)) {
                    priorityQueue.addFirst(c);
                }
            }
            lock.notifyAll();
            startWorkersLocked();
        }
    }

    public boolean waitForChunk(int idx, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (lock) {
            while (true) {
                if (containsLocked(idx)) return true;
                if (cancelled || closed) return false;
                if (!lastError.isEmpty() && !inFlight.contains(idx) && !priorityQueue.contains(idx)) return false;
                long rem = deadline - System.currentTimeMillis();
                if (rem <= 0) return false;
                try { lock.wait(Math.min(400, rem)); } catch (InterruptedException e) { return false; }
            }
        }
    }

    public byte[] readBytes(long offset, int length) {
        synchronized (lock) {
            if (closed || totalSize <= 0) return new byte[0];
            try {
                RandomAccessFile r = openRafLocked();
                int safeLen = (int) Math.min(length, Math.max(0L, totalSize - offset));
                if (safeLen <= 0) return new byte[0];
                byte[] buf = new byte[safeLen];
                r.seek(offset);
                int totalRead = 0;
                while (totalRead < safeLen) {
                    int n = r.read(buf, totalRead, safeLen - totalRead);
                    if (n <= 0) break;
                    totalRead += n;
                }
                if (totalRead <= 0) return new byte[0];
                if (totalRead < safeLen) {
                    byte[] trimmed = new byte[totalRead];
                    System.arraycopy(buf, 0, trimmed, 0, totalRead);
                    return trimmed;
                }
                return buf;
            } catch (Exception e) {
                return new byte[0];
            }
        }
    }

    private void startWorkersLocked() {
        if (complete || cancelled || closed) return;
        List<Thread> alive = new ArrayList<>();
        for (Thread t : workers) if (t.isAlive()) alive.add(t);
        workers.clear();
        workers.addAll(alive);
        int needed = maxWorkers - workers.size();
        for (int i = 0; i < needed; i++) {
            Thread t = new Thread(new Runnable() {
                @Override public void run() { workerLoop(); }
            }, "paceflix-dl-" + i);
            t.setDaemon(true);
            workers.add(t);
            t.start();
        }
    }

    private Integer pickNextChunkLocked() {
        if (complete || numChunks <= 0) return null;
        while (!priorityQueue.isEmpty()) {
            int c = priorityQueue.pollFirst();
            if (c >= 0 && c < numChunks && !containsLocked(c) && !inFlight.contains(c)) return c;
        }
        int start = Math.max(0, Math.min(cursorChunk, numChunks - 1));
        for (int off = 0; off < numChunks; off++) {
            int c = (start + off) % numChunks;
            if (!containsLocked(c) && !inFlight.contains(c)) return c;
        }
        return null;
    }

    private void workerLoop() {
        while (true) {
            int chunk;
            synchronized (lock) {
                if (cancelled || closed || complete) return;
                if (!lastError.isEmpty() && priorityQueue.isEmpty()) return;
                Integer next = pickNextChunkLocked();
                if (next == null) {
                    if (inFlight.isEmpty()) return;
                    try { lock.wait(400); } catch (InterruptedException e) { return; }
                    continue;
                }
                chunk = next;
                inFlight.add(chunk);
            }
            try {
                long start = (long) chunk * CHUNK_SIZE;
                long end = Math.min(totalSize - 1, start + CHUNK_SIZE - 1);
                FetchResult fr = fetchRange(start, end);
                writeChunk(chunk, fr.data);
            } catch (Exception e) {
                synchronized (lock) {
                    if (!cancelled) lastError = e.getMessage() == null ? "Download failed" : e.getMessage();
                    inFlight.remove(chunk);
                    lock.notifyAll();
                }
                return;
            } finally {
                synchronized (lock) {
                    inFlight.remove(chunk);
                    lock.notifyAll();
                }
            }
        }
    }

    public long downloadedBytes() {
        synchronized (lock) {
            if (totalSize <= 0 || numChunks <= 0) return 0L;
            long sum = 0L;
            for (int[] p : intervals) {
                long s = (long) p[0] * CHUNK_SIZE;
                long e = Math.min(totalSize, (long) (p[1] + 1) * CHUNK_SIZE);
                if (e > s) sum += (e - s);
            }
            return Math.min(totalSize, sum);
        }
    }

    public double progressFraction() {
        long tot = totalSize;
        return tot > 0 ? Math.min(1.0, (double) downloadedBytes() / tot) : 0.0;
    }

    public float[][] normalizedRanges() {
        synchronized (lock) {
            if (totalSize <= 0 || intervals.isEmpty()) return new float[0][0];
            float[][] out = new float[intervals.size()][2];
            for (int i = 0; i < intervals.size(); i++) {
                int[] p = intervals.get(i);
                out[i][0] = (float) ((long) p[0] * CHUNK_SIZE) / totalSize;
                out[i][1] = (float) Math.min(totalSize, (long) (p[1] + 1) * CHUNK_SIZE) / totalSize;
            }
            return out;
        }
    }

    public void close() {
        List<Thread> toJoin;
        synchronized (lock) {
            cancelled = true;
            closed = true;
            saveStateLocked(true);
            lock.notifyAll();
            toJoin = new ArrayList<>(workers);
            workers.clear();
        }
        for (Thread t : toJoin) {
            if (t.isAlive() && t != Thread.currentThread()) {
                try { t.join(1500); } catch (InterruptedException ignored) {}
            }
        }
        synchronized (lock) {
            closeRafLocked();
        }
    }

    public long deleteFiles() {
        close();
        long freed = 0L;
        for (File f : new File[]{finalFile, partFile, stateFile}) {
            if (f.exists()) {
                freed += f.length();
                f.delete();
            }
        }
        return freed;
    }

    public static long deleteEpisodeByKey(Context ctx, String episodeKey) {
        File dir = getEpisodesCacheDir(ctx);
        String stem = safeStem(episodeKey);
        long freed = 0L;
        File[] files = dir.listFiles();
        if (files == null) return 0L;
        for (File f : files) {
            if (f.isFile() && f.getName().startsWith(stem)) {
                freed += f.length();
                f.delete();
            }
        }
        return freed;
    }

    public static long totalCacheBytes(Context ctx) {
        File dir = getEpisodesCacheDir(ctx);
        File[] files = dir.listFiles();
        if (files == null) return 0L;
        long sum = 0L;
        for (File f : files) {
            if (f.isFile()) sum += f.length();
        }
        return sum;
    }

    public static long clearAllCache(Context ctx) {
        File dir = getEpisodesCacheDir(ctx);
        File[] files = dir.listFiles();
        if (files == null) return 0L;
        long freed = 0L;
        for (File f : files) {
            if (f.isFile()) {
                freed += f.length();
                f.delete();
            }
        }
        return freed;
    }
}
