package com.dspread.pos.utils;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tracks whether a screen other than MainActivity (a payment step, receipt,
 * transaction detail, etc.) is currently visible. External amounts are ignored
 * while such a screen is active so an in-progress business flow is not interrupted.
 */
public final class PaymentFlowState {
    private static final AtomicInteger ACTIVE_SCREENS = new AtomicInteger(0);

    private PaymentFlowState() {
    }

    public static void onScreenStarted() {
        ACTIVE_SCREENS.incrementAndGet();
    }

    public static void onScreenStopped() {
        ACTIVE_SCREENS.updateAndGet(value -> value > 0 ? value - 1 : 0);
    }

    public static boolean isActive() {
        return ACTIVE_SCREENS.get() > 0;
    }
}
