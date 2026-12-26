'use strict';

// Run with: node app/src/test/js/currency_cny_locale_harness.js
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const coreSrc = fs.readFileSync(path.resolve(__dirname, '../../main/assets/web/shared/core.js'), 'utf8');
const chargingSrc = fs.readFileSync(path.resolve(__dirname, '../../main/assets/web/shared/charging.js'), 'utf8');
const tripsSrc = fs.readFileSync(path.resolve(__dirname, '../../main/assets/web/shared/trips.js'), 'utf8');
const chargingHtml = fs.readFileSync(path.resolve(__dirname, '../../main/assets/web/local/charging.html'), 'utf8');
const tripsHtml = fs.readFileSync(path.resolve(__dirname, '../../main/assets/web/local/trips.html'), 'utf8');

function extractHelpersFromCore() {
    const start = coreSrc.indexOf('BYD.formatCurrency = function');
    assert.ok(start >= 0, 'core.js must define BYD.formatCurrency');
    const end = coreSrc.indexOf('BYD.units =', start);
    assert.ok(end > start, 'core.js must have BYD.units after currency helpers');
    return coreSrc.slice(start, end);
}

function makeSandbox(langRef) {
    const elements = new Map();
    const document = {
        getElementById: id => elements.has(id) ? elements.get(id) : null,
        addEventListener() {},
        removeEventListener() {},
        querySelector: () => null,
        querySelectorAll: () => [],
        createElement: () => ({ style: {}, className: '', textContent: '', innerHTML: '' }),
        documentElement: { getAttribute: () => 'dark' },
        visibilityState: 'visible'
    };
    const BYD = {
        i18n: {
            getLang: () => langRef.value,
            t: key => key
        }
    };
    const windowObj = {
        BYD,
        addEventListener() {},
        removeEventListener() {},
        localStorage: { getItem: () => null, setItem() {} }
    };
    const sandbox = {
        BYD,
        window: windowObj,
        document,
        console: { log() {}, warn() {}, error() {} },
        setTimeout,
        clearTimeout,
        setInterval,
        clearInterval
    };
    vm.createContext(sandbox);
    vm.runInContext(extractHelpersFromCore(), sandbox, { filename: 'core-currency.js' });
    return { sandbox, elements, BYD };
}

function run() {
    // 1. HTML option values remain canonical 'CN¥' while default label drops 'CN'
    assert.ok(chargingHtml.includes('<option value="CN¥">¥ CNY</option>'),
        'charging.html must keep value="CN¥" and show "¥ CNY"');
    assert.ok(tripsHtml.includes('<option value="CN¥">¥ CNY</option>'),
        'trips.html must keep value="CN¥" and show "¥ CNY"');
    assert.ok(!chargingHtml.includes('>CN¥ CNY<'), 'charging.html must not hardcode CN¥ CNY label');
    assert.ok(!tripsHtml.includes('>CN¥ CNY<'), 'trips.html must not hardcode CN¥ CNY label');

    // 2. Added helpers stay ES5-safe (strip comments before scanning charging.js so its header note isn't flagged)
    const stripComments = s => s.replace(/\/\*[\s\S]*?\*\//g, '').replace(/(^|[^:])\/\/.*$/gm, '$1');
    const coreHelpers = extractHelpersFromCore();
    assert.ok(!coreHelpers.includes('?.') && !coreHelpers.includes('??'),
        'core.js currency helpers must be Chrome 58 safe');
    const chargingCode = stripComments(chargingSrc);
    assert.ok(!chargingCode.includes('?.') && !chargingCode.includes('??'),
        'charging.js must not use optional chaining or nullish coalescing');
    const tripsCode = stripComments(tripsSrc);
    assert.ok(!tripsCode.includes('?.') && !tripsCode.includes('??'),
        'trips.js must not use optional chaining or nullish coalescing');

    // 3. BYD.formatCurrency & BYD.localizeCurrencySelect
    const langRef = { value: 'zh-CN' };
    const env = makeSandbox(langRef);
    const BYD = env.BYD;

    assert.strictEqual(BYD.formatCurrency('CN¥', 'zh-CN'), '¥');
    assert.strictEqual(BYD.formatCurrency('CN¥', 'zh-TW'), '¥');
    assert.strictEqual(BYD.formatCurrency('CN￥', 'zh-CN'), '¥');
    assert.strictEqual(BYD.formatCurrency('cn¥', 'zh'), '¥');
    assert.strictEqual(BYD.formatCurrency('CN¥', 'en'), 'CN¥');
    assert.strictEqual(BYD.formatCurrency('CN¥', 'en-US'), 'CN¥');
    assert.strictEqual(BYD.formatCurrency('$', 'zh-CN'), '$');
    assert.strictEqual(BYD.formatCurrency('¥', 'en'), '¥');

    const sel = {
        options: [
            { value: '¥', textContent: '¥ JPY' },
            { value: 'CN¥', textContent: 'CN¥ CNY' },
            { value: '$', textContent: '$ USD' }
        ]
    };
    BYD.localizeCurrencySelect(sel, 'zh-CN');
    assert.strictEqual(sel.options[1].value, 'CN¥', 'option.value must stay canonical CN¥');
    assert.strictEqual(sel.options[1].textContent, '¥ CNY');
    assert.strictEqual(sel.options[0].textContent, '¥ JPY');

    BYD.localizeCurrencySelect(sel, 'en');
    assert.strictEqual(sel.options[1].value, 'CN¥');
    assert.strictEqual(sel.options[1].textContent, 'CN¥ CNY');

    // 4. CHARGING._money uses active locale and per-session currency override
    vm.runInContext(chargingSrc, env.sandbox, { filename: 'charging.js' });
    const charging = env.sandbox.CHARGING;
    charging.currency = 'CN¥';

    langRef.value = 'zh-CN';
    assert.strictEqual(charging._money(12.5), '¥12.50');
    assert.strictEqual(charging._money(8.4, 'CN¥'), '¥8.40');
    assert.strictEqual(charging._money(8.4, '$'), '$8.40');

    langRef.value = 'en';
    assert.strictEqual(charging._money(12.5), 'CN¥12.50');
    assert.strictEqual(charging._money(8.4, 'CN¥'), 'CN¥8.40');
    assert.strictEqual(charging.currency, 'CN¥', 'stored charging currency must stay CN¥');

    // 5. TRIPS.displayCurrency & updateCurrencyIcons
    vm.runInContext(tripsSrc, env.sandbox, { filename: 'trips.js' });
    const trips = vm.runInContext('TRIPS', env.sandbox);
    const icon1 = { textContent: '' };
    const icon2 = { textContent: '' };
    env.elements.set('costCircleIcon', icon1);
    env.elements.set('costCircleIconActive', icon2);
    trips.currency = 'CN¥';

    langRef.value = 'zh-CN';
    assert.strictEqual(trips.displayCurrency('CN¥'), '¥');
    trips.updateCurrencyIcons();
    assert.strictEqual(icon1.textContent, '¥');
    assert.strictEqual(icon2.textContent, '¥');

    langRef.value = 'en';
    assert.strictEqual(trips.displayCurrency('CN¥'), 'CN¥');
    trips.updateCurrencyIcons();
    assert.strictEqual(icon1.textContent, 'CN¥');
    assert.strictEqual(icon2.textContent, 'CN¥');
    assert.strictEqual(trips.currency, 'CN¥', 'stored trips currency must stay CN¥');

    console.log('currency_cny_locale_harness: ALL CHECKS PASSED');
}

run();
