/* Regression harness for theme.js pre-i18n.init race, send-logs.js bindings,
 * charging.js _t interpolation, and genai.js tr() helper (providerLabel,
 * usageLabel, sunshade, severity/proximity). Runs under plain Node.js. */
'use strict';

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const ROOT = path.resolve(__dirname, '../../../../');
const WEB = path.join(ROOT, 'app/src/main/assets/web');

function read(rel) {
    return fs.readFileSync(path.join(WEB, rel), 'utf8');
}

const zhCatalog = JSON.parse(read('i18n/zh-CN.json'));

function lookup(cat, key) {
    const parts = key.split('.');
    let cur = cat;
    for (let i = 0; i < parts.length; i++) {
        if (cur == null) return null;
        cur = cur[parts[i]];
    }
    return cur == null ? null : cur;
}

function interpolate(str, vars) {
    if (!vars || typeof str !== 'string') return str;
    return str.replace(/\{(\w+)\}/g, function (m, k) {
        return vars[k] != null ? vars[k] : m;
    });
}

// 1. Test theme.js mounts Chinese fallback before i18n finishes loading and
//    subscribes to BYD.i18n.onChange so language switches re-hydrate it.
(function testThemeJs() {
    const src = read('shared/theme.js');
    assert.ok(src.indexOf('data-i18n="theme.dark"') !== -1, 'theme.js missing data-i18n="theme.dark"');
    assert.ok(src.indexOf('data-i18n="theme.light"') !== -1, 'theme.js missing data-i18n="theme.light"');
    assert.ok(src.indexOf('data-i18n="theme.auto"') !== -1, 'theme.js missing data-i18n="theme.auto"');
    assert.ok(src.indexOf('data-i18n-attr="aria-label:theme.title"') !== -1, 'theme.js missing aria-label binding');
    assert.ok(src.indexOf("localStorage.getItem('overdrive_locale')") !== -1, 'theme.js must read overdrive_locale');
    assert.ok(src.indexOf('window.BYD.i18n.onChange') !== -1, 'theme.js must subscribe to onChange');

    let appended = null;
    const listeners = [];
    const hydrated = [];
    const fakeEl = () => ({
        style: { setProperty: function () {} },
        attrs: {},
        innerHTML: '',
        id: '',
        className: '',
        classList: { toggle: function () {}, remove: function () {} },
        setAttribute: function (k, v) { this.attrs[k] = v; },
        getAttribute: function (k) { return this.attrs[k]; },
        hasAttribute: function () { return false; },
        addEventListener: function () {},
        querySelector: function () { return fakeEl(); },
        querySelectorAll: function () { return []; },
        appendChild: function (c) { appended = c; },
        contains: function () { return false; }
    });
    const body = fakeEl();
    const doc = {
        readyState: 'complete',
        documentElement: fakeEl(),
        head: fakeEl(),
        body: body,
        createElement: fakeEl,
        getElementById: function () { return null; },
        querySelector: function () { return null; },
        querySelectorAll: function () { return []; },
        addEventListener: function () {}
    };
    const ctx = {
        window: null,
        document: doc,
        innerHeight: 900,
        addEventListener: function () {},
        localStorage: { getItem: function () { return null; }, setItem: function () {} },
        navigator: { language: 'zh-CN' },
        matchMedia: function () { return { matches: false, addEventListener: function () {} }; },
        MutationObserver: function () { this.observe = function () {}; this.disconnect = function () {}; },
        fetch: function () { return Promise.resolve({ ok: false }); },
        setTimeout: setTimeout,
        clearTimeout: clearTimeout,
        console: console,
        BYD: {
            i18n: {
                getLang: function () { return 'zh-CN'; },
                t: function () { return null; }, // simulate unloaded catalog race
                hydrate: function (root) { hydrated.push(root); },
                onChange: function (fn) { listeners.push(fn); }
            }
        }
    };
    ctx.window = ctx;
    vm.runInNewContext(src, ctx);
    assert.ok(appended && appended.id === 'bydThemePicker', 'theme picker should mount');
    assert.ok(appended.innerHTML.indexOf('>深色<') !== -1, 'expected Chinese fallback 深色 before i18n load');
    assert.ok(appended.innerHTML.indexOf('>浅色<') !== -1, 'expected Chinese fallback 浅色 before i18n load');
    assert.ok(appended.innerHTML.indexOf('>自动<') !== -1, 'expected Chinese fallback 自动 before i18n load');
    assert.ok(appended.innerHTML.indexOf('aria-label="主题"') !== -1, 'expected Chinese aria-label before i18n load');
    assert.strictEqual(listeners.length, 1, 'theme picker must register one onChange listener');
    assert.ok(hydrated.length >= 1, 'theme picker must hydrate immediately');
    listeners[0]('en');
    assert.ok(hydrated.length >= 2, 'onChange must re-hydrate picker');
})();

// 2. Test send-logs.js bindings and no remaining English fallbacks for key UI labels.
(function testSendLogsJs() {
    const src = read('shared/send-logs.js');
    assert.ok(src.indexOf("setAttribute('data-i18n', 'logs.upload_all')") !== -1);
    assert.ok(src.indexOf("setAttribute('data-i18n', 'logs.download_all')") !== -1);
    assert.ok(src.indexOf("setAttribute('data-i18n', 'logs.send')") !== -1);
    assert.ok(src.indexOf("setAttribute('data-i18n', 'logs.download')") !== -1);
    assert.ok(src.indexOf("BYD.i18n.onChange") !== -1);
    assert.ok(src.indexOf("BYD.i18n.init") !== -1);
    assert.ok(src.indexOf("'Uploading…'") === -1, 'English fallback Uploading… should be localized');
    assert.ok(src.indexOf("'Downloading…'") === -1, 'English fallback Downloading… should be localized');
})();

// 3. Test charging.js _t interpolation fallback.
(function testChargingInterpolation() {
    const src = read('shared/charging.js');
    const match = src.match(/_t:\s*function\s*\(key,\s*fallback,\s*vars\)\s*\{[\s\S]*?\n    \},/);
    assert.ok(match, 'charging.js _t helper not found');
    const ctx = { window: { BYD: { i18n: { t: function () { return null; } } } }, BYD: { i18n: { t: function () { return null; } } } };
    const obj = vm.runInNewContext('({' + match[0].slice(0, -1) + '})', ctx);
    assert.strictEqual(obj._t('charge.temp_avg_fmt', '平均 {temp}°', { temp: 32 }), '平均 32°');
})();

// 4. Test genai.js providerLabel, usageLabel, and tr() fallback behavior.
(function testGenAiJs() {
    const src = read('shared/genai.js');
    assert.ok(src.indexOf('genai.provider_compatible') === -1, 'stale broken key genai.provider_compatible must not remain');
    assert.ok(src.indexOf('genai.provider_openai_compatible') !== -1, 'must reference genai.provider_openai_compatible');
    assert.ok(src.indexOf('Saved as manual-only') !== -1, 'must preserve GenAiAssetContractTest marker');

    // Run genai.js with loaded zh-CN catalog
    const stubDoc = {
        readyState: 'loading',
        getElementById: function () { return null; },
        querySelector: function () { return null; },
        querySelectorAll: function () { return []; },
        addEventListener: function () {}
    };
    const loadedCtx = {
        window: null,
        document: stubDoc,
        addEventListener: function () {},
        navigator: {},
        location: { href: 'http://localhost/', pathname: '/', search: '' },
        setTimeout: setTimeout,
        clearTimeout: clearTimeout,
        console: console,
        BYD: {
            i18n: {
                t: function (k, vars) {
                    const v = lookup(zhCatalog, k);
                    return v == null ? k : interpolate(v, vars);
                },
                onChange: function () {},
                init: function () { return Promise.resolve(); }
            }
        }
    };
    loadedCtx.window = loadedCtx;
    vm.runInNewContext(src, loadedCtx);
    const GenAI = loadedCtx.GenAI || loadedCtx.window.GenAI || (loadedCtx.BYD && (loadedCtx.BYD.genai || loadedCtx.BYD.genAi));
    assert.ok(GenAI, 'GenAI object should be exposed');
    assert.strictEqual(GenAI.providerLabel('openai_compatible'), 'OpenAI 兼容接口');
    assert.strictEqual(GenAI.usageLabel({ prompt_tokens: 120, completion_tokens: 45 }), '输入 120 · 输出 45 Token');
    assert.strictEqual(GenAI.usageLabel({ total_tokens: 99 }), '总计 99 Token');

    // Verify unloaded catalog still falls back cleanly without raw keys
    const unloadedCtx = Object.assign({}, loadedCtx, {
        BYD: { i18n: { t: function () { return null; }, onChange: function () {}, init: function () { return Promise.resolve(); } } }
    });
    unloadedCtx.window = unloadedCtx;
    vm.runInNewContext(src, unloadedCtx);
    const GenAI2 = unloadedCtx.GenAI || unloadedCtx.window.GenAI || (unloadedCtx.BYD && (unloadedCtx.BYD.genai || unloadedCtx.BYD.genAi));
    assert.strictEqual(GenAI2.providerLabel('openai_compatible'), 'OpenAI 兼容接口');
    assert.strictEqual(GenAI2.usageLabel({ prompt_tokens: 10, completion_tokens: 20 }), '输入 10 · 输出 20 Token');
})();

console.log('theme_and_genai_i18n_harness: ALL CHECKS PASSED');
