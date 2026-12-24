package com.overdrive.app.daemon;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

/** Guards SentryDaemon control-socket cleanup on success, error, and timeout (upstream #2490). */
public class SentryControlSocketTest {

    private static final class FakeSocket extends Socket {
        private final InputStream in;
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private final boolean throwOnRead;
        private boolean closed;

        FakeSocket(String response, boolean throwOnRead) {
            this.in = new ByteArrayInputStream(
                    (response == null ? "" : response + "\n").getBytes(StandardCharsets.UTF_8));
            this.throwOnRead = throwOnRead;
        }

        @Override public void setSoTimeout(int timeout) {}

        @Override public OutputStream getOutputStream() { return out; }

        @Override public InputStream getInputStream() {
            if (throwOnRead) {
                return new InputStream() {
                    @Override public int read() throws IOException {
                        throw new java.net.SocketTimeoutException("timed out");
                    }
                };
            }
            return in;
        }

        @Override public synchronized void close() { closed = true; }

        boolean wasClosed() { return closed; }

        String sentCommand() throws IOException {
            BufferedReader br = new BufferedReader(new InputStreamReader(
                    new ByteArrayInputStream(out.toByteArray()), StandardCharsets.UTF_8));
            return br.readLine();
        }
    }

    @Test
    public void pingControlSocketAcceptsExactPongAndCloses() throws Exception {
        FakeSocket socket = new FakeSocket("OK:PONG", false);
        assertTrue(SentryDaemon.pingControlSocket(socket));
        assertTrue(socket.wasClosed());
        assertTrue("PING".equals(socket.sentCommand()));
    }

    @Test
    public void pingControlSocketRejectsNonExactReplyAndCloses() {
        FakeSocket socket = new FakeSocket("ERROR:PONG", false);
        assertFalse(SentryDaemon.pingControlSocket(socket));
        assertTrue(socket.wasClosed());
    }

    @Test
    public void pingControlSocketClosesOnTimeoutFailure() {
        FakeSocket socket = new FakeSocket(null, true);
        assertFalse(SentryDaemon.pingControlSocket(socket));
        assertTrue(socket.wasClosed());
    }
}
