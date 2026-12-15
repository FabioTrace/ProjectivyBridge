package com.firehome.manager;

import java.util.HashSet;
import java.util.Set;

public final class RamCleanupPolicyTest {
    public static void main(String[] args) {
        Set<String> helpers = new HashSet<>();
        helpers.add("com.wireguard.android");

        assertTrue(RamCleanupPolicy.isProtectedCriticalName("com.firehome.manager", "com.spocky.projengmenu", helpers),
                "Projectivy must always stay protected");
        assertTrue(RamCleanupPolicy.isProtectedCriticalName("com.firehome.manager", "com.android.providers.tv", helpers),
                "TvProvider must stay protected so launcher channels stay synced");
        assertTrue(RamCleanupPolicy.isProtectedCriticalName("com.firehome.manager", "com.android.providers.downloads", helpers),
                "Downloads provider must stay protected");
        assertTrue(RamCleanupPolicy.isProtectedCriticalName("com.firehome.manager", "com.android.bluetooth", helpers),
                "Bluetooth stack must stay protected on Fire TV");
        assertTrue(RamCleanupPolicy.isProtectedCriticalName("com.firehome.manager", "com.amazon.webview.chromium", helpers),
                "Amazon WebView must stay protected against freezes");
        assertTrue(RamCleanupPolicy.isProtectedCriticalName("com.firehome.manager", "com.google.android.gms", helpers),
                "GMS core must stay protected against rebound/freezes");
        assertTrue(RamCleanupPolicy.isProtectedCriticalName("com.firehome.manager", "com.wireguard.android", helpers),
                "Active VPN helpers must stay protected");
        assertFalse(RamCleanupPolicy.isProtectedCriticalName("com.firehome.manager", "com.amazon.avod", helpers),
                "Optional launcher-visible Prime Video is not critical");

        // Platform capability boundary: Android 14+ cannot terminate other apps from a normal app.
        assertTrue(RamCleanupPolicy.supportsCrossAppBackgroundCleanup(28), "Fire OS 7 may request cross-app cleanup");
        assertTrue(RamCleanupPolicy.supportsCrossAppBackgroundCleanup(33), "Android 13 may request cross-app cleanup");
        assertFalse(RamCleanupPolicy.supportsCrossAppBackgroundCleanup(34), "Android 14 must use passive monitoring only");
        assertFalse(RamCleanupPolicy.supportsCrossAppBackgroundCleanup(35), "Android 15 must use passive monitoring only");
        assertFalse(RamCleanupPolicy.supportsCrossAppBackgroundCleanup(36), "Android 16 must use passive monitoring only");

        // Calibrated Fire Stick 3 (AFTSSS: ~900.7 MiB total RAM, ~270 MiB system threshold)
        long totalAftsss = Math.round(900.7 * 1024L * 1024L);
        long threshold270 = 270L * 1024L * 1024L;
        long floor = RamCleanupPolicy.computePressureFloorBytes(totalAftsss, threshold270);
        assertTrue(floor >= 215L * 1024L * 1024L && floor <= 258L * 1024L * 1024L,
                "Calibrated floor must avoid unreachable 405 MiB loops on 900.7 MiB Fire Stick");
        long target = RamCleanupPolicy.computeTargetFreeBytes(totalAftsss, threshold270);
        assertTrue(target > floor && target <= (totalAftsss * 36L) / 100L,
                "Target free RAM must exceed floor without requesting impossible headroom");

        // Active card-sync worker protection
        assertTrue(RamCleanupPolicy.isChannelSyncPackage("org.smarttube.beta"),
                "SmartTube must be recognized as a channel sync app");
        assertTrue(RamCleanupPolicy.isChannelSyncPackage("com.nuvio.tv"),
                "Nuvio must be recognized as a channel sync app");
        assertTrue(RamCleanupPolicy.isActiveWorkerReason(
                RamCleanupPolicy.REASON_SERVICE_IN_USE,
                "android.app.job.SystemJobService"),
                "Active JobScheduler / SystemJobService must be protected");
        assertFalse(RamCleanupPolicy.isEligibleAutoTarget(300, false, 48_000L, 4, false, true),
                "Active card-sync worker in TIER_SERVICE must be temporarily protected");
        assertFalse(RamCleanupPolicy.isEligibleAutoTarget(400, false, 48_000L, 4, false, true),
                "Active card-sync worker must stay protected even if process is in TIER_CACHED");
        assertFalse(RamCleanupPolicy.isBatchSafeCandidate(400, false, false, false, true),
                "Active worker stays out of manual batch cleanup regardless of cache tier");
        assertFalse(RamCleanupPolicy.isBatchSafeCandidate(350, false, false, false, true),
                "Active worker in TIER_BACKGROUND stays out of manual batch cleanup");

        // Anti-rebound: cached optional Amazon app is safe; active Amazon service is blocked
        assertTrue(RamCleanupPolicy.isEligibleAutoTarget(400, true, 48_000L, 4, false),
                "Cached Amazon optional app with 48 MB should be trimmed without rebound");
        assertFalse(RamCleanupPolicy.isEligibleAutoTarget(300, true, 48_000L, 4, false),
                "Active Amazon IMPORTANCE_SERVICE must be skipped to avoid rebound");
        assertFalse(RamCleanupPolicy.isEligibleAutoTarget(400, false, 10_000L, 1, false),
                "Hottest 10 MB micro-cache (lru=1) should stay warm");
        assertTrue(RamCleanupPolicy.isEligibleAutoTarget(400, false, 6_000L, 3, false),
                "Idle 6 MB app (lru=3) should be trimmed in broader sweep");
        assertFalse(RamCleanupPolicy.isEligibleAutoTarget(300, false, 16_000L, 2, false),
                "Lightweight non-Amazon service < 24 MB stays untouched to avoid rebound");
        assertTrue(RamCleanupPolicy.isEligibleAutoTarget(300, false, 36_000L, 2, false),
                "Heavy non-Amazon service >= 24 MB can be trimmed as last-resort tier");
        assertFalse(RamCleanupPolicy.isEligibleAutoTarget(400, false, 90_000L, 5, true),
                "Previously respawned app must stay excluded");
        assertFalse(RamCleanupPolicy.isEligibleAutoTarget(230, false, 90_000L, 2, false),
                "Perceptible/audio/PiP process must never be killed");

        // Batch safety
        assertTrue(RamCleanupPolicy.isBatchSafeCandidate(400, true, false, false),
                "Cached optional Amazon app qualifies for batch cleanup");
        assertFalse(RamCleanupPolicy.isBatchSafeCandidate(300, true, false, false),
                "Service-level Amazon app must stay out of batch cleanup");
        assertFalse(RamCleanupPolicy.isBatchSafeCandidate(400, false, true, false),
                "Last used app stays protected from batch cleanup");

        // Kill verification outcome classification (PID delta)
        assertTrue(RamCleanupPolicy.classifyKillOutcome(true, false, false, false) == RamCleanupPolicy.KILL_CONFIRMED,
                "Gone PIDs after trim mean confirmed kill");
        assertTrue(RamCleanupPolicy.classifyKillOutcome(true, true, true, false) == RamCleanupPolicy.KILL_IMMUNE_SAME_PID,
                "Surviving exact same PID means system immunity, not rebound");
        assertTrue(RamCleanupPolicy.classifyKillOutcome(true, true, false, false) == RamCleanupPolicy.KILL_REBOUND_NEW_PID,
                "Different PID after trim means true rebound");
        assertTrue(RamCleanupPolicy.classifyKillOutcome(true, false, false, true) == RamCleanupPolicy.KILL_REQUEST_FAILED,
                "A thrown kill request must never be reported as a confirmed termination");
        assertTrue(RamCleanupPolicy.classifyKillOutcome(false, false, false, false) == RamCleanupPolicy.KILL_NOT_VERIFIABLE,
                "No PID before the request cannot prove a successful termination");

        // Adaptive backoff escalates when an app respawns repeatedly
        long s1 = RamCleanupPolicy.computeAutoRestartCooldownMs(1);
        long s2 = RamCleanupPolicy.computeAutoRestartCooldownMs(2);
        long s3 = RamCleanupPolicy.computeAutoRestartCooldownMs(3);
        assertTrue(s1 < s2 && s2 < s3, "Restart cooldown must escalate monotonically");

        // Removed bueller.photos from optional Amazon trim list and keep unverified packages out
        assertFalse(RamCleanupPolicy.isSafeOptionalAmazonPackage("com.amazon.bueller.photos"),
                "bueller.photos stays excluded from optional Amazon trim list");
        for (String unsafe : new String[] {
                "com.amazon.hedwig", "com.amazon.tahoe", "com.amazon.recess", "com.amazon.firebat"
        }) {
            assertFalse(RamCleanupPolicy.isTrimmableAmazonApp(unsafe), "Unverified package must not be trimmable: " + unsafe);
        }

        System.out.println("RamCleanupPolicyTest: OK");
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static void assertFalse(boolean cond, String msg) {
        if (cond) throw new AssertionError(msg);
    }
}
