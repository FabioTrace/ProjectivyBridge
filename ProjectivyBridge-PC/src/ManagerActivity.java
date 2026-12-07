package tv.dumbtv.home;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.AppOpsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Debug;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.FrameMetrics;
import android.view.Window;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ImageView;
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
import java.text.DateFormat;
import java.util.Date;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Native, remote-friendly Projectivy Bridge manager.
 * Compatible with the package's Android API 25 minimum.
 * Profiling is on-demand and stops when the performance page is not visible.
 * The app never claims access to other apps' PIDs or their individual memory usage.
 */
public final class ManagerActivity extends Activity {
    private static final String PROJECTIVY = "com.spocky.projengmenu";
    private static final String RELEASE_API = "https://api.github.com/repos/spocky/miproja1/releases/latest";
    private static final int BG = 0xFF0B1220;
    private static final int PANEL = 0xFF151F31;
    private static final int PANEL_ALT = 0xFF1B2940;
    private static final int ACCENT = 0xFF45B6E8;
    private static final int TEXT = 0xFFF4F7FB;
    private static final int MUTED = 0xFFAAB8CA;
    private static final int WARN = 0xFFFFC978;

    private LinearLayout pageContent;
    private TextView globalStatus;
    private TextView updateStatus;
    private String latestUrl;
    private String latestTag;
    private String latestName;
    private boolean latestCheckInProgress;
    private File pendingApk;
    private boolean waitingForInstallPermission;
    private String currentPage = "INÍCIO";
    private final Handler main = new Handler(Looper.getMainLooper());
    private SharedPreferences history;
    // Live profiling runs only while the user is viewing Desempenho.
    private boolean performanceMonitorRunning;
    private boolean frameMetricsRegistered;
    private boolean benchmarkRunning;
    private volatile int lastTrimLevelSeen = -1;
    private TextView perfRamValue;
    private TextView perfPressureValue;
    private TextView perfPssValue;
    private TextView perfHeapValue;
    private TextView perfCpuValue;
    private TextView perfThermalValue;
    private TextView perfFrameValue;
    private TextView perfTrimValue;
    private TextView benchmarkValue;
    private MemoryTrendView memoryTrendView;
    private TextView processScanStatus;
    private TextView processCleanupResult;
    private LinearLayout processResults;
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
            if (!performanceMonitorRunning || !"DESEMPENHO".equals(currentPage)) return;
            samplePerformance();
            main.postDelayed(this, benchmarkRunning ? 1000L : 2000L);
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
        logEvent("Gerenciador aberto");
        buildShell();
        showPage("INÍCIO");
    }

    @Override protected void onResume() {
        super.onResume();
        if (waitingForInstallPermission) {
            waitingForInstallPermission = false;
            if (canInstallUnknownSources() && pendingApk != null && pendingApk.exists()) startInstaller(pendingApk);
        }
        if ("DESEMPENHO".equals(currentPage)) startPerformanceMonitor();
    }

    @Override protected void onStop() {
        stopPerformanceMonitor();
        super.onStop();
    }

    @Override protected void onDestroy() {
        stopPerformanceMonitor();
        super.onDestroy();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        // The Bridge keeps no large image/cache pools. Record the system hint and stop
        // optional sampling when its UI is hidden; never run a global task-killer or GC.
        lastTrimLevelSeen = level;
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE && memoryTrendView != null) memoryTrendView.clearSamples();
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) stopPerformanceMonitor();
    }

    private int dp(float value) { return (int) (value * getResources().getDisplayMetrics().density + 0.5f); }

    private GradientDrawable panelDrawable(int color, int strokeColor, int strokeWidth, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        if (strokeWidth > 0) d.setStroke(dp(strokeWidth), strokeColor);
        return d;
    }

    private void buildShell() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(34), dp(24), dp(34), dp(18));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setOrientation(LinearLayout.HORIZONTAL);
        ImageView brandIcon = new ImageView(this);
        try { brandIcon.setImageDrawable(getPackageManager().getApplicationIcon(getPackageName())); }
        catch (Exception ignored) { brandIcon.setImageResource(android.R.drawable.ic_menu_view); }
        brandIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams brandIconLp = new LinearLayout.LayoutParams(dp(46), dp(46));
        brandIconLp.rightMargin = dp(13);
        header.addView(brandIcon, brandIconLp);
        TextView brand = text("PROJECTIVY BRIDGE", 23, TEXT, true);
        header.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
        TextView version = text("GERENCIADOR", 11, ACCENT, true);
        version.setPadding(dp(12), dp(7), dp(12), dp(7));
        version.setBackground(panelDrawable(PANEL_ALT, 0xFF29435D, 1, 18));
        header.addView(version);
        root.addView(header);

        TextView subtitle = text("HOME  •  DIAGNÓSTICO  •  ATUALIZAÇÕES", 12, MUTED, false);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
        subLp.topMargin = dp(5);
        subLp.bottomMargin = dp(16);
        root.addView(subtitle, subLp);

        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        String[] pages = {"INÍCIO", "DESEMPENHO", "ATUALIZAÇÕES", "CONFIGURAÇÕES", "REGISTROS"};
        for (String name : pages) {
            LinearLayout item = navItem(name);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(48), 1);
            lp.setMargins(dp(3), 0, dp(3), dp(12));
            nav.addView(item, lp);
        }
        root.addView(nav);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        pageContent = new LinearLayout(this);
        pageContent.setOrientation(LinearLayout.VERTICAL);
        pageContent.setPadding(0, dp(2), 0, dp(14));
        scroll.addView(pageContent, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        globalStatus = text("", 12, MUTED, false);
        globalStatus.setPadding(dp(2), dp(8), dp(2), 0);
        root.addView(globalStatus);
        setContentView(root);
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

    private Button navButton(String label) { return actionButton(label, true); }

    private int iconForPage(String page) {
        if ("INÍCIO".equals(page)) return android.R.drawable.ic_menu_view;
        if ("DESEMPENHO".equals(page)) return android.R.drawable.ic_menu_manage;
        if ("ATUALIZAÇÕES".equals(page)) return android.R.drawable.ic_popup_sync;
        if ("CONFIGURAÇÕES".equals(page)) return android.R.drawable.ic_menu_preferences;
        return android.R.drawable.ic_menu_recent_history;
    }

    private LinearLayout navItem(String page) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.HORIZONTAL);
        item.setGravity(Gravity.CENTER);
        item.setPadding(dp(6), 0, dp(6), 0);
        item.setFocusable(true);
        item.setClickable(true);
        item.setBackground(panelDrawable(PANEL_ALT, 0xFF2A3A52, 1, 12));
        ImageView icon = new ImageView(this);
        icon.setImageResource(iconForPage(page));
        icon.setColorFilter(ACCENT, PorterDuff.Mode.SRC_IN);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(19), dp(19));
        iconLp.rightMargin = dp(6);
        item.addView(icon, iconLp);
        TextView label = text(page, 10, TEXT, true);
        item.addView(label);
        item.setOnFocusChangeListener((v, focused) -> {
            v.setBackground(panelDrawable(focused ? 0xFF203B54 : PANEL_ALT,
                    focused ? ACCENT : 0xFF2A3A52, focused ? 3 : 1, 12));
            v.setScaleX(focused ? 1.025f : 1f);
            v.setScaleY(focused ? 1.025f : 1f);
            icon.setColorFilter(focused ? 0xFFFFFFFF : ACCENT, PorterDuff.Mode.SRC_IN);
        });
        item.setOnClickListener(v -> showPage(page));
        return item;
    }

    private int iconForAction(String label) {
        String upper = label == null ? "" : label.toUpperCase(Locale.US);
        if (upper.contains("ATUALIZ") || upper.contains("BAIXAR") || upper.contains("INSTALAR")) return android.R.drawable.ic_popup_sync;
        if (upper.contains("TESTE") || upper.contains("ANALISAR") || upper.contains("DESEMPENHO")) return android.R.drawable.ic_menu_manage;
        if (upper.contains("PROJECTIVY")) return android.R.drawable.ic_menu_view;
        if (upper.contains("REGISTRO") || upper.contains("HISTÓRICO")) return android.R.drawable.ic_menu_recent_history;
        if (upper.contains("CONFIG") || upper.contains("ACESSIBILIDADE") || upper.contains("USO DE APPS")) return android.R.drawable.ic_menu_preferences;
        if (upper.contains("ENCERRAR") || upper.contains("LIMPAR")) return android.R.drawable.ic_menu_close_clear_cancel;
        return android.R.drawable.ic_menu_info_details;
    }

    private Button actionButton(String label, boolean compact) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(TEXT);
        b.setTextSize(compact ? 13 : 15);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        try {
            Drawable actionIcon = getResources().getDrawable(iconForAction(label), getTheme());
            actionIcon.setColorFilter(ACCENT, PorterDuff.Mode.SRC_IN);
            b.setCompoundDrawablesWithIntrinsicBounds(actionIcon, null, null, null);
            b.setCompoundDrawablePadding(dp(9));
        } catch (Throwable ignored) { }
        b.setMinHeight(dp(compact ? 42 : 58));
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        b.setFocusable(true);
        b.setFocusableInTouchMode(false);
        b.setBackground(panelDrawable(PANEL_ALT, 0xFF2A3A52, 1, 12));
        b.setOnFocusChangeListener((v, focused) -> {
            v.setBackground(panelDrawable(focused ? 0xFF203B54 : PANEL_ALT,
                    focused ? ACCENT : 0xFF2A3A52, focused ? 3 : 1, 12));
            v.setScaleX(focused ? 1.025f : 1f);
            v.setScaleY(focused ? 1.025f : 1f);
        });
        return b;
    }

    private TextView sectionTitle(String title, String detail) {
        TextView t = text(title, 18, TEXT, true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10);
        lp.bottomMargin = dp(4);
        pageContent.addView(t, lp);
        if (detail != null && !detail.isEmpty()) {
            TextView d = text(detail, 12, MUTED, false);
            LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(-1, -2);
            dp.bottomMargin = dp(10);
            pageContent.addView(d, dp);
        }
        return t;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(20), dp(16), dp(20), dp(16));
        c.setBackground(panelDrawable(PANEL, 0xFF25354D, 1, 16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        pageContent.addView(c, lp);
        return c;
    }

    private void addLine(LinearLayout box, String label, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView l = text(label, 13, MUTED, false);
        row.addView(l, new LinearLayout.LayoutParams(dp(150), -2));
        TextView v = text(value, 13, TEXT, true);
        row.addView(v, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(6);
        box.addView(row, lp);
    }

    private TextView addMetricLine(LinearLayout box, String label, String initialValue) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView l = text(label, 13, MUTED, false);
        row.addView(l, new LinearLayout.LayoutParams(dp(205), -2));
        TextView value = text(initialValue, 13, TEXT, true);
        row.addView(value, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(7);
        box.addView(row, lp);
        return value;
    }

    private Button addButton(LinearLayout box, String label, Runnable action, boolean primary) {
        Button b = actionButton(label, false);
        if (primary) b.setBackground(panelDrawable(0xFF124A6A, ACCENT, 2, 12));
        b.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(58));
        lp.topMargin = dp(7);
        box.addView(b, lp);
        return b;
    }

    private void showPage(String page) {
        if (!"DESEMPENHO".equals(page)) stopPerformanceMonitor();
        currentPage = page;
        pageContent.removeAllViews();
        if ("INÍCIO".equals(page)) showHome();
        else if ("DESEMPENHO".equals(page)) showPerformance();
        else if ("ATUALIZAÇÕES".equals(page)) showUpdates();
        else if ("CONFIGURAÇÕES".equals(page)) showSettings();
        else showHistory();
        globalStatus.setText("Projectivy Bridge  •  " + Build.MODEL + "  •  API " + Build.VERSION.SDK_INT);
    }

    private void showHome() {
        LinearLayout hero = card();
        TextView eyebrow = text("CONTROLE DO BOTÃO HOME", 11, ACCENT, true);
        hero.addView(eyebrow);
        TextView headline = text("Seu Projectivy, no centro da TV.", 25, TEXT, true);
        LinearLayout.LayoutParams h = new LinearLayout.LayoutParams(-1, -2);
        h.topMargin = dp(7);
        hero.addView(headline, h);
        TextView desc = text("Abra o launcher, confira o Bridge ou atualize o Projectivy oficial.", 13, MUTED, false);
        LinearLayout.LayoutParams d = new LinearLayout.LayoutParams(-1, -2);
        d.topMargin = dp(5);
        d.bottomMargin = dp(10);
        hero.addView(desc, d);
        addButton(hero, "ABRIR PROJECTIVY", this::openProjectivy, true);
        addButton(hero, "VERIFICAR / ATUALIZAR PROJECTIVY", () -> showPage("ATUALIZAÇÕES"), false);

        sectionTitle("Estado do aparelho", "Leitura local; nenhuma configuração é alterada nesta tela.");
        LinearLayout device = card();
        addLine(device, "Modelo", safe(Build.MODEL));
        addLine(device, "Codinome", safe(Build.DEVICE));
        addLine(device, "Fire OS / Android", safe(Build.VERSION.RELEASE) + "  •  API " + Build.VERSION.SDK_INT);
        addLine(device, "Build", safe(Build.DISPLAY));
        addLine(device, "Projectivy", projectivyVersion());
        addLine(device, "Mecanismo HOME", mechanismName());
        addLine(device, "Estado do Bridge", bridgeState());
        addLine(device, "Guard → Projectivy (último)", homeLatencySummary());
        addLine(device, "Aceleração HOME", homeAccelerationState());

        sectionTitle("Memória", "Indicadores do sistema e do próprio gerenciador.");
        LinearLayout memory = card();
        addLine(memory, "RAM disponível / total", systemRamSummary());
        addLine(memory, "Heap do Bridge", ownMemorySummary());
        Button performance = actionButton("VER DESEMPENHO", true);
        performance.setOnClickListener(v -> showPage("DESEMPENHO"));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(50));
        lp.topMargin = dp(10);
        memory.addView(performance, lp);
    }

    private void showPerformance() {
        sectionTitle("Desempenho", "Diagnóstico local do Fire TV e do próprio Bridge.");
        LinearLayout live = card();
        live.addView(text("ESTADO DO FIRE TV", 15, ACCENT, true));
        perfRamValue = addMetricLine(live, "RAM disponível / total", "Lendo…");
        perfPressureValue = addMetricLine(live, "Pressão de memória", "Lendo…");
        perfPssValue = addMetricLine(live, "PSS do Bridge", "Lendo…");
        perfHeapValue = addMetricLine(live, "Heap Java do Bridge", "Lendo…");
        perfCpuValue = addMetricLine(live, "CPU do Bridge", "Lendo…");
        perfThermalValue = addMetricLine(live, "Estado térmico", "Lendo…");
        perfTrimValue = addMetricLine(live, "Último aviso de memória", lastTrimSummary());
        TextView trendTitle = text("RAM DISPONÍVEL • HISTÓRICO RECENTE", 11, MUTED, true);
        LinearLayout.LayoutParams trendTitleLp = new LinearLayout.LayoutParams(-1, -2);
        trendTitleLp.topMargin = dp(14);
        live.addView(trendTitle, trendTitleLp);
        memoryTrendView = new MemoryTrendView(this);
        LinearLayout.LayoutParams trendLp = new LinearLayout.LayoutParams(-1, dp(92));
        trendLp.topMargin = dp(5);
        live.addView(memoryTrendView, trendLp);

        LinearLayout render = card();
        render.addView(text("FLUIDEZ E REDIRECIONAMENTO", 15, ACCENT, true));
        perfFrameValue = addMetricLine(render, "Quadros lentos do gerenciador", "Coletando…");
        addLine(render, "HOME → janela Projectivy", homeLatencySummary());
        addLine(render, "Média HOME → Projectivy", homeAverageSummary());
        TextView frameNote = text(
                "PSS mede o processo do Bridge; algumas alocações gráficas protegidas podem não aparecer. A fluidez mede somente esta tela. A latência HOME mede o Guard até o evento de janela do Projectivy, não o tempo físico do botão até o primeiro quadro.",
                11, MUTED, false);
        frameNote.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams frameNoteLp = new LinearLayout.LayoutParams(-1, -2);
        frameNoteLp.topMargin = dp(8);
        render.addView(frameNote, frameNoteLp);

        LinearLayout test = card();
        test.addView(text("TESTE PRÁTICO DE 20 SEGUNDOS", 15, ACCENT, true));
        benchmarkValue = text(history.getString("last_benchmark", "Nenhum teste executado nesta instalação."), 13, TEXT, false);
        benchmarkValue.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams resultLp = new LinearLayout.LayoutParams(-1, -2);
        resultLp.topMargin = dp(8);
        test.addView(benchmarkValue, resultLp);
        addButton(test, "INICIAR TESTE", this::startBenchmark, true);

        LinearLayout processes = card();
        processes.addView(text("APLICATIVOS AMAZON EM SEGUNDO PLANO", 15, ACCENT, true));
        TextView processNote = text(
                "No Fire OS 6/7, o Bridge tenta ler PSS real dos processos opcionais que o sistema expõe. Só aparecem apps conhecidos, instalados como sistema e medidos em segundo plano. Nenhum processo é encerrado automaticamente.",
                12, MUTED, false);
        processNote.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams processNoteLp = new LinearLayout.LayoutParams(-1, -2);
        processNoteLp.topMargin = dp(7);
        processes.addView(processNote, processNoteLp);
        processScanStatus = text("Análise ainda não executada.", 13, TEXT, false);
        processScanStatus.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams processStatusLp = new LinearLayout.LayoutParams(-1, -2);
        processStatusLp.topMargin = dp(8);
        processes.addView(processScanStatus, processStatusLp);
        processCleanupResult = text("", 12, ACCENT, false);
        processCleanupResult.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams cleanupResultLp = new LinearLayout.LayoutParams(-1, -2);
        cleanupResultLp.topMargin = dp(6);
        processes.addView(processCleanupResult, cleanupResultLp);
        Button processScan = addButton(processes, "ANALISAR PROCESSOS AGORA", this::scanBackgroundProcesses, true);
        if (Build.VERSION.SDK_INT > 28) {
            processScan.setEnabled(false);
            processScanStatus.setText("O Fire OS/Android desta versão não fornece PSS de outros aplicativos a apps comuns. A leitura global de RAM continua disponível acima; limpeza por processo fica desativada para não agir às cegas.");
        }
        processResults = new LinearLayout(this);
        processResults.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams processResultsLp = new LinearLayout.LayoutParams(-1, -2);
        processResultsLp.topMargin = dp(8);
        processes.addView(processResults, processResultsLp);

        LinearLayout safety = card();
        safety.addView(text("OTIMIZAÇÃO SEGURA", 16, TEXT, true));
        TextView safetyText = text(
                "O Bridge mede apenas enquanto esta tela está aberta. No Fire OS 6/7, você pode revisar alguns apps Amazon opcionais quando o Fire OS fornece PSS real e decidir individualmente se solicita o encerramento dos processos em segundo plano. Não há limpeza automática, parada forçada, exclusão de cache nem tarefas extras no HOME.",
                13, MUTED, false);
        safetyText.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams safetyLp = new LinearLayout.LayoutParams(-1, -2);
        safetyLp.topMargin = dp(7);
        safety.addView(safetyText, safetyLp);
        TextView safetyLimit = text(
                "Desde Android 10, o sistema oculta de apps comuns o PSS de outros aplicativos. Em firmwares antigos, a lista também pode vir incompleta ou vazia. Sem PID e PSS reais, o Bridge não estima consumo nem oferece encerramento por processo.",
                12, WARN, false);
        safetyLimit.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams safetyLimitLp = new LinearLayout.LayoutParams(-1, -2);
        safetyLimitLp.topMargin = dp(9);
        safety.addView(safetyLimit, safetyLimitLp);
        startPerformanceMonitor();
    }

    /**
     * FrameMetrics.DEADLINE was added in API 31 and is not present in the API-25
     * compile SDK used by this offline builder. On older Fire OS versions, use
     * the display refresh period as the frame budget (e.g. ~16.7 ms at 60 Hz).
     */
    private long frameDeadlineNs(FrameMetrics metrics) {
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                long systemDeadline = metrics.getMetric(13); // FrameMetrics.DEADLINE (API 31)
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

    private void samplePerformance() {
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        if (am != null) {
            try { am.getMemoryInfo(info); }
            catch (Throwable ignored) { info = null; }
        } else info = null;

        if (info != null) {
            if (perfRamValue != null) {
                int availablePercent = info.totalMem > 0L
                        ? (int) Math.round(100.0 * info.availMem / (double) info.totalMem) : -1;
                perfRamValue.setText(formatBytes(info.availMem) + " disponíveis ("
                        + (availablePercent >= 0 ? availablePercent + "%" : "—") + ") / " + formatBytes(info.totalMem));
            }
            String pressure;
            if (info.lowMemory || info.availMem <= info.threshold) pressure = "CRÍTICA • Fire OS sinaliza pouca RAM";
            else if (info.availMem <= info.threshold + (info.threshold / 2L)) pressure = "ATENÇÃO • próxima do limite";
            else pressure = "NORMAL";
            if (perfPressureValue != null) perfPressureValue.setText(pressure + " • limite " + formatBytes(info.threshold));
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
        if (benchmarkRunning && latestBridgeCpuPercent >= 0.0)
            benchmarkCpuPeak = Math.max(benchmarkCpuPeak, latestBridgeCpuPercent);

        if (perfThermalValue != null) perfThermalValue.setText(thermalSummary());
        if (perfTrimValue != null) perfTrimValue.setText(lastTrimSummary());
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
            else if (benchmarkValue != null)
                benchmarkValue.setText("Coletando dados: " + Math.max(0L, (20000L - elapsed + 999L) / 1000L) + " s restantes. Mantenha esta tela aberta.");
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
        // Reset the CPU baseline at the exact start of the test; never include
        // CPU time spent before the user pressed the benchmark button.
        cpuPreviousWallMs = SystemClock.elapsedRealtime();
        cpuPreviousMs = android.os.Process.getElapsedCpuTime();
        latestBridgeCpuPercent = -1.0;
        benchmarkCpuPeak = -1.0;
        benchmarkFramesAtStart = frameCount;
        benchmarkSlowFramesAtStart = slowFrameCount;
        benchmarkDroppedCallbacksAtStart = droppedFrameCallbacks;
        if (benchmarkValue != null) benchmarkValue.setText("Teste em andamento: 20 segundos. Não saia desta tela.");
        main.removeCallbacks(performanceTicker);
        // The first CPU interval is measured after a full second, avoiding a
        // noisy percentage based on only a few milliseconds.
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
        long pssKb;
        int processCount;
        ProcessCandidate(String packageName, String label, long pssKb) {
            this.packageName = packageName;
            this.label = label;
            this.pssKb = pssKb;
            this.processCount = 1;
        }
    }

    /** Strict allowlist: optional Amazon apps only; never launcher, input, system UI, OTA, settings or Projectivy. */
    private boolean isSafeOptionalAmazonPackage(String name) {
        return "com.amazon.minitv.android.app".equals(name)
                || "com.amazon.imdb.tv.android.app".equals(name)
                || "com.imdb.livingroom.firetv".equals(name)
                || "com.amazon.bueller.music".equals(name)
                || "com.amazon.bueller.photos".equals(name)
                || "com.amazon.gamehub".equals(name)
                || "com.amazon.spiderpork".equals(name);
    }

    /**
     * PSS collection is supported only while the Fire OS process API exposes other UIDs.
     * Android Q+ returns zero for foreign UIDs; the UI disables this operation there.
     */
    private void scanBackgroundProcesses() {
        if (Build.VERSION.SDK_INT > 28) {
            if (processScanStatus != null) processScanStatus.setText(
                    "PSS de outros apps ocultado pelo Android 10+. Nenhum encerramento será oferecido nesta versão.");
            if (processResults != null) processResults.removeAllViews();
            return;
        }
        if (processResults == null || processScanStatus == null) return;
        processResults.removeAllViews();
        processScanStatus.setText("Analisando processos expostos pelo Fire OS…");
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        if (am == null) { processScanStatus.setText("ActivityManager indisponível."); return; }
        List<ActivityManager.RunningAppProcessInfo> running;
        try { running = am.getRunningAppProcesses(); }
        catch (Throwable t) { processScanStatus.setText("O Fire OS bloqueou a listagem de processos."); return; }
        if (running == null || running.isEmpty()) {
            processScanStatus.setText("O Fire OS não expôs processos de outros aplicativos nesta leitura.");
            return;
        }
        ArrayList<ProcessCandidate> found = new ArrayList<>();
        for (ActivityManager.RunningAppProcessInfo proc : running) {
            if (proc == null || proc.pid <= 0 || proc.uid == android.os.Process.myUid()
                    || proc.importance < ActivityManager.RunningAppProcessInfo.IMPORTANCE_BACKGROUND
                    || proc.pkgList == null || proc.pkgList.length == 0) continue;
            String chosen = null;
            boolean ambiguous = false;
            for (String pkg : proc.pkgList) {
                if (chosen != null && !chosen.equals(pkg)) { ambiguous = true; break; }
                chosen = pkg;
            }
            if (chosen == null || ambiguous || !isSafeOptionalAmazonPackage(chosen)) continue;
            try {
                PackageInfo packageInfo = getPackageManager().getPackageInfo(chosen, 0);
                android.content.pm.ApplicationInfo appInfo = packageInfo.applicationInfo;
                if (appInfo == null || (appInfo.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0
                        || (packageInfo.sharedUserId != null && !packageInfo.sharedUserId.isEmpty())) continue;
                Debug.MemoryInfo[] infos = am.getProcessMemoryInfo(new int[] { proc.pid });
                if (infos == null || infos.length == 0 || infos[0] == null) continue;
                long pss = infos[0].getTotalPss();
                if (pss <= 0L) continue;
                ProcessCandidate existing = null;
                for (ProcessCandidate item : found) if (item.packageName.equals(chosen)) { existing = item; break; }
                String label = String.valueOf(getPackageManager().getApplicationLabel(appInfo));
                if (existing == null) found.add(new ProcessCandidate(chosen, label, pss));
                else { existing.pssKb += pss; existing.processCount++; }
            } catch (Throwable ignored) { }
        }
        if (found.isEmpty()) {
            processScanStatus.setText("Nenhum processo opcional com PSS mensurável foi encontrado em segundo plano. Isso não significa RAM vazia; o Fire OS pode ter ocultado os processos.");
            logEvent("Análise de processos: nenhum candidato opcional mensurável");
            return;
        }
        Collections.sort(found, new Comparator<ProcessCandidate>() {
            @Override public int compare(ProcessCandidate a, ProcessCandidate b) { return Long.compare(b.pssKb, a.pssKb); }
        });
        processScanStatus.setText(found.size() + " aplicativo(s) opcional(is) em segundo plano com PSS mensurável. Toque em Encerrar somente no que reconhecer.");
        for (ProcessCandidate candidate : found) addProcessCandidateRow(candidate);
        logEvent("Análise de processos: " + found.size() + " aplicativo(s) opcional(is) com PSS mensurável");
    }

    private void addProcessCandidateRow(ProcessCandidate candidate) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(8), dp(10), dp(8));
        row.setBackground(panelDrawable(PANEL_ALT, 0xFF2A3A52, 1, 11));
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
        rowLp.bottomMargin = dp(7);
        processResults.addView(row, rowLp);

        ImageView appIcon = new ImageView(this);
        try { appIcon.setImageDrawable(getPackageManager().getApplicationIcon(candidate.packageName)); }
        catch (Throwable ignored) { appIcon.setImageResource(android.R.drawable.sym_def_app_icon); }
        appIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(42), dp(42));
        iconLp.rightMargin = dp(10);
        row.addView(appIcon, iconLp);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        TextView name = text(candidate.label, 14, TEXT, true);
        TextView detail = text(formatBytes(candidate.pssKb * 1024L) + " PSS • " + candidate.processCount
                + " processo(s) em segundo plano", 11, MUTED, false);
        info.addView(name);
        info.addView(detail);
        row.addView(info, new LinearLayout.LayoutParams(0, -2, 1));

        Button close = actionButton("ENCERRAR", true);
        close.setTextSize(11);
        close.setMinHeight(dp(42));
        close.setPadding(dp(8), dp(3), dp(8), dp(3));
        close.setOnClickListener(v -> confirmEndBackgroundPackage(candidate));
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(dp(112), dp(44));
        closeLp.leftMargin = dp(8);
        row.addView(close, closeLp);
    }

    /** Re-reads the process list and PSS immediately before any cleanup request. */
    private long measureCurrentBackgroundPss(ActivityManager am, String packageName) {
        long totalPssKb = 0L;
        List<ActivityManager.RunningAppProcessInfo> current;
        try { current = am.getRunningAppProcesses(); }
        catch (Throwable ignored) { return 0L; }
        if (current == null) return 0L;
        for (ActivityManager.RunningAppProcessInfo proc : current) {
            if (proc == null || proc.pid <= 0 || proc.uid == android.os.Process.myUid()
                    || proc.importance < ActivityManager.RunningAppProcessInfo.IMPORTANCE_BACKGROUND
                    || proc.pkgList == null || proc.pkgList.length != 1
                    || !packageName.equals(proc.pkgList[0])) continue;
            try {
                Debug.MemoryInfo[] infos = am.getProcessMemoryInfo(new int[] { proc.pid });
                if (infos != null && infos.length > 0 && infos[0] != null) {
                    int pss = infos[0].getTotalPss();
                    if (pss > 0) totalPssKb += pss;
                }
            } catch (Throwable ignored) { }
        }
        return totalPssKb;
    }

    private void confirmEndBackgroundPackage(ProcessCandidate candidate) {
        if (Build.VERSION.SDK_INT > 28 || !isSafeOptionalAmazonPackage(candidate.packageName)) return;
        new AlertDialog.Builder(this)
                .setTitle("Encerrar " + candidate.label + "?")
                .setMessage("PSS medido: " + formatBytes(candidate.pssKb * 1024L)
                        + ". Esse valor é da última análise; o Bridge vai confirmar novamente o processo antes da ação.\n\n"
                        + "O Fire OS recebe uma solicitação para encerrar somente processos em segundo plano deste aplicativo. Isso não apaga dados, não desinstala o app e não garante que a RAM aumente. O sistema poderá iniciá-lo novamente.")
                .setNegativeButton("CANCELAR", (dialog, which) -> dialog.dismiss())
                .setPositiveButton("ENCERRAR", (dialog, which) -> endBackgroundPackage(candidate))
                .show();
    }

    private void endBackgroundPackage(ProcessCandidate candidate) {
        if (Build.VERSION.SDK_INT > 28 || !isSafeOptionalAmazonPackage(candidate.packageName)) return;
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        if (am == null) { processScanStatus.setText("ActivityManager indisponível."); return; }
        try {
            PackageInfo packageInfo = getPackageManager().getPackageInfo(candidate.packageName, 0);
            android.content.pm.ApplicationInfo appInfo = packageInfo.applicationInfo;
            if (appInfo == null || (appInfo.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0
                    || (packageInfo.sharedUserId != null && !packageInfo.sharedUserId.isEmpty())) {
                processScanStatus.setText("Ação cancelada: pacote não é um app de sistema independente.");
                return;
            }
            long currentPssKb = measureCurrentBackgroundPss(am, candidate.packageName);
            if (currentPssKb <= 0L) {
                processScanStatus.setText("Ação cancelada: o processo não está mais em segundo plano com PSS mensurável.");
                logEvent("Encerramento cancelado após revalidação: processo ausente ou sem PSS");
                return;
            }
            ActivityManager.MemoryInfo before = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(before);
            lastRamBeforeCleanup = before.availMem;
            am.killBackgroundProcesses(candidate.packageName);
            logEvent("Encerramento solicitado pelo usuário: " + candidate.packageName + " • PSS revalidado "
                    + formatBytes(currentPssKb * 1024L));
            processScanStatus.setText("Solicitação enviada ao Fire OS. Medindo RAM novamente…");
            if (processCleanupResult != null) processCleanupResult.setText("Aguardando leitura posterior da memória…");
            main.postDelayed(() -> {
                ActivityManager.MemoryInfo after = new ActivityManager.MemoryInfo();
                try { am.getMemoryInfo(after); lastRamAfterCleanup = after.availMem; }
                catch (Throwable ignored) { lastRamAfterCleanup = -1L; }
                if (lastRamBeforeCleanup >= 0L && lastRamAfterCleanup >= 0L) {
                    if (processCleanupResult != null) processCleanupResult.setText("RAM disponível antes: " + formatBytes(lastRamBeforeCleanup)
                            + " • depois: " + formatBytes(lastRamAfterCleanup)
                            + " • variação observada: " + signedBytes(lastRamAfterCleanup - lastRamBeforeCleanup)
                            + ". O processo pode ter sido reiniciado pelo Fire OS.");
                } else if (processCleanupResult != null) processCleanupResult.setText("Encerramento solicitado; leitura posterior de RAM indisponível.");
                scanBackgroundProcesses();
            }, 2500L);
        } catch (Throwable t) {
            processScanStatus.setText("O Fire OS recusou o encerramento deste aplicativo.");
            logEvent("Fire OS recusou o encerramento de " + candidate.packageName);
        }
    }

    private String thermalSummary() {
        if (Build.VERSION.SDK_INT < 29) return "Não exposto nesta API/firmware";
        try {
            PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
            if (power == null) return "Indisponível";
            // Reflection keeps the source compilable against the local API-25 android.jar.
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

    /** Small in-memory sparkline: last 30 samples, no disk writes or background worker. */
    private final class MemoryTrendView extends View {
        private final ArrayDeque<Long> points = new ArrayDeque<>();
        private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path trendPath = new Path();
        MemoryTrendView(Context context) {
            super(context);
            gridPaint.setColor(0xFF26364B);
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
            float top = dp(8), bottom = getHeight() - dp(8);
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
        sectionTitle("Atualizações", "Fonte: repositório oficial spocky/miproja1 no GitHub.");
        LinearLayout current = card();
        current.addView(text("Projectivy instalado", 16, TEXT, true));
        addLine(current, "Versão", projectivyVersion());
        addLine(current, "Última versão", latestTag == null ? "Ainda não consultada" : latestTag);
        addLine(current, "Arquivo", latestName == null ? "—" : latestName);

        LinearLayout actions = card();
        updateStatus = text(latestTag == null ? "Consultando a versão oficial…" : "Versão oficial identificada: " + latestTag, 13, MUTED, false);
        actions.addView(updateStatus);
        addButton(actions, "VERIFICAR VERSÃO OFICIAL", () -> checkLatest(true), true);
        addButton(actions, pendingApk != null && pendingApk.exists() ? "INSTALAR APK BAIXADO" : "BAIXAR E INSTALAR PROJECTIVY",
                () -> {
                    if (pendingApk != null && pendingApk.exists()) startInstaller(pendingApk);
                    else if (latestUrl != null) downloadProjectivy();
                    else checkLatest(true);
                }, false);
        TextView note = text("O pacote é conferido antes de abrir o instalador. A confirmação final e a validação da assinatura são feitas pelo Android.", 12, WARN, false);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(-1, -2);
        np.topMargin = dp(8);
        actions.addView(note, np);
        if (latestTag == null) checkLatest(false);
    }

    private void showSettings() {
        sectionTitle("Configurações", "Permissões e estado do Bridge neste aparelho.");
        LinearLayout permissions = card();
        permissions.addView(text("Permissões do Bridge", 17, TEXT, true));
        addLine(permissions, "Estado atual", bridgeState());
        addButton(permissions, "ABRIR CONFIGURAÇÕES DE ACESSIBILIDADE", () -> openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS), true);
        addButton(permissions, "ABRIR USO DE APPS", () -> openSettings(Settings.ACTION_USAGE_ACCESS_SETTINGS), false);
        LinearLayout tools = card();
        tools.addView(text("Ações do gerenciador", 17, TEXT, true));
        addButton(tools, "ATUALIZAR DIAGNÓSTICO", () -> showPage("INÍCIO"), false);
        addButton(tools, "VER REGISTROS", () -> showPage("REGISTROS"), false);
        TextView note = text("O Fire OS exige que você habilite o serviço Projectivy HOME Guard manualmente nas configurações de Acessibilidade. Um APK comum não pode alterar permissões seguras nem parâmetros globais protegidos do sistema sem autorização especial.", 12, MUTED, false);
        LinearLayout.LayoutParams n = new LinearLayout.LayoutParams(-1, -2);
        n.topMargin = dp(8);
        tools.addView(note, n);
    }

    private void showHistory() {
        sectionTitle("Registros", "Histórico local das ações executadas neste gerenciador.");
        LinearLayout logs = card();
        String raw = history.getString("events", "[]");
        try {
            JSONArray events = new JSONArray(raw);
            if (events.length() == 0) logs.addView(text("Nenhum registro disponível.", 13, MUTED, false));
            for (int i = events.length() - 1; i >= 0; i--) {
                JSONObject event = events.getJSONObject(i);
                TextView line = text(event.optString("time") + "  •  " + event.optString("message"), 12, TEXT, false);
                line.setPadding(0, dp(6), 0, dp(6));
                logs.addView(line);
            }
        } catch (Exception e) { logs.addView(text("Não foi possível ler o histórico local.", 13, WARN, false)); }
        addButton(logs, "LIMPAR HISTÓRICO", () -> {
            history.edit().putString("events", "[]").apply();
            logEvent("Histórico reiniciado");
            showPage("REGISTROS");
        }, false);
    }

    private String safe(String value) { return value == null || value.trim().isEmpty() ? "—" : value; }

    private String projectivyVersion() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(PROJECTIVY, 0);
            return safe(info.versionName) + " (" + info.versionCode + ")";
        } catch (Exception e) { return "Não instalado"; }
    }

    private String mechanismName() {
        if (Build.VERSION.SDK_INT == 25) return "Fire OS 6 • Keeper";
        if (Build.VERSION.SDK_INT == 28) return "Fire OS 7 • Guard";
        if (Build.VERSION.SDK_INT == 30) return "Fire OS 8 • Guard";
        return "API fora da matriz do pacote";
    }

    private String bridgeState() {
        if (Build.VERSION.SDK_INT >= 28) {
            String enabled = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            int master = Settings.Secure.getInt(getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            boolean active = master == 1 && enabled != null && enabled.toLowerCase().contains("tv.dumbtv.home/tv.dumbtv.home.guard");
            return active ? "Guard habilitado" : "Guard não habilitado";
        }
        if (Build.VERSION.SDK_INT == 25) {
            try {
                AppOpsManager ops = (AppOpsManager) getSystemService(APP_OPS_SERVICE);
                int mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), getPackageName());
                return mode == AppOpsManager.MODE_ALLOWED ? "Usage Access permitido" : "Usage Access não permitido";
            } catch (Throwable ignored) { return "Não foi possível consultar Usage Access"; }
        }
        return "API não suportada por esta versão";
    }


    private String homeAccelerationState() {
        try {
            String raw = Settings.Global.getString(getContentResolver(), "alarm_manager_constants");
            if (raw == null || raw.trim().isEmpty()) return "Não foi possível confirmar";
            for (String part : raw.split(",")) {
                String[] pair = part.trim().split("=", 2);
                if (pair.length == 2 && "min_futurity".equals(pair[0].trim()))
                    return "min_futurity=" + pair[1].trim();
            }
            return "Padrão do sistema (não ajustado)";
        } catch (Throwable ignored) { return "Não exposto pelo Fire OS"; }
    }

    private String homeLatencySummary() {
        if (Build.VERSION.SDK_INT == 25) return "Não disponível no Keeper/API 25";
        SharedPreferences perf = getSharedPreferences("home_performance", MODE_PRIVATE);
        long millis = perf.getLong("last_ms", -1L);
        long wall = perf.getLong("last_wall_ms", 0L);
        if (millis < 0L || wall <= 0L) return "Aguardando primeira medição";
        return String.format(Locale.forLanguageTag("pt-BR"), "%.2f s", millis / 1000.0)
                + " • " + DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(wall));
    }

    private String homeAverageSummary() {
        if (Build.VERSION.SDK_INT == 25) return "Não disponível no Keeper/API 25";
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
        if (n > 0L) return "+" + formatBytes(n);
        if (n < 0L) return "−" + formatBytes(-n);
        return "0 B";
    }

    private String formatBytes(long n) {
        if (n < 1024L) return n + " B";
        double value = n / 1024.0;
        if (value < 1024.0) return String.format(java.util.Locale.US, "%.0f KB", value);
        value /= 1024.0;
        if (value < 1024.0) return String.format(java.util.Locale.US, "%.1f MB", value);
        return String.format(java.util.Locale.US, "%.2f GB", value / 1024.0);
    }

    private void openProjectivy() {
        try {
            Intent intent = getPackageManager().getLaunchIntentForPackage(PROJECTIVY);
            if (intent == null) {
                globalStatus.setText("Projectivy não está instalado. Abra Atualizações para instalar a versão oficial.");
                return;
            }
            logEvent("Projectivy aberto pelo gerenciador");
            startActivity(intent);
        } catch (Exception e) { globalStatus.setText("Falha ao abrir Projectivy: " + e.getMessage()); }
    }

    private void openSettings(String action) {
        try { startActivity(new Intent(action)); }
        catch (Exception e) { globalStatus.setText("Configuração indisponível neste Fire OS."); }
    }

    private void logEvent(String message) {
        try {
            JSONArray events = new JSONArray(history == null ? "[]" : history.getString("events", "[]"));
            JSONObject event = new JSONObject();
            event.put("time", DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(new Date()));
            event.put("message", message);
            JSONArray next = new JSONArray();
            int start = Math.max(0, events.length() - 49);
            for (int i = start; i < events.length(); i++) next.put(events.get(i));
            next.put(event);
            if (history != null) history.edit().putString("events", next.toString()).apply();
        } catch (Exception ignored) { }
    }

    private void checkLatest(boolean showResult) {
        if (latestCheckInProgress) return;
        latestCheckInProgress = true;
        if (globalStatus != null && showResult) globalStatus.setText("Consultando a versão oficial no GitHub…");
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
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.getJSONObject(i);
                    String name = asset.getString("name");
                    String lower = name.toLowerCase(java.util.Locale.US);
                    if (lower.endsWith(".apk") && lower.contains("projectivylauncher")) {
                        foundUrl = asset.getString("browser_download_url");
                        foundName = name;
                        break;
                    }
                }
                if (foundUrl == null) throw new Exception("A release não publicou um APK ProjectivyLauncher reconhecível.");
                if (!foundUrl.startsWith("https://github.com/spocky/miproja1/releases/download/"))
                    throw new Exception("A URL não pertence ao repositório oficial.");
                final String url = foundUrl;
                final String name = foundName;
                final String tag = json.optString("tag_name", "versão mais recente");
                main.post(() -> {
                    latestCheckInProgress = false;
                    latestUrl = url;
                    latestName = name;
                    latestTag = tag;
                    if ("ATUALIZAÇÕES".equals(currentPage)) showPage("ATUALIZAÇÕES");
                    if (globalStatus != null && showResult) globalStatus.setText("Versão oficial encontrada: " + tag);
                });
            } catch (Exception e) {
                final String message = e.getMessage();
                main.post(() -> {
                    latestCheckInProgress = false;
                    if (globalStatus != null && showResult) globalStatus.setText("Não foi possível consultar o GitHub: " + message);
                    if (updateStatus != null) updateStatus.setText("Consulta indisponível. Verifique a internet e tente novamente.");
                });
            } finally { if (c != null) c.disconnect(); }
        }).start();
    }

    private void downloadProjectivy() {
        if (latestUrl == null) { checkLatest(true); return; }
        if (globalStatus != null) globalStatus.setText("Baixando Projectivy " + latestTag + "…");
        new Thread(() -> {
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
                File apk = new File(dir, "Projectivy-latest.apk");
                InputStream in = c.getInputStream();
                FileOutputStream out = new FileOutputStream(part);
                byte[] buffer = new byte[16384];
                int count;
                while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                out.flush();
                out.close();
                in.close();
                if (part.length() < 500000L) throw new Exception("Arquivo baixado pequeno demais; download inválido.");
                PackageInfo archive = getPackageManager().getPackageArchiveInfo(part.getAbsolutePath(), 0);
                if (archive == null || !PROJECTIVY.equals(archive.packageName))
                    throw new Exception("O APK não pertence ao pacote com.spocky.projengmenu.");
                if (apk.exists() && !apk.delete()) throw new Exception("Não foi possível substituir o APK anterior.");
                if (!part.renameTo(apk)) throw new Exception("Não foi possível finalizar o download.");
                main.post(() -> {
                    pendingApk = apk;
                    logEvent("APK oficial Projectivy baixado e pacote conferido");
                    if (globalStatus != null) globalStatus.setText("APK conferido: " + archive.versionName + ". Abrindo instalador do Fire OS…");
                    startInstaller(apk);
                });
            } catch (Exception e) {
                final String message = e.getMessage();
                main.post(() -> { if (globalStatus != null) globalStatus.setText("Falha no download/validação: " + message); });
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
        if (apk == null || !apk.exists()) { globalStatus.setText("APK temporário não encontrado. Baixe novamente."); return; }
        if (Build.VERSION.SDK_INT >= 26 && !canInstallUnknownSources()) {
            waitingForInstallPermission = true;
            globalStatus.setText("Autorize apps desconhecidos para Projectivy Bridge e retorne.");
            try { startActivity(new Intent("android.settings.MANAGE_UNKNOWN_APP_SOURCES", Uri.parse("package:" + getPackageName()))); }
            catch (Exception e) { waitingForInstallPermission = false; globalStatus.setText("Abra as permissões de instalação nas configurações do Fire OS."); }
            return;
        }
        try {
            Uri uri = Uri.parse("content://" + getPackageName() + ".apkprovider/Projectivy-latest.apk");
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
            logEvent("Instalador do Fire OS aberto para Projectivy");
            globalStatus.setText("Instalador aberto. Confirme a instalação na TV.");
        } catch (Exception e) { globalStatus.setText("Não foi possível abrir o instalador: " + e.getMessage()); }
    }
}
