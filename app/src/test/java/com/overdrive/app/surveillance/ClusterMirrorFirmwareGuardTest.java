package com.overdrive.app.surveillance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Guards China DiLink 4 SurfaceFlinger async-reset detection (#2781 / #2784). */
public class ClusterMirrorFirmwareGuardTest {
    private static final String LINE = "[%s] XDJA reset setAsyncMode: async = %d";

    @Test
    public void detectsKnownChinaDilink4LibrarySignature() throws IOException {
        assertTrue(resets(filled(5_000) + LINE + filled(900)));
        // DiLink 3 libgui contains setAsyncMode and xdja strings separately without resetting async mode.
        assertFalse(resets(filled(3_000) + "setAsyncMode: transaction failed.\0xdja.sf.disp.init\0" + filled(3_000)));
        assertFalse(resets(""));
    }

    @Test
    public void detectsSignatureAcrossChunkBoundariesAndEdges() throws IOException {
        for (int before = ClusterMirrorFirmwareGuard.PIECE - 60;
             before < ClusterMirrorFirmwareGuard.PIECE + 4; before++) {
            assertTrue("after " + before + " bytes", resets(filled(before) + LINE + filled(10)));
        }
        assertTrue(resets(LINE));
        assertTrue(resets(filled(2 * ClusterMirrorFirmwareGuard.PIECE - LINE.length()) + LINE));
    }

    @Test
    public void onlyBlocksAffectedSdkAndHonorsPropertyOverrides() {
        assertFalse(ClusterMirrorFirmwareGuard.isDirectBlocked(ClusterMirrorFirmwareGuard.MODE_AUTO, 29, false));
        assertTrue(ClusterMirrorFirmwareGuard.isDirectBlocked(ClusterMirrorFirmwareGuard.MODE_AUTO, 29, true));
        assertTrue(ClusterMirrorFirmwareGuard.isDirectBlocked(ClusterMirrorFirmwareGuard.MODE_AUTO, 30, true));
        // Android 12+ moves BufferQueues out of SurfaceFlinger.
        assertFalse(ClusterMirrorFirmwareGuard.isDirectBlocked(ClusterMirrorFirmwareGuard.MODE_AUTO, 31, true));
        // Explicit property overrides take precedence.
        assertTrue(ClusterMirrorFirmwareGuard.isDirectBlocked(ClusterMirrorFirmwareGuard.MODE_COPY, 33, false));
        assertFalse(ClusterMirrorFirmwareGuard.isDirectBlocked(ClusterMirrorFirmwareGuard.MODE_STRAIGHT, 29, true));

        assertEquals(ClusterMirrorFirmwareGuard.MODE_AUTO, ClusterMirrorFirmwareGuard.mode(null));
        assertEquals(ClusterMirrorFirmwareGuard.MODE_AUTO, ClusterMirrorFirmwareGuard.mode("whatever"));
        assertEquals(ClusterMirrorFirmwareGuard.MODE_COPY, ClusterMirrorFirmwareGuard.mode(" Copy "));
        assertEquals(ClusterMirrorFirmwareGuard.MODE_STRAIGHT, ClusterMirrorFirmwareGuard.mode("straight"));
    }

    private static boolean resets(String library) throws IOException {
        return ClusterMirrorFirmwareGuard.holds(
                new ByteArrayInputStream(library.getBytes(StandardCharsets.ISO_8859_1)),
                ClusterMirrorFirmwareGuard.MARK);
    }

    private static String filled(int n) {
        StringBuilder b = new StringBuilder(n);
        while (b.length() < n) b.append("XDJA reset setAsync\0");
        return b.substring(0, n);
    }
}
