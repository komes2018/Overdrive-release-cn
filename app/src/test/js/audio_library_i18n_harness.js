'use strict';

// Verify audio-library.js:
// 1) Remains Chrome 58 ES5 safe (no let/const/arrow/optional chaining/nullish coalescing)
// 2) Re-renders empty state and Preview/Delete buttons when BYD.i18n finishes loading
//    after initial fetch(), and stamps data-i18n attributes on dynamic nodes
// 3) Immediately renders localized text when BYD.i18n is already ready
// 4) Does not leak raw keys when BYD.i18n.t(k) returns the missing-key sentinel k
// 5) automations.html pins audio-library.js?v=3 and server-i18n catalogs include
//    the newly keyed automation schema labels + message_text
//
// Run with: node app/src/test/js/audio_library_i18n_harness.js
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const repoRoot = path.resolve(__dirname, '../../../..');
const audioLibSrc = fs.readFileSync(
    path.join(repoRoot, 'app/src/main/assets/web/shared/audio-library.js'),
    'utf8'
);

// Strip block/line comments before checking ES5 safety.
const codeOnly = audioLibSrc
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .replace(/^\s*\/\/.*$/gm, '');
assert(!/\?\.|\?\?/.test(codeOnly), 'audio-library.js must not use ?. or ??');
assert(!/=>/.test(codeOnly), 'audio-library.js must not use arrow functions');
assert(!/\blet\b|\bconst\b/.test(codeOnly), 'audio-library.js must not use let/const');

const webZh = JSON.parse(
    fs.readFileSync(path.join(repoRoot, 'app/src/main/assets/web/i18n/zh-CN.json'), 'utf8')
);

function lookup(dict, key) {
    const parts = key.split('.');
    let cur = dict;
    for (let i = 0; i < parts.length; i++) {
        if (cur && Object.prototype.hasOwnProperty.call(cur, parts[i])) {
            cur = cur[parts[i]];
        } else {
            return null;
        }
    }
    return typeof cur === 'string' ? cur : null;
}

function makeElement(tag) {
    return {
        tagName: tag.toUpperCase(),
        className: '',
        style: {},
        textContent: '',
        attrs: {},
        children: [],
        onclick: null,
        set innerHTML(v) {
            this.children = [];
            this._innerHTML = v;
        },
        get innerHTML() {
            return this._innerHTML || '';
        },
        setAttribute(k, v) { this.attrs[k] = String(v); },
        getAttribute(k) { return Object.prototype.hasOwnProperty.call(this.attrs, k) ? this.attrs[k] : null; },
        appendChild(child) { this.children.push(child); return child; },
    };
}

function findByAttr(root, attr, value) {
    const out = [];
    function walk(node) {
        if (!node) return;
        if (node.getAttribute && node.getAttribute(attr) === value) out.push(node);
        if (Array.isArray(node.children)) {
            for (let i = 0; i < node.children.length; i++) walk(node.children[i]);
        }
    }
    walk(root);
    return out;
}

function createHarness(options) {
    let loaded = !!options.loaded;
    const listeners = [];
    const listEl = makeElement('div');
    let toastArgs = null;

    const i18n = {
        t(key) {
            if (!loaded) return null;
            const v = lookup(webZh, key);
            return v != null ? v : key;
        },
        onChange(fn) {
            listeners.push(fn);
        },
    };

    const windowObj = {
        BYD: {
            i18n,
            utils: {
                toast(msg, kind) { toastArgs = { msg, kind }; },
            },
        },
        confirm() { return false; },
    };

    const sandbox = {
        window: windowObj,
        BYD: windowObj.BYD,
        document: {
            readyState: 'complete',
            getElementById(id) { return id === 'audioLibList' ? listEl : null; },
            createElement: makeElement,
            addEventListener() {},
        },
        fetch() {
            return Promise.resolve({
                json() {
                    return Promise.resolve({ success: true, sounds: options.sounds || [] });
                },
            });
        },
        FileReader: function () {},
        console,
        encodeURIComponent,
    };

    vm.runInNewContext(audioLibSrc, sandbox);
    return {
        api: windowObj.AudioLibrary,
        listEl,
        getToast() { return toastArgs; },
        markLoadedAndNotify() {
            loaded = true;
            for (let i = 0; i < listeners.length; i++) listeners[i]('zh-CN');
        },
        listenerCount() { return listeners.length; },
    };
}

function flushMicrotasks() {
    return new Promise((resolve) => setImmediate(resolve));
}

(async function main() {
    // Scenario 1: Empty list arrives before i18n catalog finishes loading.
    const s1 = createHarness({ loaded: false, sounds: [] });
    await flushMicrotasks();
    assert.strictEqual(s1.listenerCount(), 1, 'must subscribe to BYD.i18n.onChange');
    const emptyBefore = findByAttr(s1.listEl, 'data-i18n', 'automation.audio_library_empty');
    assert.strictEqual(emptyBefore.length, 1, 'empty state must carry data-i18n');
    assert.strictEqual(emptyBefore[0].textContent, 'No sounds uploaded yet.');

    s1.markLoadedAndNotify();
    const emptyAfter = findByAttr(s1.listEl, 'data-i18n', 'automation.audio_library_empty');
    assert.strictEqual(emptyAfter.length, 1);
    assert.strictEqual(emptyAfter[0].textContent, '尚未上传音效。');

    // Scenario 2: Non-empty list arrives before i18n catalog finishes loading.
    const s2 = createHarness({ loaded: false, sounds: [{ name: 'chime.mp3', size: 2048 }] });
    await flushMicrotasks();
    const playBefore = findByAttr(s2.listEl, 'data-i18n', 'automation.audio_preview');
    const delBefore = findByAttr(s2.listEl, 'data-i18n', 'automation.audio_delete');
    assert.strictEqual(playBefore.length, 1);
    assert.strictEqual(delBefore.length, 1);
    assert.strictEqual(playBefore[0].textContent, 'Preview');
    assert.strictEqual(delBefore[0].textContent, 'Delete');

    s2.markLoadedAndNotify();
    const playAfter = findByAttr(s2.listEl, 'data-i18n', 'automation.audio_preview');
    const delAfter = findByAttr(s2.listEl, 'data-i18n', 'automation.audio_delete');
    assert.strictEqual(playAfter[0].textContent, '预览');
    assert.strictEqual(delAfter[0].textContent, '删除');

    // Scenario 3: Catalog already ready on initial render.
    const s3 = createHarness({ loaded: true, sounds: [] });
    await flushMicrotasks();
    const readyEmpty = findByAttr(s3.listEl, 'data-i18n', 'automation.audio_library_empty');
    assert.strictEqual(readyEmpty.length, 1);
    assert.strictEqual(readyEmpty[0].textContent, '尚未上传音效。');

    // Scenario 4: Missing key sentinel k falls back to default string instead of leaking k.
    const s4 = createHarness({ loaded: true, sounds: [] });
    s4.api.upload({ name: 'empty.mp3', size: 0 });
    assert.strictEqual(s4.getToast().msg, '选中的文件为空');
    const savedKey = webZh.automation.audio_empty;
    delete webZh.automation.audio_empty;
    s4.api.upload({ name: 'empty.mp3', size: 0 });
    assert.strictEqual(s4.getToast().msg, 'The selected file is empty');
    assert.notStrictEqual(s4.getToast().msg, 'automation.audio_empty');
    webZh.automation.audio_empty = savedKey;

    // Cache-busting check on automations.html.
    const automationsHtml = fs.readFileSync(
        path.join(repoRoot, 'app/src/main/assets/web/local/automations.html'),
        'utf8'
    );
    assert(
        automationsHtml.includes('audio-library.js?v=3'),
        'automations.html must pin audio-library.js?v=3'
    );

    // Server-i18n completeness check for the newly keyed schema labels.
    const requiredKeys = [
        'triggers_label',
        'conditions_label',
        'actions_label',
        'else_actions_label',
        'comparator',
        'comparator_eq',
        'comparator_neq',
        'comparator_gt',
        'comparator_lt',
        'comparator_gte',
        'comparator_lte',
        'message_text',
    ];
    for (const lang of ['en', 'zh-CN', 'zh-TW']) {
        const cat = JSON.parse(
            fs.readFileSync(path.join(repoRoot, `app/src/main/assets/server-i18n/${lang}.json`), 'utf8')
        );
        for (const k of requiredKeys) {
            assert(
                cat.automation && typeof cat.automation[k] === 'string' && cat.automation[k].length > 0,
                `server-i18n/${lang}.json missing automation.${k}`
            );
        }
    }

    console.log('OK: audio_library_i18n_harness passed');
})().catch((err) => {
    console.error(err);
    process.exit(1);
});
