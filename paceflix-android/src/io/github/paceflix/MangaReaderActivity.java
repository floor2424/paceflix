package io.github.paceflix;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MangaReaderActivity extends Activity {
    private static final int BG = 0xFF08080A;
    private static final int BAR_BG = 0xFF0C0C10;
    private static final int ACCENT = 0xFFE50914;
    private static final int TEXT_PRIMARY = 0xFFF5F5F7;
    private static final int TEXT_MUTED = 0xFF8A8E99;

    private PaceDb db;
    private List<Models.MangaChapter> allChapters = new ArrayList<>();
    private Models.MangaChapter currentChapter;
    private List<String> pageUrls = new ArrayList<>();
    private int currentPage = 0;
    private boolean pageMode = false; // false = vertical strip, true = single page
    private boolean rtl = true;
    private int reqSeq = 0;

    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private LinearLayout stripContainer;
    private ScrollView stripScroll;
    private FrameLayout singleContainer;
    private ImageView singleImg;
    private TextView titleView, modeBtn, dirBtn, pageCounter, prevBtn, nextBtn, errorView;
    private ProgressBar loadingBar;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        db = PaceDb.get(this);
        pageMode = db.getBool("manga_page_mode", false);
        rtl = db.getBool("manga_rtl", true);

        MangaClient.CatalogBundle cached = MangaClient.loadCached(db);
        if (cached != null) allChapters = cached.chapters;

        buildUi();
        String chId = getIntent().getStringExtra("chapter_id");
        if (chId != null && !chId.isEmpty()) openChapter(chId, -1);
    }

    @Override
    protected void onDestroy() {
        reqSeq++;
        pool.shutdownNow();
        super.onDestroy();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable pill(int fill, int stroke) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(dp(20));
        if (stroke != 0) gd.setStroke(dp(1), stroke);
        return gd;
    }

    private TextView btn(String label, int fill, int stroke, int color) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(11);
        t.setTextColor(color);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setBackground(pill(fill, stroke));
        t.setPadding(dp(12), dp(6), dp(12), dp(6));
        return t;
    }

    private void buildUi() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(BG);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(BAR_BG);
        bar.setPadding(dp(12), dp(10), dp(12), dp(10));

        TextView back = btn("← Manga", 0x22FFFFFF, 0x33FFFFFF, Color.WHITE);
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        bar.addView(back);

        titleView = new TextView(this);
        titleView.setText("ONE PIECE");
        titleView.setTextSize(13);
        titleView.setTextColor(TEXT_PRIMARY);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setPadding(dp(10), 0, dp(8), 0);
        bar.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        pageCounter = new TextView(this);
        pageCounter.setTextSize(11);
        pageCounter.setTextColor(TEXT_MUTED);
        pageCounter.setPadding(0, 0, dp(8), 0);
        bar.addView(pageCounter);

        modeBtn = btn(pageMode ? "Page" : "Strip", 0x22FFFFFF, 0x33FFFFFF, Color.WHITE);
        modeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                pageMode = !pageMode;
                db.putBool("manga_page_mode", pageMode);
                updateModeUi();
            }
        });
        bar.addView(modeBtn);

        dirBtn = btn(rtl ? "RTL" : "LTR", 0x1AFFFFFF, 0x33FFFFFF, Color.WHITE);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dLp.leftMargin = dp(6);
        dirBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                rtl = !rtl;
                db.putBool("manga_rtl", rtl);
                dirBtn.setText(rtl ? "RTL" : "LTR");
            }
        });
        bar.addView(dirBtn, dLp);

        prevBtn = btn("‹", 0x22FFFFFF, 0x33FFFFFF, Color.WHITE);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pLp.leftMargin = dp(6);
        prevBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { stepChapter(-1); }
        });
        bar.addView(prevBtn, pLp);

        nextBtn = btn("›", 0x22FFFFFF, 0x33FFFFFF, Color.WHITE);
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nLp.leftMargin = dp(4);
        nextBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { stepChapter(1); }
        });
        bar.addView(nextBtn, nLp);

        outer.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View line = new View(this);
        line.setBackgroundColor(0xFF1E1E28);
        outer.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        FrameLayout host = new FrameLayout(this);

        // Vertical strip scroll
        stripScroll = new ScrollView(this);
        stripScroll.setFillViewport(true);
        stripContainer = new LinearLayout(this);
        stripContainer.setOrientation(LinearLayout.VERTICAL);
        stripContainer.setGravity(Gravity.CENTER_HORIZONTAL);
        stripScroll.addView(stripContainer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        host.addView(stripScroll);

        // Single-page container (tap left/right to turn pages)
        singleContainer = new FrameLayout(this);
        singleImg = new ImageView(this);
        singleImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        singleContainer.addView(singleImg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout tapZones = new LinearLayout(this);
        tapZones.setOrientation(LinearLayout.HORIZONTAL);
        View leftZone = new View(this);
        leftZone.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { turnPage(rtl ? 1 : -1); }
        });
        View rightZone = new View(this);
        rightZone.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { turnPage(rtl ? -1 : 1); }
        });
        tapZones.addView(leftZone, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        tapZones.addView(rightZone, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        singleContainer.addView(tapZones, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        host.addView(singleContainer);

        loadingBar = new ProgressBar(this);
        FrameLayout.LayoutParams lbLp = new FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER);
        host.addView(loadingBar, lbLp);

        errorView = new TextView(this);
        errorView.setTextColor(0xFFF59E0B);
        errorView.setTextSize(14);
        errorView.setGravity(Gravity.CENTER);
        errorView.setPadding(dp(24), dp(24), dp(24), dp(24));
        errorView.setVisibility(View.GONE);
        host.addView(errorView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        outer.addView(host, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(outer);
        updateModeUi();
    }

    private void updateModeUi() {
        modeBtn.setText(pageMode ? "Page" : "Strip");
        dirBtn.setVisibility(pageMode ? View.VISIBLE : View.GONE);
        stripScroll.setVisibility(pageMode ? View.GONE : View.VISIBLE);
        singleContainer.setVisibility(pageMode ? View.VISIBLE : View.GONE);
        if (pageMode && !pageUrls.isEmpty()) showSinglePage(currentPage);
        else if (!pageMode && !pageUrls.isEmpty()) renderStripPages();
    }

    private int chapterIndex(String id) {
        for (int i = 0; i < allChapters.size(); i++) {
            if (allChapters.get(i).id.equals(id)) return i;
        }
        return -1;
    }

    private void stepChapter(int delta) {
        if (currentChapter == null) return;
        int idx = chapterIndex(currentChapter.id) + delta;
        if (idx >= 0 && idx < allChapters.size()) {
            openChapter(allChapters.get(idx).id, 0);
        } else {
            Toast.makeText(this, delta > 0 ? "You're on the latest chapter!" : "First chapter", Toast.LENGTH_SHORT).show();
        }
    }

    private void openChapter(final String chapterId, int startPage) {
        int idx = chapterIndex(chapterId);
        if (idx < 0) {
            Toast.makeText(this, "Chapter not found", Toast.LENGTH_SHORT).show();
            return;
        }
        final Models.MangaChapter ch = allChapters.get(idx);
        currentChapter = ch;
        Map<String, Models.MangaProgress> pMap = db.getAllMangaProgress();
        Models.MangaProgress prev = pMap.get(chapterId);
        if (startPage >= 0) currentPage = startPage;
        else if (prev != null && !prev.completed) currentPage = Math.max(0, prev.pageIndex);
        else currentPage = 0;

        titleView.setText("Ch. " + ch.numberLabel + " • " + ch.title);
        prevBtn.setAlpha(idx > 0 ? 1f : 0.35f);
        nextBtn.setAlpha(idx + 1 < allChapters.size() ? 1f : 0.35f);
        loadingBar.setVisibility(View.VISIBLE);
        errorView.setVisibility(View.GONE);
        stripContainer.removeAllViews();
        singleImg.setImageDrawable(null);
        pageUrls.clear();
        final int seq = ++reqSeq;

        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    final List<String> urls = MangaClient.fetchChapterPageUrls(MangaReaderActivity.this, chapterId);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (seq != reqSeq) return;
                            pageUrls = urls;
                            if (currentPage >= urls.size()) currentPage = 0;
                            loadingBar.setVisibility(View.GONE);
                            saveProgress(currentPage);
                            if (pageMode) showSinglePage(currentPage);
                            else renderStripPages();
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (seq != reqSeq) return;
                            loadingBar.setVisibility(View.GONE);
                            errorView.setText("Could not load chapter: " + e.getMessage());
                            errorView.setVisibility(View.VISIBLE);
                        }
                    });
                }
            }
        });
    }

    private void saveProgress(int pageIdx) {
        if (currentChapter == null || pageUrls.isEmpty()) return;
        boolean done = pageIdx >= Math.max(0, pageUrls.size() - 2);
        db.saveMangaProgress(currentChapter.id, currentChapter.number, pageIdx, pageUrls.size(), done);
        pageCounter.setText((pageIdx + 1) + "/" + pageUrls.size());
    }

    private void turnPage(int delta) {
        if (pageUrls.isEmpty()) return;
        int target = currentPage + delta;
        if (target < 0) { stepChapter(-1); return; }
        if (target >= pageUrls.size()) { stepChapter(1); return; }
        currentPage = target;
        showSinglePage(currentPage);
        saveProgress(currentPage);
    }

    private void showSinglePage(final int idx) {
        if (currentChapter == null || idx < 0 || idx >= pageUrls.size()) return;
        final String chId = currentChapter.id;
        final String url = pageUrls.get(idx);
        final int seq = reqSeq;
        pageCounter.setText((idx + 1) + "/" + pageUrls.size());
        singleImg.setTag(url);
        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    File f = MangaClient.downloadPageFile(MangaReaderActivity.this, chId, idx, url);
                    final Bitmap bmp = decodePage(f);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (seq == reqSeq && url.equals(singleImg.getTag()) && bmp != null) {
                                singleImg.setImageBitmap(bmp);
                            }
                        }
                    });
                    // Prefetch next 3 pages silently
                    for (int k = 1; k <= 3; k++) {
                        int nxt = idx + k;
                        if (nxt < pageUrls.size()) {
                            try { MangaClient.downloadPageFile(MangaReaderActivity.this, chId, nxt, pageUrls.get(nxt)); } catch (Exception ignored) {}
                        }
                    }
                } catch (Exception ignored) {}
            }
        });
    }

    private void renderStripPages() {
        stripContainer.removeAllViews();
        if (currentChapter == null) return;
        final String chId = currentChapter.id;
        final int seq = reqSeq;
        final int total = pageUrls.size();
        for (int i = 0; i < total; i++) {
            final int idx = i;
            final String url = pageUrls.get(i);
            final ImageView iv = new ImageView(this);
            iv.setAdjustViewBounds(true);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setMinimumHeight(dp(260));
            iv.setBackgroundColor(0xFF121217);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(4);
            stripContainer.addView(iv, lp);
            iv.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { saveProgress(idx); }
            });
            pool.execute(new Runnable() {
                @Override public void run() {
                    try {
                        File f = MangaClient.downloadPageFile(MangaReaderActivity.this, chId, idx, url);
                        final Bitmap bmp = decodePage(f);
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (seq == reqSeq && bmp != null) iv.setImageBitmap(bmp);
                            }
                        });
                    } catch (Exception ignored) {}
                }
            });
        }
        // Add Next Chapter CTA button at the bottom of the vertical strip
        TextView nextChBtn = btn("Next Chapter ›", ACCENT, 0, Color.WHITE);
        nextChBtn.setTextSize(14);
        nextChBtn.setGravity(Gravity.CENTER);
        nextChBtn.setPadding(dp(24), dp(14), dp(24), dp(14));
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        np.topMargin = dp(20);
        np.bottomMargin = dp(32);
        nextChBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                saveProgress(Math.max(0, total - 1));
                stepChapter(1);
            }
        });
        stripContainer.addView(nextChBtn, np);
        stripScroll.scrollTo(0, 0);
        saveProgress(currentPage);
    }

    private Bitmap decodePage(File f) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
            int maxW = Math.max(1080, getResources().getDisplayMetrics().widthPixels);
            int sample = 1;
            while (opts.outWidth / sample > maxW * 1.5) sample *= 2;
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
        } catch (Exception e) {
            return null;
        }
    }
}
