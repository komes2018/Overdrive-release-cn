package com.overdrive.app.power;

import java.util.Locale;

/**
 * Pure policy helpers for parked 12 V power saving.
 */
public final class ParkedPowerPolicy {

    private ParkedPowerPolicy() {}

    /**
     * Suppresses the periodic 8-minute MCU re-wake when surveillance is disabled AND
     * surveillance storage is set to INTERNAL (so neither sentry nor an external SD/USB
     * surveillance archive needs the periodic AP/MCU wake cycle).
     *
     * <p>Users who keep surveillance enabled or store surveillance on SD/USB retain their
     * existing behavior untouched.
     */
    public static boolean shouldSuppressIdleMcuRewake(boolean surveillanceEnabled,
                                                      String surveillanceStorageType) {
        if (surveillanceEnabled) return false;
        String norm = surveillanceStorageType == null
                ? "INTERNAL"
                : surveillanceStorageType.trim().toUpperCase(Locale.US);
        return norm.isEmpty() || "INTERNAL".equals(norm);
    }
}
