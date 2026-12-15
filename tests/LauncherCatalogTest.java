package com.firehome.manager;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Pure Java unit tests for universal launcher catalog, resolution, fallback and APK validation. */
public final class LauncherCatalogTest {
    public static void main(String[] args) {
        List<LauncherCatalog.CatalogEntry> builtin = LauncherCatalog.builtInCatalog();
        assertTrue(builtin.size() >= 4, "Built-in catalog must include Projectivy, Wolf, FLauncher and DumbTV");
        assertTrue(LauncherCatalog.findBuiltIn("com.spocky.projengmenu") != null, "Projectivy must exist in catalog");
        assertTrue(LauncherCatalog.findBuiltIn("com.wolf.firelauncher") != null, "Wolf Launcher must exist in catalog");
        assertTrue(LauncherCatalog.findBuiltIn("tv.dumbtv.launcher") != null, "DumbTV must exist in catalog");

        assertTrue("com.wolf.firelauncher.screens.LauncherActivity".equals(
                LauncherCatalog.normalizeActivityClass("com.wolf.firelauncher", ".screens.LauncherActivity")),
                "Relative activity names must expand using package prefix");

        assertFalse(LauncherCatalog.isValidLauncherTarget("com.firehome.manager", "com.amazon.tv.launcher"),
                "Amazon stock launcher must never be selected as a third-party target (would loop)");
        assertFalse(LauncherCatalog.isValidLauncherTarget("com.firehome.manager", "com.firehome.manager"),
                "Fire Home Bridge cannot target itself");
        assertTrue(LauncherCatalog.isValidLauncherTarget("com.firehome.manager", "com.wolf.firelauncher"),
                "Third-party launcher is a valid target");

        LauncherCatalog.Target primary = new LauncherCatalog.Target(
                "com.spocky.projengmenu", "com.spocky.projengmenu.ui.home.MainActivity", "Projectivy");
        LauncherCatalog.Target fallback = new LauncherCatalog.Target(
                "com.wolf.firelauncher", "com.wolf.firelauncher.screens.LauncherActivity", "Wolf");

        Set<String> both = new HashSet<>(Arrays.asList("com.spocky.projengmenu", "com.wolf.firelauncher"));
        LauncherCatalog.Target chosenBoth = LauncherCatalog.resolveTargetWithFallback(
                primary, fallback, both, "com.firehome.manager");
        assertTrue(chosenBoth != null && "com.spocky.projengmenu".equals(chosenBoth.packageName),
                "Primary target wins when installed");

        Set<String> onlyFallback = new HashSet<>(Collections.singletonList("com.wolf.firelauncher"));
        LauncherCatalog.Target chosenFallback = LauncherCatalog.resolveTargetWithFallback(
                primary, fallback, onlyFallback, "com.firehome.manager");
        assertTrue(chosenFallback != null && "com.wolf.firelauncher".equals(chosenFallback.packageName),
                "Fallback target activates cleanly if primary launcher was uninstalled or fails");

        LauncherCatalog.Target chosenNone = LauncherCatalog.resolveTargetWithFallback(
                primary, fallback, Collections.<String>emptySet(), "com.firehome.manager");
        assertTrue(chosenNone == null, "Returns null when neither primary nor fallback is available");

        assertTrue(LauncherCatalog.isSafeApkFilename("Projectivy-latest.apk"), "Valid APK name allowed");
        assertTrue(LauncherCatalog.isSafeApkFilename("Wolf_Launcher_2.1.apk"), "Valid custom APK name allowed");
        assertFalse(LauncherCatalog.isSafeApkFilename("../evil.apk"), "Path traversal must be rejected");
        assertFalse(LauncherCatalog.isSafeApkFilename("sub/file.apk"), "Slashes must be rejected");
        assertFalse(LauncherCatalog.isSafeApkFilename("script.sh"), "Non-APK extensions must be rejected");

        assertFalse(LauncherCatalog.isUninstallAllowed("com.firehome.manager", "com.firehome.manager", false),
                "Cannot self-uninstall");
        assertFalse(LauncherCatalog.isUninstallAllowed("com.firehome.manager", "com.amazon.tv.launcher", true),
                "Cannot uninstall Amazon system launcher");
        assertTrue(LauncherCatalog.isUninstallAllowed("com.firehome.manager", "com.wolf.firelauncher", false),
                "User-installed launcher can be uninstalled");

        List<LauncherCatalog.CatalogEntry> parsed = LauncherCatalog.parseCustomEntries(
                LauncherCatalog.serializeCustomEntries(Collections.singletonList(
                        new LauncherCatalog.CatalogEntry("org.custom.tv", ".Home", "Custom TV", "", "", "", true))));
        assertTrue(parsed.size() == 1 && "org.custom.tv.Home".equals(parsed.get(0).defaultActivity),
                "Custom launcher serialization round-trip works");

        System.out.println("LauncherCatalogTest: OK");
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static void assertFalse(boolean cond, String msg) {
        if (cond) throw new AssertionError(msg);
    }
}
