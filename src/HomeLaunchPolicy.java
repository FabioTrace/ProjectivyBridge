package tv.dumbtv.home;

/**
 * Deterministic, Android-free state machine for HOME launch attempts.
 *
 * The first request is always eligible immediately. Bursts are coalesced while an attempt is
 * in flight; a later physical press gets a fresh attempt after a short guard interval. Retries
 * use bounded backoff and stop as soon as the caller cancels the policy.
 */
final class HomeLaunchPolicy {
    private static final long NEW_REQUEST_GUARD_MS = 250L;
    private static final int MAX_ATTEMPTS = 6;
    private static final long[] BACKOFF_MS = {120L, 180L, 300L, 600L, 1200L, 2400L};

    private boolean retriesEnabled;
    private boolean active;
    private int attempts;
    private long nextAttemptAt = -1L;
    private long lastAttemptAt = -1L;

    HomeLaunchPolicy(boolean retriesEnabled) {
        this.retriesEnabled = retriesEnabled;
    }

    /** Retains a HOME request without stacking duplicate launches. */
    void request(long now) {
        boolean fresh = !active
                || attempts >= MAX_ATTEMPTS
                || (attempts > 0 && now - lastAttemptAt >= NEW_REQUEST_GUARD_MS);
        if (fresh) {
            active = true;
            attempts = 0;
            nextAttemptAt = now;
            return;
        }
        // A burst inside the guard interval keeps the already scheduled attempt. When retries
        // are disabled there is no queued attempt to preserve, so the burst remains coalesced.
        if (retriesEnabled && nextAttemptAt < 0L) nextAttemptAt = now;
    }

    /** Consumes one eligible attempt. Returns false when no launch is due. */
    boolean take(long now) {
        if (!active || nextAttemptAt < 0L || now < nextAttemptAt) return false;
        if (attempts >= MAX_ATTEMPTS) {
            active = false;
            nextAttemptAt = -1L;
            return false;
        }
        attempts++;
        lastAttemptAt = now;
        if (retriesEnabled && attempts < MAX_ATTEMPTS) {
            nextAttemptAt = now + BACKOFF_MS[attempts - 1];
        } else {
            nextAttemptAt = -1L;
        }
        return true;
    }

    /** Milliseconds until the next attempt, or -1 when no retry is queued. */
    long delay(long now) {
        if (!active || nextAttemptAt < 0L) return -1L;
        return Math.max(0L, nextAttemptAt - now);
    }

    /**
     * Applies a runtime tuning change without discarding the current HOME request. Enabling
     * retries requeues the next backoff after the last attempt; disabling cancels only the
     * automatic retry and leaves a later physical HOME free to start a fresh request.
     */
    void setRetriesEnabled(boolean enabled) {
        if (retriesEnabled == enabled) return;
        retriesEnabled = enabled;
        if (!enabled) {
            nextAttemptAt = -1L;
        } else if (active && nextAttemptAt < 0L && attempts > 0 && attempts < MAX_ATTEMPTS) {
            nextAttemptAt = lastAttemptAt + BACKOFF_MS[attempts - 1];
        }
    }

    boolean isRetriesEnabled() {
        return retriesEnabled;
    }

    /** Cancels pending work. A later request starts a fresh generation. */
    void cancel() {
        active = false;
        attempts = 0;
        nextAttemptAt = -1L;
        lastAttemptAt = -1L;
    }

    boolean isActive() {
        return active;
    }

    int getAttempts() {
        return attempts;
    }
}
