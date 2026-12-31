'use strict';

// Guards the Surveillance Schedule toggle-off persistence fix (#40):
// 1) Turning OFF #scheduleEnabled when a schedule is currently persisted MUST
//    immediately POST { scheduleEnabled: false } (preserving server rules).
// 2) Failed disable POST rolls back checkbox, panel visibility, and badge.
// 3) Toggling ON/OFF when not persisted does NOT fire redundant POSTs.
// 4) #scheduleSummary stays outside #scheduleContent and reflects off state.
// 5) surveillance.html busts roi-schedule.js cache to ?v=6 and i18n stays intact.
//
// Run with: node app/src/test/js/schedule_toggle_save_harness.js
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const repoRoot = path.resolve(__dirname, '../../../..');
const read = function (rel) {
    return fs.readFileSync(path.join(repoRoot, rel), 'utf8');
};

const html = read('app/src/main/assets/web/local/surveillance.html');
assert(html.includes('../shared/roi-schedule.js?v=6'), 'surveillance.html must bump roi-schedule.js?v=6');

const contentStart = html.indexOf('<div id="scheduleContent"');
const summaryPos = html.indexOf('id="scheduleSummary"');
assert(contentStart > 0 && summaryPos > contentStart, 'missing scheduleContent/scheduleSummary');
const between = html.slice(contentStart, summaryPos);
// Inside #scheduleContent there are 4 nested <div> blocks (hint, rulesList, btn wrapper) + container itself.
// Verify #scheduleContent closes before #scheduleSummary.
let depth = 0;
let closedAt = -1;
const divTagRe = /<\/?div\b[^>]*>/gi;
let match;
while ((match = divTagRe.exec(between)) !== null) {
    if (match[0].startsWith('</')) {
        depth--;
        if (depth === 0) {
            closedAt = match.index;
            break;
        }
    } else if (!match[0].endsWith('/>')) {
        depth++;
    }
}
assert(closedAt > 0, '#scheduleSummary must sit outside #scheduleContent');

const en = JSON.parse(read('app/src/main/assets/web/i18n/en.json'));
const zhCn = JSON.parse(read('app/src/main/assets/web/i18n/zh-CN.json'));
const zhTw = JSON.parse(read('app/src/main/assets/web/i18n/zh-TW.json'));
[
    ['en.json', en],
    ['zh-CN.json', zhCn],
    ['zh-TW.json', zhTw]
].forEach(function (pair) {
    const label = pair[0];
    const data = pair[1];
    assert(data.surveillance && data.surveillance.schedule_enable_desc, label + ' missing schedule_enable_desc');
    assert(data.surveillance && data.surveillance.schedule_hint, label + ' missing schedule_hint');
    assert(data.roi && data.roi.schedule_off, label + ' missing roi.schedule_off');
});
assert(!zhTw.roi.schedule_off.includes('不啟用監控'), 'zh-TW roi.schedule_off must not invert semantics');
assert(zhTw.surveillance.schedule_hint.includes('也不會啟動'), 'zh-TW schedule_hint must not be truncated');

const src = read('app/src/main/assets/web/shared/roi-schedule.js');
const marker = 'var ScheduleEditor = (function() {';
const schedStart = src.indexOf(marker);
assert(schedStart >= 0, 'missing ScheduleEditor module');
const schedSrc = src.slice(schedStart);

function createEl(id) {
    return {
        id: id,
        checked: false,
        disabled: false,
        textContent: '',
        className: '',
        innerHTML: '',
        style: { display: 'none', cssText: '', opacity: '', cursor: '', color: '' },
        children: [],
        appendChild: function (c) { this.children.push(c); return c; }
    };
}

function makeEnv(fetchImpl) {
    const elements = {
        scheduleEnabled: createEl('scheduleEnabled'),
        scheduleContent: createEl('scheduleContent'),
        scheduleBadge: createEl('scheduleBadge'),
        scheduleSaveBtn: createEl('scheduleSaveBtn'),
        scheduleSummary: createEl('scheduleSummary'),
        scheduleRulesList: createEl('scheduleRulesList')
    };
    const toasts = [];
    const ctx = {
        console: console,
        Date: Date,
        Intl: Intl,
        JSON: JSON,
        Error: Error,
        parseInt: parseInt,
        Promise: Promise,
        fetch: fetchImpl,
        window: {
            BYD: {
                i18n: {
                    getLang: function () { return 'zh-CN'; },
                    t: function (k, params) {
                        if (params && typeof params.n !== 'undefined') return k + ':' + params.n;
                        return k;
                    },
                    onChange: function () {}
                }
            }
        },
        document: {
            getElementById: function (id) { return elements[id] || null; },
            createElement: function (tag) { return createEl(tag); }
        },
        _roiToast: function (msg, level) { toasts.push({ msg: msg, level: level }); }
    };
    ctx.BYD = ctx.window.BYD;
    vm.runInNewContext(schedSrc, ctx);
    return { ScheduleEditor: ctx.ScheduleEditor, elements: elements, toasts: toasts };
}

function flush() {
    return new Promise(function (resolve) { setImmediate(resolve); });
}

(async function () {
    const sampleRule = { days: [1, 2, 3, 4, 5], startHour: 18, startMin: 0, endHour: 8, endMin: 0 };

    // Case 1: persisted ON -> toggle OFF immediately posts { scheduleEnabled: false } without wiping rules.
    const posts1 = [];
    const env1 = makeEnv(function (url, opts) {
        if (!opts || !opts.method) {
            return Promise.resolve({
                ok: true,
                json: function () { return Promise.resolve({ scheduleEnabled: true, scheduleRules: [sampleRule] }); }
            });
        }
        posts1.push({ url: url, body: JSON.parse(opts.body) });
        return Promise.resolve({
            ok: true,
            json: function () { return Promise.resolve({ success: true }); }
        });
    });
    await env1.ScheduleEditor.init();
    assert.strictEqual(env1.elements.scheduleEnabled.checked, true);
    assert.strictEqual(env1.elements.scheduleContent.style.display, 'block');
    assert.strictEqual(env1.elements.scheduleBadge.textContent, 'roi.badge_on');

    env1.elements.scheduleEnabled.checked = false;
    env1.ScheduleEditor.toggle();
    await flush();

    assert.strictEqual(posts1.length, 1, 'toggle OFF must POST immediately when persisted ON');
    assert.strictEqual(posts1[0].url, '/api/surveillance/config');
    assert.deepStrictEqual(posts1[0].body, { scheduleEnabled: false });
    assert.strictEqual(env1.elements.scheduleContent.style.display, 'none');
    assert.strictEqual(env1.elements.scheduleBadge.textContent, 'roi.badge_off');
    assert.strictEqual(env1.elements.scheduleBadge.className, 'status-badge inactive');
    assert.strictEqual(env1.elements.scheduleSummary.textContent, 'roi.schedule_off');
    assert.strictEqual(env1.elements.scheduleEnabled.disabled, false);
    assert.strictEqual(env1.toasts[0].level, 'success');

    // Re-enable without saving -> no POST yet, rules still visible in editor.
    env1.elements.scheduleEnabled.checked = true;
    env1.ScheduleEditor.toggle();
    await flush();
    assert.strictEqual(posts1.length, 1, 'toggle ON must wait for Save');
    assert.strictEqual(env1.elements.scheduleContent.style.display, 'block');
    assert.strictEqual(env1.elements.scheduleBadge.textContent, 'roi.editing');

    // Close again while persistedEnabled is false -> no redundant POST.
    env1.elements.scheduleEnabled.checked = false;
    env1.ScheduleEditor.toggle();
    await flush();
    assert.strictEqual(posts1.length, 1, 'toggle OFF when not persisted must not POST');
    assert.strictEqual(env1.elements.scheduleContent.style.display, 'none');
    assert.strictEqual(env1.elements.scheduleBadge.textContent, 'roi.badge_off');

    // Case 2: persisted ON -> toggle OFF fails (HTTP 500) -> rollback cleanly.
    const env2 = makeEnv(function (url, opts) {
        if (!opts || !opts.method) {
            return Promise.resolve({
                ok: true,
                json: function () { return Promise.resolve({ scheduleEnabled: true, scheduleRules: [sampleRule] }); }
            });
        }
        return Promise.resolve({ ok: false, status: 500, json: function () { return Promise.resolve({}); } });
    });
    await env2.ScheduleEditor.init();
    env2.elements.scheduleEnabled.checked = false;
    env2.ScheduleEditor.toggle();
    await flush();

    assert.strictEqual(env2.elements.scheduleEnabled.checked, true, 'failed disable must revert checkbox');
    assert.strictEqual(env2.elements.scheduleContent.style.display, 'block', 'failed disable must re-show content');
    assert.strictEqual(env2.elements.scheduleBadge.textContent, 'roi.badge_on');
    assert.strictEqual(env2.elements.scheduleBadge.className, 'status-badge active');
    assert.strictEqual(env2.elements.scheduleEnabled.disabled, false);
    assert.strictEqual(env2.toasts[0].level, 'error');

    // Case 3: loadConfig with scheduleEnabled=false and existing rules stays collapsed with summary visible.
    const posts3 = [];
    const env3 = makeEnv(function (url, opts) {
        if (!opts || !opts.method) {
            return Promise.resolve({
                ok: true,
                json: function () { return Promise.resolve({ scheduleEnabled: false, scheduleRules: [sampleRule] }); }
            });
        }
        posts3.push({ url: url, body: JSON.parse(opts.body) });
        return Promise.resolve({
            ok: true,
            json: function () { return Promise.resolve({ success: true }); }
        });
    });
    await env3.ScheduleEditor.init();
    assert.strictEqual(env3.elements.scheduleEnabled.checked, false);
    assert.strictEqual(env3.elements.scheduleContent.style.display, 'none');
    assert.strictEqual(env3.elements.scheduleSummary.textContent, 'roi.schedule_off');

    // Enable -> save -> then toggle OFF must immediately POST because save() updated persistedEnabled=true.
    env3.elements.scheduleEnabled.checked = true;
    env3.ScheduleEditor.toggle();
    env3.ScheduleEditor.save();
    await flush();
    assert.strictEqual(posts3.length, 1);
    assert.strictEqual(posts3[0].body.scheduleEnabled, true);
    assert.strictEqual(posts3[0].body.scheduleRules.length, 1);

    env3.elements.scheduleEnabled.checked = false;
    env3.ScheduleEditor.toggle();
    await flush();
    assert.strictEqual(posts3.length, 2, 'toggle OFF after save(true) must POST immediately');
    assert.deepStrictEqual(posts3[1].body, { scheduleEnabled: false });
    assert.strictEqual(env3.elements.scheduleBadge.textContent, 'roi.badge_off');

    console.log('OK: schedule_toggle_save_harness passed');
})().catch(function (err) {
    console.error(err);
    process.exit(1);
});
