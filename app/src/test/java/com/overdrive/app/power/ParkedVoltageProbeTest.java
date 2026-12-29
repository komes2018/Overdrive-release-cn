package com.overdrive.app.power;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

public class ParkedVoltageProbeTest {

    @Test
    public void watchRetriesCallbackUntilAccepted() {
        AtomicReference<Double> voltage = new AtomicReference<>(12.5);
        AtomicInteger attempts = new AtomicInteger(0);
        AtomicReference<String> delivered = new AtomicReference<>();

        Low12vGuard.Config cfg = new Low12vGuard.Config(
                true, Low12vGuard.BatteryType.LEAD_ACID, 0.0, 0);
        ParkedVoltageProbe.Watch watch = new ParkedVoltageProbe.Watch(
                voltage::get,
                () -> 0,
                () -> cfg,
                why -> {
                    if (attempts.incrementAndGet() == 1) return false; // retry next tick
                    delivered.set(why);
                    return true;
                },
                why -> true
        );

        long t = 0L;
        watch.tick(t);
        voltage.set(11.2); // below fast floor (11.4 V)
        for (int i = 0; i < 6; i++) {
            t += 15_000L;
            watch.tick(t);
        }
        assertEquals(2, attempts.get());
        assertTrue(delivered.get() != null && delivered.get().contains("11.2 V"));
    }

    @Test
    public void watchEnforcesMaxParkedDurationEvenWhenVoltageUnavailable() {
        AtomicReference<String> delivered = new AtomicReference<>();
        Low12vGuard.Config cfg = new Low12vGuard.Config(
                true, Low12vGuard.BatteryType.AUTO, 0.0, 8);
        ParkedVoltageProbe.Watch watch = new ParkedVoltageProbe.Watch(
                () -> null,
                () -> null,
                () -> cfg,
                why -> true,
                why -> {
                    delivered.set(why);
                    return true;
                }
        );

        watch.tick(0L);
        watch.tick(7 * 3_600_000L);
        assertEquals(null, delivered.get());
        watch.tick(8 * 3_600_000L);
        assertTrue(delivered.get() != null && delivered.get().contains("8 h"));
    }

    @Test
    public void samplerFormatsValuesAndTracksCarStaleness() {
        AtomicReference<Object> car = new AtomicReference<>(12.8);
        ParkedVoltageProbe.Sampler sampler = new ParkedVoltageProbe.Sampler(
                Arrays.asList(
                        new ParkedVoltageProbe.Source(ParkedVoltageProbe.CAR_SOURCE, car::get),
                        new ParkedVoltageProbe.Source("missing", () -> null),
                        new ParkedVoltageProbe.Source("boom", () -> {
                            throw new IllegalStateException("nope");
                        })
                ),
                String::valueOf
        );

        String line1 = sampler.sample(0L, 0L);
        assertTrue(line1.contains("car=12.8"));
        assertTrue(line1.contains("missing=n/a"));
        assertTrue(line1.contains("boom=err:IllegalStateException"));
        assertTrue(line1.contains("carSameMin=0"));

        String line2 = sampler.sample(10 * 60_000L, 0L);
        assertTrue(line2.contains("carSameMin=10"));

        car.set(12.7);
        String line3 = sampler.sample(15 * 60_000L, 0L);
        assertTrue(line3.contains("carSameMin=0"));
    }
}
