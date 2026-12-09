package tv.dumbtv.home;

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
import android.util.DisplayMetrics;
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
import android.provider.Settings;
import android.view.FrameMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.Button;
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
import java.security.MessageDigest;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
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
 * Native, remote-friendly Projectivy Bridge manager.
 * Compatible with Android API 25+ (Fire OS 6/7/8).
 * Live profiling runs only while Desempenho is visible; process scanning runs off the UI thread.
 */
public final class ManagerActivity extends Activity {
    private static final String PROJECTIVY = "com.spocky.projengmenu";
    private static final String RELEASE_API = "https://api.github.com/repos/spocky/miproja1/releases/latest";

    private static final int BG = 0xFF09111E;
    private static final int PANEL = 0xFF121D30;
    private static final int PANEL_ALT = 0xFF192840;
    private static final int PANEL_FOCUS = 0xFF1D3B58;
    private static final int BORDER = 0xFF243752;
    private static final int ACCENT = 0xFF38BDF8;
    private static final int TEXT = 0xFFF8FAFC;
    private static final int MUTED = 0xFF9FB2C9;
    private static final int OK = 0xFF34D399;
    private static final int WARN = 0xFFFBBF24;
    private static final int CRIT = 0xFFF87171;

    private static final String[] PAGES = {"INÍCIO", "DESEMPENHO", "ATUALIZAÇÕES", "CONFIGURAÇÕES", "REGISTROS"};

    private LinearLayout pageContent;
    private TextView globalStatus;
    private TextView homeBridgeStateValue;
    private TextView homeRamValue;
    private TextView homeLatencyValue;
    private TextView homeAutoCleanupValue;
    private RamBarView homeRamBar;
    private TextView settingsBridgeStateValue;
    private TextView settingsUsageStateValue;
    private TextView settingsAutoCleanupValue;

    private TextView updateStatus;
    private TextView updateLatestValue;
    private TextView updateFileValue;
    private Button updateActionButton;

    private String latestUrl;
    private String latestDigest;
    private String latestTag;
    private String latestName;
    private boolean latestCheckInProgress;
    private File pendingApk;
    private boolean waitingForInstallPermission;
    private String currentPage = "INÍCIO";
    private boolean lastRenderedPortrait;
    private boolean uiDetached;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService workerExecutor = Executors.newSingleThreadExecutor();
    private SharedPreferences history;

    private final Map<String, LinearLayout> navButtons = new HashMap<>();
    private final Map<String, ImageView> navIcons = new HashMap<>();
    private final Map<String, TextView> navLabels = new HashMap<>();

    // Live profiling runs only while the user is viewing Desempenho.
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
    private double latestBridgeCpuPercent = -1.0;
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

    // Atualiza RAM/latência da Início a cada 3 s enquanto a página está visível.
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
        history = getSharedPreferences("manager_history", MODE_PRIVATE);
        syncPendingApkFromDisk();
        logEvent("Gerenciador aberto");
        buildShell();
        showPage("INÍCIO");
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
        // No Keeper (API 25-27), começar/recomeçar assim que o usuário conceder Usage Access.
        if (Build.VERSION.SDK_INT < 28 && RamGuardian.hasUsageAccess(this)) Keeper.start(this);
        // A otimização do alarme é exclusiva do Fire OS 7/API 28. Em API 29+ o Guard usa
        // lançamento direto; um valor órfão deixado por uma versão anterior ainda é restaurado.
        if (Build.VERSION.SDK_INT >= 28) {
            if (Build.VERSION.SDK_INT == 28 && isGuardServiceEnabled()) AlarmTuning.engage(this);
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
        cleanupInstalledApk();
    }

    /** Libera espaço na Fire TV: remove o APK baixado quando o Projectivy já está nessa versão (ou mais nova). */
    private void cleanupInstalledApk() {
        if (downloadInProgress) return;
        workerExecutor.execute(() -> {
            try {
                File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (dir == null) return;
                File apk = new File(dir, "Projectivy-latest.apk");
                File part = new File(dir, "Projectivy-latest.apk.part");
                if (part.exists() && !downloadInProgress) part.delete();
                if (!apk.isFile()) return;
                PackageInfo archive = getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(), 0);
                PackageInfo installed = getPackageManager().getPackageInfo(PROJECTIVY, 0);
                if (archive == null || installed.versionCode >= archive.versionCode) apk.delete();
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
        stopPerformanceMonitor();
        main.removeCallbacksAndMessages(null);
        workerExecutor.shutdownNow();
        super.onDestroy();
    }

    /** Em TV, "Voltar" volta para a Início em vez de fechar o app direto de uma aba. */
    @Override public void onBackPressed() {
        if (!"INÍCIO".equals(currentPage) && !uiDetached && pageContent != null) showPage("INÍCIO");
        else super.onBackPressed();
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
        homeBridgeStateValue = null;
        homeRamValue = null;
        homeLatencyValue = null;
        homeAutoCleanupValue = null;
        homeRamBar = null;
        settingsBridgeStateValue = null;
        settingsUsageStateValue = null;
        settingsAutoCleanupValue = null;
        updateStatus = null;
        updateLatestValue = null;
        updateFileValue = null;
        updateActionButton = null;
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
            if (dir != null) {
                File apk = new File(dir, "Projectivy-latest.apk");
                if (apk.isFile() && apk.length() >= 500000L) pendingApk = apk;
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
        root.setPadding(dp(portrait ? 16 : 34), dp(portrait ? 14 : 22), dp(portrait ? 16 : 34), dp(portrait ? 12 : 16));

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
        TextView brand = text("Projectivy Bridge", portrait ? 18 : 21, TEXT, true);
        titleWrap.addView(brand);
        header.addView(titleWrap, new LinearLayout.LayoutParams(0, -2, 1));

        TextView version = text(safe(Build.MODEL) + "  ·  v2.8.1", 11, MUTED, false);
        version.setSingleLine(true);
        header.addView(version);
        root.addView(header);

        ScrollView scroll = new ScrollView(this);
        final int scrollId = 2001;
        scroll.setId(scrollId);
        scroll.setFillViewport(true);

        final int[] navIds = { 1001, 1002, 1003, 1004, 1005 };
        LinearLayout navWrapper = new LinearLayout(this);
        navWrapper.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams navWrapLp = new LinearLayout.LayoutParams(-1, -2);
        navWrapLp.topMargin = dp(portrait ? 10 : 14);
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
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(46), 1);
                lp.setMargins(dp(4), 0, dp(4), 0);
                navRow.addView(item, lp);
            }
            navWrapper.addView(navRow, new LinearLayout.LayoutParams(-1, -2));
        } else {
            LinearLayout row1 = new LinearLayout(this);
            row1.setOrientation(LinearLayout.HORIZONTAL);
            for (int i = 0; i < 3; i++) {
                LinearLayout item = navItem(PAGES[i], true);
                item.setId(navIds[i]);
                item.setNextFocusLeftId(navIds[(i - 1 + PAGES.length) % PAGES.length]);
                item.setNextFocusRightId(navIds[i + 1]);
                item.setNextFocusDownId(i < 2 ? navIds[i + 3] : navIds[4]);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), 1);
                lp.setMargins(dp(3), 0, dp(3), dp(6));
                row1.addView(item, lp);
            }
            LinearLayout row2 = new LinearLayout(this);
            row2.setOrientation(LinearLayout.HORIZONTAL);
            for (int i = 3; i < 5; i++) {
                LinearLayout item = navItem(PAGES[i], true);
                item.setId(navIds[i]);
                item.setNextFocusLeftId(navIds[i - 1]);
                item.setNextFocusRightId(navIds[(i + 1) % PAGES.length]);
                item.setNextFocusUpId(i == 3 ? navIds[0] : navIds[1]);
                item.setNextFocusDownId(scrollId);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), 1);
                lp.setMargins(dp(3), 0, dp(3), 0);
                row2.addView(item, lp);
            }
            navWrapper.addView(row1, new LinearLayout.LayoutParams(-1, -2));
            navWrapper.addView(row2, new LinearLayout.LayoutParams(-1, -2));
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
        setContentView(root);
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
        if ("INÍCIO".equals(page)) return "ic_pb_home";
        if ("DESEMPENHO".equals(page)) return "ic_pb_perf";
        if ("ATUALIZAÇÕES".equals(page)) return "ic_pb_update";
        if ("CONFIGURAÇÕES".equals(page)) return "ic_pb_settings";
        return "ic_pb_logs";
    }

    private int fallbackIconForPage(String page) {
        if ("INÍCIO".equals(page)) return android.R.drawable.ic_menu_view;
        if ("DESEMPENHO".equals(page)) return android.R.drawable.ic_menu_manage;
        if ("ATUALIZAÇÕES".equals(page)) return android.R.drawable.ic_popup_sync;
        if ("CONFIGURAÇÕES".equals(page)) return android.R.drawable.ic_menu_preferences;
        return android.R.drawable.ic_menu_recent_history;
    }

    private String displayLabelForPage(String page) {
        if ("INÍCIO".equals(page)) return "Início";
        if ("DESEMPENHO".equals(page)) return "Desempenho";
        if ("ATUALIZAÇÕES".equals(page)) return "Atualizações";
        if ("CONFIGURAÇÕES".equals(page)) return "Configurações";
        return "Registros";
    }

    private LinearLayout navItem(final String page, boolean portrait) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.HORIZONTAL);
        item.setGravity(Gravity.CENTER);
        item.setPadding(dp(portrait ? 5 : 8), 0, dp(portrait ? 5 : 8), 0);
        item.setFocusable(true);
        item.setClickable(true);
        ImageView icon = new ImageView(this);
        Drawable d = resolveVectorIcon(iconNameForPage(page), fallbackIconForPage(page), ACCENT);
        if (d != null) icon.setImageDrawable(d);
        int iconDim = dp(portrait ? 15 : 18);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(iconDim, iconDim);
        iconLp.rightMargin = dp(portrait ? 5 : 7);
        item.addView(icon, iconLp);
        TextView label = text(displayLabelForPage(page), portrait ? 11 : 12, TEXT, true);
        label.setSingleLine(true);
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
        if (upper.contains("ATUALIZ") || upper.contains("BAIXAR") || upper.contains("INSTALAR") || upper.contains("VERIFICAR")) return "ic_pb_update";
        if (upper.contains("LIBERAR") || upper.contains("RAM") || upper.contains("ANALISAR") || upper.contains("GUARDIÃO")) return "ic_pb_ram";
        if (upper.contains("TESTE") || upper.contains("DESEMPENHO")) return "ic_pb_perf";
        if (upper.contains("PROJECTIVY")) return "ic_pb_home";
        if (upper.contains("REGISTRO") || upper.contains("HISTÓRICO")) return "ic_pb_logs";
        if (upper.contains("CONFIG") || upper.contains("ACESSIBILIDADE") || upper.contains("USO DE APPS") || upper.contains("TRANSIÇÃO") || upper.contains("COBERTURA")) return "ic_pb_settings";
        return "ic_pb_perf";
    }

    private Button actionButton(String label, boolean compact) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(TEXT);
        b.setTextSize(compact ? 12 : 14);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        Drawable actionIcon = resolveVectorIcon(iconNameForAction(label), android.R.drawable.ic_menu_info_details, ACCENT);
        if (actionIcon != null) {
            b.setCompoundDrawablesWithIntrinsicBounds(actionIcon, null, null, null);
            b.setCompoundDrawablePadding(dp(9));
        }
        b.setMinHeight(dp(compact ? 42 : 52));
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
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
            row.addView(l, new LinearLayout.LayoutParams(dp(185), -2));
            row.addView(v, new LinearLayout.LayoutParams(0, -2, 1));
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
            row.addView(value, new LinearLayout.LayoutParams(0, -2, 1));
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
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(52));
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
        homeBridgeStateValue = null;
        homeRamValue = null;
        homeLatencyValue = null;
        homeAutoCleanupValue = null;
        homeRamBar = null;
        settingsBridgeStateValue = null;
        settingsUsageStateValue = null;
        settingsAutoCleanupValue = null;
        updateStatus = null;
        updateLatestValue = null;
        updateFileValue = null;
        updateActionButton = null;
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
        else if ("DESEMPENHO".equals(page)) showPerformance();
        else if ("ATUALIZAÇÕES".equals(page)) showUpdates();
        else if ("CONFIGURAÇÕES".equals(page)) showSettings();
        else showHistory();
        setGlobalNotice(null);
    }

    private void refreshDynamicStatus() {
        if ("INÍCIO".equals(currentPage)) {
            if (homeBridgeStateValue != null) homeBridgeStateValue.setText(bridgeState());
            if (homeRamValue != null) homeRamValue.setText(systemRamSummary());
            if (homeLatencyValue != null) homeLatencyValue.setText(homeLatencySummary());
            if (homeAutoCleanupValue != null) homeAutoCleanupValue.setText(autoCleanupStatus(false));
            updateRamBar(homeRamBar);
        } else if ("CONFIGURAÇÕES".equals(currentPage)) {
            if (settingsBridgeStateValue != null) settingsBridgeStateValue.setText(bridgeState());
            if (settingsUsageStateValue != null) settingsUsageStateValue.setText(usageAccessSummary());
            if (settingsAutoCleanupValue != null) settingsAutoCleanupValue.setText(autoCleanupStatus(false));
        }
    }

    private void showHome() {
        LinearLayout hero = card();
        TextView headline = text("Projectivy na tela inicial", portraitTitleSize(), TEXT, true);
        hero.addView(headline);
        TextView desc = text("Atalho direto para abrir o launcher e manter o Fire TV leve.", 13, MUTED, false);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(-1, -2);
        dLp.topMargin = dp(4);
        dLp.bottomMargin = dp(12);
        hero.addView(desc, dLp);

        boolean portrait = isPortrait();
        LinearLayout heroActions = new LinearLayout(this);
        heroActions.setOrientation(portrait ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        Button openBtn = actionButton("Abrir Projectivy", false);
        openBtn.setTag(Boolean.TRUE);
        styleActionButton(openBtn, false);
        openBtn.setOnClickListener(v -> openProjectivy());
        LinearLayout.LayoutParams openLp = portrait
                ? new LinearLayout.LayoutParams(-1, dp(50))
                : new LinearLayout.LayoutParams(0, dp(50), 1);
        if (!portrait) openLp.rightMargin = dp(6);
        heroActions.addView(openBtn, openLp);

        Button perfBtn = actionButton("Gerenciar RAM", false);
        perfBtn.setOnClickListener(v -> showPage("DESEMPENHO"));
        LinearLayout.LayoutParams perfLp = portrait
                ? new LinearLayout.LayoutParams(-1, dp(50))
                : new LinearLayout.LayoutParams(0, dp(50), 1);
        if (portrait) perfLp.topMargin = dp(8);
        else perfLp.leftMargin = dp(6);
        heroActions.addView(perfBtn, perfLp);
        hero.addView(heroActions);

        LinearLayout memory = card();
        memory.addView(text("Memória do Fire TV", 15, TEXT, true));
        homeRamBar = new RamBarView(this);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(-1, dp(18));
        barLp.topMargin = dp(10);
        barLp.bottomMargin = dp(6);
        memory.addView(homeRamBar, barLp);
        updateRamBar(homeRamBar);
        homeRamValue = addLine(memory, "RAM disponível / total", systemRamSummary());
        addLine(memory, "Heap do Bridge", ownMemorySummary());
        homeAutoCleanupValue = addLine(memory, "Limpeza automática de RAM", autoCleanupStatus(false));

        LinearLayout device = card();
        device.addView(text("Sistema e Bridge", 15, TEXT, true));
        addLine(device, "Aparelho", safe(Build.MODEL) + " (" + safe(Build.DEVICE) + ") · Android " + safe(Build.VERSION.RELEASE));
        addLine(device, "Projectivy", projectivyVersion());
        addLine(device, "Mecanismo HOME", mechanismName());
        homeBridgeStateValue = addLine(device, "Estado do Bridge", bridgeState());
        homeLatencyValue = addLine(device, "Último tempo HOME → Projectivy", homeLatencySummary());
        addLine(device, "Aceleração HOME", homeAccelerationState());
        addDivider(device);
        addButton(device, "Atualizar Projectivy", () -> showPage("ATUALIZAÇÕES"), false);
        main.removeCallbacks(homeTicker);
        main.post(homeTicker);
    }

    private int portraitTitleSize() {
        return isPortrait() ? 20 : 23;
    }

    private void showPerformance() {
        LinearLayout live = card();
        live.addView(text("Memória e limpeza automática", 15, TEXT, true));
        perfRamBar = new RamBarView(this);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(-1, dp(18));
        barLp.topMargin = dp(10);
        barLp.bottomMargin = dp(6);
        live.addView(perfRamBar, barLp);

        perfRamValue = addMetricLine(live, "RAM disponível / total", "Lendo…");
        perfPressureValue = addMetricLine(live, "Pressão de memória", "Lendo…");
        perfPssValue = addMetricLine(live, "PSS do Bridge", "Lendo…");
        perfHeapValue = addMetricLine(live, "Heap Java do Bridge", "Lendo…");
        perfCpuValue = addMetricLine(live, "CPU do Bridge", "Lendo…");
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
        addLine(live, "Último app preservado (o que você estava usando)", RamGuardian.getLastProtectedUserAppDisplay(this));
        addLine(live, "Última limpeza automática", RamGuardian.getLastAutoActionSummary(this));
        addButton(live, autoGuardianOn
                ? "Desativar limpeza automática de RAM"
                : "Ativar limpeza automática de RAM", () -> {
            boolean nextState = !RamGuardian.isAutoEnabled(this);
            RamGuardian.setAutoEnabled(this, nextState);
            logEvent("Limpeza automática de RAM " + (nextState ? "ativado" : "desativado"));
            showPage("DESEMPENHO");
        }, false);

        LinearLayout processes = card();
        processes.addView(text("Apps em segundo plano", 15, TEXT, true));
        TextView processNote = text(
                Build.VERSION.SDK_INT <= 28
                        ? "Limpa em lote apenas apps de usuário ociosos; apps Amazon ficam somente no encerramento individual."
                        : "Android 10+: usa Uso de Apps para listar apenas apps de usuário recentes sem reinícios a frio.",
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
        LinearLayout.LayoutParams scanLp = portrait
                ? new LinearLayout.LayoutParams(-1, dp(50))
                : new LinearLayout.LayoutParams(0, dp(50), 1);
        if (!portrait) scanLp.rightMargin = dp(6);
        cleanupActions.addView(processScan, scanLp);

        batchCleanupButton = actionButton("Liberar seguros", false);
        batchCleanupButton.setEnabled(false);
        batchCleanupButton.setAlpha(0.55f);
        batchCleanupButton.setOnClickListener(v -> confirmBatchCleanup());
        LinearLayout.LayoutParams batchLp = portrait
                ? new LinearLayout.LayoutParams(-1, dp(50))
                : new LinearLayout.LayoutParams(0, dp(50), 1);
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
        render.addView(text("Redirecionamento HOME e teste de 20s", 15, TEXT, true));
        perfFrameValue = addMetricLine(render, "Quadros lentos da interface", "Coletando…");
        perfHomeLatencyValue = addLine(render, "HOME → janela Projectivy", homeLatencySummary());
        perfHomeAverageValue = addLine(render, "Média HOME → Projectivy", homeAverageSummary());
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

    /**
     * FrameMetrics.DEADLINE was added in API 31 and is not present in the API-25 compile SDK.
     */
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
        latestBridgeCpuPercent = -1.0;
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
            int color = ACCENT;
            if (info.lowMemory || info.availMem <= info.threshold) color = CRIT;
            else if (info.availMem <= info.threshold + (info.threshold / 2L)) color = WARN;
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
            int barColor = ACCENT;
            String pressure;
            if (info.lowMemory || info.availMem <= info.threshold) {
                pressure = "CRÍTICA • Fire OS sinaliza pouca RAM";
                barColor = CRIT;
            } else if (info.availMem <= info.threshold + (info.threshold / 2L)) {
                pressure = "ATENÇÃO • próxima do limite";
                barColor = WARN;
            } else {
                pressure = "NORMAL";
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
                perfPressureValue.setText(pressure + " • limite " + formatBytes(info.threshold));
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
            if (perfPssValue != null) perfPssValue.setText(formatBytes(own.getTotalPss() * 1024L) + " • PSS próprio");
        } catch (Throwable t) { if (perfPssValue != null) perfPssValue.setText("Não fornecido pelo Fire OS"); }

        Runtime runtime = Runtime.getRuntime();
        long heapUsed = runtime.totalMemory() - runtime.freeMemory();
        if (perfHeapValue != null) perfHeapValue.setText(formatBytes(heapUsed) + " / " + formatBytes(runtime.maxMemory()));

        long wallNow = SystemClock.elapsedRealtime();
        long cpuNow = android.os.Process.getElapsedCpuTime();
        if (cpuPreviousWallMs > 0L && wallNow > cpuPreviousWallMs && cpuNow >= cpuPreviousMs) {
            latestBridgeCpuPercent = 100.0 * (cpuNow - cpuPreviousMs) / (double) (wallNow - cpuPreviousWallMs);
            if (latestBridgeCpuPercent < 0.0) latestBridgeCpuPercent = 0.0;
        }
        cpuPreviousWallMs = wallNow;
        cpuPreviousMs = cpuNow;
        if (perfCpuValue != null) {
            perfCpuValue.setText(latestBridgeCpuPercent < 0.0 ? "Calculando…" :
                    String.format(Locale.US, "%.1f%% de um núcleo", latestBridgeCpuPercent));
        }
        if (benchmarkRunning && latestBridgeCpuPercent >= 0.0) {
            benchmarkCpuPeak = Math.max(benchmarkCpuPeak, latestBridgeCpuPercent);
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
                perfFrameValue.setText(String.format(Locale.US, "%.1f%% acima do prazo • média %.1f ms • pico %.1f ms • %d quadro(s)",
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
        latestBridgeCpuPercent = -1.0;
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
        String result = "20 s • RAM média " + (averageRam >= 0 ? formatBytes(averageRam) : "indisponível")
                + " • faixa " + (benchmarkRamMin != Long.MAX_VALUE ? formatBytes(benchmarkRamMin) + "–" + formatBytes(benchmarkRamMax) : "indisponível")
                + " • variação " + ramDelta
                + " • CPU pico Bridge " + cpuPeak
                + " • quadros lentos " + jank + " • callbacks perdidos " + Math.max(0L, droppedFrameCallbacks - benchmarkDroppedCallbacksAtStart);
        history.edit().putString("last_benchmark", result).apply();
        logEvent("Teste de desempenho de 20 s concluído: " + result);
        if (benchmarkValue != null) benchmarkValue.setText(result + "\nA medição descreve este período; não é uma nota universal do aparelho.");
    }

    private static final class ProcessCandidate {
        final String packageName;
        final String label;
        final String category;
        final boolean autoRestartRisk;
        long pssKb;
        int processCount;

        ProcessCandidate(String packageName, String label, String category, boolean autoRestartRisk, long pssKb) {
            this.packageName = packageName;
            this.label = label;
            this.category = category;
            this.autoRestartRisk = autoRestartRisk;
            this.pssKb = pssKb;
            this.processCount = 1;
        }
    }

    /** Optional Amazon bloat/media packages safe to trim when idle in background. */
    private boolean isSafeOptionalAmazonPackage(String name) {
        return "com.amazon.minitv.android.app".equals(name)
                || "com.amazon.imdb.tv.android.app".equals(name)
                || "com.imdb.livingroom.firetv".equals(name)
                || "com.amazon.bueller.music".equals(name)
                || "com.amazon.bueller.photos".equals(name)
                || "com.amazon.gamehub".equals(name)
                || "com.amazon.spiderpork".equals(name)
                || "com.amazon.shoptv".equals(name)
                || "com.amazon.alexa.shopping".equals(name)
                || "com.amazon.hedwig".equals(name)
                || "com.amazon.tahoe".equals(name)
                || "com.amazon.recess".equals(name);
    }

    /** Critical packages that must NEVER be touched by any cleanup path. */
    private boolean isProtectedCriticalPackage(String name, Set<String> activeHelpers) {
        return RamGuardian.isProtectedCriticalPackage(this, name, activeHelpers);
    }

    private Set<String> collectProtectedHelpers() {
        return RamGuardian.collectProtectedHelpers(this);
    }

    private Set<String> collectRecentlyActivePackages(long windowMs) {
        return RamGuardian.collectRecentUsedPackages(this, windowMs);
    }

    /**
     * Scans eligible background processes off the UI thread.
     * API <= 28 reads real PIDs and PSS; API 29+ discovers safe installed candidates without claiming hidden PSS.
     */
    private void scanBackgroundProcesses() {
        if (processResults == null || processScanStatus == null) return;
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
                List<String> scanPkgs = new ArrayList<>();
                List<Integer> scanPids = new ArrayList<>();
                Map<String, PackageInfo> pkgInfoCache = new HashMap<>();
                for (ActivityManager.RunningAppProcessInfo proc : running) {
                    if (proc == null || proc.pid <= 0 || proc.uid == android.os.Process.myUid()
                            || proc.importance < ActivityManager.RunningAppProcessInfo.IMPORTANCE_BACKGROUND
                            || proc.pkgList == null || proc.pkgList.length == 0) {
                        continue;
                    }
                    String chosen = null;
                    boolean ambiguous = false;
                    for (String pkg : proc.pkgList) {
                        if (chosen != null && !chosen.equals(pkg)) { ambiguous = true; break; }
                        chosen = pkg;
                    }
                    if (chosen == null || ambiguous || protectedRecent.contains(chosen)
                            || isProtectedCriticalPackage(chosen, protectedHelpers)) continue;
                    PackageInfo packageInfo = pkgInfoCache.get(chosen);
                    if (packageInfo == null && !pkgInfoCache.containsKey(chosen)) {
                        try { packageInfo = getPackageManager().getPackageInfo(chosen, 0); }
                        catch (Throwable ignored) { packageInfo = null; }
                        pkgInfoCache.put(chosen, packageInfo);
                    }
                    if (packageInfo == null || packageInfo.applicationInfo == null) continue;
                    boolean isSystem = (packageInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                    boolean isOptionalAmazon = isSafeOptionalAmazonPackage(chosen);
                    if (isSystem && !isOptionalAmazon) continue;
                    if (isOptionalAmazon && packageInfo.sharedUserId != null && !packageInfo.sharedUserId.isEmpty()) continue;
                    scanPkgs.add(chosen);
                    scanPids.add(Integer.valueOf(proc.pid));
                }
                if (!scanPids.isEmpty()) {
                    int[] pidArray = new int[scanPids.size()];
                    for (int i = 0; i < pidArray.length; i++) pidArray[i] = scanPids.get(i).intValue();
                    Debug.MemoryInfo[] infos = null;
                    try { infos = am.getProcessMemoryInfo(pidArray); }
                    catch (Throwable ignored) { }
                    if (infos != null && infos.length == pidArray.length) {
                        for (int i = 0; i < pidArray.length; i++) {
                            Debug.MemoryInfo info = infos[i];
                            if (info == null) continue;
                            long pss = info.getTotalPss();
                            if (pss <= 0L) continue;
                            String chosen = scanPkgs.get(i);
                            PackageInfo packageInfo = pkgInfoCache.get(chosen);
                            if (packageInfo == null || packageInfo.applicationInfo == null) continue;
                            ProcessCandidate existing = null;
                            for (ProcessCandidate item : found) {
                                if (item.packageName.equals(chosen)) { existing = item; break; }
                            }
                            if (existing != null) {
                                existing.pssKb += pss;
                                existing.processCount++;
                                continue;
                            }
                            boolean isOptionalAmazon = isSafeOptionalAmazonPackage(chosen);
                            boolean isAmazonFamily = isOptionalAmazon || chosen.startsWith("com.amazon.") || chosen.startsWith("amazon.");
                            boolean isLastApp = chosen.equals(lastProtectedApp);
                            boolean knownRestart = autoRestartedPackages.contains(chosen) || RamGuardian.isAutoRestarted(chosen);
                            boolean restartProne = isAmazonFamily || isLastApp || knownRestart;
                            String label = String.valueOf(getPackageManager().getApplicationLabel(packageInfo.applicationInfo));
                            String category = isAmazonFamily
                                    ? "App Amazon (pode reiniciar)"
                                    : (isLastApp
                                        ? "Último app usado (protegido no lote)"
                                        : (knownRestart
                                            ? "Reiniciado pelo sistema"
                                            : "App em cache (ganho real)"));
                            found.add(new ProcessCandidate(chosen, label, category, restartProne, pss));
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
                Set<String> recentSession = collectRecentlyActivePackages(2L * 60L * 60L * 1000L);
                if (recentSession == null) {
                    postScanError(generation, "Não foi possível consultar a lista de apps recentes. Nenhum processo será disponibilizado para limpeza.");
                    return;
                }
                for (String pkg : recentSession) {
                    if (isProtectedCriticalPackage(pkg, protectedHelpers) || protectedRecent.contains(pkg) || pkg.equals(lastProtectedApp)) continue;
                    if (isSafeOptionalAmazonPackage(pkg) || pkg.startsWith("com.amazon.") || pkg.startsWith("amazon.")
                            || autoRestartedPackages.contains(pkg) || RamGuardian.isAutoRestarted(pkg)) continue;
                    try {
                        PackageInfo packageInfo = getPackageManager().getPackageInfo(pkg, 0);
                        ApplicationInfo appInfo = packageInfo.applicationInfo;
                        if (appInfo == null) continue;
                        if ((appInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
                        if ((appInfo.flags & ApplicationInfo.FLAG_STOPPED) != 0) continue;
                        String label = String.valueOf(getPackageManager().getApplicationLabel(appInfo));
                        found.add(new ProcessCandidate(pkg, label, "App recente em 2º plano (PSS oculto)", false, 0L));
                    } catch (Throwable ignored) { }
                }
                Collections.sort(found, new Comparator<ProcessCandidate>() {
                    @Override public int compare(ProcessCandidate a, ProcessCandidate b) { return a.label.compareToIgnoreCase(b.label); }
                });
                if (found.size() > 15) found.subList(15, found.size()).clear();
                emptyMessage = recentSession.isEmpty()
                        ? "No Fire OS 8+, ative 'Uso de Apps' em Configurações para identificar apenas apps recentes sem varrer pacotes do sistema."
                        : "Nenhum app de usuário recente elegível para limpeza.";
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
                processScanStatus.setText(batchCount + " app(s) de usuário em cache (" + formatBytes(batchPssKb * 1024L)
                        + " PSS) + " + (found.size() - batchCount) + " outro(s) com risco de reinício.");
            } else if (batchCount > 0) {
                processScanStatus.setText(batchCount + " app(s) recente(s) elegível(is) para limpeza segura.");
            } else {
                processScanStatus.setText(found.size() + " app(s) encontrados, mas todos têm risco de reinício pelo Fire OS (só encerramento manual).");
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
        boolean ready = !safeTargets.isEmpty();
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

    private void addProcessCandidateRow(ProcessCandidate candidate) {
        boolean portrait = isPortrait();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(portrait ? 10 : 12), dp(9), dp(portrait ? 10 : 12), dp(9));
        row.setBackground(panelDrawable(PANEL_ALT, BORDER, 1, 11));
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
        rowLp.bottomMargin = dp(7);
        processResults.addView(row, rowLp);

        ImageView appIcon = new ImageView(this);
        if (processResults.getChildCount() <= 6) {
            try { appIcon.setImageDrawable(getPackageManager().getApplicationIcon(candidate.packageName)); }
            catch (Throwable ignored) { appIcon.setImageDrawable(resolveVectorIcon("ic_pb_ram", android.R.drawable.sym_def_app_icon, MUTED)); }
        } else {
            appIcon.setImageDrawable(resolveVectorIcon("ic_pb_ram", android.R.drawable.sym_def_app_icon, MUTED));
        }
        appIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int iconSize = dp(portrait ? 34 : 40);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(iconSize, iconSize);
        iconLp.rightMargin = dp(portrait ? 10 : 12);
        row.addView(appIcon, iconLp);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        TextView name = text(candidate.label, portrait ? 13 : 14, TEXT, true);
        name.setMaxLines(2);
        String detailText = candidate.pssKb > 0L
                ? formatBytes(candidate.pssKb * 1024L) + " PSS • " + candidate.processCount + " processo(s) • " + candidate.category
                : candidate.category;
        TextView detail = text(detailText, 11, MUTED, false);
        info.addView(name);
        info.addView(detail);
        row.addView(info, new LinearLayout.LayoutParams(0, -2, 1));

        Button close = actionButton("Encerrar", true);
        close.setTextSize(11);
        close.setMinHeight(dp(42));
        close.setPadding(dp(portrait ? 8 : 10), dp(4), dp(portrait ? 8 : 10), dp(4));
        close.setOnClickListener(v -> confirmEndBackgroundPackage(candidate));
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(dp(portrait ? 96 : 118), dp(44));
        closeLp.leftMargin = dp(8);
        row.addView(close, closeLp);

        Button protect = actionButton("Proteger", false);
        protect.setTextSize(11);
        protect.setMinHeight(dp(42));
        protect.setPadding(dp(portrait ? 8 : 10), dp(4), dp(portrait ? 8 : 10), dp(4));
        protect.setOnClickListener(v -> {
            RamGuardian.setUserProtected(this, candidate.packageName, true);
            logEvent("App protegido da limpeza: " + candidate.label);
            setGlobalNotice(candidate.label + " protegido. Para remover, abra Configurações.");
            scanBackgroundProcesses();
        });
        LinearLayout.LayoutParams protectLp = new LinearLayout.LayoutParams(dp(portrait ? 96 : 118), dp(44));
        protectLp.leftMargin = dp(8);
        row.addView(protect, protectLp);
    }

    /** Re-reads the process list and PSS immediately before any cleanup request on API <= 28. */
    private long measureCurrentBackgroundPss(ActivityManager am, String packageName) {
        return RamGuardian.measureBackgroundPss(am, packageName);
    }

    private void confirmEndBackgroundPackage(ProcessCandidate candidate) {
        if (isProtectedCriticalPackage(candidate.packageName, collectProtectedHelpers())) return;
        String pssText = candidate.pssKb > 0L
                ? "PSS medido: " + formatBytes(candidate.pssKb * 1024L) + ".\n\n"
                : "PSS oculto pelo Android 10+ (Fire OS 8).\n\n";
        new AlertDialog.Builder(this)
                .setTitle("Encerrar " + candidate.label + "?")
                .setMessage(pssText
                        + "O Fire OS receberá uma solicitação segura para encerrar apenas processos em segundo plano deste app. Isso não apaga dados nem afeta apps ativos em primeiro plano.")
                .setNegativeButton("CANCELAR", (dialog, which) -> dialog.dismiss())
                .setPositiveButton("ENCERRAR", (dialog, which) -> endBackgroundPackage(candidate))
                .show();
    }

    private void confirmBatchCleanup() {
        List<ProcessCandidate> safeTargets = safeBatchTargets();
        if (safeTargets.isEmpty()) return;
        long totalKb = 0L;
        for (ProcessCandidate c : safeTargets) totalKb += c.pssKb;
        String summary = totalKb > 0L
                ? safeTargets.size() + " app(s) de usuário em cache somando " + formatBytes(totalKb * 1024L) + " de PSS."
                : safeTargets.size() + " app(s) de usuário recentes elegíveis.";
        new AlertDialog.Builder(this)
                .setTitle("Liberar RAM segura?")
                .setMessage(summary + "\n\nApps do sistema/Amazon com risco de reinício automático foram excluídos do lote para evitar que o Fire OS os recarregue e consuma mais RAM.")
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
        if (!snapshot.isEmpty()) executeSafeCleanup(snapshot, snapshot.size() + " app(s) de usuário");
    }

    private void executeSafeCleanup(final List<ProcessCandidate> targets, final String labelSummary) {
        final int runId = ++cleanupGeneration;
        if (processScanStatus != null) processScanStatus.setText("Revalidando e encerrando processos em segundo plano…");
        if (processCleanupResult != null) processCleanupResult.setText("Aguardando estabilização de RAM (3,5 s)…");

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
            long revalidatedPssKb = 0L;
            for (ProcessCandidate candidate : targets) {
                if (protectedRecent.contains(candidate.packageName)
                        || candidate.packageName.equals(lastProtectedApp)
                        || isProtectedCriticalPackage(candidate.packageName, protectedHelpers)) continue;
                try {
                    PackageInfo packageInfo = getPackageManager().getPackageInfo(candidate.packageName, 0);
                    ApplicationInfo appInfo = packageInfo.applicationInfo;
                    if (appInfo == null) continue;
                    boolean isSystem = (appInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                    boolean isOptionalAmazon = isSafeOptionalAmazonPackage(candidate.packageName);
                    if (isSystem && !isOptionalAmazon) continue;
                    if (isOptionalAmazon && packageInfo.sharedUserId != null && !packageInfo.sharedUserId.isEmpty()) continue;

                    if (Build.VERSION.SDK_INT <= 28) {
                        long currentPss = measureCurrentBackgroundPss(am, candidate.packageName);
                        if (currentPss <= 0L) continue;
                        revalidatedPssKb += currentPss;
                    }
                    am.killBackgroundProcesses(candidate.packageName);
                    requestedPkgs.add(candidate.packageName);
                } catch (Throwable ignored) { }
            }

            final int finalRequested = requestedPkgs.size();
            final long finalPssKb = revalidatedPssKb;
            main.post(() -> {
                if (isFinishing() || runId != cleanupGeneration) return;
                if (finalRequested == 0) {
                    if (processScanStatus != null) processScanStatus.setText("Nenhum processo elegível permaneceu em segundo plano na revalidação.");
                    if (processCleanupResult != null) processCleanupResult.setText("");
                    scanBackgroundProcesses();
                    return;
                }
                logEvent("Limpeza segura solicitada: " + labelSummary + " (" + finalRequested + " pacote(s)"
                        + (finalPssKb > 0L ? ", PSS " + formatBytes(finalPssKb * 1024L) : "") + ")");
                if (processScanStatus != null) processScanStatus.setText("Solicitação enviada (" + finalRequested + " app(s)). Medindo RAM em 3,5 s…");
                main.postDelayed(() -> {
                    if (isFinishing() || runId != cleanupGeneration || !"DESEMPENHO".equals(currentPage)) return;
                    workerExecutor.execute(() -> {
                        int restarted = 0;
                        if (Build.VERSION.SDK_INT <= 28) {
                            for (String pkg : requestedPkgs) {
                                if (measureCurrentBackgroundPss(am, pkg) > 0L) {
                                    restarted++;
                                    autoRestartedPackages.add(pkg);
                                    RamGuardian.rememberAutoRestarted(pkg);
                                }
                            }
                        }
                        ActivityManager.MemoryInfo after = new ActivityManager.MemoryInfo();
                        long afterAvail = -1L;
                        try { am.getMemoryInfo(after); afterAvail = after.availMem; }
                        catch (Throwable ignored) { }
                        final int finalRestarted = restarted;
                        final long finalAfter = afterAvail;
                        main.post(() -> {
                            if (isFinishing() || runId != cleanupGeneration || !"DESEMPENHO".equals(currentPage)) return;
                            lastRamAfterCleanup = finalAfter;
                            if (processCleanupResult != null) {
                                if (lastRamBeforeCleanup >= 0L && lastRamAfterCleanup >= 0L) {
                                    long delta = lastRamAfterCleanup - lastRamBeforeCleanup;
                                    processCleanupResult.setTextColor(delta >= 0L ? OK : WARN);
                                    String restartNote = finalRestarted > 0
                                            ? " • " + finalRestarted + " reiniciado(s) pelo Fire OS (excluídos do próximo lote)"
                                            : "";
                                    String negativeNote = delta < 0L
                                            ? " • O Fire OS realocou cache/processos em segundo plano."
                                            : "";
                                    processCleanupResult.setText("Limpeza de " + finalRequested + " app(s): antes "
                                            + formatBytes(lastRamBeforeCleanup) + " • depois " + formatBytes(lastRamAfterCleanup)
                                            + " • variação: " + signedBytes(delta) + restartNote + negativeNote);
                                } else {
                                    processCleanupResult.setText("Limpeza solicitada para " + finalRequested + " app(s); leitura posterior indisponível.");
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
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) return "Bridge em segundo plano";
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return "Interface ocultada";
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) return "Pressão crítica do sistema";
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) return "Pressão baixa do sistema";
        return "Nível " + level;
    }

    /** Visual RAM utilization progress gauge. */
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

    /** Small in-memory sparkline: last 30 samples, no disk writes or background worker. */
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

    private void showUpdates() {
        syncPendingApkFromDisk();
        LinearLayout current = card();
        current.addView(text("Atualização oficial do Projectivy", 15, TEXT, true));
        addLine(current, "Versão instalada", projectivyVersion());
        updateLatestValue = addLine(current, "Última versão", latestTag == null ? "Ainda não consultada" : latestTag);
        updateFileValue = addLine(current, "Arquivo APK", latestName == null ? "—" : latestName);
        addDivider(current);
        updateStatus = text(latestTag == null ? "Consultando release oficial…" : "Versão oficial identificada: " + latestTag, 13, MUTED, false);
        current.addView(updateStatus);
        addButton(current, "Verificar versão oficial", () -> checkLatest(true), true);
        updateActionButton = addButton(current,
                pendingApk != null && pendingApk.exists() ? "Instalar APK baixado" : "Baixar e instalar Projectivy",
                () -> {
                    if (pendingApk != null && pendingApk.exists()) startInstaller(pendingApk);
                    else if (latestUrl != null) downloadProjectivy();
                    else checkLatest(true);
                }, false);
        TextView note = text("O pacote é conferido antes do instalador do Android.", 12, WARN, false);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(-1, -2);
        np.topMargin = dp(8);
        current.addView(note, np);
        if (latestTag == null) checkLatest(false);
    }

    private void showSettings() {
        LinearLayout permissions = card();
        permissions.addView(text("Permissões e proteção automática", 15, TEXT, true));
        settingsBridgeStateValue = addLine(permissions, "Estado do Bridge", bridgeState());
        settingsAutoCleanupValue = addLine(permissions, "Limpeza automática de RAM", autoCleanupStatus(false));
        settingsUsageStateValue = addLine(permissions, "Uso de Apps", usageAccessSummary());
        addLine(permissions, "Transição HOME", isBlackCoverEnabled() ? "Cobertura escura (oculta tela Amazon)" : "Direta (sem tela preta)");
        addLine(permissions, "Alarme HOME", AlarmTuning.describe(this));
        addDivider(permissions);
        if (Build.VERSION.SDK_INT >= 28) {
            addButton(permissions, "Abrir Acessibilidade", () -> openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS), true);
        }
        addButton(permissions, "Abrir Uso de Apps", () -> openSettings(Settings.ACTION_USAGE_ACCESS_SETTINGS), false);
        addButton(permissions, RamGuardian.isAutoEnabled(this)
                ? "Desativar limpeza automática de RAM"
                : "Ativar limpeza automática de RAM", () -> {
            boolean nextState = !RamGuardian.isAutoEnabled(this);
            RamGuardian.setAutoEnabled(this, nextState);
            logEvent("Limpeza automática de RAM " + (nextState ? "ativado" : "desativado"));
            showPage("CONFIGURAÇÕES");
        }, false);
        addButton(permissions, isBlackCoverEnabled()
                ? "Usar transição direta (sem tela preta)"
                : "Usar cobertura escura ao apertar HOME", () -> {
            boolean nextCover = !isBlackCoverEnabled();
            setBlackCoverEnabled(nextCover);
            logEvent("Transição HOME: " + (nextCover ? "cobertura escura" : "direta sem tela preta"));
            showPage("CONFIGURAÇÕES");
        }, false);
        if (Build.VERSION.SDK_INT == 28) {
            addButton(permissions, "Otimizar alarme HOME (Fire OS 7)", () -> {
                boolean optimized = AlarmTuning.engage(this);
                Guard.refreshAlarmTuning();
                String message = optimized
                        ? "O alarme HOME agora usa min_futurity=0. A abertura pelo Guard não precisa mais aguardar a futurity padrão do Fire OS."
                        : "O Fire OS não concedeu WRITE_SECURE_SETTINGS. Para liberar a otimização, execute uma vez no computador:\n\nadb shell pm grant tv.dumbtv.home android.permission.WRITE_SECURE_SETTINGS\n\nDepois volte ao Bridge. A cobertura escura continua ocultando a Amazon enquanto o alarme aguarda.";
                new AlertDialog.Builder(this)
                        .setTitle(optimized ? "Alarme HOME otimizado" : "Concessão necessária")
                        .setMessage(message)
                        .setPositiveButton("OK", (dialog, which) -> dialog.dismiss())
                        .show();
                logEvent("Otimização do alarme HOME: " + (optimized ? "aplicada" : "aguardando WRITE_SECURE_SETTINGS"));
                showPage("CONFIGURAÇÕES");
            }, false);
        }
        String permissionNote = Build.VERSION.SDK_INT < 28
                ? "No API 25–27, conceda Uso de Apps para iniciar o Keeper e redirecionar HOME."
                : "Habilite Projectivy HOME Guard em Acessibilidade para redirecionar HOME. Uso de Apps é necessário para proteger apps recentes e liberar a análise/limpeza segura. No Fire OS 7, WRITE_SECURE_SETTINGS libera min_futurity=0 para o alarme ser imediato.";
        TextView note = text(permissionNote, 12, MUTED, false);
        LinearLayout.LayoutParams n = new LinearLayout.LayoutParams(-1, -2);
        n.topMargin = dp(8);
        permissions.addView(note, n);

        LinearLayout tuning = card();
        tuning.addView(text("Ajustes da limpeza", 15, TEXT, true));
        addLine(tuning, "Preservar apps usados nos últimos", RamGuardian.getKeepWarmMinutes(this) + " min");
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
        logs.addView(text("Histórico local de ações", 15, TEXT, true));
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
                TextView line = text(event.optString("time") + "  ·  " + event.optString("message"), 12, TEXT, false);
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

    private String projectivyVersion() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(PROJECTIVY, 0);
            return safe(info.versionName) + " (" + info.versionCode + ")";
        } catch (Exception e) { return "Não instalado"; }
    }

    private String mechanismName() {
        if (Build.VERSION.SDK_INT < 28) return "Fire OS 6 • Keeper (API " + Build.VERSION.SDK_INT + ")";
        if (Build.VERSION.SDK_INT == 28) return "Fire OS 7 • Guard";
        if (Build.VERSION.SDK_INT == 30) return "Fire OS 8 • Guard";
        return "API " + Build.VERSION.SDK_INT + " • Guard";
    }

    private String usageAccessSummary() {
        if (RamGuardian.hasUsageAccess(this)) return "Permitido";
        return Build.VERSION.SDK_INT < 28
                ? "Não permitido (necessário para o Keeper e para a limpeza segura)"
                : "Não permitido (necessário para preservar apps recentes e analisar/limpar com segurança)";
    }

    private String autoCleanupStatus(boolean includeDetails) {
        if (!RamGuardian.isAutoEnabled(this)) return "Desativado pelo usuário";
        if (!RamGuardian.hasUsageAccess(this)) return "Ativo · aguardando Uso de Apps para proteger apps recentes";
        return includeDetails
                ? "Ativo · preserva Projectivy, último app, apps recentes e apps protegidos"
                : "Ativo (automático)";
    }

    private boolean isGuardServiceEnabled() {
        if (Build.VERSION.SDK_INT < 28) return false;
        try {
            String enabled = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            int master = Settings.Secure.getInt(getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            return master == 1 && enabled != null
                    && enabled.toLowerCase(Locale.US).contains("tv.dumbtv.home/tv.dumbtv.home.guard");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private String bridgeState() {
        if (Build.VERSION.SDK_INT >= 28) {
            return isGuardServiceEnabled() ? "Guard habilitado" : "Guard não habilitado";
        }
        // Fire OS 6 (API 25-27): o mecanismo é o Keeper, que depende de Usage Access.
        try {
            AppOpsManager ops = (AppOpsManager) getSystemService(APP_OPS_SERVICE);
            int mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED ? "Usage Access permitido" : "Usage Access não permitido";
        } catch (Throwable ignored) { return "Não foi possível consultar Usage Access"; }
    }

    private String homeAccelerationState() {
        return AlarmTuning.describe(this);
    }

    private String homeLatencySummary() {
        if (Build.VERSION.SDK_INT < 28) return "Não disponível no Keeper (API " + Build.VERSION.SDK_INT + ")";
        SharedPreferences perf = getSharedPreferences("home_performance", MODE_PRIVATE);
        long millis = perf.getLong("last_ms", -1L);
        long wall = perf.getLong("last_wall_ms", 0L);
        if (millis < 0L || wall <= 0L) return "Aguardando primeira medição";
        return String.format(Locale.forLanguageTag("pt-BR"), "%.2f s", millis / 1000.0)
                + " • " + DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(wall));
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

    private boolean isBlackCoverEnabled() {
        // v2 usa uma chave nova: instalações antigas passam a ter a cobertura instantânea
        // obrigatória por padrão, em vez de herdarem o antigo "sem tela preta".
        return getSharedPreferences("home_performance", MODE_PRIVATE)
                .getBoolean("instant_cover_v2", true);
    }

    private void setBlackCoverEnabled(boolean enabled) {
        getSharedPreferences("home_performance", MODE_PRIVATE).edit()
                .putBoolean("instant_cover_v2", enabled)
                .apply();
    }

    private void openProjectivy() {
        try {
            Intent intent = getPackageManager().getLaunchIntentForPackage(PROJECTIVY);
            if (intent == null) {
                setGlobalNotice("Projectivy não está instalado. Abra Atualizações para instalar a versão oficial.");
                return;
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
            logEvent("Projectivy aberto pelo gerenciador");
            startActivity(intent);
            overridePendingTransition(0, 0);
        } catch (Exception e) {
            setGlobalNotice("Falha ao abrir Projectivy: " + e.getMessage());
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

    private void checkLatest(boolean showResult) {
        if (latestCheckInProgress) {
            if (showResult) setGlobalNotice("Consulta ao GitHub já em andamento…");
            return;
        }
        latestCheckInProgress = true;
        if (showResult) setGlobalNotice("Consultando a versão oficial no GitHub…");
        new Thread(() -> {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(RELEASE_API).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(20000);
                c.setRequestProperty("Accept", "application/vnd.github+json");
                c.setRequestProperty("User-Agent", "ProjectivyBridge");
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
                    String lower = name.toLowerCase(Locale.US);
                    if (lower.endsWith(".apk") && lower.contains("projectivylauncher")) {
                        foundUrl = asset.getString("browser_download_url");
                        foundName = name;
                        foundDigest = asset.optString("digest", "");
                        break;
                    }
                }
                if (foundUrl == null) throw new Exception("A release não publicou um APK ProjectivyLauncher reconhecível.");
                if (!foundUrl.startsWith("https://github.com/spocky/miproja1/releases/download/")) {
                    throw new Exception("A URL não pertence ao repositório oficial.");
                }
                final String url = foundUrl;
                final String digest = foundDigest;
                final String name = foundName;
                final String tag = json.optString("tag_name", "versão mais recente");
                String installedName = null;
                try { installedName = getPackageManager().getPackageInfo(PROJECTIVY, 0).versionName; }
                catch (Exception ignored) { }
                final String statusText;
                final String normalizedTag = tag.replaceFirst("^[vV]", "").trim();
                if (installedName == null) statusText = "Versão oficial: " + tag + " • Projectivy não está instalado";
                else if (installedName.replaceFirst("^[vV]", "").trim().equalsIgnoreCase(normalizedTag))
                    statusText = "Projectivy já está na versão oficial mais recente (" + installedName + ")";
                else statusText = "Versão oficial: " + tag + " • instalada: " + installedName;
                main.post(() -> {
                    latestCheckInProgress = false;
                    latestUrl = url;
                    latestDigest = digest;
                    latestName = name;
                    latestTag = tag;
                    if ("ATUALIZAÇÕES".equals(currentPage)) {
                        if (updateLatestValue != null) updateLatestValue.setText(tag);
                        if (updateFileValue != null) updateFileValue.setText(name);
                        if (updateStatus != null) updateStatus.setText(statusText);
                    }
                    if (showResult) setGlobalNotice("Versão oficial encontrada: " + tag);
                });
            } catch (Exception e) {
                final String message = e.getMessage();
                main.post(() -> {
                    latestCheckInProgress = false;
                    if (showResult) setGlobalNotice("Não foi possível consultar o GitHub: " + message);
                    if (updateStatus != null) updateStatus.setText("Consulta indisponível. Verifique a internet e tente novamente.");
                });
            } finally { if (c != null) c.disconnect(); }
        }).start();
    }

    private volatile boolean downloadInProgress;

    private void downloadProjectivy() {
        if (latestUrl == null) { checkLatest(true); return; }
        if (downloadInProgress) { setGlobalNotice("Download já em andamento…"); return; }
        downloadInProgress = true;
        setGlobalNotice("Baixando Projectivy " + latestTag + "…");
        new Thread(() -> {
            File partToClean = null;
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(latestUrl).openConnection();
                c.setConnectTimeout(20000);
                c.setReadTimeout(90000);
                c.setInstanceFollowRedirects(true);
                if (c.getResponseCode() != 200) throw new Exception("Download HTTP " + c.getResponseCode());
                File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (dir == null) throw new Exception("Armazenamento privado indisponível.");
                if (!dir.exists() && !dir.mkdirs()) throw new Exception("Não foi possível criar a pasta de download.");
                File part = new File(dir, "Projectivy-latest.apk.part");
                partToClean = part;
                if (part.exists() && !part.delete()) throw new Exception("Não foi possível limpar download parcial anterior.");
                File apk = new File(dir, "Projectivy-latest.apk");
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
                                main.post(() -> { if (!isFinishing()) setGlobalNotice("Baixando Projectivy " + latestTag + "… " + pct + "%"); });
                            }
                        }
                    }
                    out.flush();
                } finally {
                    try { out.close(); } catch (Exception ignored) { }
                    try { in.close(); } catch (Exception ignored) { }
                }
                if (total > 0L && part.length() != total) throw new Exception("Download incompleto (" + part.length() + " de " + total + " bytes).");
                final String expected = latestDigest == null ? "" : latestDigest.trim().toLowerCase(Locale.US);
                if (expected.startsWith("sha256:")) {
                    StringBuilder hex = new StringBuilder();
                    for (byte b : sha.digest()) hex.append(String.format(Locale.US, "%02x", b));
                    if (!expected.substring(7).equals(hex.toString())) {
                        throw new Exception("SHA-256 do arquivo não confere com o publicado no GitHub. Download descartado.");
                    }
                }
                if (part.length() < 500000L) throw new Exception("Arquivo baixado pequeno demais; download inválido.");
                PackageInfo archive = getPackageManager().getPackageArchiveInfo(part.getAbsolutePath(), 0);
                if (archive == null || !PROJECTIVY.equals(archive.packageName)) {
                    throw new Exception("O APK não pertence ao pacote com.spocky.projengmenu.");
                }
                try {
                    PackageInfo installed = getPackageManager().getPackageInfo(PROJECTIVY, 0);
                    if (installed != null && archive.versionCode > 0 && archive.versionCode <= installed.versionCode) {
                        final String v = installed.versionName;
                        part.delete();
                        main.post(() -> { downloadInProgress = false; setGlobalNotice("Projectivy já está atualizado (" + v + "). Nada a instalar."); });
                        return;
                    }
                } catch (PackageManager.NameNotFoundException notInstalled) { /* instalação nova */ }
                if (apk.exists() && !apk.delete()) throw new Exception("Não foi possível substituir o APK anterior.");
                if (!part.renameTo(apk)) throw new Exception("Não foi possível finalizar o download.");
                main.post(() -> {
                    downloadInProgress = false;
                    pendingApk = apk;
                    if (updateActionButton != null) updateActionButton.setText("Instalar APK baixado");
                    logEvent("APK oficial Projectivy baixado e pacote conferido" + (latestDigest != null && latestDigest.startsWith("sha256:") ? " (SHA-256 ok)" : ""));
                    setGlobalNotice("APK conferido: " + archive.versionName + ". Abrindo instalador do Fire OS…");
                    startInstaller(apk);
                });
            } catch (Exception e) {
                final String message = e.getMessage();
                if (partToClean != null) partToClean.delete();
                main.post(() -> { downloadInProgress = false; setGlobalNotice("Falha no download/validação: " + message); });
            } finally { if (c != null) c.disconnect(); }
        }).start();
    }

    private boolean canInstallUnknownSources() {
        if (Build.VERSION.SDK_INT < 26) return true;
        try {
            Method method = PackageManager.class.getMethod("canRequestPackageInstalls");
            return Boolean.TRUE.equals(method.invoke(getPackageManager()));
        } catch (Throwable t) { return false; }
    }

    private void startInstaller(File apk) {
        if (apk == null || !apk.exists()) {
            setGlobalNotice("APK temporário não encontrado. Baixe novamente.");
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !canInstallUnknownSources()) {
            waitingForInstallPermission = true;
            setGlobalNotice("Autorize apps desconhecidos para Projectivy Bridge e retorne.");
            try { startActivity(new Intent("android.settings.MANAGE_UNKNOWN_APP_SOURCES", Uri.parse("package:" + getPackageName()))); }
            catch (Exception e) {
                waitingForInstallPermission = false;
                setGlobalNotice("Abra as permissões de instalação nas configurações do Fire OS.");
            }
            return;
        }
        try {
            Uri uri = Uri.parse("content://" + getPackageName() + ".apkprovider/Projectivy-latest.apk");
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
            logEvent("Instalador do Fire OS aberto para Projectivy");
            setGlobalNotice("Instalador aberto. Confirme a instalação na TV.");
        } catch (Exception e) {
            setGlobalNotice("Não foi possível abrir o instalador: " + e.getMessage());
        }
    }
}
