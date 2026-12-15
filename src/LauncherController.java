package com.firehome.manager;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Android integration for the universal launcher manager.
 * Persists active & fallback launcher targets in HomeLogcatWatcher.LEGACY_PREFS so Guard,
 * Keeper, HomeLogcatWatcher and ManagerActivity stay synchronized without reinstalling.
 */
final class LauncherController {
    private static final String KEY_TARGET_PKG = "target_launcher_pkg";
    private static final String KEY_TARGET_CLS = "target_launcher_cls";
    private static final String KEY_TARGET_LABEL = "target_launcher_label";
    private static final String KEY_FALLBACK_PKG = "fallback_launcher_pkg";
    private static final String KEY_FALLBACK_CLS = "fallback_launcher_cls";
    private static final String KEY_FALLBACK_LABEL = "fallback_launcher_label";
    private static final String KEY_CUSTOM_LAUNCHERS = "custom_launchers_list";

    static final class InstalledInfo {
        final LauncherCatalog.CatalogEntry entry;
        final boolean installed;
        final boolean systemApp;
        final String versionLabel;
        final String resolvedActivity;

        InstalledInfo(
                LauncherCatalog.CatalogEntry entry,
                boolean installed,
                boolean systemApp,
                String versionLabel,
                String resolvedActivity) {
            this.entry = entry;
            this.installed = installed;
            this.systemApp = systemApp;
            this.versionLabel = versionLabel;
            this.resolvedActivity = resolvedActivity;
        }
    }

    private LauncherController() { }

    static SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(HomeLogcatWatcher.LEGACY_PREFS, Context.MODE_PRIVATE);
    }

    static LauncherCatalog.Target getActiveTarget(Context context) {
        if (context == null) return LauncherCatalog.defaultTarget();
        SharedPreferences p = prefs(context);
        String pkg = p.getString(KEY_TARGET_PKG, LauncherCatalog.DEFAULT_PACKAGE);
        String cls = p.getString(KEY_TARGET_CLS, LauncherCatalog.DEFAULT_ACTIVITY);
        String label = p.getString(KEY_TARGET_LABEL, LauncherCatalog.DEFAULT_LABEL);
        if (!LauncherCatalog.isValidLauncherTarget(context.getPackageName(), pkg)) {
            return LauncherCatalog.defaultTarget();
        }
        return new LauncherCatalog.Target(pkg, LauncherCatalog.normalizeActivityClass(pkg, cls), label);
    }

    static void setActiveTarget(Context context, String pkg, String activityClass, String label) {
        if (context == null || !LauncherCatalog.isValidLauncherTarget(context.getPackageName(), pkg)) return;
        String resolvedAct = LauncherCatalog.normalizeActivityClass(pkg, activityClass);
        if (resolvedAct.isEmpty()) resolvedAct = resolveMainActivity(context, pkg);
        String finalLabel = (label == null || label.trim().isEmpty()) ? resolveAppLabel(context, pkg) : label.trim();
        prefs(context).edit()
                .putString(KEY_TARGET_PKG, pkg.trim())
                .putString(KEY_TARGET_CLS, resolvedAct)
                .putString(KEY_TARGET_LABEL, finalLabel)
                .commit();
    }

    static LauncherCatalog.Target getFallbackTarget(Context context) {
        if (context == null) return null;
        SharedPreferences p = prefs(context);
        String pkg = p.getString(KEY_FALLBACK_PKG, "");
        if (pkg == null || pkg.trim().isEmpty()
                || !LauncherCatalog.isValidLauncherTarget(context.getPackageName(), pkg)) {
            return null;
        }
        String cls = p.getString(KEY_FALLBACK_CLS, "");
        String label = p.getString(KEY_FALLBACK_LABEL, pkg);
        return new LauncherCatalog.Target(pkg.trim(), LauncherCatalog.normalizeActivityClass(pkg, cls), label);
    }

    static void setFallbackTarget(Context context, String pkg, String activityClass, String label) {
        if (context == null) return;
        SharedPreferences.Editor ed = prefs(context).edit();
        if (pkg == null || pkg.trim().isEmpty()
                || !LauncherCatalog.isValidLauncherTarget(context.getPackageName(), pkg)) {
            ed.remove(KEY_FALLBACK_PKG).remove(KEY_FALLBACK_CLS).remove(KEY_FALLBACK_LABEL).commit();
            return;
        }
        String resolvedAct = LauncherCatalog.normalizeActivityClass(pkg, activityClass);
        if (resolvedAct.isEmpty()) resolvedAct = resolveMainActivity(context, pkg);
        String finalLabel = (label == null || label.trim().isEmpty()) ? resolveAppLabel(context, pkg) : label.trim();
        ed.putString(KEY_FALLBACK_PKG, pkg.trim())
                .putString(KEY_FALLBACK_CLS, resolvedAct)
                .putString(KEY_FALLBACK_LABEL, finalLabel)
                .commit();
    }

    static void registerCustomLauncher(Context context, String pkg, String activityClass, String label) {
        if (context == null || !LauncherCatalog.isValidLauncherTarget(context.getPackageName(), pkg)) return;
        String normalizedPkg = pkg.trim();
        String resolvedAct = LauncherCatalog.normalizeActivityClass(normalizedPkg, activityClass);
        if (resolvedAct.isEmpty()) resolvedAct = resolveMainActivity(context, normalizedPkg);
        String finalLabel = (label == null || label.trim().isEmpty()) ? resolveAppLabel(context, normalizedPkg) : label.trim();

        List<LauncherCatalog.CatalogEntry> custom = getCustomEntries(context);
        List<LauncherCatalog.CatalogEntry> next = new ArrayList<>();
        for (LauncherCatalog.CatalogEntry item : custom) {
            if (!normalizedPkg.equals(item.packageName)) next.add(item);
        }
        next.add(new LauncherCatalog.CatalogEntry(
                normalizedPkg, resolvedAct, finalLabel, "", "", "Launcher adicionado pelo usuário", true));
        prefs(context).edit()
                .putString(KEY_CUSTOM_LAUNCHERS, LauncherCatalog.serializeCustomEntries(next))
                .commit();
    }

    static void removeCustomLauncher(Context context, String pkg) {
        if (context == null || pkg == null) return;
        List<LauncherCatalog.CatalogEntry> custom = getCustomEntries(context);
        List<LauncherCatalog.CatalogEntry> next = new ArrayList<>();
        for (LauncherCatalog.CatalogEntry item : custom) {
            if (!pkg.equals(item.packageName)) next.add(item);
        }
        prefs(context).edit()
                .putString(KEY_CUSTOM_LAUNCHERS, LauncherCatalog.serializeCustomEntries(next))
                .commit();
    }

    static List<LauncherCatalog.CatalogEntry> getCustomEntries(Context context) {
        if (context == null) return new ArrayList<>();
        return LauncherCatalog.parseCustomEntries(prefs(context).getString(KEY_CUSTOM_LAUNCHERS, ""));
    }

    /** Automatically detects main activity (LEANBACK_LAUNCHER -> LAUNCHER -> HOME) for any package. */
    static String resolveMainActivity(Context context, String pkg) {
        if (context == null || pkg == null || pkg.trim().isEmpty()) return "";
        PackageManager pm = context.getPackageManager();
        if (pm == null) return "";
        try {
            Intent leanback = pm.getLeanbackLaunchIntentForPackage(pkg);
            if (leanback != null && leanback.getComponent() != null) {
                return leanback.getComponent().getClassName();
            }
        } catch (Throwable ignored) { }
        try {
            Intent standard = pm.getLaunchIntentForPackage(pkg);
            if (standard != null && standard.getComponent() != null) {
                return standard.getComponent().getClassName();
            }
        } catch (Throwable ignored) { }
        try {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(pkg);
            ResolveInfo info = pm.resolveActivity(home, 0);
            if (info != null && info.activityInfo != null && info.activityInfo.name != null) {
                return info.activityInfo.name;
            }
        } catch (Throwable ignored) { }
        return "";
    }

    static String resolveAppLabel(Context context, String pkg) {
        if (context == null || pkg == null) return "";
        try {
            PackageManager pm = context.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence label = pm.getApplicationLabel(ai);
            if (label != null && label.length() > 0) return label.toString();
        } catch (Throwable ignored) { }
        LauncherCatalog.CatalogEntry builtin = LauncherCatalog.findBuiltIn(pkg);
        return builtin != null ? builtin.label : pkg;
    }

    /** Discovers installed third-party HOME launchers automatically via PackageManager. */
    static List<LauncherCatalog.CatalogEntry> discoverInstalledHomeLaunchers(Context context) {
        List<LauncherCatalog.CatalogEntry> found = new ArrayList<>();
        if (context == null) return found;
        try {
            PackageManager pm = context.getPackageManager();
            Intent homeIntent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            List<ResolveInfo> resolved = pm.queryIntentActivities(homeIntent, PackageManager.MATCH_DEFAULT_ONLY);
            if (resolved == null || resolved.isEmpty()) {
                resolved = pm.queryIntentActivities(homeIntent, 0);
            }
            if (resolved == null) return found;
            String self = context.getPackageName();
            Map<String, LauncherCatalog.CatalogEntry> byPkg = new LinkedHashMap<>();
            for (ResolveInfo ri : resolved) {
                if (ri == null || ri.activityInfo == null || ri.activityInfo.packageName == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (!LauncherCatalog.isValidLauncherTarget(self, pkg)) continue;
                if ("com.amazon.tv.settings.v2".equals(pkg) || "com.android.settings".equals(pkg)) continue;
                String cls = resolveMainActivity(context, pkg);
                if (cls.isEmpty()) cls = LauncherCatalog.normalizeActivityClass(pkg, ri.activityInfo.name);
                CharSequence lblSeq = ri.loadLabel(pm);
                String label = lblSeq != null && lblSeq.length() > 0 ? lblSeq.toString() : resolveAppLabel(context, pkg);
                byPkg.put(pkg, new LauncherCatalog.CatalogEntry(
                        pkg, cls, label, "", "", "Launcher HOME detectado automaticamente no Fire TV", true));
            }
            found.addAll(byPkg.values());
        } catch (Throwable ignored) { }
        return found;
    }

    static List<InstalledInfo> inspectCatalog(Context context) {
        List<LauncherCatalog.CatalogEntry> merged = LauncherCatalog.mergeCatalog(
                getCustomEntries(context), discoverInstalledHomeLaunchers(context));
        List<InstalledInfo> result = new ArrayList<>(merged.size());
        PackageManager pm = context.getPackageManager();
        for (LauncherCatalog.CatalogEntry entry : merged) {
            boolean installed = false;
            boolean systemApp = false;
            String versionLabel = "Não instalado";
            String resolvedAct = entry.defaultActivity;
            try {
                PackageInfo info = pm.getPackageInfo(entry.packageName, 0);
                if (info != null) {
                    installed = true;
                    systemApp = info.applicationInfo != null
                            && (info.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                    String vName = info.versionName == null ? "—" : info.versionName;
                    versionLabel = vName + " (" + info.versionCode + ")";
                    String detected = resolveMainActivity(context, entry.packageName);
                    if (!detected.isEmpty()) resolvedAct = detected;
                }
            } catch (Throwable ignored) { }
            result.add(new InstalledInfo(entry, installed, systemApp, versionLabel, resolvedAct));
        }
        return result;
    }

    static Set<String> collectInstalledLaunchablePackages(Context context, LauncherCatalog.Target a, LauncherCatalog.Target b) {
        Set<String> available = new HashSet<>();
        if (context == null) return available;
        checkAndAdd(context, a, available);
        checkAndAdd(context, b, available);
        return available;
    }

    private static void checkAndAdd(Context context, LauncherCatalog.Target target, Set<String> out) {
        if (target == null || target.packageName == null || target.packageName.isEmpty()) return;
        Intent intent = buildLaunchIntent(context, target);
        try {
            if (context.getPackageManager().resolveActivity(intent, 0) != null) {
                out.add(target.packageName);
                return;
            }
            // Also retry package-level launch resolution in case custom activity changed on launcher update.
            String freshAct = resolveMainActivity(context, target.packageName);
            if (!freshAct.isEmpty()) out.add(target.packageName);
        } catch (Throwable ignored) { }
    }

    /** Resolves active launcher or promotes configured fallback seamlessly when active fails/uninstalled. */
    static LauncherCatalog.Target resolveActiveOrFallback(Context context) {
        LauncherCatalog.Target primary = getActiveTarget(context);
        LauncherCatalog.Target fallback = getFallbackTarget(context);
        Set<String> available = collectInstalledLaunchablePackages(context, primary, fallback);
        LauncherCatalog.Target chosen = LauncherCatalog.resolveTargetWithFallback(
                primary, fallback, available, context != null ? context.getPackageName() : null);
        if (chosen == null) return null;
        String freshAct = resolveMainActivity(context, chosen.packageName);
        if (!freshAct.isEmpty() && !freshAct.equals(chosen.activityClass)) {
            return new LauncherCatalog.Target(chosen.packageName, freshAct, chosen.label);
        }
        return chosen;
    }

    static Intent buildLaunchIntent(Context context, LauncherCatalog.Target target) {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        String cls = target != null ? LauncherCatalog.normalizeActivityClass(target.packageName, target.activityClass) : "";
        String pkg = target != null ? target.packageName : LauncherCatalog.DEFAULT_PACKAGE;
        if (cls.isEmpty() && context != null) {
            cls = resolveMainActivity(context, pkg);
        }
        if (context != null) {
            try {
                Intent leanback = context.getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
                if (leanback != null) {
                    intent.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
                } else {
                    intent.addCategory(Intent.CATEGORY_LAUNCHER);
                }
            } catch (Throwable ignored) {
                intent.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
            }
        } else {
            intent.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        }
        if (!cls.isEmpty()) {
            intent.setClassName(pkg, cls);
        } else {
            intent.setPackage(pkg);
        }
        return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                | Intent.FLAG_ACTIVITY_NO_ANIMATION);
    }

    /** Checks if any enabled Accessibility Service belongs to the active target or another launcher. */
    static boolean hasCompetingLauncherAccessibility(Context context, String activePkg) {
        if (context == null || activePkg == null || activePkg.isEmpty()) return false;
        try {
            String enabled = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            int master = Settings.Secure.getInt(context.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            if (master != 1 || enabled == null) return false;
            String lower = enabled.toLowerCase(Locale.US);
            return lower.contains(activePkg.toLowerCase(Locale.US))
                    && lower.contains("com.firehome.manager/com.firehome.manager.guard");
        } catch (Throwable ignored) {
            return false;
        }
    }

    static Intent buildUninstallIntent(String pkg) {
        return new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }
}
