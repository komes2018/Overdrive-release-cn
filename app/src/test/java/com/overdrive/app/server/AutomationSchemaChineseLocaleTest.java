package com.overdrive.app.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.overdrive.app.automation.Automations;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Regression coverage for localized section, comparator, and notification labels in schema JSON. */
public class AutomationSchemaChineseLocaleTest {

    @Before
    public void seedMessageCatalogs() throws Exception {
        Messages.invalidate();
        Field catalogsField = Messages.class.getDeclaredField("CATALOGS");
        catalogsField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, JSONObject> catalogs =
                (Map<String, JSONObject>) catalogsField.get(null);
        synchronized (Messages.class) {
            catalogs.put("en", readCatalog("en"));
            catalogs.put("zh-CN", readCatalog("zh-CN"));
            catalogs.put("zh-TW", readCatalog("zh-TW"));
        }

        Field delayField = Automations.class.getDeclaredField("delay");
        delayField.setAccessible(true);
        delayField.set(null, null);
    }

    @After
    public void clearMessageCatalogs() {
        Messages.invalidate();
    }

    @Test
    public void simplifiedChineseSchemaLocalizesSectionsComparatorsAndNotificationMessage()
            throws Exception {
        JSONArray schema = requestSchema("zh-CN");
        assertEquals("当变化时", findSection(schema, "triggers").getString("label"));
        assertEquals("如果", findSection(schema, "conditions").getString("label"));
        assertEquals("延迟（秒）", findSection(schema, "delay").getString("label"));
        assertEquals("然后执行", findSection(schema, "actions").getString("label"));
        assertEquals("否则执行", findSection(schema, "elseActions").getString("label"));

        JSONObject intComparator = findOption(schema, "conditions", "batteryLevel")
                .getJSONObject("comparator");
        assertEquals("比较方式", intComparator.getString("label"));
        assertEquals("等于", findById(intComparator.getJSONArray("options"), "eq").getString("label"));
        assertEquals("不等于", findById(intComparator.getJSONArray("options"), "neq").getString("label"));
        assertEquals("大于", findById(intComparator.getJSONArray("options"), "gt").getString("label"));
        assertEquals("小于", findById(intComparator.getJSONArray("options"), "lt").getString("label"));
        assertEquals("大于或等于", findById(intComparator.getJSONArray("options"), "gte").getString("label"));
        assertEquals("小于或等于", findById(intComparator.getJSONArray("options"), "lte").getString("label"));

        JSONObject enumComparator = findOption(schema, "conditions", "gear")
                .getJSONObject("comparator");
        assertEquals("比较方式", enumComparator.getString("label"));
        assertEquals("等于", findById(enumComparator.getJSONArray("options"), "eq").getString("label"));
        assertEquals("不等于", findById(enumComparator.getJSONArray("options"), "neq").getString("label"));

        JSONObject notification = findOption(schema, "actions", "notification");
        assertEquals("消息内容",
                findById(notification.getJSONArray("variables"), "message").getString("label"));
    }

    @Test
    public void englishSchemaPreservesEnglishLabels() throws Exception {
        JSONArray schema = requestSchema("en");
        assertEquals("On Change", findSection(schema, "triggers").getString("label"));
        assertEquals("If", findSection(schema, "conditions").getString("label"));
        assertEquals("Delay (seconds)", findSection(schema, "delay").getString("label"));
        assertEquals("Then", findSection(schema, "actions").getString("label"));
        assertEquals("Else", findSection(schema, "elseActions").getString("label"));

        JSONObject intComparator = findOption(schema, "conditions", "batteryLevel")
                .getJSONObject("comparator");
        assertEquals("Compare", intComparator.getString("label"));
        assertEquals("Equal To", findById(intComparator.getJSONArray("options"), "eq").getString("label"));
        assertEquals("Not Equal To", findById(intComparator.getJSONArray("options"), "neq").getString("label"));
        assertEquals("Greater Than", findById(intComparator.getJSONArray("options"), "gt").getString("label"));
        assertEquals("Less Than", findById(intComparator.getJSONArray("options"), "lt").getString("label"));
        assertEquals("Greater Than Or Equal To",
                findById(intComparator.getJSONArray("options"), "gte").getString("label"));
        assertEquals("Less Than Or Equal To",
                findById(intComparator.getJSONArray("options"), "lte").getString("label"));

        JSONObject notification = findOption(schema, "actions", "notification");
        assertEquals("Message",
                findById(notification.getJSONArray("variables"), "message").getString("label"));
    }

    @Test
    public void traditionalChineseSchemaLocalizesSections() throws Exception {
        JSONArray schema = requestSchema("zh-TW");
        assertEquals("當變化時", findSection(schema, "triggers").getString("label"));
        assertEquals("如果", findSection(schema, "conditions").getString("label"));
        assertEquals("則執行", findSection(schema, "actions").getString("label"));
        assertEquals("否則執行", findSection(schema, "elseActions").getString("label"));
    }

    private static JSONArray requestSchema(String lang) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(AutomationApiHandler.handle(
                "GET", "/api/automations/schema?lang=" + lang, "", out));
        String response = new String(out.toByteArray(), StandardCharsets.UTF_8);
        int bodyStart = response.indexOf("\r\n\r\n");
        assertTrue("schema response did not contain an HTTP body", bodyStart >= 0);
        return new JSONArray(response.substring(bodyStart + 4));
    }

    private static JSONObject findSection(JSONArray schema, String id) throws Exception {
        return findById(schema, id);
    }

    private static JSONObject findOption(
            JSONArray schema, String sectionId, String optionId) throws Exception {
        return findById(findSection(schema, sectionId).getJSONArray("options"), optionId);
    }

    private static JSONObject findById(JSONArray array, String id) throws Exception {
        for (int i = 0; i < array.length(); i++) {
            JSONObject item = array.getJSONObject(i);
            if (id.equals(item.optString("id"))) return item;
        }
        throw new AssertionError("Missing schema item id: " + id);
    }

    private static JSONObject readCatalog(String lang) throws Exception {
        Path path = findRepositoryFile(
                "app/src/main/assets/server-i18n/" + lang + ".json");
        return new JSONObject(new String(
                Files.readAllBytes(path), StandardCharsets.UTF_8));
    }

    private static Path findRepositoryFile(String relativePath) {
        Path current = Paths.get(System.getProperty("user.dir"))
                .toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve(relativePath);
            if (Files.isRegularFile(candidate)) return candidate;
            Path fromModule = current.resolve(relativePath.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) return fromModule;
            current = current.getParent();
        }
        throw new AssertionError("Could not locate repository file: " + relativePath);
    }
}
