'use strict';

// Verify web dashboard parking-drain rendering contracts:
// 1) renderParkingDrain and refreshParkingDrain remain Chrome 58 ES5 safe.
// 2) Live parked sessions (/api/parking/current) set isLive: true and use
//    dashboard.parked_drain*, while completed park fallback (/api/performance/parking-delta)
//    uses dashboard.last_parked_drain*.
// 3) en.json, zh-CN.json, and zh-TW.json define all four keys with matching placeholders.
//
// Run with: node app/src/test/js/dashboard_parking_drain_harness.js
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const repoRoot = path.resolve(__dirname, '../../../..');
const indexHtml = fs.readFileSync(path.join(repoRoot, 'app/src/main/assets/web/local/index.html'), 'utf8');
const i18nDir = path.join(repoRoot, 'app/src/main/assets/web/i18n');

const enCatalog = JSON.parse(fs.readFileSync(path.join(i18nDir, 'en.json'), 'utf8'));
const zhCnCatalog = JSON.parse(fs.readFileSync(path.join(i18nDir, 'zh-CN.json'), 'utf8'));
const zhTwCatalog = JSON.parse(fs.readFileSync(path.join(i18nDir, 'zh-TW.json'), 'utf8'));

// 1) Validate all three web catalogs carry all four keys and placeholders.
const requiredKeys = [
    ['parked_drain', ['{soc}']],
    ['parked_drain_kwh', ['{soc}', '{kwh}']],
    ['last_parked_drain', ['{soc}']],
    ['last_parked_drain_kwh', ['{soc}', '{kwh}']]
];
[
    ['en.json', enCatalog],
    ['zh-CN.json', zhCnCatalog],
    ['zh-TW.json', zhTwCatalog]
].forEach(function (entry) {
    const fileName = entry[0];
    const dash = entry[1] && entry[1].dashboard;
    assert(dash && typeof dash === 'object', fileName + ' must define dashboard section');
    requiredKeys.forEach(function (spec) {
        const key = spec[0];
        const value = dash[key];
        assert.strictEqual(typeof value, 'string', fileName + ' missing dashboard.' + key);
        assert(value.length > 0, fileName + ' dashboard.' + key + ' must be non-empty');
        spec[1].forEach(function (placeholder) {
            assert(value.includes(placeholder), fileName + ' dashboard.' + key + ' missing ' + placeholder);
        });
    });
});

// 2) Extract renderParkingDrain and refreshParkingDrain from index.html.
const renderStart = indexHtml.indexOf('renderParkingDrain: function(reading) {');
const refreshStart = indexHtml.indexOf('refreshParkingDrain: function() {', renderStart);
const initStart = indexHtml.indexOf('initParkingDrain: function() {', refreshStart);
assert(renderStart > 0 && refreshStart > renderStart && initStart > refreshStart,
    'index.html must contain renderParkingDrain, refreshParkingDrain, and initParkingDrain');

const renderBlock = indexHtml.slice(renderStart, refreshStart);
const refreshBlock = indexHtml.slice(refreshStart, initStart);
const combined = renderBlock + '\n' + refreshBlock;

// Strictly Chrome 58 ES5 safe.
assert(!/\b(const|let)\b/.test(combined), 'parking drain code must not use const/let');
assert(!/=>|\?\.|\?\?/.test(combined), 'parking drain code must not use arrow functions, ?., or ??');

// Live vs fallback source wiring.
assert(refreshBlock.includes('deltaSoc: energy.socDelta, deltaKwh: energy.kwh, isLive: true'),
    'refreshParkingDrain must mark /api/parking/current readings with isLive: true');
assert(renderBlock.includes("reading.isLive === true"),
    'renderParkingDrain must distinguish live vs completed readings');
assert(renderBlock.includes("'dashboard.last_parked_drain_kwh'")
    && renderBlock.includes("'dashboard.last_parked_drain'"),
    'renderParkingDrain must select dashboard.last_parked_drain* for completed park fallback');
const fallbackStart = refreshBlock.indexOf('/api/performance/parking-delta');
assert(fallbackStart > 0, 'refreshParkingDrain must query /api/performance/parking-delta');
assert(!refreshBlock.slice(fallbackStart).includes('isLive: true'),
    'completed park fallback must not set isLive: true');

// 3) Evaluate renderParkingDrain against real catalogs.
function translate(catalog, key, vars) {
    const parts = key.split('.');
    let node = catalog;
    for (let i = 0; i < parts.length; i++) {
        node = node && node[parts[i]];
    }
    if (typeof node !== 'string') return key;
    return node.replace(/\{(\w+)\}/g, function (_, name) {
        return vars && Object.prototype.hasOwnProperty.call(vars, name) ? String(vars[name]) : '{' + name + '}';
    });
}

function runRender(catalog, reading) {
    const element = { textContent: 'initial', hidden: true };
    const ctx = {
        document: {
            getElementById: function (id) {
                return id === 'dashParkedDrain' ? element : null;
            }
        },
        BYD: {
            i18n: {
                t: function (key, vars) {
                    return translate(catalog, key, vars);
                }
            }
        }
    };
    const obj = vm.runInNewContext('({ ' + renderBlock.replace(/,\s*$/, '') + ' })', ctx);
    obj.renderParkingDrain(reading);
    return element;
}

const zhLive = runRender(zhCnCatalog, { deltaSoc: -2.0, deltaKwh: -0.4, isLive: true });
assert.strictEqual(zhLive.hidden, false);
assert.strictEqual(zhLive.textContent, '驻车期间耗电 2.0%（约 0.4 kWh）');

const zhLast = runRender(zhCnCatalog, { deltaSoc: -2.0, deltaKwh: -0.4, onTs: Date.now() });
assert.strictEqual(zhLast.hidden, false);
assert.strictEqual(zhLast.textContent, '上次驻车耗电 2.0%（约 0.4 kWh）');

const zhLastNoKwh = runRender(zhCnCatalog, { deltaSoc: -2.0, onTs: Date.now() });
assert.strictEqual(zhLastNoKwh.hidden, false);
assert.strictEqual(zhLastNoKwh.textContent, '上次驻车耗电 2.0%');

const zhZero = runRender(zhCnCatalog, { deltaSoc: 0 });
assert.strictEqual(zhZero.hidden, true);
assert.strictEqual(zhZero.textContent, '');

const enLive = runRender(enCatalog, { deltaSoc: -2.0, deltaKwh: -0.4, isLive: true });
assert.strictEqual(enLive.hidden, false);
assert.strictEqual(enLive.textContent, 'Used 2.0% while parked (≈0.4 kWh)');

const enLast = runRender(enCatalog, { deltaSoc: -2.0, deltaKwh: -0.4, onTs: Date.now() });
assert.strictEqual(enLast.hidden, false);
assert.strictEqual(enLast.textContent, 'Used 2.0% during last park (≈0.4 kWh)');

// Fallback wording when translation key is absent.
const fallbackLast = runRender({}, { deltaSoc: -2.0, deltaKwh: -0.4, onTs: Date.now() });
assert.strictEqual(fallbackLast.hidden, false);
assert.strictEqual(fallbackLast.textContent, 'Used 2.0% during last park (≈0.4 kWh)');

console.log('dashboard_parking_drain_harness: all checks passed');
