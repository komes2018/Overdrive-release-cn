package com.overdrive.app.power;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class Low12vGuardTest {

    private static final long SEC = 1_000L;
    private static final long MIN = 60_000L;
    private static final long HOUR = 3_600_000L;

    @Test
    public void danielKiuAftermarketLfpCliffTripsBeforeBmsCutoffInLfpMode() {
        Low12vGuard guard = new Low12vGuard();
        Low12vGuard.Config lfpCfg = new Low12vGuard.Config(
                true, Low12vGuard.BatteryType.LFP, 0.0, 0);

        long t = 0L;
        // 5 hours 26 minutes flat at 13.0 V (15 s cadence)
        for (int i = 0; i < (326 * 4); i++) {
            assertNull(guard.observe(t, 13.0, 0, lfpCfg));
            t += 15 * SEC;
        }
        // Cliff begins: 13.0 -> 12.9 -> 12.7 -> 12.5 -> 12.3 -> 12.1 -> 11.8
        double[] cliff = {12.9, 12.8, 12.7, 12.5, 12.4, 12.3, 12.2, 12.0, 11.8};
        String reason = null;
        double trippedAt = 0.0;
        for (double v : cliff) {
            reason = guard.observe(t, v, 0, lfpCfg);
            if (reason != null) {
                trippedAt = v;
                break;
            }
            t += 15 * SEC;
        }
        assertNotNull("LFP cliff must trip before BMS MOSFET cuts off", reason);
        assertTrue("Expected trip at >= 12.2 V, got " + trippedAt + " (" + reason + ")",
                trippedAt >= 12.2);
    }

    @Test
    public void danielKiuAftermarketLfpCliffTripsInAutoModeViaLikelyPlatform() {
        Low12vGuard guard = new Low12vGuard();
        Low12vGuard.Config autoCfg = Low12vGuard.Config.DEFAULT;

        long t = 0L;
        // 3 hours flat at 13.0 V without DC mode ever reporting non-zero
        for (int i = 0; i < (180 * 4); i++) {
            assertNull(guard.observe(t, 13.0, null, autoCfg));
            t += 15 * SEC;
        }
        assertTrue(guard.isLikelyLithiumPlatform());

        // Cliff plunge: 12.9 -> 12.6 -> 12.3 -> 12.2 -> 12.1 -> 11.9
        double[] cliff = {12.9, 12.6, 12.3, 12.2, 12.1, 11.9};
        String reason = null;
        double trippedAt = 0.0;
        for (double v : cliff) {
            reason = guard.observe(t, v, null, autoCfg);
            if (reason != null) {
                trippedAt = v;
                break;
            }
            t += 15 * SEC;
        }
        assertNotNull("Auto mode must catch aftermarket LFP cliff", reason);
        assertTrue("Expected fast trip at >= 12.0 V, got " + trippedAt, trippedAt >= 12.0);
        assertTrue(reason.contains("LFP-auto"));
    }

    @Test
    public void frozenSurfaceChargeLeadBatteryWakingTo12_6DoesNotFalseTrip() {
        Low12vGuard guard = new Low12vGuard();
        Low12vGuard.Config autoCfg = Low12vGuard.Config.DEFAULT;

        long t = 0L;
        // Frozen CAN reports 13.0 V for 2.5 hours after parking
        for (int i = 0; i < (150 * 4); i++) {
            assertNull(guard.observe(t, 13.0, null, autoCfg));
            t += 15 * SEC;
        }
        // Car wakes and real resting lead-acid voltage is 12.6 V -> 12.5 V steady for 1 hour
        for (int i = 0; i < (60 * 4); i++) {
            assertNull("Must NOT false-trip healthy 12.5 V lead-acid battery",
                    guard.observe(t, i < 8 ? 12.6 : 12.5, 0, autoCfg));
            t += 15 * SEC;
        }
    }

    @Test
    public void upstream2807LfpLongPlateauTripsAt12_7After20Min() {
        Low12vGuard guard = new Low12vGuard();
        Low12vGuard.Config autoCfg = Low12vGuard.Config.DEFAULT;

        long t = 0L;
        // 2h at 13.3 V, then 1h at 13.2 V (confirms LFP via active drop >= 13.1 V), then 3.5h at 13.1 V
        for (int i = 0; i < (120 * 4); i++) {
            assertNull(guard.observe(t, 13.3, 0, autoCfg));
            t += 15 * SEC;
        }
        for (int i = 0; i < (60 * 4); i++) {
            assertNull(guard.observe(t, 13.2, 0, autoCfg));
            t += 15 * SEC;
        }
        assertTrue(guard.isLithium());
        for (int i = 0; i < (210 * 4); i++) {
            assertNull(guard.observe(t, 13.1, 0, autoCfg));
            t += 15 * SEC;
        }
        // Gradual drift 13.0 -> 12.9 -> 12.8 over 15 min, then rests at 12.7 V (> 6h uncharged)
        for (double stepV : new double[] {13.0, 12.9, 12.8}) {
            for (int i = 0; i < (5 * 4); i++) {
                assertNull(guard.observe(t, stepV, 0, autoCfg));
                t += 15 * SEC;
            }
        }
        String reason = null;
        for (int i = 0; i <= 85; i++) {
            reason = guard.observe(t, 12.7, 0, autoCfg);
            if (reason != null) break;
            t += 15 * SEC;
        }
        assertNotNull("Confirmed LFP resting at 12.7 V for 20 min after 6h must trip", reason);
        assertTrue(reason.contains("long plateau"));
    }

    @Test
    public void shortWakeDipUnder3MinDoesNotTrip() {
        Low12vGuard guard = new Low12vGuard();
        Low12vGuard.Config leadCfg = new Low12vGuard.Config(
                true, Low12vGuard.BatteryType.LEAD_ACID, 0.0, 0);

        long t = 0L;
        assertNull(guard.observe(t, 12.4, 0, leadCfg));
        t += 15 * SEC;
        // 2 minutes at 11.7 V (below 11.8 V slow cutoff, above 11.4 V fast floor)
        for (int i = 0; i < 8; i++) {
            assertNull(guard.observe(t, 11.7, 0, leadCfg));
            t += 15 * SEC;
        }
        // Recovers to 12.2 V
        assertNull(guard.observe(t, 12.2, 0, leadCfg));
    }

    @Test
    public void slowTrackLeadAcidAndLfpTripAfter3Min() {
        Low12vGuard leadGuard = new Low12vGuard();
        Low12vGuard.Config leadCfg = new Low12vGuard.Config(
                true, Low12vGuard.BatteryType.LEAD_ACID, 0.0, 0);
        long t = 0L;
        assertNull(leadGuard.observe(t, 12.3, 0, leadCfg));
        t += 15 * SEC;
        String leadTrip = null;
        for (int i = 0; i <= 15; i++) {
            leadTrip = leadGuard.observe(t, 11.8, 0, leadCfg);
            if (leadTrip != null) break;
            t += 15 * SEC;
        }
        assertNotNull(leadTrip);
        assertTrue(leadTrip.contains("11.8 V"));

        Low12vGuard lfpGuard = new Low12vGuard();
        Low12vGuard.Config lfpCfg = new Low12vGuard.Config(
                true, Low12vGuard.BatteryType.LFP, 0.0, 0);
        t = 0L;
        assertNull(lfpGuard.observe(t, 13.0, 0, lfpCfg));
        t += 15 * SEC;
        String lfpTrip = null;
        for (int i = 0; i <= 15; i++) {
            lfpTrip = lfpGuard.observe(t, 12.6, 0, lfpCfg);
            if (lfpTrip != null) break;
            t += 15 * SEC;
        }
        assertNotNull(lfpTrip);
        assertTrue(lfpTrip.contains("12.6 V"));
    }

    @Test
    public void manualCutoffClampsAndOverridesDefault() {
        assertEquals(11.5, Low12vGuard.Config.clampManualCutoffVolts(10.0), 0.001);
        assertEquals(12.9, Low12vGuard.Config.clampManualCutoffVolts(14.0), 0.001);
        assertEquals(0.0, Low12vGuard.Config.clampManualCutoffVolts(0.0), 0.001);

        Low12vGuard guard = new Low12vGuard();
        Low12vGuard.Config manualCfg = new Low12vGuard.Config(
                true, Low12vGuard.BatteryType.LEAD_ACID, 12.4, 0);
        long t = 0L;
        assertNull(guard.observe(t, 12.6, 0, manualCfg));
        t += 15 * SEC;
        String reason = null;
        for (int i = 0; i <= 15; i++) {
            reason = guard.observe(t, 12.4, 0, manualCfg);
            if (reason != null) break;
            t += 15 * SEC;
        }
        assertNotNull(reason);
        assertTrue(reason.contains("manual"));

        // Manual cutoff in AUTO mode must NOT be overridden at 12.2 V by likelyLithiumPlatform
        Low12vGuard autoManualGuard = new Low12vGuard();
        Low12vGuard.Config autoManualCfg = new Low12vGuard.Config(
                true, Low12vGuard.BatteryType.AUTO, 11.8, 0);
        t = 0L;
        for (int i = 0; i < (150 * 4); i++) {
            assertNull(autoManualGuard.observe(t, 13.0, null, autoManualCfg));
            t += 15 * SEC;
        }
        assertTrue(autoManualGuard.isLikelyLithiumPlatform());
        for (int i = 0; i < 20; i++) {
            assertNull("Manual 11.8 V cutoff must not be overridden at 12.2 V",
                    autoManualGuard.observe(t, 12.2, 0, autoManualCfg));
            t += 15 * SEC;
        }
    }

    @Test
    public void brokenSensorNeverPlausibleNeverTrips() {
        Low12vGuard guard = new Low12vGuard();
        Low12vGuard.Config leadCfg = new Low12vGuard.Config(
                true, Low12vGuard.BatteryType.LEAD_ACID, 0.0, 0);
        long t = 0L;
        for (int i = 0; i < 40; i++) {
            assertNull(guard.observe(t, 10.8, 0, leadCfg));
            t += 15 * SEC;
        }
    }

    @Test
    public void chargingResetsLowTrackers() {
        Low12vGuard guard = new Low12vGuard();
        Low12vGuard.Config leadCfg = new Low12vGuard.Config(
                true, Low12vGuard.BatteryType.LEAD_ACID, 0.0, 0);
        long t = 0L;
        assertNull(guard.observe(t, 12.3, 0, leadCfg));
        for (int i = 0; i < 10; i++) {
            t += 15 * SEC;
            assertNull(guard.observe(t, 11.7, 0, leadCfg));
        }
        // DC-DC turns on -> resets lowSince
        t += 15 * SEC;
        assertNull(guard.observe(t, 13.8, 2, leadCfg));
        // One more low reading right after cannot trip immediately
        t += 15 * SEC;
        assertNull(guard.observe(t, 11.7, 0, leadCfg));
    }

    @Test
    public void disabledGuardNeverTrips() {
        Low12vGuard guard = new Low12vGuard();
        Low12vGuard.Config disabledCfg = new Low12vGuard.Config(
                false, Low12vGuard.BatteryType.LFP, 0.0, 0);
        long t = 0L;
        assertNull(guard.observe(t, 13.0, 0, disabledCfg));
        for (int i = 0; i < 30; i++) {
            t += 15 * SEC;
            assertNull(guard.observe(t, 11.0, 0, disabledCfg));
        }
    }

    @Test
    public void maxParkedKeepAliveHoursFiresOnceWithoutVoltageReads() {
        Low12vGuard guard = new Low12vGuard();
        Low12vGuard.Config cfg = new Low12vGuard.Config(
                true, Low12vGuard.BatteryType.AUTO, 0.0, 12);
        assertNull(guard.checkMaxParkedDuration(0L, cfg));
        assertNull(guard.checkMaxParkedDuration(11 * HOUR + 59 * MIN, cfg));
        String why = guard.checkMaxParkedDuration(12 * HOUR, cfg);
        assertNotNull(why);
        assertTrue(why.contains("12 h"));
        // Latch: fires once per park
        assertNull(guard.checkMaxParkedDuration(13 * HOUR, cfg));
    }

    @Test
    public void parkedPowerPolicySuppressesIdleMcuRewakeOnlyWhenSurveillanceOffAndInternal() {
        assertTrue(ParkedPowerPolicy.shouldSuppressIdleMcuRewake(false, "INTERNAL"));
        assertTrue(ParkedPowerPolicy.shouldSuppressIdleMcuRewake(false, "internal"));
        assertTrue(ParkedPowerPolicy.shouldSuppressIdleMcuRewake(false, null));
        assertFalse(ParkedPowerPolicy.shouldSuppressIdleMcuRewake(true, "INTERNAL"));
        assertFalse(ParkedPowerPolicy.shouldSuppressIdleMcuRewake(false, "SD_CARD"));
        assertFalse(ParkedPowerPolicy.shouldSuppressIdleMcuRewake(false, "USB"));
    }
}
