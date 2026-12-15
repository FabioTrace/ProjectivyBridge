package com.firehome.manager;

/** Deterministic HOME policy tests; no Android runtime, device, or sleeps. */
public final class HomeLaunchPolicyTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void immediateAndRetry() {
        HomeLaunchPolicy policy = new HomeLaunchPolicy(true);
        policy.request(1000L);
        check(policy.take(999L) == false, "never launches before request");
        check(policy.take(1000L), "first HOME launches immediately");
        check(policy.delay(1000L) == 120L, "first retry uses short backoff");
        check(policy.take(1000L) == false, "no duplicate in the same instant");
        check(policy.take(1120L), "retry launches at deadline");
        check(policy.delay(1120L) == 180L, "second retry backoff");
    }

    private static void gateApprovedRequestAlwaysStartsImmediately() {
        HomeLaunchPolicy policy = new HomeLaunchPolicy(true);
        policy.request(1000L);
        check(policy.take(1000L), "first HOME attempt");
        check(policy.take(1120L), "automatic retry runs before next physical press");
        check(policy.delay(1120L) == 180L, "second retry is pending");
        policy.request(1180L); // HomeRequestGate admitted a distinct press 180ms after the prior press.
        check(policy.take(1180L), "gate-approved HOME is immediate even 60ms after an automatic retry");
        check(policy.getAttempts() == 1, "new physical press resets the attempt budget");
        check(policy.delay(1180L) == 120L, "fresh press receives a fresh bounded retry schedule");
    }

    private static void pendingPressGetsFreshAttemptAfterGateDebounce() {
        HomeLaunchPolicy policy = new HomeLaunchPolicy(true);
        policy.request(1000L);
        check(policy.take(1000L), "first pending attempt");
        policy.request(1180L); // Gate admits a distinct physical press after the gate debounce.
        check(policy.take(1180L), "new press while previous request is pending starts immediately");
        check(policy.getAttempts() == 1, "new press starts a fresh retry budget");
    }

    private static void gateAndPolicyKeepRapidPendingPressesImmediate() {
        HomeRequestGate gate = new HomeRequestGate();
        HomeLaunchPolicy policy = new HomeLaunchPolicy(true);

        check(gate.allow(1000L, false, HomeRequestGate.SignalKind.EARLY), "first HOME signal accepted by gate");
        policy.request(1000L);
        check(policy.take(1000L), "first HOME launches immediately");
        check(policy.take(1120L), "automatic retry occurs while request is pending");

        check(gate.allow(1180L, true, HomeRequestGate.SignalKind.EARLY), "second physical HOME accepted while pending");
        policy.request(1180L);
        check(policy.take(1180L), "second HOME launches immediately even shortly after retry");
        check(!gate.allow(1200L, true, HomeRequestGate.SignalKind.EARLY), "same-press bounce remains coalesced");
        check(!gate.allow(1250L, true, HomeRequestGate.SignalKind.WINDOW), "trailing Amazon window remains coalesced");

        check(gate.allow(1380L, true, HomeRequestGate.SignalKind.EARLY), "third physical HOME accepted while still pending");
        policy.request(1380L);
        check(policy.take(1380L), "third HOME launches immediately");
        check(policy.getAttempts() == 1, "each accepted physical press resets retry budget");
    }

    private static void laterPressGetsFreshAttempt() {
        HomeLaunchPolicy policy = new HomeLaunchPolicy(true);
        policy.request(1000L);
        check(policy.take(1000L), "first attempt");
        policy.request(1250L);
        check(policy.take(1250L), "later physical HOME is not blocked by old retry");
        check(policy.getAttempts() == 1, "later HOME starts a fresh attempt budget");
    }

    private static void noRetryModeStillAcceptsGateApprovedPresses() {
        HomeLaunchPolicy policy = new HomeLaunchPolicy(false);
        policy.request(1000L);
        check(policy.take(1000L), "untuned first HOME attempts immediately");
        check(policy.delay(1000L) == -1L, "untuned request has no automatic retry");
        policy.request(1180L); // Gate already rejected any same-press duplicate.
        check(policy.take(1180L), "a later gate-approved HOME replaces the untuned alarm immediately");
        check(policy.getAttempts() == 1, "untuned new HOME starts a fresh attempt budget");
        check(policy.delay(1180L) == -1L, "untuned new request still has no automatic retry");
    }

    private static void runtimeTuningChangePreservesRequest() {
        HomeLaunchPolicy policy = new HomeLaunchPolicy(false);
        policy.request(1000L);
        check(policy.take(1000L), "untuned first attempt");
        check(policy.delay(1000L) == -1L, "untuned request has no retry");

        policy.setRetriesEnabled(true);
        check(policy.isRetriesEnabled(), "runtime tuning enables retries");
        check(policy.delay(1000L) == 120L, "enabling tuning requeues backoff");
        check(policy.take(1120L), "enabled retry uses preserved request");

        policy.setRetriesEnabled(false);
        check(policy.delay(1120L) == -1L, "disabling tuning cancels automatic retry");
        policy.request(1371L);
        check(policy.take(1371L), "later HOME still works after tuning disabled");
    }

    private static void cancellationAndBoundedRetries() {
        HomeLaunchPolicy policy = new HomeLaunchPolicy(true);
        policy.request(1000L);
        check(policy.take(1000L), "first attempt before cancel");
        policy.request(1010L);
        policy.cancel();
        check(policy.delay(10000L) == -1L, "cancel removes retry");
        check(policy.take(10000L) == false, "stale callback cannot launch");
        policy.request(11000L);
        check(policy.take(11000L), "request after cancel works");

        HomeLaunchPolicy bounded = new HomeLaunchPolicy(true);
        bounded.request(0L);
        long now = 0L;
        int attempts = 0;
        while (bounded.take(now)) {
            attempts++;
            long delay = bounded.delay(now);
            if (delay < 0L) break;
            now += delay;
            if (attempts > 20) throw new AssertionError("retry loop is not bounded");
        }
        check(attempts == 6, "retry count is bounded");
        bounded.request(now + 1L);
        check(bounded.take(now + 1L), "new HOME renews the budget");
    }

    private static void transientWindowsNeverCountAsUserTakeover() {
        check(HomeLaunchPolicy.isTransientWindowClass(null), "missing class is transient");
        check(HomeLaunchPolicy.isTransientWindowClass(""), "empty class is transient");
        check(HomeLaunchPolicy.isTransientWindowClass("android.view.View"), "cover/decor view is transient");
        check(HomeLaunchPolicy.isTransientWindowClass("android.app.AlertDialog"), "dialog is transient");
        check(HomeLaunchPolicy.isTransientWindowClass("android.widget.PopupWindow$PopupDecorView"), "popup is transient");
        check(HomeLaunchPolicy.isTransientWindowClass("androidx.leanback.app.Foo"), "androidx window is transient");
        check(HomeLaunchPolicy.isTransientWindowClass("com.android.internal.app.ChooserActivity"), "internal window is transient");
        check(!HomeLaunchPolicy.isTransientWindowClass("com.netflix.ninja.MainActivity"), "activity is a real window");
        check(!HomeLaunchPolicy.isTransientWindowClass("com.spocky.projengmenu.ui.home.MainActivity"), "Projectivy activity is a real window");
    }

    /** Rapid presses: each press after arrival gets a fresh attempt; nothing stacks or sticks. */
    private static void rapidPressSequenceAlwaysEndsWithAFreshLaunch() {
        HomeLaunchPolicy policy = new HomeLaunchPolicy(true);
        long now = 1000L;
        int launches = 0;
        for (int press = 0; press < 12; press++) {
            policy.request(now);
            if (policy.take(now)) launches++;
            // Projectivy arrives between some presses, which the Guard reports as cancel().
            if (press % 3 == 2) policy.cancel();
            now += 60L; // every call represents a signal already accepted by HomeRequestGate
        }
        check(launches >= 4, "fast presses still launch (got " + launches + ")");
        policy.cancel();
        policy.request(now + 5000L);
        check(policy.take(now + 5000L), "a press after the burst launches immediately");
        check(policy.getAttempts() == 1, "burst leaves no stale attempt budget");
    }

    private static void arrivalMidBurstDoesNotBlockNextPress() {
        HomeLaunchPolicy policy = new HomeLaunchPolicy(true);
        policy.request(0L);
        check(policy.take(0L), "first launch");
        policy.cancel(); // Projectivy window arrived
        policy.request(30L); // second physical HOME right away (Amazon back on top)
        check(policy.take(30L), "second HOME relaunches without waiting for the guard interval");
    }

    public static void main(String[] args) {
        immediateAndRetry();
        gateApprovedRequestAlwaysStartsImmediately();
        gateAndPolicyKeepRapidPendingPressesImmediate();
        laterPressGetsFreshAttempt();
        pendingPressGetsFreshAttemptAfterGateDebounce();
        noRetryModeStillAcceptsGateApprovedPresses();
        runtimeTuningChangePreservesRequest();
        cancellationAndBoundedRetries();
        transientWindowsNeverCountAsUserTakeover();
        rapidPressSequenceAlwaysEndsWithAFreshLaunch();
        arrivalMidBurstDoesNotBlockNextPress();
        System.out.println("HomeLaunchPolicyTest passed (immediate, gate-approved-new-request, integrated-gate-policy-burst, pending-repeat, no-retry, runtime-tuning, cancel, bounded, transient-windows, rapid-presses, mid-burst-arrival)");
    }
}
