package com.firehome.manager;

/**
 * Deterministic, Android-free state machine for HOME launch attempts.
 *
 * The first request and every subsequent gate-approved physical HOME request are eligible
 * immediately. Same-press signal coalescing belongs exclusively to HomeRequestGate; this
 * policy must never delay a distinct press because an automatic retry happened recently.
 * Retries use bounded backoff and stop as soon as the caller cancels the policy.
 */
final class HomeLaunchPolicy {
    private static final int MAX_ATTEMPTS = 6;
    private static final long[] BACKOFF_MS = {120L, 180L, 300L, 600L, 1200L, 2400L};

    /**
     * Windows that are not activities (dialogs, popups, toasts, framework decor views) carry a
     * framework class name. They never mean "the user left HOME", so the Guard must not drop a
     * pending takeover because of them.
     */
    static boolean isTransientWindowClass(CharSequence cls) {
        if (cls == null || cls.length() == 0) return true;
        String name = cls.toString();
        return name.startsWith("android.")
                || name.startsWith("androidx.")
                || name.startsWith("com.android.internal.");
    }

    private boolean retriesEnabled;
    private boolean active;
    private int attempts;
    private long nextAttemptAt = -1L;
    private long lastAttemptAt = -1L;

    HomeLaunchPolicy(boolean retriesEnabled) {
        this.retriesEnabled = retriesEnabled;
    }

    /** Starts a fresh attempt budget for a signal already accepted by HomeRequestGate. */
    void request(long now) {
        active = true;
        attempts = 0;
        nextAttemptAt = now;
        lastAttemptAt = -1L;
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
