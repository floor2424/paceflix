package io.github.paceflix;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ImageLoader {
    private static ImageLoader instance;
    private final File cacheDir;
    private final LruCache<String, Bitmap> memCache;
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private final Handler main = new Handler(Looper.getMainLooper());

    public static synchronized ImageLoader get(Context ctx) {
        if (instance == null) instance = new ImageLoader(ctx.getApplicationContext());
        return instance;
    }

    private ImageLoader(Context ctx) {
        this.cacheDir = new File(ctx.getCacheDir(), "artwork");
        if (!cacheDir.exists()) cacheDir.mkdirs();
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024 / 8);
        this.memCache = new LruCache<String, Bitmap>(Math.max(4096, Math.min(32768, maxKb))) {
            @Override protected int sizeOf(String key, Bitmap value) {
                return value.getByteCount() / 1024;
            }
        };
    }

    public void load(final String url, final ImageView target) {
        target.setTag(url);
        if (url == null || url.isEmpty()) {
            target.setImageDrawable(null);
            return;
        }
        Bitmap cached = memCache.get(url);
        if (cached != null) {
            target.setImageBitmap(cached);
            return;
        }
        target.setImageDrawable(null);
        pool.execute(new Runnable() {
            @Override public void run() {
                final Bitmap bmp = fetchOrRead(url);
                if (bmp == null) return;
                memCache.put(url, bmp);
                main.post(new Runnable() {
                    @Override public void run() {
                        if (url.equals(target.getTag())) {
                            target.setImageBitmap(bmp);
                        }
                    }
                });
            }
        });
    }

    private Bitmap fetchOrRead(String url) {
        File dest = new File(cacheDir, sha1(url) + ".img");
        if (dest.exists() && dest.length() > 0) {
            Bitmap b = decodeSampled(dest, 800);
            if (b != null) return b;
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("User-Agent", CatalogClient.USER_AGENT);
            if (conn.getResponseCode() != 200) return null;
            File tmp = new File(cacheDir, dest.getName() + ".tmp");
            try (InputStream in = conn.getInputStream(); FileOutputStream fos = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) fos.write(buf, 0, n);
            }
            tmp.renameTo(dest);
            return decodeSampled(dest, 800);
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private Bitmap decodeSampled(File f, int maxW) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
            int sample = 1;
            while (opts.outWidth / sample > maxW) sample *= 2;
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
        } catch (Exception e) {
            return null;
        }
    }

    private static String sha1(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] dig = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : dig) sb.append(String.format(Locale.US, "%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(Math.abs(s.hashCode()));
        }
    }
}
