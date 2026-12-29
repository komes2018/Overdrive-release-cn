package com.overdrive.app.byd.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.overdrive.app.byd.cloud.crypto.BydCryptoUtils;

import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Guards China BYD Cloud BrandFlag mapping, bare/nested remoteControl response
 * parsing, MQTT reconnect/re-auth hygiene, and door-lock readback wiring.
 */
public class ChinaCloudControlAndMqttContractTest {

    private static final String TEST_CONTENT_KEY = "0123456789abcdef0123456789abcdef";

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
        String plainSerial = BydCryptoUtils.aesEncryptHex("12345678", TEST_CONTENT_KEY);
        assertEquals("12345678", BydCloudClient.bareRespondDataText(plainSerial, TEST_CONTENT_KEY));

        String quotedSerial = BydCryptoUtils.aesEncryptHex("\"87654321\"", TEST_CONTENT_KEY);
        assertEquals("87654321", BydCloudClient.bareRespondDataText(quotedSerial, TEST_CONTENT_KEY));

        String jsonObject = BydCryptoUtils.aesEncryptHex("{\"requestSerial\":\"1\"}", TEST_CONTENT_KEY);
        assertNull(BydCloudClient.bareRespondDataText(jsonObject, TEST_CONTENT_KEY));

        String jsonArray = BydCryptoUtils.aesEncryptHex("[1,2]", TEST_CONTENT_KEY);
        assertNull(BydCloudClient.bareRespondDataText(jsonArray, TEST_CONTENT_KEY));

        String literalNull = BydCryptoUtils.aesEncryptHex("null", TEST_CONTENT_KEY);
        assertNull(BydCloudClient.bareRespondDataText(literalNull, TEST_CONTENT_KEY));

        String blank = BydCryptoUtils.aesEncryptHex("   ", TEST_CONTENT_KEY);
        assertNull(BydCloudClient.bareRespondDataText(blank, TEST_CONTENT_KEY));

        assertNull(BydCloudClient.bareRespondDataText("", TEST_CONTENT_KEY));
        assertNull(BydCloudClient.bareRespondDataText(null, TEST_CONTENT_KEY));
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
    public void sourceContractsPinDynamicBrandFlagSerialPollingReconnectAndReadback()
            throws IOException {
        String transport = read("app/src/main/java/com/overdrive/app/byd/cloud/BydCloudTransport.java");
        assertTrue(transport.contains("BydCloudConfig.cnBrandFlagForTargetBrand("));
        assertFalse(transport.contains(".addHeader(\"BrandFlag\", BydCloudConfig.CN_BRAND_FLAG);"));

        String client = read("app/src/main/java/com/overdrive/app/byd/cloud/BydCloudClient.java");
        assertTrue(client.contains("new BydCloudTransport(config, codec, this::getTargetBrand)"));
        assertTrue(client.contains("if (cn) requestSerial = bareRespondDataText(respondData, env.contentKey);"));
        assertTrue(client.contains("boolean ownSerial = cn && (requestSerial == null || requestSerial.isEmpty());"));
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
