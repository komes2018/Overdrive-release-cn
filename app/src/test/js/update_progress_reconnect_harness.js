'use strict';

// Verify update-flow.js progress polling handles:
// 1) Gateway HTTP 502 JSON during daemon restart -> enters reconnect mode cleanly (no blank modal)
// 2) Missed disconnect (phone screen off) where new daemon returns phase="idle" -> checks /status & reloads
// 3) Error phase -> renders p.error detail in #updMsg and reveals #updErrorActions
//
// Run with: node app/src/test/js/update_progress_reconnect_harness.js
const assert = require('assert');
const fs = require('fs');
const path = require('path');

const source = fs.readFileSync(
    path.resolve(__dirname, '../../main/assets/web/shared/update-flow.js'),
    'utf8'
);

// Static structural guards on update-flow.js critical reconnect paths
assert(source.includes("if (!r.ok) {"), 'startProgressPolling must reject non-2xx gateway responses (e.g. 502 JSON)');
assert(source.includes("if (!p || typeof p.phase !== 'string' || !p.phase)"), 'startProgressPolling must reject JSON without phase');
assert(source.includes('checkCompletedAfterIdle()'), 'idle after active phase must check /status so modal never hangs');
assert(source.includes('pollInFlight'), 'progress polling must enforce single-flight');
assert(source.includes('probeInFlight'), 'reconnect polling must enforce single-flight');
assert(source.includes('updManualReloadBtn'), 'reconnect card must expose manual refresh button');
assert(source.includes('updSuccessReloadBtn'), 'success card must expose manual refresh fallback button');
assert(source.includes('updErrorActions'), 'error state must expose close action');
assert(source.includes("if (p.phase === 'error' && p.error)"), 'error state must surface p.error detail in modal');
assert(!/\?\.|\?\?/.test(source), 'update-flow.js must remain Chrome 58 WebView safe (no ?. or ??)');

console.log('update_progress_reconnect_harness: all checks passed');
