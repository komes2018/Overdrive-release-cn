'use strict';

// Verify web update-flow.js badge rendering:
//   - alpha newer version shows red "新版本" pill (.upd-badge), NOT .upd-dot
//   - collapsed About group header shows .upd-group-badge before chevron
//   - compact icon rail mounts .upd-compact-dot (non-span so compact CSS keeps it)
//   - badge persists across page loads during the 6h throttle window
//   - badge clears automatically when appVersion advances or no newer version exists
//   - alpha passive check never pops a toast or modal
// Run with: node app/src/test/js/update_badge_ui_harness.js

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const source = fs.readFileSync(
    path.resolve(__dirname, '../../main/assets/web/shared/update-flow.js'),
    'utf8'
);

class FakeClassList {
    constructor(el) {
        this.el = el;
        this._set = new Set();
    }
    add(...names) { names.forEach(n => this._set.add(n)); }
    remove(...names) { names.forEach(n => this._set.delete(n)); }
    toggle(name, force) {
        if (force === undefined) {
            if (this._set.has(name)) { this._set.delete(name); return false; }
            this._set.add(name); return true;
        }
        if (force) this._set.add(name); else this._set.delete(name);
        return !!force;
    }
    contains(name) { return this._set.has(name); }
}

class FakeElement {
    constructor(tagName) {
        this.tagName = tagName.toUpperCase();
        this.id = '';
        this._className = '';
        this.classList = new FakeClassList(this);
        this.children = [];
        this.parentNode = null;
        this.attrs = {};
        this.style = {};
        this.textContent = '';
        this._innerHTML = '';
        this.listeners = {};
    }
    get className() {
        return Array.from(this.classList._set).join(' ');
    }
    set className(val) {
        this.classList._set = new Set(String(val || '').split(/\s+/).filter(Boolean));
    }
    get nextSibling() {
        if (!this.parentNode) return null;
        const idx = this.parentNode.children.indexOf(this);
        return idx >= 0 && idx + 1 < this.parentNode.children.length
            ? this.parentNode.children[idx + 1]
            : null;
    }
    get nextElementSibling() { return this.nextSibling; }
    get previousElementSibling() {
        if (!this.parentNode) return null;
        const idx = this.parentNode.children.indexOf(this);
        return idx > 0 ? this.parentNode.children[idx - 1] : null;
    }
    setAttribute(k, v) { this.attrs[k] = String(v); }
    getAttribute(k) { return Object.prototype.hasOwnProperty.call(this.attrs, k) ? this.attrs[k] : null; }
    hasAttribute(k) { return Object.prototype.hasOwnProperty.call(this.attrs, k); }
    addEventListener(type, fn) {
        (this.listeners[type] = this.listeners[type] || []).push(fn);
    }
    appendChild(child) {
        if (child.parentNode) child.parentNode.removeChild(child);
        child.parentNode = this;
        this.children.push(child);
        return child;
    }
    insertBefore(child, ref) {
        if (!ref) return this.appendChild(child);
        if (child.parentNode) child.parentNode.removeChild(child);
        const idx = this.children.indexOf(ref);
        if (idx < 0) return this.appendChild(child);
        child.parentNode = this;
        this.children.splice(idx, 0, child);
        return child;
    }
    removeChild(child) {
        const idx = this.children.indexOf(child);
        if (idx >= 0) {
            this.children.splice(idx, 1);
            child.parentNode = null;
        }
        return child;
    }
    remove() {
        if (this.parentNode) this.parentNode.removeChild(this);
    }
    set innerHTML(val) {
        this._innerHTML = String(val);
    }
    get innerHTML() {
        return this._innerHTML;
    }
    querySelectorAll(selector) {
        const selectors = selector.split(',').map(s => s.trim()).filter(Boolean);
        const out = [];
        const matchOne = (el, sel) => {
            if (sel.startsWith('.')) {
                const cls = sel.slice(1).split('[')[0];
                return el.classList.contains(cls);
            }
            return false;
        };
        const walk = (node) => {
            for (const c of node.children) {
                if (selectors.some(sel => matchOne(c, sel))) out.push(c);
                walk(c);
            }
        };
        walk(this);
        return out;
    }
    querySelector(selector) {
        return this.querySelectorAll(selector)[0] || null;
    }
    getElementById(id) {
        if (this.id === id) return this;
        for (const c of this.children) {
            const found = c.getElementById(id);
            if (found) return found;
        }
        return null;
    }
}

function mountBrowser({ storage, fetchHandler, appVersion = 'alpha-v50.1.0' }) {
    const head = new FakeElement('head');
    const body = new FakeElement('body');
    const nav = new FakeElement('nav');
    nav.className = 'sidebar-nav';

    const aboutHeader = new FakeElement('div');
    aboutHeader.className = 'nav-group-header nav-group-header-collapsible';
    aboutHeader.setAttribute('data-collapsed', 'true');
    const aboutLabel = new FakeElement('span');
    aboutLabel.className = 'nav-group-label';
    aboutLabel.textContent = '关于';
    const chev = new FakeElement('span');
    chev.className = 'nav-group-chevron';
    aboutHeader.appendChild(aboutLabel);
    aboutHeader.appendChild(chev);

    const aboutLink = new FakeElement('a');
    aboutLink.className = 'nav-link';
    aboutLink.setAttribute('href', 'about.html');

    nav.appendChild(aboutHeader);
    nav.appendChild(aboutLink);
    body.appendChild(nav);

    let initCb = null;
    const toasts = [];
    const requests = [];
    let currentStatusVersion = appVersion;

    const document = {
        readyState: 'loading',
        head,
        body,
        addEventListener(type, cb) { if (type === 'DOMContentLoaded') initCb = cb; },
        createElement(tag) { return new FakeElement(tag); },
        querySelector(sel) {
            if (sel === '.sidebar-nav') return nav;
            if (sel === '.upd-modal') return body.querySelector('.upd-modal');
            return body.querySelector(sel);
        },
        getElementById(id) { return body.getElementById(id); }
    };

    const sandbox = {
        Date: { now: () => 1_800_000_000_000 },
        document,
        localStorage: {
            getItem(k) { return storage.has(k) ? storage.get(k) : null; },
            setItem(k, v) { storage.set(k, String(v)); },
            removeItem(k) { storage.delete(k); }
        },
        BYD: {
            i18n: {
                t(key) {
                    if (key === 'update.badge_new') return '新版本';
                    if (key === 'update.check_for_updates') return '检查更新';
                    if (key === 'update.updated_to') return '已更新';
                    return key;
                }
            },
            utils: {
                toast(msg, type) { toasts.push({ msg, type }); }
            },
            core: {
                refreshStatus: async () => ({ acc: false, appVersion: currentStatusVersion })
            }
        },
        fetch(url) {
            requests.push(url);
            return fetchHandler(url);
        }
    };
    sandbox.window = sandbox;
    vm.runInNewContext(source, sandbox, { filename: 'update-flow.js' });
    initCb();

    return {
        nav,
        aboutHeader,
        chev,
        document,
        toasts,
        requests,
        setStatusVersion(v) { currentStatusVersion = v; },
        async pollStatus() {
            await sandbox.BYD.core.refreshStatus();
            await new Promise(r => setImmediate(r));
            await new Promise(r => setImmediate(r));
        }
    };
}

async function run() {
    const storage = new Map();

    // 1. Alpha channel with newer version -> red "新版本" pill + compact dot + collapsed group badge
    const page1 = mountBrowser({
        storage,
        fetchHandler: async (url) => {
            if (url === '/api/update/check') {
                return { text: async () => JSON.stringify({ channel: 'alpha', available: false }) };
            }
            if (url === '/api/update/versions') {
                return {
                    text: async () => JSON.stringify({
                        currentVersion: 'alpha-v50.1.0',
                        versions: [
                            { version: 'alpha-v50.2.0', relation: 'newer' },
                            { version: 'alpha-v50.1.0', relation: 'current' }
                        ]
                    })
                };
            }
            throw new Error('Unexpected fetch: ' + url);
        }
    });

    await page1.pollStatus();
    assert.deepStrictEqual(page1.requests, ['/api/update/check', '/api/update/versions']);

    const navLink1 = page1.document.getElementById('navUpdateLink');
    assert.ok(navLink1, 'navUpdateLink injected');
    assert.ok(navLink1.classList.contains('has-update'), 'navUpdateLink has .has-update');
    assert.strictEqual(navLink1.querySelectorAll('.upd-dot').length, 0, 'legacy .upd-dot must not exist');

    const pill1 = navLink1.querySelector('.upd-badge');
    assert.ok(pill1, '.upd-badge rendered for alpha');
    assert.strictEqual(pill1.textContent, '新版本');

    const dot1 = navLink1.querySelector('.upd-compact-dot');
    assert.ok(dot1, '.upd-compact-dot rendered');
    assert.strictEqual(dot1.tagName, 'I', 'compact dot must not be a span hidden by compact CSS');

    assert.ok(page1.aboutHeader.classList.contains('has-update-group'), 'group header marked');
    const grpBadge1 = page1.aboutHeader.querySelector('.upd-group-badge');
    assert.ok(grpBadge1, '.upd-group-badge rendered on About header');
    assert.strictEqual(grpBadge1.textContent, '新版本');
    assert.strictEqual(grpBadge1.nextSibling, page1.chev, 'group badge sits right before chevron');

    assert.strictEqual(storage.get('upd_availableBadge'), '1');
    assert.strictEqual(page1.toasts.length, 0, 'alpha passive check must stay silent (no toast)');
    assert.strictEqual(page1.document.getElementById('updModalBg'), null, 'alpha passive check must not open modal');

    // 2. Navigating to another page inside the 6h window restores badge immediately without fetching
    const page2 = mountBrowser({
        storage,
        fetchHandler: async () => { throw new Error('Should not fetch within 6h throttle'); }
    });
    const navLink2 = page2.document.getElementById('navUpdateLink');
    assert.ok(navLink2.classList.contains('has-update'), 'badge restored across pages');
    assert.ok(navLink2.querySelector('.upd-badge'), 'pill restored across pages');
    assert.ok(navLink2.querySelector('.upd-compact-dot'), 'compact dot restored across pages');
    assert.ok(page2.aboutHeader.querySelector('.upd-group-badge'), 'group badge restored across pages');
    await page2.pollStatus();
    assert.strictEqual(page2.requests.length, 0);

    // 3. Version drift (updated to v50.2.0) clears badge cleanly
    page2.setStatusVersion('alpha-v50.2.0');
    await page2.pollStatus();
    assert.strictEqual(storage.get('upd_availableBadge'), '');
    assert.ok(!navLink2.classList.contains('has-update'));
    assert.strictEqual(navLink2.querySelector('.upd-badge'), null);
    assert.strictEqual(navLink2.querySelector('.upd-compact-dot'), null);
    assert.ok(!page2.aboutHeader.classList.contains('has-update-group'));
    assert.strictEqual(page2.aboutHeader.querySelector('.upd-group-badge'), null);

    // 4. Alpha with no newer versions leaves badge off
    const storage2 = new Map();
    const page3 = mountBrowser({
        storage: storage2,
        fetchHandler: async (url) => {
            if (url === '/api/update/check') {
                return { text: async () => JSON.stringify({ channel: 'alpha', available: false }) };
            }
            return {
                text: async () => JSON.stringify({
                    currentVersion: 'alpha-v50.2.0',
                    versions: [{ version: 'alpha-v50.2.0', relation: 'current' }]
                })
            };
        }
    });
    await page3.pollStatus();
    const navLink3 = page3.document.getElementById('navUpdateLink');
    assert.ok(!navLink3.classList.contains('has-update'));
    assert.strictEqual(navLink3.querySelector('.upd-badge'), null);
    assert.strictEqual(page3.aboutHeader.querySelector('.upd-group-badge'), null);

    console.log('update_badge_ui_harness: all checks passed');
}

run().catch(err => {
    console.error(err);
    process.exitCode = 1;
});
