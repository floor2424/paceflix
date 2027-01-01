package io.github.paceflix;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int BG = 0xFF08080A;
    private static final int SURFACE = 0xFF121217;
    private static final int BORDER = 0xFF24242E;
    private static final int BORDER_STRONG = 0xFF343442;
    private static final int ACCENT = 0xFFE50914;
    private static final int TEXT_PRIMARY = 0xFFF5F5F7;
    private static final int TEXT_SECONDARY = 0xFFB4B8C4;
    private static final int TEXT_MUTED = 0xFF7E8290;
    private static final int GREEN = 0xFF10B981;
    private static final int BLUE = 0xFF3B82F6;
    private static final int AMBER = 0xFFF59E0B;

    private PaceDb db;
    private AppState state;
    private final ExecutorService bgPool = Executors.newCachedThreadPool();

    private FrameLayout rootFrame;
    private LinearLayout contentHost;
    private LinearLayout navRow;
    private ScrollView mainScroll;
    private EditText searchBox;
    private TextView statusText;

    private String currentView = "home"; // home | normal_op | manga | arc | downloads | settings
    private String selectedArcSlug = "";
    private String activeFilter = "all";
    private String searchQuery = "";
    private boolean syncing = false;
    private final Set<String> muhnLoadingSlugs = new java.util.HashSet<>();
    private final Map<String, String> muhnLoadErrors = new java.util.HashMap<>();
    private final Map<String, String> continueActionLabels = new java.util.HashMap<>();

    // Normal One Piece (animesuge.cz) state
    private NormalOnePieceClient.CatalogBundle nopBundle;
    private String nopSelectedRange = "";
    private String nopSearch = "";
    private String nopAudioMode = "dub";
    private boolean nopLoading = false;
    private String nopError = "";

    // One Piece Manga (atsu.moe/manga/sVC2A) state
    private MangaClient.CatalogBundle mangaBundle;
    private String mangaSelectedRange = "";
    private String mangaSearch = "";
    private boolean mangaSortAsc = true;
    private boolean mangaLoading = false;
    private String mangaError = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        db = PaceDb.get(this);
        state = AppState.get();
        state.arcs = CatalogClient.loadCachedOnePace(db);
        state.rebuildIndexes(db);
        nopAudioMode = db.getString("normal_op_audio_mode", "dub");
        nopBundle = NormalOnePieceClient.loadCached(db);
        mangaBundle = MangaClient.loadCached(db);

        buildShell();
        renderCurrentView();
        syncCatalog(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (state != null && db != null) {
            state.rebuildIndexes(db);
            renderCurrentView();
        }
    }

    @Override
    protected void onDestroy() {
        bgPool.shutdown();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (!"home".equals(currentView)) {
            currentView = "home";
            state.selectedArcModeOverride = "";
            renderCurrentView();
            return;
        }
        super.onBackPressed();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable roundBg(int fill, int radiusDp, int strokeColor, int strokeDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) gd.setStroke(dp(strokeDp), strokeColor);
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

    private void buildShell() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(BG);
        outer.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                if (Build.VERSION.SDK_INT >= 30) {
                    Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                    v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                } else {
                    v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                            insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
                }
                return insets;
            }
        });

        // Top Netflix-style Frosted Pill Navigation Bar
        HorizontalScrollView navScroll = new HorizontalScrollView(this);
        navScroll.setHorizontalScrollBarEnabled(false);
        navScroll.setBackgroundColor(0xF508080A);
        LinearLayout nav = new LinearLayout(this);
        navRow = nav;
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.setPadding(dp(18), dp(10), dp(18), dp(10));

        TextView brand = tv("PACEFLIX", 20, ACCENT, true);
        brand.setPadding(0, 0, dp(16), 0);
        brand.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                searchQuery = "";
                activeFilter = "all";
                if (searchBox != null) searchBox.setText("");
                currentView = "home";
                renderCurrentView();
            }
        });
        nav.addView(brand);

        nav.addView(navBtn("Home", "home", "all"));
        nav.addView(navBtn("One Piece", "normal_op", ""));
        nav.addView(navBtn("One Pace", "home", "onepace"));
        nav.addView(navBtn("Muhn Pace", "home", "muhn"));
        nav.addView(navBtn("Manga", "manga", ""));
        nav.addView(navBtn("Cache", "downloads", ""));
        nav.addView(navBtn("Settings", "settings", ""));

        searchBox = new EditText(this);
        searchBox.setHint("Search arcs...");
        searchBox.setHintTextColor(TEXT_MUTED);
        searchBox.setTextColor(TEXT_PRIMARY);
        searchBox.setTextSize(13);
        searchBox.setSingleLine(true);
        searchBox.setBackground(roundBg(0x26FFFFFF, 20, 0x33FFFFFF, 1));
        searchBox.setPadding(dp(14), dp(7), dp(14), dp(7));
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(dp(190), ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.leftMargin = dp(16);
        nav.addView(searchBox, sLp);
        searchBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                String q = s.toString();
                if (!q.equals(searchQuery)) {
                    searchQuery = q;
                    if (!q.isEmpty() && !"home".equals(currentView)) currentView = "home";
                    renderCurrentView();
                }
            }
        });

        TextView refreshBtn = tv("↻ Refresh", 12, TEXT_PRIMARY, true);
        refreshBtn.setBackground(roundBg(SURFACE, 18, BORDER_STRONG, 1));
        refreshBtn.setPadding(dp(14), dp(7), dp(14), dp(7));
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.leftMargin = dp(10);
        refreshBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { syncCatalog(true); }
        });
        nav.addView(refreshBtn, rLp);

        statusText = tv("", 11, TEXT_MUTED, false);
        statusText.setPadding(dp(12), 0, 0, 0);
        nav.addView(statusText);

        navScroll.addView(nav);
        outer.addView(navScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View divider = new View(this);
        divider.setBackgroundColor(BORDER);
        outer.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        rootFrame = new FrameLayout(this);
        mainScroll = new ScrollView(this);
        mainScroll.setFillViewport(true);
        contentHost = new LinearLayout(this);
        contentHost.setOrientation(LinearLayout.VERTICAL);
        contentHost.setPadding(0, 0, 0, dp(36));
        mainScroll.addView(contentHost, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        rootFrame.addView(mainScroll);
        outer.addView(rootFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(outer);
    }

    private TextView navBtn(String label, final String target, final String filter) {
        TextView b = tv(label, 12, TEXT_SECONDARY, true);
        b.setTag(target + "|" + filter);
        b.setPadding(dp(12), dp(7), dp(12), dp(7));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(2);
        b.setLayoutParams(lp);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                currentView = target;
                if ("home".equals(target)) activeFilter = filter;
                state.selectedArcModeOverride = "";
                if (mainScroll != null) mainScroll.scrollTo(0, 0);
                renderCurrentView();
                if ("normal_op".equals(target) && (nopBundle == null || nopBundle.episodes.isEmpty())) {
                    loadNormalOpAsync(false);
                } else if ("manga".equals(target) && (mangaBundle == null || mangaBundle.chapters.isEmpty())) {
                    loadMangaAsync(false);
                }
            }
        });
        return b;
    }

    private void updateNavHighlight() {
        if (navRow == null) return;
        for (int i = 0; i < navRow.getChildCount(); i++) {
            View child = navRow.getChildAt(i);
            Object tag = child.getTag();
            if (!(tag instanceof String) || !(child instanceof TextView)) continue;
            String[] parts = ((String) tag).split("\\|", -1);
            String tView = parts[0];
            String tFlt = parts.length > 1 ? parts[1] : "";
            boolean active;
            if ("home".equals(tView)) {
                active = ("home".equals(currentView) || "arc".equals(currentView)) && activeFilter.equals(tFlt);
            } else {
                active = currentView.equals(tView);
            }
            TextView tv = (TextView) child;
            tv.setTextColor(active ? Color.WHITE : 0xFFC8CDD6);
            tv.setBackground(active ? roundBg(0x2BFFFFFF, 18, 0x1CFFFFFF, 1) : null);
        }
    }

    private void syncCatalog(final boolean forceMsg) {
        if (syncing) return;
        syncing = true;
        if (statusText != null) statusText.setText("Checking releases...");

        int pOp = 0, pOpDub = 0, pMuhn = 0;
        for (Models.Arc a : state.arcs) {
            pOp += a.onePaceParts.size();
            for (Models.Part p : a.onePaceParts) if (p.hasDub) pOpDub++;
        }
        for (Models.MuhnFolder mf : state.muhnFolders.values()) pMuhn += mf.files.size();
        final int prevOpTotal = pOp;
        final int prevOpDub = pOpDub;
        final int prevMuhnTotal = pMuhn;
        final int prevNopTotal = nopBundle != null ? nopBundle.episodes.size() : 0;
        final int prevMangaTotal = mangaBundle != null ? mangaBundle.chapters.size() : 0;

        bgPool.execute(new Runnable() {
            @Override public void run() {
                String err = "";
                final List<String> newNotes = new ArrayList<>();
                try {
                    List<Models.Arc> arcs = CatalogClient.fetchAndCacheOnePace(db);
                    state.arcs = arcs;
                    int nOp = 0, nOpDub = 0;
                    for (Models.Arc a : arcs) {
                        nOp += a.onePaceParts.size();
                        for (Models.Part p : a.onePaceParts) if (p.hasDub) nOpDub++;
                    }
                    if (prevOpTotal > 0 && nOp > prevOpTotal) {
                        int d = nOp - prevOpTotal;
                        newNotes.add("+" + d + (d == 1 ? " One Pace ep" : " One Pace eps"));
                    } else if (prevOpDub > 0 && nOpDub > prevOpDub) {
                        newNotes.add("+" + (nOpDub - prevOpDub) + " One Pace dub");
                    }
                    try {
                        CatalogClient.refreshMuhnRoot(db, arcs);
                        long now = System.currentTimeMillis();
                        Map<String, Models.MuhnFolder> existing = db.getAllMuhnFolders();
                        for (Models.MuhnFolder mf : existing.values()) {
                            if (mf.files.isEmpty() || (now - mf.updatedAt) > 6L * 3600L * 1000L) {
                                try {
                                    CatalogClient.fetchMuhnArcFiles(db, mf.arcSlug, mf.folderId, mf.folderName);
                                } catch (Exception ignored) {}
                            }
                        }
                        int nMuhn = 0;
                        for (Models.MuhnFolder mf : db.getAllMuhnFolders().values()) nMuhn += mf.files.size();
                        if (prevMuhnTotal > 0 && nMuhn > prevMuhnTotal) {
                            int d = nMuhn - prevMuhnTotal;
                            newNotes.add("+" + d + (d == 1 ? " Muhn Pace ep" : " Muhn Pace eps"));
                        }
                    } catch (Exception me) {
                        err = "Muhn: " + me.getMessage();
                    }
                    try {
                        SubtitleEngine.refreshIndexIfNeeded(db, forceMsg);
                    } catch (Exception se) {
                        err = err.isEmpty() ? ("Subs: " + se.getMessage()) : err;
                    }
                } catch (Exception e) {
                    err = e.getMessage() == null ? "Network error" : e.getMessage();
                }

                // Also check normal One Piece (animesuge.cz) for newly released episodes
                NormalOnePieceClient.CatalogBundle freshNop = null;
                try {
                    freshNop = NormalOnePieceClient.refresh(db, true);
                    if (prevNopTotal > 0 && freshNop.episodes.size() > prevNopTotal) {
                        int d = freshNop.episodes.size() - prevNopTotal;
                        newNotes.add("+" + d + (d == 1 ? " One Piece ep" : " One Piece eps"));
                    }
                } catch (Exception ignored) {}

                // Also check One Piece Manga (atsu.moe/manga/sVC2A) for newly released chapters
                MangaClient.CatalogBundle freshManga = null;
                try {
                    freshManga = MangaClient.refresh(db, true);
                    if (prevMangaTotal > 0 && freshManga.chapters.size() > prevMangaTotal) {
                        int d = freshManga.chapters.size() - prevMangaTotal;
                        newNotes.add("+" + d + " Manga ch");
                    }
                } catch (Exception ignored) {}

                final NormalOnePieceClient.CatalogBundle fNop = freshNop;
                final MangaClient.CatalogBundle fMg = freshManga;
                final String finalErr = err;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        syncing = false;
                        state.rebuildIndexes(db);
                        if (fNop != null) nopBundle = fNop;
                        if (fMg != null) mangaBundle = fMg;
                        if (statusText != null) statusText.setText(finalErr.isEmpty() ? "" : "Sync issue");
                        if (!newNotes.isEmpty()) {
                            Toast.makeText(MainActivity.this,
                                    "New releases: " + TextUtils.join(", ", newNotes),
                                    Toast.LENGTH_LONG).show();
                        } else if (forceMsg) {
                            Toast.makeText(MainActivity.this,
                                    finalErr.isEmpty() ? "All feeds synced — up to date" : finalErr,
                                    Toast.LENGTH_SHORT).show();
                        }
                        renderCurrentView();
                    }
                });
            }
        });
    }

    private void loadNormalOpAsync(final boolean force) {
        if (nopLoading) return;
        nopLoading = true;
        nopError = "";
        renderCurrentView();
        bgPool.execute(new Runnable() {
            @Override public void run() {
                try {
                    final NormalOnePieceClient.CatalogBundle b = NormalOnePieceClient.refresh(db, force);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            nopLoading = false;
                            nopBundle = b;
                            nopError = "";
                            if ("normal_op".equals(currentView)) renderCurrentView();
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            nopLoading = false;
                            nopError = e.getMessage() == null ? "Failed to load episodes" : e.getMessage();
                            if ("normal_op".equals(currentView)) renderCurrentView();
                        }
                    });
                }
            }
        });
    }

    private void loadMangaAsync(final boolean force) {
        if (mangaLoading) return;
        mangaLoading = true;
        mangaError = "";
        renderCurrentView();
        bgPool.execute(new Runnable() {
            @Override public void run() {
                try {
                    final MangaClient.CatalogBundle b = MangaClient.refresh(db, force);
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            mangaLoading = false;
                            mangaBundle = b;
                            mangaError = "";
                            if ("manga".equals(currentView)) renderCurrentView();
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            mangaLoading = false;
                            mangaError = e.getMessage() == null ? "Failed to load chapters" : e.getMessage();
                            if ("manga".equals(currentView)) renderCurrentView();
                        }
                    });
                }
            }
        });
    }

    private void openArc(final String slug) {
        selectedArcSlug = slug;
        currentView = "arc";
        state.selectedArcModeOverride = "";
        mainScroll.scrollTo(0, 0);
        renderCurrentView();

        final Models.MuhnFolder mf = state.muhnFolders.get(slug);
        if (mf != null && mf.files.isEmpty() && !muhnLoadingSlugs.contains(slug)) {
            muhnLoadingSlugs.add(slug);
            muhnLoadErrors.remove(slug);
            bgPool.execute(new Runnable() {
                @Override public void run() {
                    String err = null;
                    try {
                        List<Models.MuhnFile> files = CatalogClient.fetchMuhnArcFiles(db, slug, mf.folderId, mf.folderName);
                        if (files.isEmpty()) err = "No video files found in this Muhn Pace Drive folder.";
                    } catch (Exception e) {
                        err = "Could not load Muhn Pace folder: " + (e.getMessage() == null ? "network error" : e.getMessage());
                    }
                    final String finalErr = err;
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            muhnLoadingSlugs.remove(slug);
                            if (finalErr != null) muhnLoadErrors.put(slug, finalErr);
                            state.rebuildIndexes(db);
                            if ("arc".equals(currentView) && slug.equals(selectedArcSlug)) {
                                renderCurrentView();
                            }
                        }
                    });
                }
            });
        }
    }

    private void playEpisode(String episodeKey, boolean startAtZero) {
        state.selectedEpisodeKey = episodeKey;
        Intent intent = new Intent(this, PlayerActivity.class);
        intent.putExtra("episode_key", episodeKey);
        intent.putExtra("start_at_zero", startAtZero);
        startActivity(intent);
    }

    private void renderCurrentView() {
        updateNavHighlight();
        contentHost.removeAllViews();
        if ("arc".equals(currentView)) renderArcDetail();
        else if ("normal_op".equals(currentView)) renderNormalOnePiece();
        else if ("manga".equals(currentView)) renderManga();
        else if ("downloads".equals(currentView)) renderDownloads();
        else if ("settings".equals(currentView)) renderSettings();
        else renderHome();
    }

    // ==================== HOME VIEW ====================
    private void renderHome() {
        if (state.arcs.isEmpty()) {
            LinearLayout empty = new LinearLayout(this);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(24), dp(80), dp(24), dp(80));
            ProgressBar pb = new ProgressBar(this);
            empty.addView(pb);
            TextView msg = tv(syncing ? "Loading One Pace & Muhn Pace catalogs..." : "Tap ↻ Refresh to load episodes.", 15, TEXT_SECONDARY, false);
            msg.setPadding(0, dp(14), 0, 0);
            empty.addView(msg);
            contentHost.addView(empty);
            return;
        }

        Map<String, Models.Progress> progMap = db.getAllProgress();
        List<Models.Episode> continueList = buildContinueWatching(progMap);
        boolean filtering = !searchQuery.trim().isEmpty() || !"all".equals(activeFilter);

        // Hero Banner
        if (!filtering) {
            Models.Episode hero = !continueList.isEmpty() ? continueList.get(0) : firstSeriesEpisode();
            if (hero != null) contentHost.addView(buildHeroBanner(hero, progMap.get(hero.episodeKey)));
        }

        // Continue Watching shelf
        if (!filtering && !continueList.isEmpty()) {
            TextView cwTitle = tv("Continue Watching", 18, TEXT_PRIMARY, true);
            cwTitle.setPadding(dp(20), dp(18), dp(20), dp(10));
            contentHost.addView(cwTitle);

            HorizontalScrollView hsv = new HorizontalScrollView(this);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(dp(20), 0, dp(20), dp(6));
            for (Models.Episode ep : continueList) {
                row.addView(buildContinueCard(ep, progMap.get(ep.episodeKey)));
            }
            hsv.addView(row);
            contentHost.addView(hsv);
        }

        // One Pace Caught-Up Progress Counter Card
        if (!filtering) {
            Models.SeriesProgress sp = CatalogClient.computeSeriesProgress(
                    state.arcs, state.muhnFolders, progMap,
                    db.getInt("preferred_resolution", 1080),
                    db.getBool("show_sub_fallback", true));
            if (sp.totalEpisodes > 0) {
                contentHost.addView(buildSeriesProgressCard(sp));
            }
        }

        // Filter Chips
        HorizontalScrollView chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setPadding(dp(20), dp(16), dp(20), dp(12));
        String[][] filters = new String[][]{
                {"all", "All Arcs"}, {"in_progress", "In Progress"}, {"unwatched", "Unwatched"},
                {"onepace", "One Pace Dub"}, {"muhn", "Muhn Pace Dub"}
        };
        for (final String[] f : filters) {
            boolean sel = activeFilter.equals(f[0]);
            TextView chip = tv(f[1], 12, sel ? Color.WHITE : TEXT_SECONDARY, sel);
            chip.setBackground(roundBg(sel ? ACCENT : SURFACE, 18, sel ? ACCENT : BORDER, 1));
            chip.setPadding(dp(14), dp(7), dp(14), dp(7));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { activeFilter = f[0]; renderCurrentView(); }
            });
            chipRow.addView(chip, lp);
        }
        chipScroll.addView(chipRow);
        contentHost.addView(chipScroll);

        // Filtered list OR Saga carousels
        if (filtering) {
            String q = searchQuery.trim().toLowerCase(Locale.US);
            List<Models.Arc> matches = new ArrayList<>();
            for (Models.Arc a : state.arcs) {
                if (!q.isEmpty() && !(a.title + " " + a.saga + " " + a.description).toLowerCase(Locale.US).contains(q)) continue;
                int opDub = 0;
                for (Models.Part p : a.onePaceParts) if (p.hasDub) opDub++;
                boolean hasMuhn = state.muhnFolders.containsKey(a.slug);
                if ("onepace".equals(activeFilter) && opDub == 0) continue;
                if ("muhn".equals(activeFilter) && !hasMuhn) continue;
                if ("in_progress".equals(activeFilter) && !arcHasProgress(a, progMap)) continue;
                if ("unwatched".equals(activeFilter) && arcAllWatched(a, progMap)) continue;
                matches.add(a);
            }
            TextView count = tv(matches.size() + " matching arcs", 13, TEXT_SECONDARY, true);
            count.setPadding(dp(20), 0, dp(20), dp(10));
            contentHost.addView(count);
            for (Models.Arc a : matches) {
                LinearLayout wrap = new LinearLayout(this);
                wrap.setPadding(dp(20), 0, dp(20), dp(10));
                View card = buildArcCard(a, progMap, true);
                wrap.addView(card, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                contentHost.addView(wrap);
            }
            return;
        }

        // Group into Sagas
        Map<String, List<Models.Arc>> buckets = new LinkedHashMap<>();
        for (String[] row : CatalogClient.SAGA_ORDER) buckets.put(row[0], new ArrayList<Models.Arc>());
        for (Models.Arc a : state.arcs) {
            List<Models.Arc> b = buckets.get(a.saga);
            if (b == null) { b = new ArrayList<>(); buckets.put(a.saga, b); }
            b.add(a);
        }
        for (Map.Entry<String, List<Models.Arc>> e : buckets.entrySet()) {
            if (e.getValue().isEmpty()) continue;
            TextView st = tv(e.getKey() + "  ·  " + e.getValue().size(), 17, TEXT_PRIMARY, true);
            st.setPadding(dp(20), dp(14), dp(20), dp(8));
            contentHost.addView(st);

            HorizontalScrollView shsv = new HorizontalScrollView(this);
            shsv.setHorizontalScrollBarEnabled(false);
            LinearLayout srow = new LinearLayout(this);
            srow.setOrientation(LinearLayout.HORIZONTAL);
            srow.setPadding(dp(20), 0, dp(20), dp(8));
            for (Models.Arc a : e.getValue()) {
                srow.addView(buildArcCard(a, progMap, false));
            }
            shsv.addView(srow);
            contentHost.addView(shsv);
        }
    }

    private View buildHeroBanner(final Models.Episode hero, Models.Progress prog) {
        FrameLayout frame = new FrameLayout(this);
        int heroH = getResources().getConfiguration().screenWidthDp >= 720 ? dp(310) : dp(270);
        LinearLayout.LayoutParams outerLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heroH);
        outerLp.leftMargin = dp(18);
        outerLp.rightMargin = dp(18);
        outerLp.topMargin = dp(12);
        frame.setLayoutParams(outerLp);
        frame.setBackground(roundBg(0xFF14141C, 20, 0x22FFFFFF, 1));
        frame.setClipToOutline(true);

        Models.Arc arc = state.arcsBySlug.get(hero.arcSlug);
        ImageView bg = new ImageView(this);
        bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        ImageLoader.get(this).load(arc != null && !arc.backdropUrl.isEmpty() ? arc.backdropUrl : hero.stillUrl, bg);
        frame.addView(bg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        View scrim = new View(this);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x40080A10, 0xA6080A10, 0xEB080A10});
        scrim.setBackground(g);
        frame.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.BOTTOM);
        col.setPadding(dp(22), dp(20), dp(22), dp(22));

        LinearLayout badges = new LinearLayout(this);
        badges.setOrientation(LinearLayout.HORIZONTAL);
        badges.setGravity(Gravity.CENTER_VERTICAL);
        int badgeColor = "muhn".equals(hero.source) ? BLUE : GREEN;
        TextView src = tv(hero.sourceLabel.toUpperCase(Locale.US), 10, badgeColor, true);
        src.setBackground(roundBg(0x66111115, 14, badgeColor, 1));
        src.setPadding(dp(10), dp(3), dp(10), dp(3));
        badges.addView(src);
        TextView res = tv(hero.resolution + "p HD", 10, TEXT_PRIMARY, true);
        res.setBackground(roundBg(0x44FFFFFF, 6, 0, 0));
        res.setPadding(dp(8), dp(3), dp(8), dp(3));
        LinearLayout.LayoutParams resLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        resLp.leftMargin = dp(8);
        badges.addView(res, resLp);
        col.addView(badges);

        TextView title = tv(hero.arcTitle, 32, TEXT_PRIMARY, true);
        title.setPadding(0, dp(8), 0, dp(2));
        col.addView(title);

        TextView epLine = tv("Episode " + hero.episodeNum + " — " + hero.title, 14, 0xFFE4E4EA, true);
        epLine.setMaxLines(1);
        epLine.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(epLine);

        TextView desc = tv(hero.description, 12, TEXT_SECONDARY, false);
        desc.setMaxLines(2);
        desc.setEllipsize(TextUtils.TruncateAt.END);
        desc.setPadding(0, dp(6), 0, dp(12));
        col.addView(desc);

        LinearLayout cta = new LinearLayout(this);
        cta.setOrientation(LinearLayout.HORIZONTAL);
        String cachedLbl = continueActionLabels.get(hero.episodeKey);
        String playLbl = cachedLbl != null && !cachedLbl.isEmpty() ? cachedLbl
                : (prog != null && !prog.completed && prog.positionSec > 5 ? "▶  Resume at " + Models.formatTime(prog.positionSec) : "▶  Play");
        TextView playBtn = tv(playLbl, 13, 0xFF111113, true);
        playBtn.setBackground(roundBg(Color.WHITE, 22, 0, 0));
        playBtn.setPadding(dp(22), dp(10), dp(22), dp(10));
        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { playEpisode(hero.episodeKey, false); }
        });
        cta.addView(playBtn);

        TextView epsBtn = tv("More Info", 13, Color.WHITE, true);
        epsBtn.setBackground(roundBg(0xB8222630, 22, 0x33FFFFFF, 1));
        epsBtn.setPadding(dp(20), dp(10), dp(20), dp(10));
        LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        eLp.leftMargin = dp(10);
        epsBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openArc(hero.arcSlug); }
        });
        cta.addView(epsBtn, eLp);

        col.addView(cta);
        frame.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return frame;
    }

    private View buildSeriesProgressCard(Models.SeriesProgress sp) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(dp(20), dp(14), dp(20), dp(2));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundBg(SURFACE, 12, BORDER_STRONG, 1));
        card.setPadding(dp(16), dp(14), dp(16), dp(14));

        HorizontalScrollView topScroll = new HorizontalScrollView(this);
        topScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(tv("One Pace Progress", 15, TEXT_PRIMARY, true));

        TextView pct = tv(String.format(Locale.US, "%.1f%%", sp.percentComplete), 11, sp.isCaughtUp ? GREEN : 0xFFFF5A63, true);
        pct.setBackground(roundBg(sp.isCaughtUp ? 0x3310B981 : 0x33E50914, 14, sp.isCaughtUp ? GREEN : ACCENT, 1));
        pct.setPadding(dp(9), dp(2), dp(9), dp(2));
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pLp.leftMargin = dp(8);
        top.addView(pct, pLp);

        if (sp.hasProgress) {
            TextView cur = tv(sp.currentArcTitle + " · Ep " + sp.currentEpisodeNum, 10, TEXT_PRIMARY, true);
            cur.setBackground(roundBg(0x22FFFFFF, 14, 0, 0));
            cur.setPadding(dp(8), dp(2), dp(8), dp(2));
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.leftMargin = dp(6);
            top.addView(cur, cLp);
        }
        if (sp.priorAssumedCount > 0) {
            TextView prior = tv("Includes " + sp.priorAssumedCount + " prior eps", 10, 0xFF7DB1FF, true);
            prior.setBackground(roundBg(0x263B82F6, 14, 0x663B82F6, 1));
            prior.setPadding(dp(8), dp(2), dp(8), dp(2));
            LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            prLp.leftMargin = dp(6);
            top.addView(prior, prLp);
        }
        topScroll.addView(top);
        card.addView(topScroll);

        // Bar
        FrameLayout bar = new FrameLayout(this);
        bar.setBackground(roundBg(0xFF2B2B36, 4, 0, 0));
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(7));
        bLp.topMargin = dp(10);
        bLp.bottomMargin = dp(9);
        final View fill = new View(this);
        fill.setBackground(roundBg(sp.isCaughtUp ? GREEN : ACCENT, 4, 0, 0));
        final float frac = (float) Math.max(0.0, Math.min(1.0, sp.progressFraction));
        bar.addView(fill, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
        bar.post(new Runnable() {
            @Override public void run() {
                ViewGroup.LayoutParams flp = fill.getLayoutParams();
                flp.width = Math.max(frac > 0 ? dp(4) : 0, Math.round(bar.getWidth() * frac));
                fill.setLayoutParams(flp);
            }
        });
        card.addView(bar, bLp);

        String leftSummary = sp.isCaughtUp
                ? "All caught up!"
                : (sp.completedEpisodes + " / " + sp.totalEpisodes + " watched  ·  " + sp.episodesLeft + " left  ·  "
                        + sp.arcsCompleted + "/" + sp.totalArcs + " arcs  ·  " + sp.timeLeftLabel);
        TextView stats = tv(leftSummary, 11, TEXT_SECONDARY, false);
        card.addView(stats);

        wrap.addView(card, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    private View buildContinueCard(final Models.Episode ep, Models.Progress prog) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundBg(SURFACE, 10, BORDER, 1));
        card.setClipToOutline(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(236), ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(12);
        card.setLayoutParams(lp);

        FrameLayout thumbWrap = new FrameLayout(this);
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        img.setBackgroundColor(0xFF1A1A22);
        ImageLoader.get(this).load(ep.stillUrl, img);
        thumbWrap.addView(img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(112)));

        if (prog != null && prog.durationSec > 0 && !prog.completed) {
            View barBg = new View(this);
            barBg.setBackgroundColor(0x55FFFFFF);
            FrameLayout.LayoutParams bgLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3));
            bgLp.gravity = Gravity.BOTTOM;
            thumbWrap.addView(barBg, bgLp);
            View fill = new View(this);
            fill.setBackgroundColor(ACCENT);
            FrameLayout.LayoutParams fLp = new FrameLayout.LayoutParams(
                    Math.round(dp(236) * Math.min(1f, (float) (prog.positionSec / prog.durationSec))), dp(3));
            fLp.gravity = Gravity.BOTTOM;
            thumbWrap.addView(fill, fLp);
        }
        card.addView(thumbWrap);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(10), dp(8), dp(10), dp(9));
        TextView t = tv(ep.arcTitle + " · Ep " + ep.episodeNum, 13, TEXT_PRIMARY, true);
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(t);
        String lbl = continueActionLabels.get(ep.episodeKey);
        String sub = lbl != null && !lbl.isEmpty() ? lbl : ep.sourceLabel;
        TextView s = tv(sub, 11, ACCENT, true);
        info.addView(s);
        card.addView(info);

        card.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { playEpisode(ep.episodeKey, false); }
        });
        return card;
    }

    private View buildArcCard(final Models.Arc arc, Map<String, Models.Progress> progMap, boolean fullWidth) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundBg(SURFACE, 10, BORDER, 1));
        card.setClipToOutline(true);
        if (!fullWidth) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(220), ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(12);
            card.setLayoutParams(lp);
        }

        FrameLayout imgWrap = new FrameLayout(this);
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        img.setBackgroundColor(0xFF1A1A22);
        ImageLoader.get(this).load(arc.backdropUrl, img);
        imgWrap.addView(img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, fullWidth ? dp(128) : dp(108)));

        int opDub = 0;
        for (Models.Part p : arc.onePaceParts) if (p.hasDub) opDub++;
        boolean hasMuhn = state.muhnFolders.containsKey(arc.slug);
        String badge;
        int bCol;
        if (opDub == arc.onePaceParts.size() && !arc.onePaceParts.isEmpty()) { badge = "One Pace Dub"; bCol = GREEN; }
        else if (opDub == 0 && hasMuhn) { badge = "Muhn Pace Dub"; bCol = BLUE; }
        else if (hasMuhn) { badge = "One Pace + Muhn"; bCol = 0xFF8B5CF6; }
        else if (opDub > 0) { badge = "Dub " + opDub + "/" + arc.onePaceParts.size(); bCol = GREEN; }
        else { badge = "Sub Only"; bCol = AMBER; }

        TextView bTv = tv(badge, 9, bCol, true);
        bTv.setBackground(roundBg(0xD9111115, 12, bCol, 1));
        bTv.setPadding(dp(8), dp(2), dp(8), dp(2));
        FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.leftMargin = dp(8);
        bLp.topMargin = dp(8);
        imgWrap.addView(bTv, bLp);
        card.addView(imgWrap);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(10), dp(8), dp(10), dp(9));
        TextView title = tv(arc.title, 13, TEXT_PRIMARY, true);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(title);
        String meta = arc.onePaceParts.size() + " eps" + (arc.durationLabel.isEmpty() ? "" : ("  ·  " + arc.durationLabel));
        info.addView(tv(meta, 11, TEXT_MUTED, false));
        card.addView(info);

        card.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openArc(arc.slug); }
        });
        return card;
    }

    // ==================== ARC DETAIL VIEW ====================
    private void renderArcDetail() {
        final Models.Arc arc = state.arcsBySlug.get(selectedArcSlug);
        if (arc == null) { currentView = "home"; renderHome(); return; }

        TextView back = tv("←  Back", 13, TEXT_PRIMARY, true);
        back.setPadding(dp(20), dp(14), dp(20), dp(8));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { currentView = "home"; state.selectedArcModeOverride = ""; renderCurrentView(); }
        });
        contentHost.addView(back);

        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.VERTICAL);
        hdr.setPadding(dp(20), dp(4), dp(20), dp(12));
        hdr.addView(tv(arc.saga.toUpperCase(Locale.US), 11, ACCENT, true));
        hdr.addView(tv(arc.title, 28, TEXT_PRIMARY, true));
        if (!arc.description.isEmpty()) {
            TextView d = tv(arc.description, 13, TEXT_SECONDARY, false);
            d.setPadding(0, dp(4), 0, dp(8));
            hdr.addView(d);
        }
        String info = (arc.chapters.isEmpty() ? "" : "Ch. " + arc.chapters + "  ·  ")
                + (arc.episodesCovered.isEmpty() ? "" : "Ep " + arc.episodesCovered + "  ·  ")
                + arc.durationLabel;
        hdr.addView(tv(info, 12, TEXT_MUTED, false));

        // Source mode switcher
        final String mode = state.selectedArcModeOverride.isEmpty()
                ? db.getString("source_mode", "auto") : state.selectedArcModeOverride;
        final Models.MuhnFolder mf = state.muhnFolders.get(arc.slug);
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setPadding(0, dp(12), 0, 0);
        String[][] modes = new String[][]{{"auto", "Auto Dub"}, {"onepace", "One Pace"}, {"muhn", "Muhn Pace"}};
        for (final String[] m : modes) {
            boolean enabled = !"muhn".equals(m[0]) || mf != null;
            boolean sel = mode.equals(m[0]);
            TextView btn = tv(m[1], 12, sel ? Color.WHITE : TEXT_SECONDARY, sel);
            btn.setAlpha(enabled ? 1f : 0.35f);
            btn.setBackground(roundBg(sel ? ("muhn".equals(m[0]) ? BLUE : ACCENT) : SURFACE, 16, sel ? 0 : BORDER, 1));
            btn.setPadding(dp(14), dp(7), dp(14), dp(7));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            if (enabled) {
                btn.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { state.selectedArcModeOverride = m[0]; renderCurrentView(); }
                });
            }
            seg.addView(btn, lp);
        }
        hdr.addView(seg);
        contentHost.addView(hdr);

        List<Models.MuhnFile> mFiles = mf != null ? mf.files : Collections.<Models.MuhnFile>emptyList();
        List<Models.Episode> eps = CatalogClient.buildArcEpisodes(
                arc, mFiles, mode, db.getInt("preferred_resolution", 1080), db.getBool("show_sub_fallback", true));
        for (Models.Episode ep : eps) state.episodeIndex.put(ep.episodeKey, ep);

        Map<String, Models.Progress> progMap = db.getAllProgress();
        Set<String> pinned = db.getPinnedKeys();
        for (Models.Episode ep : eps) {
            contentHost.addView(buildEpisodeRow(ep, progMap.get(ep.episodeKey), pinned.contains(ep.episodeKey)));
        }
        if (eps.isEmpty()) {
            String msg;
            if (muhnLoadingSlugs.contains(arc.slug)) {
                msg = "Loading Muhn Pace folder from Google Drive...";
            } else if (muhnLoadErrors.containsKey(arc.slug)) {
                msg = muhnLoadErrors.get(arc.slug);
            } else if (mf != null && mf.files.isEmpty()) {
                msg = "Muhn Pace folder is empty or not yet loaded.";
            } else {
                msg = "No episodes available for this source.";
            }
            TextView none = tv(msg, 13, muhnLoadErrors.containsKey(arc.slug) ? AMBER : TEXT_MUTED, false);
            none.setPadding(dp(20), dp(20), dp(20), dp(20));
            contentHost.addView(none);
        }
    }

    private View buildEpisodeRow(final Models.Episode ep, final Models.Progress prog, final boolean isPinned) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(dp(20), 0, dp(20), dp(10));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(roundBg(SURFACE, 10, BORDER, 1));
        row.setPadding(dp(10), dp(10), dp(10), dp(10));

        FrameLayout thumb = new FrameLayout(this);
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        img.setBackgroundColor(0xFF14141A);
        ImageLoader.get(this).load(ep.stillUrl, img);
        thumb.addView(img, new FrameLayout.LayoutParams(dp(120), dp(72)));
        TextView epNum = tv("EP " + ep.episodeNum, 10, Color.WHITE, true);
        epNum.setBackground(roundBg(0xAA000000, 4, 0, 0));
        epNum.setPadding(dp(5), dp(1), dp(5), dp(1));
        FrameLayout.LayoutParams nLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nLp.leftMargin = dp(5);
        nLp.topMargin = dp(5);
        thumb.addView(epNum, nLp);
        if (prog != null && (prog.completed || prog.positionSec > 3)) {
            float f = prog.completed ? 1f : (prog.durationSec > 0 ? Math.min(1f, (float) (prog.positionSec / prog.durationSec)) : 0f);
            View fill = new View(this);
            fill.setBackgroundColor(prog.completed ? GREEN : ACCENT);
            FrameLayout.LayoutParams fLp = new FrameLayout.LayoutParams(Math.round(dp(120) * f), dp(3));
            fLp.gravity = Gravity.BOTTOM;
            thumb.addView(fill, fLp);
        }
        row.addView(thumb);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(12), 0, dp(8), 0);
        TextView t = tv(ep.title, 13, prog != null && prog.completed ? TEXT_SECONDARY : TEXT_PRIMARY, true);
        t.setMaxLines(1);
        t.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(t);
        String rem = (prog != null && !prog.completed && prog.durationSec > 0 && prog.positionSec > 5)
                ? (Models.formatTime(prog.durationSec - prog.positionSec) + " left")
                : ep.durationLabel;
        String meta = ep.sourceLabel + "  ·  " + ep.resolution + "p" + (rem.isEmpty() ? "" : ("  ·  " + rem));
        info.addView(tv(meta, 11, "muhn".equals(ep.source) ? BLUE : (ep.isDub ? GREEN : AMBER), false));
        row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView pinBtn = tv(isPinned ? "★" : "☆", 18, isPinned ? AMBER : TEXT_MUTED, true);
        pinBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
        pinBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                db.setPinned(ep.episodeKey, !isPinned);
                Toast.makeText(MainActivity.this, !isPinned ? "Pinned (won't auto-delete)" : "Will auto-delete on finish", Toast.LENGTH_SHORT).show();
                renderCurrentView();
            }
        });
        row.addView(pinBtn);

        final boolean done = prog != null && prog.completed;
        TextView chk = tv(done ? "✓" : "○", 18, done ? GREEN : TEXT_MUTED, true);
        chk.setPadding(dp(10), dp(8), dp(10), dp(8));
        chk.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                double dur = prog != null && prog.durationSec > 0 ? prog.durationSec : ep.durationSec;
                db.saveProgress(ep.episodeKey, ep.arcSlug, ep.source, ep.episodeNum, ep.title, !done ? dur : 0, dur, !done);
                if (!done && db.getBool("auto_delete_finished", true) && !db.isPinned(ep.episodeKey)) {
                    state.deleteStreamAndFiles(MainActivity.this, ep.episodeKey);
                }
                renderCurrentView();
            }
        });
        row.addView(chk);

        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { playEpisode(ep.episodeKey, false); }
        });
        wrap.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    // ==================== NORMAL ONE PIECE (animesuge.cz) TAB ====================
    private void renderNormalOnePiece() {
        List<Models.NormalOpEpisode> allEps = nopBundle != null ? nopBundle.episodes : Collections.<Models.NormalOpEpisode>emptyList();
        Map<Double, Models.NormalOpProgress> progMap = db.getAllNormalOpProgress();
        final Models.NormalOpProgressSummary sp = NormalOnePieceClient.computeSummary(allEps, progMap);
        Models.NormalOpInfo info = nopBundle != null ? nopBundle.info : new Models.NormalOpInfo();

        // Floating rounded hero card
        FrameLayout hero = new FrameLayout(this);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(235));
        hLp.setMargins(dp(18), dp(12), dp(18), dp(12));
        hero.setLayoutParams(hLp);
        hero.setBackground(roundBg(0xFF14141C, 20, 0x22FFFFFF, 1));
        hero.setClipToOutline(true);

        ImageView bg = new ImageView(this);
        bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        ImageLoader.get(this).load(info.backdropUrl, bg);
        hero.addView(bg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        View scrim = new View(this);
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x66080A10, 0xBF080A10, 0xEB080A10}));
        hero.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.BOTTOM);
        col.setPadding(dp(20), dp(16), dp(20), dp(18));

        TextView badge = tv("ANIME  •  FULL SERIES  •  animesuge.cz", 10, Color.WHITE, true);
        badge.setBackground(roundBg(ACCENT, 14, 0, 0));
        badge.setPadding(dp(10), dp(3), dp(10), dp(3));
        col.addView(badge, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = tv("ONE PIECE", 32, Color.WHITE, true);
        title.setPadding(0, dp(6), 0, dp(2));
        col.addView(title);

        String meta = sp.totalEpisodes > 0
                ? ("Sub & Dub  •  " + sp.totalEpisodes + " Episodes  •  " + sp.dubEpisodes + " Dubbed  •  Latest: Ep " + sp.latestEpisodeLabel)
                : "Sub & Dub  •  KiwiSub Downloads";
        col.addView(tv(meta, 12, 0xFFE8EAF0, true));

        LinearLayout cta = new LinearLayout(this);
        cta.setOrientation(LinearLayout.HORIZONTAL);
        cta.setPadding(0, dp(10), 0, 0);
        TextView playBtn = tv(sp.hasProgress ? ("▶  Resume Ep " + sp.resumeEpisodeLabel) : "▶  Play Ep 1", 12, 0xFF111113, true);
        playBtn.setBackground(roundBg(Color.WHITE, 20, 0, 0));
        playBtn.setPadding(dp(18), dp(8), dp(18), dp(8));
        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (sp.totalEpisodes > 0) openNormalOpPlayer(sp.resumeEpisodeNum);
            }
        });
        cta.addView(playBtn);

        if (sp.latestEpisodeNum > 0) {
            TextView latBtn = tv("Latest: Ep " + sp.latestEpisodeLabel, 12, Color.WHITE, true);
            latBtn.setBackground(roundBg(0xB8222630, 20, 0x33FFFFFF, 1));
            latBtn.setPadding(dp(16), dp(8), dp(16), dp(8));
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.leftMargin = dp(8);
            latBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openNormalOpPlayer(sp.latestEpisodeNum); }
            });
            cta.addView(latBtn, llp);
        }
        col.addView(cta);
        hero.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(hero);

        if (nopLoading || !nopError.isEmpty()) {
            TextView st = tv(nopLoading ? "Loading One Piece episodes from animesuge.cz..." : nopError, 12, nopError.isEmpty() ? TEXT_SECONDARY : AMBER, false);
            st.setPadding(dp(20), dp(4), dp(20), dp(10));
            contentHost.addView(st);
        }
        if (allEps.isEmpty()) {
            if (!nopLoading) loadNormalOpAsync(false);
            return;
        }

        // Progress Strip
        contentHost.addView(buildSlimProgressBar(
                "One Piece Progress", sp.percentComplete, sp.progressFraction, sp.priorAssumedCount,
                sp.completedEpisodes + "/" + sp.totalEpisodes + " watched  •  " + sp.episodesLeft + " left",
                "eps", sp.isCaughtUp));

        // Build range buckets (1-100, 101-200, ...)
        LinkedHashMap<String, int[]> ranges = new LinkedHashMap<>();
        for (Models.NormalOpEpisode e : allEps) {
            int n = (int) Math.round(e.number);
            int[] b = ranges.get(e.rangeKey);
            if (b == null) ranges.put(e.rangeKey, new int[]{n, n});
            else { b[0] = Math.min(b[0], n); b[1] = Math.max(b[1], n); }
        }
        if (nopSelectedRange.isEmpty() || !ranges.containsKey(nopSelectedRange)) {
            nopSelectedRange = NormalOnePieceClient.rangeKeyFor(sp.resumeEpisodeNum);
        }

        HorizontalScrollView rScroll = new HorizontalScrollView(this);
        rScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout rRow = new LinearLayout(this);
        rRow.setOrientation(LinearLayout.HORIZONTAL);
        rRow.setPadding(dp(18), dp(10), dp(18), dp(8));
        for (Map.Entry<String, int[]> re : ranges.entrySet()) {
            final String rk = re.getKey();
            boolean sel = nopSearch.isEmpty() && rk.equals(nopSelectedRange);
            TextView pill = tv(re.getValue()[0] + "–" + re.getValue()[1], 11, sel ? 0xFF111113 : 0xFFC4C7D0, sel);
            pill.setBackground(roundBg(sel ? Color.WHITE : 0xFF16161B, 16, sel ? Color.WHITE : 0xFF26262F, 1));
            pill.setPadding(dp(12), dp(6), dp(12), dp(6));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.rightMargin = dp(6);
            pill.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { nopSelectedRange = rk; nopSearch = ""; renderCurrentView(); }
            });
            rRow.addView(pill, rlp);
        }
        rScroll.addView(rRow);
        contentHost.addView(rScroll);

        // Search + Dub/Sub toggle + Sync row
        LinearLayout ctl = new LinearLayout(this);
        ctl.setOrientation(LinearLayout.HORIZONTAL);
        ctl.setGravity(Gravity.CENTER_VERTICAL);
        ctl.setPadding(dp(18), dp(4), dp(18), dp(10));

        final EditText sEt = new EditText(this);
        sEt.setHint("Search all " + allEps.size() + " episodes...");
        sEt.setHintTextColor(TEXT_MUTED);
        sEt.setTextColor(Color.WHITE);
        sEt.setTextSize(12);
        sEt.setSingleLine(true);
        sEt.setText(nopSearch);
        sEt.setBackground(roundBg(0xFF16161B, 16, 0xFF2B2B35, 1));
        sEt.setPadding(dp(12), dp(6), dp(12), dp(6));
        sEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                String q = s.toString();
                if (!q.equals(nopSearch)) {
                    nopSearch = q;
                    // Rebuild only the episode list below smoothly
                    View list = contentHost.findViewWithTag("nop_list");
                    if (list instanceof LinearLayout) populateNopRows((LinearLayout) list, allEps, progMap);
                }
            }
        });
        ctl.addView(sEt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView dubB = tv("Dub", 11, "dub".equals(nopAudioMode) ? GREEN : TEXT_MUTED, true);
        dubB.setBackground(roundBg("dub".equals(nopAudioMode) ? 0x2610B981 : 0xFF16161B, 16, "dub".equals(nopAudioMode) ? GREEN : 0xFF2B2B35, 1));
        dubB.setPadding(dp(12), dp(6), dp(12), dp(6));
        LinearLayout.LayoutParams dbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dbLp.leftMargin = dp(8);
        dubB.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { nopAudioMode = "dub"; db.putString("normal_op_audio_mode", "dub"); renderCurrentView(); }
        });
        ctl.addView(dubB, dbLp);

        final TextView subB = tv("Sub", 11, "sub".equals(nopAudioMode) ? AMBER : TEXT_MUTED, true);
        subB.setBackground(roundBg("sub".equals(nopAudioMode) ? 0x26F59E0B : 0xFF16161B, 16, "sub".equals(nopAudioMode) ? AMBER : 0xFF2B2B35, 1));
        subB.setPadding(dp(12), dp(6), dp(12), dp(6));
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sbLp.leftMargin = dp(4);
        subB.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { nopAudioMode = "sub"; db.putString("normal_op_audio_mode", "sub"); renderCurrentView(); }
        });
        ctl.addView(subB, sbLp);
        contentHost.addView(ctl);

        LinearLayout listHost = new LinearLayout(this);
        listHost.setTag("nop_list");
        listHost.setOrientation(LinearLayout.VERTICAL);
        listHost.setPadding(dp(18), 0, dp(18), dp(16));
        populateNopRows(listHost, allEps, progMap);
        contentHost.addView(listHost);
    }

    private void populateNopRows(LinearLayout host, List<Models.NormalOpEpisode> allEps, Map<Double, Models.NormalOpProgress> progMap) {
        host.removeAllViews();
        String q = nopSearch.trim().toLowerCase(Locale.US);
        int shown = 0;
        for (final Models.NormalOpEpisode ep : allEps) {
            if (!q.isEmpty()) {
                if (!ep.title.toLowerCase(Locale.US).contains(q) && !ep.numberLabel.toLowerCase(Locale.US).contains(q)) continue;
                if (shown >= 120) break;
            } else if (!ep.rangeKey.equals(nopSelectedRange)) {
                continue;
            }
            shown++;
            final Models.NormalOpProgress pr = progMap.get(ep.number);
            final boolean done = pr != null && pr.completed;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(roundBg(SURFACE, 10, BORDER, 1));
            row.setPadding(dp(14), dp(11), dp(10), dp(11));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(6);

            TextView num = tv("Ep " + ep.numberLabel, 12, done ? TEXT_MUTED : Color.WHITE, true);
            num.setMinWidth(dp(58));
            row.addView(num);

            TextView t = tv(ep.title, 12, done ? TEXT_SECONDARY : 0xFFECEEF4, false);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (ep.hasDub) {
                TextView d = tv("DUB", 9, GREEN, true);
                d.setBackground(roundBg(0x2210B981, 4, 0x5510B981, 1));
                d.setPadding(dp(6), dp(2), dp(6), dp(2));
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                dlp.leftMargin = dp(6);
                row.addView(d, dlp);
            }
            if (ep.hasSub) {
                TextView s = tv("SUB", 9, AMBER, true);
                s.setBackground(roundBg(0x1FF59E0B, 4, 0x4DF59E0B, 1));
                s.setPadding(dp(6), dp(2), dp(6), dp(2));
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                slp.leftMargin = dp(4);
                row.addView(s, slp);
            }
            TextView chk = tv(done ? "✓" : "○", 15, done ? GREEN : 0x66FFFFFF, true);
            chk.setPadding(dp(10), dp(2), dp(6), dp(2));
            chk.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    db.saveNormalOpProgress(ep.number, !done);
                    renderCurrentView();
                }
            });
            row.addView(chk);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openNormalOpPlayer(ep.number); }
            });
            host.addView(row, lp);
        }
    }

    private void openNormalOpPlayer(double epNum) {
        Intent i = new Intent(this, NormalOpPlayerActivity.class);
        i.putExtra("episode_num", epNum);
        startActivity(i);
    }

    // ==================== ONE PIECE MANGA (atsu.moe/manga/sVC2A) TAB ====================
    private void renderManga() {
        final List<Models.MangaChapter> allCh = mangaBundle != null ? mangaBundle.chapters : Collections.<Models.MangaChapter>emptyList();
        Map<String, Models.MangaProgress> progMap = db.getAllMangaProgress();
        final Models.MangaProgressSummary sp = MangaClient.computeSummary(allCh, progMap);
        Models.MangaInfo info = mangaBundle != null ? mangaBundle.info : new Models.MangaInfo();

        FrameLayout hero = new FrameLayout(this);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(235));
        hLp.setMargins(dp(18), dp(12), dp(18), dp(12));
        hero.setLayoutParams(hLp);
        hero.setBackground(roundBg(0xFF14141C, 20, 0x22FFFFFF, 1));
        hero.setClipToOutline(true);

        if (!info.bannerUrl.isEmpty()) {
            ImageView bg = new ImageView(this);
            bg.setScaleType(ImageView.ScaleType.CENTER_CROP);
            ImageLoader.get(this).load(info.bannerUrl, bg);
            hero.addView(bg, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        View scrim = new View(this);
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x66080A10, 0xBF080A10, 0xEB080A10}));
        hero.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.BOTTOM);
        col.setPadding(dp(20), dp(16), dp(20), dp(18));

        TextView badge = tv("MANGA  •  ONE PIECE ONLY  •  atsu.moe/manga/sVC2A", 10, Color.WHITE, true);
        badge.setBackground(roundBg(ACCENT, 14, 0, 0));
        badge.setPadding(dp(10), dp(3), dp(10), dp(3));
        col.addView(badge, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = tv(info.title.isEmpty() ? "ONE PIECE" : info.title, 32, Color.WHITE, true);
        title.setPadding(0, dp(6), 0, dp(2));
        col.addView(title);

        StringBuilder mb = new StringBuilder();
        if (!info.author.isEmpty()) mb.append(info.author).append("  •  ");
        if (sp.totalChapters > 0) mb.append(sp.totalChapters).append(" chapters");
        if (!info.released.isEmpty()) mb.append("  •  Since ").append(info.released);
        col.addView(tv(mb.toString(), 12, 0xFFE8EAF0, true));

        LinearLayout cta = new LinearLayout(this);
        cta.setOrientation(LinearLayout.HORIZONTAL);
        cta.setPadding(0, dp(10), 0, 0);
        TextView readBtn = tv(sp.hasProgress ? ("▶  Resume Ch. " + sp.resumeChapterLabel) : "▶  Read Ch. 1", 12, 0xFF111113, true);
        readBtn.setBackground(roundBg(Color.WHITE, 20, 0, 0));
        readBtn.setPadding(dp(18), dp(8), dp(18), dp(8));
        readBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (!sp.resumeChapterId.isEmpty()) openMangaReader(sp.resumeChapterId); }
        });
        cta.addView(readBtn);

        if (!sp.latestChapterId.isEmpty()) {
            TextView latBtn = tv("Latest: Ch. " + sp.latestChapterLabel, 12, Color.WHITE, true);
            latBtn.setBackground(roundBg(0xB8222630, 20, 0x33FFFFFF, 1));
            latBtn.setPadding(dp(16), dp(8), dp(16), dp(8));
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.leftMargin = dp(8);
            latBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openMangaReader(sp.latestChapterId); }
            });
            cta.addView(latBtn, llp);
        }
        col.addView(cta);
        hero.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(hero);

        if (mangaLoading || !mangaError.isEmpty()) {
            TextView st = tv(mangaLoading ? "Loading One Piece chapters from atsu.moe..." : mangaError, 12, mangaError.isEmpty() ? TEXT_SECONDARY : AMBER, false);
            st.setPadding(dp(20), dp(4), dp(20), dp(10));
            contentHost.addView(st);
        }
        if (allCh.isEmpty()) {
            if (!mangaLoading) loadMangaAsync(false);
            return;
        }

        contentHost.addView(buildSlimProgressBar(
                "Manga Progress", sp.percentComplete, sp.progressFraction, sp.priorAssumedCount,
                sp.completedChapters + "/" + sp.totalChapters + " read  •  " + sp.chaptersLeft + " left",
                "ch", sp.isCaughtUp));

        // Arc quick-jump pills
        HorizontalScrollView jScroll = new HorizontalScrollView(this);
        jScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout jRow = new LinearLayout(this);
        jRow.setOrientation(LinearLayout.HORIZONTAL);
        jRow.setPadding(dp(18), dp(10), dp(18), dp(4));
        String[][] jumps = new String[][]{
                {"Romance Dawn", "1"}, {"Arlong Park", "69"}, {"Alabasta", "155"}, {"Skypiea", "237"},
                {"Water 7", "322"}, {"Enies Lobby", "375"}, {"Marineford", "550"}, {"Timeskip", "598"},
                {"Dressrosa", "700"}, {"Whole Cake", "825"}, {"Wano", "909"}, {"Egghead", "1058"}, {"Elbaph", "1126"}
        };
        for (final String[] j : jumps) {
            TextView jp = tv(j[0] + " (" + j[1] + ")", 11, 0xFFC4C7D0, false);
            jp.setBackground(roundBg(0xFF16161B, 16, 0xFF26262F, 1));
            jp.setPadding(dp(11), dp(5), dp(11), dp(5));
            LinearLayout.LayoutParams jlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            jlp.rightMargin = dp(6);
            jp.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    double target = Double.parseDouble(j[1]);
                    for (Models.MangaChapter c : allCh) {
                        if (c.number >= target) { openMangaReader(c.id); return; }
                    }
                }
            });
            jRow.addView(jp, jlp);
        }
        jScroll.addView(jRow);
        contentHost.addView(jScroll);

        // Chapter range buckets (100 ch each for silky-smooth Android scrolling)
        LinkedHashMap<String, int[]> ranges = new LinkedHashMap<>();
        for (Models.MangaChapter c : allCh) {
            String rk = NormalOnePieceClient.rangeKeyFor(Math.max(1.0, c.number));
            int n = (int) Math.floor(Math.max(1.0, c.number));
            int[] b = ranges.get(rk);
            if (b == null) ranges.put(rk, new int[]{n, n});
            else { b[0] = Math.min(b[0], n); b[1] = Math.max(b[1], n); }
        }
        if (mangaSelectedRange.isEmpty() || !ranges.containsKey(mangaSelectedRange)) {
            double rNum = 1.0;
            for (Models.MangaChapter c : allCh) {
                if (c.id.equals(sp.resumeChapterId)) { rNum = Math.max(1.0, c.number); break; }
            }
            mangaSelectedRange = NormalOnePieceClient.rangeKeyFor(rNum);
        }

        HorizontalScrollView rScroll = new HorizontalScrollView(this);
        rScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout rRow = new LinearLayout(this);
        rRow.setOrientation(LinearLayout.HORIZONTAL);
        rRow.setPadding(dp(18), dp(6), dp(18), dp(8));
        for (Map.Entry<String, int[]> re : ranges.entrySet()) {
            final String rk = re.getKey();
            boolean sel = mangaSearch.isEmpty() && rk.equals(mangaSelectedRange);
            TextView pill = tv(re.getValue()[0] + "–" + re.getValue()[1], 11, sel ? 0xFF111113 : 0xFFC4C7D0, sel);
            pill.setBackground(roundBg(sel ? Color.WHITE : 0xFF16161B, 16, sel ? Color.WHITE : 0xFF26262F, 1));
            pill.setPadding(dp(12), dp(6), dp(12), dp(6));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.rightMargin = dp(6);
            pill.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { mangaSelectedRange = rk; mangaSearch = ""; renderCurrentView(); }
            });
            rRow.addView(pill, rlp);
        }
        rScroll.addView(rRow);
        contentHost.addView(rScroll);

        LinearLayout ctl = new LinearLayout(this);
        ctl.setOrientation(LinearLayout.HORIZONTAL);
        ctl.setGravity(Gravity.CENTER_VERTICAL);
        ctl.setPadding(dp(18), dp(4), dp(18), dp(10));
        final EditText sEt = new EditText(this);
        sEt.setHint("Filter chapter # or title...");
        sEt.setHintTextColor(TEXT_MUTED);
        sEt.setTextColor(Color.WHITE);
        sEt.setTextSize(12);
        sEt.setSingleLine(true);
        sEt.setText(mangaSearch);
        sEt.setBackground(roundBg(0xFF16161B, 16, 0xFF2B2B35, 1));
        sEt.setPadding(dp(12), dp(6), dp(12), dp(6));
        sEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                String q = s.toString();
                if (!q.equals(mangaSearch)) {
                    mangaSearch = q;
                    View list = contentHost.findViewWithTag("mg_list");
                    if (list instanceof LinearLayout) populateMangaRows((LinearLayout) list, allCh, progMap);
                }
            }
        });
        ctl.addView(sEt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView sortB = tv(mangaSortAsc ? "1 → Latest" : "Newest", 11, Color.WHITE, true);
        sortB.setBackground(roundBg(0xFF16161B, 16, 0xFF2B2B35, 1));
        sortB.setPadding(dp(12), dp(6), dp(12), dp(6));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.leftMargin = dp(8);
        sortB.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { mangaSortAsc = !mangaSortAsc; renderCurrentView(); }
        });
        ctl.addView(sortB, slp);
        contentHost.addView(ctl);

        LinearLayout listHost = new LinearLayout(this);
        listHost.setTag("mg_list");
        listHost.setOrientation(LinearLayout.VERTICAL);
        listHost.setPadding(dp(18), 0, dp(18), dp(16));
        populateMangaRows(listHost, allCh, progMap);
        contentHost.addView(listHost);
    }

    private void populateMangaRows(LinearLayout host, List<Models.MangaChapter> allCh, Map<String, Models.MangaProgress> progMap) {
        host.removeAllViews();
        String q = mangaSearch.trim().toLowerCase(Locale.US);
        List<Models.MangaChapter> list = new ArrayList<>();
        for (Models.MangaChapter c : allCh) {
            if (!q.isEmpty()) {
                if (!c.title.toLowerCase(Locale.US).contains(q) && !c.numberLabel.toLowerCase(Locale.US).contains(q)) continue;
            } else if (!NormalOnePieceClient.rangeKeyFor(Math.max(1.0, c.number)).equals(mangaSelectedRange)) {
                continue;
            }
            list.add(c);
        }
        if (!mangaSortAsc) Collections.reverse(list);
        int cap = Math.min(list.size(), 150);
        for (int i = 0; i < cap; i++) {
            final Models.MangaChapter ch = list.get(i);
            Models.MangaProgress pr = progMap.get(ch.id);
            final boolean done = pr != null && pr.completed;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(roundBg(SURFACE, 10, BORDER, 1));
            row.setPadding(dp(14), dp(11), dp(10), dp(11));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(6);

            TextView num = tv("Ch. " + ch.numberLabel, 12, done ? TEXT_MUTED : Color.WHITE, true);
            num.setMinWidth(dp(64));
            row.addView(num);

            TextView t = tv(ch.title, 12, done ? TEXT_SECONDARY : 0xFFECEEF4, false);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (ch.official) {
                TextView off = tv("Official", 9, GREEN, true);
                off.setBackground(roundBg(0x2210B981, 4, 0x5510B981, 1));
                off.setPadding(dp(6), dp(2), dp(6), dp(2));
                LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                olp.leftMargin = dp(6);
                row.addView(off, olp);
            }
            TextView chk = tv(done ? "✓" : "○", 15, done ? GREEN : 0x66FFFFFF, true);
            chk.setPadding(dp(10), dp(2), dp(6), dp(2));
            chk.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    db.saveMangaProgress(ch.id, ch.number, done ? 0 : Math.max(0, ch.pageCount - 1), ch.pageCount, !done);
                    renderCurrentView();
                }
            });
            row.addView(chk);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openMangaReader(ch.id); }
            });
            host.addView(row, lp);
        }
    }

    private void openMangaReader(String chapterId) {
        Intent i = new Intent(this, MangaReaderActivity.class);
        i.putExtra("chapter_id", chapterId);
        startActivity(i);
    }

    private View buildSlimProgressBar(String label, double pct, double frac, int prior, String rightText, String unit, boolean caughtUp) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundBg(SURFACE, 12, BORDER, 1));
        card.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(dp(18), 0, dp(18), dp(2));
        card.setLayoutParams(clp);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(tv(label, 12, Color.WHITE, true));
        TextView p = tv(String.format(Locale.US, "%.1f%%", pct), 10, caughtUp ? GREEN : 0xFFFF5A63, true);
        p.setBackground(roundBg(caughtUp ? 0x2610B981 : 0x2BE50914, 12, 0, 0));
        p.setPadding(dp(8), dp(2), dp(8), dp(2));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.leftMargin = dp(8);
        top.addView(p, plp);
        if (prior > 0) {
            TextView pr = tv("Includes " + prior + " prior " + unit, 9, 0xFF84B6FF, true);
            pr.setBackground(roundBg(0x243B82F6, 12, 0, 0));
            pr.setPadding(dp(7), dp(2), dp(7), dp(2));
            LinearLayout.LayoutParams prlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            prlp.leftMargin = dp(6);
            top.addView(pr, prlp);
        }
        top.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        top.addView(tv(rightText, 10, TEXT_SECONDARY, false));
        card.addView(top);

        FrameLayout track = new FrameLayout(this);
        track.setBackground(roundBg(0xFF2B2B36, 4, 0, 0));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5));
        tlp.topMargin = dp(7);
        View fill = new View(this);
        fill.setBackground(roundBg(caughtUp ? GREEN : ACCENT, 4, 0, 0));
        track.addView(fill, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
        final double f = Math.max(0.0, Math.min(1.0, frac));
        track.post(new Runnable() {
            @Override public void run() {
                ViewGroup.LayoutParams flp = fill.getLayoutParams();
                flp.width = (int) Math.round(track.getWidth() * f);
                fill.setLayoutParams(flp);
            }
        });
        card.addView(track, tlp);
        return card;
    }

    // ==================== DOWNLOADS / CACHE VIEW ====================
    private void renderDownloads() {
        LinearLayout pad = new LinearLayout(this);
        pad.setOrientation(LinearLayout.VERTICAL);
        pad.setPadding(dp(20), dp(20), dp(20), dp(20));
        pad.addView(tv("Stream Cache", 24, TEXT_PRIMARY, true));
        long bytes = SparseStream.totalCacheBytes(this);
        TextView sub = tv("Disk used: " + Models.formatBytes(bytes) + "  ·  Finished episodes auto-delete unless pinned.", 13, TEXT_SECONDARY, false);
        sub.setPadding(0, dp(4), 0, dp(14));
        pad.addView(sub);

        TextView clearBtn = tv("Clear All Cache", 13, Color.WHITE, true);
        clearBtn.setBackground(roundBg(ACCENT, 8, 0, 0));
        clearBtn.setPadding(dp(16), dp(10), dp(16), dp(10));
        clearBtn.setGravity(Gravity.CENTER);
        clearBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                long freed = state.clearAllCache(MainActivity.this);
                Toast.makeText(MainActivity.this, "Cleared " + Models.formatBytes(freed), Toast.LENGTH_SHORT).show();
                renderCurrentView();
            }
        });
        pad.addView(clearBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        for (final SparseStream s : new ArrayList<>(state.streams.values())) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(roundBg(SURFACE, 10, BORDER, 1));
            card.setPadding(dp(14), dp(12), dp(14), dp(12));
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.topMargin = dp(12);
            card.addView(tv(s.title, 14, TEXT_PRIMARY, true));
            ChunkBarView cb = new ChunkBarView(this);
            cb.setRanges(s.normalizedRanges(), s.complete);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8));
            bLp.topMargin = dp(8);
            bLp.bottomMargin = dp(6);
            card.addView(cb, bLp);
            int pct = (int) Math.round(s.progressFraction() * 100);
            card.addView(tv(pct + "%  ·  " + Models.formatBytes(s.downloadedBytes()) + " / " + Models.formatBytes(s.totalSize), 11, TEXT_SECONDARY, false));
            pad.addView(card, cLp);
        }
        contentHost.addView(pad);
    }

    // ==================== SETTINGS VIEW ====================
    private void renderSettings() {
        LinearLayout pad = new LinearLayout(this);
        pad.setOrientation(LinearLayout.VERTICAL);
        pad.setPadding(dp(20), dp(20), dp(20), dp(20));
        pad.addView(tv("Settings", 24, TEXT_PRIMARY, true));

        addSettingToggle(pad, "Auto-delete finished episodes", "Removes cached video files once you finish and move on", "auto_delete_finished", true);
        addSettingToggle(pad, "Auto-next episode", "Shows a single countdown card at the real end of each episode", "auto_next_enabled", true);
        addSettingToggle(pad, "Auto-skip intros", "Automatically skips intros without pressing (with Undo)", "auto_skip_intro", false);
        addSettingToggle(pad, "Subtitles enabled by default", "Loads One Pace CC/English subs automatically", "subtitles_enabled", true);
        addSettingToggle(pad, "Prefer English CC (dubtitles)", "Word-for-word English dub captions when available", "subtitle_prefer_cc", true);
        addSettingToggle(pad, "Dark box behind subtitles", "Off uses crisp outlined text", "subtitle_bg_box", false);

        // Preferred resolution
        addChoiceRow(pad, "Preferred Resolution", "preferred_resolution", new String[]{"1080", "720", "480"},
                new String[]{"1080p", "720p", "480p"}, String.valueOf(db.getInt("preferred_resolution", 1080)));
        addChoiceRow(pad, "Quick Skip Intro Length", "quick_skip_seconds", new String[]{"60", "85", "90", "105", "120"},
                new String[]{"60s", "85s", "90s", "105s", "120s"}, String.valueOf(db.getInt("quick_skip_seconds", 85)));

        // Optional Pixeldrain API key
        LinearLayout pdCard = new LinearLayout(this);
        pdCard.setOrientation(LinearLayout.VERTICAL);
        pdCard.setBackground(roundBg(SURFACE, 10, BORDER, 1));
        pdCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        pdCard.addView(tv("Pixeldrain API Key (Optional)", 14, TEXT_PRIMARY, true));
        final EditText keyEt = new EditText(this);
        keyEt.setHint("Leave blank for free streaming");
        keyEt.setHintTextColor(TEXT_MUTED);
        keyEt.setTextColor(TEXT_PRIMARY);
        keyEt.setText(db.getString("pixeldrain_api_key", ""));
        pdCard.addView(keyEt);
        TextView saveKey = tv("Save Key", 12, Color.WHITE, true);
        saveKey.setBackground(roundBg(ACCENT, 6, 0, 0));
        saveKey.setPadding(dp(14), dp(8), dp(14), dp(8));
        saveKey.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                db.putString("pixeldrain_api_key", keyEt.getText().toString().trim());
                Toast.makeText(MainActivity.this, "Saved Pixeldrain key", Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams skLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        skLp.topMargin = dp(8);
        pdCard.addView(saveKey, skLp);
        pad.addView(pdCard, lp);

        contentHost.addView(pad);
    }

    private void addSettingToggle(LinearLayout parent, String title, String sub, final String key, boolean def) {
        final boolean val = db.getBool(key, def);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(roundBg(SURFACE, 10, BORDER, 1));
        row.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(tv(title, 14, TEXT_PRIMARY, true));
        col.addView(tv(sub, 11, TEXT_MUTED, false));
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView pill = tv(val ? "ON" : "OFF", 11, Color.WHITE, true);
        pill.setBackground(roundBg(val ? ACCENT : 0xFF32323D, 14, 0, 0));
        pill.setPadding(dp(14), dp(6), dp(14), dp(6));
        row.addView(pill);
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { db.putBool(key, !val); renderCurrentView(); }
        });
        parent.addView(row, lp);
    }

    private void addChoiceRow(LinearLayout parent, String title, final String key, final String[] vals, String[] labels, String cur) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundBg(SURFACE, 10, BORDER, 1));
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        card.addView(tv(title, 14, TEXT_PRIMARY, true));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(8), 0, 0);
        for (int i = 0; i < vals.length; i++) {
            final String vStr = vals[i];
            boolean sel = vStr.equals(cur);
            TextView b = tv(labels[i], 12, sel ? Color.WHITE : TEXT_SECONDARY, sel);
            b.setBackground(roundBg(sel ? ACCENT : BG, 14, sel ? ACCENT : BORDER, 1));
            b.setPadding(dp(12), dp(6), dp(12), dp(6));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.rightMargin = dp(8);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { db.putString(key, vStr); renderCurrentView(); }
            });
            row.addView(b, blp);
        }
        card.addView(row);
        parent.addView(card, lp);
    }

    // ---------- Helpers ----------
    private List<Models.Episode> buildContinueWatching(Map<String, Models.Progress> progMap) {
        continueActionLabels.clear();
        List<Models.Episode> out = new ArrayList<>();
        Set<String> seen = new java.util.HashSet<>();
        for (Models.Progress p : db.getRecentProgress(20)) {
            Models.Episode ep = state.episodeIndex.get(p.episodeKey);
            if (ep == null) continue;
            if (!p.completed && p.positionSec >= 3.0) {
                continueActionLabels.put(ep.episodeKey, "Resume at " + Models.formatTime(p.positionSec));
                out.add(ep);
                seen.add(ep.episodeKey);
            } else if (p.completed) {
                Models.Episode nxt = state.findNextEpisode(db, p.episodeKey);
                if (nxt != null && !seen.contains(nxt.episodeKey)) {
                    Models.Progress np = progMap.get(nxt.episodeKey);
                    if (np == null || !np.completed) {
                        continueActionLabels.put(nxt.episodeKey, "Next Episode");
                        out.add(nxt);
                        seen.add(nxt.episodeKey);
                    }
                }
            }
            if (out.size() >= 10) break;
        }
        return out;
    }

    private Models.Episode firstSeriesEpisode() {
        for (Models.Arc a : state.arcs) {
            if (a.special) continue;
            Models.MuhnFolder mf = state.muhnFolders.get(a.slug);
            List<Models.MuhnFile> mFiles = mf != null ? mf.files : Collections.<Models.MuhnFile>emptyList();
            List<Models.Episode> eps = CatalogClient.buildArcEpisodes(a, mFiles, "auto", db.getInt("preferred_resolution", 1080), true);
            if (!eps.isEmpty()) return eps.get(0);
        }
        return null;
    }

    private boolean arcHasProgress(Models.Arc a, Map<String, Models.Progress> progMap) {
        for (Models.Progress p : progMap.values()) {
            if (a.slug.equals(p.arcSlug) && (p.completed || p.positionSec > 5)) return true;
        }
        return false;
    }

    private boolean arcAllWatched(Models.Arc a, Map<String, Models.Progress> progMap) {
        Models.MuhnFolder mf = state.muhnFolders.get(a.slug);
        List<Models.MuhnFile> mFiles = mf != null ? mf.files : Collections.<Models.MuhnFile>emptyList();
        List<Models.Episode> eps = CatalogClient.buildArcEpisodes(
                a, mFiles, "auto", db.getInt("preferred_resolution", 1080), db.getBool("show_sub_fallback", true));
        if (eps.isEmpty()) return false;
        int done = 0;
        for (Models.Episode ep : eps) {
            Models.Progress p = progMap.get(ep.episodeKey);
            if (p != null && p.completed) done++;
        }
        return done >= eps.size();
    }
}
