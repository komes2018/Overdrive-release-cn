package com.overdrive.app.automation.action;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import com.overdrive.app.automation.AutomationAction;

import java.lang.reflect.Field;
import org.json.JSONObject;
import org.junit.Test;

public class BatteryPreheatActionTest {
    @Test
    public void startSendsEnabledTrueToTheBatteryHeatEndpoint() throws Exception {
        assertEquals(true, body("batteryPreheat").get("enabled"));
    }

    @Test
    public void stopSendsEnabledFalseToTheBatteryHeatEndpoint() throws Exception {
        assertEquals(false, body("batteryPreheatStop").get("enabled"));
    }

    private static JSONObject body(String id) throws Exception {
        ApiAction action = (ApiAction) new Actions().getAction(id);
        assertNotNull(id, action);
        AutomationAction parsed = action.fromJson(new JSONObject().put("type", id)
                .put("variables", new JSONObject()));
        assertNotNull(id, parsed);
        assertEquals("POST", field(action, "method"));
        assertEquals("/api/vehicle/battery-heat", field(action, "path"));
        return new JSONObject(field(action, "body"));
    }

    private static String field(ApiAction action, String name) throws Exception {
        Field f = ApiAction.class.getDeclaredField(name);
        f.setAccessible(true);
        return (String) f.get(action);
    }
}
