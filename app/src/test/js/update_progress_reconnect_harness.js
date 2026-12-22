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
assert(source.includes("tunnelType !== 'none'"), 'showConfirmModal must not render a stable tunnel row for tunnelType=none');

// Extract and verify tunnel warning / display-name helpers in an isolated VM.
const vm = require('vm');
const helpersStart = source.indexOf('function shouldWarnTunnelRotation(');
const helpersEnd = source.indexOf('function showConfirmModal(', helpersStart);
assert(helpersStart !== -1 && helpersEnd !== -1, 'update-flow.js must define shouldWarnTunnelRotation and formatTunnelDisplayName');
const helpersCtx = {};
vm.runInNewContext(source.slice(helpersStart, helpersEnd), helpersCtx);

assert.strictEqual(
    helpersCtx.shouldWarnTunnelRotation({ tunnelUrlMayChange: true }, '192.168.1.50', '/'),
    false,
    'LAN IP must suppress quick-tunnel rotation warning even if backend reports tunnelUrlMayChange=true'
);
assert.strictEqual(
    helpersCtx.shouldWarnTunnelRotation({ tunnelUrlMayChange: true }, '10.87.37.85', '/'),
    false,
    '10.x private IP must suppress quick-tunnel rotation warning'
);
assert.strictEqual(
    helpersCtx.shouldWarnTunnelRotation({ tunnelUrlMayChange: true }, '100.100.10.5', '/'),
    false,
    'Tailscale CGNAT IP must suppress quick-tunnel rotation warning'
);
assert.strictEqual(
    helpersCtx.shouldWarnTunnelRotation({ tunnelUrlMayChange: true }, 'car.example.com', '/app/overdrive/'),
    false,
    'fnOS /app/ gateway path must suppress quick-tunnel rotation warning'
);
assert.strictEqual(
    helpersCtx.shouldWarnTunnelRotation({ tunnelUrlMayChange: false }, 'demo-123.trycloudflare.com', '/'),
    true,
    '.trycloudflare.com host must always show quick-tunnel rotation warning'
);
assert.strictEqual(
    helpersCtx.shouldWarnTunnelRotation({ tunnelUrlMayChange: false }, '12.154.179.86', '/'),
    false,
    'non-rotating preview on non-trycloudflare host must not warn'
);
assert.strictEqual(
    helpersCtx.shouldWarnTunnelRotation({ tunnelUrlMayChange: true }, 'demo.example.com', '/'),
    true,
    'rotating preview on unknown external host should warn'
);
assert.strictEqual(helpersCtx.formatTunnelDisplayName('wireguard'), 'WireGuard');
assert.strictEqual(helpersCtx.formatTunnelDisplayName('tailscale'), 'Tailscale');
assert.strictEqual(helpersCtx.formatTunnelDisplayName('zrok'), 'Zrok');
assert.strictEqual(helpersCtx.formatTunnelDisplayName('cloudflared'), 'Cloudflared');
assert.strictEqual(helpersCtx.formatTunnelDisplayName('custom'), 'custom');

console.log('update_progress_reconnect_harness: all checks passed');
