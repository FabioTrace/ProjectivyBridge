package com.firehome.manager;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.AppOpsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Debug;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.util.Log;
import android.util.DisplayMetrics;
import android.view.FrameMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.text.DateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Native, remote-friendly Fire TV launcher manager with HOME routing and recovery controls.
 * Compatible with Android API 25–36 (Android-based Fire OS 6/7/8/14/16).
 */
public final class ManagerActivity extends Activity {
    private static final int REQ_PICK_APK = 4102;
    private static final String APP_VERSION = ProductIdentity.VERSION;

    private static final int BG = 0xFF070C14;
    private static final int PANEL = 0xFF0F1826;
    private static final int PANEL_ALT = 0xFF162336;
    private static final int PANEL_FOCUS = 0xFF1A3550;
    private static final int BORDER = 0xFF21324B;
    private static final int ACCENT = 0xFF38BDF8;
    private static final int TEXT = 0xFFF8FAFC;
    private static final int MUTED = 0xFF9FB2C9;
    private static final int OK = 0xFF34D399;
    private static final int WARN = 0xFFFBBF24;
    private static final int CRIT = 0xFFF87171;

    private static final String[] PAGES = {"INÍCIO", "LAUNCHERS", "DESEMPENHO", "CONFIGURAÇÕES", "REGISTROS"};

    private LinearLayout pageContent;
    private TextView globalStatus;
    private TextView headerSubtitle;
    private TextView homeEngineStateValue;
    private TextView homeRamValue;
    private TextView homeLatencyValue;
    private TextView homeAutoCleanupValue;
    private TextView homeOverrideValue;
    private RamBarView homeRamBar;
    private TextView settingsEngineStateValue;
    private TextView settingsUsageStateValue;
    private TextView settingsAutoCleanupValue;
    private TextView settingsOverrideValue;

    private TextView launcherReleaseStatus;
    private String lastReleasePkg;
    private String lastReleaseUrl;
    private String lastReleaseDigest;
    private String lastReleaseTag;
    private String lastReleaseAssetName;
    private boolean latestCheckInProgress;
    private File pendingApk;
    private String pendingApkPackage;
    private boolean waitingForInstallPermission;
    private volatile boolean downloadInProgress;

    private String currentPage = "INÍCIO";
    private boolean lastRenderedPortrait;
    private boolean uiDetached;
    private Object backInvokedDispatcher;
    private Object backInvokedCallback;
    private boolean backInvokedRegistered;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService workerExecutor = Executors.newSingleThreadExecutor();
    private SharedPreferences history;

    private final Map<String, LinearLayout> navButtons = new HashMap<>();
    private final Map<String, ImageView> navIcons = new HashMap<>();
    private final Map<String, TextView> navLabels = new HashMap<>();

    // Live profiling runs only while Desempenho is visible.
    private boolean performanceMonitorRunning;
    private boolean frameMetricsRegistered;
    private boolean benchmarkRunning;
    private volatile int lastTrimLevelSeen = -1;
    private int scanGeneration;
    private int cleanupGeneration;

    private TextView perfRamValue;
    private TextView perfPressureValue;
    private RamBarView perfRamBar;
    private TextView perfPssValue;
    private TextView perfHeapValue;
    private TextView perfCpuValue;
    private TextView perfThermalValue;
    private TextView perfFrameValue;
    private TextView perfTrimValue;
    private TextView perfHomeLatencyValue;
    private TextView perfHomeAverageValue;
    private TextView benchmarkValue;
    private MemoryTrendView memoryTrendView;

    private TextView processScanStatus;
    private TextView processCleanupResult;
    private Button batchCleanupButton;
    private LinearLayout processResults;
    private final List<ProcessCandidate> currentCandidates = new ArrayList<>();
    private final Set<String> autoRestartedPackages = new HashSet<>();

    private long lastRamBeforeCleanup = -1L;
    private long lastRamAfterCleanup = -1L;
    private long cpuPreviousWallMs = -1L;
    private long cpuPreviousMs = -1L;
    private double latestProcessCpuPercent = -1.0;
    private long frameCount;
    private long slowFrameCount;
    private long droppedFrameCallbacks;
    private long frameDurationTotalNs;
    private long maxFrameDurationNs;
    private long benchmarkStartedAt;
    private long benchmarkRamSum;
    private long benchmarkRamMin = Long.MAX_VALUE;
    private long benchmarkRamMax;
    private long benchmarkFirstRam = -1L;
    private long benchmarkLastRam = -1L;
    private int benchmarkSamples;
    private double benchmarkCpuPeak;
    private long benchmarkFramesAtStart;
    private long benchmarkSlowFramesAtStart;
    private long benchmarkDroppedCallbacksAtStart;

    private final Runnable performanceTicker = new Runnable() {
        @Override public void run() {
            if (!performanceMonitorRunning || !"DESEMPENHO".equals(currentPage) || isFinishing()) return;
            samplePerformance();
            main.postDelayed(this, benchmarkRunning ? 1000L : 2000L);
        }
    };

    private final Runnable homeTicker = new Runnable() {
        @Override public void run() {
            if (uiDetached || !"INÍCIO".equals(currentPage) || isFinishing()) return;
            refreshDynamicStatus();
            main.postDelayed(this, 3000L);
        }
    };

    private final Window.OnFrameMetricsAvailableListener frameMetricsListener =
            new Window.OnFrameMetricsAvailableListener() {
        @Override public void onFrameMetricsAvailable(Window window, FrameMetrics metrics, int dropCount) {
            if (!performanceMonitorRunning || !"DESEMPENHO".equals(currentPage)) return;
            droppedFrameCallbacks += Math.max(0, dropCount);
            long total = metrics.getMetric(FrameMetrics.TOTAL_DURATION);
            long deadline = frameDeadlineNs(metrics);
            boolean first = metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) != 0L;
            if (first || total <= 0L || deadline <= 0L) return;
            frameCount++;
            frameDurationTotalNs += total;
            if (total > deadline) slowFrameCount++;
            if (total > maxFrameDurationNs) maxFrameDurationNs = total;
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        applyImmersiveUi();
        history = getSharedPreferences("manager_history", MODE_PRIVATE);
        syncPendingApkFromDisk();
        logEvent("Gerenciador aberto (v" + APP_VERSION + ")");
        buildShell();
        showPage("INÍCIO");
        registerPredictiveBackCallback();
    }

    /**
     * Keeps the TV canvas immersive while respecting safe insets on Android 15/16,
     * where edge-to-edge is enforced for apps targeting API 35+.
     */
    private void applyImmersiveUi() {
        try {
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            getWindow().getDecorView().setSystemUiVisibility(flags);
        } catch (Throwable ignored) { }
    }

    private void applySafeInsets(View root) {
        if (root == null || Build.VERSION.SDK_INT < 35) return;
        final int baseLeft = root.getPaddingLeft();
        final int baseTop = root.getPaddingTop();
        final int baseRight = root.getPaddingRight();
        final int baseBottom = root.getPaddingBottom();
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            // Stable insets remain available while immersive system bars are temporarily hidden.
            int left = Math.max(0, insets.getStableInsetLeft());
            int top = Math.max(0, insets.getStableInsetTop());
            int right = Math.max(0, insets.getStableInsetRight());
            int bottom = Math.max(0, insets.getStableInsetBottom());
            view.setPadding(baseLeft + left, baseTop + top,
                    baseRight + right, baseBottom + bottom);
            return insets;
        });
        root.requestApplyInsets();
    }

    /** Uses the public predictive-back callback through reflection to preserve minSdk 25. */
    private void registerPredictiveBackCallback() {
        if (Build.VERSION.SDK_INT < 33 || backInvokedRegistered) return;
        try {
            Class<?> callbackClass = Class.forName("android.window.OnBackInvokedCallback");
            Class<?> dispatcherClass = Class.forName("android.window.OnBackInvokedDispatcher");
            Object dispatcher = Activity.class.getMethod("getOnBackInvokedDispatcher").invoke(this);
            Object callback = java.lang.reflect.Proxy.newProxyInstance(
                    callbackClass.getClassLoader(), new Class<?>[] { callbackClass },
                    (proxy, method, args) -> {
                        if ("onBackInvoked".equals(method.getName())) {
                            handleBackNavigation();
                            return null;
                        }
                        if ("toString".equals(method.getName())) return "FireHomeBridgeBackCallback";
                        if ("hashCode".equals(method.getName())) return Integer.valueOf(System.identityHashCode(proxy));
                        if ("equals".equals(method.getName())) return Boolean.valueOf(args != null && args.length == 1 && proxy == args[0]);
                        return null;
                    });
            dispatcherClass.getMethod("registerOnBackInvokedCallback", Integer.TYPE, callbackClass)
                    .invoke(dispatcher, Integer.valueOf(0), callback);
            backInvokedDispatcher = dispatcher;
            backInvokedCallback = callback;
            backInvokedRegistered = true;
        } catch (Throwable failure) {
            // Legacy onBackPressed remains as a fallback if the OEM has an incomplete API.
            android.util.Log.w(ProductIdentity.LOG_TAG, "Predictive Back indisponível; usando fallback", failure);
        }
    }

    private void unregisterPredictiveBackCallback() {
        if (!backInvokedRegistered || backInvokedDispatcher == null || backInvokedCallback == null) return;
        try {
            Class<?> callbackClass = Class.forName("android.window.OnBackInvokedCallback");
            Class<?> dispatcherClass = Class.forName("android.window.OnBackInvokedDispatcher");
            dispatcherClass.getMethod("unregisterOnBackInvokedCallback", callbackClass)
                    .invoke(backInvokedDispatcher, backInvokedCallback);
        } catch (Throwable failure) {
            android.util.Log.w(ProductIdentity.LOG_TAG, "Não foi possível remover callback Back", failure);
        } finally {
            backInvokedDispatcher = null;
            backInvokedCallback = null;
            backInvokedRegistered = false;
        }
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyImmersiveUi();
    }

    @Override protected void onStart() {
        super.onStart();
        if (uiDetached && !isFinishing()) {
            uiDetached = false;
            buildShell();
            showPage(currentPage);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        boolean masterEnabled = getSharedPreferences(HomeLogcatWatcher.LEGACY_PREFS, MODE_PRIVATE)
                .getBoolean("master_enabled", true);
        if (Build.VERSION.SDK_INT < 28) {
            if (masterEnabled && RamGuardian.hasUsageAccess(this)) Keeper.start(this);
            else Keeper.stop(this);
        }
        if (Build.VERSION.SDK_INT >= 28) {
            if (Build.VERSION.SDK_INT == 28 && masterEnabled && isGuardServiceEnabled()) AlarmTuning.engage(this);
            else AlarmTuning.release(this);
            Guard.refreshAlarmTuning();
        }
        if (waitingForInstallPermission) {
            waitingForInstallPermission = false;
            if (canInstallUnknownSources() && pendingApk != null && pendingApk.exists()) {
                startInstaller(pendingApk);
            }
        }
        refreshDynamicStatus();
        if ("DESEMPENHO".equals(currentPage)) startPerformanceMonitor();
        else if ("LAUNCHERS".equals(currentPage)) showPage("LAUNCHERS");
        cleanupInstalledApks();
    }

    /** Frees private Downloads storage once downloaded APK matches or trails installed version. */
    private void cleanupInstalledApks() {
        if (downloadInProgress) return;
        workerExecutor.execute(() -> {
            try {
                File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (dir == null || !dir.isDirectory()) return;
                File[] files = dir.listFiles();
                if (files == null) return;
                PackageManager pm = getPackageManager();
                for (File f : files) {
                    if (f == null || !f.isFile()) continue;
                    String name = f.getName();
                    if (name.endsWith(".part") && !downloadInProgress) {
                        f.delete();
                        continue;
                    }
                    if (!LauncherCatalog.isSafeApkFilename(name)) continue;
                    PackageInfo archive = pm.getPackageArchiveInfo(f.getAbsolutePath(), 0);
                    if (archive == null || archive.packageName == null) {
                        f.delete();
                        continue;
                    }
                    try {
                        PackageInfo installed = pm.getPackageInfo(archive.packageName, 0);
                        if (installed != null && installed.versionCode >= archive.versionCode) {
                            f.delete();
                        }
                    } catch (PackageManager.NameNotFoundException ignored) { }
                }
            } catch (Throwable ignored) { }
        });
    }

    @Override protected void onStop() {
        stopPerformanceMonitor();
        main.removeCallbacks(homeTicker);
        if (processResults != null) processResults.removeAllViews();
        currentCandidates.clear();
        super.onStop();
    }

    @Override protected void onDestroy() {
        unregisterPredictiveBackCallback();
        stopPerformanceMonitor();
        main.removeCallbacksAndMessages(null);
        workerExecutor.shutdownNow();
        super.onDestroy();
    }

    private void handleBackNavigation() {
        if (!"INÍCIO".equals(currentPage) && !uiDetached && pageContent != null) {
            showPage("INÍCIO");
        } else {
            finish();
        }
    }

    @Override public void onBackPressed() {
        handleBackNavigation();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        lastTrimLevelSeen = level;
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            stopPerformanceMonitor();
            if (!benchmarkRunning) releaseUiResources();
        }
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE
                && !waitingForInstallPermission && !benchmarkRunning && !isFinishing()) {
            finish();
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_APK && resultCode == RESULT_OK && data != null && data.getData() != null) {
            importExternalApkFromUri(data.getData());
        }
    }

    private void releaseUiResources() {
        if (uiDetached) return;
        uiDetached = true;
        scanGeneration++;
        cleanupGeneration++;
        main.removeCallbacks(homeTicker);
        if (memoryTrendView != null) memoryTrendView.clearSamples();
        if (processResults != null) processResults.removeAllViews();
        if (pageContent != null) pageContent.removeAllViews();
        navButtons.clear();
        navIcons.clear();
        navLabels.clear();
        currentCandidates.clear();
        pageContent = null;
        globalStatus = null;
        headerSubtitle = null;
        homeEngineStateValue = null;
        homeRamValue = null;
        homeLatencyValue = null;
        homeAutoCleanupValue = null;
        homeOverrideValue = null;
        homeRamBar = null;
        settingsEngineStateValue = null;
        settingsUsageStateValue = null;
        settingsAutoCleanupValue = null;
        settingsOverrideValue = null;
        launcherReleaseStatus = null;
        perfRamValue = null;
        perfPressureValue = null;
        perfRamBar = null;
        perfPssValue = null;
        perfHeapValue = null;
        perfCpuValue = null;
        perfThermalValue = null;
        perfFrameValue = null;
        perfTrimValue = null;
        perfHomeLatencyValue = null;
        perfHomeAverageValue = null;
        benchmarkValue = null;
        memoryTrendView = null;
        processScanStatus = null;
        processCleanupResult = null;
        batchCleanupButton = null;
        processResults = null;
        try { setContentView(new View(this)); }
        catch (Throwable ignored) { }
    }

    private void syncPendingApkFromDisk() {
        try {
            File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (dir == null || !dir.isDirectory()) return;
            File[] files = dir.listFiles();
            if (files == null) return;
            File newest = null;
            for (File f : files) {
                if (f != null && f.isFile() && LauncherCatalog.isSafeApkFilename(f.getName()) && f.length() >= 300000L) {
                    if (newest == null || f.lastModified() > newest.lastModified()) newest = f;
                }
            }
            if (newest != null) {
                pendingApk = newest;
                PackageInfo info = getPackageManager().getPackageArchiveInfo(newest.getAbsolutePath(), 0);
                pendingApkPackage = info != null ? info.packageName : null;
            }
        } catch (Throwable ignored) { }
    }

    private boolean isPortrait() {
        Configuration cfg = getResources().getConfiguration();
        if (cfg != null && cfg.orientation == Configuration.ORIENTATION_PORTRAIT) return true;
        if (cfg != null && cfg.orientation == Configuration.ORIENTATION_LANDSCAPE) return false;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        return dm != null && dm.heightPixels > dm.widthPixels;
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (uiDetached) return;
        boolean portraitNow = isPortrait();
        if (portraitNow != lastRenderedPortrait) {
            String activePage = currentPage;
            buildShell();
            showPage(activePage);
            LinearLayout activeNav = navButtons.get(activePage);
            if (activeNav != null) activeNav.requestFocus();
        }
    }

    private int dp(float value) { return (int) (value * getResources().getDisplayMetrics().density + 0.5f); }

    private GradientDrawable panelDrawable(int color, int strokeColor, int strokeWidth, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        if (strokeWidth > 0) d.setStroke(dp(strokeWidth), strokeColor);
        return d;
    }

    private Drawable resolveVectorIcon(String drawableName, int fallbackResId, int tintColor) {
        try {
            int id = getResources().getIdentifier(drawableName, "drawable", getPackageName());
            Drawable d = getResources().getDrawable(id != 0 ? id : fallbackResId, getTheme());
            if (d != null) {
                d = d.mutate();
                d.setColorFilter(tintColor, PorterDuff.Mode.SRC_IN);
            }
            return d;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void buildShell() {
        boolean portrait = isPortrait();
        lastRenderedPortrait = portrait;
        navButtons.clear();
        navIcons.clear();
        navLabels.clear();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(portrait ? 14 : 32), dp(portrait ? 12 : 20), dp(portrait ? 14 : 32), dp(portrait ? 10 : 14));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setOrientation(LinearLayout.HORIZONTAL);
        ImageView brandIcon = new ImageView(this);
        try { brandIcon.setImageDrawable(getPackageManager().getApplicationIcon(getPackageName())); }
        catch (Exception ignored) { brandIcon.setImageResource(android.R.drawable.ic_menu_view); }
        brandIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int iconSize = dp(portrait ? 38 : 44);
        LinearLayout.LayoutParams brandIconLp = new LinearLayout.LayoutParams(iconSize, iconSize);
        brandIconLp.rightMargin = dp(portrait ? 10 : 14);
        header.addView(brandIcon, brandIconLp);

        LinearLayout titleWrap = new LinearLayout(this);
        titleWrap.setOrientation(LinearLayout.VERTICAL);
        TextView brand = text(ProductIdentity.NAME, portrait ? 17 : 21, TEXT, true);
        // Let the header title wrap on narrow TV resolutions instead of clipping.
        titleWrap.addView(brand);
        LauncherCatalog.Target active = LauncherController.getActiveTarget(this);
        headerSubtitle = text("Launchers · HOME · desempenho · Alvo: " + active.label, 11, MUTED, false);
        headerSubtitle.setSingleLine(false);
        titleWrap.addView(headerSubtitle);
        header.addView(titleWrap, new LinearLayout.LayoutParams(0, -2, 1));

        TextView version = text(safe(Build.MODEL) + " · v" + APP_VERSION, 11, ACCENT, true);
        version.setSingleLine(false);
        LinearLayout.LayoutParams verLp = new LinearLayout.LayoutParams(-2, -2);
        verLp.leftMargin = dp(8);
        header.addView(version, verLp);
        root.addView(header);

        ScrollView scroll = new ScrollView(this);
        final int scrollId = 2001;
        scroll.setId(scrollId);
        scroll.setFillViewport(true);

        final int[] navIds = { 1001, 1002, 1003, 1004, 1005 };
        LinearLayout navWrapper = new LinearLayout(this);
        navWrapper.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams navWrapLp = new LinearLayout.LayoutParams(-1, -2);
        navWrapLp.topMargin = dp(portrait ? 10 : 12);
        navWrapLp.bottomMargin = dp(portrait ? 8 : 12);

        if (!portrait) {
            LinearLayout navRow = new LinearLayout(this);
            navRow.setOrientation(LinearLayout.HORIZONTAL);
            navRow.setGravity(Gravity.CENTER_VERTICAL);
            for (int i = 0; i < PAGES.length; i++) {
                LinearLayout item = navItem(PAGES[i], false);
                item.setId(navIds[i]);
                item.setNextFocusLeftId(navIds[(i - 1 + PAGES.length) % PAGES.length]);
                item.setNextFocusRightId(navIds[(i + 1) % PAGES.length]);
                item.setNextFocusDownId(scrollId);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
                lp.setMargins(dp(4), 0, dp(4), 0);
                navRow.addView(item, lp);
            }
            navWrapper.addView(navRow, new LinearLayout.LayoutParams(-1, -2));
        } else {
            int[][] portraitRows = new int[][] { { 0, 1 }, { 2, 3 }, { 4 } };
            for (int r = 0; r < portraitRows.length; r++) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                int[] indices = portraitRows[r];
                for (int c = 0; c < indices.length; c++) {
                    int idx = indices[c];
                    LinearLayout item = navItem(PAGES[idx], true);
                    item.setId(navIds[idx]);
                    item.setNextFocusLeftId(navIds[(idx - 1 + PAGES.length) % PAGES.length]);
                    item.setNextFocusRightId(navIds[(idx + 1) % PAGES.length]);
                    item.setNextFocusUpId(r == 0 ? navIds[4] : navIds[r == 1 ? idx - 2 : 2]);
                    item.setNextFocusDownId(r == 2 ? scrollId : navIds[Math.min(4, idx + 2)]);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
                    lp.setMargins(dp(3), 0, dp(3), r < portraitRows.length - 1 ? dp(6) : 0);
                    row.addView(item, lp);
                }
                navWrapper.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
        }
        root.addView(navWrapper, navWrapLp);

        pageContent = new LinearLayout(this);
        pageContent.setOrientation(LinearLayout.VERTICAL);
        pageContent.setPadding(0, dp(2), 0, dp(14));
        scroll.addView(pageContent, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        globalStatus = text("", portrait ? 11 : 12, MUTED, false);
        globalStatus.setPadding(dp(2), dp(8), dp(2), 0);
        globalStatus.setVisibility(View.GONE);
        root.addView(globalStatus);
        applySafeInsets(root);
        setContentView(root);
        if (Build.VERSION.SDK_INT >= 35) root.requestApplyInsets();
    }

    private void setGlobalNotice(String msg) {
        if (globalStatus == null) return;
        if (msg == null || msg.trim().isEmpty()) {
            globalStatus.setText("");
            globalStatus.setVisibility(View.GONE);
        } else {
            globalStatus.setText(msg);
            globalStatus.setVisibility(View.VISIBLE);
        }
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }

    private String iconNameForPage(String page) {
        if ("INÍCIO".equals(page)) return "ic_fhm_home";
        if ("LAUNCHERS".equals(page)) return "ic_fhm_launchers";
        if ("DESEMPENHO".equals(page)) return "ic_fhm_perf";
        if ("CONFIGURAÇÕES".equals(page)) return "ic_fhm_settings";
        return "ic_fhm_logs";
    }

    private int fallbackIconForPage(String page) {
        if ("INÍCIO".equals(page)) return android.R.drawable.ic_menu_view;
        if ("LAUNCHERS".equals(page)) return android.R.drawable.ic_menu_sort_by_size;
        if ("DESEMPENHO".equals(page)) return android.R.drawable.ic_menu_manage;
        if ("CONFIGURAÇÕES".equals(page)) return android.R.drawable.ic_menu_preferences;
        return android.R.drawable.ic_menu_recent_history;
    }

    private String displayLabelForPage(String page) {
        if ("INÍCIO".equals(page)) return "Início";
        if ("LAUNCHERS".equals(page)) return "Launchers";
        if ("DESEMPENHO".equals(page)) return "Desempenho";
        if ("CONFIGURAÇÕES".equals(page)) return "Configurações";
        return "Registros";
    }

    private LinearLayout navItem(final String page, boolean portrait) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.HORIZONTAL);
        item.setGravity(Gravity.CENTER);
        item.setMinimumHeight(dp(portrait ? 42 : 46));
        item.setPadding(dp(portrait ? 6 : 10), dp(8), dp(portrait ? 6 : 10), dp(8));
        item.setFocusable(true);
        item.setClickable(true);
        ImageView icon = new ImageView(this);
        Drawable d = resolveVectorIcon(iconNameForPage(page), fallbackIconForPage(page), ACCENT);
        if (d != null) icon.setImageDrawable(d);
        int iconDim = dp(portrait ? 15 : 17);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(iconDim, iconDim);
        iconLp.rightMargin = dp(portrait ? 5 : 7);
        item.addView(icon, iconLp);
        TextView label = text(displayLabelForPage(page), portrait ? 12 : 12, TEXT, true);
        label.setSingleLine(false);
        label.setMaxLines(2);
        label.setGravity(Gravity.CENTER);
        item.addView(label);
        navButtons.put(page, item);
        navIcons.put(page, icon);
        navLabels.put(page, label);
        applyNavStyle(page, false);
        item.setOnFocusChangeListener((v, focused) -> applyNavStyle(page, focused));
        item.setOnClickListener(v -> showPage(page));
        return item;
    }

    private void applyNavStyle(String page, boolean focused) {
        LinearLayout item = navButtons.get(page);
        ImageView icon = navIcons.get(page);
        TextView label = navLabels.get(page);
        if (item == null || icon == null || label == null) return;
        boolean active = page.equals(currentPage);
        int bg = focused ? PANEL_FOCUS : (active ? 0xFF15304A : PANEL_ALT);
        int stroke = focused ? ACCENT : (active ? 0xFF2F7CA6 : BORDER);
        int strokeWidth = focused ? 3 : (active ? 2 : 1);
        item.setBackground(panelDrawable(bg, stroke, strokeWidth, 12));
        item.setScaleX(focused ? 1.03f : 1f);
        item.setScaleY(focused ? 1.03f : 1f);
        int iconTint = focused ? TEXT : (active ? ACCENT : MUTED);
        Drawable d = resolveVectorIcon(iconNameForPage(page), fallbackIconForPage(page), iconTint);
        if (d != null) icon.setImageDrawable(d);
        label.setTextColor(focused || active ? TEXT : MUTED);
    }

    private void refreshNavStyles() {
        for (String page : PAGES) {
            LinearLayout item = navButtons.get(page);
            applyNavStyle(page, item != null && item.hasFocus());
        }
    }

    private String iconNameForAction(String label) {
        String upper = label == null ? "" : label.toUpperCase(Locale.US);
        if (upper.contains("ATUALIZ") || upper.contains("BAIXAR") || upper.contains("INSTALAR") || upper.contains("VERIFICAR") || upper.contains("APK")) return "ic_fhm_update";
        if (upper.contains("LAUNCHER") || upper.contains("CATÁLOGO") || upper.contains("USAR NO HOME") || upper.contains("RECUPERAÇÃO")) return "ic_fhm_launchers";
        if (upper.contains("LIBERAR") || upper.contains("RAM") || upper.contains("ANALISAR") || upper.contains("GUARDIÃO")) return "ic_fhm_ram";
        if (upper.contains("TESTE") || upper.contains("DESEMPENHO")) return "ic_fhm_perf";
        if (upper.contains("ABRIR ") || upper.contains("HOME")) return "ic_fhm_home";
        if (upper.contains("REGISTRO") || upper.contains("HISTÓRICO")) return "ic_fhm_logs";
        if (upper.contains("CONFIG") || upper.contains("ACESSIBILIDADE") || upper.contains("USO DE APPS") || upper.contains("TRANSIÇÃO") || upper.contains("COBERTURA")) return "ic_fhm_settings";
        return "ic_fhm_perf";
    }

    private Button actionButton(String label, boolean compact) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(TEXT);
        b.setTextSize(compact ? 11 : 13);
        b.setAllCaps(false);
        b.setSingleLine(false);
        b.setGravity(Gravity.CENTER);
        Drawable actionIcon = resolveVectorIcon(iconNameForAction(label), android.R.drawable.ic_menu_info_details, ACCENT);
        if (actionIcon != null) {
            b.setCompoundDrawablesWithIntrinsicBounds(actionIcon, null, null, null);
            b.setCompoundDrawablePadding(dp(compact ? 6 : 8));
        }
        b.setMinHeight(dp(compact ? 42 : 48));
        b.setPadding(dp(compact ? 10 : 14), dp(8), dp(compact ? 10 : 14), dp(8));
        b.setFocusable(true);
        b.setFocusableInTouchMode(false);
        b.setTag(Boolean.FALSE);
        styleActionButton(b, false);
        b.setOnFocusChangeListener((v, focused) -> styleActionButton(b, focused));
        return b;
    }

    private void styleActionButton(Button b, boolean focused) {
        boolean primary = Boolean.TRUE.equals(b.getTag());
        int bg = focused ? PANEL_FOCUS : (primary ? 0xFF124666 : PANEL_ALT);
        int stroke = focused ? ACCENT : (primary ? 0xFF2D88B8 : BORDER);
        int strokeWidth = focused ? 3 : (primary ? 2 : 1);
        b.setBackground(panelDrawable(bg, stroke, strokeWidth, 12));
        b.setScaleX(focused ? 1.02f : 1f);
        b.setScaleY(focused ? 1.02f : 1f);
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(18), dp(16), dp(18), dp(16));
        c.setBackground(panelDrawable(PANEL, BORDER, 1, 14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        pageContent.addView(c, lp);
        return c;
    }

    private void addDivider(LinearLayout box) {
        View v = new View(this);
        v.setBackgroundColor(0xFF1E2E46);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(1));
        lp.topMargin = dp(12);
        lp.bottomMargin = dp(10);
        box.addView(v, lp);
    }

    private TextView addLine(LinearLayout box, String label, String value) {
        boolean portrait = isPortrait();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(portrait ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        row.setGravity(portrait ? Gravity.START : Gravity.CENTER_VERTICAL);
        TextView l = text(label, portrait ? 12 : 13, MUTED, false);
        TextView v = text(value, 13, TEXT, true);
        if (portrait) {
            row.addView(l, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout.LayoutParams valLp = new LinearLayout.LayoutParams(-1, -2);
            valLp.topMargin = dp(2);
            row.addView(v, valLp);
        } else {
            row.addView(l, new LinearLayout.LayoutParams(dp(190), -2));
            LinearLayout.LayoutParams valLp = new LinearLayout.LayoutParams(0, -2, 1);
            valLp.leftMargin = dp(8);
            row.addView(v, valLp);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(portrait ? 8 : 6);
        box.addView(row, lp);
        return v;
    }

    private TextView addMetricLine(LinearLayout box, String label, String initialValue) {
        boolean portrait = isPortrait();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(portrait ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        row.setGravity(portrait ? Gravity.START : Gravity.CENTER_VERTICAL);
        TextView l = text(label, portrait ? 12 : 13, MUTED, false);
        TextView value = text(initialValue, 13, TEXT, true);
        if (portrait) {
            row.addView(l, new LinearLayout.LayoutParams(-1, -2));
            LinearLayout.LayoutParams valLp = new LinearLayout.LayoutParams(-1, -2);
            valLp.topMargin = dp(2);
            row.addView(value, valLp);
        } else {
            row.addView(l, new LinearLayout.LayoutParams(dp(205), -2));
            LinearLayout.LayoutParams valLp = new LinearLayout.LayoutParams(0, -2, 1);
            valLp.leftMargin = dp(8);
            row.addView(value, valLp);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(portrait ? 8 : 6);
        box.addView(row, lp);
        return value;
    }

    private Button addButton(LinearLayout box, String label, Runnable action, boolean primary) {
        Button b = actionButton(label, false);
        b.setTag(Boolean.valueOf(primary));
        styleActionButton(b, b.hasFocus());
        b.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        box.addView(b, lp);
        return b;
    }

    private void showPage(String page) {
        if (pageContent == null) { currentPage = page; return; }
        if (!"DESEMPENHO".equals(page)) {
            stopPerformanceMonitor();
            if (processResults != null) processResults.removeAllViews();
            currentCandidates.clear();
        }
        if (!"INÍCIO".equals(page)) main.removeCallbacks(homeTicker);
        currentPage = page;
        refreshNavStyles();
        if (headerSubtitle != null) {
            LauncherCatalog.Target active = LauncherController.getActiveTarget(this);
            headerSubtitle.setText("Launchers · HOME · desempenho · Alvo: " + active.label);
        }
        homeEngineStateValue = null;
        homeRamValue = null;
        homeLatencyValue = null;
        homeAutoCleanupValue = null;
        homeOverrideValue = null;
        homeRamBar = null;
        settingsEngineStateValue = null;
        settingsUsageStateValue = null;
        settingsAutoCleanupValue = null;
        settingsOverrideValue = null;
        launcherReleaseStatus = null;
        batchCleanupButton = null;
        perfRamValue = null;
        perfPressureValue = null;
        perfRamBar = null;
        perfPssValue = null;
        perfHeapValue = null;
        perfCpuValue = null;
        perfThermalValue = null;
        perfFrameValue = null;
        perfTrimValue = null;
        perfHomeLatencyValue = null;
        perfHomeAverageValue = null;
        benchmarkValue = null;
        memoryTrendView = null;
        processScanStatus = null;
        processCleanupResult = null;
        processResults = null;
        pageContent.removeAllViews();
        if ("INÍCIO".equals(page)) showHome();
        else if ("LAUNCHERS".equals(page)) showLaunchers();
        else if ("DESEMPENHO".equals(page)) showPerformance();
        else if ("CONFIGURAÇÕES".equals(page)) showSettings();
        else showHistory();
        setGlobalNotice(null);
    }

    private void refreshDynamicStatus() {
        if (headerSubtitle != null) {
            LauncherCatalog.Target active = LauncherController.getActiveTarget(this);
            headerSubtitle.setText("Launchers · HOME · desempenho · Alvo: " + active.label);
        }
        if ("INÍCIO".equals(currentPage)) {
            if (homeEngineStateValue != null) homeEngineStateValue.setText(homeEngineState());
            if (homeRamValue != null) homeRamValue.setText(systemRamSummary());
            if (homeLatencyValue != null) homeLatencyValue.setText(homeLatencySummary());
            if (homeAutoCleanupValue != null) homeAutoCleanupValue.setText(autoCleanupStatus(false));
            if (homeOverrideValue != null) homeOverrideValue.setText(overrideContentionSummary());
            updateRamBar(homeRamBar);
        } else if ("CONFIGURAÇÕES".equals(currentPage)) {
            if (settingsEngineStateValue != null) settingsEngineStateValue.setText(homeEngineState());
            if (settingsUsageStateValue != null) settingsUsageStateValue.setText(usageAccessSummary());
            if (settingsAutoCleanupValue != null) settingsAutoCleanupValue.setText(autoCleanupStatus(false));
            if (settingsOverrideValue != null) settingsOverrideValue.setText(overrideContentionSummary());
        }
    }

    private LinearLayout detachedCard() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(18), dp(16), dp(18), dp(16));
        c.setBackground(panelDrawable(PANEL, BORDER, 1, 14));
        return c;
    }

    private void addCardHeader(LinearLayout box, String kicker, String title) {
        TextView k = text(kicker.toUpperCase(Locale.US), 10, ACCENT, true);
        box.addView(k);
        TextView t = text(title, 15, TEXT, true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(2);
        box.addView(t, lp);
    }

    private void showHome() {
        boolean portrait = isPortrait();
        LauncherCatalog.Target active = LauncherController.getActiveTarget(this);
        LauncherCatalog.Target resolved = LauncherController.resolveActiveOrFallback(this);
        LauncherCatalog.Target fallback = LauncherController.getFallbackTarget(this);

        LinearLayout hero = card();
        TextView headline = text(active.label + " no botão HOME", portraitTitleSize(), TEXT, true);
        hero.addView(headline);
        TextView desc = text(
                "Motor HOME com sinais antecipados por READ_LOGS e Acessibilidade. O flash da Amazon ainda depende de validação em cada Fire OS. Guardião de RAM calibrado para Fire TV.",
                13, MUTED, false);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(-1, -2);
        dLp.topMargin = dp(4);
        dLp.bottomMargin = dp(12);
        hero.addView(desc, dLp);

        if (resolved == null) {
            TextView warnBox = text(
                    "Launcher alvo não encontrado neste Fire TV (" + active.packageName + "). Instale ou selecione outro launcher na aba Launchers; enquanto isso, a tela inicial da Amazon permanece acessível sem loops.",
                    12, WARN, true);
            warnBox.setPadding(dp(12), dp(10), dp(12), dp(10));
            warnBox.setBackground(panelDrawable(0xFF261D12, WARN, 1, 10));
            LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(-1, -2);
            wLp.bottomMargin = dp(12);
            hero.addView(warnBox, wLp);
        } else if (!resolved.packageName.equals(active.packageName)) {
            TextView warnBox = text(
                    "Fallback ativo: " + active.label + " ausente; o botão HOME está usando automaticamente " + resolved.label + ".",
                    12, WARN, true);
            warnBox.setPadding(dp(12), dp(10), dp(12), dp(10));
            warnBox.setBackground(panelDrawable(0xFF261D12, WARN, 1, 10));
            LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(-1, -2);
            wLp.bottomMargin = dp(12);
            hero.addView(warnBox, wLp);
        }

        if (Guard.hasCompetingAccessibilityOverride(this)) {
            TextView warnBox = text(
                    "Concorrência Override detectada: a acessibilidade de " + active.label + " está ativa junto com o Guard. Desative a substituição interna do launcher para evitar disputa no HOME.",
                    12, WARN, true);
            warnBox.setPadding(dp(12), dp(10), dp(12), dp(10));
            warnBox.setBackground(panelDrawable(0xFF261D12, WARN, 1, 10));
            LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(-1, -2);
            wLp.bottomMargin = dp(12);
            hero.addView(warnBox, wLp);
        }

        LinearLayout heroActions = new LinearLayout(this);
        heroActions.setOrientation(portrait ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);

        Button openBtn = actionButton("Abrir " + active.label, false);
        openBtn.setTag(Boolean.TRUE);
        styleActionButton(openBtn, false);
        openBtn.setOnClickListener(v -> openActiveLauncher());
        LinearLayout.LayoutParams openLp = portrait
                ? new LinearLayout.LayoutParams(-1, -2)
                : new LinearLayout.LayoutParams(0, -2, 1);
        if (!portrait) openLp.rightMargin = dp(6);
        heroActions.addView(openBtn, openLp);

        Button launchersBtn = actionButton("Trocar Launcher", false);
        launchersBtn.setOnClickListener(v -> showPage("LAUNCHERS"));
        LinearLayout.LayoutParams lLp = portrait
                ? new LinearLayout.LayoutParams(-1, -2)
                : new LinearLayout.LayoutParams(0, -2, 1);
        if (portrait) lLp.topMargin = dp(8);
        else { lLp.leftMargin = dp(4); lLp.rightMargin = dp(4); }
        heroActions.addView(launchersBtn, lLp);

        Button perfBtn = actionButton("Gerenciar RAM", false);
        perfBtn.setOnClickListener(v -> showPage("DESEMPENHO"));
        LinearLayout.LayoutParams perfLp = portrait
                ? new LinearLayout.LayoutParams(-1, -2)
                : new LinearLayout.LayoutParams(0, -2, 1);
        if (portrait) perfLp.topMargin = dp(8);
        else perfLp.leftMargin = dp(6);
        heroActions.addView(perfBtn, perfLp);
        hero.addView(heroActions);

        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(portrait ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);

        LinearLayout memory = detachedCard();
        addCardHeader(memory, "Proteção calibrada", "Memória do Fire TV");
        homeRamBar = new RamBarView(this);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(-1, dp(16));
        barLp.topMargin = dp(10);
        barLp.bottomMargin = dp(6);
        memory.addView(homeRamBar, barLp);
        updateRamBar(homeRamBar);
        homeRamValue = addLine(memory, "RAM disponível / total", systemRamSummary());
        addLine(memory, "Piso calibrado / threshold", calibratedFloorSummary());
        addLine(memory, "Memória do aplicativo", ownMemorySummary());
        homeAutoCleanupValue = addLine(memory, "Guardião 2º plano", autoCleanupStatus(false));
        addLine(memory, "Último app protegido", RamGuardian.getLastProtectedUserAppDisplay(this));

        LinearLayout device = detachedCard();
        addCardHeader(device, "Motor HOME", "Detecção, encaminhamento e recuperação");
        SharedPreferences homeControls = getSharedPreferences(HomeLogcatWatcher.LEGACY_PREFS, MODE_PRIVATE);
        boolean watcherEnabled = homeControls.getBoolean(HomeLogcatWatcher.KEY_WATCH_ENABLED, true);
        boolean readLogsGranted = Build.VERSION.SDK_INT < 23 || checkSelfPermission("android.permission.READ_LOGS") == PackageManager.PERMISSION_GRANTED;
        addLine(device, "Launcher ativo", active.label + " (" + packageVersion(active.packageName) + ")");
        addLine(device, "Launcher de recuperação", fallback == null ? "Não definido (usa tela Amazon)" : fallback.label);
        addLine(device, "Aparelho / Mecanismo", safe(Build.MODEL) + " · " + mechanismName());
        homeEngineStateValue = addLine(device, "Estado do motor HOME", homeEngineState());
        addLine(device, "Sinal READ_LOGS", !watcherEnabled ? "Desativado" : (readLogsGranted ? "Ativo (" + homeControls.getString("watcher_status", "aguardando") + ")" : "Aguardando ADB"));
        homeLatencyValue = addLine(device, "HOME → " + active.label, homeLatencySummary());
        addLine(device, "Aceleração HOME", homeAccelerationState());
        homeOverrideValue = addLine(device, "Concorrência Override", overrideContentionSummary());
        addDivider(device);
        addButton(device, "Gerenciar Launchers & APKs", () -> showPage("LAUNCHERS"), false);

        if (portrait) {
            LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(-1, -2);
            mLp.bottomMargin = dp(12);
            grid.addView(memory, mLp);
            grid.addView(device, new LinearLayout.LayoutParams(-1, -2));
        } else {
            LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, -2, 1);
            leftLp.rightMargin = dp(6);
            LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, -2, 1);
            rightLp.leftMargin = dp(6);
            grid.addView(memory, leftLp);
            grid.addView(device, rightLp);
        }
        pageContent.addView(grid, new LinearLayout.LayoutParams(-1, -2));

        main.removeCallbacks(homeTicker);
        main.post(homeTicker);
    }

    private int portraitTitleSize() {
        return isPortrait() ? 20 : 23;
    }

    private void showLaunchers() {
        syncPendingApkFromDisk();
        boolean portrait = isPortrait();
        LauncherCatalog.Target active = LauncherController.getActiveTarget(this);
        LauncherCatalog.Target fallback = LauncherController.getFallbackTarget(this);

        LinearLayout summary = card();
        addCardHeader(summary, "Gerenciador Universal", "Alvo HOME e Recuperação");
        addLine(summary, "Launcher ativo no HOME", active.label + " · " + active.packageName);
        addLine(summary, "Atividade detectada", active.activityClass.isEmpty() ? "Resolução automática" : active.activityClass);
        addLine(summary, "Launcher de recuperação", fallback == null ? "Nenhum (abre Amazon se o alvo falhar)" : fallback.label + " · " + fallback.packageName);
        launcherReleaseStatus = text(
                lastReleaseTag == null
                        ? "Troque o launcher, atualize projetos oficiais ou instale um APK externo sem reinstalar o aplicativo."
                        : "Última consulta: " + lastReleasePkg + " · " + lastReleaseTag,
                12, MUTED, false);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(-1, -2);
        stLp.topMargin = dp(8);
        summary.addView(launcherReleaseStatus, stLp);

        LinearLayout topBtns = new LinearLayout(this);
        topBtns.setOrientation(portrait ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(-1, -2);
        tbLp.topMargin = dp(10);

        Button pickApk = actionButton("Instalar APK externo", false);
        pickApk.setTag(Boolean.TRUE);
        styleActionButton(pickApk, false);
        pickApk.setOnClickListener(v -> pickExternalApk());
        LinearLayout.LayoutParams p1 = portrait ? new LinearLayout.LayoutParams(-1, -2) : new LinearLayout.LayoutParams(0, -2, 1);
        if (!portrait) p1.rightMargin = dp(6);
        topBtns.addView(pickApk, p1);

        Button addCustom = actionButton("Adicionar pacote manual", false);
        addCustom.setOnClickListener(v -> showAddCustomLauncherDialog());
        LinearLayout.LayoutParams p2 = portrait ? new LinearLayout.LayoutParams(-1, -2) : new LinearLayout.LayoutParams(0, -2, 1);
        if (portrait) p2.topMargin = dp(8);
        else p2.leftMargin = dp(6);
        topBtns.addView(addCustom, p2);
        summary.addView(topBtns, tbLp);

        if (pendingApk != null && pendingApk.exists()) {
            addButton(summary, "Retomar instalação: " + pendingApk.getName(), () -> startInstaller(pendingApk), false);
        }
        if (fallback != null) {
            addButton(summary, "Remover launcher de recuperação", () -> {
                LauncherController.setFallbackTarget(this, "", "", "");
                sendHomeControl(Guard.ACTION_TARGET_CHANGED);
                logEvent("Launcher de recuperação removido");
                showPage("LAUNCHERS");
            }, false);
        }

        LinearLayout catalogCard = card();
        addCardHeader(catalogCard, "Catálogo expansível & Descoberta", "Launchers compatíveis e detectados");
        List<LauncherController.InstalledInfo> entries = LauncherController.inspectCatalog(this);
        for (LauncherController.InstalledInfo item : entries) {
            addLauncherEntryRow(catalogCard, item, active, fallback, portrait);
        }
    }

    private void addLauncherEntryRow(
            LinearLayout parent,
            final LauncherController.InstalledInfo info,
            LauncherCatalog.Target active,
            LauncherCatalog.Target fallback,
            boolean portrait) {
        final LauncherCatalog.CatalogEntry entry = info.entry;
        boolean isActive = active.packageName.equals(entry.packageName);
        boolean isFallback = fallback != null && fallback.packageName.equals(entry.packageName);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(14), dp(12), dp(14), dp(12));
        row.setBackground(panelDrawable(isActive ? 0xFF11263B : PANEL_ALT, isActive ? ACCENT : BORDER, isActive ? 2 : 1, 12));
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
        rowLp.topMargin = dp(10);
        parent.addView(row, rowLp);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        ImageView icon = new ImageView(this);
        if (info.installed) {
            try { icon.setImageDrawable(getPackageManager().getApplicationIcon(entry.packageName)); }
            catch (Throwable ignored) { icon.setImageDrawable(resolveVectorIcon("ic_fhm_launchers", android.R.drawable.sym_def_app_icon, ACCENT)); }
        } else {
            icon.setImageDrawable(resolveVectorIcon("ic_fhm_launchers", android.R.drawable.sym_def_app_icon, MUTED));
        }
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int dim = dp(portrait ? 34 : 40);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dim, dim);
        iconLp.rightMargin = dp(10);
        head.addView(icon, iconLp);

        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        String statusTag = isActive ? " · ATIVO NO HOME" : (isFallback ? " · RECUPERAÇÃO" : "");
        TextView title = text(entry.label + statusTag, portrait ? 14 : 15, isActive ? ACCENT : TEXT, true);
        meta.addView(title);
        String actDisplay = info.resolvedActivity.isEmpty() ? "detecção automática" : info.resolvedActivity;
        TextView sub = text(
                entry.packageName + " · " + (info.installed ? "Instalado " + info.versionLabel : "Não instalado")
                        + "\nAtividade: " + actDisplay,
                11, MUTED, false);
        meta.addView(sub);
        head.addView(meta, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(head);

        if (!entry.description.isEmpty()) {
            TextView desc = text(entry.description, 11, MUTED, false);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, -2);
            dlp.topMargin = dp(6);
            row.addView(desc, dlp);
        }

        LinearLayout btnBar = new LinearLayout(this);
        btnBar.setOrientation(portrait ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(-1, -2);
        barLp.topMargin = dp(8);

        if (info.installed && !isActive) {
            Button useBtn = actionButton("Usar no HOME", true);
            useBtn.setTag(Boolean.TRUE);
            styleActionButton(useBtn, false);
            useBtn.setOnClickListener(v -> activateLauncher(entry.packageName, info.resolvedActivity, entry.label));
            addResponsiveAction(btnBar, useBtn, portrait, true);
        }
        if (info.installed && !isActive && !isFallback) {
            Button fbBtn = actionButton("Definir recuperação", true);
            fbBtn.setOnClickListener(v -> {
                LauncherController.setFallbackTarget(this, entry.packageName, info.resolvedActivity, entry.label);
                sendHomeControl(Guard.ACTION_TARGET_CHANGED);
                logEvent("Launcher de recuperação definido: " + entry.label);
                showPage("LAUNCHERS");
            });
            addResponsiveAction(btnBar, fbBtn, portrait, false);
        }
        if (isManuallyRegisteredLauncher(entry.packageName) && !isActive && !isFallback) {
            Button removeRegistrationBtn = actionButton("Remover registro manual", true);
            removeRegistrationBtn.setOnClickListener(v -> confirmRemoveCustomLauncher(entry));
            addResponsiveAction(btnBar, removeRegistrationBtn, portrait, false);
        }
        if (entry.hasOfficialUpdateFeed()) {
            Button updBtn = actionButton(info.installed ? "Atualizar oficial" : "Instalar oficial", true);
            updBtn.setOnClickListener(v -> checkCatalogRelease(entry));
            addResponsiveAction(btnBar, updBtn, portrait, false);
        }
        if (info.installed && LauncherCatalog.isUninstallAllowed(getPackageName(), entry.packageName, info.systemApp)) {
            Button rmBtn = actionButton("Desinstalar", true);
            rmBtn.setOnClickListener(v -> confirmUninstallLauncher(entry, isActive));
            addResponsiveAction(btnBar, rmBtn, portrait, false);
        }
        if (btnBar.getChildCount() > 0) row.addView(btnBar, barLp);
    }

    private void addResponsiveAction(LinearLayout bar, Button b, boolean portrait, boolean first) {
        LinearLayout.LayoutParams lp = portrait
                ? new LinearLayout.LayoutParams(-1, -2)
                : new LinearLayout.LayoutParams(0, -2, 1);
        if (portrait) {
            if (!first && bar.getChildCount() > 0) lp.topMargin = dp(6);
        } else {
            if (bar.getChildCount() > 0) lp.leftMargin = dp(6);
        }
        bar.addView(b, lp);
    }

    private boolean isManuallyRegisteredLauncher(String pkg) {
        if (pkg == null) return false;
        for (LauncherCatalog.CatalogEntry item : LauncherController.getCustomEntries(this)) {
            if (pkg.equals(item.packageName)) return true;
        }
        return false;
    }

    private void confirmRemoveCustomLauncher(final LauncherCatalog.CatalogEntry entry) {
        new AlertDialog.Builder(this)
                .setTitle("Remover registro de " + entry.label + "?")
                .setMessage("Isso remove somente o cadastro manual do catálogo. O aplicativo não será desinstalado. Se ele também for detectado automaticamente como launcher HOME, continuará aparecendo na lista.")
                .setNegativeButton("CANCELAR", (d, w) -> d.dismiss())
                .setPositiveButton("REMOVER REGISTRO", (d, w) -> {
                    LauncherController.removeCustomLauncher(this, entry.packageName);
                    logEvent("Registro manual removido: " + entry.packageName);
                    showPage("LAUNCHERS");
                })
                .show();
    }

    private void activateLauncher(String pkg, String cls, String label) {
        LauncherController.setActiveTarget(this, pkg, cls, label);
        sendHomeControl(Guard.ACTION_TARGET_CHANGED);
        logEvent("Launcher HOME alterado para: " + label + " (" + pkg + ")");
        setGlobalNotice("Botão HOME agora abre " + label + " sem reinstalar o aplicativo.");
        showPage("LAUNCHERS");
    }

    private void confirmUninstallLauncher(final LauncherCatalog.CatalogEntry entry, final boolean wasActive) {
        new AlertDialog.Builder(this)
                .setTitle("Desinstalar " + entry.label + "?")
                .setMessage(wasActive
                        ? "Este é o launcher ativo no momento. Após a remoção, o aplicativo promoverá o launcher de recuperação ou deixará a tela da Amazon acessível sem loop."
                        : "O instalador do Android será aberto para remover " + entry.packageName + ".")
                .setNegativeButton("CANCELAR", (d, w) -> d.dismiss())
                .setPositiveButton("DESINSTALAR", (d, w) -> {
                    try {
                        startActivity(LauncherController.buildUninstallIntent(entry.packageName));
                        logEvent("Solicitada desinstalação de " + entry.label);
                    } catch (Exception e) {
                        setGlobalNotice("Falha ao iniciar desinstalação: " + e.getMessage());
                    }
                })
                .show();
    }

    private void pickExternalApk() {
        try {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType("application/vnd.android.package-archive");
            pick.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/vnd.android.package-archive", "application/octet-stream", "*/*"});
            startActivityForResult(pick, REQ_PICK_APK);
        } catch (Exception e) {
            setGlobalNotice("Seletor de arquivos indisponível. Copie o APK via ADB ou use Adicionar pacote manual.");
        }
    }

    private void importExternalApkFromUri(final Uri uri) {
        setGlobalNotice("Lendo APK externo selecionado…");
        workerExecutor.execute(() -> {
            File tmp = null;
            try {
                File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (dir == null) throw new Exception("Pasta Downloads privada indisponível.");
                if (!dir.exists()) dir.mkdirs();
                String displayName = queryDisplayName(uri);
                if (!LauncherCatalog.isSafeApkFilename(displayName)) {
                    displayName = "external-launcher.apk";
                }
                tmp = new File(dir, displayName + ".part");
                if (tmp.exists()) tmp.delete();
                InputStream in = getContentResolver().openInputStream(uri);
                if (in == null) throw new Exception("Não foi possível abrir o arquivo.");
                FileOutputStream out = new FileOutputStream(tmp);
                byte[] buf = new byte[16384];
                int n;
                try {
                    while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
                    out.flush();
                } finally {
                    try { out.close(); } catch (Exception ignored) { }
                    try { in.close(); } catch (Exception ignored) { }
                }
                if (tmp.length() < 100000L) throw new Exception("Arquivo selecionado não parece um APK válido.");
                PackageInfo archive = getPackageManager().getPackageArchiveInfo(tmp.getAbsolutePath(), 0);
                if (archive == null || archive.packageName == null || archive.packageName.trim().isEmpty()) {
                    throw new Exception("APK inválido ou corrompido.");
                }
                if (!LauncherCatalog.isValidLauncherTarget(getPackageName(), archive.packageName)) {
                    throw new Exception("Pacote não permitido como launcher alvo: " + archive.packageName);
                }
                File targetFile = new File(dir, displayName);
                if (targetFile.exists()) targetFile.delete();
                if (!tmp.renameTo(targetFile)) throw new Exception("Falha ao preparar APK para instalação.");
                CharSequence lblSeq = archive.applicationInfo != null
                        ? archive.applicationInfo.loadLabel(getPackageManager()) : archive.packageName;
                final String appLabel = (lblSeq != null && lblSeq.length() > 0) ? lblSeq.toString() : archive.packageName;
                final String pkgName = archive.packageName;
                LauncherController.registerCustomLauncher(this, pkgName, "", appLabel);
                main.post(() -> {
                    pendingApk = targetFile;
                    pendingApkPackage = pkgName;
                    logEvent("APK externo validado: " + appLabel + " (" + pkgName + ")");
                    setGlobalNotice("APK validado (" + appLabel + "). Abrindo instalador…");
                    startInstaller(targetFile);
                });
            } catch (Exception e) {
                if (tmp != null) tmp.delete();
                final String msg = e.getMessage();
                main.post(() -> setGlobalNotice("Falha ao importar APK: " + msg));
            }
        });
    }

    private String queryDisplayName(Uri uri) {
        android.database.Cursor c = null;
        try {
            c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Throwable ignored) { }
        finally { if (c != null) try { c.close(); } catch (Throwable ignored) { } }
        return uri.getLastPathSegment();
    }

    private void showAddCustomLauncherDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(4));

        final EditText pkgInput = new EditText(this);
        pkgInput.setHint("Pacote (ex.: com.wolf.firelauncher)");
        pkgInput.setSingleLine(true);
        box.addView(pkgInput);

        final EditText clsInput = new EditText(this);
        clsInput.setHint("Atividade principal (opcional — auto-detectada)");
        clsInput.setSingleLine(true);
        box.addView(clsInput);

        final EditText labelInput = new EditText(this);
        labelInput.setHint("Nome de exibição (opcional)");
        labelInput.setSingleLine(true);
        box.addView(labelInput);

        new AlertDialog.Builder(this)
                .setTitle("Adicionar launcher personalizado")
                .setView(box)
                .setNegativeButton("CANCELAR", (d, w) -> d.dismiss())
                .setPositiveButton("SALVAR", (d, w) -> {
                    String pkg = pkgInput.getText().toString().trim();
                    String cls = clsInput.getText().toString().trim();
                    String lbl = labelInput.getText().toString().trim();
                    if (!LauncherCatalog.isValidLauncherTarget(getPackageName(), pkg)) {
                        setGlobalNotice("Pacote inválido ou reservado pela Amazon ou pelo próprio aplicativo.");
                        return;
                    }
                    LauncherController.registerCustomLauncher(this, pkg, cls, lbl);
                    logEvent("Launcher manual registrado: " + pkg);
                    showPage("LAUNCHERS");
                })
                .show();
    }

    private void checkCatalogRelease(final LauncherCatalog.CatalogEntry entry) {
        if (!entry.hasOfficialUpdateFeed()) return;
        if (latestCheckInProgress) {
            setGlobalNotice("Consulta ao GitHub já em andamento…");
            return;
        }
        latestCheckInProgress = true;
        final String apiUrl = "https://api.github.com/repos/" + entry.githubRepo + "/releases/latest";
        setGlobalNotice("Consultando release oficial de " + entry.label + "…");
        workerExecutor.execute(() -> {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(apiUrl).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(20000);
                c.setRequestProperty("Accept", "application/vnd.github+json");
                c.setRequestProperty("User-Agent", ProductIdentity.USER_AGENT);
                if (c.getResponseCode() != 200) throw new Exception("GitHub HTTP " + c.getResponseCode());
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                InputStream in = c.getInputStream();
                byte[] buffer = new byte[8192];
                int count;
                while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                in.close();
                JSONObject json = new JSONObject(out.toString("UTF-8"));
                JSONArray assets = json.getJSONArray("assets");
                String foundUrl = null;
                String foundName = null;
                String foundDigest = "";
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.getJSONObject(i);
                    String name = asset.getString("name");
                    if (LauncherCatalog.matchesReleaseAsset(name, entry.assetKeyword)) {
                        foundUrl = asset.getString("browser_download_url");
                        foundName = name;
                        foundDigest = asset.optString("digest", "");
                        break;
                    }
                }
                if (foundUrl == null) throw new Exception("Release sem APK compatível.");
                String expectedPrefix = "https://github.com/" + entry.githubRepo + "/releases/download/";
                if (!foundUrl.startsWith(expectedPrefix)) throw new Exception("URL fora do repositório oficial.");
                final String url = foundUrl;
                final String digest = foundDigest;
                final String name = foundName;
                final String tag = json.optString("tag_name", "última versão");
                main.post(() -> {
                    latestCheckInProgress = false;
                    lastReleasePkg = entry.packageName;
                    lastReleaseUrl = url;
                    lastReleaseDigest = digest;
                    lastReleaseAssetName = name;
                    lastReleaseTag = tag;
                    if (launcherReleaseStatus != null) {
                        launcherReleaseStatus.setText("Release oficial de " + entry.label + ": " + tag + " (" + name + ")");
                    }
                    new AlertDialog.Builder(this)
                            .setTitle(entry.label + " " + tag)
                            .setMessage("Arquivo oficial: " + name + "\n\nDeseja baixar, validar o pacote e abrir o instalador do Fire OS?")
                            .setNegativeButton("AGORA NÃO", (d, w) -> d.dismiss())
                            .setPositiveButton("BAIXAR E INSTALAR", (d, w) -> downloadCatalogApk(entry, url, name, digest, tag))
                            .show();
                });
            } catch (Exception e) {
                final String message = e.getMessage();
                main.post(() -> {
                    latestCheckInProgress = false;
                    setGlobalNotice("Não foi possível consultar " + entry.label + ": " + message);
                });
            } finally { if (c != null) c.disconnect(); }
        });
    }

    private void downloadCatalogApk(
            final LauncherCatalog.CatalogEntry entry,
            final String url,
            final String assetName,
            final String digest,
            final String tag) {
        if (downloadInProgress) { setGlobalNotice("Download já em andamento…"); return; }
        downloadInProgress = true;
        setGlobalNotice("Baixando " + entry.label + " " + tag + "…");
        workerExecutor.execute(() -> {
            File partToClean = null;
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(20000);
                c.setReadTimeout(90000);
                c.setInstanceFollowRedirects(true);
                if (c.getResponseCode() != 200) throw new Exception("Download HTTP " + c.getResponseCode());
                File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (dir == null) throw new Exception("Armazenamento privado indisponível.");
                if (!dir.exists() && !dir.mkdirs()) throw new Exception("Não foi possível criar pasta de download.");
                String safeName = LauncherCatalog.isSafeApkFilename(assetName) ? assetName : (entry.assetKeyword + "-latest.apk");
                File part = new File(dir, safeName + ".part");
                partToClean = part;
                if (part.exists()) part.delete();
                File apk = new File(dir, safeName);
                InputStream in = c.getInputStream();
                FileOutputStream out = new FileOutputStream(part);
                byte[] buffer = new byte[16384];
                int count;
                final long total = c.getContentLength();
                final MessageDigest sha = MessageDigest.getInstance("SHA-256");
                long done = 0L;
                int lastPct = -10;
                try {
                    while ((count = in.read(buffer)) != -1) {
                        out.write(buffer, 0, count);
                        sha.update(buffer, 0, count);
                        done += count;
                        if (total > 0L) {
                            final int pct = (int) (done * 100L / total);
                            if (pct >= lastPct + 10) {
                                lastPct = pct;
                                main.post(() -> { if (!isFinishing()) setGlobalNotice("Baixando " + entry.label + "… " + pct + "%"); });
                            }
                        }
                    }
                    out.flush();
                } finally {
                    try { out.close(); } catch (Exception ignored) { }
                    try { in.close(); } catch (Exception ignored) { }
                }
                final String expected = digest == null ? "" : digest.trim().toLowerCase(Locale.US);
                if (expected.startsWith("sha256:")) {
                    StringBuilder hex = new StringBuilder();
                    for (byte b : sha.digest()) hex.append(String.format(Locale.US, "%02x", b));
                    if (!expected.substring(7).equals(hex.toString())) {
                        throw new Exception("SHA-256 divergente do GitHub. Download descartado.");
                    }
                }
                PackageInfo archive = getPackageManager().getPackageArchiveInfo(part.getAbsolutePath(), 0);
                if (archive == null || !entry.packageName.equals(archive.packageName)) {
                    throw new Exception("O APK não pertence ao pacote esperado (" + entry.packageName + ").");
                }
                if (apk.exists()) apk.delete();
                if (!part.renameTo(apk)) throw new Exception("Não foi possível finalizar o arquivo APK.");
                main.post(() -> {
                    downloadInProgress = false;
                    pendingApk = apk;
                    pendingApkPackage = entry.packageName;
                    logEvent("APK oficial baixado: " + entry.label + " " + tag);
                    setGlobalNotice("APK validado: " + entry.label + ". Abrindo instalador…");
                    startInstaller(apk);
                });
            } catch (Exception e) {
                if (partToClean != null) partToClean.delete();
                final String message = e.getMessage();
                main.post(() -> {
                    downloadInProgress = false;
                    setGlobalNotice("Falha no download: " + message);
                });
            } finally { if (c != null) c.disconnect(); }
        });
    }

    private void showPerformance() {
        LinearLayout live = card();
        addCardHeader(live, "Monitor calibrado", "Memória e Guardião automático");
        perfRamBar = new RamBarView(this);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(-1, dp(18));
        barLp.topMargin = dp(10);
        barLp.bottomMargin = dp(6);
        live.addView(perfRamBar, barLp);

        perfRamValue = addMetricLine(live, "RAM disponível / total", "Lendo…");
        perfPressureValue = addMetricLine(live, "Pressão e piso calibrado", "Lendo…");
        perfPssValue = addMetricLine(live, "PSS do aplicativo", "Lendo…");
        perfHeapValue = addMetricLine(live, "Heap Java do aplicativo", "Lendo…");
        perfCpuValue = addMetricLine(live, "CPU do aplicativo", "Lendo…");
        perfThermalValue = addMetricLine(live, "Estado térmico", "Lendo…");
        perfTrimValue = addMetricLine(live, "Último aviso de memória", lastTrimSummary());

        TextView trendTitle = text("Histórico recente de RAM disponível", 12, MUTED, false);
        LinearLayout.LayoutParams trendTitleLp = new LinearLayout.LayoutParams(-1, -2);
        trendTitleLp.topMargin = dp(10);
        live.addView(trendTitle, trendTitleLp);
        memoryTrendView = new MemoryTrendView(this);
        LinearLayout.LayoutParams trendLp = new LinearLayout.LayoutParams(-1, dp(84));
        trendLp.topMargin = dp(5);
        live.addView(memoryTrendView, trendLp);

        addDivider(live);
        boolean autoGuardianOn = RamGuardian.isAutoEnabled(this);
        addLine(live, "Limpeza automática de RAM", autoCleanupStatus(true));
        addLine(live, "Último app preservado", RamGuardian.getLastProtectedUserAppDisplay(this));
        addLine(live, "Última ação automática", RamGuardian.getLastAutoActionSummary(this));
        if (RamCleanupPolicy.supportsCrossAppBackgroundCleanup(Build.VERSION.SDK_INT)) {
            addButton(live, autoGuardianOn
                    ? "Desativar limpeza automática de RAM"
                    : "Ativar limpeza automática de RAM", () -> {
                boolean nextState = !RamGuardian.isAutoEnabled(this);
                RamGuardian.setAutoEnabled(this, nextState);
                logEvent("Limpeza automática de RAM " + (nextState ? "ativada" : "desativada"));
                showPage("DESEMPENHO");
            }, false);
        } else {
            TextView passiveMemory = text("No Android 14/API 34 ou superior, aplicativos comuns não podem encerrar processos de terceiros. O Fire Home Bridge mantém medições e monitoramento, sem simular limpeza.", 12, WARN, false);
            passiveMemory.setPadding(0, dp(6), 0, dp(4));
            live.addView(passiveMemory);
        }

        LinearLayout processes = card();
        addCardHeader(processes, "Escaneamento por tier", "Apps em segundo plano");
        TextView processNote = text(
                Build.VERSION.SDK_INT <= 28
                        ? "Preserva launchers, workers de sincronização de cards (SmartTube/Nuvio/HBO), último app e caches leves."
                        : "Android 10+: usa Uso de Apps para listar apenas apps ociosos sem causar reinícios a frio; a visibilidade varia por firmware.",
                12, MUTED, false);
        processNote.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams processNoteLp = new LinearLayout.LayoutParams(-1, -2);
        processNoteLp.topMargin = dp(4);
        processes.addView(processNote, processNoteLp);

        processScanStatus = text("Analisando processos…", 12, TEXT, false);
        processScanStatus.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams processStatusLp = new LinearLayout.LayoutParams(-1, -2);
        processStatusLp.topMargin = dp(8);
        processes.addView(processScanStatus, processStatusLp);

        processCleanupResult = text("", 12, OK, false);
        processCleanupResult.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams cleanupResultLp = new LinearLayout.LayoutParams(-1, -2);
        cleanupResultLp.topMargin = dp(4);
        processes.addView(processCleanupResult, cleanupResultLp);

        boolean portrait = isPortrait();
        LinearLayout cleanupActions = new LinearLayout(this);
        cleanupActions.setOrientation(portrait ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(-1, -2);
        actionsLp.topMargin = dp(10);

        Button processScan = actionButton("Analisar processos", false);
        processScan.setTag(Boolean.TRUE);
        styleActionButton(processScan, false);
        processScan.setOnClickListener(v -> scanBackgroundProcesses());
        if (!RamCleanupPolicy.supportsCrossAppBackgroundCleanup(Build.VERSION.SDK_INT)) {
            processScan.setEnabled(false);
            processScan.setAlpha(0.5f);
            processScan.setText("Limpeza externa indisponível (API 34+)");
        }
        LinearLayout.LayoutParams scanLp = portrait
                ? new LinearLayout.LayoutParams(-1, -2)
                : new LinearLayout.LayoutParams(0, -2, 1);
        if (!portrait) scanLp.rightMargin = dp(6);
        cleanupActions.addView(processScan, scanLp);

        batchCleanupButton = actionButton("Liberar seguros", false);
        batchCleanupButton.setEnabled(false);
        batchCleanupButton.setAlpha(0.55f);
        batchCleanupButton.setOnClickListener(v -> confirmBatchCleanup());
        if (!RamCleanupPolicy.supportsCrossAppBackgroundCleanup(Build.VERSION.SDK_INT)) {
            batchCleanupButton.setEnabled(false);
            batchCleanupButton.setAlpha(0.45f);
        }
        LinearLayout.LayoutParams batchLp = portrait
                ? new LinearLayout.LayoutParams(-1, -2)
                : new LinearLayout.LayoutParams(0, -2, 1);
        if (portrait) batchLp.topMargin = dp(8);
        else batchLp.leftMargin = dp(6);
        cleanupActions.addView(batchCleanupButton, batchLp);
        processes.addView(cleanupActions, actionsLp);

        processResults = new LinearLayout(this);
        processResults.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams processResultsLp = new LinearLayout.LayoutParams(-1, -2);
        processResultsLp.topMargin = dp(10);
        processes.addView(processResults, processResultsLp);

        LinearLayout render = card();
        addCardHeader(render, "Latência e fluidez", "Redirecionamento HOME e teste de 20 s");
        perfFrameValue = addMetricLine(render, "Quadros lentos da interface", "Coletando…");
        perfHomeLatencyValue = addLine(render, "Último HOME → launcher", homeLatencySummary());
        perfHomeAverageValue = addLine(render, "Média HOME → launcher", homeAverageSummary());
        addDivider(render);
        benchmarkValue = text(history.getString("last_benchmark", "Nenhum teste executado nesta instalação."), 12, MUTED, false);
        benchmarkValue.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams resultLp = new LinearLayout.LayoutParams(-1, -2);
        resultLp.bottomMargin = dp(4);
        render.addView(benchmarkValue, resultLp);
        addButton(render, "Iniciar teste de 20s", this::startBenchmark, false);

        startPerformanceMonitor();
        scanBackgroundProcesses();
    }

    private long frameDeadlineNs(FrameMetrics metrics) {
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                long systemDeadline = metrics.getMetric(13);
                if (systemDeadline > 0L) return systemDeadline;
            } catch (Throwable ignored) { }
        }
        float refreshRate = 60.0f;
        try {
            if (getWindowManager() != null && getWindowManager().getDefaultDisplay() != null) {
                float reported = getWindowManager().getDefaultDisplay().getRefreshRate();
                if (reported > 1.0f && reported < 1000.0f) refreshRate = reported;
            }
        } catch (Throwable ignored) { }
        return (long) (1_000_000_000.0 / refreshRate);
    }

    private void startPerformanceMonitor() {
        if (performanceMonitorRunning || !"DESEMPENHO".equals(currentPage) || isFinishing()) return;
        performanceMonitorRunning = true;
        cpuPreviousWallMs = -1L;
        cpuPreviousMs = -1L;
        latestProcessCpuPercent = -1.0;
        frameCount = 0L;
        slowFrameCount = 0L;
        droppedFrameCallbacks = 0L;
        frameDurationTotalNs = 0L;
        maxFrameDurationNs = 0L;
        try {
            if (Build.VERSION.SDK_INT >= 24 && getWindow() != null) {
                getWindow().addOnFrameMetricsAvailableListener(frameMetricsListener, main);
                frameMetricsRegistered = true;
            }
        } catch (Throwable ignored) { frameMetricsRegistered = false; }
        main.removeCallbacks(performanceTicker);
        performanceTicker.run();
    }

    private void stopPerformanceMonitor() {
        if (!performanceMonitorRunning && !frameMetricsRegistered) return;
        performanceMonitorRunning = false;
        main.removeCallbacks(performanceTicker);
        if (frameMetricsRegistered) {
            try { if (getWindow() != null) getWindow().removeOnFrameMetricsAvailableListener(frameMetricsListener); }
            catch (Throwable ignored) { }
            frameMetricsRegistered = false;
        }
        if (benchmarkRunning) {
            benchmarkRunning = false;
            if (benchmarkValue != null) benchmarkValue.setText("Teste interrompido porque a tela de desempenho foi fechada.");
        }
    }

    private void updateRamBar(RamBarView bar) {
        if (bar == null) return;
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        if (am == null) return;
        ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        try {
            am.getMemoryInfo(info);
            long floor = RamCleanupPolicy.computePressureFloorBytes(info.totalMem, info.threshold);
            int color = ACCENT;
            if (info.lowMemory || info.availMem <= info.threshold) color = CRIT;
            else if (info.availMem <= floor) color = WARN;
            bar.setData(info.availMem, info.totalMem, color);
        } catch (Throwable ignored) { }
    }

    private void samplePerformance() {
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        if (am != null) {
            try { am.getMemoryInfo(info); }
            catch (Throwable ignored) { info = null; }
        } else info = null;

        if (info != null) {
            long floor = RamCleanupPolicy.computePressureFloorBytes(info.totalMem, info.threshold);
            int barColor = ACCENT;
            String pressure;
            if (info.lowMemory || info.availMem <= info.threshold) {
                pressure = "CRÍTICA · Fire OS abaixo do limite";
                barColor = CRIT;
            } else if (info.availMem <= floor) {
                pressure = "ATIVA · abaixo do piso (" + formatBytes(floor) + ")";
                barColor = WARN;
            } else {
                pressure = "NORMAL · folga acima do piso (" + formatBytes(floor) + ")";
            }
            if (perfRamBar != null) perfRamBar.setData(info.availMem, info.totalMem, barColor);
            if (perfRamValue != null) {
                int availablePercent = info.totalMem > 0L
                        ? (int) Math.round(100.0 * info.availMem / (double) info.totalMem) : -1;
                perfRamValue.setText(formatBytes(info.availMem) + " disponíveis ("
                        + (availablePercent >= 0 ? availablePercent + "%" : "—") + ") / " + formatBytes(info.totalMem));
            }
            if (perfPressureValue != null) {
                perfPressureValue.setTextColor(barColor == ACCENT ? OK : barColor);
                perfPressureValue.setText(pressure + " · threshold " + formatBytes(info.threshold));
            }
            if (memoryTrendView != null) memoryTrendView.addSample(info.availMem);
            if (benchmarkRunning && info.availMem > 0L) {
                benchmarkRamSum += info.availMem;
                benchmarkSamples++;
                if (benchmarkFirstRam < 0L) benchmarkFirstRam = info.availMem;
                benchmarkLastRam = info.availMem;
                benchmarkRamMin = Math.min(benchmarkRamMin, info.availMem);
                benchmarkRamMax = Math.max(benchmarkRamMax, info.availMem);
            }
        } else {
            if (perfRamValue != null) perfRamValue.setText("Indisponível");
            if (perfPressureValue != null) perfPressureValue.setText("Indisponível");
        }

        try {
            Debug.MemoryInfo own = new Debug.MemoryInfo();
            Debug.getMemoryInfo(own);
            if (perfPssValue != null) perfPssValue.setText(formatBytes(own.getTotalPss() * 1024L) + " · PSS próprio");
        } catch (Throwable t) { if (perfPssValue != null) perfPssValue.setText("Não fornecido pelo Fire OS"); }

        Runtime runtime = Runtime.getRuntime();
        long heapUsed = runtime.totalMemory() - runtime.freeMemory();
        if (perfHeapValue != null) perfHeapValue.setText(formatBytes(heapUsed) + " / " + formatBytes(runtime.maxMemory()));

        long wallNow = SystemClock.elapsedRealtime();
        long cpuNow = android.os.Process.getElapsedCpuTime();
        if (cpuPreviousWallMs > 0L && wallNow > cpuPreviousWallMs && cpuNow >= cpuPreviousMs) {
            latestProcessCpuPercent = 100.0 * (cpuNow - cpuPreviousMs) / (double) (wallNow - cpuPreviousWallMs);
            if (latestProcessCpuPercent < 0.0) latestProcessCpuPercent = 0.0;
        }
        cpuPreviousWallMs = wallNow;
        cpuPreviousMs = cpuNow;
        if (perfCpuValue != null) {
            perfCpuValue.setText(latestProcessCpuPercent < 0.0 ? "Calculando…" :
                    String.format(Locale.US, "%.1f%% de um núcleo", latestProcessCpuPercent));
        }
        if (benchmarkRunning && latestProcessCpuPercent >= 0.0) {
            benchmarkCpuPeak = Math.max(benchmarkCpuPeak, latestProcessCpuPercent);
        }

        if (perfThermalValue != null) perfThermalValue.setText(thermalSummary());
        if (perfTrimValue != null) perfTrimValue.setText(lastTrimSummary());
        if (perfHomeLatencyValue != null) perfHomeLatencyValue.setText(homeLatencySummary());
        if (perfHomeAverageValue != null) perfHomeAverageValue.setText(homeAverageSummary());
        if (perfFrameValue != null) {
            if (frameCount == 0L) perfFrameValue.setText("Aguardando quadros…");
            else {
                double percent = 100.0 * slowFrameCount / (double) frameCount;
                double averageMs = frameDurationTotalNs / (double) frameCount / 1000000.0;
                perfFrameValue.setText(String.format(Locale.US, "%.1f%% acima do prazo · média %.1f ms · pico %.1f ms · %d quadro(s)",
                        percent, averageMs, maxFrameDurationNs / 1000000.0, frameCount));
            }
        }

        if (benchmarkRunning) {
            long elapsed = wallNow - benchmarkStartedAt;
            if (elapsed >= 20000L) finishBenchmark();
            else if (benchmarkValue != null) {
                benchmarkValue.setText("Coletando dados: " + Math.max(0L, (20000L - elapsed + 999L) / 1000L) + " s restantes. Mantenha esta tela aberta.");
            }
        }
    }

    private void startBenchmark() {
        if (!performanceMonitorRunning) startPerformanceMonitor();
        benchmarkRunning = true;
        benchmarkStartedAt = SystemClock.elapsedRealtime();
        benchmarkRamSum = 0L;
        benchmarkRamMin = Long.MAX_VALUE;
        benchmarkRamMax = 0L;
        benchmarkFirstRam = -1L;
        benchmarkLastRam = -1L;
        benchmarkSamples = 0;
        cpuPreviousWallMs = SystemClock.elapsedRealtime();
        cpuPreviousMs = android.os.Process.getElapsedCpuTime();
        latestProcessCpuPercent = -1.0;
        benchmarkCpuPeak = -1.0;
        benchmarkFramesAtStart = frameCount;
        benchmarkSlowFramesAtStart = slowFrameCount;
        benchmarkDroppedCallbacksAtStart = droppedFrameCallbacks;
        if (benchmarkValue != null) benchmarkValue.setText("Teste em andamento: 20 segundos. Não saia desta tela.");
        main.removeCallbacks(performanceTicker);
        main.postDelayed(performanceTicker, 1000L);
    }

    private void finishBenchmark() {
        benchmarkRunning = false;
        long averageRam = benchmarkSamples > 0 ? benchmarkRamSum / benchmarkSamples : -1L;
        long slow = Math.max(0L, slowFrameCount - benchmarkSlowFramesAtStart);
        long frames = Math.max(0L, frameCount - benchmarkFramesAtStart);
        String jank = frames > 0 ? String.format(Locale.US, "%.1f%%", 100.0 * slow / (double) frames) : "sem amostras";
        String ramDelta = benchmarkFirstRam >= 0L && benchmarkLastRam >= 0L
                ? signedBytes(benchmarkLastRam - benchmarkFirstRam) : "indisponível";
        String cpuPeak = benchmarkCpuPeak >= 0.0
                ? String.format(Locale.US, "%.1f%%", benchmarkCpuPeak) : "indisponível";
        String result = "20 s · RAM média " + (averageRam >= 0 ? formatBytes(averageRam) : "indisponível")
                + " · faixa " + (benchmarkRamMin != Long.MAX_VALUE ? formatBytes(benchmarkRamMin) + "–" + formatBytes(benchmarkRamMax) : "indisponível")
                + " · variação " + ramDelta
                + " · CPU pico do aplicativo " + cpuPeak
                + " · quadros lentos " + jank + " · callbacks perdidos " + Math.max(0L, droppedFrameCallbacks - benchmarkDroppedCallbacksAtStart);
        history.edit().putString("last_benchmark", result).apply();
        logEvent("Teste de desempenho de 20 s concluído: " + result);
        if (benchmarkValue != null) benchmarkValue.setText(result + "\nA medição descreve este período; não é uma nota universal do aparelho.");
    }

    private static final class ProcessCandidate {
        final String packageName;
        final String label;
        final String category;
        final boolean autoRestartRisk;
        final boolean activeWorker;
        long pssKb;
        int processCount;

        ProcessCandidate(String packageName, String label, String category, boolean autoRestartRisk, boolean activeWorker, long pssKb) {
            this.packageName = packageName;
            this.label = label;
            this.category = category;
            this.autoRestartRisk = autoRestartRisk;
            this.activeWorker = activeWorker;
            this.pssKb = pssKb;
            this.processCount = 1;
        }
    }

    private boolean isSafeOptionalAmazonPackage(String name) {
        return RamGuardian.isSafeOptionalAmazonPackage(name);
    }

    private boolean isProtectedCriticalPackage(String name, Set<String> activeHelpers) {
        return RamGuardian.isProtectedCriticalPackage(this, name, activeHelpers);
    }

    private Set<String> collectProtectedHelpers() {
        return RamGuardian.collectProtectedHelpers(this);
    }

    private Set<String> collectRecentlyActivePackages(long windowMs) {
        return RamGuardian.collectRecentUsedPackages(this, windowMs);
    }

    private void scanBackgroundProcesses() {
        if (processResults == null || processScanStatus == null) return;
        if (!RamCleanupPolicy.supportsCrossAppBackgroundCleanup(Build.VERSION.SDK_INT)) {
            processResults.removeAllViews();
            currentCandidates.clear();
            if (processScanStatus != null) processScanStatus.setText("Diagnóstico passivo: Android 14/API 34+ não permite que aplicativos comuns encerrem processos de outros apps.");
            if (processCleanupResult != null) processCleanupResult.setText("Nenhuma solicitação de encerramento será enviada neste dispositivo.");
            updateBatchButtonState();
            return;
        }
        final int generation = ++scanGeneration;
        processResults.removeAllViews();
        currentCandidates.clear();
        updateBatchButtonState();
        processScanStatus.setText("Analisando processos elegíveis em segundo plano…");

        workerExecutor.execute(() -> {
            if (!RamGuardian.hasUsageAccess(this)) {
                postScanError(generation, "Ative Uso de Apps em Configurações para que a análise preserve os aplicativos usados recentemente.");
                return;
            }
            final ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am == null) {
                postScanError(generation, "ActivityManager indisponível.");
                return;
            }
            Set<String> protectedHelpers = collectProtectedHelpers();
            ArrayList<ProcessCandidate> found = new ArrayList<>();
            boolean pssExposed = Build.VERSION.SDK_INT <= 28;
            String emptyMessage;

            String lastProtectedApp = RamGuardian.getLastProtectedUserApp(this);
            long keepWarmMs = Math.max(90_000L, RamGuardian.getKeepWarmMinutes(this) * 60_000L);
            Set<String> protectedRecent = collectRecentlyActivePackages(keepWarmMs);
            if (protectedRecent == null) {
                postScanError(generation, "Não foi possível ler o histórico de Uso de Apps. Nenhum processo será listado para limpeza até a consulta funcionar.");
                return;
            }
            if (pssExposed) {
                List<ActivityManager.RunningAppProcessInfo> running;
                try { running = am.getRunningAppProcesses(); }
                catch (Throwable t) {
                    postScanError(generation, "O Fire OS bloqueou a listagem de processos.");
                    return;
                }
                if (running == null || running.isEmpty()) {
                    postScanResult(generation, found, "O Fire OS não expôs processos de outros aplicativos nesta leitura.");
                    return;
                }
                Set<String> blockedActivePkgs = new HashSet<>();
                for (ActivityManager.RunningAppProcessInfo proc : running) {
                    if (proc == null || proc.pkgList == null) continue;
                    if (proc.uid == android.os.Process.myUid() || proc.importance < ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE) {
                        Collections.addAll(blockedActivePkgs, proc.pkgList);
                    }
                }
                List<String> scanPkgs = new ArrayList<>();
                List<Integer> scanPids = new ArrayList<>();
                List<Integer> scanImps = new ArrayList<>();
                Map<String, Boolean> activeWorkerMap = new HashMap<>();
                Map<String, PackageInfo> pkgInfoCache = new HashMap<>();
                for (ActivityManager.RunningAppProcessInfo proc : running) {
                    if (proc == null || proc.pid <= 0 || proc.uid == android.os.Process.myUid()
                            || proc.importance < ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE
                            || proc.pkgList == null || proc.pkgList.length == 0) {
                        continue;
                    }
                    String chosen = null;
                    boolean ambiguous = false;
                    for (String pkg : proc.pkgList) {
                        if (chosen != null && !chosen.equals(pkg)) { ambiguous = true; break; }
                        chosen = pkg;
                    }
                    if (chosen == null || ambiguous || blockedActivePkgs.contains(chosen)
                            || protectedRecent.contains(chosen)
                            || isProtectedCriticalPackage(chosen, protectedHelpers)) continue;
                    PackageInfo packageInfo = pkgInfoCache.get(chosen);
                    if (packageInfo == null && !pkgInfoCache.containsKey(chosen)) {
                        try { packageInfo = getPackageManager().getPackageInfo(chosen, 0); }
                        catch (Throwable ignored) { packageInfo = null; }
                        pkgInfoCache.put(chosen, packageInfo);
                    }
                    if (packageInfo == null || packageInfo.applicationInfo == null) continue;
                    if (!RamGuardian.isCleanupEligibleApp(getPackageManager(), packageInfo)) continue;
                    if (RamGuardian.isActiveWorkerProcess(proc, chosen)) {
                        activeWorkerMap.put(chosen, Boolean.TRUE);
                    }
                    scanPkgs.add(chosen);
                    scanPids.add(Integer.valueOf(proc.pid));
                    scanImps.add(Integer.valueOf(proc.importance));
                }
                if (!scanPids.isEmpty()) {
                    int[] pidArray = new int[scanPids.size()];
                    for (int i = 0; i < pidArray.length; i++) pidArray[i] = scanPids.get(i).intValue();
                    Debug.MemoryInfo[] infos = null;
                    try { infos = am.getProcessMemoryInfo(pidArray); }
                    catch (Throwable ignored) { }
                    if (infos != null && infos.length == pidArray.length) {
                        Map<String, Long> pssByPkg = new HashMap<>();
                        Map<String, Integer> procCountByPkg = new HashMap<>();
                        Map<String, Integer> minImpByPkg = new HashMap<>();
                        for (int i = 0; i < pidArray.length; i++) {
                            Debug.MemoryInfo info = infos[i];
                            if (info == null) continue;
                            long pss = info.getTotalPss();
                            if (pss <= 0L) continue;
                            String chosen = scanPkgs.get(i);
                            int imp = scanImps.get(i).intValue();
                            Long prevPss = pssByPkg.get(chosen);
                            pssByPkg.put(chosen, Long.valueOf((prevPss == null ? 0L : prevPss.longValue()) + pss));
                            Integer prevCount = procCountByPkg.get(chosen);
                            procCountByPkg.put(chosen, Integer.valueOf((prevCount == null ? 0 : prevCount.intValue()) + 1));
                            Integer prevImp = minImpByPkg.get(chosen);
                            minImpByPkg.put(chosen, Integer.valueOf(prevImp == null ? imp : Math.min(prevImp.intValue(), imp)));
                        }
                        for (Map.Entry<String, Long> entry : pssByPkg.entrySet()) {
                            String chosen = entry.getKey();
                            long totalPss = entry.getValue().longValue();
                            PackageInfo packageInfo = pkgInfoCache.get(chosen);
                            if (packageInfo == null || packageInfo.applicationInfo == null) continue;
                            int minImp = minImpByPkg.containsKey(chosen) ? minImpByPkg.get(chosen).intValue() : RamCleanupPolicy.IMPORTANCE_SERVICE;
                            boolean isAmazonFamily = RamCleanupPolicy.isAmazonFamily(chosen);
                            boolean isLastApp = chosen.equals(lastProtectedApp);
                            boolean knownRestart = autoRestartedPackages.contains(chosen) || RamGuardian.isAutoRestarted(chosen);
                            boolean workerActive = Boolean.TRUE.equals(activeWorkerMap.get(chosen));
                            boolean restartProne = !RamCleanupPolicy.isBatchSafeCandidate(minImp, isAmazonFamily, isLastApp, knownRestart, workerActive);
                            String label = String.valueOf(getPackageManager().getApplicationLabel(packageInfo.applicationInfo));
                            String category;
                            if (isLastApp) {
                                category = "Último app usado (protegido no lote)";
                            } else if (workerActive) {
                                category = "Sincronização de cards ativa (protegida no lote)";
                            } else if (knownRestart) {
                                category = "Rebote confirmado pelo sistema";
                            } else if (isAmazonFamily) {
                                category = restartProne ? "Serviço Amazon (pode reiniciar)" : "App Amazon em cache (seguro)";
                            } else {
                                category = restartProne ? "Serviço em 2º plano (pode reiniciar)" : "App em cache (ganho real)";
                            }
                            ProcessCandidate candidate = new ProcessCandidate(chosen, label, category, restartProne, workerActive, totalPss);
                            Integer procCount = procCountByPkg.get(chosen);
                            if (procCount != null && procCount.intValue() > 1) candidate.processCount = procCount.intValue();
                            found.add(candidate);
                        }
                    }
                }
                Collections.sort(found, new Comparator<ProcessCandidate>() {
                    @Override public int compare(ProcessCandidate a, ProcessCandidate b) {
                        if (a.autoRestartRisk != b.autoRestartRisk) return a.autoRestartRisk ? 1 : -1;
                        return Long.compare(b.pssKb, a.pssKb);
                    }
                });
                emptyMessage = "Nenhum processo em cache foi encontrado em segundo plano com PSS mensurável.";
            } else {
                List<String> idlePackages = RamGuardian.collectIdleBackgroundPackages(this, keepWarmMs);
                if (idlePackages == null) {
                    postScanError(generation, "Não foi possível consultar a lista de apps recentes. Nenhum processo será disponibilizado para limpeza.");
                    return;
                }
                for (String pkg : idlePackages) {
                    if (isProtectedCriticalPackage(pkg, protectedHelpers) || protectedRecent.contains(pkg) || pkg.equals(lastProtectedApp)) continue;
                    if (RamGuardian.isAmazonProtected(pkg)
                            || autoRestartedPackages.contains(pkg) || RamGuardian.isAutoRestarted(pkg)) continue;
                    try {
                        PackageInfo packageInfo = getPackageManager().getPackageInfo(pkg, 0);
                        if (!RamGuardian.isCleanupEligibleApp(getPackageManager(), packageInfo)) continue;
                        String label = String.valueOf(getPackageManager().getApplicationLabel(packageInfo.applicationInfo));
                        found.add(new ProcessCandidate(pkg, label, "App em 2º plano há mais de " + RamGuardian.getKeepWarmMinutes(this) + " min (PSS oculto)", false, false, 0L));
                    } catch (Throwable ignored) { }
                }
                Collections.sort(found, new Comparator<ProcessCandidate>() {
                    @Override public int compare(ProcessCandidate a, ProcessCandidate b) { return a.label.compareToIgnoreCase(b.label); }
                });
                if (found.size() > 15) found.subList(15, found.size()).clear();
                emptyMessage = idlePackages.isEmpty()
                        ? "Nenhum app ocioso em segundo plano foi encontrado no histórico de Uso de Apps."
                        : "Nenhum app ocioso elegível para limpeza.";
            }

            postScanResult(generation, found, emptyMessage);
        });
    }

    private void postScanError(int generation, String message) {
        main.post(() -> {
            if (isFinishing() || generation != scanGeneration || !"DESEMPENHO".equals(currentPage)) return;
            if (processScanStatus != null) processScanStatus.setText(message);
            updateBatchButtonState();
        });
    }

    private void postScanResult(int generation, List<ProcessCandidate> found, String emptyMessage) {
        main.post(() -> {
            if (isFinishing() || generation != scanGeneration || !"DESEMPENHO".equals(currentPage)) return;
            if (processResults == null || processScanStatus == null) return;
            processResults.removeAllViews();
            currentCandidates.clear();
            currentCandidates.addAll(found);
            updateBatchButtonState();

            if (found.isEmpty()) {
                processScanStatus.setText(emptyMessage);
                logEvent("Análise de processos: nenhum candidato elegível");
                return;
            }
            long batchPssKb = 0L;
            int batchCount = 0;
            for (ProcessCandidate c : found) {
                if (!c.autoRestartRisk) {
                    batchCount++;
                    batchPssKb += c.pssKb;
                }
            }
            if (batchCount > 0 && batchPssKb > 0L) {
                processScanStatus.setText(batchCount + " app(s) em cache elegíveis (" + formatBytes(batchPssKb * 1024L)
                        + " PSS) + " + (found.size() - batchCount) + " protegido(s) ou serviço(s) ativo(s).");
            } else if (batchCount > 0) {
                processScanStatus.setText(batchCount + " app(s) recente(s) elegível(is) para limpeza segura.");
            } else {
                processScanStatus.setText(found.size() + " app(s) encontrados, mas todos são serviços/workers protegidos no lote.");
            }
            for (ProcessCandidate candidate : found) addProcessCandidateRow(candidate);
            logEvent("Análise de processos: " + found.size() + " listado(s), " + batchCount + " seguro(s) para lote");
        });
    }

    private List<ProcessCandidate> safeBatchTargets() {
        List<ProcessCandidate> list = new ArrayList<>();
        for (ProcessCandidate c : currentCandidates) {
            if (!c.autoRestartRisk) list.add(c);
        }
        return list;
    }

    private void updateBatchButtonState() {
        if (batchCleanupButton == null) return;
        List<ProcessCandidate> safeTargets = safeBatchTargets();
        boolean ready = RamCleanupPolicy.supportsCrossAppBackgroundCleanup(Build.VERSION.SDK_INT)
                && !safeTargets.isEmpty();
        batchCleanupButton.setEnabled(ready);
        batchCleanupButton.setAlpha(ready ? 1f : 0.55f);
        if (ready) {
            long totalKb = 0L;
            for (ProcessCandidate c : safeTargets) totalKb += c.pssKb;
            batchCleanupButton.setText(totalKb > 0L
                    ? "Liberar seguros (" + safeTargets.size() + " · " + formatBytes(totalKb * 1024L) + ")"
                    : "Liberar seguros (" + safeTargets.size() + " apps)");
        } else {
            batchCleanupButton.setText("Liberar seguros");
        }
    }

    private void addProcessCandidateRow(final ProcessCandidate candidate) {
        boolean portrait = isPortrait();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(portrait ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        row.setBackground(panelDrawable(PANEL_ALT, BORDER, 1, 11));
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
        rowLp.bottomMargin = dp(8);
        processResults.addView(row, rowLp);

        LinearLayout infoWrap = new LinearLayout(this);
        infoWrap.setOrientation(LinearLayout.HORIZONTAL);
        infoWrap.setGravity(Gravity.CENTER_VERTICAL);

        ImageView appIcon = new ImageView(this);
        if (processResults.getChildCount() <= 8) {
            try { appIcon.setImageDrawable(getPackageManager().getApplicationIcon(candidate.packageName)); }
            catch (Throwable ignored) { appIcon.setImageDrawable(resolveVectorIcon("ic_fhm_ram", android.R.drawable.sym_def_app_icon, MUTED)); }
        } else {
            appIcon.setImageDrawable(resolveVectorIcon("ic_fhm_ram", android.R.drawable.sym_def_app_icon, MUTED));
        }
        appIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int iconSize = dp(portrait ? 34 : 38);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(iconSize, iconSize);
        iconLp.rightMargin = dp(10);
        infoWrap.addView(appIcon, iconLp);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        TextView name = text(candidate.label, portrait ? 13 : 14, TEXT, true);
        name.setMaxLines(2);
        String detailText = candidate.pssKb > 0L
                ? formatBytes(candidate.pssKb * 1024L) + " PSS · " + candidate.processCount + " proc · " + candidate.category
                : candidate.category;
        TextView detail = text(detailText, 11, candidate.activeWorker ? WARN : MUTED, false);
        info.addView(name);
        info.addView(detail);
        infoWrap.addView(info, new LinearLayout.LayoutParams(0, -2, 1));

        if (portrait) {
            row.addView(infoWrap, new LinearLayout.LayoutParams(-1, -2));
        } else {
            row.addView(infoWrap, new LinearLayout.LayoutParams(0, -2, 1));
        }

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);

        Button close = actionButton("Encerrar", true);
        boolean cleanupSupported = RamCleanupPolicy.supportsCrossAppBackgroundCleanup(Build.VERSION.SDK_INT);
        close.setEnabled(cleanupSupported && !candidate.activeWorker);
        close.setAlpha(cleanupSupported && !candidate.activeWorker ? 1f : 0.45f);
        close.setOnClickListener(v -> confirmEndBackgroundPackage(candidate));
        LinearLayout.LayoutParams closeLp = portrait
                ? new LinearLayout.LayoutParams(0, -2, 1)
                : new LinearLayout.LayoutParams(-2, -2);
        if (!portrait) closeLp.leftMargin = dp(8);
        actions.addView(close, closeLp);

        Button protect = actionButton("Proteger", true);
        protect.setOnClickListener(v -> {
            RamGuardian.setUserProtected(this, candidate.packageName, true);
            logEvent("App protegido da limpeza: " + candidate.label);
            setGlobalNotice(candidate.label + " protegido. Para remover, abra Configurações.");
            scanBackgroundProcesses();
        });
        LinearLayout.LayoutParams protectLp = portrait
                ? new LinearLayout.LayoutParams(0, -2, 1)
                : new LinearLayout.LayoutParams(-2, -2);
        protectLp.leftMargin = dp(8);
        actions.addView(protect, protectLp);

        LinearLayout.LayoutParams actionsLp = portrait
                ? new LinearLayout.LayoutParams(-1, -2)
                : new LinearLayout.LayoutParams(-2, -2);
        if (portrait) actionsLp.topMargin = dp(8);
        row.addView(actions, actionsLp);
    }

    private long measureCurrentBackgroundPss(ActivityManager am, String packageName) {
        return RamGuardian.measureBackgroundPss(am, packageName);
    }

    private void confirmEndBackgroundPackage(ProcessCandidate candidate) {
        if (!RamCleanupPolicy.supportsCrossAppBackgroundCleanup(Build.VERSION.SDK_INT)) {
            setGlobalNotice("Limpeza de processos de outros apps não é permitida pelo Android 14/API 34 ou superior.");
            return;
        }
        if (candidate.activeWorker) {
            setGlobalNotice("Encerramento bloqueado: " + candidate.label + " está sincronizando cards.");
            return;
        }
        if (isProtectedCriticalPackage(candidate.packageName, collectProtectedHelpers())) return;
        String pssText = candidate.pssKb > 0L
                ? "PSS medido: " + formatBytes(candidate.pssKb * 1024L) + ".\n\n"
                : "PSS oculto pelo Android 10+ (PIDs variam conforme o firmware).\n\n";
        String workerWarning = candidate.activeWorker
                ? "Atenção: este app está sincronizando cards/jobs em segundo plano neste momento.\n\n"
                : "";
        new AlertDialog.Builder(this)
                .setTitle("Encerrar " + candidate.label + "?")
                .setMessage(pssText + workerWarning
                        + "O Fire OS receberá uma solicitação segura para encerrar apenas processos em segundo plano deste app.")
                .setNegativeButton("CANCELAR", (dialog, which) -> dialog.dismiss())
                .setPositiveButton("ENCERRAR", (dialog, which) -> endBackgroundPackage(candidate))
                .show();
    }

    private void confirmBatchCleanup() {
        if (!RamCleanupPolicy.supportsCrossAppBackgroundCleanup(Build.VERSION.SDK_INT)) {
            setGlobalNotice("Limpeza de processos de outros apps não é permitida pelo Android 14/API 34 ou superior.");
            return;
        }
        List<ProcessCandidate> safeTargets = safeBatchTargets();
        if (safeTargets.isEmpty()) return;
        long totalKb = 0L;
        for (ProcessCandidate c : safeTargets) totalKb += c.pssKb;
        String summary = totalKb > 0L
                ? safeTargets.size() + " app(s) em cache somando " + formatBytes(totalKb * 1024L) + " de PSS."
                : safeTargets.size() + " app(s) recentes elegíveis.";
        new AlertDialog.Builder(this)
                .setTitle("Liberar RAM segura?")
                .setMessage(summary + "\n\nApps com sincronização ativa de cards e serviços Amazon protegidos foram excluídos do lote.")
                .setNegativeButton("CANCELAR", (dialog, which) -> dialog.dismiss())
                .setPositiveButton("LIBERAR AGORA", (dialog, which) -> runBatchCleanup())
                .show();
    }

    private void endBackgroundPackage(ProcessCandidate candidate) {
        List<ProcessCandidate> single = new ArrayList<>();
        single.add(candidate);
        executeSafeCleanup(single, candidate.label);
    }

    private void runBatchCleanup() {
        List<ProcessCandidate> snapshot = safeBatchTargets();
        if (!snapshot.isEmpty()) executeSafeCleanup(snapshot, snapshot.size() + " app(s)");
    }

    private boolean isActiveWorkerAtCleanup(ActivityManager am, ProcessCandidate candidate) {
        if (candidate == null || am == null) return true;
        if (Build.VERSION.SDK_INT > 28) {
            // Android 10+ may hide other apps' processes/reasons. Avoid guessing for known
            // channel-sync apps; a candidate previously marked active remains protected too.
            return candidate.activeWorker || RamCleanupPolicy.isChannelSyncPackage(candidate.packageName);
        }
        return RamGuardian.hasActiveWorkerPackageNow(am, candidate.packageName);
    }

    private void executeSafeCleanup(final List<ProcessCandidate> targets, final String labelSummary) {
        if (!RamCleanupPolicy.supportsCrossAppBackgroundCleanup(Build.VERSION.SDK_INT)) {
            setGlobalNotice("Nenhum processo foi encerrado: Android 14/API 34+ bloqueia essa operação para apps comuns.");
            return;
        }
        final int runId = ++cleanupGeneration;
        if (processScanStatus != null) processScanStatus.setText("Revalidando e encerrando processos em segundo plano…");
        if (processCleanupResult != null) processCleanupResult.setText("Aguardando estabilização de RAM e verificação de PID (3,5 s)…");

        workerExecutor.execute(() -> {
            if (!RamGuardian.hasUsageAccess(this)) {
                main.post(() -> {
                    if (!isFinishing() && processScanStatus != null) {
                        processScanStatus.setText("Uso de Apps foi revogado. Ative a permissão antes de encerrar processos.");
                    }
                    if (processCleanupResult != null) processCleanupResult.setText("");
                });
                return;
            }
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am == null) {
                main.post(() -> {
                    if (!isFinishing() && processScanStatus != null) processScanStatus.setText("ActivityManager indisponível.");
                });
                return;
            }
            Set<String> protectedHelpers = collectProtectedHelpers();
            long keepWarmMs = Math.max(90_000L, RamGuardian.getKeepWarmMinutes(this) * 60_000L);
            Set<String> protectedRecent = collectRecentlyActivePackages(keepWarmMs);
            if (protectedRecent == null) {
                main.post(() -> {
                    if (!isFinishing() && processScanStatus != null) processScanStatus.setText("Não foi possível consultar Uso de Apps; limpeza cancelada por segurança.");
                    if (processCleanupResult != null) processCleanupResult.setText("");
                });
                return;
            }
            String lastProtectedApp = RamGuardian.getLastProtectedUserApp(this);
            ActivityManager.MemoryInfo before = new ActivityManager.MemoryInfo();
            try { am.getMemoryInfo(before); lastRamBeforeCleanup = before.availMem; }
            catch (Throwable ignored) { lastRamBeforeCleanup = -1L; }

            final List<String> requestedPkgs = new ArrayList<>();
            final List<String> requestFailedPkgs = new ArrayList<>();
            final List<String> protectedWorkerPkgs = new ArrayList<>();
            final Map<String, Set<Integer>> pidsBefore = new HashMap<>();
            long revalidatedPssKb = 0L;
            for (ProcessCandidate candidate : targets) {
                if (protectedRecent.contains(candidate.packageName)
                        || candidate.packageName.equals(lastProtectedApp)
                        || isProtectedCriticalPackage(candidate.packageName, protectedHelpers)) continue;
                if (isActiveWorkerAtCleanup(am, candidate)) {
                    protectedWorkerPkgs.add(candidate.packageName);
                    continue;
                }
                try {
                    PackageInfo packageInfo = getPackageManager().getPackageInfo(candidate.packageName, 0);
                    ApplicationInfo appInfo = packageInfo.applicationInfo;
                    if (appInfo == null) continue;
                    if (!RamGuardian.isCleanupEligibleApp(getPackageManager(), packageInfo)) continue;

                    if (Build.VERSION.SDK_INT <= 28) {
                        Set<Integer> beforeSet = RamGuardian.snapshotBackgroundPids(am, candidate.packageName);
                        long currentPss = measureCurrentBackgroundPss(am, candidate.packageName);
                        if (currentPss <= 0L || beforeSet.isEmpty()) continue;
                        pidsBefore.put(candidate.packageName, beforeSet);
                        revalidatedPssKb += currentPss;
                    }
                    // Re-check after package/PID/PSS inspection so a sync started during
                    // validation is not interrupted by the manual cleanup action.
                    if (isActiveWorkerAtCleanup(am, candidate)) {
                        protectedWorkerPkgs.add(candidate.packageName);
                        pidsBefore.remove(candidate.packageName);
                        continue;
                    }
                    am.killBackgroundProcesses(candidate.packageName);
                    requestedPkgs.add(candidate.packageName);
                } catch (Throwable failure) {
                    requestFailedPkgs.add(candidate.packageName);
                    Log.w(ProductIdentity.LOG_TAG, "Solicitação manual de encerramento falhou: " + candidate.packageName, failure);
                }
            }

            final int finalRequested = requestedPkgs.size();
            final int finalFailed = requestFailedPkgs.size();
            final int finalProtectedWorkers = protectedWorkerPkgs.size();
            final long finalPssKb = revalidatedPssKb;
            main.post(() -> {
                if (isFinishing() || runId != cleanupGeneration) return;
                if (finalRequested == 0) {
                    String status = "Nenhum processo elegível permaneceu em segundo plano na revalidação.";
                    if (finalProtectedWorkers > 0) status = finalProtectedWorkers + " app(s) protegidos por sincronização ativa; nenhuma solicitação enviada.";
                    if (finalFailed > 0) status += " Falha(s) ao enviar: " + finalFailed + ".";
                    if (processScanStatus != null) processScanStatus.setText(status);
                    if (processCleanupResult != null) processCleanupResult.setText("");
                    scanBackgroundProcesses();
                    return;
                }
                logEvent("Limpeza solicitada: " + labelSummary + " (" + finalRequested + " pacote(s)"
                        + (finalPssKb > 0L ? ", PSS " + formatBytes(finalPssKb * 1024L) : "") + ")");
                if (processScanStatus != null) processScanStatus.setText("Solicitação enviada (" + finalRequested + " app(s)). Medindo PID e RAM em 3,5 s…");
                main.postDelayed(() -> {
                    if (isFinishing() || runId != cleanupGeneration || !"DESEMPENHO".equals(currentPage)) return;
                    workerExecutor.execute(() -> {
                        int confirmed = 0;
                        int immune = 0;
                        int rebound = 0;
                        int unverifiable = 0;
                        final boolean pidVerified = Build.VERSION.SDK_INT <= 28;
                        if (pidVerified) {
                            for (String pkg : requestedPkgs) {
                                Set<Integer> beforeSet = pidsBefore.get(pkg);
                                Set<Integer> afterSet = RamGuardian.snapshotBackgroundPids(am, pkg);
                                boolean hadBefore = beforeSet != null && !beforeSet.isEmpty();
                                boolean hasAfter = !afterSet.isEmpty();
                                boolean samePid = false;
                                if (hadBefore && hasAfter) {
                                    for (Integer p : afterSet) {
                                        if (beforeSet.contains(p)) { samePid = true; break; }
                                    }
                                }
                                int outcome = RamCleanupPolicy.classifyKillOutcome(hadBefore, hasAfter, samePid, false);
                                if (outcome == RamCleanupPolicy.KILL_CONFIRMED) confirmed++;
                                else if (outcome == RamCleanupPolicy.KILL_IMMUNE_SAME_PID) immune++;
                                else if (outcome == RamCleanupPolicy.KILL_REBOUND_NEW_PID) {
                                    rebound++;
                                    autoRestartedPackages.add(pkg);
                                    RamGuardian.rememberAutoRestarted(pkg);
                                } else if (outcome == RamCleanupPolicy.KILL_NOT_VERIFIABLE) {
                                    unverifiable++;
                                }
                            }
                        }
                        ActivityManager.MemoryInfo after = new ActivityManager.MemoryInfo();
                        long afterAvail = -1L;
                        try { am.getMemoryInfo(after); afterAvail = after.availMem; }
                        catch (Throwable ignored) { }
                        final int fConfirmed = confirmed;
                        final int fImmune = immune;
                        final int fRebound = rebound;
                        final int fUnverifiable = unverifiable;
                        final long finalAfter = afterAvail;
                        main.post(() -> {
                            if (isFinishing() || runId != cleanupGeneration || !"DESEMPENHO".equals(currentPage)) return;
                            lastRamAfterCleanup = finalAfter;
                            if (processCleanupResult != null) {
                                String pidSummary = pidVerified
                                        ? fConfirmed + "/" + finalRequested + " PID(s) ausente(s) após solicitação"
                                        + (fImmune > 0 ? " · " + fImmune + " mantido(s) pelo sistema" : "")
                                        + (fRebound > 0 ? " · " + fRebound + " rebote(s) detectado(s)" : "")
                                        + (fUnverifiable > 0 ? " · " + fUnverifiable + " não verificável(is)" : "")
                                        : finalRequested + " solicitação(ões) enviada(s) (PID não verificável no API 29+)";
                                if (finalFailed > 0) pidSummary += " · " + finalFailed + " falha(s)";
                                if (finalProtectedWorkers > 0) pidSummary += " · " + finalProtectedWorkers + " sync(s) protegida(s)";
                                if (lastRamBeforeCleanup >= 0L && lastRamAfterCleanup >= 0L) {
                                    long delta = lastRamAfterCleanup - lastRamBeforeCleanup;
                                    processCleanupResult.setTextColor(delta >= 0L ? OK : WARN);
                                    processCleanupResult.setText(pidSummary + " · antes "
                                            + formatBytes(lastRamBeforeCleanup) + " · depois " + formatBytes(lastRamAfterCleanup)
                                            + " · variação: " + signedBytes(delta));
                                } else {
                                    processCleanupResult.setText(pidSummary);
                                }
                            }
                            scanBackgroundProcesses();
                        });
                    });
                }, 3500L);
            });
        });
    }

    private String thermalSummary() {
        if (Build.VERSION.SDK_INT < 29) return "Não exposto nesta API/firmware";
        try {
            PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
            if (power == null) return "Indisponível";
            Method m = PowerManager.class.getMethod("getCurrentThermalStatus");
            int status = ((Number) m.invoke(power)).intValue();
            switch (status) {
                case 0: return "Normal";
                case 1: return "Leve";
                case 2: return "Moderado";
                case 3: return "Severo";
                case 4: return "Crítico";
                case 5: return "Emergência";
                case 6: return "Desligamento térmico";
                default: return "Status " + status;
            }
        } catch (Throwable ignored) { return "Não disponibilizado pelo firmware"; }
    }

    private String lastTrimSummary() {
        int level = lastTrimLevelSeen;
        if (level < 0) return "Nenhum aviso nesta sessão";
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE) return "Memória extremamente baixa";
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE) return "Pressão alta em segundo plano";
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) return "Aplicativo em segundo plano";
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return "Interface ocultada";
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) return "Pressão crítica do sistema";
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) return "Pressão baixa do sistema";
        return "Nível " + level;
    }

    private final class RamBarView extends View {
        private long availBytes;
        private long totalBytes;
        private int barColor = ACCENT;
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        RamBarView(Context context) {
            super(context);
            trackPaint.setColor(0xFF1A2A40);
        }

        void setData(long avail, long total, int color) {
            this.availBytes = Math.max(0L, avail);
            this.totalBytes = Math.max(1L, total);
            this.barColor = color;
            postInvalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            float r = h / 2f;
            canvas.drawRoundRect(0f, 0f, w, h, r, r, trackPaint);
            float usedRatio = Math.max(0.03f, Math.min(1f, (totalBytes - availBytes) / (float) totalBytes));
            fillPaint.setColor(barColor);
            canvas.drawRoundRect(0f, 0f, w * usedRatio, h, r, r, fillPaint);
        }
    }

    private final class MemoryTrendView extends View {
        private final ArrayDeque<Long> points = new ArrayDeque<>();
        private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path trendPath = new Path();

        MemoryTrendView(Context context) {
            super(context);
            gridPaint.setColor(0xFF23354E);
            gridPaint.setStrokeWidth(dp(1));
            linePaint.setColor(ACCENT);
            linePaint.setStrokeWidth(dp(2.5f));
            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeCap(Paint.Cap.ROUND);
            linePaint.setStrokeJoin(Paint.Join.ROUND);
            labelPaint.setColor(MUTED);
            labelPaint.setTextSize(dp(11));
        }

        void addSample(long value) {
            if (value <= 0L) return;
            if (points.size() >= 30) points.removeFirst();
            points.addLast(value);
            postInvalidate();
        }

        void clearSamples() { points.clear(); postInvalidate(); }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float left = dp(4), right = getWidth() - dp(4);
            float top = dp(10), bottom = getHeight() - dp(10);
            if (right <= left || bottom <= top) return;
            for (int i = 0; i < 3; i++) {
                float y = top + (bottom - top) * i / 2f;
                canvas.drawLine(left, y, right, y, gridPaint);
            }
            if (points.size() < 2) {
                canvas.drawText("Coletando amostras…", left + dp(4), (top + bottom) / 2f, labelPaint);
                return;
            }
            long min = Long.MAX_VALUE, max = 0L;
            for (Long value : points) { min = Math.min(min, value); max = Math.max(max, value); }
            if (max <= min) max = min + 1L;
            trendPath.reset();
            int index = 0;
            float width = right - left;
            float step = points.size() > 1 ? width / (points.size() - 1) : width;
            for (Long value : points) {
                float ratio = (value - min) / (float) (max - min);
                float y = bottom - ratio * (bottom - top);
                float x = left + index * step;
                if (index == 0) trendPath.moveTo(x, y); else trendPath.lineTo(x, y);
                index++;
            }
            canvas.drawPath(trendPath, linePaint);
        }
    }

    private void sendHomeControl(String action) {
        try { sendBroadcast(new Intent(action).setPackage(getPackageName()), HomeLogcatWatcher.INTERNAL_PERMISSION); }
        catch (Throwable t) { logEvent("Falha ao enviar comando ao Guard: " + t.getMessage()); }
    }

    private void showSettings() {
        SharedPreferences homeControls = getSharedPreferences(HomeLogcatWatcher.LEGACY_PREFS, MODE_PRIVATE);
        boolean homeEnabled = homeControls.getBoolean("master_enabled", true);
        boolean watcherEnabled = homeControls.getBoolean(HomeLogcatWatcher.KEY_WATCH_ENABLED, true);
        boolean readLogsGranted = Build.VERSION.SDK_INT < 23 || checkSelfPermission("android.permission.READ_LOGS") == PackageManager.PERMISSION_GRANTED;
        boolean closeDialogs = homeControls.getBoolean("close_dialogs_enabled", true);
        boolean windowsChanged = homeControls.getBoolean(HomeLogcatWatcher.KEY_WINDOWS_CHANGED_ENABLED, false);
        LauncherCatalog.Target active = LauncherController.getActiveTarget(this);

        LinearLayout detectorCard = card();
        addCardHeader(detectorCard, "1. Motor HOME Universal", "Detecção antecipada e aceleração");
        addLine(detectorCard, "Launcher ativo", active.label + " (" + active.packageName + ")");
        addLine(detectorCard, "Mecanismo HOME", homeEnabled ? "Ativo" : "Pausado pelo usuário");
        addLine(detectorCard, "Detector antecipado (READ_LOGS)", !watcherEnabled ? "Desativado" : (readLogsGranted ? "Permissão concedida" : "Aguardando ADB"));
        addLine(detectorCard, "Leitor logcat (:homewatch)", homeControls.getString("watcher_status", "Ainda não iniciado"));
        addLine(detectorCard, "TYPE_WINDOWS_CHANGED", windowsChanged ? "Ativo (experimental)" : "Somente diagnóstico");
        addLine(detectorCard, "Alarme HOME", AlarmTuning.describe(this));
        settingsOverrideValue = addLine(detectorCard, "Concorrência Override", overrideContentionSummary());
        addDivider(detectorCard);
        addButton(detectorCard, homeEnabled ? "Pausar mecanismo HOME" : "Ativar mecanismo HOME", () -> {
            boolean next = !getSharedPreferences(HomeLogcatWatcher.LEGACY_PREFS, MODE_PRIVATE).getBoolean("master_enabled", true);
            getSharedPreferences(HomeLogcatWatcher.LEGACY_PREFS, MODE_PRIVATE).edit().putBoolean("master_enabled", next).commit();
            if (!next) getSharedPreferences(HomeLogcatWatcher.LEGACY_PREFS, MODE_PRIVATE).edit()
                    .putString("watcher_status", "pausado pelo usuário").apply();
            if (Build.VERSION.SDK_INT < 28) {
                if (next && RamGuardian.hasUsageAccess(this)) Keeper.start(this);
                else Keeper.stop(this);
            } else {
                if (next && Build.VERSION.SDK_INT == 28 && isGuardServiceEnabled()) AlarmTuning.engage(this);
                else AlarmTuning.release(this);
                Guard.refreshAlarmTuning();
            }
            sendHomeControl(next ? "com.firehome.manager.action.RESUME_GUARD" : "com.firehome.manager.action.PAUSE_GUARD");
            logEvent("Mecanismo HOME " + (next ? "ativado" : "pausado"));
            showPage("CONFIGURAÇÕES");
        }, true);
        addButton(detectorCard, watcherEnabled ? "Desativar detector antecipado (READ_LOGS)" : "Ativar detector antecipado (READ_LOGS)", () -> {
            boolean next = !getSharedPreferences(HomeLogcatWatcher.LEGACY_PREFS, MODE_PRIVATE).getBoolean(HomeLogcatWatcher.KEY_WATCH_ENABLED, true);
            getSharedPreferences(HomeLogcatWatcher.LEGACY_PREFS, MODE_PRIVATE).edit().putBoolean(HomeLogcatWatcher.KEY_WATCH_ENABLED, next).apply();
            if (next) {
                boolean masterOn = getSharedPreferences(HomeLogcatWatcher.LEGACY_PREFS, MODE_PRIVATE)
                        .getBoolean("master_enabled", true);
                getSharedPreferences(HomeLogcatWatcher.LEGACY_PREFS, MODE_PRIVATE).edit()
                        .putString("watcher_status", masterOn
                                ? "solicitando início ao Guard" : "aguardando ativação do mecanismo HOME").apply();
                if (masterOn) sendHomeControl(HomeLogcatWatcher.ACTION_START);
            } else {
                getSharedPreferences(HomeLogcatWatcher.LEGACY_PREFS, MODE_PRIVATE).edit()
                        .putString("watcher_status", "desativado").apply();
                HomeLogcatWatcher.stop(this);
            }
            logEvent("Detector antecipado " + (next ? "ativado" : "desativado"));
            showPage("CONFIGURAÇÕES");
        }, false);
        addButton(detectorCard, "Reiniciar mecanismo HOME", () -> {
            sendHomeControl("com.firehome.manager.action.RESTART_GUARD");
            logEvent("Mecanismo HOME reiniciado pelo gerenciador");
            showPage("CONFIGURAÇÕES");
        }, false);
        addButton(detectorCard, closeDialogs ? "Desativar sinal homekey do Android" : "Ativar sinal homekey do Android", () -> {
            boolean next = !getSharedPreferences(HomeLogcatWatcher.LEGACY_PREFS, MODE_PRIVATE).getBoolean("close_dialogs_enabled", true);
            getSharedPreferences(HomeLogcatWatcher.LEGACY_PREFS, MODE_PRIVATE).edit().putBoolean("close_dialogs_enabled", next).apply();
            logEvent("Sinal ACTION_CLOSE_SYSTEM_DIALOGS " + (next ? "ativado" : "desativado"));
            showPage("CONFIGURAÇÕES");
        }, false);
        addButton(detectorCard, windowsChanged ? "Desativar sinal TYPE_WINDOWS_CHANGED" : "Testar sinal TYPE_WINDOWS_CHANGED", () -> {
            boolean next = !getSharedPreferences(HomeLogcatWatcher.LEGACY_PREFS, MODE_PRIVATE)
                    .getBoolean(HomeLogcatWatcher.KEY_WINDOWS_CHANGED_ENABLED, false);
            getSharedPreferences(HomeLogcatWatcher.LEGACY_PREFS, MODE_PRIVATE).edit()
                    .putBoolean(HomeLogcatWatcher.KEY_WINDOWS_CHANGED_ENABLED, next).apply();
            logEvent("Sinal TYPE_WINDOWS_CHANGED " + (next ? "ativado para teste" : "retornado a diagnóstico"));
            showPage("CONFIGURAÇÕES");
        }, false);
        if (!readLogsGranted && watcherEnabled) {
            addButton(detectorCard, "Como liberar READ_LOGS pelo ADB", () -> new AlertDialog.Builder(this)
                    .setTitle("Permissão do detector antecipado")
                    .setMessage("No computador, com o Fire Stick conectado por ADB, execute:\n\nadb shell pm grant com.firehome.manager android.permission.READ_LOGS\n\nDepois volte ao aplicativo e reinicie o mecanismo HOME. Sem essa permissão, o Guard continua usando o detector de acessibilidade.")
                    .setPositiveButton("OK", null).show(), false);
        }
        if (Build.VERSION.SDK_INT == 28) {
            addButton(detectorCard, "Otimizar alarme HOME (Fire OS 7)", () -> {
                boolean optimized = AlarmTuning.engage(this);
                Guard.refreshAlarmTuning();
                String message = optimized
                        ? "O alarme HOME agora usa min_futurity=0. A abertura pelo Guard não precisa mais aguardar a futurity padrão do Fire OS."
                        : "O Fire OS não concedeu WRITE_SECURE_SETTINGS. Para liberar a otimização, execute uma vez no computador:\n\nadb shell pm grant com.firehome.manager android.permission.WRITE_SECURE_SETTINGS\n\nDepois volte ao aplicativo.";
                new AlertDialog.Builder(this)
                        .setTitle(optimized ? "Alarme HOME otimizado" : "Concessão necessária")
                        .setMessage(message)
                        .setPositiveButton("OK", (dialog, which) -> dialog.dismiss())
                        .show();
                logEvent("Otimização do alarme HOME: " + (optimized ? "aplicada" : "aguardando WRITE_SECURE_SETTINGS"));
                showPage("CONFIGURAÇÕES");
            }, false);
        }

        LinearLayout transitionCard = card();
        addCardHeader(transitionCard, "2. Transição Visual & Permissões", "Acessibilidade e Uso de Apps");
        settingsEngineStateValue = addLine(transitionCard, "Estado do motor HOME", homeEngineState());
        settingsUsageStateValue = addLine(transitionCard, "Uso de Apps", usageAccessSummary());
        addLine(transitionCard, "Transição HOME", "Direta, sem overlay ou imagem sintética; a Amazon ainda depende do comportamento do firmware");
        addDivider(transitionCard);
        TextView transitionNote = text("O Fire Home Bridge não cria tela preta nem prévias fictícias. A ausência total de quadros da Amazon precisa ser validada no Fire TV.", 12, WARN, false);
        transitionNote.setPadding(0, dp(6), 0, dp(4));
        transitionCard.addView(transitionNote);
        if (Build.VERSION.SDK_INT >= 28) {
            addButton(transitionCard, "Abrir Acessibilidade", () -> openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS), true);
        }
        addButton(transitionCard, "Abrir Uso de Apps", () -> openSettings(Settings.ACTION_USAGE_ACCESS_SETTINGS), false);

        LinearLayout tuning = card();
        addCardHeader(tuning, "3. Memória & Proteções", "Guardião automático e exclusões");
        settingsAutoCleanupValue = addLine(tuning, "Limpeza automática de RAM", autoCleanupStatus(false));
        addLine(tuning, "Preservar apps usados nos últimos", RamGuardian.getKeepWarmMinutes(this) + " min");
        addDivider(tuning);
        if (RamCleanupPolicy.supportsCrossAppBackgroundCleanup(Build.VERSION.SDK_INT)) {
            addButton(tuning, RamGuardian.isAutoEnabled(this)
                    ? "Desativar limpeza automática de RAM"
                    : "Ativar limpeza automática de RAM", () -> {
                boolean nextState = !RamGuardian.isAutoEnabled(this);
                RamGuardian.setAutoEnabled(this, nextState);
                logEvent("Limpeza automática de RAM " + (nextState ? "ativada" : "desativada"));
                showPage("CONFIGURAÇÕES");
            }, false);
        } else {
            TextView passiveMemory = text("Monitoramento passivo neste Android: a limpeza de processos de terceiros é bloqueada pelo sistema.", 12, WARN, false);
            passiveMemory.setPadding(0, dp(6), 0, dp(4));
            tuning.addView(passiveMemory);
        }
        addButton(tuning, "Alterar tempo de preservação (3 / 10 / 30 min)", () -> {
            int minutes = RamGuardian.cycleKeepWarmMinutes(this);
            logEvent("Tempo de preservação de apps recentes: " + minutes + " min");
            showPage("CONFIGURAÇÕES");
        }, false);
        addDivider(tuning);
        List<String> protectedList = new ArrayList<>(RamGuardian.getUserProtected(this));
        Collections.sort(protectedList);
        addLine(tuning, "Apps protegidos por você", protectedList.isEmpty() ? "Nenhum" : String.valueOf(protectedList.size()));
        for (final String pkg : protectedList) {
            String shown = pkg;
            try {
                shown = String.valueOf(getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0)));
            } catch (Throwable ignored) { }
            final String shownName = shown;
            addButton(tuning, "Remover proteção: " + shownName, () -> {
                RamGuardian.setUserProtected(this, pkg, false);
                logEvent("Proteção removida: " + shownName);
                showPage("CONFIGURAÇÕES");
            }, false);
        }
    }

    private void showHistory() {
        LinearLayout logs = card();
        addCardHeader(logs, "Auditoria", "Histórico local de ações");
        String raw = history.getString("events", "[]");
        try {
            JSONArray events = new JSONArray(raw);
            if (events.length() == 0) {
                TextView empty = text("Nenhum registro disponível.", 13, MUTED, false);
                empty.setPadding(0, dp(8), 0, dp(4));
                logs.addView(empty);
            }
            for (int i = events.length() - 1; i >= 0; i--) {
                JSONObject event = events.getJSONObject(i);
                TextView line = text(event.optString("time") + " · " + event.optString("message"), 12, TEXT, false);
                line.setPadding(0, dp(6), 0, dp(6));
                logs.addView(line);
            }
        } catch (Exception e) { logs.addView(text("Não foi possível ler o histórico local.", 13, WARN, false)); }
        addDivider(logs);
        addButton(logs, "Limpar histórico", () -> new AlertDialog.Builder(this)
                .setTitle("Limpar histórico?")
                .setMessage("Todos os eventos registrados nesta instalação serão removidos.")
                .setNegativeButton("CANCELAR", (dialog, which) -> dialog.dismiss())
                .setPositiveButton("LIMPAR", (dialog, which) -> {
                    history.edit().putString("events", "[]").apply();
                    logEvent("Histórico reiniciado");
                    showPage("REGISTROS");
                })
                .show(), false);
    }

    private String safe(String value) { return value == null || value.trim().isEmpty() ? "—" : value; }

    private String packageVersion(String pkg) {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(pkg, 0);
            return safe(info.versionName) + " (" + info.versionCode + ")";
        } catch (Exception e) { return "Não instalado"; }
    }

    private String mechanismName() {
        int api = Build.VERSION.SDK_INT;
        if (api >= 25 && api <= 27) return "Fire OS 6 · Keeper (API " + api + ")";
        if (api == 28) return "Fire OS 7 · Guard";
        if (api == 29 || api == 30) return "Fire OS 8 · Guard (API " + api + ")";
        if (api >= 31 && api <= 34) return "Fire OS 14 · Guard (API " + api + ")";
        if (api == 35 || api == 36) return "Fire OS 16 · Guard (API " + api + ")";
        return "Android/Fire OS API " + api + " · Guard";
    }

    private String usageAccessSummary() {
        if (RamGuardian.hasUsageAccess(this)) return "Permitido";
        return Build.VERSION.SDK_INT < 28
                ? "Não permitido (necessário para o Keeper e limpeza segura)"
                : "Não permitido (necessário para preservar apps recentes)";
    }

    private String autoCleanupStatus(boolean includeDetails) {
        if (!RamCleanupPolicy.supportsCrossAppBackgroundCleanup(Build.VERSION.SDK_INT)) {
            return "Monitoramento passivo · Android 14+ não permite encerrar outros apps";
        }
        if (!RamGuardian.isAutoEnabled(this)) return "Desativado pelo usuário";
        if (!RamGuardian.hasUsageAccess(this)) return "Ativo · aguardando Uso de Apps";
        return includeDetails
                ? "Ativo · preserva launcher, sincronização de cards, último app e recentes"
                : "Ativo (calibrado)";
    }

    private boolean isGuardServiceEnabled() {
        if (Build.VERSION.SDK_INT < 28) return false;
        try {
            String enabled = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            int master = Settings.Secure.getInt(getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            return master == 1 && enabled != null
                    && enabled.toLowerCase(Locale.US).contains("com.firehome.manager/com.firehome.manager.guard");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private String homeEngineState() {
        if (Build.VERSION.SDK_INT >= 28) {
            return isGuardServiceEnabled() ? "Guard habilitado" : "Guard não habilitado";
        }
        try {
            AppOpsManager ops = (AppOpsManager) getSystemService(APP_OPS_SERVICE);
            int mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED ? "Usage Access permitido" : "Usage Access não permitido";
        } catch (Throwable ignored) { return "Usage Access indisponível"; }
    }

    private String homeAccelerationState() {
        return AlarmTuning.describe(this);
    }

    private String overrideContentionSummary() {
        if (Build.VERSION.SDK_INT < 28) return "Não aplicável no Keeper";
        LauncherCatalog.Target active = LauncherController.getActiveTarget(this);
        return Guard.hasCompetingAccessibilityOverride(this)
                ? "Concorrência ativa (desative no " + active.label + ")"
                : "Sem concorrência (motor HOME exclusivo)";
    }

    private String homeLatencySummary() {
        if (Build.VERSION.SDK_INT < 28) return "Não disponível no Keeper (API " + Build.VERSION.SDK_INT + ")";
        SharedPreferences perf = getSharedPreferences("home_performance", MODE_PRIVATE);
        long millis = perf.getLong("last_ms", -1L);
        long wall = perf.getLong("last_wall_ms", 0L);
        if (millis < 0L || wall <= 0L) return "Aguardando primeira medição";
        return String.format(Locale.forLanguageTag("pt-BR"), "%.2f s", millis / 1000.0)
                + " · " + DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(wall));
    }

    private String homeAverageSummary() {
        if (Build.VERSION.SDK_INT < 28) return "Não disponível no Keeper (API " + Build.VERSION.SDK_INT + ")";
        SharedPreferences perf = getSharedPreferences("home_performance", MODE_PRIVATE);
        int samples = perf.getInt("samples", 0);
        long average = perf.getLong("average_ms", -1L);
        if (samples <= 0 || average < 0L) return "Aguardando medições";
        return String.format(Locale.forLanguageTag("pt-BR"), "%.2f s (%d amostra(s))", average / 1000.0, samples);
    }

    private String systemRamSummary() {
        ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        if (am == null) return "Indisponível";
        try { am.getMemoryInfo(info); } catch (Throwable t) { return "Indisponível"; }
        return formatBytes(info.availMem) + " disponível / " + formatBytes(info.totalMem);
    }

    private String calibratedFloorSummary() {
        ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        if (am == null) return "Indisponível";
        try { am.getMemoryInfo(info); } catch (Throwable t) { return "Indisponível"; }
        long floor = RamCleanupPolicy.computePressureFloorBytes(info.totalMem, info.threshold);
        return formatBytes(floor) + " (threshold " + formatBytes(info.threshold) + ")";
    }

    private String ownMemorySummary() {
        Runtime r = Runtime.getRuntime();
        long used = r.totalMemory() - r.freeMemory();
        return formatBytes(used) + " / " + formatBytes(r.maxMemory());
    }

    private String signedBytes(long n) {
        return RamGuardian.signedBytes(n);
    }

    private String formatBytes(long n) {
        return RamGuardian.formatBytes(n);
    }

    private void openActiveLauncher() {
        try {
            LauncherCatalog.Target target = LauncherController.resolveActiveOrFallback(this);
            if (target == null) {
                setGlobalNotice("Nenhum launcher configurado está instalado. Abra a aba Launchers para instalar ou escolher um.");
                return;
            }
            Intent intent = LauncherController.buildLaunchIntent(this, target);
            logEvent("Launcher aberto pelo gerenciador: " + target.label);
            startActivity(intent);
            overridePendingTransition(0, 0);
        } catch (Exception e) {
            setGlobalNotice("Falha ao abrir launcher: " + e.getMessage());
        }
    }

    private void openSettings(String action) {
        try { startActivity(new Intent(action)); }
        catch (Exception e) {
            setGlobalNotice("Configuração indisponível neste Fire OS.");
        }
    }

    private void logEvent(String message) {
        RamGuardian.appendHistory(this, message);
    }

    private boolean canInstallUnknownSources() {
        if (Build.VERSION.SDK_INT < 26) return true;
        try {
            Method method = PackageManager.class.getMethod("canRequestPackageInstalls");
            return Boolean.TRUE.equals(method.invoke(getPackageManager()));
        } catch (Throwable t) { return false; }
    }

    private void startInstaller(File apk) {
        if (apk == null || !apk.exists() || !LauncherCatalog.isSafeApkFilename(apk.getName())) {
            setGlobalNotice("APK temporário não encontrado ou inválido.");
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !canInstallUnknownSources()) {
            waitingForInstallPermission = true;
            setGlobalNotice("Autorize a instalação de apps desconhecidos para Fire Home Bridge e retorne.");
            try { startActivity(new Intent("android.settings.MANAGE_UNKNOWN_APP_SOURCES", Uri.parse("package:" + getPackageName()))); }
            catch (Exception e) {
                waitingForInstallPermission = false;
                setGlobalNotice("Abra as permissões de instalação nas configurações do Fire OS.");
            }
            return;
        }
        try {
            Uri uri = Uri.parse("content://" + getPackageName() + ".apkprovider/" + Uri.encode(apk.getName()));
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
            logEvent("Instalador do Fire OS aberto para " + apk.getName());
            setGlobalNotice("Instalador aberto. Confirme a instalação na TV.");
        } catch (Exception e) {
            setGlobalNotice("Não foi possível abrir o instalador: " + e.getMessage());
        }
    }
}
