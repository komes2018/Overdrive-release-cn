package com.overdrive.app.server;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Server identity and offline ECDSA P-256 (ES256-DER) challenge-response signer
 * exposed on /auth/status (preauth scope) and full /status (session scope).
 *
 * The private key is injected at CI build time via OVERDRIVE_CN_IDENTITY_PRIVATE_KEY_B64
 * into build-time obfuscated {@link IdentityKeyMaterial} (never committed to git and never
 * stored as plaintext in BuildConfig). Clients verify signatures against pinned public keys
 * keyed by {@code keyId}, preventing plain JSON spoofing, nonce replay, and cross-scope
 * /auth/status oracle relaying while working fully offline on Android API 26/28+ with zero
 * external crypto dependencies.
 */
public final class ServerIdentity {

    public static final String EDITION = "overdrive-cn";
    public static final int COMPANION_PROTOCOL = 2;
    public static final String PROOF_ALG = "ES256-DER";
    public static final String SCOPE_PREAUTH = "preauth";
    public static final String SCOPE_SESSION = "session";
    public static final String PREAUTH_DOMAIN = "overdrive-cn-preauth-v2";
    public static final String SESSION_DOMAIN = "overdrive-cn-session-v2";
    public static final String CHALLENGE_NONCE_HEADER = "X-OD-Challenge-Nonce";
    public static final String NO_JWT_SESSION_TAG = "nojwt";

    private static final Pattern NONCE_PATTERN = Pattern.compile("^[0-9a-fA-F]{16,64}$");
    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

    private static volatile byte[] cachedDerDigest = null;
    private static volatile PrivateKey cachedPrivateKey = null;

    private ServerIdentity() {}

    public static void appendTo(JSONObject target) throws JSONException {
        if (target == null) return;
        target.put("edition", EDITION);
        target.put("companionProtocol", COMPANION_PROTOCOL);
    }

    public static void appendPreAuthTo(JSONObject target, String deviceId, String nonce) throws JSONException {
        if (target == null) return;
        appendTo(target);
        if (normalizeNonce(nonce) == null) return;
        byte[] der = IdentityKeyMaterial.decodePrivateKeyDer();
        if (der == null) return;
        try {
            JSONObject proof = buildPreAuthProof(deviceId, nonce, IdentityKeyMaterial.keyId(), der);
            if (proof != null) {
                target.put("identityProof", proof);
            }
        } finally {
            Arrays.fill(der, (byte) 0);
        }
    }

    public static void appendSessionTo(JSONObject target, String deviceId, String jwt, String nonce) throws JSONException {
        if (target == null) return;
        appendTo(target);
        if (normalizeNonce(nonce) == null) return;
        byte[] der = IdentityKeyMaterial.decodePrivateKeyDer();
        if (der == null) return;
        try {
            JSONObject proof = buildSessionProof(deviceId, jwt, nonce, IdentityKeyMaterial.keyId(), der);
            if (proof != null) {
                target.put("identityProof", proof);
            }
        } finally {
            Arrays.fill(der, (byte) 0);
        }
    }

    /** Prefers the X-OD-Challenge-Nonce header, falling back to a {@code nonce=} query param. */
    public static String resolveNonce(String headerNonce, String rawPath) {
        String normalizedHeader = normalizeNonce(headerNonce);
        if (normalizedHeader != null) {
            return normalizedHeader;
        }
        return extractNonceFromPath(rawPath);
    }

    /** Extracts and validates a hex challenge {@code nonce} query param from a raw request path. */
    public static String extractNonceFromPath(String rawPath) {
        if (rawPath == null) return null;
        int qIdx = rawPath.indexOf('?');
        if (qIdx < 0 || qIdx + 1 >= rawPath.length()) return null;
        String query = rawPath.substring(qIdx + 1);
        for (String pair : query.split("&")) {
            if (pair.startsWith("nonce=")) {
                String value = pair.substring(6);
                return normalizeNonce(value);
            }
        }
        return null;
    }

    public static String normalizeNonce(String nonce) {
        if (nonce == null) return null;
        String trimmed = nonce.trim();
        if (!NONCE_PATTERN.matcher(trimmed).matches()) {
            return null;
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }

    public static boolean isValidDeviceId(String value) {
        if (value == null) return false;
        String trimmed = value.trim();
        return !trimmed.isEmpty()
            && trimmed.indexOf('|') < 0
            && !"unknown".equalsIgnoreCase(trimmed);
    }

    /** Computes lowercase hex prefix (first 8 bytes / 16 hex chars) of SHA-256(jwt), or "nojwt". */
    public static String jwtHashPrefix(String jwt) {
        if (jwt == null) return NO_JWT_SESSION_TAG;
        String trimmed = jwt.trim();
        if (trimmed.isEmpty()) return NO_JWT_SESSION_TAG;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(trimmed.getBytes(StandardCharsets.UTF_8));
            char[] hex = new char[16];
            for (int i = 0; i < 8; i++) {
                int v = digest[i] & 0xFF;
                hex[i * 2] = HEX_DIGITS[v >>> 4];
                hex[i * 2 + 1] = HEX_DIGITS[v & 0x0F];
            }
            return new String(hex);
        } catch (Exception ignored) {
            return NO_JWT_SESSION_TAG;
        }
    }

    public static String buildPreAuthCanonicalMessage(String edition, int companionProtocol,
                                                      String keyId, String deviceId, String nonce) {
        if (isInvalidField(edition) || isInvalidField(keyId) || !isValidDeviceId(deviceId)) {
            return null;
        }
        String normalizedNonce = normalizeNonce(nonce);
        if (normalizedNonce == null) return null;
        return PREAUTH_DOMAIN + "|" + edition + "|" + companionProtocol + "|"
            + keyId + "|" + deviceId.trim() + "|" + normalizedNonce;
    }

    public static String buildSessionCanonicalMessage(String edition, int companionProtocol,
                                                      String keyId, String deviceId,
                                                      String sessionTag, String nonce) {
        if (isInvalidField(edition) || isInvalidField(keyId)
            || !isValidDeviceId(deviceId) || isInvalidField(sessionTag)) {
            return null;
        }
        String normalizedNonce = normalizeNonce(nonce);
        if (normalizedNonce == null) return null;
        return SESSION_DOMAIN + "|" + edition + "|" + companionProtocol + "|"
            + keyId + "|" + deviceId.trim() + "|" + sessionTag.trim() + "|" + normalizedNonce;
    }

    public static JSONObject buildPreAuthProof(String deviceId, String nonce,
                                               String keyId, String privateKeyPkcs8B64) {
        byte[] der = decodePkcs8B64(privateKeyPkcs8B64);
        if (der == null) return null;
        try {
            return buildPreAuthProof(deviceId, nonce, keyId, der);
        } finally {
            Arrays.fill(der, (byte) 0);
        }
    }

    public static JSONObject buildPreAuthProof(String deviceId, String nonce,
                                               String keyId, byte[] privateKeyDer) {
        if (privateKeyDer == null || privateKeyDer.length == 0) return null;
        if (keyId == null || keyId.trim().isEmpty()) return null;
        String cleanKeyId = keyId.trim();
        String cleanDeviceId = deviceId != null ? deviceId.trim() : "";
        String normalizedNonce = normalizeNonce(nonce);
        if (!isValidDeviceId(cleanDeviceId) || normalizedNonce == null) return null;

        String canonical = buildPreAuthCanonicalMessage(
            EDITION, COMPANION_PROTOCOL, cleanKeyId, cleanDeviceId, normalizedNonce
        );
        if (canonical == null) return null;
        return signCanonical(SCOPE_PREAUTH, cleanKeyId, cleanDeviceId, normalizedNonce, canonical, privateKeyDer);
    }

    public static JSONObject buildSessionProof(String deviceId, String jwt, String nonce,
                                               String keyId, String privateKeyPkcs8B64) {
        byte[] der = decodePkcs8B64(privateKeyPkcs8B64);
        if (der == null) return null;
        try {
            return buildSessionProof(deviceId, jwt, nonce, keyId, der);
        } finally {
            Arrays.fill(der, (byte) 0);
        }
    }

    public static JSONObject buildSessionProof(String deviceId, String jwt, String nonce,
                                               String keyId, byte[] privateKeyDer) {
        if (privateKeyDer == null || privateKeyDer.length == 0) return null;
        if (keyId == null || keyId.trim().isEmpty()) return null;
        String cleanKeyId = keyId.trim();
        String cleanDeviceId = deviceId != null ? deviceId.trim() : "";
        String normalizedNonce = normalizeNonce(nonce);
        if (!isValidDeviceId(cleanDeviceId) || normalizedNonce == null) return null;

        String sessionTag = jwtHashPrefix(jwt);
        String canonical = buildSessionCanonicalMessage(
            EDITION, COMPANION_PROTOCOL, cleanKeyId, cleanDeviceId, sessionTag, normalizedNonce
        );
        if (canonical == null) return null;
        return signCanonical(SCOPE_SESSION, cleanKeyId, cleanDeviceId, normalizedNonce, canonical, privateKeyDer);
    }

    private static JSONObject signCanonical(String scope, String cleanKeyId, String cleanDeviceId,
                                            String normalizedNonce, String canonical, byte[] privateKeyDer) {
        PrivateKey privateKey = resolvePrivateKey(privateKeyDer);
        if (privateKey == null) return null;
        try {
            Signature signer = Signature.getInstance("SHA256withECDSA");
            signer.initSign(privateKey);
            signer.update(canonical.getBytes(StandardCharsets.UTF_8));
            String sigB64 = Base64.getEncoder().encodeToString(signer.sign());

            JSONObject proof = new JSONObject();
            proof.put("alg", PROOF_ALG);
            proof.put("scope", scope);
            proof.put("keyId", cleanKeyId);
            proof.put("deviceId", cleanDeviceId);
            proof.put("nonce", normalizedNonce);
            proof.put("signature", sigB64);
            return proof;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static byte[] decodePkcs8B64(String pkcs8B64) {
        if (pkcs8B64 == null) return null;
        String trimmed = pkcs8B64.trim();
        if (trimmed.isEmpty()) return null;
        try {
            return Base64.getDecoder().decode(trimmed);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static PrivateKey resolvePrivateKey(byte[] der) {
        byte[] digest;
        try {
            digest = MessageDigest.getInstance("SHA-256").digest(der);
        } catch (Exception ignored) {
            return null;
        }
        byte[] prevDigest = cachedDerDigest;
        if (prevDigest != null && Arrays.equals(prevDigest, digest)) {
            return cachedPrivateKey;
        }
        synchronized (ServerIdentity.class) {
            if (cachedDerDigest != null && Arrays.equals(cachedDerDigest, digest)) {
                return cachedPrivateKey;
            }
            PrivateKey parsed = null;
            try {
                KeyFactory kf = KeyFactory.getInstance("EC");
                parsed = kf.generatePrivate(new PKCS8EncodedKeySpec(der));
            } catch (Exception ignored) {
                parsed = null;
            }
            cachedDerDigest = digest;
            cachedPrivateKey = parsed;
            return parsed;
        }
    }

    private static boolean isInvalidField(String value) {
        return value == null || value.isEmpty() || value.indexOf('|') >= 0;
    }
}
