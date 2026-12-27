'use strict';

// Verify update-flow.js transfer telemetry formatting, progress rendering,
// slow-download stall detection, and Chrome 58 ES5 compatibility.
//
// Run with: node app/src/test/js/update_transfer_metrics_harness.js
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const source = fs.readFileSync(
    path.resolve(__dirname, '../../main/assets/web/shared/update-flow.js'),
    'utf8'
);

// Chrome 58 safety guards
assert(!/\?\.|\?\?/.test(source), 'update-flow.js must not use optional chaining or nullish coalescing');
assert(!/\b(const|let)\s+/.test(source), 'update-flow.js must remain ES5 (no const/let)');
assert(!/=>/.test(source), 'update-flow.js must remain ES5 (no arrow functions)');

function makeElement(id) {
    return {
        id: id,
        textContent: '',
        innerHTML: '',
        style: { display: '', width: '', background: '' },
        classList: {
            _set: {},
            add: function (c) { this._set[c] = true; },
            remove: function (c) { delete this._set[c]; },
            contains: function (c) { return !!this._set[c]; }
        }
    };
}

const elements = {
    updPhase: makeElement('updPhase'),
    updMsg: makeElement('updMsg'),
    updFill: makeElement('updFill'),
    updMeta: makeElement('updMeta'),
    updSize: makeElement('updSize'),
    updSpeed: makeElement('updSpeed'),
    updErrorActions: makeElement('updErrorActions')
};

const translations = {
    'update.phase_queued': '排队准备...',
    'update.phase_downloading': '正在下载 APK…',
    'update.phase_verifying': '校验安装包…',
    'update.phase_stopping': '正在停止守护进程…',
    'update.phase_installing': '正在安装中…',
    'update.phase_error': '失败',
    'update.package_size': '安装包 {size}',
    'update.downloaded_size': '已下载 {size}',
    'update.download_stalled': '下载似乎已卡住'
};

let fakeNow = 1000;
const utilStart = source.indexOf('function formatUpdateBytes(');
const utilEnd = source.indexOf('function formatDate(', utilStart);
assert(utilStart !== -1 && utilEnd !== -1, 'update-flow.js must define formatUpdateBytes and formatUpdateSpeed');

const renderStart = source.indexOf('var _lastDlPercent = -2;');
const renderEnd = source.indexOf('// ─────────────────────── Reconnect ───────────────────────', renderStart);
assert(renderStart !== -1 && renderEnd !== -1, 'update-flow.js must define renderProgress block');

const sandbox = {
    $: function (id) { return elements[id] || null; },
    Date: { now: function () { return fakeNow; } },
    BYD: {
        i18n: {
            t: function (key, params) {
                let s = translations[key] || key;
                if (params) {
                    Object.keys(params).forEach(function (k) {
                        s = s.replace('{' + k + '}', params[k]);
                    });
                }
                return s;
            }
        }
    }
};

vm.runInNewContext(
    source.slice(utilStart, utilEnd) + '\n' + source.slice(renderStart, renderEnd),
    sandbox,
    { filename: 'update-flow-metrics.js' }
);

const MB = 1024 * 1024;
const KB = 1024;
const GB = 1024 * 1024 * 1024;

assert.strictEqual(sandbox.formatUpdateBytes(-1), '');
assert.strictEqual(sandbox.formatUpdateBytes(512), '512 B');
assert.strictEqual(sandbox.formatUpdateBytes(1536), '1.5 KB');
assert.strictEqual(sandbox.formatUpdateBytes(12 * KB), '12 KB');
assert.strictEqual(sandbox.formatUpdateBytes(68.5 * MB), '68.5 MB');
assert.strictEqual(sandbox.formatUpdateBytes(1.25 * GB), '1.25 GB');
assert.strictEqual(sandbox.formatUpdateSpeed(0), '');
assert.strictEqual(sandbox.formatUpdateSpeed(2.5 * MB), '2.5 MB/s');

// Queued shows known package size without speed
sandbox.renderProgress({ phase: 'queued', percent: 0, totalBytes: 68.5 * MB, downloadedBytes: 0, speedBytesPerSec: 0, message: '排队中' });
assert.strictEqual(elements.updMeta.style.display, 'flex');
assert.strictEqual(elements.updSize.textContent, '安装包 68.5 MB');
assert.strictEqual(elements.updSpeed.textContent, '');

// Determinate downloading shows downloaded / total (percent) and live speed, clearing duplicate msg
fakeNow = 2000;
sandbox.renderProgress({
    phase: 'downloading',
    percent: 42,
    downloadedBytes: 28.8 * MB,
    totalBytes: 68.5 * MB,
    speedBytesPerSec: 2.3 * MB,
    message: '正在下载安装包… 42%'
});
assert.strictEqual(elements.updMeta.style.display, 'flex');
assert.strictEqual(elements.updSize.textContent, '28.8 MB / 68.5 MB (42%)');
assert.strictEqual(elements.updSpeed.textContent, '2.3 MB/s');
assert.strictEqual(elements.updMsg.textContent, '');
assert.strictEqual(elements.updFill.style.width, '42%');

// Slow download: percent stays 42% for >60s but downloadedBytes advances -> NOT stalled
fakeNow = 50000;
sandbox.renderProgress({
    phase: 'downloading',
    percent: 42,
    downloadedBytes: 29.0 * MB,
    totalBytes: 68.5 * MB,
    speedBytesPerSec: 12 * KB,
    message: '正在下载安装包… 42%'
});
fakeNow = 80000;
sandbox.renderProgress({
    phase: 'downloading',
    percent: 42,
    downloadedBytes: 29.2 * MB,
    totalBytes: 68.5 * MB,
    speedBytesPerSec: 10 * KB,
    message: '正在下载安装包… 42%'
});
assert.strictEqual(elements.updMsg.textContent, '', 'byte progress must prevent false stall hint');
assert.strictEqual(elements.updSpeed.textContent, '10 KB/s');

// Indeterminate download (no totalBytes) shows downloaded bytes and speed
sandbox.renderProgress({
    phase: 'downloading',
    percent: -1,
    downloadedBytes: 4.5 * MB,
    totalBytes: -1,
    speedBytesPerSec: 512 * KB,
    message: '正在下载安装包…'
});
assert.strictEqual(elements.updSize.textContent, '已下载 4.5 MB');
assert.strictEqual(elements.updSpeed.textContent, '512 KB/s');
assert.strictEqual(elements.updMsg.textContent, '');

// Actual stall (>60s without percent or byte advance) shows stall message and clears speed
fakeNow = 150000;
sandbox.renderProgress({
    phase: 'downloading',
    percent: -1,
    downloadedBytes: 4.5 * MB,
    totalBytes: -1,
    speedBytesPerSec: 512 * KB,
    message: '正在下载安装包…'
});
assert.strictEqual(elements.updSpeed.textContent, '');
assert.strictEqual(elements.updMsg.textContent, '下载似乎已卡住');

// Verifying keeps package size and hides speed
sandbox.renderProgress({
    phase: 'verifying',
    percent: -1,
    downloadedBytes: 68.5 * MB,
    totalBytes: 68.5 * MB,
    speedBytesPerSec: 2 * MB,
    message: 'Verifying download...'
});
assert.strictEqual(elements.updMeta.style.display, 'flex');
assert.strictEqual(elements.updSize.textContent, '安装包 68.5 MB');
assert.strictEqual(elements.updSpeed.textContent, '');

// Installing holds package size and hides speed
sandbox.renderProgress({
    phase: 'installing',
    percent: 100,
    downloadedBytes: 68.5 * MB,
    totalBytes: 68.5 * MB,
    speedBytesPerSec: 0,
    message: 'Installing...'
});
assert.strictEqual(elements.updMeta.style.display, 'flex');
assert.strictEqual(elements.updSize.textContent, '安装包 68.5 MB');
assert.strictEqual(elements.updSpeed.textContent, '');

// Error hides meta row and surfaces error detail
sandbox.renderProgress({
    phase: 'error',
    percent: -1,
    downloadedBytes: 0,
    totalBytes: -1,
    speedBytesPerSec: 0,
    message: 'Install failed',
    error: 'Network timeout'
});
assert.strictEqual(elements.updMeta.style.display, 'none');
assert.strictEqual(elements.updSize.textContent, '');
assert.strictEqual(elements.updSpeed.textContent, '');
assert.strictEqual(elements.updMsg.textContent, 'Install failed — Network timeout');
assert.strictEqual(elements.updErrorActions.style.display, 'flex');

console.log('update_transfer_metrics_harness: all checks passed');
