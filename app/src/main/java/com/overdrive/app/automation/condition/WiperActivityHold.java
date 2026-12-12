package com.overdrive.app.automation.condition;

import java.util.function.LongSupplier;

/**
 * Wipers Active from the wiper motor reading, which stops between the strokes of intermittent and automatic wiping.
 */
final class WiperActivityHold {
    static final long STILL_MS = 30_000L;

    private final LongSupplier clock;
    private boolean active;
    private long lastActiveMs;

    WiperActivityHold(LongSupplier clock) {
        this.clock = clock;
    }

    synchronized int next(int raw) {
        if (raw == 1) {
            active = true;
            lastActiveMs = clock.getAsLong();
            return 1;
        }
        if (raw != 0) return raw;
        if (active && clock.getAsLong() - lastActiveMs >= STILL_MS) active = false;
        return active ? 1 : 0;
    }
}
