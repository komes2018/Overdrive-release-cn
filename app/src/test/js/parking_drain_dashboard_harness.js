'use strict';

// Guards dashboard parking-drain lifecycle ported from upstream #2504:
// - Background tab skips initial request
// - focus / pageshow / visibilitychange resume refreshes
// - 15s timeout clears parkingDrainRequest so future polls aren't wedged
// - Live readings preserve isLive: true for dashboard.parked_drain*
//
// Run with: node app/src/test/js/parking_drain_dashboard_harness.js
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const html = fs.readFileSync(
    path.join(__dirname, '../../main/assets/web/local/index.html'), 'utf8');
const start = html.indexOf('            renderParkingDrain: function(');
const end = html.indexOf('            initAiInsight:', start);
assert(start >= 0 && end > start, 'missing parking drain block in index.html');

const events = {};
const timers = new Map();
const pending = [];
const node = { hidden: true, textContent: '' };
let seq = 0;

const document = {
    hidden: true,
    getElementById: function (id) { return id === 'dashParkedDrain' ? node : null; },
    addEventListener: function (name, fn) { events[name] = fn; }
};
const context = {
    document: document,
    window: { addEventListener: function (name, fn) { events[name] = fn; } },
    BYD: {
        i18n: {
            t: function (key, vars) { return key + ':' + vars.soc; },
            onChange: function () {}
        }
    },
    setInterval: function () {},
    setTimeout: function (fn) { timers.set(++seq, fn); return seq; },
    clearTimeout: function (id) { timers.delete(id); },
    fetch: function (url, opts) {
        return new Promise(function (resolve) { pending.push({ url: url, opts: opts, resolve: resolve }); });
    }
};

const dash = vm.runInNewContext(
    '({ parkingDrainRequest: null, parkingDrainSnapshot: null, PARKING_DRAIN_POLL_MS: 60000, PARKING_DRAIN_TIMEOUT_MS: 15000,\n'
    + html.slice(start, end) + ' })',
    context
);

const tick = function () { return new Promise(function (resolve) { setImmediate(resolve); }); };
const reply = function (req, payload) {
    req.resolve({ ok: true, json: function () { return Promise.resolve(payload); } });
};

(async function () {
    // Hidden initial load sends no fetch.
    dash.initParkingDrain();
    await tick();
    assert.strictEqual(pending.length, 0);

    // Becoming visible and firing focus + pageshow triggers only one in-flight request.
    document.hidden = false;
    events.focus();
    events.pageshow();
    await tick();
    assert.strictEqual(pending.length, 1);
    assert.strictEqual(pending[0].url, '/api/parking/current');

    // Timeout releases parkingDrainRequest and hides stale text.
    assert.strictEqual(timers.size, 1);
    const timeoutFn = timers.values().next().value;
    timeoutFn();
    await dash.parkingDrainRequest;
    assert.strictEqual(dash.parkingDrainRequest, null);
    assert.strictEqual(node.hidden, true);
    assert.strictEqual(timers.size, 0);

    // Next focus triggers a fresh request and preserves isLive: true semantics.
    events.focus();
    await tick();
    assert.strictEqual(pending.length, 2);
    reply(pending[1], {
        success: true,
        current: {
            open: true,
            startedMs: Date.now() - 3600000,
            energy: { live: true, socDelta: -2.0, kwh: -0.4 }
        }
    });
    await dash.parkingDrainRequest;
    assert.strictEqual(dash.parkingDrainSnapshot.isLive, true);
    assert.strictEqual(node.textContent, 'dashboard.parked_drain_kwh:2.0%');
    assert.strictEqual(node.hidden, false);

    // Completed fallback does not set isLive: true.
    events.visibilitychange();
    await tick();
    assert.strictEqual(pending.length, 3);
    reply(pending[2], { success: false });
    await tick();
    await tick();
    assert.strictEqual(pending.length, 4);
    assert(pending[3].url.indexOf('/api/performance/parking-delta') === 0);
    reply(pending[3], { available: true, onTs: Date.now(), deltaSoc: -1.5, deltaKwh: -0.3 });
    await dash.parkingDrainRequest;
    assert.notStrictEqual(dash.parkingDrainSnapshot.isLive, true);
    assert.strictEqual(node.textContent, 'dashboard.last_parked_drain_kwh:1.5%');

    console.log('parking_drain_dashboard_harness: ALL CHECKS PASSED');
})().catch(function (err) {
    console.error(err);
    process.exit(1);
});
