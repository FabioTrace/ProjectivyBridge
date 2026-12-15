package com.firehome.manager;

import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Debug;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.DateFormat;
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
import java.util.concurrent.ThreadFactory;

/**
 * Lightweight, event-driven background RAM guardian shared by Guard (API 28+),
 * Keeper (API 25-27) and ManagerActivity.
 *
 * Strictly protects active & fallback launchers, the 1 last foreground user app, active TV
 * channel sync workers, system/Amazon packages, VPNs, IMEs, Accessibility helpers, and
 * lightweight caches while distinguishing real PID rebounds from system-immune services.
 */
final class RamGuardian {
    static final String PROJECTIVY = "com.spocky.projengmenu";
    private static final String LEGACY_SETTINGS_PREFS = "bridge_settings";
    private static final String HISTORY_PREFS = "manager_history";
    private static final String KEY_AUTO_ENABLED = "auto_ram_guard";
    private static final String KEY_LAST_ACTION = "last_auto_ram_action";
    private static final String KEY_LAST_USER_APP = "last_protected_user_app";
    private static final String KEY_USER_PROTECTED = "user_protected_pkgs";
    private static final String KEY_KEEP_WARM_MIN = "keep_warm_minutes";
    private static final Object PROTECT_LOCK = new Object();

    private static final long HOME_DELAY_MS = 700L;
    private static final long AUTO_COOLDOWN_MS = 30_000L;
    private static final long PACKAGE_REKILL_COOLDOWN_MS = 15L * 60_000L;
    private static final long VERIFY_DELAY_MS = 4000L;
    private static final long MIN_KILLABLE_PSS_KB = RamCleanupPolicy.MIN_KILLABLE_PSS_KB;
    private static final int MAX_BG_KILLS_PER_CYCLE = RamCleanupPolicy.MAX_BG_KILLS_PER_CYCLE;
    private static final int MAX_BG_KILLS_PER_CYCLE_API29 = RamCleanupPolicy.MAX_BG_KILLS_PER_CYCLE_API29;
    private static final long EVALUATE_MIN_INTERVAL_MS = 12_000L;
    private static final long IDLE_LOOKBACK_MS = 6L * 60L * 60_000L;
    private static final int EVENT_ACTIVITY_STOPPED = 23;
    private static final int MAX_TRACKED_PACKAGES = 48;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override public Thread newThread(Runnable r) {
            Thread t = new Thread(() -> {
                try { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); }
                catch (Throwable ignored) { }
                r.run();
            }, "pb-ram-guardian");
            t.setDaemon(true);
            return t;
        }
    });

    private static final Map<String, Long> AUTO_RESTARTED_UNTIL = new HashMap<>();
    private static final Map<String, Integer> AUTO_RESTART_STRIKES = new HashMap<>();
    private static final Map<String, Long> RECENT_KILL_TIMESTAMPS = new HashMap<>();

    private static volatile String currentForegroundPkg;
    private static volatile String lastUserAppPkg;
    private static volatile long lastAutoRunElapsedMs;
    private static volatile long lastEvaluateElapsedMs;
    private static volatile boolean checkScheduled;

    private RamGuardian() { }

    static boolean isAutoEnabled(Context context) {
        if (context == null) return true;
        return context.getApplicationContext()
                .getSharedPreferences(LEGACY_SETTINGS_PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_ENABLED, true);
    }

    static void setAutoEnabled(Context context, boolean enabled) {
        if (context == null) return;
        context.getApplicationContext()
                .getSharedPreferences(LEGACY_SETTINGS_PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AUTO_ENABLED, enabled).apply();
    }

    /** Apps que o usuário escolheu proteger: nunca entram em limpeza automática nem manual. */
    static Set<String> getUserProtected(Context context) {
        Set<String> out = new HashSet<>();
        if (context == null) return out;
        Set<String> stored = context.getApplicationContext()
                .getSharedPreferences(LEGACY_SETTINGS_PREFS, Context.MODE_PRIVATE)
                .getStringSet(KEY_USER_PROTECTED, null);
        if (stored != null) out.addAll(stored);
        return out;
    }

    static void setUserProtected(Context context, String pkg, boolean protect) {
        if (context == null || pkg == null || pkg.isEmpty()) return;
        synchronized (PROTECT_LOCK) {
            Set<String> next = getUserProtected(context);
            if (protect) next.add(pkg); else next.remove(pkg);
            context.getApplicationContext()
                    .getSharedPreferences(LEGACY_SETTINGS_PREFS, Context.MODE_PRIVATE)
                    .edit().putStringSet(KEY_USER_PROTECTED, next).apply();
        }
    }

    /** Por quanto tempo um app usado recentemente fica fora da limpeza automática (3, 10 ou 30 min). */
    static int getKeepWarmMinutes(Context context) {
        if (context == null) return 3;
        int v = context.getApplicationContext()
                .getSharedPreferences(LEGACY_SETTINGS_PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_KEEP_WARM_MIN, 3);
        return (v == 10 || v == 30) ? v : 3;
    }

    static int cycleKeepWarmMinutes(Context context) {
        int next = getKeepWarmMinutes(context) == 3 ? 10 : (getKeepWarmMinutes(context) == 10 ? 30 : 3);
        if (context != null) {
            context.getApplicationContext()
                    .getSharedPreferences(LEGACY_SETTINGS_PREFS, Context.MODE_PRIVATE)
                    .edit().putInt(KEY_KEEP_WARM_MIN, next).apply();
        }
        return next;
    }

    static void rememberAutoRestarted(String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        final long now = SystemClock.elapsedRealtime();
        synchronized (AUTO_RESTARTED_UNTIL) {
            if (AUTO_RESTARTED_UNTIL.size() >= MAX_TRACKED_PACKAGES) {
                AUTO_RESTARTED_UNTIL.values().removeIf(until -> now >= until.longValue());
                if (AUTO_RESTARTED_UNTIL.size() >= MAX_TRACKED_PACKAGES) {
                    AUTO_RESTARTED_UNTIL.clear();
                    AUTO_RESTART_STRIKES.clear();
                }
            }
            Integer prev = AUTO_RESTART_STRIKES.get(pkg);
            int strikes = (prev == null ? 0 : prev.intValue()) + 1;
            AUTO_RESTART_STRIKES.put(pkg, Integer.valueOf(strikes));
            long ttlMs = RamCleanupPolicy.computeAutoRestartCooldownMs(strikes);
            AUTO_RESTARTED_UNTIL.put(pkg, Long.valueOf(now + ttlMs));
        }
    }

    /** True while the package is still inside its adaptive anti-rebound window after respawning. */
    static boolean isAutoRestarted(String pkg) {
        if (pkg == null) return false;
        long now = SystemClock.elapsedRealtime();
        synchronized (AUTO_RESTARTED_UNTIL) {
            Long until = AUTO_RESTARTED_UNTIL.get(pkg);
            if (until == null) return false;
            if (now >= until.longValue()) {
                AUTO_RESTARTED_UNTIL.remove(pkg);
                return false;
            }
            return true;
        }
    }

    static boolean isSafeOptionalAmazonPackage(String name) {
        return RamCleanupPolicy.isSafeOptionalAmazonPackage(name);
    }

    static boolean isTrimmableAmazonApp(String name) {
        return RamCleanupPolicy.isTrimmableAmazonApp(name);
    }

    static boolean isAmazonFamily(String name) {
        return RamCleanupPolicy.isAmazonFamily(name);
    }

    static boolean isAmazonProtected(String name) {
        return RamCleanupPolicy.isAmazonProtected(name);
    }

    static boolean hasLauncherEntry(PackageManager pm, String pkg) {
        if (pm == null || pkg == null) return false;
        try {
            return pm.getLeanbackLaunchIntentForPackage(pkg) != null
                    || pm.getLaunchIntentForPackage(pkg) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean isCleanupEligibleApp(PackageManager pm, PackageInfo info) {
        if (pm == null || info == null || info.applicationInfo == null || info.packageName == null) return false;
        ApplicationInfo ai = info.applicationInfo;
        String pkg = info.packageName;
        if ((ai.flags & (ApplicationInfo.FLAG_STOPPED | ApplicationInfo.FLAG_PERSISTENT)) != 0) return false;
        if (isAmazonProtected(pkg)) return false;
        if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) == 0) return true;
        if (info.sharedUserId != null && !info.sharedUserId.isEmpty()) return false;
        if (isTrimmableAmazonApp(pkg)) return hasLauncherEntry(pm, pkg);
        if (isAmazonFamily(pkg)) return false;
        return hasLauncherEntry(pm, pkg);
    }

    private static boolean isEligibleInstalledApp(Context app, String pkg) {
        try {
            PackageManager pm = app.getPackageManager();
            return isCleanupEligibleApp(pm, pm.getPackageInfo(pkg, 0));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Detects whether a RunningAppProcessInfo currently holds an active job, sync or TvProvider bind. */
    static boolean isActiveWorkerProcess(ActivityManager.RunningAppProcessInfo proc, String pkg) {
        if (proc == null) return false;
        String reasonCls = proc.importanceReasonComponent != null ? proc.importanceReasonComponent.getClassName() : null;
        if (RamCleanupPolicy.isActiveWorkerReason(proc.importanceReasonCode, reasonCls)) {
            return true;
        }
        return proc.importance < RamCleanupPolicy.IMPORTANCE_CACHED && RamCleanupPolicy.isChannelSyncPackage(pkg);
    }

    /** Revalidates worker activity immediately before cleanup; uncertainty fails closed. */
    static boolean hasActiveWorkerPackageNow(ActivityManager am, String pkg) {
        if (am == null || pkg == null) return true;
        // Android 10+ commonly hides other applications' process/reason details from
        // ordinary apps. Protect the known channel-sync packages rather than guessing.
        if (Build.VERSION.SDK_INT > 28) return RamCleanupPolicy.isChannelSyncPackage(pkg);
        try {
            List<ActivityManager.RunningAppProcessInfo> running = am.getRunningAppProcesses();
            if (running == null) return true;
            for (ActivityManager.RunningAppProcessInfo proc : running) {
                if (proc == null || proc.pkgList == null) continue;
                boolean belongsToPackage = false;
                for (String processPkg : proc.pkgList) {
                    if (pkg.equals(processPkg)) { belongsToPackage = true; break; }
                }
                if (belongsToPackage && isActiveWorkerProcess(proc, pkg)) return true;
            }
            return false;
        } catch (Throwable ignored) {
            return true;
        }
    }

    static List<String> collectIdleBackgroundPackages(Context app, long keepWarmMs) {
        if (app == null || !hasUsageAccess(app)) return null;
        try {
            UsageStatsManager usm = (UsageStatsManager) app.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return null;
            long now = System.currentTimeMillis();
            UsageEvents events = usm.queryEvents(now - IDLE_LOOKBACK_MS, now);
            if (events == null) return null;
            final Map<String, Long> lastBackground = new HashMap<>();
            Map<String, Long> lastForeground = new HashMap<>();
            UsageEvents.Event event = new UsageEvents.Event();
            while (events.hasNextEvent()) {
                events.getNextEvent(event);
                String pkg = event.getPackageName();
                if (pkg == null) continue;
                int type = event.getEventType();
                if (type == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                    lastForeground.put(pkg, Long.valueOf(event.getTimeStamp()));
                } else if (type == UsageEvents.Event.MOVE_TO_BACKGROUND || type == EVENT_ACTIVITY_STOPPED) {
                    lastBackground.put(pkg, Long.valueOf(event.getTimeStamp()));
                }
            }
            long cutoff = now - keepWarmMs;
            List<String> out = new ArrayList<>();
            for (Map.Entry<String, Long> e : lastBackground.entrySet()) {
                Long fg = lastForeground.get(e.getKey());
                long bg = e.getValue().longValue();
                if (fg != null && fg.longValue() > bg) continue;
                if (bg >= cutoff) continue;
                out.add(e.getKey());
            }
            Collections.sort(out, new Comparator<String>() {
                @Override public int compare(String a, String b) {
                    return Long.compare(lastBackground.get(a).longValue(), lastBackground.get(b).longValue());
                }
            });
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean isProtectedCriticalPackage(Context context, String name, Set<String> activeHelpers) {
        String selfPkg = context != null ? context.getPackageName() : null;
        return RamCleanupPolicy.isProtectedCriticalName(selfPkg, name, activeHelpers);
    }

    static boolean hasActiveVpnTransport(Context context) {
        if (context == null || Build.VERSION.SDK_INT < 23) return false;
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network[] networks = cm.getAllNetworks();
            if (networks == null) return false;
            for (Network network : networks) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(network);
                if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    private static void addComponentPackages(String rawList, Set<String> out) {
        if (rawList == null || rawList.isEmpty()) return;
        for (String entry : rawList.split(":")) {
            int slash = entry.indexOf('/');
            if (slash > 0) out.add(entry.substring(0, slash));
        }
    }

    static Set<String> collectProtectedHelpers(Context context) {
        Set<String> protectedSet = new HashSet<>();
        if (context == null) return protectedSet;
        // Always protect active and fallback launchers selected by the user.
        LauncherCatalog.Target activeTarget = LauncherController.getActiveTarget(context);
        if (activeTarget != null && activeTarget.packageName != null) protectedSet.add(activeTarget.packageName);
        LauncherCatalog.Target fallbackTarget = LauncherController.getFallbackTarget(context);
        if (fallbackTarget != null && fallbackTarget.packageName != null) protectedSet.add(fallbackTarget.packageName);

        try {
            addComponentPackages(Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), protectedSet);
        } catch (Throwable ignored) { }
        try {
            addComponentPackages(Settings.Secure.getString(context.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD), protectedSet);
        } catch (Throwable ignored) { }
        try {
            addComponentPackages(Settings.Secure.getString(context.getContentResolver(), "enabled_notification_listeners"), protectedSet);
        } catch (Throwable ignored) { }
        try {
            addComponentPackages(Settings.Secure.getString(context.getContentResolver(), "screensaver_components"), protectedSet);
        } catch (Throwable ignored) { }

        boolean activeVpn = hasActiveVpnTransport(context);
        try {
            PackageManager pm = context.getPackageManager();
            if (pm != null) {
                List<ResolveInfo> vpnServices = pm.queryIntentServices(new Intent("android.net.VpnService"), 0);
                if (vpnServices != null) {
                    for (ResolveInfo info : vpnServices) {
                        if (info != null && info.serviceInfo != null && info.serviceInfo.packageName != null) {
                            protectedSet.add(info.serviceInfo.packageName);
                        }
                    }
                }
            }
        } catch (Throwable ignored) { }
        if (activeVpn && lastUserAppPkg != null) {
            // Keep VPN-related helper metadata fresh in logs without adding churn.
            Log.d(ProductIdentity.LOG_TAG, "ramGuardian: VPN transport active; helpers=" + protectedSet.size());
        }
        protectedSet.addAll(getUserProtected(context));
        return protectedSet;
    }

    static void recordForegroundApp(Context context, String pkg) {
        if (context == null || pkg == null || pkg.isEmpty()) return;
        if (pkg.equals(currentForegroundPkg)) return;
        currentForegroundPkg = pkg;
        LauncherCatalog.Target activeTarget = LauncherController.getActiveTarget(context);
        LauncherCatalog.Target fallbackTarget = LauncherController.getFallbackTarget(context);
        if (PROJECTIVY.equals(pkg)
                || (activeTarget != null && pkg.equals(activeTarget.packageName))
                || (fallbackTarget != null && pkg.equals(fallbackTarget.packageName))
                || context.getPackageName().equals(pkg)
                || "com.android.systemui".equals(pkg)
                || "android".equals(pkg)
                || isAmazonProtected(pkg)) {
            return;
        }
        lastUserAppPkg = pkg;
        context.getApplicationContext()
                .getSharedPreferences(LEGACY_SETTINGS_PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_LAST_USER_APP, pkg).apply();
    }

    private static boolean isLastProtectedUserApp(String pkg, String persistedLast) {
        return pkg != null && (pkg.equals(persistedLast) || pkg.equals(lastUserAppPkg));
    }

    static String getLastProtectedUserApp(Context context) {
        String pkg = lastUserAppPkg;
        if (pkg == null && context != null) {
            pkg = context.getApplicationContext()
                    .getSharedPreferences(LEGACY_SETTINGS_PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_LAST_USER_APP, null);
        }
        return pkg;
    }

    static String getLastProtectedUserAppDisplay(Context context) {
        String pkg = getLastProtectedUserApp(context);
        if (pkg == null || pkg.isEmpty() || context == null) return "Nenhum app recente registrado";
        try {
            ApplicationInfo info = context.getPackageManager().getApplicationInfo(pkg, 0);
            String label = String.valueOf(context.getPackageManager().getApplicationLabel(info));
            return label + " (" + pkg + ")";
        } catch (Throwable ignored) {
            return pkg;
        }
    }

    static String getLastAutoActionSummary(Context context) {
        if (context == null) return "Indisponível";
        if (!RamCleanupPolicy.supportsCrossAppBackgroundCleanup(Build.VERSION.SDK_INT)) {
            return "Monitoramento passivo: Android 14+ não permite encerrar processos de outros aplicativos.";
        }
        return context.getApplicationContext()
                .getSharedPreferences(LEGACY_SETTINGS_PREFS, Context.MODE_PRIVATE)
                .getString(KEY_LAST_ACTION, "Aguardando pressão de memória ou retorno à HOME");
    }

    static void scheduleAfterHome(Context context) {
        if (context == null || !RamCleanupPolicy.supportsCrossAppBackgroundCleanup(Build.VERSION.SDK_INT)
                || !isAutoEnabled(context)) return;
        final Context app = context.getApplicationContext();
        long now = SystemClock.elapsedRealtime();
        if (lastAutoRunElapsedMs > 0L && now - lastAutoRunElapsedMs < AUTO_COOLDOWN_MS) return;
        if (checkScheduled) return;
        checkScheduled = true;
        MAIN.postDelayed(() -> {
            checkScheduled = false;
            WORKER.execute(() -> evaluateAndTrim(app, "HOME"));
        }, HOME_DELAY_MS);
    }

    static void onSystemTrimMemory(Context context, int level) {
        if (context == null || !RamCleanupPolicy.supportsCrossAppBackgroundCleanup(Build.VERSION.SDK_INT)
                || !isAutoEnabled(context)) return;
        boolean realPressure = (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                && level < ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
                || level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE;
        if (!realPressure) return;
        final Context app = context.getApplicationContext();
        long now = SystemClock.elapsedRealtime();
        if (lastAutoRunElapsedMs > 0L && now - lastAutoRunElapsedMs < AUTO_COOLDOWN_MS) return;
        if (checkScheduled) return;
        checkScheduled = true;
        MAIN.postDelayed(() -> {
            checkScheduled = false;
            WORKER.execute(() -> evaluateAndTrim(app, "Sistema"));
        }, 300L);
    }

    static boolean hasUsageAccess(Context context) {
        if (context == null) return false;
        try {
            AppOpsManager ops = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
            if (ops == null) return false;
            int mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Captures current background PIDs for a single package for accurate post-kill verification. */
    static Set<Integer> snapshotBackgroundPids(ActivityManager am, String packageName) {
        Set<Integer> out = new HashSet<>();
        if (am == null || packageName == null) return out;
        List<ActivityManager.RunningAppProcessInfo> current;
        try { current = am.getRunningAppProcesses(); }
        catch (Throwable ignored) { return out; }
        if (current == null || current.isEmpty()) return out;
        for (ActivityManager.RunningAppProcessInfo proc : current) {
            if (proc == null || proc.pid <= 0 || proc.uid == Process.myUid()
                    || proc.importance < ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE
                    || proc.pkgList == null || proc.pkgList.length == 0) {
                continue;
            }
            boolean matches = true;
            for (String pkg : proc.pkgList) {
                if (!packageName.equals(pkg)) { matches = false; break; }
            }
            if (matches) out.add(Integer.valueOf(proc.pid));
        }
        return out;
    }

    static long measureBackgroundPss(ActivityManager am, String packageName) {
        if (am == null || packageName == null) return 0L;
        Set<Integer> pidSet = snapshotBackgroundPids(am, packageName);
        if (pidSet.isEmpty()) return 0L;
        int[] exactPids = new int[pidSet.size()];
        int idx = 0;
        for (Integer pid : pidSet) exactPids[idx++] = pid.intValue();
        long totalPssKb = 0L;
        try {
            Debug.MemoryInfo[] infos = am.getProcessMemoryInfo(exactPids);
            if (infos != null) {
                for (Debug.MemoryInfo mi : infos) {
                    if (mi != null) {
                        int pss = mi.getTotalPss();
                        if (pss > 0) totalPssKb += pss;
                    }
                }
            }
        } catch (Throwable ignored) { }
        return totalPssKb;
    }

    private static final class BgTarget {
        final String packageName;
        final long pssKb;
        final long metric;
        final int tier;
        BgTarget(String packageName, long pssKb, long metric, int tier) {
            this.packageName = packageName;
            this.pssKb = pssKb;
            this.metric = metric;
            this.tier = tier;
        }
    }

    /** Midnight-safe recency scan via UsageEvents rather than INTERVAL_DAILY bucket boundaries. */
    static Set<String> collectRecentUsedPackages(Context app, long windowMs) {
        if (!hasUsageAccess(app)) return null;
        try {
            UsageStatsManager usm = (UsageStatsManager) app.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return null;
            long now = System.currentTimeMillis();
            long start = Math.max(0L, now - windowMs);
            UsageEvents events = usm.queryEvents(start, now);
            if (events == null) return null;
            Set<String> recent = new HashSet<>();
            UsageEvents.Event event = new UsageEvents.Event();
            while (events.hasNextEvent()) {
                events.getNextEvent(event);
                String pkg = event.getPackageName();
                if (pkg == null) continue;
                int type = event.getEventType();
                if (type == UsageEvents.Event.MOVE_TO_FOREGROUND
                        || type == UsageEvents.Event.MOVE_TO_BACKGROUND
                        || type == EVENT_ACTIVITY_STOPPED) {
                    recent.add(pkg);
                }
            }
            if (lastUserAppPkg != null) recent.add(lastUserAppPkg);
            return recent;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void evaluateAndTrim(Context app, String triggerSource) {
        if (!RamCleanupPolicy.supportsCrossAppBackgroundCleanup(Build.VERSION.SDK_INT)) {
            app.getSharedPreferences(LEGACY_SETTINGS_PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_LAST_ACTION, "Monitoramento passivo: Android 14+ bloqueia encerramento de processos de outros aplicativos.")
                    .apply();
            return;
        }
        if (!isAutoEnabled(app)) return;
        if (!hasUsageAccess(app)) {
            SharedPreferences prefs = app.getSharedPreferences(LEGACY_SETTINGS_PREFS, Context.MODE_PRIVATE);
            String waiting = "Aguardando permissão de Uso de Apps para preservar apps recentes";
            if (!waiting.equals(prefs.getString(KEY_LAST_ACTION, null))) {
                prefs.edit().putString(KEY_LAST_ACTION, waiting).apply();
            }
            return;
        }
        long nowElapsed = SystemClock.elapsedRealtime();
        if (lastAutoRunElapsedMs > 0L && nowElapsed - lastAutoRunElapsedMs < AUTO_COOLDOWN_MS) return;

        ActivityManager am = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) return;
        ActivityManager.MemoryInfo before = new ActivityManager.MemoryInfo();
        try { am.getMemoryInfo(before); }
        catch (Throwable ignored) { return; }

        long total = before.totalMem;
        long pressureFloor = RamCleanupPolicy.computePressureFloorBytes(total, before.threshold);
        boolean needsTrim = before.lowMemory || before.availMem <= pressureFloor;
        if (!needsTrim) return;
        if (lastEvaluateElapsedMs > 0L && nowElapsed - lastEvaluateElapsedMs < EVALUATE_MIN_INTERVAL_MS) return;
        lastEvaluateElapsedMs = nowElapsed;

        String protectedLastApp = getLastProtectedUserApp(app);
        Set<String> protectedHelpers = collectProtectedHelpers(app);
        List<BgTarget> targets = new ArrayList<>();

        if (Build.VERSION.SDK_INT <= 28) {
            List<ActivityManager.RunningAppProcessInfo> running;
            try { running = am.getRunningAppProcesses(); }
            catch (Throwable ignored) { running = null; }
            if (running == null || running.isEmpty()) return;

            Set<String> recentUsage = collectRecentUsedPackages(app, Math.max(90_000L, getKeepWarmMinutes(app) * 60_000L));
            if (recentUsage == null) return;

            Set<String> blockedActivePkgs = new HashSet<>();
            for (ActivityManager.RunningAppProcessInfo proc : running) {
                if (proc == null || proc.pkgList == null) continue;
                if (proc.uid == Process.myUid() || proc.importance < ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE) {
                    Collections.addAll(blockedActivePkgs, proc.pkgList);
                }
            }

            Map<String, Boolean> eligiblePkgCache = new HashMap<>();
            Map<String, Boolean> activeWorkerByPkg = new HashMap<>();
            List<String> candidatePkgs = new ArrayList<>();
            List<Integer> candidatePids = new ArrayList<>();
            List<Integer> candidateLrus = new ArrayList<>();
            List<Integer> candidateImps = new ArrayList<>();

            for (ActivityManager.RunningAppProcessInfo proc : running) {
                if (proc == null || proc.pid <= 0 || proc.uid == Process.myUid()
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
                if (chosen == null || ambiguous || blockedActivePkgs.contains(chosen)) continue;
                if (isLastProtectedUserApp(chosen, protectedLastApp)
                        || recentUsage.contains(chosen)
                        || isProtectedCriticalPackage(app, chosen, protectedHelpers)
                        || isAmazonProtected(chosen)
                        || isAutoRestarted(chosen)
                        || isInRecentCooldown(chosen, nowElapsed)) {
                    continue;
                }
                boolean workerActive = isActiveWorkerProcess(proc, chosen);
                if (workerActive) {
                    activeWorkerByPkg.put(chosen, Boolean.TRUE);
                    String reasonCls = proc.importanceReasonComponent != null ? proc.importanceReasonComponent.getClassName() : "none";
                    Log.i(ProductIdentity.LOG_TAG, "ramGuardian: worker ativo protegido temporariamente pkg=" + chosen
                            + " imp=" + proc.importance + " reasonCode=" + proc.importanceReasonCode + " cls=" + reasonCls);
                    continue;
                }
                Boolean eligible = eligiblePkgCache.get(chosen);
                if (eligible == null) {
                    eligible = Boolean.valueOf(isEligibleInstalledApp(app, chosen));
                    eligiblePkgCache.put(chosen, eligible);
                }
                if (!eligible.booleanValue()) continue;
                candidatePkgs.add(chosen);
                candidatePids.add(Integer.valueOf(proc.pid));
                candidateLrus.add(Integer.valueOf(proc.lru));
                candidateImps.add(Integer.valueOf(proc.importance));
            }

            if (candidatePids.isEmpty()) return;
            int[] pids = new int[candidatePids.size()];
            for (int i = 0; i < pids.length; i++) pids[i] = candidatePids.get(i).intValue();

            Debug.MemoryInfo[] memInfos;
            try { memInfos = am.getProcessMemoryInfo(pids); }
            catch (Throwable ignored) { memInfos = null; }
            if (memInfos == null || memInfos.length != pids.length) return;

            Map<String, Long> byPkg = new HashMap<>();
            Map<String, Integer> lruByPkg = new HashMap<>();
            Map<String, Integer> impByPkg = new HashMap<>();
            for (int i = 0; i < pids.length; i++) {
                Debug.MemoryInfo mi = memInfos[i];
                if (mi == null) continue;
                int pss = mi.getTotalPss();
                if (pss <= 0) continue;
                String pkg = candidatePkgs.get(i);
                int lru = candidateLrus.get(i).intValue();
                int imp = candidateImps.get(i).intValue();
                Long prev = byPkg.get(pkg);
                byPkg.put(pkg, Long.valueOf((prev == null ? 0L : prev.longValue()) + pss));
                Integer prevLru = lruByPkg.get(pkg);
                lruByPkg.put(pkg, Integer.valueOf(prevLru == null ? lru : Math.min(prevLru.intValue(), lru)));
                Integer prevImp = impByPkg.get(pkg);
                impByPkg.put(pkg, Integer.valueOf(prevImp == null ? imp : Math.min(prevImp.intValue(), imp)));
            }

            long totalPotentialPssKb = 0L;
            for (Map.Entry<String, Long> e : byPkg.entrySet()) {
                String pkg = e.getKey();
                long pssKb = e.getValue().longValue();
                Integer lruVal = lruByPkg.get(pkg);
                int minLru = lruVal == null ? 0 : lruVal.intValue();
                Integer impVal = impByPkg.get(pkg);
                int minImp = impVal == null ? RamCleanupPolicy.IMPORTANCE_SERVICE : impVal.intValue();
                boolean workerFlag = Boolean.TRUE.equals(activeWorkerByPkg.get(pkg));
                if (!RamCleanupPolicy.isEligibleAutoTarget(minImp, isAmazonFamily(pkg), pssKb, minLru, isAutoRestarted(pkg), workerFlag)) {
                    continue;
                }
                totalPotentialPssKb += pssKb;
                targets.add(new BgTarget(pkg, pssKb, minLru, RamCleanupPolicy.classifyTier(minImp)));
            }
            if (!before.lowMemory && totalPotentialPssKb < RamCleanupPolicy.MIN_USEFUL_CYCLE_RECLAIM_KB) {
                return;
            }
            Collections.sort(targets, new Comparator<BgTarget>() {
                @Override public int compare(BgTarget a, BgTarget b) {
                    int byTier = Integer.compare(a.tier, b.tier);
                    if (byTier != 0) return byTier;
                    int byPss = Long.compare(b.pssKb, a.pssKb);
                    if (byPss != 0) return byPss;
                    return Long.compare(b.metric, a.metric);
                }
            });
        } else {
            List<String> idle = collectIdleBackgroundPackages(app, getKeepWarmMinutes(app) * 60_000L);
            if (idle == null || idle.isEmpty()) return;
            for (int i = 0; i < idle.size(); i++) {
                String pkg = idle.get(i);
                if (isLastProtectedUserApp(pkg, protectedLastApp)
                        || isProtectedCriticalPackage(app, pkg, protectedHelpers)
                        || isAmazonProtected(pkg)
                        || isAutoRestarted(pkg)
                        || isInRecentCooldown(pkg, nowElapsed)
                        || !isEligibleInstalledApp(app, pkg)) {
                    continue;
                }
                int tier = isAmazonFamily(pkg) ? RamCleanupPolicy.TIER_BACKGROUND : RamCleanupPolicy.TIER_CACHED;
                targets.add(new BgTarget(pkg, 0L, i, tier));
            }
            Collections.sort(targets, new Comparator<BgTarget>() {
                @Override public int compare(BgTarget a, BgTarget b) {
                    int byTier = Integer.compare(a.tier, b.tier);
                    if (byTier != 0) return byTier;
                    return Long.compare(a.metric, b.metric);
                }
            });
        }

        if (targets.isEmpty()) return;

        lastAutoRunElapsedMs = nowElapsed;
        final List<String> attempted = new ArrayList<>();
        final Map<String, Set<Integer>> pidsBeforeSnapshot = new HashMap<>();
        final Set<String> killThrewSet = new HashSet<>();
        int successfulRequests = 0;
        long targetFreeBytes = RamCleanupPolicy.computeTargetFreeBytes(total, before.threshold);
        long targetGainKb = Math.max(MIN_KILLABLE_PSS_KB, (targetFreeBytes - before.availMem) / 1024L);
        long accumulatedPssKb = 0L;
        int limit = Math.min(Build.VERSION.SDK_INT <= 28 ? MAX_BG_KILLS_PER_CYCLE : MAX_BG_KILLS_PER_CYCLE_API29, targets.size());
        for (int i = 0; i < limit; i++) {
            BgTarget item = targets.get(i);
            String pkg = item.packageName;
            // A job/card sync can begin after the initial process scan. Re-check it at the
            // last responsible moment; if process state cannot be read, skip this package.
            if (hasActiveWorkerPackageNow(am, pkg)) {
                Log.i(ProductIdentity.LOG_TAG, "ramGuardian: limpeza ignorada; worker ativo ou estado indisponível pkg=" + pkg);
                continue;
            }
            if (Build.VERSION.SDK_INT <= 28) {
                Set<Integer> currentPids = snapshotBackgroundPids(am, pkg);
                if (currentPids.isEmpty()) continue;
                pidsBeforeSnapshot.put(pkg, new HashSet<>(currentPids));
            }
            // Narrow the race further: a channel refresh may start while PID state is sampled.
            if (hasActiveWorkerPackageNow(am, pkg)) {
                Log.i(ProductIdentity.LOG_TAG, "ramGuardian: worker iniciou durante revalidação; pacote preservado=" + pkg);
                continue;
            }
            attempted.add(pkg);
            try {
                am.killBackgroundProcesses(pkg);
                successfulRequests++;
                accumulatedPssKb += item.pssKb;
                recordRecentKill(pkg, nowElapsed);
                if (item.pssKb > 0L && accumulatedPssKb >= targetGainKb) break;
            } catch (Throwable failure) {
                killThrewSet.add(pkg);
                Log.w(ProductIdentity.LOG_TAG, "ramGuardian: solicitação de encerramento falhou pkg=" + pkg,
                        failure);
            }
        }
        if (attempted.isEmpty()) return;

        Log.i(ProductIdentity.LOG_TAG, "ramGuardian: trim=" + triggerSource
                + " avail=" + formatBytes(before.availMem)
                + " threshold=" + formatBytes(before.threshold)
                + " floor=" + formatBytes(pressureFloor)
                + " attempted=" + attempted.size() + " sent=" + successfulRequests
                + " failed=" + killThrewSet.size());

        final long availBefore = before.availMem;
        final String protectedSnapshot = protectedLastApp;
        MAIN.postDelayed(() -> WORKER.execute(() ->
                verifyPostTrim(app, am, triggerSource, attempted, pidsBeforeSnapshot, killThrewSet, availBefore, protectedSnapshot)),
                VERIFY_DELAY_MS);
    }

    private static void recordRecentKill(String pkg, long nowElapsed) {
        synchronized (RECENT_KILL_TIMESTAMPS) {
            if (RECENT_KILL_TIMESTAMPS.size() >= MAX_TRACKED_PACKAGES) {
                RECENT_KILL_TIMESTAMPS.values().removeIf(ts -> nowElapsed - ts.longValue() >= PACKAGE_REKILL_COOLDOWN_MS);
                if (RECENT_KILL_TIMESTAMPS.size() >= MAX_TRACKED_PACKAGES) RECENT_KILL_TIMESTAMPS.clear();
            }
            RECENT_KILL_TIMESTAMPS.put(pkg, Long.valueOf(nowElapsed));
        }
    }

    private static boolean isInRecentCooldown(String pkg, long nowElapsed) {
        synchronized (RECENT_KILL_TIMESTAMPS) {
            Long prev = RECENT_KILL_TIMESTAMPS.get(pkg);
            return prev != null && nowElapsed - prev.longValue() < PACKAGE_REKILL_COOLDOWN_MS;
        }
    }

    private static void verifyPostTrim(
            Context app,
            ActivityManager am,
            String triggerSource,
            List<String> attempted,
            Map<String, Set<Integer>> pidsBeforeSnapshot,
            Set<String> killThrewSet,
            long availBefore,
            String protectedLastApp) {
        int confirmed = 0;
        int immune = 0;
        int rebound = 0;
        int failed = killThrewSet.size();
        int unverifiable = 0;
        boolean pidVerified = Build.VERSION.SDK_INT <= 28;
        if (pidVerified) {
            for (String pkg : attempted) {
                Set<Integer> beforePids = pidsBeforeSnapshot.get(pkg);
                Set<Integer> afterPids = snapshotBackgroundPids(am, pkg);
                boolean hadBefore = beforePids != null && !beforePids.isEmpty();
                boolean hasAfter = !afterPids.isEmpty();
                boolean samePid = false;
                if (hadBefore && hasAfter) {
                    for (Integer p : afterPids) {
                        if (beforePids.contains(p)) { samePid = true; break; }
                    }
                }
                int outcome = RamCleanupPolicy.classifyKillOutcome(
                        hadBefore, hasAfter, samePid, killThrewSet.contains(pkg));
                if (outcome == RamCleanupPolicy.KILL_CONFIRMED) {
                    confirmed++;
                } else if (outcome == RamCleanupPolicy.KILL_IMMUNE_SAME_PID) {
                    immune++;
                } else if (outcome == RamCleanupPolicy.KILL_REBOUND_NEW_PID) {
                    rememberAutoRestarted(pkg);
                    rebound++;
                } else if (outcome == RamCleanupPolicy.KILL_REQUEST_FAILED) {
                    // Already counted from killThrewSet.
                } else {
                    unverifiable++;
                }
            }
        }
        ActivityManager.MemoryInfo after = new ActivityManager.MemoryInfo();
        long availAfter = -1L;
        try { am.getMemoryInfo(after); availAfter = after.availMem; }
        catch (Throwable ignored) { }

        String time = DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date());
        String deltaText = (availBefore > 0L && availAfter > 0L) ? signedBytes(availAfter - availBefore) : "sem leitura";
        String sentText = (attempted.size() - killThrewSet.size()) + " solicitação(ões) enviada(s)";
        String countText = pidVerified
                ? confirmed + "/" + attempted.size() + " PID(s) ausente(s) após solicitação"
                + (immune > 0 ? " • " + immune + " PID(s) mantido(s)" : "")
                + (rebound > 0 ? " • " + rebound + " rebote(s) detectado(s)" : "")
                + (failed > 0 ? " • " + failed + " falha(s)" : "")
                + (unverifiable > 0 ? " • " + unverifiable + " não verificável(is)" : "")
                : sentText + " (PID não verificável no API 29+)"
                + (failed > 0 ? " • " + failed + " falha(s)" : "");
        String summary = time + " (" + triggerSource + ") • " + countText + " • RAM " + deltaText;

        app.getSharedPreferences(LEGACY_SETTINGS_PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_LAST_ACTION, summary).apply();
        appendHistory(app, "Limpeza automática: " + summary
                + (protectedLastApp != null ? " • preservado: " + protectedLastApp : ""));
        Log.i(ProductIdentity.LOG_TAG, "ramGuardian: " + summary);
    }

    private static final Object HISTORY_LOCK = new Object();

    static void appendHistory(Context app, String message) {
        if (app == null) return;
        synchronized (HISTORY_LOCK) {
            try {
                SharedPreferences history = app.getApplicationContext().getSharedPreferences(HISTORY_PREFS, Context.MODE_PRIVATE);
                JSONArray events = new JSONArray(history.getString("events", "[]"));
                JSONObject event = new JSONObject();
                event.put("time", DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(new Date()));
                event.put("message", message);
                JSONArray next = new JSONArray();
                int start = Math.max(0, events.length() - 49);
                for (int i = start; i < events.length(); i++) next.put(events.get(i));
                next.put(event);
                history.edit().putString("events", next.toString()).apply();
            } catch (Exception ignored) { }
        }
    }

    static String signedBytes(long n) {
        if (n > 0L) return "+" + formatBytes(n);
        if (n < 0L) return "-" + formatBytes(-n);
        return "0 B";
    }

    static String formatBytes(long n) {
        if (n < 1024L) return n + " B";
        double value = n / 1024.0;
        if (value < 1024.0) return String.format(Locale.US, "%.0f KB", value);
        value /= 1024.0;
        if (value < 1024.0) return String.format(Locale.US, "%.1f MB", value);
        return String.format(Locale.US, "%.2f GB", value / 1024.0);
    }
}
