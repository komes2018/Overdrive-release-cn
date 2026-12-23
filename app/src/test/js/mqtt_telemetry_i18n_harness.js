'use strict';

// Verify MQTT telemetry i18n completeness and formatting:
// 1) Every key registered in TelemetryFieldCatalog.java has non-empty
//    mqtt.tlm_<key> entries in both web/i18n/en.json and zh-CN.json
// 2) mqtt.js formats climate_setpoint and climate_setpoint_passenger as °C
//    and places them in _tlmKeyOrder under Climate
// 3) updateTelemetryTable renders Chinese labels for both keys
// 4) mqtt.html pins mqtt.js?v=5
//
// Run with: node app/src/test/js/mqtt_telemetry_i18n_harness.js
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const repoRoot = path.resolve(__dirname, '../../../..');
const catalogSrc = fs.readFileSync(
    path.join(repoRoot, 'app/src/main/java/com/overdrive/app/mqtt/TelemetryFieldCatalog.java'),
    'utf8'
);
const webEn = JSON.parse(
    fs.readFileSync(path.join(repoRoot, 'app/src/main/assets/web/i18n/en.json'), 'utf8')
);
const webZh = JSON.parse(
    fs.readFileSync(path.join(repoRoot, 'app/src/main/assets/web/i18n/zh-CN.json'), 'utf8')
);

// 1) Catalog completeness against en.json and zh-CN.json
const catalogKeys = [];
const addRe = /add\(\s*"([^"]+)"/g;
let m;
while ((m = addRe.exec(catalogSrc)) !== null) {
    catalogKeys.push(m[1]);
}
assert(catalogKeys.length >= 140, `Expected >= 140 catalog keys, got ${catalogKeys.length}`);
assert(catalogKeys.includes('climate_setpoint'), 'catalog should include climate_setpoint');
assert(catalogKeys.includes('climate_setpoint_passenger'), 'catalog should include climate_setpoint_passenger');

const missingEn = [];
const missingZh = [];
for (const key of catalogKeys) {
    const tlmKey = 'tlm_' + key;
    if (!webEn.mqtt || typeof webEn.mqtt[tlmKey] !== 'string' || !webEn.mqtt[tlmKey].trim()) {
        missingEn.push(tlmKey);
    }
    if (!webZh.mqtt || typeof webZh.mqtt[tlmKey] !== 'string' || !webZh.mqtt[tlmKey].trim()) {
        missingZh.push(tlmKey);
    }
}
assert.deepStrictEqual(missingEn, [], `en.json missing mqtt keys: ${missingEn.join(', ')}`);
assert.deepStrictEqual(missingZh, [], `zh-CN.json missing mqtt keys: ${missingZh.join(', ')}`);

// 2) Load mqtt.js and test formatting, ordering, and table rendering in zh-CN
const mqttSrc = fs.readFileSync(
    path.join(repoRoot, 'app/src/main/assets/web/shared/mqtt.js'),
    'utf8'
);

function escapeHtml(s) {
    return String(s)
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;');
}

function makeElement(tag) {
    let text = '';
    let html = '';
    return {
        tagName: tag.toUpperCase(),
        children: [],
        get textContent() { return text; },
        set textContent(v) {
            text = String(v);
            html = escapeHtml(text);
        },
        get innerHTML() { return html; },
        set innerHTML(v) {
            html = String(v);
            this.children = [];
        },
        appendChild(child) {
            this.children.push(child);
            return child;
        },
    };
}

function lookup(dict, key) {
    const parts = key.split('.');
    let cur = dict;
    for (let i = 0; i < parts.length; i++) {
        if (cur && Object.prototype.hasOwnProperty.call(cur, parts[i])) {
            cur = cur[parts[i]];
        } else {
            return key;
        }
    }
    return typeof cur === 'string' ? cur : key;
}

const tbody = makeElement('tbody');
const sandbox = {
    BYD: {
        i18n: {
            getLang() { return 'zh-CN'; },
            t(key) { return lookup(webZh, key); },
        },
        units: {
            dist(v) { return String(v) + ' km'; },
            speed(v) { return String(v) + ' km/h'; },
            pressure(v) { return String(v) + ' kPa'; },
        },
        utils: { toast() {} },
    },
    document: {
        getElementById(id) { return id === 'telemetryBody' ? tbody : null; },
        createElement: makeElement,
    },
    Set,
    console,
};

const MQTT = vm.runInNewContext(mqttSrc + '\n;MQTT;', sandbox);

assert.strictEqual(MQTT._tlmFormat('climate_setpoint', 24), '24.0 °C');
assert.strictEqual(MQTT._tlmFormat('climate_setpoint_passenger', 22.5), '22.5 °C');

const driverIdx = MQTT._tlmKeyOrder.indexOf('climate_setpoint');
const passIdx = MQTT._tlmKeyOrder.indexOf('climate_setpoint_passenger');
const acFanIdx = MQTT._tlmKeyOrder.indexOf('ac_fan');
const tempUnitIdx = MQTT._tlmKeyOrder.indexOf('temp_unit');
assert(driverIdx > acFanIdx && driverIdx < tempUnitIdx, 'climate_setpoint must sit in Climate group');
assert(passIdx === driverIdx + 1 && passIdx < tempUnitIdx, 'climate_setpoint_passenger must sit after climate_setpoint');

MQTT.updateTelemetryTable({
    climate_setpoint: 24,
    climate_setpoint_passenger: 22.5,
});
assert.strictEqual(tbody.children.length, 2);
assert(tbody.children[0].children[0].innerHTML.includes('主驾空调设置温度'));
assert(tbody.children[0].children[0].innerHTML.includes('climate_setpoint'));
assert.strictEqual(tbody.children[0].children[1].textContent, '24.0 °C');
assert(tbody.children[1].children[0].innerHTML.includes('副驾空调设置温度'));
assert(tbody.children[1].children[0].innerHTML.includes('climate_setpoint_passenger'));
assert.strictEqual(tbody.children[1].children[1].textContent, '22.5 °C');

// 3) Cache-busting check in mqtt.html
const mqttHtml = fs.readFileSync(
    path.join(repoRoot, 'app/src/main/assets/web/local/mqtt.html'),
    'utf8'
);
assert(mqttHtml.includes('mqtt.js?v=5'), 'mqtt.html must pin mqtt.js?v=5');

console.log(`OK: mqtt_telemetry_i18n_harness passed (${catalogKeys.length} catalog keys verified)`);
