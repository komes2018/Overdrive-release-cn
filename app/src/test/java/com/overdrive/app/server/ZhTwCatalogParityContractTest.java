package com.overdrive.app.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;
import org.junit.Test;

/**
 * Contract gate ensuring web/i18n/zh-TW.json and server-i18n/zh-TW.json stay
 * at 100% key and placeholder parity with en.json (preventing zh-TW drift).
 */
public class ZhTwCatalogParityContractTest {

    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile(
            "%(?:\\d+\\$)?[sdifgexctbn%]|\\$\\{[^}]*\\}|\\{\\{?\\w+\\}?\\}");

    @Test
    public void webZhTwMatchesEnglishKeysAndPlaceholders() throws Exception {
        assertCatalogParity("app/src/main/assets/web/i18n");
    }

    @Test
    public void serverZhTwMatchesEnglishKeysAndPlaceholders() throws Exception {
        Map<String, String> tw = assertCatalogParity("app/src/main/assets/server-i18n");
        // Explicitly pin previously-missing parking & telegram keys tracked in TODO #16.
        assertTrue("parking.notify.started_title missing", tw.containsKey("parking.notify.started_title"));
        assertTrue("parking.notify.ended_title missing", tw.containsKey("parking.notify.ended_title"));
        assertTrue("telegram.parking.where.title_open missing", tw.containsKey("telegram.parking.where.title_open"));
        assertTrue("telegram.parking.where.title_last missing", tw.containsKey("telegram.parking.where.title_last"));
    }

    private static Map<String, String> assertCatalogParity(String dirRelPath) throws Exception {
        Map<String, String> en = flatten(new JSONObject(readRepositoryFile(dirRelPath + "/en.json")));
        Map<String, String> tw = flatten(new JSONObject(readRepositoryFile(dirRelPath + "/zh-TW.json")));

        List<String> missing = new ArrayList<>();
        List<String> placeholderMismatches = new ArrayList<>();
        List<String> blankValues = new ArrayList<>();

        for (Map.Entry<String, String> entry : en.entrySet()) {
            String key = entry.getKey();
            String enVal = entry.getValue();
            if (!tw.containsKey(key)) {
                missing.add(key);
                continue;
            }
            String twVal = tw.get(key);
            if (!enVal.trim().isEmpty() && twVal.trim().isEmpty()) {
                blankValues.add(key);
            }
            List<String> enPh = extractPlaceholders(enVal);
            List<String> twPh = extractPlaceholders(twVal);
            if (!enPh.equals(twPh)) {
                placeholderMismatches.add(key + " en=" + enPh + " tw=" + twPh);
            }
        }

        List<String> extra = new ArrayList<>();
        for (String key : tw.keySet()) {
            if (!en.containsKey(key)) {
                extra.add(key);
            }
        }

        assertTrue(dirRelPath + " zh-TW missing keys (" + missing.size() + "): "
                + missing.subList(0, Math.min(10, missing.size())), missing.isEmpty());
        assertTrue(dirRelPath + " zh-TW extra keys (" + extra.size() + "): "
                + extra.subList(0, Math.min(10, extra.size())), extra.isEmpty());
        assertTrue(dirRelPath + " zh-TW blank values (" + blankValues.size() + "): "
                + blankValues.subList(0, Math.min(10, blankValues.size())), blankValues.isEmpty());
        assertTrue(dirRelPath + " zh-TW placeholder mismatches (" + placeholderMismatches.size() + "): "
                + placeholderMismatches.subList(0, Math.min(10, placeholderMismatches.size())),
                placeholderMismatches.isEmpty());
        assertEquals(en.size(), tw.size());
        assertFalse(tw.isEmpty());
        return tw;
    }

    private static Map<String, String> flatten(JSONObject obj) {
        Map<String, String> out = new LinkedHashMap<>();
        flattenInto(obj, "", out);
        return out;
    }

    private static void flattenInto(JSONObject obj, String prefix, Map<String, String> out) {
        Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            String fullKey = prefix.isEmpty() ? key : prefix + "." + key;
            Object val = obj.opt(key);
            if (val instanceof JSONObject) {
                flattenInto((JSONObject) val, fullKey, out);
            } else {
                out.put(fullKey, val == null ? "" : String.valueOf(val));
            }
        }
    }

    private static List<String> extractPlaceholders(String text) {
        List<String> list = new ArrayList<>();
        Matcher m = PLACEHOLDER_PATTERN.matcher(text);
        while (m.find()) {
            list.add(m.group());
        }
        Collections.sort(list);
        return list;
    }

    private static String readRepositoryFile(String relativePath) throws IOException {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve(relativePath);
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
            Path fromModule = current.resolve(relativePath.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) {
                return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
            }
            current = current.getParent();
        }
        throw new IOException("Could not locate " + relativePath);
    }
}
