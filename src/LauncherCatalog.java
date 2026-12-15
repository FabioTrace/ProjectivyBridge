package com.firehome.manager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure Java universal launcher catalog, target resolution, fallback safety,
 * and external APK validation. Contains zero Android framework dependencies.
 */
final class LauncherCatalog {
    static final String DEFAULT_PACKAGE = "com.spocky.projengmenu";
    static final String DEFAULT_ACTIVITY = "com.spocky.projengmenu.ui.home.MainActivity";
    static final String DEFAULT_LABEL = "Projectivy Launcher";

    static final class CatalogEntry {
        final String packageName;
        final String defaultActivity;
        final String label;
        final String githubRepo;
        final String assetKeyword;
        final String description;
        final boolean custom;

        CatalogEntry(
                String packageName,
                String defaultActivity,
                String label,
                String githubRepo,
                String assetKeyword,
                String description,
                boolean custom) {
            this.packageName = packageName;
            this.defaultActivity = defaultActivity;
            this.label = label;
            this.githubRepo = githubRepo == null ? "" : githubRepo;
            this.assetKeyword = assetKeyword == null ? "" : assetKeyword;
            this.description = description == null ? "" : description;
            this.custom = custom;
        }

        boolean hasOfficialUpdateFeed() {
            return !githubRepo.isEmpty() && !assetKeyword.isEmpty();
        }
    }

    static final class Target {
        final String packageName;
        final String activityClass;
        final String label;

        Target(String packageName, String activityClass, String label) {
            this.packageName = packageName;
            this.activityClass = activityClass == null ? "" : activityClass;
            this.label = (label == null || label.trim().isEmpty()) ? packageName : label.trim();
        }
    }

    private static final List<CatalogEntry> BUILTIN_ENTRIES;
    static {
        List<CatalogEntry> list = new ArrayList<>();
        list.add(new CatalogEntry(
                "com.spocky.projengmenu",
                "com.spocky.projengmenu.ui.home.MainActivity",
                "Projectivy Launcher",
                "spocky/miproja1",
                "projectivylauncher",
                "Launcher personalizável com canais, perfis e entrada HDMI",
                false));
        list.add(new CatalogEntry(
                "com.wolf.firelauncher",
                "com.wolf.firelauncher.screens.LauncherActivity",
                "Wolf Launcher",
                "",
                "",
                "Grade clássica ultraleve para Fire TV",
                false));
        list.add(new CatalogEntry(
                "me.efesser.flauncher",
                "me.efesser.flauncher.MainActivity",
                "FLauncher",
                "etienn01/flauncher",
                "flauncher",
                "Launcher open-source minimalista em categorias",
                false));
        list.add(new CatalogEntry(
                "tv.dumbtv.launcher",
                "tv.dumbtv.launcher.HomeActivity",
                "DumbTV Launcher",
                "humblemuzzu/dumbtv",
                "dumbtv",
                "Launcher enxuto focado em inicialização direta",
                false));
        BUILTIN_ENTRIES = Collections.unmodifiableList(list);
    }

    private LauncherCatalog() { }

    static List<CatalogEntry> builtInCatalog() {
        return BUILTIN_ENTRIES;
    }

    static CatalogEntry findBuiltIn(String packageName) {
        if (packageName == null) return null;
        for (CatalogEntry entry : BUILTIN_ENTRIES) {
            if (entry.packageName.equals(packageName)) return entry;
        }
        return null;
    }

    static Target defaultTarget() {
        return new Target(DEFAULT_PACKAGE, DEFAULT_ACTIVITY, DEFAULT_LABEL);
    }

    static String normalizeActivityClass(String pkg, String cls) {
        if (cls == null) return "";
        String trimmed = cls.trim();
        if (trimmed.isEmpty()) return "";
        if (trimmed.startsWith(".") && pkg != null && !pkg.trim().isEmpty()) {
            return pkg.trim() + trimmed;
        }
        return trimmed;
    }

    static boolean isReservedAmazonHomePackage(String pkg) {
        if (pkg == null) return true;
        String trimmed = pkg.trim();
        return trimmed.isEmpty()
                || "com.amazon.tv.launcher".equals(trimmed)
                || "com.amazon.firehomestarter".equals(trimmed);
    }

    static boolean isValidLauncherTarget(String selfPkg, String pkg) {
        if (pkg == null) return false;
        String trimmed = pkg.trim();
        if (trimmed.isEmpty() || !trimmed.contains(".")) return false;
        if (selfPkg != null && selfPkg.equals(trimmed)) return false;
        return !isReservedAmazonHomePackage(trimmed);
    }

    /**
     * Resolves which target HOME should launch now: primary when available, else fallback when
     * available and valid, else null (leaving Amazon home visible cleanly without redirect loops).
     */
    static Target resolveTargetWithFallback(
            Target primary,
            Target fallback,
            Set<String> availablePackages,
            String selfPkg) {
        if (availablePackages == null) return null;
        if (primary != null
                && isValidLauncherTarget(selfPkg, primary.packageName)
                && availablePackages.contains(primary.packageName)) {
            return primary;
        }
        if (fallback != null
                && isValidLauncherTarget(selfPkg, fallback.packageName)
                && (primary == null || !fallback.packageName.equals(primary.packageName))
                && availablePackages.contains(fallback.packageName)) {
            return fallback;
        }
        return null;
    }

    static boolean isUninstallAllowed(String selfPkg, String pkg, boolean isSystemApp) {
        if (isSystemApp || pkg == null || pkg.trim().isEmpty()) return false;
        if (selfPkg != null && selfPkg.equals(pkg)) return false;
        if (isReservedAmazonHomePackage(pkg)) return false;
        return !pkg.startsWith("com.amazon.") && !"android".equals(pkg) && !"com.android.settings".equals(pkg);
    }

    static boolean isSafeApkFilename(String name) {
        if (name == null || name.isEmpty() || name.length() > 96) return false;
        if (name.contains("..") || name.contains("/") || name.contains("\\")) return false;
        if (!name.toLowerCase(Locale.US).endsWith(".apk")) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == '-';
            if (!ok) return false;
        }
        return true;
    }

    static boolean matchesReleaseAsset(String fileName, String keyword) {
        if (fileName == null || keyword == null) return false;
        String lowerName = fileName.toLowerCase(Locale.US);
        String lowerKey = keyword.trim().toLowerCase(Locale.US);
        return lowerName.endsWith(".apk") && !lowerKey.isEmpty() && lowerName.contains(lowerKey);
    }

    static String serializeCustomEntries(List<CatalogEntry> entries) {
        if (entries == null || entries.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (CatalogEntry entry : entries) {
            if (entry == null || entry.packageName == null || entry.packageName.trim().isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(cleanField(entry.packageName))
                    .append('\t')
                    .append(cleanField(entry.defaultActivity))
                    .append('\t')
                    .append(cleanField(entry.label));
        }
        return sb.toString();
    }

    static List<CatalogEntry> parseCustomEntries(String raw) {
        List<CatalogEntry> out = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) return out;
        String[] lines = raw.split("\\r?\\n");
        for (String line : lines) {
            if (line == null || line.trim().isEmpty()) continue;
            String[] parts = line.split("\t", -1);
            if (parts.length < 1) continue;
            String pkg = parts[0].trim();
            if (pkg.isEmpty() || !pkg.contains(".")) continue;
            String act = parts.length > 1 ? normalizeActivityClass(pkg, parts[1]) : "";
            String label = parts.length > 2 && !parts[2].trim().isEmpty() ? parts[2].trim() : pkg;
            out.add(new CatalogEntry(pkg, act, label, "", "", "Launcher personalizado / APK externo", true));
        }
        return out;
    }

    static List<CatalogEntry> mergeCatalog(List<CatalogEntry> customEntries, List<CatalogEntry> discoveredEntries) {
        Map<String, CatalogEntry> merged = new LinkedHashMap<>();
        for (CatalogEntry entry : BUILTIN_ENTRIES) {
            merged.put(entry.packageName, entry);
        }
        if (customEntries != null) {
            for (CatalogEntry entry : customEntries) {
                if (entry == null || entry.packageName == null) continue;
                CatalogEntry existing = merged.get(entry.packageName);
                if (existing == null) {
                    merged.put(entry.packageName, entry);
                } else if (existing.defaultActivity.isEmpty() && !entry.defaultActivity.isEmpty()) {
                    merged.put(entry.packageName, new CatalogEntry(
                            existing.packageName,
                            entry.defaultActivity,
                            existing.label,
                            existing.githubRepo,
                            existing.assetKeyword,
                            existing.description,
                            existing.custom));
                }
            }
        }
        if (discoveredEntries != null) {
            for (CatalogEntry entry : discoveredEntries) {
                if (entry == null || entry.packageName == null) continue;
                CatalogEntry existing = merged.get(entry.packageName);
                if (existing == null) {
                    merged.put(entry.packageName, entry);
                } else if (!entry.defaultActivity.isEmpty() && !entry.defaultActivity.equals(existing.defaultActivity)) {
                    merged.put(entry.packageName, new CatalogEntry(
                            existing.packageName,
                            entry.defaultActivity,
                            existing.label,
                            existing.githubRepo,
                            existing.assetKeyword,
                            existing.description,
                            existing.custom));
                }
            }
        }
        return new ArrayList<>(merged.values());
    }

    private static String cleanField(String value) {
        if (value == null) return "";
        return value.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
    }
}
