package io.github.paceflix;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class LocalRangeServer {
    private static final int READ_SLICE = 128 * 1024;
    private static LocalRangeServer instance;

    private final ServerSocket serverSocket;
    private final int port;
    private final Map<String, SparseStream> tokens = new ConcurrentHashMap<>();
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private volatile boolean running = true;

    public static synchronized LocalRangeServer get() throws Exception {
        if (instance == null || !instance.running) {
            instance = new LocalRangeServer();
        }
        return instance;
    }

    private LocalRangeServer() throws Exception {
        this.serverSocket = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        this.port = serverSocket.getLocalPort();
        Thread acceptThread = new Thread(new Runnable() {
            @Override public void run() { acceptLoop(); }
        }, "paceflix-http");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public String register(SparseStream stream) {
        for (Map.Entry<String, SparseStream> e : tokens.entrySet()) {
            if (e.getValue() == stream) {
                return "http://127.0.0.1:" + port + "/stream/" + e.getKey();
            }
        }
        String token = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        tokens.put(token, stream);
        return "http://127.0.0.1:" + port + "/stream/" + token;
    }

    public void unregisterKey(String episodeKey) {
        for (Map.Entry<String, SparseStream> e : new HashMap<>(tokens).entrySet()) {
            if (e.getValue().episodeKey.equals(episodeKey)) tokens.remove(e.getKey());
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket sock = serverSocket.accept();
                pool.execute(new Runnable() {
                    @Override public void run() { handleClient(sock); }
                });
            } catch (Exception e) {
                if (!running) break;
            }
        }
    }

    private void handleClient(Socket sock) {
        try (Socket s = sock) {
            s.setTcpNoDelay(true);
            BufferedReader reader = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
            OutputStream out = s.getOutputStream();
            String requestLine = reader.readLine();
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) return;
            String method = parts[0];
            String path = parts[1].split("\\?", 2)[0];

            String rangeHeader = null;
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                if (line.regionMatches(true, 0, "Range:", 0, 6)) {
                    rangeHeader = line.substring(6).trim();
                }
            }

            if (!path.startsWith("/stream/")) {
                writeSimple(out, "404 Not Found", "Not found");
                return;
            }
            String token = path.substring("/stream/".length()).replace("/", "");
            SparseStream stream = tokens.get(token);
            if (stream == null || stream.totalSize <= 0) {
                writeSimple(out, "404 Not Found", "Stream missing");
                return;
            }

            long total = stream.totalSize;
            long start = 0L, end = total - 1;
            boolean partial = false;
            if (rangeHeader != null && rangeHeader.regionMatches(true, 0, "bytes=", 0, 6)) {
                Matcher m = Pattern.compile("bytes=(\\d*)-(\\d*)", Pattern.CASE_INSENSITIVE).matcher(rangeHeader);
                if (!m.find()) {
                    writeRangeInvalid(out, total);
                    return;
                }
                String ss = m.group(1), es = m.group(2);
                if (ss.isEmpty() && es.isEmpty()) {
                    writeRangeInvalid(out, total);
                    return;
                }
                try {
                    if (ss.isEmpty()) {
                        long suffix = Long.parseLong(es);
                        start = Math.max(0L, total - suffix);
                        end = total - 1;
                    } else {
                        start = Long.parseLong(ss);
                        end = es.isEmpty() ? (total - 1) : Math.min(total - 1, Long.parseLong(es));
                    }
                } catch (NumberFormatException nfe) {
                    writeRangeInvalid(out, total);
                    return;
                }
                if (start >= total || end < start) {
                    writeRangeInvalid(out, total);
                    return;
                }
                partial = true;
            }

            long contentLen = end - start + 1;
            StringBuilder hdr = new StringBuilder();
            hdr.append("HTTP/1.1 ").append(partial ? "206 Partial Content" : "200 OK").append("\r\n");
            hdr.append("Content-Type: ").append(stream.mimeType).append("\r\n");
            hdr.append("Content-Length: ").append(contentLen).append("\r\n");
            if (partial) {
                hdr.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(total).append("\r\n");
            }
            hdr.append("Accept-Ranges: bytes\r\n");
            hdr.append("Cache-Control: no-store\r\n");
            hdr.append("Connection: close\r\n\r\n");
            out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));
            out.flush();

            if ("HEAD".equalsIgnoreCase(method)) return;

            long pos = start;
            while (pos <= end && !stream.cancelled && !stream.closed) {
                int chunkIdx = (int) (pos / SparseStream.CHUNK_SIZE);
                if (!stream.hasChunk(chunkIdx)) {
                    int[] ahead = new int[3];
                    for (int i = 0; i < 3; i++) ahead[i] = chunkIdx + i;
                    boolean isTail = (chunkIdx >= stream.numChunks - 2 && stream.numChunks > 8);
                    stream.requestChunks(ahead, !isTail);
                    if (!stream.waitForChunk(chunkIdx, 45000L)) break;
                }
                long chunkEnd = Math.min(end, (long) (chunkIdx + 1) * SparseStream.CHUNK_SIZE - 1);
                int sliceLen = (int) Math.min(READ_SLICE, chunkEnd - pos + 1);
                byte[] buf = stream.readBytes(pos, sliceLen);
                if (buf.length == 0) break;
                out.write(buf);
                pos += buf.length;
            }
            out.flush();
        } catch (Exception ignored) {
            // Client disconnect / seek abort is normal
        }
    }

    private void writeSimple(OutputStream out, String status, String body) throws Exception {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        String h = "HTTP/1.1 " + status + "\r\nContent-Length: " + b.length + "\r\nConnection: close\r\n\r\n";
        out.write(h.getBytes(StandardCharsets.US_ASCII));
        out.write(b);
        out.flush();
    }

    private void writeRangeInvalid(OutputStream out, long total) throws Exception {
        String h = "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */" + total
                + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
        out.write(h.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }
}
