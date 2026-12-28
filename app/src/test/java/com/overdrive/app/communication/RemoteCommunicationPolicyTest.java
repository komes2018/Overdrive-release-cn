package com.overdrive.app.communication;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RemoteCommunicationPolicyTest {

    @Test
    public void enforcesHardVoiceLimits() {
        assertFalse(RemoteCommunicationPolicy.shouldStopForLimit(29_999L));
        assertTrue(RemoteCommunicationPolicy.shouldStopForLimit(30_000L));
        assertFalse(RemoteCommunicationPolicy.shouldStopForInactivity(2_999L));
        assertTrue(RemoteCommunicationPolicy.shouldStopForInactivity(3_000L));
    }

    @Test
    public void validatesTheTwoHundredCharacterMessageLimit() {
        assertEquals("Message is required",
                RemoteCommunicationPolicy.validateMessage("   "));
        assertNull(RemoteCommunicationPolicy.validateMessage(repeat('a', 200)));
        assertEquals("Message must be 200 characters or fewer",
                RemoteCommunicationPolicy.validateMessage(repeat('a', 201)));
    }

    @Test
    public void dialogsAreDowngradedUnlessTheVehicleIsParked() {
        assertEquals("dialog",
                RemoteCommunicationPolicy.effectiveKind("dialog", true));
        assertEquals("toast",
                RemoteCommunicationPolicy.effectiveKind("dialog", false));
        assertEquals("toast",
                RemoteCommunicationPolicy.effectiveKind("unknown", true));
    }

    @Test
    public void normalizesAndGatesFullscreenShoutKinds() {
        assertEquals("fullscreen", RemoteCommunicationPolicy.normalizeKind("fullscreen"));
        assertEquals("fullscreen", RemoteCommunicationPolicy.normalizeKind(" BANNER "));
        assertEquals("fullscreen", RemoteCommunicationPolicy.normalizeKind("Shout"));
        assertEquals("fullscreen", RemoteCommunicationPolicy.effectiveKind("fullscreen", true));
        assertEquals("toast", RemoteCommunicationPolicy.effectiveKind("fullscreen", false));
        assertEquals("toast", RemoteCommunicationPolicy.effectiveKind("banner", false));
    }

    @Test
    public void clampsFullscreenAndAccOffTimeouts() {
        assertEquals(0, RemoteCommunicationPolicy.normalizeFullscreenTimeoutSec(0, true, "short"));
        assertEquals(0, RemoteCommunicationPolicy.normalizeFullscreenTimeoutSec(-5, true, "short"));
        assertEquals(10, RemoteCommunicationPolicy.normalizeFullscreenTimeoutSec(5, true, "long"));
        assertEquals(3600, RemoteCommunicationPolicy.normalizeFullscreenTimeoutSec(9999, true, "long"));
        assertEquals(60, RemoteCommunicationPolicy.normalizeFullscreenTimeoutSec(0, false, "short"));
        assertEquals(0, RemoteCommunicationPolicy.normalizeFullscreenTimeoutSec(0, false, "long"));
        assertEquals(0, RemoteCommunicationPolicy.normalizeFullscreenTimeoutSec(0, false, ""));
        assertEquals(600, RemoteCommunicationPolicy.effectiveAccOffTimeoutSec(0));
        assertEquals(600, RemoteCommunicationPolicy.effectiveAccOffTimeoutSec(1800));
        assertEquals(10, RemoteCommunicationPolicy.effectiveAccOffTimeoutSec(3));
        assertEquals(180, RemoteCommunicationPolicy.effectiveAccOffTimeoutSec(180));
    }

    @Test
    public void normalizesMessageOptionsAndOutputLevel() {
        assertEquals("alert",
                RemoteCommunicationPolicy.normalizeSeverity("danger"));
        assertEquals("info",
                RemoteCommunicationPolicy.normalizeSeverity("other"));
        assertEquals("bottom",
                RemoteCommunicationPolicy.normalizePosition("other"));
        assertEquals("long",
                RemoteCommunicationPolicy.normalizeDuration("LONG"));
        assertEquals(0, RemoteCommunicationPolicy.clampOutputLevel(-1));
        assertEquals(100, RemoteCommunicationPolicy.clampOutputLevel(101));
        assertEquals(100,
                RemoteCommunicationPolicy.effectiveOutputLevel(false, 25));
        assertEquals(25,
                RemoteCommunicationPolicy.effectiveOutputLevel(true, 25));
    }

    private static String repeat(char value, int count) {
        StringBuilder result = new StringBuilder(count);
        for (int i = 0; i < count; i++) result.append(value);
        return result.toString();
    }
}
