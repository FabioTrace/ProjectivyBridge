package com.firehome.manager;

import com.firehome.manager.HomeRequestGate.SignalKind;

/** Deterministic tests for fast HOME presses, cross-source event ordering, and bounded recovery. */
public final class HomeRequestGateTest {
    public static void main(String[] args) {
        HomeRequestGate gate = new HomeRequestGate();

        // EARLY signal and its late WINDOW counterpart belong to one HOME transition.
        check(gate.allow(1000L, false, SignalKind.EARLY), "1st early HOME passes");
        check(!gate.allow(1450L, true, SignalKind.WINDOW), "late Amazon window is coalesced");
        check(gate.allow(1500L, true, SignalKind.EARLY), "2nd physical HOME passes despite pending 1st request");
        check(!gate.allow(1600L, true, SignalKind.WINDOW), "2nd delayed window is coalesced");
        check(gate.allow(1650L, true, SignalKind.EARLY), "3rd physical HOME passes");
        check(gate.allow(1750L, true, SignalKind.EARLY), "4th physical HOME passes");
        check(gate.allow(1850L, true, SignalKind.EARLY), "5th physical HOME passes");
        check(!gate.allow(2000L, true, SignalKind.WINDOW), "trailing window does not reset EARLY clock");

        // Hardware bounce is still suppressed, but only for 75 ms.
        gate.reset();
        check(gate.allow(3000L, false, SignalKind.EARLY), "fresh sequence starts");
        check(!gate.allow(3050L, true, SignalKind.EARLY), "same-event bounce inside 75ms absorbed");
        check(gate.allow(3076L, true, SignalKind.EARLY), "new press after 75ms accepted");

        // A late WINDOW from the previous press must not suppress a new EARLY press.
        gate.reset();
        check(gate.allow(5000L, false, SignalKind.EARLY), "early accepted");
        check(!gate.allow(5600L, true, SignalKind.WINDOW), "delayed window remains attached to early sequence");
        check(gate.allow(5650L, true, SignalKind.EARLY), "next physical press is independent from delayed WINDOW");

        // Accessibility-only fallback (no READ_LOGS): consecutive WINDOW transitions work.
        gate.reset();
        check(gate.allow(10000L, false, SignalKind.WINDOW), "fallback 1st window passes");
        check(!gate.allow(10050L, true, SignalKind.WINDOW), "fallback bounce inside 75ms absorbed");
        check(gate.allow(10100L, true, SignalKind.WINDOW), "fallback 2nd HOME passes while pending");
        check(gate.allow(10200L, true, SignalKind.WINDOW), "fallback 3rd HOME passes while pending");
        check(gate.allow(10300L, true, SignalKind.WINDOW), "fallback 4th HOME passes while pending");
        check(gate.allow(10400L, true, SignalKind.WINDOW), "fallback 5th HOME passes while pending");

        // Recovery is not a user press and remains bounded against a missing-launcher loop.
        gate.reset();
        check(!gate.allow(20000L, true, SignalKind.RECOVERY), "recovery during pending request is merged");
        check(gate.allow(20050L, false, SignalKind.RECOVERY), "1st recovery passes");
        check(!gate.allow(20200L, false, SignalKind.RECOVERY), "recovery debounce works");
        check(gate.allow(20550L, false, SignalKind.RECOVERY), "2nd recovery passes");
        check(gate.allow(21050L, false, SignalKind.RECOVERY), "3rd recovery passes");
        check(!gate.allow(22000L, false, SignalKind.RECOVERY), "4th recovery is capped");

        System.out.println("HomeRequestGateTest: OK (rapid presses, delayed cross-source windows, fallback, bounded recovery)");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
