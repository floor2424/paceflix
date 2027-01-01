package io.github.paceflix;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Html;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class PlayerActivity extends Activity implements SurfaceHolder.Callback {
    private static final int REQ_LOCAL_SUB = 9001;
    private static final int ACCENT = 0xFFE50914;
    private static final int SURFACE = 0xEE141418;
    private static final int AMBER = 0xFFF59E0B;
    private static final int GREEN = 0xFF10B981;
    private static final int BLUE = 0xFF3B82F6;

    private PaceDb db;
    private AppState state;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newCachedThreadPool();

    private Models.Episode ep;
    private SparseStream activeStream;
    private MediaPlayer mp;
    private SurfaceHolder surfaceHolder;
    private boolean surfaceReady = false;
    private String pendingStreamUrl = "";
    private double pendingStartSec = 0.0;
    private boolean prepared = false;
    private boolean ended = false;
    private int playSeq = 0;

    // UI elements
    private FrameLayout root;
    private SurfaceView surfaceView;
    private TextView subTopTv, subBotTv;
    private LinearLayout topHud, bottomHud, loadingBox, errorBox, nextCard, undoPill;
    private TextView titleTv, subTitleTv, streamChipTv, loadingTitleTv, loadingStatsTv, timeTv;
    private ChunkBarView loadingChunkBar;
    private ChunkSeekBarView seekBar;
    private TextView playBtn, skipIntroBtn, autoSkipPill, ccBtn, speedBtn, pinBtn;
    private TextView nextTitleTv, nextEpTv, nextCountdownTv;
    private TextView errTitleTv, errBodyTv, openBrowserBtn;
    private LinearLayout manualLinkRow;
    private EditText manualLinkEt;

    private boolean hudVisible = true;
    private boolean isScrubbing = false;
    private double lastPosSec = 0.0;
    private double durationSec = 0.0;
    private long lastProgressSaveMs = 0L;
    private boolean autoSkippedThisEp = false;
    private double undoTargetSec = -1.0;
    private boolean nextCardShownForEp = false;
    private boolean nextCardDismissed = false;
    private boolean nextCardActive = false;
    private int nextCountdown = 8;
    private String verifyUrl = "";
    private boolean preloadedNext = false;
    private final List<String> pendingAutoDeletes = new ArrayList<>();

    // Subtitles
    private List<Models.SubtitleTrack> subTracks = new ArrayList<>();
    private String activeSubTrackId = "off";
    private List<Models.SubtitleCue> subCues = new ArrayList<>();
    private double[] subStarts = new double[0];
    private double[] subMaxEnds = new double[0];
    private double subOffsetSec = 0.0;
    private String lastTopHtml = "", lastBotHtml = "";
    private int subReqSeq = 0;

    private int videoW = 0, videoH = 0;
    private Models.SkipRule activeSkipRule = new Models.SkipRule();
    private int cachedQuickSkipSec = 85;
    private boolean cachedAutoSkipIntro = false;
    private boolean cachedAutoNextEnabled = true;

    private final Runnable tickRunnable = new Runnable() {
        @Override public void run() {
            onTick();
            ui.postDelayed(this, 80);
        }
    };
    private final Runnable hideHudRunnable = new Runnable() {
        @Override public void run() {
            if (mp != null && prepared && isPlayingSafe() && !isScrubbing && errorBox.getVisibility() != View.VISIBLE) {
                setHudVisible(false);
            }
        }
    };
    private final Runnable hideUndoRunnable = new Runnable() {
        @Override public void run() {
            undoTargetSec = -1.0;
            undoPill.setVisibility(View.GONE);
        }
    };
    private final Runnable countdownRunnable = new Runnable() {
        @Override public void run() {
            if (!nextCardActive || nextCardDismissed || !cachedAutoNextEnabled) return;
            if (nextCountdown <= 1) {
                nextCardActive = false;
                nextCard.setVisibility(View.GONE);
                playNextEpisode();
            } else {
                nextCountdown--;
                nextCountdownTv.setText("Next Episode in " + nextCountdown + "s");
                ui.postDelayed(this, 1000);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        db = PaceDb.get(this);
        state = AppState.get();
        refreshCachedSettings();

        buildUi();
        enterImmersive();

        String key = getIntent().getStringExtra("episode_key");
        boolean startZero = getIntent().getBooleanExtra("start_at_zero", false);
        if (key == null || !state.episodeIndex.containsKey(key)) {
            Toast.makeText(this, "Episode not found", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        startEpisode(state.episodeIndex.get(key), startZero);
        ui.post(tickRunnable);
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveCurrentProgress(false);
        if (mp != null && prepared && isPlayingSafe()) mp.pause();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        saveCurrentProgress(false);
        releasePlayer();
        flushAutoDeletes("");
        bg.shutdown();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        saveCurrentProgress(false);
        releasePlayer();
        flushAutoDeletes("");
        super.onBackPressed();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable roundBg(int fill, int radDp, int strokeCol, int strokeDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(dp(radDp));
        if (strokeDp > 0) gd.setStroke(dp(strokeDp), strokeCol);
        return gd;
    }

    private TextView tv(String text, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private void enterImmersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController wc = getWindow().getInsetsController();
            if (wc != null) {
                wc.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                wc.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                    fitVideoAspect(videoW, videoH);
                }
            }
        });

        surfaceView = new SurfaceView(this);
        surfaceHolder = surfaceView.getHolder();
        surfaceHolder.addCallback(this);
        FrameLayout.LayoutParams sLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER);
        root.addView(surfaceView, sLp);

        // Tap anywhere to toggle HUD / play-pause
        root.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (errorBox.getVisibility() == View.VISIBLE) return;
                if (!hudVisible) {
                    setHudVisible(true);
                } else if (prepared) {
                    togglePlayPause();
                    revealHud();
                }
            }
        });

        // Subtitles Top & Bottom overlays
        subTopTv = makeSubtitleTextView();
        FrameLayout.LayoutParams stLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        stLp.topMargin = dp(64);
        stLp.leftMargin = dp(24);
        stLp.rightMargin = dp(24);
        root.addView(subTopTv, stLp);

        subBotTv = makeSubtitleTextView();
        FrameLayout.LayoutParams sbLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        sbLp.bottomMargin = dp(104);
        sbLp.leftMargin = dp(24);
        sbLp.rightMargin = dp(24);
        root.addView(subBotTv, sbLp);
        applySubtitleStyle();

        // Loading / Buffering overlay
        loadingBox = new LinearLayout(this);
        loadingBox.setOrientation(LinearLayout.VERTICAL);
        loadingBox.setGravity(Gravity.CENTER_HORIZONTAL);
        loadingBox.setBackground(roundBg(SURFACE, 14, 0xFF3D3D4A, 1));
        loadingBox.setPadding(dp(24), dp(20), dp(24), dp(20));
        loadingBox.addView(new ProgressBar(this));
        loadingTitleTv = tv("Preparing stream...", 15, Color.WHITE, true);
        loadingTitleTv.setPadding(0, dp(10), 0, dp(6));
        loadingBox.addView(loadingTitleTv);
        loadingChunkBar = new ChunkBarView(this);
        loadingBox.addView(loadingChunkBar, new LinearLayout.LayoutParams(dp(280), dp(6)));
        loadingStatsTv = tv("", 11, 0xFFB4B4BE, false);
        loadingStatsTv.setPadding(0, dp(6), 0, 0);
        loadingBox.addView(loadingStatsTv);
        FrameLayout.LayoutParams lLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        root.addView(loadingBox, lLp);

        // Error / Browser Verification overlay
        errorBox = new LinearLayout(this);
        errorBox.setOrientation(LinearLayout.VERTICAL);
        errorBox.setGravity(Gravity.CENTER_HORIZONTAL);
        errorBox.setBackground(roundBg(0xF5141418, 14, ACCENT, 1));
        errorBox.setPadding(dp(24), dp(20), dp(24), dp(20));
        errorBox.setVisibility(View.GONE);
        errTitleTv = tv("Could not start episode", 18, Color.WHITE, true);
        errorBox.addView(errTitleTv);
        errBodyTv = tv("", 13, 0xFFB4B4BE, false);
        errBodyTv.setGravity(Gravity.CENTER);
        errBodyTv.setPadding(0, dp(8), 0, dp(12));
        errorBox.addView(errBodyTv);

        manualLinkRow = new LinearLayout(this);
        manualLinkRow.setOrientation(LinearLayout.HORIZONTAL);
        manualLinkRow.setGravity(Gravity.CENTER_VERTICAL);
        manualLinkRow.setVisibility(View.GONE);
        manualLinkEt = new EditText(this);
        manualLinkEt.setHint("https://pixeldrain.net/u/...");
        manualLinkEt.setHintTextColor(0xFF7E7E8A);
        manualLinkEt.setTextColor(Color.WHITE);
        manualLinkEt.setTextSize(12);
        manualLinkEt.setSingleLine(true);
        manualLinkEt.setBackground(roundBg(0xFF1E1E26, 6, 0xFF3D3D4A, 1));
        manualLinkEt.setPadding(dp(10), dp(8), dp(10), dp(8));
        manualLinkRow.addView(manualLinkEt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView pastePlay = tv("Play Link", 12, Color.WHITE, true);
        pastePlay.setBackground(roundBg(ACCENT, 6, 0, 0));
        pastePlay.setPadding(dp(14), dp(9), dp(14), dp(9));
        LinearLayout.LayoutParams ppLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ppLp.leftMargin = dp(8);
        pastePlay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { submitManualLink(manualLinkEt.getText().toString()); }
        });
        manualLinkRow.addView(pastePlay, ppLp);
        errorBox.addView(manualLinkRow);

        LinearLayout errBtns = new LinearLayout(this);
        errBtns.setOrientation(LinearLayout.HORIZONTAL);
        errBtns.setPadding(0, dp(12), 0, 0);
        openBrowserBtn = tv("Open in Browser", 12, 0xFF111113, true);
        openBrowserBtn.setBackground(roundBg(AMBER, 6, 0, 0));
        openBrowserBtn.setPadding(dp(14), dp(9), dp(14), dp(9));
        openBrowserBtn.setVisibility(View.GONE);
        openBrowserBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!verifyUrl.isEmpty()) {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(verifyUrl)));
                }
            }
        });
        errBtns.addView(openBrowserBtn);

        TextView retryBtn = tv("Retry", 12, Color.WHITE, true);
        retryBtn.setBackground(roundBg(ACCENT, 6, 0, 0));
        retryBtn.setPadding(dp(16), dp(9), dp(16), dp(9));
        LinearLayout.LayoutParams retLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        retLp.leftMargin = dp(8);
        retryBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (ep != null) startEpisode(ep, false); }
        });
        errBtns.addView(retryBtn, retLp);

        TextView backErr = tv("Back", 12, Color.WHITE, true);
        backErr.setBackground(roundBg(0xFF2B2B35, 6, 0, 0));
        backErr.setPadding(dp(16), dp(9), dp(16), dp(9));
        LinearLayout.LayoutParams beLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        beLp.leftMargin = dp(8);
        backErr.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onBackPressed(); }
        });
        errBtns.addView(backErr, beLp);
        errorBox.addView(errBtns);
        int errW = Math.min(dp(460), Math.max(dp(280), getResources().getDisplayMetrics().widthPixels - dp(32)));
        FrameLayout.LayoutParams eLp = new FrameLayout.LayoutParams(errW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        root.addView(errorBox, eLp);

        // Undo auto-skip toast
        undoPill = new LinearLayout(this);
        undoPill.setOrientation(LinearLayout.HORIZONTAL);
        undoPill.setBackground(roundBg(0xE6141418, 20, AMBER, 1));
        undoPill.setPadding(dp(14), dp(8), dp(14), dp(8));
        undoPill.setVisibility(View.GONE);
        undoPill.addView(tv("Skipped intro   ", 12, Color.WHITE, false));
        undoPill.addView(tv("Undo", 12, AMBER, true));
        undoPill.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (mp != null && prepared && undoTargetSec >= 0) {
                    mp.seekTo((int) Math.round(undoTargetSec * 1000));
                }
                undoTargetSec = -1;
                undoPill.setVisibility(View.GONE);
            }
        });
        FrameLayout.LayoutParams uLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
        uLp.leftMargin = dp(24);
        uLp.bottomMargin = dp(116);
        root.addView(undoPill, uLp);

        // Floating Skip Intro button
        skipIntroBtn = tv("Skip Intro", 13, Color.WHITE, true);
        skipIntroBtn.setBackground(roundBg(0xE6141418, 8, Color.WHITE, 1));
        skipIntroBtn.setPadding(dp(18), dp(11), dp(18), dp(11));
        skipIntroBtn.setVisibility(View.GONE);
        skipIntroBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { triggerSkipIntro(); }
        });
        FrameLayout.LayoutParams skLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        skLp.rightMargin = dp(24);
        skLp.bottomMargin = dp(116);
        root.addView(skipIntroBtn, skLp);

        // Next Episode Card
        nextCard = new LinearLayout(this);
        nextCard.setOrientation(LinearLayout.VERTICAL);
        nextCard.setBackground(roundBg(0xF5141418, 12, 0xFF3D3D4A, 1));
        nextCard.setPadding(dp(16), dp(12), dp(16), dp(12));
        nextCard.setVisibility(View.GONE);
        nextCountdownTv = tv("Next Episode in 8s", 11, ACCENT, true);
        nextCard.addView(nextCountdownTv);
        nextEpTv = tv("", 14, Color.WHITE, true);
        nextCard.addView(nextEpTv);
        nextTitleTv = tv("", 11, 0xFFB4B4BE, false);
        nextCard.addView(nextTitleTv);
        LinearLayout nBtns = new LinearLayout(this);
        nBtns.setOrientation(LinearLayout.HORIZONTAL);
        nBtns.setPadding(0, dp(8), 0, 0);
        TextView npBtn = tv("Play Now", 12, Color.WHITE, true);
        npBtn.setBackground(roundBg(ACCENT, 6, 0, 0));
        npBtn.setPadding(dp(14), dp(7), dp(14), dp(7));
        npBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                ui.removeCallbacks(countdownRunnable);
                nextCardActive = false;
                nextCard.setVisibility(View.GONE);
                playNextEpisode();
            }
        });
        nBtns.addView(npBtn);
        TextView ncBtn = tv("Cancel", 12, 0xFFB4B4BE, true);
        ncBtn.setBackground(roundBg(0xFF2B2B35, 6, 0, 0));
        ncBtn.setPadding(dp(14), dp(7), dp(14), dp(7));
        LinearLayout.LayoutParams ncLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ncLp.leftMargin = dp(8);
        ncBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                ui.removeCallbacks(countdownRunnable);
                nextCardActive = false;
                nextCardDismissed = true;
                nextCard.setVisibility(View.GONE);
            }
        });
        nBtns.addView(ncBtn, ncLp);
        nextCard.addView(nBtns);
        FrameLayout.LayoutParams ncardLp = new FrameLayout.LayoutParams(dp(290), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        ncardLp.rightMargin = dp(24);
        ncardLp.bottomMargin = dp(116);
        root.addView(nextCard, ncardLp);

        // Top HUD
        topHud = new LinearLayout(this);
        topHud.setOrientation(LinearLayout.HORIZONTAL);
        topHud.setGravity(Gravity.CENTER_VERTICAL);
        topHud.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xDD000000, 0x00000000}));
        topHud.setPadding(dp(16), dp(12), dp(16), dp(18));

        TextView backBtn = tv("←", 22, Color.WHITE, true);
        backBtn.setPadding(dp(12), dp(6), dp(14), dp(6));
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onBackPressed(); }
        });
        topHud.addView(backBtn);

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        subTitleTv = tv("", 11, 0xFFB4B4BE, true);
        titleTv = tv("", 15, Color.WHITE, true);
        titleTv.setMaxLines(1);
        titles.addView(subTitleTv);
        titles.addView(titleTv);
        topHud.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        streamChipTv = tv("", 10, Color.WHITE, true);
        streamChipTv.setBackground(roundBg(0xCC141418, 14, 0xFF3D3D4A, 1));
        streamChipTv.setPadding(dp(10), dp(4), dp(10), dp(4));
        topHud.addView(streamChipTv);

        pinBtn = tv("☆", 18, Color.WHITE, true);
        pinBtn.setPadding(dp(12), dp(6), dp(8), dp(6));
        pinBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (ep == null) return;
                boolean np = !db.isPinned(ep.episodeKey);
                db.setPinned(ep.episodeKey, np);
                updatePinUi(np);
                Toast.makeText(PlayerActivity.this, np ? "Pinned (won't auto-delete)" : "Will auto-delete on finish", Toast.LENGTH_SHORT).show();
            }
        });
        topHud.addView(pinBtn);
        root.addView(topHud, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Bottom HUD
        bottomHud = new LinearLayout(this);
        bottomHud.setOrientation(LinearLayout.VERTICAL);
        bottomHud.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xEE000000, 0xAA000000, 0x00000000}));
        bottomHud.setPadding(dp(20), dp(20), dp(20), dp(14));

        seekBar = new ChunkSeekBarView(this);
        seekBar.setListener(new ChunkSeekBarView.OnSeekListener() {
            @Override public void onSeek(double seconds) {
                if (mp != null && prepared) mp.seekTo((int) Math.round(seconds * 1000));
                lastPosSec = seconds;
                updateSubtitleDisplay(seconds);
                revealHud();
            }
            @Override public void onScrubChanged(boolean scrubbing) {
                isScrubbing = scrubbing;
                if (scrubbing) ui.removeCallbacks(hideHudRunnable);
                else revealHud();
            }
        });
        bottomHud.addView(seekBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(28)));

        LinearLayout ctl = new LinearLayout(this);
        ctl.setOrientation(LinearLayout.HORIZONTAL);
        ctl.setGravity(Gravity.CENTER_VERTICAL);
        ctl.setPadding(0, dp(4), 0, 0);

        playBtn = hudChip("❚❚", 14, 0x33FFFFFF, 0);
        playBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { togglePlayPause(); revealHud(); } });
        ctl.addView(playBtn);

        TextView rw = hudChip("-10s", 11, 0x22FFFFFF, 0);
        rw.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { seekDelta(-10); } });
        ctl.addView(rw);

        TextView ff = hudChip("+10s", 11, 0x22FFFFFF, 0);
        ff.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { seekDelta(10); } });
        ctl.addView(ff);

        TextView nxt = hudChip("Next ▸", 11, 0x22FFFFFF, 0);
        nxt.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { playNextEpisode(); } });
        ctl.addView(nxt);

        timeTv = tv("0:00 / 0:00", 12, Color.WHITE, false);
        timeTv.setPadding(dp(8), 0, dp(8), 0);
        ctl.addView(timeTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ccBtn = hudChip("CC", 11, 0x22FFFFFF, 0);
        ccBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { showSubtitleDialog(); } });
        ctl.addView(ccBtn);

        autoSkipPill = hudChip("Auto-Skip", 11, 0x22FFFFFF, 0);
        autoSkipPill.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean nv = !cachedAutoSkipIntro;
                db.putBool("auto_skip_intro", nv);
                cachedAutoSkipIntro = nv;
                updateAutoSkipUi();
                Toast.makeText(PlayerActivity.this, nv ? "Auto-Skip Intro ON" : "Auto-Skip Intro OFF", Toast.LENGTH_SHORT).show();
                revealHud();
            }
        });
        ctl.addView(autoSkipPill);

        TextView skipMenu = hudChip("Skip ▾", 11, 0x22FFFFFF, 0);
        skipMenu.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { showSkipRulesDialog(); } });
        ctl.addView(skipMenu);

        speedBtn = hudChip(db.getFloat("playback_rate", 1.0f) + "x", 11, 0x22FFFFFF, 0);
        speedBtn.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { showSpeedDialog(); } });
        ctl.addView(speedBtn);

        bottomHud.addView(ctl);
        root.addView(bottomHud, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        updateAutoSkipUi();
        setContentView(root);
    }

    private TextView makeSubtitleTextView() {
        TextView t = new TextView(this);
        t.setGravity(Gravity.CENTER);
        t.setTextColor(Color.WHITE);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setIncludeFontPadding(false);
        t.setVisibility(View.GONE);
        return t;
    }

    private void applySubtitleStyle() {
        int sp = db.getInt("subtitle_size", 22);
        boolean box = db.getBool("subtitle_bg_box", false);
        for (TextView t : new TextView[]{subTopTv, subBotTv}) {
            t.setTextSize(sp);
            if (box) {
                t.setBackground(roundBg(0xBF000000, 6, 0, 0));
                t.setPadding(dp(12), dp(5), dp(12), dp(5));
                t.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT);
            } else {
                t.setBackground(null);
                t.setPadding(dp(4), dp(2), dp(4), dp(2));
                t.setShadowLayer(9f, 0f, 2f, 0xFF000000);
            }
        }
    }

    private TextView hudChip(String label, float sp, int bgCol, int stroke) {
        TextView t = tv(label, sp, Color.WHITE, true);
        t.setBackground(roundBg(bgCol, 6, stroke, stroke != 0 ? 1 : 0));
        t.setPadding(dp(11), dp(7), dp(11), dp(7));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(6);
        t.setLayoutParams(lp);
        return t;
    }

    private void refreshCachedSettings() {
        cachedQuickSkipSec = db.getInt("quick_skip_seconds", 85);
        cachedAutoSkipIntro = db.getBool("auto_skip_intro", false);
        cachedAutoNextEnabled = db.getBool("auto_next_enabled", true);
        if (ep != null) activeSkipRule = db.getArcSkipRule(ep.arcSlug);
    }

    private void updateAutoSkipUi() {
        boolean on = cachedAutoSkipIntro;
        autoSkipPill.setText(on ? "Auto-Skip ON" : "Auto-Skip");
        autoSkipPill.setBackground(roundBg(on ? 0x55E50914 : 0x22FFFFFF, 6, on ? ACCENT : 0, on ? 1 : 0));
    }

    private void updatePinUi(boolean pinned) {
        pinBtn.setText(pinned ? "★" : "☆");
        pinBtn.setTextColor(pinned ? AMBER : Color.WHITE);
    }

    private void setHudVisible(boolean vis) {
        hudVisible = vis;
        topHud.setVisibility(vis ? View.VISIBLE : View.GONE);
        bottomHud.setVisibility(vis ? View.VISIBLE : View.GONE);
        FrameLayout.LayoutParams stLp = (FrameLayout.LayoutParams) subTopTv.getLayoutParams();
        stLp.topMargin = vis ? dp(68) : dp(22);
        subTopTv.setLayoutParams(stLp);
        FrameLayout.LayoutParams sbLp = (FrameLayout.LayoutParams) subBotTv.getLayoutParams();
        sbLp.bottomMargin = vis ? dp(104) : dp(26);
        subBotTv.setLayoutParams(sbLp);
    }

    private void revealHud() {
        setHudVisible(true);
        ui.removeCallbacks(hideHudRunnable);
        ui.postDelayed(hideHudRunnable, 3200);
    }

    // ---------- Episode Loading ----------
    private void startEpisode(final Models.Episode episode, final boolean startAtZero) {
        ui.removeCallbacks(countdownRunnable);
        ui.removeCallbacks(hideUndoRunnable);
        if (ep != null && !ep.episodeKey.equals(episode.episodeKey)) {
            saveCurrentProgress(false);
        }
        releasePlayer();
        flushAutoDeletes(episode.episodeKey);

        this.ep = episode;
        this.playSeq++;
        final int req = this.playSeq;
        state.activePlaybackKey = episode.episodeKey;
        db.putString("last_selected_episode_key", episode.episodeKey);
        refreshCachedSettings();

        autoSkippedThisEp = false;
        undoTargetSec = -1.0;
        nextCardShownForEp = false;
        nextCardDismissed = false;
        nextCardActive = false;
        preloadedNext = false;
        ended = false;
        verifyUrl = "";
        lastPosSec = 0.0;
        durationSec = episode.durationSec;

        Models.Progress saved = db.getProgress(episode.episodeKey);
        pendingStartSec = (!startAtZero && saved != null && !saved.completed && saved.positionSec > 3.0) ? saved.positionSec : 0.0;

        subTitleTv.setText(episode.arcTitle + "  ·  Episode " + episode.episodeNum + "  ·  " + episode.sourceLabel);
        titleTv.setText(episode.title);
        updatePinUi(db.isPinned(episode.episodeKey));
        loadingBox.setVisibility(View.VISIBLE);
        loadingTitleTv.setText("Preparing stream & MP4 index...");
        loadingStatsTv.setText("");
        errorBox.setVisibility(View.GONE);
        nextCard.setVisibility(View.GONE);
        undoPill.setVisibility(View.GONE);
        skipIntroBtn.setVisibility(View.GONE);
        revealHud();

        prepareSubtitles(episode);

        final String apiKey = db.getString("pixeldrain_api_key", "");
        bg.execute(new Runnable() {
            @Override public void run() {
                try {
                    Models.ResolvedLink info = CatalogClient.resolveStreamSource(db, episode, apiKey, false);
                    final SparseStream s = state.getOrCreateStream(PlayerActivity.this, db, episode, info);
                    try {
                        s.bootstrap();
                    } catch (Exception be) {
                        if ("onepace".equals(episode.source) && !episode.goHref.isEmpty()) {
                            db.clearResolvedLink(episode.goHref);
                            info = CatalogClient.resolveStreamSource(db, episode, apiKey, true);
                            final SparseStream s2 = state.getOrCreateStream(PlayerActivity.this, db, episode, info);
                            s2.bootstrap();
                            finishBootstrap(req, episode.episodeKey, s2);
                            return;
                        }
                        throw be;
                    }
                    finishBootstrap(req, episode.episodeKey, s);
                } catch (final Models.VerificationRequiredException ve) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (req != playSeq) return;
                            showError(ve.getMessage(), ve.verifyUrl);
                        }
                    });
                } catch (final Exception ex) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (req != playSeq) return;
                            showError(ex.getMessage() == null ? "Stream failed" : ex.getMessage(), "");
                        }
                    });
                }
            }
        });
    }

    private void finishBootstrap(final int req, final String epKey, final SparseStream s) throws Exception {
        final String localUrl = LocalRangeServer.get().register(s);
        ui.post(new Runnable() {
            @Override public void run() {
                if (req != playSeq) return;
                activeStream = s;
                pendingStreamUrl = localUrl;
                if (surfaceReady) beginMediaPlayer();
            }
        });
    }

    private void showError(String message, String vUrl) {
        loadingBox.setVisibility(View.GONE);
        errorBox.setVisibility(View.VISIBLE);
        verifyUrl = vUrl == null ? "" : vUrl;
        boolean isVerify = !verifyUrl.isEmpty();
        errTitleTv.setText(isVerify ? "Browser verification needed" : "Could not start episode");
        errBodyTv.setText(message);
        openBrowserBtn.setVisibility(isVerify ? View.VISIBLE : View.GONE);
        manualLinkRow.setVisibility(isVerify ? View.VISIBLE : View.GONE);
        setHudVisible(true);
    }

    private void submitManualLink(final String pasted) {
        if (ep == null || pasted.trim().isEmpty()) return;
        final String apiKey = db.getString("pixeldrain_api_key", "");
        bg.execute(new Runnable() {
            @Override public void run() {
                try {
                    CatalogClient.saveManualPixeldrainLink(db, ep, pasted, apiKey);
                    ui.post(new Runnable() {
                        @Override public void run() {
                            Toast.makeText(PlayerActivity.this, "Saved link — starting episode...", Toast.LENGTH_SHORT).show();
                            startEpisode(ep, false);
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            Toast.makeText(PlayerActivity.this, e.getMessage(), Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        });
    }

    private void beginMediaPlayer() {
        if (pendingStreamUrl.isEmpty() || !surfaceReady) return;
        final String url = pendingStreamUrl;
        pendingStreamUrl = "";
        try {
            mp = new MediaPlayer();
            mp.setDisplay(surfaceHolder);
            mp.setScreenOnWhilePlaying(true);
            mp.setDataSource(url);
            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override public void onPrepared(MediaPlayer m) {
                    if (m != mp) return;
                    prepared = true;
                    durationSec = m.getDuration() / 1000.0;
                    videoW = m.getVideoWidth();
                    videoH = m.getVideoHeight();
                    fitVideoAspect(videoW, videoH);
                    applyPlaybackSpeed(db.getFloat("playback_rate", 1.0f));
                    if (pendingStartSec > 2.0) {
                        m.seekTo((int) Math.round(pendingStartSec * 1000));
                        pendingStartSec = 0.0;
                    }
                    loadingBox.setVisibility(View.GONE);
                    m.start();
                    playBtn.setText("❚❚");
                    revealHud();
                }
            });
            mp.setOnVideoSizeChangedListener(new MediaPlayer.OnVideoSizeChangedListener() {
                @Override public void onVideoSizeChanged(MediaPlayer m, int w, int h) {
                    if (m != mp) return;
                    videoW = w;
                    videoH = h;
                    fitVideoAspect(w, h);
                }
            });
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(MediaPlayer m) {
                    if (m != mp) return;
                    ended = true;
                    playBtn.setText("▶");
                    saveCurrentProgress(true);
                    showNextEpisodeCard(true);
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override public boolean onError(MediaPlayer m, int what, int extra) {
                    if (m != mp) return true;
                    showError("Media playback error (" + what + "/" + extra + ")", "");
                    return true;
                }
            });
            mp.prepareAsync();
        } catch (Exception e) {
            showError("Could not initialize video player: " + e.getMessage(), "");
        }
    }

    private void fitVideoAspect(int vw, int vh) {
        if (vw <= 0 || vh <= 0 || root.getWidth() <= 0 || root.getHeight() <= 0) return;
        float rw = root.getWidth(), rh = root.getHeight();
        float vAspect = (float) vw / vh;
        float sAspect = rw / rh;
        int w, h;
        if (vAspect > sAspect) { w = (int) rw; h = (int) (rw / vAspect); }
        else { h = (int) rh; w = (int) (rh * vAspect); }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h, Gravity.CENTER);
        surfaceView.setLayoutParams(lp);
    }

    private void releasePlayer() {
        prepared = false;
        videoW = 0;
        videoH = 0;
        if (mp != null) {
            MediaPlayer old = mp;
            mp = null;
            try { old.setDisplay(null); } catch (Exception ignored) {}
            try { old.reset(); } catch (Exception ignored) {}
            try { old.release(); } catch (Exception ignored) {}
        }
    }

    private boolean isPlayingSafe() {
        try { return mp != null && prepared && mp.isPlaying(); } catch (Exception e) { return false; }
    }

    private void togglePlayPause() {
        if (!prepared || mp == null) return;
        if (isPlayingSafe()) { mp.pause(); playBtn.setText("▶"); saveCurrentProgress(false); }
        else { mp.start(); playBtn.setText("❚❚"); }
    }

    private void seekDelta(double deltaSec) {
        if (!prepared || mp == null) return;
        double target = Math.max(0.0, Math.min(durationSec, lastPosSec + deltaSec));
        mp.seekTo((int) Math.round(target * 1000));
        lastPosSec = target;
        updateSubtitleDisplay(target);
        revealHud();
    }

    private void applyPlaybackSpeed(float rate) {
        if (Build.VERSION.SDK_INT >= 23 && mp != null && prepared) {
            try {
                PlaybackParams pp = mp.getPlaybackParams();
                pp.setSpeed(rate);
                mp.setPlaybackParams(pp);
            } catch (Exception ignored) {}
        }
        speedBtn.setText(rate + "x");
    }

    // ---------- Tick loop: progress, subtitles, auto-skip, single Next Episode ----------
    private void onTick() {
        if (activeStream != null) {
            int pct = (int) Math.round(activeStream.progressFraction() * 100);
            String chip = activeStream.complete ? "Cached 100%"
                    : ("Streaming " + pct + "% · " + Models.formatBytes(activeStream.speedBps) + "/s");
            streamChipTv.setText(chip);
            loadingChunkBar.setRanges(activeStream.normalizedRanges(), activeStream.complete);
            if (activeStream.totalSize > 0) {
                loadingStatsTv.setText(Models.formatBytes(activeStream.downloadedBytes()) + " / " + Models.formatBytes(activeStream.totalSize));
            }
        }

        if (!prepared || mp == null || ep == null) return;
        double pos = lastPosSec;
        try {
            if (!isScrubbing) pos = mp.getCurrentPosition() / 1000.0;
            if (mp.getDuration() > 0) durationSec = mp.getDuration() / 1000.0;
        } catch (Exception ignored) {}
        lastPosSec = pos;

        Models.SkipRule rule = activeSkipRule;
        boolean exactIntro = rule.introEnd != null && rule.introEnd > (rule.introStart == null ? 0 : rule.introStart) + 3.0;
        double iStart = rule.introStart == null ? 0.0 : rule.introStart;
        double iEnd = rule.introEnd == null ? 0.0 : rule.introEnd;
        double quickJump = rule.quickSkipSeconds != null ? rule.quickSkipSeconds : cachedQuickSkipSec;
        double oStart = rule.outroStart != null ? rule.outroStart : -1.0;

        float[][] ranges = activeStream != null ? activeStream.normalizedRanges() : new float[0][0];
        seekBar.setState(pos, durationSec, ranges, exactIntro ? iStart : -1, exactIntro ? iEnd : -1, oStart);
        timeTv.setText(Models.formatTime(pos) + " / " + Models.formatTime(durationSec));
        updateSubtitleDisplay(pos);

        // Save progress periodically
        long now = System.currentTimeMillis();
        if (now - lastProgressSaveMs >= 2500 && durationSec > 1.0) {
            lastProgressSaveMs = now;
            saveCurrentProgress(ended);
        }

        // Pre-load next episode at 72%
        if (!preloadedNext && durationSec > 10 && (pos / durationSec) >= 0.72) {
            preloadedNext = true;
            preloadNextEpisode();
        }

        boolean inExactIntro = exactIntro && pos >= iStart && pos < iEnd - 2.0;
        boolean inFallbackWindow = !exactIntro && durationSec > 180 && pos >= 0 && pos <= 210;
        skipIntroBtn.setVisibility((!nextCardActive && !autoSkippedThisEp && (inExactIntro || inFallbackWindow)) ? View.VISIBLE : View.GONE);
        skipIntroBtn.setText(exactIntro ? "Skip Intro" : ("Skip Intro (+" + (int) Math.round(quickJump) + "s)"));

        // Auto-skip intros without pressing
        if (cachedAutoSkipIntro && !autoSkippedThisEp && isPlayingSafe() && durationSec > 1.0) {
            if (inExactIntro) {
                autoSkippedThisEp = true;
                undoTargetSec = pos;
                mp.seekTo((int) Math.round(iEnd * 1000));
                showUndo();
            } else if (!exactIntro && durationSec > 300 && pos >= 1.5 && pos <= 12.0) {
                autoSkippedThisEp = true;
                undoTargetSec = pos;
                mp.seekTo((int) Math.round(Math.min(durationSec - 5, pos + quickJump) * 1000));
                showUndo();
            }
        }

        // Show Next Episode card early ONLY if explicit outroStart marked (no bogus fallback popup!)
        if (oStart > 60 && oStart < durationSec && pos >= oStart && !nextCardShownForEp && !nextCardDismissed) {
            showNextEpisodeCard(false);
        }
    }

    private void showUndo() {
        undoPill.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideUndoRunnable);
        ui.postDelayed(hideUndoRunnable, 7500);
    }

    private void triggerSkipIntro() {
        if (mp == null || !prepared || ep == null) return;
        autoSkippedThisEp = true;
        Models.SkipRule rule = activeSkipRule;
        boolean exact = rule.introEnd != null && rule.introEnd > lastPosSec;
        undoTargetSec = lastPosSec;
        double target = exact ? rule.introEnd
                : Math.min(durationSec - 5, lastPosSec + (rule.quickSkipSeconds != null ? rule.quickSkipSeconds : cachedQuickSkipSec));
        mp.seekTo((int) Math.round(Math.max(0, target) * 1000));
        skipIntroBtn.setVisibility(View.GONE);
        showUndo();
        revealHud();
    }

    private void showNextEpisodeCard(boolean isEndOfMedia) {
        if (nextCardShownForEp || nextCardDismissed || ep == null) return;
        Models.Episode nxt = state.findNextEpisode(db, ep.episodeKey);
        if (nxt == null) return;
        nextCardShownForEp = true;
        nextCardActive = true;
        nextCountdown = Math.max(3, db.getInt("auto_next_countdown", 8));
        nextCountdownTv.setText(cachedAutoNextEnabled
                ? ("Next Episode in " + nextCountdown + "s") : "Up Next");
        nextEpTv.setText(nxt.arcTitle + " · Ep " + nxt.episodeNum);
        nextTitleTv.setText(nxt.title);
        nextCard.setVisibility(View.VISIBLE);
        if (cachedAutoNextEnabled && (isEndOfMedia || isPlayingSafe())) {
            ui.removeCallbacks(countdownRunnable);
            ui.postDelayed(countdownRunnable, 1000);
        }
    }

    private void playNextEpisode() {
        if (ep == null) return;
        Models.Episode nxt = state.findNextEpisode(db, ep.episodeKey);
        if (nxt == null) { Toast.makeText(this, "End of available episodes!", Toast.LENGTH_SHORT).show(); return; }
        startEpisode(nxt, true);
    }

    private void preloadNextEpisode() {
        if (ep == null) return;
        final Models.Episode nxt = state.findNextEpisode(db, ep.episodeKey);
        if (nxt == null) return;
        final String apiKey = db.getString("pixeldrain_api_key", "");
        bg.execute(new Runnable() {
            @Override public void run() {
                try {
                    Models.ResolvedLink info = CatalogClient.resolveStreamSource(db, nxt, apiKey, false);
                    SparseStream s = state.getOrCreateStream(PlayerActivity.this, db, nxt, info);
                    s.bootstrap();
                } catch (Exception ignored) {}
            }
        });
    }

    private void saveCurrentProgress(boolean forceComplete) {
        if (ep == null || durationSec <= 1.0) return;
        boolean done = forceComplete || ended || (lastPosSec / durationSec) >= 0.94;
        db.saveProgress(ep.episodeKey, ep.arcSlug, ep.source, ep.episodeNum, ep.title,
                done ? durationSec : lastPosSec, durationSec, done);
        if (done && db.getBool("auto_delete_finished", true) && !db.isPinned(ep.episodeKey)) {
            if (!pendingAutoDeletes.contains(ep.episodeKey)) pendingAutoDeletes.add(ep.episodeKey);
        }
    }

    private void flushAutoDeletes(final String excludeKey) {
        if (!db.getBool("auto_delete_finished", true)) { pendingAutoDeletes.clear(); return; }
        final List<String> remove = new ArrayList<>();
        for (String k : pendingAutoDeletes) {
            if (!k.equals(excludeKey) && !db.isPinned(k)) remove.add(k);
        }
        pendingAutoDeletes.clear();
        if (remove.isEmpty()) return;
        bg.execute(new Runnable() {
            @Override public void run() {
                try { Thread.sleep(250); } catch (InterruptedException ignored) {}
                long freed = 0L;
                for (String k : remove) freed += state.deleteStreamAndFiles(PlayerActivity.this, k);
                if (freed > 0) {
                    final long f = freed;
                    ui.post(new Runnable() {
                        @Override public void run() {
                            Toast.makeText(PlayerActivity.this, "Auto-deleted finished episode (" + Models.formatBytes(f) + " freed)", Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        });
    }

    // ---------- Subtitles ----------
    private void prepareSubtitles(final Models.Episode episode) {
        subTracks = SubtitleEngine.availableTracks(db, episode.arcSlug, episode.episodeNum, episode.source);
        Models.SubtitlePref pref = db.getSubtitlePref(episode.episodeKey);
        subOffsetSec = pref.offsetSec;
        clearSubCues();

        String chosen = "off";
        if ("off".equals(pref.trackId)) chosen = "off";
        else if (!pref.trackId.isEmpty() && hasTrack(pref.trackId)) chosen = pref.trackId;
        else if (db.getBool("subtitles_enabled", true) && !subTracks.isEmpty()) {
            if (db.getBool("subtitle_prefer_cc", true) && hasTrack("en_cc")) chosen = "en_cc";
            else if (hasTrack("en_sub")) chosen = "en_sub";
            else chosen = subTracks.get(0).id;
        }
        loadSubtitleTrack(chosen, false);

        if (subTracks.isEmpty()) {
            bg.execute(new Runnable() {
                @Override public void run() {
                    try {
                        SubtitleEngine.refreshIndexIfNeeded(db, false);
                        ui.post(new Runnable() {
                            @Override public void run() {
                                if (ep != null && ep.episodeKey.equals(episode.episodeKey)) {
                                    prepareSubtitles(ep);
                                }
                            }
                        });
                    } catch (Exception ignored) {}
                }
            });
        }
    }

    private boolean hasTrack(String id) {
        for (Models.SubtitleTrack t : subTracks) if (t.id.equals(id)) return true;
        return false;
    }

    private void clearSubCues() {
        subCues = new ArrayList<>();
        subStarts = new double[0];
        subMaxEnds = new double[0];
        lastTopHtml = "";
        lastBotHtml = "";
        subTopTv.setVisibility(View.GONE);
        subBotTv.setVisibility(View.GONE);
    }

    private void loadSubtitleTrack(final String trackId, boolean persist) {
        activeSubTrackId = trackId;
        if (persist && ep != null) db.saveSubtitlePref(ep.episodeKey, subOffsetSec, trackId);
        ccBtn.setBackground(roundBg(!"off".equals(trackId) ? 0x55E50914 : 0x22FFFFFF, 6, !"off".equals(trackId) ? ACCENT : 0, !"off".equals(trackId) ? 1 : 0));
        if ("off".equals(trackId)) { clearSubCues(); return; }

        Models.SubtitleTrack match = null;
        for (Models.SubtitleTrack t : subTracks) if (t.id.equals(trackId)) { match = t; break; }
        if (match == null) { clearSubCues(); return; }

        final String repoPath = match.repoPath;
        final String epKey = ep.episodeKey;
        subReqSeq++;
        final int req = subReqSeq;
        bg.execute(new Runnable() {
            @Override public void run() {
                try {
                    final List<Models.SubtitleCue> cues = SubtitleEngine.fetchAndParse(PlayerActivity.this, repoPath);
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (req != subReqSeq || ep == null || !ep.episodeKey.equals(epKey)) return;
                            if (cues.isEmpty() && "en_cc".equals(trackId) && hasTrack("en_sub")) {
                                loadSubtitleTrack("en_sub", false);
                                return;
                            }
                            setLoadedCues(cues);
                        }
                    });
                } catch (Exception e) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (req != subReqSeq) return;
                            if ("en_cc".equals(trackId) && hasTrack("en_sub")) {
                                loadSubtitleTrack("en_sub", false);
                                Toast.makeText(PlayerActivity.this, "Switched to English Subs", Toast.LENGTH_SHORT).show();
                            }
                        }
                    });
                }
            }
        });
    }

    private void setLoadedCues(List<Models.SubtitleCue> cues) {
        subCues = cues;
        subStarts = new double[cues.size()];
        subMaxEnds = new double[cues.size()];
        double run = 0.0;
        for (int i = 0; i < cues.size(); i++) {
            subStarts[i] = cues.get(i).start;
            if (cues.get(i).end > run) run = cues.get(i).end;
            subMaxEnds[i] = run;
        }
        updateSubtitleDisplay(lastPosSec);
    }

    private void updateSubtitleDisplay(double posSec) {
        if ("off".equals(activeSubTrackId) || subCues.isEmpty()) return;
        double t = posSec - subOffsetSec;
        int lo = 0, hi = subStarts.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (subStarts[mid] <= t) lo = mid + 1;
            else hi = mid;
        }
        int idx = lo - 1;
        StringBuilder topSb = new StringBuilder();
        StringBuilder botSb = new StringBuilder();
        while (idx >= 0 && subMaxEnds[idx] >= t) {
            Models.SubtitleCue c = subCues.get(idx);
            if (c.start <= t && t <= c.end) {
                StringBuilder target = c.top ? topSb : botSb;
                if (target.length() > 0) target.insert(0, "<br/>");
                target.insert(0, c.htmlText);
            }
            idx--;
        }
        String nt = topSb.toString(), nb = botSb.toString();
        if (!nt.equals(lastTopHtml)) {
            lastTopHtml = nt;
            subTopTv.setText(nt.isEmpty() ? "" : Html.fromHtml(nt, Html.FROM_HTML_MODE_LEGACY));
            subTopTv.setVisibility(nt.isEmpty() ? View.GONE : View.VISIBLE);
        }
        if (!nb.equals(lastBotHtml)) {
            lastBotHtml = nb;
            subBotTv.setText(nb.isEmpty() ? "" : Html.fromHtml(nb, Html.FROM_HTML_MODE_LEGACY));
            subBotTv.setVisibility(nb.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    // ---------- Dialogs ----------
    private void showSubtitleDialog() {
        List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        labels.add(("off".equals(activeSubTrackId) ? "✓  " : "") + "Off");
        actions.add(new Runnable() { @Override public void run() { loadSubtitleTrack("off", true); } });
        for (final Models.SubtitleTrack t : subTracks) {
            labels.add((t.id.equals(activeSubTrackId) ? "✓  " : "") + t.label);
            actions.add(new Runnable() { @Override public void run() { loadSubtitleTrack(t.id, true); } });
        }
        labels.add("Load local .ass / .srt / .vtt...");
        actions.add(new Runnable() {
            @Override public void run() {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                startActivityForResult(i, REQ_LOCAL_SUB);
            }
        });
        labels.add(String.format(Locale.US, "Sync −0.5s (now %+.1fs)", subOffsetSec));
        actions.add(new Runnable() { @Override public void run() { nudgeSub(-0.5); } });
        labels.add(String.format(Locale.US, "Sync +0.5s (now %+.1fs)", subOffsetSec));
        actions.add(new Runnable() { @Override public void run() { nudgeSub(0.5); } });
        labels.add("Reset Sync (0.0s)");
        actions.add(new Runnable() { @Override public void run() { subOffsetSec = 0; if (ep != null) db.saveSubtitlePref(ep.episodeKey, 0, activeSubTrackId); updateSubtitleDisplay(lastPosSec); } });
        labels.add("Toggle Dark Box");
        actions.add(new Runnable() { @Override public void run() { db.putBool("subtitle_bg_box", !db.getBool("subtitle_bg_box", false)); applySubtitleStyle(); } });
        labels.add("Size: Small / Medium / Large / XL");
        actions.add(new Runnable() {
            @Override public void run() {
                int cur = db.getInt("subtitle_size", 22);
                int next = cur < 22 ? 22 : (cur < 26 ? 26 : (cur < 32 ? 32 : 18));
                db.putInt("subtitle_size", next);
                applySubtitleStyle();
                Toast.makeText(PlayerActivity.this, "Subtitle size: " + next + "sp", Toast.LENGTH_SHORT).show();
            }
        });
        new AlertDialog.Builder(this).setTitle("Subtitles")
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { actions.get(w).run(); }
                }).show();
    }

    private void nudgeSub(double delta) {
        subOffsetSec = Math.round((subOffsetSec + delta) * 100.0) / 100.0;
        if (ep != null) db.saveSubtitlePref(ep.episodeKey, subOffsetSec, activeSubTrackId);
        updateSubtitleDisplay(lastPosSec);
        Toast.makeText(this, String.format(Locale.US, "Subtitle sync: %+.1fs", subOffsetSec), Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_LOCAL_SUB && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final Uri uri = data.getData();
            bg.execute(new Runnable() {
                @Override public void run() {
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        if (in == null) return;
                        final List<Models.SubtitleCue> cues = SubtitleEngine.parseStream(in, uri.toString());
                        ui.post(new Runnable() {
                            @Override public void run() {
                                activeSubTrackId = "external";
                                setLoadedCues(cues);
                                Toast.makeText(PlayerActivity.this, "Loaded " + cues.size() + " subtitle cues", Toast.LENGTH_SHORT).show();
                            }
                        });
                    } catch (final Exception e) {
                        ui.post(new Runnable() {
                            @Override public void run() {
                                Toast.makeText(PlayerActivity.this, "Could not read subtitle: " + e.getMessage(), Toast.LENGTH_LONG).show();
                            }
                        });
                    }
                }
            });
        }
    }

    private void showSkipRulesDialog() {
        if (ep == null) return;
        final Models.SkipRule r = db.getArcSkipRule(ep.arcSlug);
        String[] items = new String[]{
                "Mark Intro Start (" + Models.formatTime(lastPosSec) + ")",
                "Mark Intro End (" + Models.formatTime(lastPosSec) + ")",
                "Mark Outro Start (" + Models.formatTime(lastPosSec) + ")",
                "Clear Arc Skip Rules"
        };
        new AlertDialog.Builder(this).setTitle("Arc Intro / Outro Markers").setItems(items, new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface d, int which) {
                if (which == 0) { r.introStart = lastPosSec; db.saveArcSkipRule(ep.arcSlug, r); }
                else if (which == 1) {
                    if (r.introStart == null || r.introStart >= lastPosSec) {
                        r.introStart = Math.max(0.0, lastPosSec - db.getInt("quick_skip_seconds", 85));
                    }
                    r.introEnd = lastPosSec;
                    db.saveArcSkipRule(ep.arcSlug, r);
                } else if (which == 2) { r.outroStart = lastPosSec; db.saveArcSkipRule(ep.arcSlug, r); }
                else db.clearArcSkipRule(ep.arcSlug);
                activeSkipRule = db.getArcSkipRule(ep.arcSlug);
                Toast.makeText(PlayerActivity.this, "Updated arc skip markers", Toast.LENGTH_SHORT).show();
            }
        }).show();
    }

    private void showSpeedDialog() {
        final float[] rates = new float[]{0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f};
        String[] labels = new String[]{"0.75x", "1.0x", "1.25x", "1.5x", "1.75x", "2.0x"};
        new AlertDialog.Builder(this).setTitle("Playback Speed").setItems(labels, new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface d, int w) {
                db.putFloat("playback_rate", rates[w]);
                applyPlaybackSpeed(rates[w]);
            }
        }).show();
    }

    // ---------- Hardware / Quest / Keyboard keys ----------
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_SPACE || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            togglePlayPause(); revealHud(); return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
            seekDelta(10); return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_MEDIA_REWIND) {
            seekDelta(-10); return true;
        }
        if (keyCode == KeyEvent.KEYCODE_C) {
            loadSubtitleTrack("off".equals(activeSubTrackId) ? (hasTrack("en_cc") ? "en_cc" : (hasTrack("en_sub") ? "en_sub" : "off")) : "off", true);
            revealHud(); return true;
        }
        if (keyCode == KeyEvent.KEYCODE_S) { triggerSkipIntro(); return true; }
        if (keyCode == KeyEvent.KEYCODE_N) { playNextEpisode(); return true; }
        return super.onKeyDown(keyCode, event);
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        if (mp != null) {
            try { mp.setDisplay(holder); } catch (Exception ignored) {}
        } else if (!pendingStreamUrl.isEmpty()) {
            beginMediaPlayer();
        }
    }
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}
    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        if (mp != null) {
            try {
                if (prepared && mp.isPlaying()) {
                    mp.pause();
                    playBtn.setText("▶");
                }
            } catch (Exception ignored) {}
            try { mp.setDisplay(null); } catch (Exception ignored) {}
        }
    }
}
