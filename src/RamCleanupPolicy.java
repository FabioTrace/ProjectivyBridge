package com.firehome.manager;

import java.util.Locale;
import java.util.Set;

/**
 * Pure policy helpers for calibrated background RAM cleanup with rebound detection and cooldown.
 * Keeps no Android dependencies so desktop unit tests verify safety invariants directly.
 */
final class RamCleanupPolicy {
    static final String PROJECTIVY = "com.spocky.projengmenu";

    static final int IMPORTANCE_SERVICE = 300;
    static final int IMPORTANCE_CANT_SAVE_STATE = 350;
    static final int IMPORTANCE_CACHED = 400;

    static final int REASON_PROVIDER_IN_USE = 1;
    static final int REASON_SERVICE_IN_USE = 2;

    static final int TIER_CACHED = 0;
    static final int TIER_BACKGROUND = 1;
    static final int TIER_SERVICE = 2;

    static final int KILL_CONFIRMED = 0;
    static final int KILL_IMMUNE_SAME_PID = 1;
    static final int KILL_REBOUND_NEW_PID = 2;
    static final int KILL_REQUEST_FAILED = 3;
    static final int KILL_NOT_VERIFIABLE = 4;

    static final long MIN_KILLABLE_PSS_KB = 4L * 1024L;
    static final long MAX_LIGHT_HOT_CACHE_KB = 12L * 1024L;
    static final long MIN_SERVICE_KILLABLE_PSS_KB = 24L * 1024L;
    static final long MIN_USEFUL_CYCLE_RECLAIM_KB = 16L * 1024L;
    static final int MAX_BG_KILLS_PER_CYCLE = 8;
    static final int MAX_BG_KILLS_PER_CYCLE_API29 = 12;

    private static final long LOW_RAM_DEVICE_MAX_BYTES = 1_300L * 1024L * 1024L;
    private static final long LOW_RAM_FLOOR_MIN_BYTES = 215L * 1024L * 1024L;
    private static final long LOW_RAM_FLOOR_MAX_BYTES = 258L * 1024L * 1024L;
    private static final long LOW_RAM_TARGET_MARGIN_BYTES = 28L * 1024L * 1024L;

    private RamCleanupPolicy() { }

    /** Android 14 (API 34)+ limits killBackgroundProcesses() to the caller's own package. */
    static boolean supportsCrossAppBackgroundCleanup(int sdkInt) {
        return sdkInt < 34;
    }

    static boolean isSafeOptionalAmazonPackage(String name) {
        return "com.amazon.minitv.android.app".equals(name)
                || "com.amazon.imdb.tv.android.app".equals(name)
                || "com.imdb.livingroom.firetv".equals(name)
                || "com.amazon.bueller.music".equals(name)
                || "com.amazon.gamehub".equals(name)
                || "com.amazon.spiderpork".equals(name)
                || "com.amazon.shoptv".equals(name)
                || "com.amazon.alexa.shopping".equals(name);
    }

    static boolean isTrimmableAmazonApp(String name) {
        return isSafeOptionalAmazonPackage(name)
                || "com.amazon.cloud9".equals(name)
                || "com.amazon.firetv.youtube".equals(name)
                || "com.amazon.firetv.youtube.tv".equals(name)
                || "com.amazon.avod".equals(name);
    }

    static boolean isAmazonFamily(String name) {
        return name != null && (isSafeOptionalAmazonPackage(name)
                || name.startsWith("com.amazon.")
                || name.startsWith("amazon."));
    }

    static boolean isAmazonProtected(String name) {
        return isAmazonFamily(name) && !isTrimmableAmazonApp(name);
    }

    /** Packages known to sync Projectivy/Android TV home channel cards via JobScheduler/TvProvider. */
    static boolean isChannelSyncPackage(String name) {
        return "org.smarttube.beta".equals(name)
                || "com.liskovsoft.smarttubetv.beta".equals(name)
                || "com.nuvio.tv".equals(name)
                || "com.hbo.hbonow".equals(name)
                || "com.wbd.stream".equals(name);
    }

    /** True when process importance reason indicates an active OS job, sync, WorkManager or TvProvider bind. */
    static boolean isActiveWorkerReason(int reasonCode, String reasonComponentClass) {
        if (reasonCode == REASON_PROVIDER_IN_USE || reasonCode == REASON_SERVICE_IN_USE) {
            return true;
        }
        if (reasonComponentClass != null && !reasonComponentClass.isEmpty()) {
            String lower = reasonComponentClass.toLowerCase(Locale.US);
            if (lower.contains("systemjobservice")
                    || lower.contains("syncjobservice")
                    || lower.contains("workmanager")
                    || lower.contains("jobservice")
                    || lower.contains("tvprovider")
                    || lower.contains("updatechannels")
                    || lower.contains("channelrefresh")
                    || lower.contains("syncservice")) {
                return true;
            }
        }
        return false;
    }

    static boolean isProtectedCriticalName(String selfPkg, String name, Set<String> activeHelpers) {
        if (name == null || name.isEmpty()) return true;
        if (selfPkg != null && selfPkg.equals(name)) return true;
        if (PROJECTIVY.equals(name)) return true;
        if (activeHelpers != null && activeHelpers.contains(name)) return true;
        if ("com.android.systemui".equals(name)
                || "android".equals(name)
                || "com.android.settings".equals(name)
                || "com.android.providers.tv".equals(name)
                || "com.android.providers.downloads".equals(name)
                || "com.android.bluetooth".equals(name)
                || "com.amazon.tv.launcher".equals(name)
                || "com.amazon.tv.settings.v2".equals(name)
                || "com.amazon.device.software.ota".equals(name)
                || "com.amazon.venezia".equals(name)
                || "com.amazon.tv.ime".equals(name)
                || "com.amazon.bluetoothinternals".equals(name)
                || "com.amazon.whisperlink.core.android".equals(name)
                || "com.google.android.webview".equals(name)
                || "com.android.webview".equals(name)
                || "com.amazon.webview.chromium".equals(name)
                || "com.google.android.gms".equals(name)
                || "com.google.android.gsf".equals(name)
                || "com.android.vending".equals(name)) {
            return true;
        }
        String lower = name.toLowerCase(Locale.US);
        return lower.contains("dnsfilter")
                || lower.contains("adguard")
                || lower.contains("wireguard")
                || lower.contains("openvpn")
                || lower.contains("tailscale")
                || lower.contains("protonvpn")
                || lower.contains("mullvad")
                || lower.contains("surfshark")
                || lower.contains("blokada")
                || lower.contains("rethinkdns")
                || lower.contains("inputmethod")
                || lower.contains("keyboard");
    }

    /**
     * Calibrates the cleanup floor against Fire OS real OOM ceilings.
     * On <= 1.25 GiB devices (Fire Stick 3 with 900.7 MiB RAM and 234-270 MiB OOM levels),
     * anchors around 0.92x of ActivityManager.MemoryInfo.threshold (clamped to 215-258 MiB)
     * so Guardian does not spin trying to maintain an impossible 405 MiB free target.
     */
    static long computePressureFloorBytes(long totalMemBytes, long systemThresholdBytes) {
        if (totalMemBytes > 0L && totalMemBytes <= LOW_RAM_DEVICE_MAX_BYTES) {
            long scaled = systemThresholdBytes > 0L
                    ? Math.round(systemThresholdBytes * 0.92d)
                    : (totalMemBytes * 26L) / 100L;
            long maxCap = Math.min(LOW_RAM_FLOOR_MAX_BYTES, (totalMemBytes * 29L) / 100L);
            long minFloor = Math.min(LOW_RAM_FLOOR_MIN_BYTES, (totalMemBytes * 22L) / 100L);
            return Math.max(minFloor, Math.min(scaled, maxCap));
        }
        long scaled = systemThresholdBytes > 0L ? Math.round(systemThresholdBytes * 1.45d) : 0L;
        if (totalMemBytes <= 0L) return scaled;
        long floor = Math.max(scaled, (totalMemBytes * 22L) / 100L);
        long cap = (totalMemBytes * 32L) / 100L;
        return Math.min(floor, cap);
    }

    static long computeTargetFreeBytes(long totalMemBytes, long systemThresholdBytes) {
        long floor = computePressureFloorBytes(totalMemBytes, systemThresholdBytes);
        if (totalMemBytes > 0L && totalMemBytes <= LOW_RAM_DEVICE_MAX_BYTES) {
            long desired = floor + LOW_RAM_TARGET_MARGIN_BYTES;
            if (systemThresholdBytes > 0L) {
                desired = Math.max(desired, systemThresholdBytes + (8L * 1024L * 1024L));
            }
            return Math.min(desired, (totalMemBytes * 36L) / 100L);
        }
        long desired = Math.max(floor + (48L * 1024L * 1024L),
                systemThresholdBytes > 0L ? systemThresholdBytes * 2L : 0L);
        if (totalMemBytes > 0L) {
            desired = Math.min(desired, (totalMemBytes * 45L) / 100L);
        }
        return desired;
    }

    static int classifyTier(int minImportance) {
        if (minImportance < IMPORTANCE_SERVICE) return -1;
        if (minImportance >= IMPORTANCE_CACHED) return TIER_CACHED;
        if (minImportance >= IMPORTANCE_CANT_SAVE_STATE) return TIER_BACKGROUND;
        return TIER_SERVICE;
    }

    static boolean isEligibleAutoTarget(
            int minImportance,
            boolean amazonFamily,
            long pssKb,
            int minLru,
            boolean autoRestarted) {
        return isEligibleAutoTarget(minImportance, amazonFamily, pssKb, minLru, autoRestarted, false);
    }

    static boolean isEligibleAutoTarget(
            int minImportance,
            boolean amazonFamily,
            long pssKb,
            int minLru,
            boolean autoRestarted,
            boolean activeWorker) {
        int tier = classifyTier(minImportance);
        if (tier < 0 || autoRestarted) return false;
        // Keep this explicit and ahead of TIER_CACHED: active sync workers are protected
        // regardless of the transient importance tier reported by ActivityManager.
        if (activeWorker) return false;
        if (pssKb < MIN_KILLABLE_PSS_KB) return false;
        if (minLru == 1 && pssKb <= MAX_LIGHT_HOT_CACHE_KB) return false;
        if (tier == TIER_CACHED) return true;
        if (amazonFamily) return false;
        if (tier == TIER_SERVICE && pssKb < MIN_SERVICE_KILLABLE_PSS_KB) return false;
        return true;
    }

    static boolean isBatchSafeCandidate(
            int minImportance,
            boolean amazonFamily,
            boolean isLastApp,
            boolean knownRestart) {
        return isBatchSafeCandidate(minImportance, amazonFamily, isLastApp, knownRestart, false);
    }

    static boolean isBatchSafeCandidate(
            int minImportance,
            boolean amazonFamily,
            boolean isLastApp,
            boolean knownRestart,
            boolean activeWorker) {
        int tier = classifyTier(minImportance);
        if (tier < 0 || isLastApp || knownRestart) return false;
        if (activeWorker) return false;
        if (tier == TIER_CACHED) return true;
        return tier == TIER_BACKGROUND && !amazonFamily;
    }

    static int classifyKillOutcome(
            boolean hadPidsBefore,
            boolean hasPidsAfter,
            boolean samePidSurvived,
            boolean killThrew) {
        if (killThrew) return KILL_REQUEST_FAILED;
        if (!hadPidsBefore) return KILL_NOT_VERIFIABLE;
        if (!hasPidsAfter) return KILL_CONFIRMED;
        if (samePidSurvived) return KILL_IMMUNE_SAME_PID;
        return KILL_REBOUND_NEW_PID;
    }

    static long computeAutoRestartCooldownMs(int strikeCount) {
        if (strikeCount <= 1) return 45L * 60_000L;
        if (strikeCount == 2) return 120L * 60_000L;
        return 360L * 60_000L;
    }
}
