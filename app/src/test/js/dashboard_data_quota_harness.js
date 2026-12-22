'use strict';

// Verify web dashboard and notifications.html cellular data quota UI contracts:
// 1) index.html dashNetChip supports unlimited (net.unlimited / limitBytes <= 0),
//    fractional/integer GB formatting, and keeps Wi-Fi green (unmetered).
// 2) notifications.html contains #mobileDataQuotaSection, inputs, /api/network/data-quota,
//    and Chrome 58 ES5 safe inline code (no ?. or ??).
//
// Run with: node app/src/test/js/dashboard_data_quota_harness.js
const assert = require('assert');
const fs = require('fs');
const path = require('path');

const repoRoot = path.resolve(__dirname, '../../../..');
const indexHtml = fs.readFileSync(path.join(repoRoot, 'app/src/main/assets/web/local/index.html'), 'utf8');
const notifHtml = fs.readFileSync(path.join(repoRoot, 'app/src/main/assets/web/local/notifications.html'), 'utf8');
const coreJs = fs.readFileSync(path.join(repoRoot, 'app/src/main/assets/web/shared/core.js'), 'utf8');
const notifLogJs = fs.readFileSync(path.join(repoRoot, 'app/src/main/assets/web/shared/notif-log.js'), 'utf8');

// Check index.html dashNetChip block
const chipStart = indexHtml.indexOf("var netChip = document.getElementById('dashNetChip');");
const chipEnd = indexHtml.indexOf("setChip('dashNetChip', netChipText, netChipClass);", chipStart);
assert(chipStart > 0 && chipEnd > chipStart, 'index.html must contain dashNetChip rendering block');
const chipBlock = indexHtml.slice(chipStart, chipEnd);
assert(chipBlock.includes('net.unlimited === true'), 'dashNetChip must respect net.unlimited');
assert(chipBlock.includes('net.limitBytes <= 0'), 'dashNetChip must treat limitBytes <= 0 as unlimited without falling back to 5G');
assert(chipBlock.includes("dashboard.net_unlimited"), 'dashNetChip must localize unlimited label');
assert(chipBlock.includes("limitGb.toFixed(1)"), 'dashNetChip must format fractional GB limits');
assert(!/\?\.|\?\?/.test(chipBlock), 'dashNetChip block must remain Chrome 58 ES5 safe');
assert(chipBlock.includes("netType === 'wifi'") && chipBlock.includes("netChipClass = 'good'"), 'Wi-Fi chip must remain unmetered/good');

// Check notifications.html MobileDataQuota section & ES5 module
assert(notifHtml.includes('id="mobileDataQuotaSection" data-tab="vehicle"'), 'notifications.html must place quota card in Vehicle tab');
assert(notifHtml.includes('id="dataQuotaLimitGb"'), 'notifications.html must include limit GB input');
assert(notifHtml.includes('id="dataQuotaAlertEnabled"'), 'notifications.html must include alert toggle');
assert(notifHtml.includes('id="dataQuotaThresholdPct"'), 'notifications.html must include threshold % input');
assert(notifHtml.includes("MobileDataQuota.load()"), 'notifications.html must hydrate MobileDataQuota on load');

const modStart = notifHtml.indexOf('window.MobileDataQuota = (function () {');
const modEnd = notifHtml.indexOf('// ==================== ORIGIN GATE ====================', modStart);
assert(modStart > 0 && modEnd > modStart, 'notifications.html must define window.MobileDataQuota');
const modBlock = notifHtml.slice(modStart, modEnd);
assert(modBlock.includes('/api/network/data-quota'), 'MobileDataQuota must use /api/network/data-quota');
assert(!/\?\.|\?\?/.test(modBlock), 'MobileDataQuota must remain Chrome 58 ES5 safe');

// Check core.js & notif-log.js integration
assert(coreJs.includes('net.unlimited === true'), 'core.js sidebar network display must handle net.unlimited');
assert(notifLogJs.includes('legacy_cellular_quota_warn_title'), 'notif-log.js must localize legacy cellular quota warn title');
assert(notifLogJs.includes('legacy_cellular_quota_exceeded_title'), 'notif-log.js must localize legacy cellular quota exceeded title');

console.log('dashboard_data_quota_harness: all checks passed');
