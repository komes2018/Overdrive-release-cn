package com.overdrive.app.byd.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.overdrive.app.byd.cloud.crypto.BydCryptoUtils;
import com.overdrive.app.byd.routing.DrivingSafetyGuard;

import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Guards China BYD Cloud BrandFlag mapping, bare/nested remoteControl response
 * parsing, MQTT reconnect/re-auth hygiene, and door-lock readback wiring.
 */
public class ChinaCloudControlAndMqttContractTest {

    private static final String FIXTURE_AES_HEX = "01234567" + "89abcdef" + "01234567" + "89abcdef";

    @Test
    public void brandFlagMapsAllTargetBrandsAndDefaultsToDynasty() {
        assertEquals("dynasty", BydCloudConfig.cnBrandFlagForTargetBrand(null));
        assertEquals("dynasty", BydCloudConfig.cnBrandFlagForTargetBrand(""));
        assertEquals("dynasty", BydCloudConfig.cnBrandFlagForTargetBrand("1"));
        assertEquals("ocean", BydCloudConfig.cnBrandFlagForTargetBrand("2"));
        assertEquals("ocean", BydCloudConfig.cnBrandFlagForTargetBrand(" 2 "));
        assertEquals("denza", BydCloudConfig.cnBrandFlagForTargetBrand("3"));
        assertEquals("yangwang", BydCloudConfig.cnBrandFlagForTargetBrand("4"));
        assertEquals("fangchengbao", BydCloudConfig.cnBrandFlagForTargetBrand("5"));
        assertEquals("dynasty", BydCloudConfig.cnBrandFlagForTargetBrand("99"));
    }

    @Test
    public void bareRespondDataTextParsesPlainSerialAndRejectsJsonOrNull() {
        String plainSerial = BydCryptoUtils.aesEncryptHex("12345678", FIXTURE_AES_HEX);
        assertEquals("12345678", BydCloudClient.bareRespondDataText(plainSerial, FIXTURE_AES_HEX));

        String quotedSerial = BydCryptoUtils.aesEncryptHex("\"87654321\"", FIXTURE_AES_HEX);
        assertEquals("87654321", BydCloudClient.bareRespondDataText(quotedSerial, FIXTURE_AES_HEX));

        String jsonObject = BydCryptoUtils.aesEncryptHex("{\"requestSerial\":\"1\"}", FIXTURE_AES_HEX);
        assertNull(BydCloudClient.bareRespondDataText(jsonObject, FIXTURE_AES_HEX));

        String jsonArray = BydCryptoUtils.aesEncryptHex("[1,2]", FIXTURE_AES_HEX);
        assertNull(BydCloudClient.bareRespondDataText(jsonArray, FIXTURE_AES_HEX));

        String literalNull = BydCryptoUtils.aesEncryptHex("null", FIXTURE_AES_HEX);
        assertNull(BydCloudClient.bareRespondDataText(literalNull, FIXTURE_AES_HEX));

        String blank = BydCryptoUtils.aesEncryptHex("   ", FIXTURE_AES_HEX);
        assertNull(BydCloudClient.bareRespondDataText(blank, FIXTURE_AES_HEX));

        assertNull(BydCloudClient.bareRespondDataText("", FIXTURE_AES_HEX));
        assertNull(BydCloudClient.bareRespondDataText(null, FIXTURE_AES_HEX));
        assertNull(BydCloudClient.bareRespondDataText(plainSerial, null));
    }

    @Test
    public void remoteControlTerminalStateHandlesTopLevelNestedAndResFour() throws Exception {
        assertEquals(0, BydCloudClient.remoteControlTerminalState(null));
        assertEquals(0, BydCloudClient.remoteControlTerminalState(new JSONObject()));

        assertEquals(0, BydCloudClient.remoteControlTerminalState(new JSONObject().put("controlState", 0)));
        assertEquals(1, BydCloudClient.remoteControlTerminalState(new JSONObject().put("controlState", 1)));
        assertEquals(2, BydCloudClient.remoteControlTerminalState(new JSONObject().put("controlState", 2)));

        assertEquals(0, BydCloudClient.remoteControlTerminalState(new JSONObject().put("res", 1)));
        assertEquals(1, BydCloudClient.remoteControlTerminalState(new JSONObject().put("res", 2)));
        assertEquals(1, BydCloudClient.remoteControlTerminalState(new JSONObject().put("res", 4)));
        assertEquals(2, BydCloudClient.remoteControlTerminalState(new JSONObject().put("res", 3)));

        JSONObject nestedSuccess = new JSONObject()
                .put("respondData", new JSONObject().put("res", 4));
        assertEquals(1, BydCloudClient.remoteControlTerminalState(nestedSuccess));

        JSONObject nestedFailure = new JSONObject()
                .put("respondData", new JSONObject().put("controlState", 2));
        assertEquals(2, BydCloudClient.remoteControlTerminalState(nestedFailure));

        JSONObject nestedDataSuccess = new JSONObject()
                .put("data", new JSONObject().put("controlState", 1));
        assertEquals(1, BydCloudClient.remoteControlTerminalState(nestedDataSuccess));

        JSONObject nestedDataFailure = new JSONObject()
                .put("data", new JSONObject().put("res", 3));
        assertEquals(2, BydCloudClient.remoteControlTerminalState(nestedDataFailure));
    }

    @Test
    public void remoteControlResultInnerIncludesCommandTypeForChinaAndOverseas() throws Exception {
        JSONObject cnInner = BydCloudClient.populateRemoteControlResultInner(
                new JSONObject(), true, "TEST_VIN_CN", "12345678",
                "OPENDOOR", "PIN_HASH_PLACEHOLDER");
        assertEquals("TEST_VIN_CN", cnInner.getString("vin"));
        assertEquals("12345678", cnInner.getString("requestSerial"));
        assertEquals("OPENDOOR", cnInner.getString("commandType"));
        assertEquals("app", cnInner.getString("source"));
        assertEquals("3", cnInner.getString("tboxVersion"));
        assertFalse(cnInner.has("commandPwd"));

        JSONObject osInner = BydCloudClient.populateRemoteControlResultInner(
                new JSONObject(), false, "TEST_VIN_OS", "87654321",
                "LOCKDOOR", "PIN_HASH_PLACEHOLDER");
        assertEquals("TEST_VIN_OS", osInner.getString("vin"));
        assertEquals("87654321", osInner.getString("requestSerial"));
        assertEquals("LOCKDOOR", osInner.getString("commandType"));
        assertEquals("PIN_HASH_PLACEHOLDER", osInner.getString("commandPwd"));
        assertFalse(osInner.has("source"));
        assertFalse(osInner.has("tboxVersion"));
    }

    @Test
    public void mqttAuthFailureClassificationExcludesGenericDisconnect() {
        assertFalse(BydCloudMqttSubscriber.isGenuineAuthFailure(null));
        assertFalse(BydCloudMqttSubscriber.isGenuineAuthFailure(""));
        assertFalse(BydCloudMqttSubscriber.isGenuineAuthFailure("已断开连接"));
        assertFalse(BydCloudMqttSubscriber.isGenuineAuthFailure("Connection lost"));

        assertTrue(BydCloudMqttSubscriber.isGenuineAuthFailure("token expired"));
        assertTrue(BydCloudMqttSubscriber.isGenuineAuthFailure("Login failed: code=100"));
        assertTrue(BydCloudMqttSubscriber.isGenuineAuthFailure("HTTP 401 Unauthorized"));
        assertTrue(BydCloudMqttSubscriber.isGenuineAuthFailure("HTTP 403 Forbidden"));
        assertTrue(BydCloudMqttSubscriber.isGenuineAuthFailure("Not authorized to connect"));
    }

    @Test
    public void chinaRemoteCommandTypesPayloadsAndPowerOffSafetyGuardMatchOceanApk() throws Exception {
        assertEquals("CLOSEAIR", BydCloudClient.powerOffCommandType(true));
        assertEquals("TURNOFFENGINE", BydCloudClient.powerOffCommandType(false));
        assertEquals("TURNOFFAIR", BydCloudClient.climateOffCommandType(true));
        assertEquals("CLOSEAIR", BydCloudClient.climateOffCommandType(false));
        assertEquals("DOWNWINDOW", BydCloudClient.windowVentCommandType(true));
        assertEquals("OPENWINDOW", BydCloudClient.windowVentCommandType(false));
        assertEquals("WARMBATTERY", BydCloudClient.batteryHeatCommandType(true));
        assertEquals("BATTERYHEAT", BydCloudClient.batteryHeatCommandType(false));

        JSONObject cnHeatOn = BydCloudClient.batteryHeatParams(true, true);
        assertEquals(1, cnHeatOn.getInt("warmStat"));
        assertFalse(cnHeatOn.has("batteryHeatSwitch"));
        JSONObject cnHeatOff = BydCloudClient.batteryHeatParams(true, false);
        assertEquals(2, cnHeatOff.getInt("warmStat"));
        assertFalse(cnHeatOff.has("batteryHeatSwitch"));

        JSONObject osHeatOn = BydCloudClient.batteryHeatParams(false, true);
        assertEquals(1, osHeatOn.getInt("batteryHeatSwitch"));
        assertFalse(osHeatOn.has("warmStat"));
        JSONObject osHeatOff = BydCloudClient.batteryHeatParams(false, false);
        assertEquals(0, osHeatOff.getInt("batteryHeatSwitch"));
        assertFalse(osHeatOff.has("warmStat"));

        Method guardMethod = BydCloudClient.class.getDeclaredMethod(
                "drivingSafetyGuardForRemoteCommand", String.class);
        guardMethod.setAccessible(true);
        assertEquals(DrivingSafetyGuard.GUARD_VEHICLE_POWER,
                guardMethod.invoke(null, "CLOSEAIR"));
        assertEquals(DrivingSafetyGuard.GUARD_VEHICLE_POWER,
                guardMethod.invoke(null, "TURNOFFENGINE"));
        assertNull(guardMethod.invoke(null, "TURNOFFAIR"));
    }

    @Test
    public void smartChargeImmediateStartAndPollingMatchChinaAndOverseasContracts() throws Exception {
        JSONObject cnStartV1 = BydCloudClient.populateStartChargingNowInner(
                new JSONObject(), true, "CN_VIN", 0);
        assertEquals("CN_VIN", cnStartV1.getString("vin"));
        assertEquals("1", cnStartV1.getString("status"));
        assertEquals("0", cnStartV1.getString("version"));
        assertFalse(cnStartV1.has("timeZone"));

        JSONObject cnStartV2 = BydCloudClient.populateStartChargingNowInner(
                new JSONObject(), true, "CN_VIN", 1);
        assertEquals("1", cnStartV2.getString("version"));
        assertFalse(cnStartV2.has("timeZone"));

        JSONObject osStart = BydCloudClient.populateStartChargingNowInner(
                new JSONObject(), false, "OS_VIN", 0);
        assertEquals("OS_VIN", osStart.getString("vin"));
        assertEquals("1", osStart.getString("status"));
        assertEquals("", osStart.getString("timeZone"));
        assertFalse(osStart.has("version"));

        JSONObject cnPoll = BydCloudClient.populateSmartChargeResultInner(
                new JSONObject(), true, "CN_VIN", "uuid-123");
        assertEquals("CN_VIN", cnPoll.getString("vin"));
        assertEquals("uuid-123", cnPoll.getString("smartChargeUuid"));
        assertFalse(cnPoll.has("requestSerial"));

        JSONObject osPoll = BydCloudClient.populateSmartChargeResultInner(
                new JSONObject(), false, "OS_VIN", "serial-456");
        assertEquals("OS_VIN", osPoll.getString("vin"));
        assertEquals("serial-456", osPoll.getString("requestSerial"));
        assertFalse(osPoll.has("smartChargeUuid"));

        String cnUuidHex = BydCryptoUtils.aesEncryptHex(
                "{\"smartChargeUuid\":\"cn-u1\",\"requestSerial\":\"cn-rs\"}", FIXTURE_AES_HEX);
        assertEquals("cn-u1", BydCloudClient.extractSmartChargeToken(
                new JSONObject().put("respondData", cnUuidHex), FIXTURE_AES_HEX, true));
        assertEquals("cn-rs", BydCloudClient.extractSmartChargeToken(
                new JSONObject().put("respondData", cnUuidHex), FIXTURE_AES_HEX, false));

        String cnNestedHex = BydCryptoUtils.aesEncryptHex(
                "{\"data\":{\"smartChargeUUID\":\"nested-u2\"}}", FIXTURE_AES_HEX);
        assertEquals("nested-u2", BydCloudClient.extractSmartChargeToken(
                new JSONObject().put("respondData", cnNestedHex), FIXTURE_AES_HEX, true));

        String cnFallbackUuidHex = BydCryptoUtils.aesEncryptHex(
                "{\"uuid\":\"plain-u3\"}", FIXTURE_AES_HEX);
        assertEquals("plain-u3", BydCloudClient.extractSmartChargeToken(
                new JSONObject().put("respondData", cnFallbackUuidHex), FIXTURE_AES_HEX, true));

        String cnBareHex = BydCryptoUtils.aesEncryptHex("bare-token-9", FIXTURE_AES_HEX);
        assertEquals("bare-token-9", BydCloudClient.extractSmartChargeToken(
                new JSONObject().put("respondData", cnBareHex), FIXTURE_AES_HEX, true));
        assertNull(BydCloudClient.extractSmartChargeToken(
                new JSONObject().put("respondData", cnBareHex), FIXTURE_AES_HEX, false));

        assertEquals(0, BydCloudClient.smartChargeTerminalState(null, true));
        assertEquals(0, BydCloudClient.smartChargeTerminalState(new JSONObject().put("res", 0), true));
        assertEquals(0, BydCloudClient.smartChargeTerminalState(new JSONObject().put("smartChargeResult", 0), true));
        assertEquals(0, BydCloudClient.smartChargeTerminalState(new JSONObject().put("res", ""), true));
        assertEquals(0, BydCloudClient.smartChargeTerminalState(new JSONObject().put("res", "0"), true));
        assertEquals(0, BydCloudClient.smartChargeTerminalState(new JSONObject().put("smartChargeResult", "  "), true));
        assertEquals(0, BydCloudClient.smartChargeTerminalState(new JSONObject().put("res", 1), true));
        assertEquals(1, BydCloudClient.smartChargeTerminalState(new JSONObject().put("res", 2), true));
        assertEquals(1, BydCloudClient.smartChargeTerminalState(new JSONObject().put("res", "2"), true));
        assertEquals(1, BydCloudClient.smartChargeTerminalState(new JSONObject().put("res", 4), true));
        assertEquals(1, BydCloudClient.smartChargeTerminalState(new JSONObject().put("res", "4"), true));
        assertEquals(2, BydCloudClient.smartChargeTerminalState(new JSONObject().put("res", 0), false));
        assertEquals(2, BydCloudClient.smartChargeTerminalState(new JSONObject().put("res", 4), false));
        assertEquals(2, BydCloudClient.smartChargeTerminalState(new JSONObject().put("res", 3), true));
        assertEquals(1, BydCloudClient.smartChargeTerminalState(
                new JSONObject().put("data", new JSONObject().put("smartChargeResult", 2)), true));
        assertEquals(1, BydCloudClient.smartChargeTerminalState(
                new JSONObject().put("respondData", new JSONObject().put("res", 4)), true));
        assertEquals(2, BydCloudClient.smartChargeTerminalState(
                new JSONObject().put("respondData", new JSONObject().put("smartChargeResult", 3)), true));

        assertTrue(BydCloudClient.isImmediateChargeConfirmedByBmsTransition(9, 15));
        assertTrue(BydCloudClient.isImmediateChargeConfirmedByBmsTransition(9, 1));
        assertTrue(BydCloudClient.isImmediateChargeConfirmedByBmsTransition(15, 1));
        assertTrue(BydCloudClient.isImmediateChargeConfirmedByBmsTransition(0, 1));
        assertFalse(BydCloudClient.isImmediateChargeConfirmedByBmsTransition(9, 9));
        assertFalse(BydCloudClient.isImmediateChargeConfirmedByBmsTransition(15, 15));
        assertFalse(BydCloudClient.isImmediateChargeConfirmedByBmsTransition(1, 1));
        assertFalse(BydCloudClient.isImmediateChargeConfirmedByBmsTransition(9, Integer.MIN_VALUE));
        assertFalse(BydCloudClient.isImmediateChargeConfirmedByBmsTransition(9, -1));

        String client = read("app/src/main/java/com/overdrive/app/byd/cloud/BydCloudClient.java");
        assertTrue(client.contains("Thread.sleep(SMART_CHARGE_INITIAL_DELAY_MS);"));
        assertTrue(client.contains("clipForLog(redactVin(decoded).toString())"));
        assertTrue(client.contains("bmsBefore != BMS_STATE_CHARGING && liveBms == BMS_STATE_CHARGING"));

        String handler = read("app/src/main/java/com/overdrive/app/server/VehicleControlApiHandler.java");
        assertTrue(handler.contains("collector.triggerChargingStartRefresh(true);"));

        String collector = read("app/src/main/java/com/overdrive/app/byd/BydDataCollector.java");
        assertTrue(collector.contains("public synchronized void refreshChargingTelemetryNow()"));
        assertTrue(collector.contains("public void triggerChargingStartRefresh(boolean runImmediateSync)"));
    }

    @Test
    public void sourceContractsPinDynamicBrandFlagSerialPollingReconnectAndReadback()
            throws IOException {
        String transport = read("app/src/main/java/com/overdrive/app/byd/cloud/BydCloudTransport.java");
        assertTrue(transport.contains("BydCloudConfig.cnBrandFlagForTargetBrand("));
        assertFalse(transport.contains(".addHeader(\"BrandFlag\", BydCloudConfig.CN_BRAND_FLAG);"));

        String client = read("app/src/main/java/com/overdrive/app/byd/cloud/BydCloudClient.java");
        assertTrue(client.contains("new BydCloudTransport(config, codec, this::getTargetBrand)"));
        assertTrue(client.contains("if (cn) requestSerial = bareRespondDataText(respondData, env.contentKey);"));
        assertTrue(client.contains("boolean ownSerial = cn && (requestSerial == null || requestSerial.isEmpty());"));
        assertTrue(client.contains("populateRemoteControlResultInner("));
        assertTrue(client.contains("pollRemoteControlResult(vin, requestSerial, ownSerial, commandType, s)"));
        assertFalse(client.contains("boolean decryptFailed"));

        String subscriber = read("app/src/main/java/com/overdrive/app/byd/cloud/BydCloudMqttSubscriber.java");
        assertTrue(subscriber.contains("private ScheduledFuture<?> pendingReconnect")
                || subscriber.contains("private java.util.concurrent.ScheduledFuture<?> pendingReconnect"));
        assertTrue(subscriber.contains("boolean isAuthFailure = isGenuineAuthFailure(msg);"));
        assertTrue(subscriber.contains("if (running && !connecting.get() && mqttClient != null)"));
        assertTrue(subscriber.contains("if (!isConnected() && consecutiveFailures > 0)"));
        assertFalse(subscriber.contains("msg.contains(\"已断开连接\")"));
        assertFalse(subscriber.contains("consecutiveFailures >= 3 && isChina"));

        String collector = read("app/src/main/java/com/overdrive/app/byd/BydDataCollector.java");
        assertTrue(collector.contains("confirmLockLanded(before, this::readDoorLockState"));
        assertTrue(collector.contains("RemoteKeyControl.unlockConfirmed(context, this)"));

        String proximity = read("app/src/main/java/com/overdrive/app/server/RemoteAccessApiHandler.java");
        assertTrue(proximity.contains("new VehicleCommandRouter.LockCommand(false)"));
    }

    @Test
    public void climateOnCommandAndRouterWireChinaVsOverseasScale() throws IOException {
        assertTrue(new com.overdrive.app.byd.routing.VehicleCommandRouter.ClimateOnCommand(17, 10, true).hasCloudPath());
        assertTrue(new com.overdrive.app.byd.routing.VehicleCommandRouter.ClimateOnCommand(22, 10, true).hasCloudPath());
        assertTrue(new com.overdrive.app.byd.routing.VehicleCommandRouter.ClimateOnCommand(33, 10, true).hasCloudPath());
        assertFalse(new com.overdrive.app.byd.routing.VehicleCommandRouter.ClimateOnCommand(15, 10, true).hasCloudPath());
        assertFalse(new com.overdrive.app.byd.routing.VehicleCommandRouter.ClimateOnCommand(16, 10, true).hasCloudPath());

        assertTrue(new com.overdrive.app.byd.routing.VehicleCommandRouter.ClimateOnCommand(15, 10, false).hasCloudPath());
        assertTrue(new com.overdrive.app.byd.routing.VehicleCommandRouter.ClimateOnCommand(22, 10, false).hasCloudPath());
        assertTrue(new com.overdrive.app.byd.routing.VehicleCommandRouter.ClimateOnCommand(31, 10, false).hasCloudPath());
        assertFalse(new com.overdrive.app.byd.routing.VehicleCommandRouter.ClimateOnCommand(32, 10, false).hasCloudPath());
        assertFalse(new com.overdrive.app.byd.routing.VehicleCommandRouter.ClimateOnCommand(33, 10, false).hasCloudPath());

        String router = read("app/src/main/java/com/overdrive/app/byd/routing/VehicleCommandRouter.java");
        assertTrue(router.contains("BydCloudClient.climateStartParams(tempCelsius, remoteDurationMinutes, cn)"));
        assertTrue(router.contains("BydCloudClient.climateScheduleParams(mode, bookingId, bookingTimeSeconds,\n"
                + "                            tempCelsius, durationMinutes, cn)"));
        assertTrue(router.contains("boolean cn = client != null && client.isChinaRegion();"));
    }

    private static String read(String relativePath) throws IOException {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            Path direct = current.resolve(relativePath);
            if (Files.isRegularFile(direct)) {
                return new String(Files.readAllBytes(direct), StandardCharsets.UTF_8);
            }
            Path fromModule = current.resolve(relativePath.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) {
                return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
            }
            current = current.getParent();
        }
        throw new AssertionError("Could not locate " + relativePath);
    }
}
