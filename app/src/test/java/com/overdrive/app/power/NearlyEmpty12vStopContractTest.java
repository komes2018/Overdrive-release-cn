package com.overdrive.app.power;

import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;

/**
 * Contract test pinning the end-to-end 12 V / max-parked graceful park-end wiring across
 * AccSentryDaemon, CameraDaemon, SurveillanceIpcServer, WeComSink, and SurveillanceApiHandler.
 */
public class NearlyEmpty12vStopContractTest {

    @Test
    public void accSentryDaemonWiresVoltageProbeAndIdleSuppression() throws IOException {
        String src = read("app/src/main/java/com/overdrive/app/daemon/AccSentryDaemon.java");
        assertTrue(src.contains("ParkedVoltageProbe.start("));
        assertTrue(src.contains("endParkForNearlyEmpty12v("));
        assertTrue(src.contains("endParkForMaxParkedDuration("));
        assertTrue(src.contains("isParkEndedAfterSwitchOff()"));
        assertTrue(src.contains("releaseHoldsOfEndedPark("));
        assertTrue(src.contains("ParkedPowerPolicy.shouldSuppressIdleMcuRewake("));
    }

    @Test
    public void cameraDaemonAndIpcWirePowerNoticeAndOneShotParkEnd() throws IOException {
        String cam = read("app/src/main/java/com/overdrive/app/daemon/CameraDaemon.java");
        assertTrue(cam.contains("public static void endParkOnceLatched()"));
        String ipc = read("app/src/main/java/com/overdrive/app/server/SurveillanceIpcServer.java");
        assertTrue(ipc.contains("case \"POWER_NOTICE\":"));
        assertTrue(ipc.contains("CameraDaemon.endParkOnceLatched()"));
    }

    @Test
    public void weComSinkKeepsPowerNoticesDurable() throws IOException {
        String sink = read("app/src/main/java/com/overdrive/app/notifications/sinks/WeComSink.java");
        assertTrue(sink.contains("vehicle.power."));
    }

    @Test
    public void surveillanceApiExposesDecoupled12vAndMaxParkedSettings() throws IOException {
        String api = read("app/src/main/java/com/overdrive/app/server/SurveillanceApiHandler.java");
        assertTrue(api.contains("\"low12vEnabled\""));
        assertTrue(api.contains("\"low12vBatteryType\""));
        assertTrue(api.contains("\"low12vCutoffVolts\""));
        assertTrue(api.contains("\"maxParkedKeepAliveHours\""));
    }

    private static String read(String relative) throws IOException {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            Path p = current.resolve(relative);
            if (Files.isRegularFile(p)) {
                return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
            }
            Path m = current.resolve(relative.replaceFirst("^app/", ""));
            if (Files.isRegularFile(m)) {
                return new String(Files.readAllBytes(m), StandardCharsets.UTF_8);
            }
            current = current.getParent();
        }
        throw new AssertionError("File not found: " + relative);
    }
}
