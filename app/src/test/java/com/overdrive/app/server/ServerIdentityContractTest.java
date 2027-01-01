package com.overdrive.app.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;

import org.json.JSONObject;
import org.junit.Test;

public class ServerIdentityContractTest {
    @Test
    public void appendToEmitsOverdriveCnV52Identity() throws Exception {
        JSONObject obj = new JSONObject();
        ServerIdentity.appendTo(obj);
        assertEquals("overdrive-cn", obj.getString("edition"));
        assertEquals(2, obj.getInt("companionProtocol"));
    }

    @Test
    public void preAuthAndSessionProofsAreDomainSeparatedAndBindJwtAndDevice() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = kpg.generateKeyPair();
        byte[] privDer = kp.getPrivate().getEncoded();

        String nonce = "0123456789abcdef0123456789ABCDEF";
        String jwtA = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJCWUQtQ0FSLTAxIn0.sigA";
        String jwtB = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJCWUQtQ0FSLTAxIn0.sigB";

        JSONObject preAuthProof = ServerIdentity.buildPreAuthProof("BYD-CAR-01", nonce, "k1", privDer);
        assertNotNull(preAuthProof);
        assertEquals("ES256-DER", preAuthProof.getString("alg"));
        assertEquals("preauth", preAuthProof.getString("scope"));
        assertEquals("k1", preAuthProof.getString("keyId"));
        assertEquals("BYD-CAR-01", preAuthProof.getString("deviceId"));
        assertEquals(nonce.toLowerCase(), preAuthProof.getString("nonce"));

        String preAuthCanonical = ServerIdentity.buildPreAuthCanonicalMessage(
            ServerIdentity.EDITION,
            ServerIdentity.COMPANION_PROTOCOL,
            "k1",
            "BYD-CAR-01",
            nonce
        );
        assertTrue(verifyDer(kp, preAuthCanonical, preAuthProof.getString("signature")));

        // Cross-scope oracle defense: preauth proof MUST NOT verify as session proof.
        String sessionCanonicalNoJwt = ServerIdentity.buildSessionCanonicalMessage(
            ServerIdentity.EDITION,
            ServerIdentity.COMPANION_PROTOCOL,
            "k1",
            "BYD-CAR-01",
            ServerIdentity.NO_JWT_SESSION_TAG,
            nonce
        );
        assertFalse(verifyDer(kp, sessionCanonicalNoJwt, preAuthProof.getString("signature")));

        // Session proof binds exact JWT hash prefix.
        JSONObject sessionProof = ServerIdentity.buildSessionProof("BYD-CAR-01", jwtA, nonce, "k1", privDer);
        assertNotNull(sessionProof);
        assertEquals("ES256-DER", sessionProof.getString("alg"));
        assertEquals("session", sessionProof.getString("scope"));
        assertEquals("BYD-CAR-01", sessionProof.getString("deviceId"));

        String sessionCanonicalA = ServerIdentity.buildSessionCanonicalMessage(
            ServerIdentity.EDITION,
            ServerIdentity.COMPANION_PROTOCOL,
            "k1",
            "BYD-CAR-01",
            ServerIdentity.jwtHashPrefix(jwtA),
            nonce
        );
        String sessionCanonicalB = ServerIdentity.buildSessionCanonicalMessage(
            ServerIdentity.EDITION,
            ServerIdentity.COMPANION_PROTOCOL,
            "k1",
            "BYD-CAR-01",
            ServerIdentity.jwtHashPrefix(jwtB),
            nonce
        );
        assertTrue(verifyDer(kp, sessionCanonicalA, sessionProof.getString("signature")));
        assertFalse(verifyDer(kp, sessionCanonicalB, sessionProof.getString("signature")));
        assertFalse(verifyDer(kp, preAuthCanonical, sessionProof.getString("signature")));

        // Null/blank JWT uses NO_JWT_SESSION_TAG.
        assertEquals(ServerIdentity.NO_JWT_SESSION_TAG, ServerIdentity.jwtHashPrefix(null));
        assertEquals(ServerIdentity.NO_JWT_SESSION_TAG, ServerIdentity.jwtHashPrefix("   "));
        JSONObject noJwtProof = ServerIdentity.buildSessionProof("BYD-CAR-01", "", nonce, "k1", privDer);
        assertNotNull(noJwtProof);
        assertTrue(verifyDer(kp, sessionCanonicalNoJwt, noJwtProof.getString("signature")));

        // Mutating deviceId must fail verification.
        String wrongDeviceCanonical = ServerIdentity.buildSessionCanonicalMessage(
            ServerIdentity.EDITION,
            ServerIdentity.COMPANION_PROTOCOL,
            "k1",
            "BYD-OTHER-CAR",
            ServerIdentity.jwtHashPrefix(jwtA),
            nonce
        );
        assertFalse(verifyDer(kp, wrongDeviceCanonical, sessionProof.getString("signature")));
    }

    @Test
    public void resolveNoncePrefersHeaderAndRejectsInvalidDevicesAndNonces() throws Exception {
        assertEquals(
            "abcdef0123456789abcdef0123456789",
            ServerIdentity.resolveNonce(
                "ABCDEF0123456789abcdef0123456789",
                "/auth/status?nonce=0123456789abcdef0123456789abcdef"
            )
        );
        assertEquals(
            "0123456789abcdef0123456789abcdef",
            ServerIdentity.resolveNonce(
                "bad-header",
                "/auth/status?foo=1&nonce=0123456789ABCDEF0123456789abcdef"
            )
        );
        assertNull(ServerIdentity.extractNonceFromPath("/auth/status"));
        assertNull(ServerIdentity.extractNonceFromPath("/auth/status?nonce=short"));
        assertNull(ServerIdentity.extractNonceFromPath("/auth/status?nonce=0123456789abcdeg"));
        assertNull(ServerIdentity.extractNonceFromPath("/status?nonce=0123456789abcdef|evil"));

        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        byte[] privDer = kpg.generateKeyPair().getPrivate().getEncoded();
        assertNull(ServerIdentity.buildPreAuthProof("unknown", "0123456789abcdef", "k1", privDer));
        assertNull(ServerIdentity.buildPreAuthProof("UNKNOWN", "0123456789abcdef", "k1", privDer));
        assertNull(ServerIdentity.buildSessionProof("unknown", "jwt", "0123456789abcdef", "k1", privDer));
        assertNull(ServerIdentity.buildPreAuthProof("bad|id", "0123456789abcdef", "k1", privDer));
    }

    @Test
    public void handleUnauthorizedReturns401JsonForStatusWithQuery() throws Exception {
        Method m = AuthMiddleware.class.getDeclaredMethod(
            "handleUnauthorized", String.class, java.io.OutputStream.class, String.class
        );
        m.setAccessible(true);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        boolean result = (Boolean) m.invoke(null, "/status?nonce=0123456789abcdef", out, "No session token");
        assertFalse(result);
        String resp = new String(out.toByteArray(), StandardCharsets.UTF_8);
        assertTrue("Expected HTTP 401 for /status?nonce=..., got: " + resp, resp.startsWith("HTTP/1.1 401"));
        assertFalse("Must not 302 redirect /status?nonce=...", resp.contains("302"));
        assertTrue(resp.contains("\"error\":\"Unauthorized\""));
    }

    @Test
    public void authStatusAndFullStatusWireHeaderNonceAndKeepOverlayViewClean() throws IOException {
        String auth = readSource("server/AuthApiHandler.java");
        String http = readSource("server/HttpServer.java");
        String middleware = readSource("server/AuthMiddleware.java");

        assertTrue(middleware.contains("static String jwtFromHeaders("));
        assertTrue(middleware.contains("pathOnly.equals(\"/status\")"));

        assertTrue(auth.contains("ServerIdentity.resolveNonce(challengeNonceHeader, path)"));
        int handleStatusStart = auth.indexOf("private static boolean handleStatus(");
        int handleTokenStart = auth.indexOf("private static boolean handleTokenValidation(");
        assertTrue(handleStatusStart >= 0 && handleTokenStart > handleStatusStart);
        String handleStatus = auth.substring(handleStatusStart, handleTokenStart);
        assertTrue(handleStatus.contains("ServerIdentity.appendPreAuthTo(response, deviceId, nonce);"));

        assertTrue(http.contains("x-od-challenge-nonce:"));
        assertTrue(http.contains("ServerIdentity.resolveNonce(challengeNonceHeader, path)"));
        assertTrue(http.contains("AuthApiHandler.handle(method, path, body, out, identity, challengeNonceHeader);"));
        assertTrue(http.contains("sendStatus(out, ServerIdentity.resolveNonce(challengeNonceHeader, path), callerJwt);"));

        int slimStart = http.indexOf("private void sendOverlayStatus(");
        int fullStart = http.indexOf("private void sendStatus(");
        int sharedStart = http.indexOf("private void appendOverlayStatus(");
        assertTrue(slimStart >= 0 && fullStart > slimStart && sharedStart > fullStart);
        String slim = http.substring(slimStart, fullStart);
        String full = http.substring(fullStart, sharedStart);
        assertFalse(slim.contains("ServerIdentity.append"));
        assertTrue(full.contains("ServerIdentity.appendSessionTo(status, proofDeviceId, callerJwt, nonce);"));
    }

    private static boolean verifyDer(KeyPair kp, String canonical, String sigB64) throws Exception {
        Signature verifier = Signature.getInstance("SHA256withECDSA");
        verifier.initVerify(kp.getPublic());
        verifier.update(canonical.getBytes(StandardCharsets.UTF_8));
        return verifier.verify(Base64.getDecoder().decode(sigB64));
    }

    private static String readSource(String name) throws IOException {
        Path root = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        while (root != null) {
            Path file = root.resolve("app/src/main/java/com/overdrive/app/" + name);
            if (Files.isRegularFile(file)) {
                return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            }
            root = root.getParent();
        }
        throw new IOException("Missing source: " + name);
    }
}
