'use strict';

// Run with: node app/src/test/js/quad_remap_preview_harness.js
// Verifies the 4-way surround preview card (#quadRemapCard) in surveillance.html
// and refreshQuadPreview() in surveillance.js keep camera frames unflattened,
// Chrome-58-compatible, and resilient to aspect-ratio changes, errors, and races.
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const repoRoot = path.resolve(__dirname, '../../../..');
const html = fs.readFileSync(path.join(repoRoot, 'app/src/main/assets/web/local/surveillance.html'), 'utf8');
const survSrc = fs.readFileSync(path.join(repoRoot, 'app/src/main/assets/web/shared/surveillance.js'), 'utf8');

// ---- 1. HTML / CSS contract checks ----
const styleMatch = html.match(/<style>([\s\S]*?)<\/style>/);
assert.ok(styleMatch, 'surveillance.html should contain inline <style> block');
const styleBlock = styleMatch[1];

const quadCssStart = styleBlock.indexOf('.quad-remap-toolbar');
assert.ok(quadCssStart >= 0, 'inline <style> must define .quad-* rules');
const quadCss = styleBlock.slice(quadCssStart);

assert.ok(!/aspect-ratio\s*:/i.test(quadCss), '.quad-* CSS must avoid aspect-ratio (Chrome 58 floor)');
assert.ok(!/\binset\s*:/i.test(quadCss), '.quad-* CSS must avoid inset shorthand (Chrome 58 floor)');
assert.ok(/\.quad-preview-frame\s*\{[\s\S]*?height\s*:\s*0\s*;[\s\S]*?padding-bottom\s*:\s*75%\s*;/.test(quadCss),
    '.quad-preview-frame must use 4:3 padding-bottom ratio box');
assert.ok(/\.quad-preview-img\s*\{[\s\S]*?object-fit\s*:\s*contain\s*;/.test(quadCss),
    '.quad-preview-img must use object-fit: contain to avoid cropping');
assert.ok(/grid-gap\s*:\s*10px\s*;[\s\S]*?gap\s*:\s*10px\s*;/.test(quadCss),
    '.quad-preview-grid must declare grid-gap before gap for Chrome 58');
assert.ok(/@media\s*\(min-width:\s*1200px\)/.test(quadCss),
    'wide-screen side-by-side workspace breakpoint must be present');
assert.ok(/\.quad-remap-toolbar\s*>\s*#quadRemapModeHint:empty\s*\{\s*display:\s*none\s*;/.test(quadCss),
    'empty #quadRemapModeHint must hide before config arrives');
assert.ok(/\.quad-remap-toolbar\s*>\s*#btnQuadRefreshPreview\s*\{[\s\S]*?margin\s*:\s*4px\s+4px\s+4px\s+auto\s*;/.test(quadCss),
    '#btnQuadRefreshPreview must stay right-aligned when hint is hidden or wraps');
assert.ok(/\.quad-select-card\s+\.select-input[\s\S]*?min-width\s*:\s*0\s*;/.test(quadCss),
    '.quad-select-card inputs must reset min-width: 0 so 2x2 cards never overflow');
assert.ok(/@media\s*\(min-width:\s*1200px\)\s*\{[\s\S]*?\.quad-select-grid\s*\{[\s\S]*?grid-template-columns\s*:\s*1fr\s+1fr\s*;/.test(quadCss),
    'wide @media (min-width: 1200px) must keep .quad-select-grid in 2x2 layout');

// Strip any flex-gap usage inside .quad-* rules (Chrome 58 does not support flex gap)
const flexBlockChecks = ['.quad-remap-toolbar', '.quad-flip-row', '.quad-remap-actions'];
for (const sel of flexBlockChecks) {
    const escaped = sel.replace('.', '\\.');
    const m = quadCss.match(new RegExp(escaped + '\\s*\\{([^}]*)\\}'));
    assert.ok(m, `missing CSS rule for ${sel}`);
    assert.ok(!/\bgap\s*:/i.test(m[1]), `${sel} must not rely on flex gap (Chrome 58 floor)`);
}

// Required IDs & handlers (matches JS + CameraQuadrantLayoutTest.java)
const requiredIds = [
    'quadRemapCard',
    'quadRemapBadge',
    'quadRemapModeHint',
    'btnQuadRefreshPreview',
    'quadPreviewGrid',
    'quadPreview0',
    'quadPreview1',
    'quadPreview2',
    'quadPreview3',
    'quadSelectGrid',
    'quadSelectFront',
    'quadSelectRight',
    'quadSelectRear',
    'quadSelectLeft',
    'quadInputFront',
    'quadInputRight',
    'quadInputRear',
    'quadInputLeft',
    'quadFlipFrontRow',
    'quadFlipRightRow',
    'quadFlipRearRow',
    'quadFlipLeftRow',
    'quadFlipFrontX',
    'quadFlipFrontY',
    'quadFlipRightX',
    'quadFlipRightY',
    'quadFlipRearX',
    'quadFlipRearY',
    'quadFlipLeftX',
    'quadFlipLeftY',
    'btnQuadReset',
    'btnQuadSave',
    'dilink4CenterCropRow'
];
for (const id of requiredIds) {
    assert.ok(html.includes(`id="${id}"`), `surveillance.html missing id="${id}"`);
}

assert.ok(!/id="quadPreview[0-3]"[^>]*height\s*:\s*110px/i.test(html),
    'quadPreview imgs must not hardcode height:110px');
assert.ok(!/id="quadPreview[0-3]"[^>]*object-fit\s*:\s*cover/i.test(html),
    'quadPreview imgs must not hardcode object-fit:cover');
assert.ok(html.includes('surveillance.js?v=survtoggle14'),
    'surveillance.html must bump surveillance.js cache-buster to v=survtoggle14');

// Placeholder SVGs inside quadPreviewGrid must carry explicit width/height for Chrome 58
const cardStart = html.indexOf('id="quadPreviewGrid"');
const controlsStart = html.indexOf('id="quadSelectGrid"');
assert.ok(cardStart > 0 && controlsStart > cardStart);
const previewSection = html.slice(cardStart, controlsStart);
const svgTags = previewSection.match(/<svg[^>]*>/g) || [];
assert.strictEqual(svgTags.length, 4, 'expected 4 placeholder SVGs inside #quadPreviewGrid');
for (const tag of svgTags) {
    assert.ok(/\bwidth="28"/.test(tag) && /\bheight="28"/.test(tag),
        `placeholder SVG must specify explicit width/height: ${tag}`);
}

// ---- 2. Runtime behavior checks in Node VM ----
function makeClassList() {
    const set = new Set();
    return {
        add(c) { set.add(c); },
        remove(c) { set.delete(c); },
        toggle(c, force) {
            if (force === undefined) {
                if (set.has(c)) { set.delete(c); return false; }
                set.add(c); return true;
            }
            if (force) set.add(c); else set.delete(c);
            return !!force;
        },
        contains(c) { return set.has(c); }
    };
}

function createSurvSandbox() {
    const frames = [0, 1, 2, 3].map(() => ({ style: { paddingBottom: '75%' } }));
    const imgs = [0, 1, 2, 3].map((idx) => ({
        id: 'quadPreview' + idx,
        src: '',
        naturalWidth: 0,
        naturalHeight: 0,
        onload: null,
        onerror: null,
        classList: makeClassList()
    }));
    const elements = {
        quadPreviewGrid: {
            querySelectorAll(sel) {
                return sel === '.quad-preview-frame' ? frames : [];
            }
        }
    };
    imgs.forEach((img) => { elements[img.id] = img; });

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
            BYD: {
                i18n: { lang: 'zh-CN', t: (k) => k },
                utils: { toast: () => {} }
            }
        },
        fetch: async () => ({ ok: true, json: async () => ({}) })
    };
    sandbox.BYD = sandbox.window.BYD;
    sandbox.globalThis = sandbox;
    vm.runInNewContext(survSrc, sandbox, { filename: 'surveillance.js' });
    return { surv: sandbox.window.SurvSettings, imgs, frames };
}

function fireLoad(img, w, h) {
    img.naturalWidth = w;
    img.naturalHeight = h;
    assert.strictEqual(typeof img.onload, 'function', `${img.id}.onload should be bound before src`);
    img.onload();
}

// Case A: 4:3 snapshot (1280x960)
{
    const { surv, imgs, frames } = createSurvSandbox();
    surv.refreshQuadPreview();
    imgs.forEach((img, idx) => {
        assert.ok(new RegExp(`^/api/surveillance/snapshot/${idx}\\?t=\\d+$`).test(img.src),
            `unexpected src for ${img.id}: ${img.src}`);
    });
    fireLoad(imgs[0], 1280, 960);
    assert.strictEqual(imgs[0].classList.contains('is-loaded'), true);
    assert.strictEqual(imgs[0].classList.contains('is-error'), false);
    frames.forEach((f) => assert.strictEqual(f.style.paddingBottom, '75.00%'));
}

// Case B: 16:9 snapshot (1280x720)
{
    const { surv, imgs, frames } = createSurvSandbox();
    surv.refreshQuadPreview();
    fireLoad(imgs[1], 1280, 720);
    assert.strictEqual(imgs[1].classList.contains('is-loaded'), true);
    frames.forEach((f) => assert.strictEqual(f.style.paddingBottom, '56.25%'));
    // Second image with different ratio in same generation should not flip frames back
    fireLoad(imgs[2], 1280, 960);
    frames.forEach((f) => assert.strictEqual(f.style.paddingBottom, '56.25%'));
}

// Case C: ultra-wide strip (5120x960) clamps to 56.25%
{
    const { surv, imgs, frames } = createSurvSandbox();
    surv.refreshQuadPreview();
    fireLoad(imgs[0], 5120, 960);
    frames.forEach((f) => assert.strictEqual(f.style.paddingBottom, '56.25%'));
}

// Case D: portrait snapshot (480x640) clamps to 75.00%
{
    const { surv, imgs, frames } = createSurvSandbox();
    surv.refreshQuadPreview();
    fireLoad(imgs[0], 480, 640);
    frames.forEach((f) => assert.strictEqual(f.style.paddingBottom, '75.00%'));
}

// Case E: error clears is-loaded and sets is-error
{
    const { surv, imgs } = createSurvSandbox();
    surv.refreshQuadPreview();
    fireLoad(imgs[0], 1280, 960);
    assert.strictEqual(imgs[0].classList.contains('is-loaded'), true);
    imgs[0].onerror();
    assert.strictEqual(imgs[0].classList.contains('is-loaded'), false);
    assert.strictEqual(imgs[0].classList.contains('is-error'), true);
}

// Case F: rapid double refresh ignores stale callbacks from earlier generation
{
    const { surv, imgs, frames } = createSurvSandbox();
    surv.refreshQuadPreview();
    const staleOnload = imgs[0].onload;
    const staleOnerror = imgs[1].onerror;

    surv.refreshQuadPreview();
    staleOnload.call(imgs[0]);
    staleOnerror.call(imgs[1]);
    assert.strictEqual(imgs[0].classList.contains('is-loaded'), false, 'stale onload must be ignored');
    assert.strictEqual(imgs[1].classList.contains('is-error'), false, 'stale onerror must be ignored');
    frames.forEach((f) => assert.strictEqual(f.style.paddingBottom, '75%'));

    fireLoad(imgs[0], 1280, 720);
    assert.strictEqual(imgs[0].classList.contains('is-loaded'), true);
    frames.forEach((f) => assert.strictEqual(f.style.paddingBottom, '56.25%'));
}

console.log('quad_remap_preview_harness: PASS');
