package tv.dumbtv.home;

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

    private static void burstIsCoalesced() {
        HomeLaunchPolicy policy = new HomeLaunchPolicy(true);
        policy.request(1000L);
        check(policy.take(1000L), "burst first attempt");
        policy.request(1010L);
        policy.request(1050L);
        check(policy.take(1050L) == false, "burst does not stack attempts");
        check(policy.delay(1050L) == 70L, "burst keeps original deadline");
        check(policy.take(1120L), "one retained retry");
    }

    private static void laterPressGetsFreshAttempt() {
        HomeLaunchPolicy policy = new HomeLaunchPolicy(true);
        policy.request(1000L);
        check(policy.take(1000L), "first attempt");
        policy.request(1250L);
        check(policy.take(1250L), "later physical HOME is not blocked by old retry");
        check(policy.getAttempts() == 1, "later HOME starts a fresh attempt budget");
    }

    private static void noRetryModeStillCoalescesBursts() {
        HomeLaunchPolicy policy = new HomeLaunchPolicy(false);
        policy.request(1000L);
        check(policy.take(1000L), "untuned alarm attempts once");
        check(policy.delay(1000L) == -1L, "untuned alarm has no automatic retry");
        policy.request(1010L);
        check(policy.take(1010L) == false, "untuned burst does not reset the alarm");
        policy.request(1251L);
        check(policy.take(1251L), "a later HOME can replace the untuned alarm");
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

    public static void main(String[] args) {
        immediateAndRetry();
        burstIsCoalesced();
        laterPressGetsFreshAttempt();
        noRetryModeStillCoalescesBursts();
        runtimeTuningChangePreservesRequest();
        cancellationAndBoundedRetries();
        System.out.println("HomeLaunchPolicyTest passed (immediate, burst, repeat, no-retry, runtime-tuning, cancel, bounded)");
    }
}
