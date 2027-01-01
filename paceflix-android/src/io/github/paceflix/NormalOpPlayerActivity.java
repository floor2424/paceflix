package io.github.paceflix;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class NormalOpPlayerActivity extends Activity {
    private static final int BAR_BG = 0xFF0C0C10;
    private static final int ACCENT = 0xFFE50914;
    private static final int GREEN = 0xFF10B981;
    private static final int AMBER = 0xFFF59E0B;
    private static final int BLUE = 0xFF3B82F6;

    private PaceDb db;
    private List<Models.NormalOpEpisode> allEps = new ArrayList<>();
    private Models.NormalOpEpisode currentEp;
    private List<Models.NormalOpServer> servers = new ArrayList<>();
    private List<Models.KiwiLink> kiwiLinks = new ArrayList<>();
    private String activeLinkId = "";
    private String embedUrl = "";
    private String audioMode = "dub";
    private boolean fullPageMode = false;
    private int reqSeq = 0;
    private int embedSeq = 0;

    private final ExecutorService pool = Executors.newCachedThreadPool();
    private LinearLayout topBar, controlsRow;
    private FrameLayout webContainer, fsContainer;
    private View customFsView;
    private WebChromeClient.CustomViewCallback customFsCallback;
    private WebView webView;
    private ProgressBar loadLine, centerSpinner;
    private TextView titleView, errView, markBtn, fullPageBtn;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        db = PaceDb.get(this);
        audioMode = db.getString("normal_op_audio_mode", "dub");
        NormalOnePieceClient.CatalogBundle cached = NormalOnePieceClient.loadCached(db);
        if (cached != null) allEps = cached.episodes;

        buildUi();
        double epNum = getIntent().getDoubleExtra("episode_num", 1.0);
        openEpisode(epNum);
    }

    @Override
    protected void onPause() {
        if (webView != null) webView.onPause();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) webView.onResume();
    }

    @Override
    protected void onDestroy() {
        reqSeq++;
        embedSeq++;
        if (webView != null) {
            webView.loadUrl("about:blank");
            webView.destroy();
            webView = null;
        }
        pool.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (customFsView != null && customFsCallback != null) {
            customFsCallback.onCustomViewHidden();
            return;
        }
        super.onBackPressed();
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

    private TextView pillBtn(String label, int fill, int stroke, int color) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(10);
        t.setTextColor(color);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setBackground(pill(fill, stroke));
        t.setPadding(dp(10), dp(5), dp(10), dp(5));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(5);
        t.setLayoutParams(lp);
        return t;
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);

        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.VERTICAL);
        topBar.setBackgroundColor(BAR_BG);

        HorizontalScrollView barScroll = new HorizontalScrollView(this);
        barScroll.setHorizontalScrollBarEnabled(false);
        controlsRow = new LinearLayout(this);
        controlsRow.setOrientation(LinearLayout.HORIZONTAL);
        controlsRow.setGravity(Gravity.CENTER_VERTICAL);
        controlsRow.setPadding(dp(12), dp(8), dp(12), dp(8));
        barScroll.addView(controlsRow);
        topBar.addView(barScroll);

        loadLine = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        loadLine.setMax(100);
        loadLine.setVisibility(View.GONE);
        topBar.addView(loadLine, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)));
        outer.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        webContainer = new FrameLayout(this);
        webView = new WebView(this);
        webView.setBackgroundColor(Color.BLACK);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setSupportMultipleWindows(true);
        ws.setJavaScriptCanOpenWindowsAutomatically(false);
        webView.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!request.isForMainFrame()) return false;
                String target = request.getUrl().toString();
                if ("about:blank".equals(target)
                        || target.startsWith("https://megaplay.buzz")
                        || target.startsWith("https://animesuge.cz")
                        || target.startsWith("https://challenges.cloudflare.com")) {
                    return false;
                }
                return true;
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override public void onProgressChanged(WebView view, int progress) {
                loadLine.setVisibility(progress < 100 ? View.VISIBLE : View.GONE);
                loadLine.setProgress(progress);
            }

            @Override public void onShowCustomView(View view, CustomViewCallback callback) {
                customFsView = view;
                customFsCallback = callback;
                fsContainer.addView(view, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                fsContainer.setVisibility(View.VISIBLE);
                topBar.setVisibility(View.GONE);
            }

            @Override public void onHideCustomView() {
                if (customFsView != null) fsContainer.removeView(customFsView);
                customFsView = null;
                if (customFsCallback != null) customFsCallback.onCustomViewHidden();
                customFsCallback = null;
                fsContainer.setVisibility(View.GONE);
                topBar.setVisibility(View.VISIBLE);
            }
        });
        webContainer.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        centerSpinner = new ProgressBar(this);
        webContainer.addView(centerSpinner, new FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER));

        errView = new TextView(this);
        errView.setTextColor(0xFFD0D4DE);
        errView.setTextSize(13);
        errView.setGravity(Gravity.CENTER);
        errView.setPadding(dp(24), dp(24), dp(24), dp(24));
        errView.setVisibility(View.GONE);
        webContainer.addView(errView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        outer.addView(webContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(outer);

        fsContainer = new FrameLayout(this);
        fsContainer.setBackgroundColor(Color.BLACK);
        fsContainer.setVisibility(View.GONE);
        root.addView(fsContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);
    }

    private int epIndex(double num) {
        for (int i = 0; i < allEps.size(); i++) {
            if (Math.abs(allEps.get(i).number - num) < 1e-6) return i;
        }
        return -1;
    }

    private void rebuildBar() {
        controlsRow.removeAllViews();
        TextView back = pillBtn("← Episodes", 0x22FFFFFF, 0x33FFFFFF, Color.WHITE);
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        controlsRow.addView(back);

        titleView = new TextView(this);
        titleView.setText(currentEp != null ? ("Ep " + currentEp.numberLabel + " • " + currentEp.title) : "ONE PIECE");
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(11);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setMaxWidth(dp(190));
        titleView.setPadding(dp(4), 0, dp(10), 0);
        controlsRow.addView(titleView);

        if (!fullPageMode && !servers.isEmpty()) {
            String activeType = audioMode;
            boolean hasDub = false, hasSub = false;
            for (Models.NormalOpServer s : servers) {
                if ("dub".equals(s.type)) hasDub = true;
                if ("sub".equals(s.type)) hasSub = true;
                if (s.linkId.equals(activeLinkId)) activeType = s.type;
            }
            TextView dubPill = pillBtn("DUB", "dub".equals(activeType) ? 0x3310B981 : 0x15FFFFFF,
                    "dub".equals(activeType) ? GREEN : 0x33FFFFFF, "dub".equals(activeType) ? GREEN : 0xFFCCCCCC);
            dubPill.setAlpha(hasDub ? 1f : 0.3f);
            if (hasDub) dubPill.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { switchAudio("dub"); }
            });
            controlsRow.addView(dubPill);

            TextView subPill = pillBtn("SUB", "sub".equals(activeType) ? 0x33F59E0B : 0x15FFFFFF,
                    "sub".equals(activeType) ? AMBER : 0x33FFFFFF, "sub".equals(activeType) ? AMBER : 0xFFCCCCCC);
            subPill.setAlpha(hasSub ? 1f : 0.3f);
            if (hasSub) subPill.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { switchAudio("sub"); }
            });
            controlsRow.addView(subPill);

            for (final Models.NormalOpServer s : servers) {
                if (!activeType.equals(s.type)) continue;
                boolean sel = s.linkId.equals(activeLinkId);
                int col = "dub".equals(s.type) ? GREEN : AMBER;
                TextView sp = pillBtn(s.name, sel ? (col & 0x33FFFFFF | 0x30000000) : 0x14FFFFFF,
                        sel ? col : 0x2AFFFFFF, sel ? col : Color.WHITE);
                sp.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { selectServer(s.linkId); }
                });
                controlsRow.addView(sp);
            }
        }

        for (final Models.KiwiLink kl : kiwiLinks) {
            TextView kb = pillBtn("↓ " + kl.quality, 0x223B82F6, BLUE, 0xFF84B6FF);
            kb.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(kl.url)));
                    } catch (Exception e) {
                        Toast.makeText(NormalOpPlayerActivity.this, "Cannot open download link", Toast.LENGTH_SHORT).show();
                    }
                }
            });
            controlsRow.addView(kb);
        }

        fullPageBtn = pillBtn(fullPageMode ? "Embed" : "Full Page",
                fullPageMode ? 0x33E50914 : 0x14FFFFFF, fullPageMode ? ACCENT : 0x33FFFFFF, Color.WHITE);
        fullPageBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                fullPageMode = !fullPageMode;
                applyTargetUrl();
                rebuildBar();
            }
        });
        controlsRow.addView(fullPageBtn);

        Map<Double, Models.NormalOpProgress> pm = db.getAllNormalOpProgress();
        final boolean watched = currentEp != null && pm.containsKey(currentEp.number) && pm.get(currentEp.number).completed;
        markBtn = pillBtn(watched ? "✓ Watched" : "Mark",
                watched ? 0x2610B981 : 0x14FFFFFF, watched ? GREEN : 0x33FFFFFF, watched ? GREEN : Color.WHITE);
        markBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (currentEp != null) {
                    db.saveNormalOpProgress(currentEp.number, !watched);
                    rebuildBar();
                }
            }
        });
        controlsRow.addView(markBtn);

        TextView prev = pillBtn("‹", 0x1AFFFFFF, 0x33FFFFFF, Color.WHITE);
        prev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { stepEpisode(-1); }
        });
        controlsRow.addView(prev);

        TextView next = pillBtn("›", 0x1AFFFFFF, 0x33FFFFFF, Color.WHITE);
        next.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { stepEpisode(1); }
        });
        controlsRow.addView(next);
    }

    private void switchAudio(String mode) {
        audioMode = mode;
        db.putString("normal_op_audio_mode", mode);
        for (Models.NormalOpServer s : servers) {
            if (mode.equals(s.type)) {
                selectServer(s.linkId);
                return;
            }
        }
    }

    private void stepEpisode(int delta) {
        if (currentEp == null) return;
        int idx = epIndex(currentEp.number);
        if (delta > 0) db.saveNormalOpProgress(currentEp.number, true);
        int target = idx + delta;
        if (target >= 0 && target < allEps.size()) openEpisode(allEps.get(target).number);
        else Toast.makeText(this, delta > 0 ? "Caught up on One Piece!" : "First episode", Toast.LENGTH_SHORT).show();
    }

    private void applyTargetUrl() {
        if (webView == null || currentEp == null) return;
        String url = fullPageMode ? currentEp.pageUrl : embedUrl;
        if (url != null && !url.isEmpty()) {
            errView.setVisibility(View.GONE);
            centerSpinner.setVisibility(View.GONE);
            webView.loadUrl(url);
        }
    }

    private void openEpisode(double epNum) {
        int idx = epIndex(epNum);
        if (idx < 0) {
            Toast.makeText(this, "Episode not found", Toast.LENGTH_SHORT).show();
            return;
        }
        final Models.NormalOpEpisode ep = allEps.get(idx);
        currentEp = ep;
        Map<Double, Models.NormalOpProgress> pm = db.getAllNormalOpProgress();
        if (!pm.containsKey(ep.number)) db.saveNormalOpProgress(ep.number, false);

        servers.clear();
        kiwiLinks.clear();
        activeLinkId = "";
        embedUrl = "";
        fullPageMode = false;
        final int seq = ++reqSeq;
        centerSpinner.setVisibility(View.VISIBLE);
        errView.setVisibility(View.GONE);
        if (webView != null) webView.loadUrl("about:blank");
        rebuildBar();

        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    final List<Models.NormalOpServer> list = NormalOnePieceClient.fetchServers(ep);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (seq != reqSeq) return;
                            servers = list;
                            if (list.isEmpty()) {
                                centerSpinner.setVisibility(View.GONE);
                                errView.setText("No servers available — tap Full Page to load animesuge.cz");
                                errView.setVisibility(View.VISIBLE);
                                rebuildBar();
                                return;
                            }
                            Models.NormalOpServer pick = list.get(0);
                            for (Models.NormalOpServer s : list) {
                                if (audioMode.equals(s.type)) { pick = s; break; }
                            }
                            selectServer(pick.linkId);
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (seq != reqSeq) return;
                            centerSpinner.setVisibility(View.GONE);
                            errView.setText("Could not load servers: " + e.getMessage() + "\nTap Full Page to open animesuge.cz");
                            errView.setVisibility(View.VISIBLE);
                        }
                    });
                }
            }
        });

        pool.execute(new Runnable() {
            @Override public void run() {
                final List<Models.KiwiLink> links = NormalOnePieceClient.fetchKiwiSubDownloads(ep);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (seq != reqSeq) return;
                        kiwiLinks = links;
                        rebuildBar();
                    }
                });
            }
        });
    }

    private void selectServer(final String linkId) {
        if (currentEp == null) return;
        activeLinkId = linkId;
        embedUrl = "";
        final int seq = reqSeq;
        final int eseq = ++embedSeq;
        final Models.NormalOpEpisode ep = currentEp;
        centerSpinner.setVisibility(View.VISIBLE);
        errView.setVisibility(View.GONE);
        rebuildBar();
        pool.execute(new Runnable() {
            @Override public void run() {
                try {
                    final String url = NormalOnePieceClient.resolveServerUrl(ep, linkId);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (seq != reqSeq || eseq != embedSeq) return;
                            embedUrl = url;
                            applyTargetUrl();
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (seq != reqSeq || eseq != embedSeq) return;
                            centerSpinner.setVisibility(View.GONE);
                            errView.setText("Server error: " + e.getMessage());
                            errView.setVisibility(View.VISIBLE);
                        }
                    });
                }
            }
        });
    }
}
