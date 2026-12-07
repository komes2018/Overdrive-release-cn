package com.overdrive.app.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.Test;

/** Regression tests for rejecting non-session JWT types (e.g. THM, SCT) as session tokens. */
public class AuthManagerJwtTypTest {

    private static String forgeHeaderToken(String headerJson) {
        String h = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(headerJson.getBytes(StandardCharsets.UTF_8));
        return h + ".e30.sig";
    }

    @Test
    public void onlySessionJwtTypeIsAccepted() {
        assertTrue(AuthManager.isSessionTokenType("JWT"));
        assertFalse(AuthManager.isSessionTokenType("THM"));
        assertFalse(AuthManager.isSessionTokenType("SCT"));
        assertFalse(AuthManager.isSessionTokenType("jwt"));
        assertFalse(AuthManager.isSessionTokenType(""));
        assertFalse(AuthManager.isSessionTokenType(null));
    }

    @Test
    public void tokenTypOfParsesHeaderAndFailsClosed() {
        assertEquals("JWT", AuthManager.tokenTypOf(forgeHeaderToken("{\"alg\":\"HS256\",\"typ\":\"JWT\"}")));
        assertEquals("THM", AuthManager.tokenTypOf(forgeHeaderToken("{\"alg\":\"HS256\",\"typ\":\"THM\"}")));
        assertEquals("SCT", AuthManager.tokenTypOf(forgeHeaderToken("{\"alg\":\"HS256\",\"typ\":\"SCT\"}")));
        assertNull(AuthManager.tokenTypOf(forgeHeaderToken("{\"alg\":\"HS256\"}")));
        assertNull(AuthManager.tokenTypOf("not-a-jwt"));
        assertNull(AuthManager.tokenTypOf(null));
    }
}
