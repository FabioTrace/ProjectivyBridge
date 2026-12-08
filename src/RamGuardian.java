package tv.dumbtv.home;

import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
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
 * Strictly protects Projectivy Launcher, the 1 last foreground user app, system/Amazon
 * packages (to prevent cold-restart RAM spikes), VPNs, IMEs, Accessibility helpers,
 * and lightweight caches (< 8 MB) while keeping Bridge's own heap/binder overhead minimal.
 */
final class RamGuardian {
    static final String PROJECTIVY = "com.spocky.projengmenu";
    private static final String SETTINGS_PREFS = "bridge_settings";
    private static final String HISTORY_PREFS = "manager_history";
    private static final String KEY_AUTO_ENABLED = "auto_ram_guard";
    private static final String KEY_LAST_ACTION = "last_auto_ram_action";
    private static final String KEY_LAST_USER_APP = "last_protected_user_app";
    private static final String KEY_USER_PROTECTED = "user_protected_pkgs";
    private static final String KEY_KEEP_WARM_MIN = "keep_warm_minutes";
    private static final Object PROTECT_LOCK = new Object();

    private static final long HOME_DELAY_MS = 700L;
    private static final long AUTO_COOLDOWN_MS = 60_000L;
    private static final long PACKAGE_REKILL_COOLDOWN_MS = 10L * 60_000L;
    private static final long VERIFY_DELAY_MS = 4000L;
    private static final long MIN_KILLABLE_PSS_KB = 8L * 1024L;
    private static final long MAX_LIGHT_HOT_CACHE_KB = 20L * 1024L;
    private static final int MAX_BG_KILLS_PER_CYCLE = 4;
    private static final int MAX_TRACKED_PACKAGES = 32;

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

    private static final Set<String> AUTO_RESTARTED = Collections.synchronizedSet(new HashSet<String>());
    private static final Map<String, Long> RECENT_KILL_TIMESTAMPS = new HashMap<>();

    private static volatile String currentForegroundPkg;
    private static volatile String lastUserAppPkg;
    private static volatile long lastAutoRunElapsedMs;
    private static volatile boolean checkScheduled;

    private RamGuardian() { }

    static boolean isAutoEnabled(Context context) {
        if (context == null) return true;
        return context.getApplicationContext()
                .getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_ENABLED, true);
    }

    static void setAutoEnabled(Context context, boolean enabled) {
        if (context == null) return;
        context.getApplicationContext()
                .getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AUTO_ENABLED, enabled).apply();
    }

    /** Apps que o usuário escolheu proteger: nunca entram em limpeza automática nem manual. */
    static Set<String> getUserProtected(Context context) {
        Set<String> out = new HashSet<>();
        if (context == null) return out;
        Set<String> stored = context.getApplicationContext()
                .getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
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
                    .getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
                    .edit().putStringSet(KEY_USER_PROTECTED, next).apply();
        }
    }

    /** Por quanto tempo um app usado recentemente fica fora da limpeza automática (3, 10 ou 30 min). */
    static int getKeepWarmMinutes(Context context) {
        if (context == null) return 3;
        int v = context.getApplicationContext()
                .getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_KEEP_WARM_MIN, 3);
        return (v == 10 || v == 30) ? v : 3;
    }

    static int cycleKeepWarmMinutes(Context context) {
        int next = getKeepWarmMinutes(context) == 3 ? 10 : (getKeepWarmMinutes(context) == 10 ? 30 : 3);
        if (context != null) {
            context.getApplicationContext()
                    .getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
                    .edit().putInt(KEY_KEEP_WARM_MIN, next).apply();
        }
        return next;
    }

    static void rememberAutoRestarted(String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        synchronized (AUTO_RESTARTED) {
            if (AUTO_RESTARTED.size() >= MAX_TRACKED_PACKAGES) AUTO_RESTARTED.clear();
            AUTO_RESTARTED.add(pkg);
        }
    }

    static boolean isAutoRestarted(String pkg) {
        return pkg != null && AUTO_RESTARTED.contains(pkg);
    }

    static boolean isSafeOptionalAmazonPackage(String name) {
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

    static boolean isAmazonFamily(String name) {
        return name != null && (isSafeOptionalAmazonPackage(name)
                || name.startsWith("com.amazon.")
                || name.startsWith("amazon."));
    }

    static boolean isProtectedCriticalPackage(Context context, String name, Set<String> activeHelpers) {
        if (name == null || name.isEmpty()) return true;
        if (context != null && context.getPackageName().equals(name)) return true;
        if (PROJECTIVY.equals(name)) return true;
        if (activeHelpers != null && activeHelpers.contains(name)) return true;
        if ("com.android.systemui".equals(name)
                || "android".equals(name)
                || "com.amazon.tv.launcher".equals(name)
                || "com.amazon.tv.settings.v2".equals(name)
                || "com.amazon.device.software.ota".equals(name)
                || "com.amazon.venezia".equals(name)
                || "com.amazon.tv.ime".equals(name)
                || "com.amazon.bluetoothinternals".equals(name)
                || "com.amazon.whisperlink.core.android".equals(name)) {
            return true;
        }
        String lower = name.toLowerCase(Locale.US);
        return lower.contains("dnsfilter")
                || lower.contains("adguard")
                || lower.contains("wireguard")
                || lower.contains("openvpn")
                || lower.contains("tailscale")
                || lower.contains("inputmethod")
                || lower.contains("keyboard");
    }

    static Set<String> collectProtectedHelpers(Context context) {
        Set<String> protectedSet = new HashSet<>();
        if (context == null) return protectedSet;
        try {
            String acc = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (acc != null) {
                for (String entry : acc.split(":")) {
                    int slash = entry.indexOf('/');
                    if (slash > 0) protectedSet.add(entry.substring(0, slash));
                }
            }
        } catch (Throwable ignored) { }
        try {
            String ime = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
            if (ime != null) {
                int slash = ime.indexOf('/');
                if (slash > 0) protectedSet.add(ime.substring(0, slash));
            }
        } catch (Throwable ignored) { }
        protectedSet.addAll(getUserProtected(context));
        return protectedSet;
    }

    /**
     * Tracks only the 1 last active user app in memory (minimal footprint) so background
     * RAM management never evicts the app the user came from when pressing HOME.
     */
    static void recordForegroundApp(Context context, String pkg) {
        if (context == null || pkg == null || pkg.isEmpty()) return;
        if (pkg.equals(currentForegroundPkg)) return;
        currentForegroundPkg = pkg;
        if (PROJECTIVY.equals(pkg)
                || context.getPackageName().equals(pkg)
                || "com.android.systemui".equals(pkg)
                || "android".equals(pkg)
                || isAmazonFamily(pkg)) {
            return;
        }
        lastUserAppPkg = pkg;
        context.getApplicationContext()
                .getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_LAST_USER_APP, pkg).apply();
    }

    private static boolean isLastProtectedUserApp(String pkg, String persistedLast) {
        return pkg != null && (pkg.equals(persistedLast) || pkg.equals(lastUserAppPkg));
    }

    static String getLastProtectedUserApp(Context context) {
        String pkg = lastUserAppPkg;
        if (pkg == null && context != null) {
            pkg = context.getApplicationContext()
                    .getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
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
        return context.getApplicationContext()
                .getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
                .getString(KEY_LAST_ACTION, "Aguardando pressão de memória ou retorno à HOME");
    }

    /** Schedules an off-UI pressure check shortly after HOME settles on Projectivy. */
    static void scheduleAfterHome(Context context) {
        if (context == null || !isAutoEnabled(context)) return;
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

    /** Reacts to OS memory-pressure callbacks without firing on simple UI_HIDDEN transitions. */
    static void onSystemTrimMemory(Context context, int level) {
        if (context == null || !isAutoEnabled(context)) return;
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

    static long measureBackgroundPss(ActivityManager am, String packageName) {
        if (am == null || packageName == null) return 0L;
        List<ActivityManager.RunningAppProcessInfo> current;
        try { current = am.getRunningAppProcesses(); }
        catch (Throwable ignored) { return 0L; }
        if (current == null || current.isEmpty()) return 0L;
        int[] pids = new int[8];
        int count = 0;
        for (ActivityManager.RunningAppProcessInfo proc : current) {
            if (proc == null || proc.pid <= 0 || proc.uid == Process.myUid()
                    || proc.importance < ActivityManager.RunningAppProcessInfo.IMPORTANCE_BACKGROUND
                    || proc.pkgList == null || proc.pkgList.length == 0) {
                continue;
            }
            boolean matches = true;
            for (String pkg : proc.pkgList) {
                if (!packageName.equals(pkg)) { matches = false; break; }
            }
            if (!matches) continue;
            if (count == pids.length) {
                int[] grown = new int[pids.length * 2];
                System.arraycopy(pids, 0, grown, 0, pids.length);
                pids = grown;
            }
            pids[count++] = proc.pid;
        }
        if (count == 0) return 0L;
        int[] exactPids = new int[count];
        System.arraycopy(pids, 0, exactPids, 0, count);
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
        BgTarget(String packageName, long pssKb, long metric) {
            this.packageName = packageName;
            this.pssKb = pssKb;
            this.metric = metric;
        }
    }

    /** Usado também pela ManagerActivity para o mesmo critério de "recente". */
    static Set<String> collectRecentUsedPackages(Context app, long windowMs) {
        if (!hasUsageAccess(app)) return null;
        try {
            UsageStatsManager usm = (UsageStatsManager) app.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return null;
            long now = System.currentTimeMillis();
            List<UsageStats> stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - windowMs, now);
            // null indica falha de consulta; lista vazia é uma resposta válida sem apps recentes.
            if (stats == null) return null;
            Set<String> recent = new HashSet<>();
            for (UsageStats s : stats) {
                if (s != null && s.getPackageName() != null && s.getLastTimeUsed() >= now - windowMs) {
                    recent.add(s.getPackageName());
                }
            }
            return recent;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void evaluateAndTrim(Context app, String triggerSource) {
        if (!isAutoEnabled(app)) return;
        // Sem Usage Access não é possível provar que os apps recentes estão protegidos.
        // A limpeza continua habilitada, mas aguarda a permissão em vez de arriscar o app do usuário.
        if (!hasUsageAccess(app)) {
            SharedPreferences prefs = app.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE);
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

        long pressureFloor = before.threshold + (before.threshold / 2L);
        boolean needsTrim = before.lowMemory || before.availMem <= pressureFloor;
        if (!needsTrim) return;

        lastAutoRunElapsedMs = nowElapsed;
        String protectedLastApp = getLastProtectedUserApp(app);
        Set<String> protectedHelpers = collectProtectedHelpers(app);
        List<BgTarget> targets = new ArrayList<>();

        if (Build.VERSION.SDK_INT <= 28) {
            List<ActivityManager.RunningAppProcessInfo> running;
            try { running = am.getRunningAppProcesses(); }
            catch (Throwable ignored) { running = null; }
            if (running == null || running.isEmpty()) return;

            Set<String> recentUsage = collectRecentUsedPackages(app, Math.max(90_000L, getKeepWarmMinutes(app) * 60_000L));
            if (recentUsage == null) return; // Falha fechada: sem histórico confiável, não encerrar apps.
            Map<String, Boolean> eligiblePkgCache = new HashMap<>();
            List<String> candidatePkgs = new ArrayList<>();
            List<Integer> candidatePids = new ArrayList<>();
            List<Integer> candidateLrus = new ArrayList<>();

            for (ActivityManager.RunningAppProcessInfo proc : running) {
                if (proc == null || proc.pid <= 0 || proc.uid == Process.myUid()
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
                if (chosen == null || ambiguous) continue;
                if (isLastProtectedUserApp(chosen, protectedLastApp)
                        || recentUsage.contains(chosen)
                        || isProtectedCriticalPackage(app, chosen, protectedHelpers)
                        || isAmazonFamily(chosen)
                        || isAutoRestarted(chosen)
                        || isInRecentCooldown(chosen, nowElapsed)) {
                    continue;
                }
                Boolean eligible = eligiblePkgCache.get(chosen);
                if (eligible == null) {
                    boolean ok = false;
                    try {
                        ApplicationInfo ai = app.getPackageManager().getApplicationInfo(chosen, 0);
                        ok = ai != null && (ai.flags & ApplicationInfo.FLAG_SYSTEM) == 0;
                    } catch (Throwable ignored) { }
                    eligible = Boolean.valueOf(ok);
                    eligiblePkgCache.put(chosen, eligible);
                }
                if (!eligible.booleanValue()) continue;
                candidatePkgs.add(chosen);
                candidatePids.add(Integer.valueOf(proc.pid));
                candidateLrus.add(Integer.valueOf(proc.lru));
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
            for (int i = 0; i < pids.length; i++) {
                Debug.MemoryInfo mi = memInfos[i];
                if (mi == null) continue;
                int pss = mi.getTotalPss();
                if (pss <= 0) continue;
                String pkg = candidatePkgs.get(i);
                int lru = candidateLrus.get(i).intValue();
                Long prev = byPkg.get(pkg);
                byPkg.put(pkg, Long.valueOf((prev == null ? 0L : prev.longValue()) + pss));
                Integer prevLru = lruByPkg.get(pkg);
                int nextLru = prevLru == null ? lru : Math.min(prevLru.intValue(), lru);
                lruByPkg.put(pkg, Integer.valueOf(nextLru));
            }

            for (Map.Entry<String, Long> e : byPkg.entrySet()) {
                long pssKb = e.getValue().longValue();
                Integer lruVal = lruByPkg.get(e.getKey());
                int minLru = lruVal == null ? 0 : lruVal.intValue();
                // Keep lightweight useful caches (< 8 MB) and the kernel's hottest light cache (<= 20 MB).
                if (pssKb < MIN_KILLABLE_PSS_KB) continue;
                if (minLru == 1 && pssKb <= MAX_LIGHT_HOT_CACHE_KB) continue;
                targets.add(new BgTarget(e.getKey(), pssKb, minLru));
            }
            // Prioritize reclaiming the heaviest idle apps first so every MB counts toward headroom.
            Collections.sort(targets, new Comparator<BgTarget>() {
                @Override public int compare(BgTarget a, BgTarget b) {
                    int byPss = Long.compare(b.pssKb, a.pssKb);
                    if (byPss != 0) return byPss;
                    return Long.compare(b.metric, a.metric);
                }
            });
        } else {
            UsageStatsManager usm = (UsageStatsManager) app.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return;
            long wallNow = System.currentTimeMillis();
            List<UsageStats> stats;
            try { stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, wallNow - 2L * 60L * 60_000L, wallNow); }
            catch (Throwable ignored) { stats = null; }
            if (stats == null || stats.isEmpty()) return;

            // Keep recently used apps warm (3/10/30 min, configurable) while reclaiming older idle apps.
            long recentCutoff = wallNow - getKeepWarmMinutes(app) * 60_000L;
            Map<String, Long> staleByPkg = new HashMap<>();
            for (UsageStats s : stats) {
                if (s == null || s.getPackageName() == null) continue;
                String pkg = s.getPackageName();
                long lastUsed = s.getLastTimeUsed();
                if (lastUsed <= 0L) continue;
                Long prev = staleByPkg.get(pkg);
                if (prev == null || lastUsed > prev.longValue()) staleByPkg.put(pkg, Long.valueOf(lastUsed));
            }
            for (Map.Entry<String, Long> e : staleByPkg.entrySet()) {
                String pkg = e.getKey();
                long lastUsed = e.getValue().longValue();
                if (lastUsed >= recentCutoff) continue;
                if (isLastProtectedUserApp(pkg, protectedLastApp)
                        || isProtectedCriticalPackage(app, pkg, protectedHelpers)
                        || isAmazonFamily(pkg)
                        || isAutoRestarted(pkg)
                        || isInRecentCooldown(pkg, nowElapsed)) {
                    continue;
                }
                try {
                    ApplicationInfo ai = app.getPackageManager().getApplicationInfo(pkg, 0);
                    if (ai == null || (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                            || (ai.flags & ApplicationInfo.FLAG_STOPPED) != 0) {
                        continue;
                    }
                    targets.add(new BgTarget(pkg, 0L, lastUsed));
                } catch (Throwable ignored) { }
            }
            Collections.sort(targets, new Comparator<BgTarget>() {
                @Override public int compare(BgTarget a, BgTarget b) {
                    return Long.compare(a.metric, b.metric);
                }
            });
        }

        if (targets.isEmpty()) return;

        final List<String> killed = new ArrayList<>();
        long targetFreeBytes = before.threshold + ((before.threshold * 3L) / 4L);
        long targetGainKb = Math.max(MIN_KILLABLE_PSS_KB, (targetFreeBytes - before.availMem) / 1024L);
        long accumulatedPssKb = 0L;
        int limit = Math.min(Build.VERSION.SDK_INT <= 28 ? MAX_BG_KILLS_PER_CYCLE : 3, targets.size());
        for (int i = 0; i < limit; i++) {
            BgTarget item = targets.get(i);
            String pkg = item.packageName;
            try {
                am.killBackgroundProcesses(pkg);
                killed.add(pkg);
                accumulatedPssKb += item.pssKb;
                recordRecentKill(pkg, nowElapsed);
                if (item.pssKb > 0L && accumulatedPssKb >= targetGainKb) break;
            } catch (Throwable ignored) { }
        }
        if (killed.isEmpty()) return;

        final long availBefore = before.availMem;
        final String protectedSnapshot = protectedLastApp;
        MAIN.postDelayed(() -> WORKER.execute(() ->
                verifyPostTrim(app, am, triggerSource, killed, availBefore, protectedSnapshot)), VERIFY_DELAY_MS);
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
            List<String> killed,
            long availBefore,
            String protectedLastApp) {
        int respawned = 0;
        if (Build.VERSION.SDK_INT <= 28) {
            for (String pkg : killed) {
                if (measureBackgroundPss(am, pkg) > 0L) {
                    rememberAutoRestarted(pkg);
                    respawned++;
                }
            }
        }
        ActivityManager.MemoryInfo after = new ActivityManager.MemoryInfo();
        long availAfter = -1L;
        try { am.getMemoryInfo(after); availAfter = after.availMem; }
        catch (Throwable ignored) { }

        String time = DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date());
        String deltaText = (availBefore > 0L && availAfter > 0L) ? signedBytes(availAfter - availBefore) : "sem leitura";
        String summary = time + " (" + triggerSource + ") • " + killed.size() + " app(s) antigo(s) • RAM " + deltaText
                + (respawned > 0 ? " • " + respawned + " bloqueado(s) p/ próximo ciclo" : "");

        app.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_LAST_ACTION, summary).apply();
        appendHistory(app, "Limpeza automática: " + summary
                + (protectedLastApp != null ? " • preservado: " + protectedLastApp : ""));
        Log.i("ProjectivyBridge", "ramGuardian: " + summary);
    }

    private static final Object HISTORY_LOCK = new Object();

    /** Thread-safe: usado pelo guardião, pelo Guard/Keeper e pela ManagerActivity. */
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
