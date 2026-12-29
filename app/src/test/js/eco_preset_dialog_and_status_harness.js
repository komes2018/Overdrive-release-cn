'use strict';

// Run with: node app/src/test/js/eco_preset_dialog_and_status_harness.js
// Verifies the Parked Sentry Only (Eco) preset uses BYD.utils.confirmDialog
// (never window.confirm), accurately tracks all 6 axes (including low-power
// mode, blind-spot, recording mode, and OEM driving capture), and refreshes
// preset status even when unified_config lastModified has not advanced.
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const repoRoot = path.resolve(__dirname, '../../../..');
const survSrc = fs.readFileSync(path.join(repoRoot, 'app/src/main/assets/web/shared/surveillance.js'), 'utf8');
const recSrc = fs.readFileSync(path.join(repoRoot, 'app/src/main/assets/web/shared/recording.js'), 'utf8');
const zhPack = JSON.parse(fs.readFileSync(path.join(repoRoot, 'app/src/main/assets/web/i18n/zh-CN.json'), 'utf8'));
const enPack = JSON.parse(fs.readFileSync(path.join(repoRoot, 'app/src/main/assets/web/i18n/en.json'), 'utf8'));

function makeClassList(initial) {
    const set = new Set(initial || []);
    return {
        add(...names) { names.forEach((n) => set.add(n)); },
        remove(...names) { names.forEach((n) => set.delete(n)); },
        toggle(name, force) {
            if (force === undefined) {
                if (set.has(name)) { set.delete(name); return false; }
                set.add(name);
                return true;
            }
            if (force) set.add(name); else set.delete(name);
            return !!force;
        },
        contains(name) { return set.has(name); },
        toArray() { return Array.from(set).sort(); }
    };
}

function makeEl(id, initialClasses) {
    const attrs = {};
    return {
        id,
        textContent: '',
        checked: false,
        disabled: false,
        style: {},
        classList: makeClassList(initialClasses),
        setAttribute(k, v) { attrs[k] = String(v); },
        getAttribute(k) { return attrs[k]; },
        removeAttribute(k) { delete attrs[k]; },
        closest() { return { querySelector() { return null; } }; },
        querySelector() { return null; },
        querySelectorAll() { return []; }
    };
}

function lookupI18n(pack, key, params) {
    const parts = key.split('.');
    let cur = pack;
    for (const p of parts) {
        if (!cur || typeof cur !== 'object' || !(p in cur)) return key;
        cur = cur[p];
    }
    if (typeof cur !== 'string') return key;
    if (params && typeof params === 'object') {
        return cur.replace(/\{(\w+)\}/g, (_, name) => (params[name] != null ? String(params[name]) : '{' + name + '}'));
    }
    return cur;
}

function createSandbox({ src, filename, elementIds, lang, pack, fetchImpl, confirmImpl }) {
    const elements = {};
    for (const [id, classes] of Object.entries(elementIds)) {
        elements[id] = makeEl(id, classes);
    }
    const state = {
        confirmCalls: [],
        nativeConfirmCalls: 0,
        toasts: [],
        fetches: []
    };
    const sandbox = {
        console,
        JSON,
        Math,
        Date,
        Promise,
        setTimeout,
        clearTimeout,
        setInterval: () => 0,
        clearInterval: () => {},
        document: {
            visibilityState: 'visible',
            getElementById: (id) => elements[id] || null,
            querySelector: () => null,
            querySelectorAll: () => [],
            addEventListener: () => {}
        },
        window: {
            confirm: () => {
                state.nativeConfirmCalls += 1;
                throw new Error('window.confirm must not be called when BYD.utils.confirmDialog exists');
            }
        },
        fetch: async (url, opts) => {
            state.fetches.push({ url, opts: opts || {} });
            return fetchImpl(url, opts || {});
        }
    };
    sandbox.window.BYD = {
        i18n: {
            lang,
            t: (key, params) => lookupI18n(pack, key, params)
        },
        utils: {
            confirmDialog: async (opts) => {
                state.confirmCalls.push(opts);
                return confirmImpl ? confirmImpl(opts) : true;
            },
            toast: (msg, kind) => state.toasts.push({ msg, kind })
        }
    };
    sandbox.BYD = sandbox.window.BYD;
    sandbox.window.document = sandbox.document;
    sandbox.window.fetch = sandbox.fetch;
    vm.createContext(sandbox);
    vm.runInContext(src, sandbox, { filename });
    return { sandbox, elements, state };
}

function makePreset({ active, missingAxes, components }) {
    return {
        presetId: 'parked_sentry_only',
        active,
        lowPowerActive: components.lowPowerWhileParked,
        cameraMode: 'default',
        handoverPolicy: 'acc_auto_release',
        safeSwitchOnly: true,
        missingAxes,
        components
    };
}

function jsonResp(body, ok = true) {
    return { ok, json: async () => body };
}

async function flushMicrotasks() {
    for (let i = 0; i < 6; i++) {
        await Promise.resolve();
    }
}

async function testSurveillancePage() {
    const activePreset = makePreset({
        active: true,
        missingAxes: [],
        components: {
            operatingMode: 'onAndOff',
            surveillanceEnabled: true,
            recordingMode: 'NONE',
            oemRecordingMode: 'off',
            blindSpotEnabled: false,
            lowPowerWhileParked: true
        }
    });
    const blindspotConflictPreset = makePreset({
        active: false,
        missingAxes: ['blindspot'],
        components: {
            operatingMode: 'onAndOff',
            surveillanceEnabled: true,
            recordingMode: 'NONE',
            oemRecordingMode: 'off',
            blindSpotEnabled: true,
            lowPowerWhileParked: true
        }
    });

    let confirmAnswer = false;
    let reloadPreset = blindspotConflictPreset;
    let presetPostCalls = 0;
    const { sandbox, elements, state } = createSandbox({
        src: survSrc,
        filename: 'surveillance.js',
        elementIds: {
            ecoPresetBadge: ['status-badge', 'inactive'],
            btnApplyEcoPreset: ['btn', 'btn-primary'],
            ecoPresetStatusDetail: [],
            ecoPresetPolicyText: [],
            survLowPowerMode: [],
            survEnabled: [],
            survStatusBadge: ['status-badge', 'inactive']
        },
        lang: 'zh-CN',
        pack: zhPack,
        confirmImpl: () => confirmAnswer,
        fetchImpl: async (url) => {
            if (url === '/api/surveillance/preset') {
                presetPostCalls += 1;
                return jsonResp({
                    success: true,
                    deferred: false,
                    lastModified: 2000,
                    preset: JSON.parse(JSON.stringify(activePreset))
                });
            }
            if (url === '/api/surveillance/config') {
                return jsonResp({
                    success: true,
                    config: {
                        lastModified: 2000,
                        parkedSentryOnlyPreset: reloadPreset
                    }
                });
            }
            if (url === '/api/settings/unified') {
                return jsonResp({ success: true, config: {} });
            }
            return jsonResp({ success: true });
        }
    });

    const surv = sandbox.window.BYD.surveillance;
    surv.config.operatingMode = 'onAndOff';
    surv.config.enabled = true;
    surv.config.lowPowerWhileParked = false;
    surv.config.parkedSentryOnlyPreset = makePreset({
        active: false,
        missingAxes: ['low_power'],
        components: {
            operatingMode: 'onAndOff',
            surveillanceEnabled: true,
            recordingMode: 'NONE',
            oemRecordingMode: 'off',
            blindSpotEnabled: false,
            lowPowerWhileParked: false
        }
    });

    // 1. Missing lowPowerWhileParked renders inactive + primary button + explicit missing reason
    surv.renderParkedSentryPresetUI();
    assert.strictEqual(elements.ecoPresetBadge.classList.contains('inactive'), true);
    assert.strictEqual(elements.btnApplyEcoPreset.classList.contains('btn-primary'), true);
    assert.strictEqual(elements.btnApplyEcoPreset.classList.contains('btn-secondary'), false);
    assert.strictEqual(elements.ecoPresetStatusDetail.style.display, '');
    assert.ok(elements.ecoPresetStatusDetail.textContent.includes('驻车低功耗模式未开启'));

    // 2. Canceling the themed confirmDialog does not POST or call window.confirm
    confirmAnswer = false;
    await surv.applyParkedSentryOnlyPreset();
    assert.strictEqual(state.nativeConfirmCalls, 0);
    assert.strictEqual(state.confirmCalls.length, 1);
    assert.strictEqual(state.confirmCalls[0].title, zhPack.surveillance.eco_preset_confirm_title);
    assert.strictEqual(state.confirmCalls[0].body, zhPack.surveillance.eco_preset_confirm);
    assert.strictEqual(state.confirmCalls[0].confirmLabel, zhPack.surveillance.eco_preset_confirm_ok);
    assert.strictEqual(state.confirmCalls[0].cancelLabel, zhPack.common.cancel);
    assert.strictEqual(presetPostCalls, 0);

    // 3. Confirming applies preset, updates timestamp, switches button to btn-secondary, shows ready hint
    confirmAnswer = true;
    surv.updateUI = function () { this.renderParkedSentryPresetUI(); };
    await surv.applyParkedSentryOnlyPreset();
    assert.strictEqual(presetPostCalls, 1);
    assert.strictEqual(surv.lastConfigTimestamp, 2000);
    assert.strictEqual(elements.ecoPresetBadge.classList.contains('active'), true);
    assert.strictEqual(elements.ecoPresetBadge.textContent, zhPack.surveillance.eco_preset_active);
    assert.strictEqual(elements.btnApplyEcoPreset.classList.contains('btn-secondary'), true);
    assert.strictEqual(elements.btnApplyEcoPreset.classList.contains('btn-primary'), false);
    assert.strictEqual(elements.btnApplyEcoPreset.textContent, zhPack.surveillance.eco_preset_reapply);
    assert.strictEqual(elements.ecoPresetStatusDetail.textContent, zhPack.surveillance.eco_preset_status_ready);

    // 4. Turning off low-power toggle immediately flips badge back to inactive
    elements.survLowPowerMode.checked = false;
    surv.toggleLowPowerMode();
    await flushMicrotasks();
    assert.strictEqual(surv.config.parkedSentryOnlyPreset.active, false);
    assert.strictEqual(elements.ecoPresetBadge.classList.contains('inactive'), true);
    assert.strictEqual(elements.btnApplyEcoPreset.classList.contains('btn-primary'), true);
    assert.ok(elements.ecoPresetStatusDetail.textContent.includes('驻车低功耗模式未开启'));

    // 5. Re-applying from active state uses re-sync dialog copy
    surv.config.parkedSentryOnlyPreset = JSON.parse(JSON.stringify(activePreset));
    surv.config.lowPowerWhileParked = true;
    confirmAnswer = false;
    await surv.applyParkedSentryOnlyPreset();
    assert.strictEqual(state.confirmCalls.length, 3);
    assert.strictEqual(state.confirmCalls[2].title, zhPack.surveillance.eco_preset_reapply_confirm_title);
    assert.strictEqual(state.confirmCalls[2].confirmLabel, zhPack.surveillance.eco_preset_reapply_confirm_ok);

    // 6. reloadConfig refreshes preset status even when lastModified === lastConfigTimestamp
    surv.hasUnsavedChanges = false;
    surv.refreshTelegramAvailability = () => {};
    surv.loadOemDashcam = () => {};
    surv.loadOemNativeDvr = () => {};
    surv.loadSurveillanceLayout = () => {};
    surv.lastConfigTimestamp = 2000;
    reloadPreset = blindspotConflictPreset;
    await surv.reloadConfig();
    assert.strictEqual(surv.config.parkedSentryOnlyPreset.active, false);
    assert.strictEqual(elements.ecoPresetBadge.classList.contains('inactive'), true);
    assert.ok(elements.ecoPresetStatusDetail.textContent.includes('转向盲区保活已开启'));
}

async function testRecordingPage() {
    const activePreset = makePreset({
        active: true,
        missingAxes: [],
        components: {
            operatingMode: 'onAndOff',
            surveillanceEnabled: true,
            recordingMode: 'NONE',
            oemRecordingMode: 'off',
            blindSpotEnabled: false,
            lowPowerWhileParked: true
        }
    });
    let presetPostCalls = 0;
    const { sandbox, elements, state } = createSandbox({
        src: recSrc,
        filename: 'recording.js',
        elementIds: {
            recEcoPresetBadge: ['status-badge', 'inactive'],
            btnRecApplyEcoPreset: ['btn', 'btn-primary'],
            recEcoPresetStatusDetail: []
        },
        lang: 'en',
        pack: enPack,
        confirmImpl: () => true,
        fetchImpl: async (url) => {
            if (url === '/api/surveillance/preset') {
                presetPostCalls += 1;
                return jsonResp({
                    success: true,
                    deferred: true,
                    lastModified: 3000,
                    preset: activePreset
                });
            }
            return jsonResp({ success: true });
        }
    });

    const rec = sandbox.window.BYD.recording;
    rec._ecoPreset = JSON.parse(JSON.stringify(activePreset));
    rec.config.recordingMode = 'NONE';
    rec.config.oemRecordingMode = 'off';
    rec.updateUI = function () { this.renderEcoPresetBanner(); };

    rec.renderEcoPresetBanner();
    assert.strictEqual(elements.recEcoPresetBadge.classList.contains('active'), true);
    assert.strictEqual(elements.btnRecApplyEcoPreset.classList.contains('btn-secondary'), true);
    assert.strictEqual(elements.recEcoPresetStatusDetail.textContent, enPack.surveillance.eco_preset_status_ready);

    // Switching OEM driving capture on updates banner immediately
    rec.markChanged = () => {};
    rec.setOemRecordingMode('continuous');
    assert.strictEqual(elements.recEcoPresetBadge.classList.contains('inactive'), true);
    assert.strictEqual(elements.btnRecApplyEcoPreset.classList.contains('btn-primary'), true);
    assert.ok(elements.recEcoPresetStatusDetail.textContent.includes(enPack.surveillance.eco_preset_axis_oem_driving_recording));

    // Applying preset uses themed confirmDialog and deferred toast
    await rec.applyParkedSentryOnlyPreset();
    assert.strictEqual(state.nativeConfirmCalls, 0);
    assert.strictEqual(state.confirmCalls.length, 1);
    assert.strictEqual(state.confirmCalls[0].title, enPack.surveillance.eco_preset_confirm_title);
    assert.strictEqual(presetPostCalls, 1);
    assert.strictEqual(rec.lastConfigTimestamp, 3000);
    assert.strictEqual(elements.recEcoPresetBadge.classList.contains('active'), true);
    assert.strictEqual(elements.btnRecApplyEcoPreset.classList.contains('btn-secondary'), true);
    assert.strictEqual(state.toasts[0].msg, enPack.surveillance.eco_preset_applied_deferred);
}

(async () => {
    await testSurveillancePage();
    await testRecordingPage();
    console.log('eco_preset_dialog_and_status_harness: ALL CHECKS PASSED');
})().catch((e) => {
    console.error(e);
    process.exit(1);
});
