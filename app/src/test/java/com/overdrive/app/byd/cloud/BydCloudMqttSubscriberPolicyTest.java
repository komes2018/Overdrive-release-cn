package com.overdrive.app.byd.cloud;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.eclipse.paho.mqttv5.client.MqttClientException;
import org.eclipse.paho.mqttv5.common.MqttException;
import org.junit.Test;

import java.io.EOFException;
import java.io.IOException;
import java.net.SocketTimeoutException;

/**
 * Behavioral tests for {@link BydCloudMqttSubscriber}'s pure failure-classification helpers.
 * These classifiers prevent EMQ re-login storms on transient transport failures while ensuring
 * genuine auth rejections still trigger credential refresh.
 */
public class BydCloudMqttSubscriberPolicyTest {

    @Test
    public void identifiesGenuineAuthFailuresAccurately() {
        assertTrue(BydCloudMqttSubscriber.isGenuineAuthFailure("Session token expired"));
        assertTrue(BydCloudMqttSubscriber.isGenuineAuthFailure("Login failed: invalid password"));
        assertTrue(BydCloudMqttSubscriber.isGenuineAuthFailure("HTTP 401 Unauthorized"));
        assertTrue(BydCloudMqttSubscriber.isGenuineAuthFailure("HTTP 403 Forbidden"));
        assertTrue(BydCloudMqttSubscriber.isGenuineAuthFailure("CONNACK: Not authorized"));

        assertFalse(BydCloudMqttSubscriber.isGenuineAuthFailure(null));
        assertFalse(BydCloudMqttSubscriber.isGenuineAuthFailure(""));
        assertFalse(BydCloudMqttSubscriber.isGenuineAuthFailure("Connection reset by peer"));
        assertFalse(BydCloudMqttSubscriber.isGenuineAuthFailure("HTTP 502 Bad Gateway"));
        assertFalse(BydCloudMqttSubscriber.isGenuineAuthFailure("Read timed out"));
    }

    @Test
    public void distinguishesTransportErrorsFromConnackAuthRejections() {
        assertTrue(BydCloudMqttSubscriber.isTransportLevelConnectFailure(new SocketTimeoutException("connect timed out")));
        assertTrue(BydCloudMqttSubscriber.isTransportLevelConnectFailure(new EOFException("closed")));
        assertTrue(BydCloudMqttSubscriber.isTransportLevelConnectFailure(
                new RuntimeException("outer", new IOException("tls reset"))));
        assertTrue(BydCloudMqttSubscriber.isTransportLevelConnectFailure(
                new MqttException(MqttClientException.REASON_CODE_CLIENT_TIMEOUT)));
        assertTrue(BydCloudMqttSubscriber.isTransportLevelConnectFailure(
                new MqttException(MqttClientException.REASON_CODE_SERVER_CONNECT_ERROR)));
        assertTrue(BydCloudMqttSubscriber.isTransportLevelConnectFailure(
                new MqttException(MqttClientException.REASON_CODE_CONNECTION_LOST)));

        // Protocol/auth rejections must NOT burn a second route connect attempt.
        assertFalse(BydCloudMqttSubscriber.isTransportLevelConnectFailure(null));
        assertFalse(BydCloudMqttSubscriber.isTransportLevelConnectFailure(new IllegalStateException("bad state")));
        assertFalse(BydCloudMqttSubscriber.isTransportLevelConnectFailure(
                new MqttException(MqttClientException.REASON_CODE_NOT_AUTHORIZED)));
        assertFalse(BydCloudMqttSubscriber.isTransportLevelConnectFailure(
                new MqttException(MqttClientException.REASON_CODE_FAILED_AUTHENTICATION)));
    }

    @Test
    public void transportChainInspectionStopsAtBoundedDepth() {
        Throwable chain = new IOException("root io");
        for (int i = 0; i < 10; i++) {
            chain = new RuntimeException("wrap-" + i, chain);
        }
        assertFalse("Cause chain deeper than 8 wrappers must stop cleanly",
                BydCloudMqttSubscriber.isTransportLevelConnectFailure(chain));
    }
}
