package com.overdrive.app.streaming;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.java_websocket.WebSocket;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Behavioral JVM tests for {@link WebSocketStreamServer}:
 * - SPS/PPS caching preserves caller ByteBuffer positions.
 * - Client lifecycle (onOpen / onClose / keyframe request hook / shutdown admission guard).
 * - Shutdown clears clients, cached codec headers, and rejects late onOpen admissions.
 */
public class WebSocketStreamServerBehaviorTest {

    private static WebSocket fakeSocket(AtomicBoolean open, List<byte[]> sent, AtomicBoolean closed) {
        return (WebSocket) Proxy.newProxyInstance(
                WebSocket.class.getClassLoader(),
                new Class<?>[] { WebSocket.class },
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("isOpen".equals(name)) return open.get();
                    if ("send".equals(name) && args != null && args.length == 1 && args[0] instanceof ByteBuffer) {
                        ByteBuffer bb = ((ByteBuffer) args[0]).duplicate();
                        byte[] copy = new byte[bb.remaining()];
                        bb.get(copy);
                        sent.add(copy);
                        return null;
                    }
                    if ("close".equals(name)) {
                        open.set(false);
                        closed.set(true);
                        return null;
                    }
                    if ("hasBufferedData".equals(name)) return false;
                    if ("isFlushAndClose".equals(name) || "isClosing".equals(name) || "isClosed".equals(name)) return !open.get();
                    if ("hashCode".equals(name)) return System.identityHashCode(proxy);
                    if ("equals".equals(name)) return proxy == args[0];
                    if ("toString".equals(name)) return "FakeWebSocket";
                    return null;
                });
    }

    @Test
    public void onSpsPpsCachesConcatenatedHeadersWithoutMutatingCallerBuffers() {
        WebSocketStreamServer server = new WebSocketStreamServer(0);
        try {
            byte[] spsBytes = new byte[] { 0, 0, 0, 1, 0x67, 0x42 };
            byte[] ppsBytes = new byte[] { 0, 0, 0, 1, 0x68, 0x1E };
            ByteBuffer sps = ByteBuffer.wrap(spsBytes);
            ByteBuffer pps = ByteBuffer.wrap(ppsBytes);

            server.onSpsPps(sps, pps);

            assertEquals("SPS caller position must remain untouched", 0, sps.position());
            assertEquals("PPS caller position must remain untouched", 0, pps.position());
            byte[] cached = server.getCachedSpsPps();
            assertNotNull(cached);
            assertArrayEquals(new byte[] { 0, 0, 0, 1, 0x67, 0x42, 0, 0, 0, 1, 0x68, 0x1E }, cached);
        } finally {
            server.shutdown();
        }
    }

    @Test
    public void clientAdmissionReplaysSpsPpsAndKeyframeHookFiresOnlyForActiveClients() {
        WebSocketStreamServer server = new WebSocketStreamServer(0);
        AtomicInteger keyframeHooks = new AtomicInteger(0);
        server.setKeyframeRequestHook(keyframeHooks::incrementAndGet);
        try {
            byte[] sps = new byte[] { 0, 0, 0, 1, 0x67, 0x42 };
            byte[] pps = new byte[] { 0, 0, 0, 1, 0x68, 0x1E };
            server.onSpsPps(ByteBuffer.wrap(sps), ByteBuffer.wrap(pps));

            AtomicBoolean open = new AtomicBoolean(true);
            AtomicBoolean closed = new AtomicBoolean(false);
            List<byte[]> sent = new ArrayList<>();
            WebSocket client = fakeSocket(open, sent, closed);

            assertFalse(server.hasClients());
            server.onOpen(client, null);
            assertTrue(server.hasClients());
            assertTrue(server.hasActiveClients());
            assertEquals(1, server.getClientCount());
            assertEquals("onOpen must replay cached SPS/PPS", 1, sent.size());
            assertEquals(sps.length + pps.length, sent.get(0).length);

            // Keyframe request replays cached SPS/PPS and invokes encoder IDR hook
            server.onMessage(client, "keyframe");
            assertEquals(2, sent.size());
            assertEquals(1, keyframeHooks.get());

            // Non-keyframe messages are ignored cleanly
            server.onMessage(client, "noop");
            assertEquals(1, keyframeHooks.get());

            // Close removes client cleanly and ignores subsequent keyframe requests
            server.onClose(client, 1000, "done", true);
            assertFalse(server.hasClients());
            assertEquals(0, server.getClientCount());
            server.onMessage(client, "keyframe");
            assertEquals(1, keyframeHooks.get());
        } finally {
            server.shutdown();
        }
    }

    @Test
    public void shutdownClearsStateAndRejectsLateClientAdmission() {
        WebSocketStreamServer server = new WebSocketStreamServer(0);
        byte[] sps = new byte[] { 0, 0, 0, 1, 0x67, 0x42 };
        byte[] pps = new byte[] { 0, 0, 0, 1, 0x68, 0x1E };
        server.onSpsPps(ByteBuffer.wrap(sps), ByteBuffer.wrap(pps));

        server.shutdown();
        assertNull("shutdown must clear cached SPS/PPS", server.getCachedSpsPps());
        assertFalse(server.hasClients());

        AtomicBoolean open = new AtomicBoolean(true);
        AtomicBoolean closed = new AtomicBoolean(false);
        List<byte[]> sent = new ArrayList<>();
        WebSocket lateClient = fakeSocket(open, sent, closed);

        server.onOpen(lateClient, null);
        assertTrue("late client after shutdown must be closed immediately", closed.get());
        assertEquals(0, server.getClientCount());
        assertTrue(sent.isEmpty());
    }
}
