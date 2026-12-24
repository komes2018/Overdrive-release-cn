'use strict';

// Guards the Blind Spot "Hide during OEM 360 camera" setting across:
// 1) Web i18n catalogs (en / zh-CN / zh-TW)
// 2) blindspot.html and road-sense.html markup + cache-busting query string
// 3) road-sense.js default true, org.json-compatible hydration, UI reflection,
//    and toggle save + failure rollback.
//
// Run with: node app/src/test/js/blindspot_native360_harness.js
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const repoRoot = path.resolve(__dirname, '../../../..');
const read = function (rel) {
    return fs.readFileSync(path.join(repoRoot, rel), 'utf8');
};

const en = JSON.parse(read('app/src/main/assets/web/i18n/en.json'));
const zhCn = JSON.parse(read('app/src/main/assets/web/i18n/zh-CN.json'));
const zhTw = JSON.parse(read('app/src/main/assets/web/i18n/zh-TW.json'));

[
    ['en.json', en],
    ['zh-CN.json', zhCn],
    ['zh-TW.json', zhTw]
].forEach(function (pair) {
    const rs = pair[1] && pair[1].road_sense;
    assert(rs && typeof rs === 'object', pair[0] + ' missing road_sense section');
    ['bs_native_360_title', 'bs_native_360_desc'].forEach(function (key) {
        assert.strictEqual(typeof rs[key], 'string', pair[0] + ' missing road_sense.' + key);
        assert(rs[key].trim().length > 0, pair[0] + ' empty road_sense.' + key);
    });
});

['app/src/main/assets/web/local/blindspot.html',
 'app/src/main/assets/web/local/road-sense.html'].forEach(function (rel) {
    const html = read(rel);
    assert(html.includes('id="bsSuppressNative360" checked onchange="RoadSenseSettings.bsToggleSuppressNative360()"'),
        rel + ' must wire checked bsSuppressNative360 toggle');
    assert(html.includes('data-i18n="road_sense.bs_native_360_title"'), rel + ' missing title i18n');
    assert(html.includes('data-i18n="road_sense.bs_native_360_desc"'), rel + ' missing desc i18n');
    assert(html.includes('road-sense.js?v=native360_2'), rel + ' must bump road-sense.js cache key');
});

const js = read('app/src/main/assets/web/shared/road-sense.js');
assert(js.includes('bsSuppressNative360: true,'), 'road-sense.js must default bsSuppressNative360 to true');
assert(js.includes("this._setChecked('bsSuppressNative360', c.bsSuppressNative360);"),
    'road-sense.js updateUI must sync bsSuppressNative360 checkbox');

// Verify _normRot preserves 40 and 310 blind-spot framing presets across updateUI().
const normRotMatch = js.match(/var _normRot = function \(v\) \{[^}]+\};/);
assert(normRotMatch, 'missing _normRot helper in road-sense.js');
const normRot = vm.runInNewContext('(' + normRotMatch[0].replace(/^var _normRot = /, '').replace(/;$/, '') + ')');
assert.strictEqual(normRot(40), 40, '_normRot must preserve 40 preset');
assert.strictEqual(normRot(310), 310, '_normRot must preserve 310 preset');
assert.strictEqual(normRot(90), 90);
assert.strictEqual(normRot('auto'), 'auto');
assert.strictEqual(normRot(45), 0);

// Verify hydration matches org.json optBoolean semantics (no trimming).
const hydrateStart = js.indexOf("if (typeof bs.suppressInNative360 === 'boolean') {");
const hydrateEnd = js.indexOf("// Display target ('head_unit' default | 'cluster').", hydrateStart);
assert(hydrateStart > 0 && hydrateEnd > hydrateStart, 'missing suppressInNative360 hydration block');
const hydrateBlock = js.slice(hydrateStart, hydrateEnd);

function hydrate(bs) {
    const c = { bsSuppressNative360: false };
    vm.runInNewContext(hydrateBlock, { bs: bs, c: c });
    return c.bsSuppressNative360;
}

assert.strictEqual(hydrate({}), true, 'missing key must default true');
assert.strictEqual(hydrate({ suppressInNative360: true }), true);
assert.strictEqual(hydrate({ suppressInNative360: false }), false);
assert.strictEqual(hydrate({ suppressInNative360: 'true' }), true);
assert.strictEqual(hydrate({ suppressInNative360: 'TRUE' }), true);
assert.strictEqual(hydrate({ suppressInNative360: 'false' }), false);
assert.strictEqual(hydrate({ suppressInNative360: ' true' }), false, 'leading space must not trim to true');

// Verify toggle save and rollback on failure.
const fnStart = js.indexOf('async bsToggleSuppressNative360() {');
const fnEnd = js.indexOf('/** Select a SIDE', fnStart);
assert(fnStart > 0 && fnEnd > fnStart, 'missing bsToggleSuppressNative360 method');
const fnSrc = js.slice(fnStart, fnEnd).trim().replace(/,\s*$/, '');

(async function () {
    let savedPayload = null;
    let savedOk = true;
    let toastCount = 0;
    let failCount = 0;
    const el = { checked: false };
    const ctx = {
        config: { bsSuppressNative360: true },
        document: { getElementById: function (id) { return id === 'bsSuppressNative360' ? el : null; } },
        _bsSave: async function (payload) { savedPayload = payload; return savedOk; },
        _toastSaved: function () { toastCount++; },
        _toastFailed: function () { failCount++; }
    };
    const obj = vm.runInNewContext('({' + fnSrc + '})', { document: ctx.document });
    obj.config = ctx.config;
    obj._bsSave = ctx._bsSave;
    obj._toastSaved = ctx._toastSaved;
    obj._toastFailed = ctx._toastFailed;

    await obj.bsToggleSuppressNative360();
    assert.strictEqual(JSON.stringify(savedPayload), JSON.stringify({ suppressInNative360: false }));
    assert.strictEqual(obj.config.bsSuppressNative360, false);
    assert.strictEqual(toastCount, 1);
    assert.strictEqual(failCount, 0);

    // Failure path rolls back checkbox and leaves config unchanged.
    savedOk = false;
    el.checked = true;
    await obj.bsToggleSuppressNative360();
    assert.strictEqual(JSON.stringify(savedPayload), JSON.stringify({ suppressInNative360: true }));
    assert.strictEqual(el.checked, false);
    assert.strictEqual(obj.config.bsSuppressNative360, false);
    assert.strictEqual(failCount, 1);

    console.log('blindspot_native360_harness: ALL CHECKS PASSED');
})().catch(function (err) {
    console.error(err);
    process.exit(1);
});
