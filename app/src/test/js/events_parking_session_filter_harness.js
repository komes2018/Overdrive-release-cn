'use strict';

// Run with: node app/src/test/js/events_parking_session_filter_harness.js
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const eventsJsPath = path.resolve(__dirname, '../../main/assets/web/shared/events.js');
const eventsHtmlPath = path.resolve(__dirname, '../../main/assets/web/local/events.html');
const src = fs.readFileSync(eventsJsPath, 'utf8');
const html = fs.readFileSync(eventsHtmlPath, 'utf8');

function extractRule(text, selector) {
    const start = text.indexOf(selector);
    if (start < 0) return '';
    const end = text.indexOf('}', start);
    return end > start ? text.substring(start, end + 1) : '';
}

function makeClassList(initial) {
    const set = new Set(initial || []);
    return {
        add(cls) { set.add(cls); },
        remove(cls) { set.delete(cls); },
        contains(cls) { return set.has(cls); },
        toggle(cls, force) {
            if (typeof force === 'boolean') {
                if (force) set.add(cls);
                else set.delete(cls);
                return force;
            }
            if (set.has(cls)) { set.delete(cls); return false; }
            set.add(cls); return true;
        }
    };
}

function makeElement(id, opts) {
    const o = opts || {};
    return {
        id,
        innerHTML: '',
        textContent: '',
        value: '',
        style: {},
        dataset: o.dataset || {},
        classList: makeClassList(o.classes),
        children: [],
        appendChild(child) { this.children.push(child); return child; },
        insertBefore(child) { this.children.push(child); return child; },
        addEventListener() {},
        removeEventListener() {},
        querySelector() { return null; },
        querySelectorAll() { return []; },
        setAttribute() {},
        getAttribute() { return null; },
        closest() { return null; },
        focus() {}
    };
}

function setup(search) {
    const elements = new Map();
    const getOrMake = (id, opts) => {
        if (!elements.has(id)) elements.set(id, makeElement(id, opts));
        return elements.get(id);
    };

    const filterTabs = ['all', 'sentry', 'normal', 'proximity', 'replay'].map(name =>
        makeElement('tab-' + name, { dataset: { filter: name }, classes: name === 'all' ? ['active'] : [] })
    );

    const parkingFilterBar = getOrMake('parkingFilterBar');
    const parkingFilterText = getOrMake('parkingFilterText');
    const recordingsTitle = getOrMake('recordingsTitle');
    const recordingsList = getOrMake('recordingsList');
    const recordingsCount = getOrMake('recordingsCount');
    getOrMake('calendarToggle');
    getOrMake('calendarBtnText');
    getOrMake('calendarGrid');
    getOrMake('calendarTitle');
    getOrMake('calendarPopup');
    getOrMake('videoModal');
    getOrMake('pagination');
    getOrMake('prevPageBtn');
    getOrMake('nextPageBtn');
    getOrMake('paginationInfo');
    getOrMake('storageUsed');
    getOrMake('storageFill');
    getOrMake('normalCount');
    getOrMake('sentryCount');
    getOrMake('proximityCount');
    getOrMake('replayCount');
    getOrMake('placeFilterRow');

    const dict = {
        'events.all': '全部',
        'events.title_recordings': '{prefix}录像',
        'events.title_sentry': '{prefix}哨兵事件',
        'events.title_proximity': '{prefix}靠近感应事件',
        'events.title_replay': '{prefix}手动抓拍',
        'events.select_date': '选择日期',
        'events.parking_session_prefix': '本次停车',
        'events.parking_session_banner': '当前仅显示本次停车事件',
        'events.parking_session_banner_at': '当前仅显示停车 {time} 的事件',
        'events.parking_session_clear': '查看全部',
        'events.empty_parking_title': '本次停车暂无事件录像',
        'events.empty_parking_text': '当前已按本次停车记录筛选，历史录像仍在媒体库中。',
        'events.empty_none_title': '暂无录像',
        'events.empty_none_text': '有事件触发时，录像将在此显示。'
    };

    const BYD = {
        i18n: {
            getLang: () => 'zh-CN',
            t(key, params) {
                let s = dict[key] || key;
                if (params) {
                    Object.keys(params).forEach(k => {
                        s = s.replace('{' + k + '}', String(params[k]));
                    });
                }
                return s;
            },
            plural: (_key, count) => count + ' 个视频'
        }
    };

    const fetched = [];
    const replacedUrls = [];
    const location = {
        href: 'http://127.0.0.1:8080/events.html' + (search || ''),
        search: search || ''
    };
    const history = {
        replaceState(_state, _title, nextUrl) {
            replacedUrls.push(String(nextUrl));
            const u = new URL(String(nextUrl));
            location.href = u.toString();
            location.search = u.search;
        }
    };

    const document = {
        hidden: false,
        visibilityState: 'visible',
        body: { style: {} },
        getElementById: id => elements.has(id) ? elements.get(id) : null,
        createElement: tag => makeElement(tag),
        querySelector: () => null,
        querySelectorAll(selector) {
            if (selector === '.filter-tab') return filterTabs;
            return [];
        },
        addEventListener() {},
        removeEventListener() {}
    };

    const windowObj = {
        BYD,
        location,
        history,
        addEventListener() {},
        removeEventListener() {}
    };

    const sandbox = {
        BYD,
        window: windowObj,
        document,
        URL,
        URLSearchParams,
        MutationObserver: function() { this.observe = () => {}; },
        console: { error() {}, warn() {}, log() {} },
        setTimeout,
        clearTimeout,
        setInterval,
        clearInterval,
        fetch(url) {
            fetched.push(String(url));
            if (String(url).startsWith('/api/recordings/dates')) {
                return Promise.resolve({ ok: true, json: async () => ({ success: true, dates: [] }) });
            }
            if (String(url).startsWith('/api/recordings/stats')) {
                return Promise.resolve({
                    ok: true,
                    json: async () => ({
                        success: true,
                        totalSize: 0,
                        totalSpace: 100,
                        totalSizeFormatted: '0 B',
                        normalCount: 0,
                        sentryCount: 0,
                        proximityCount: 0,
                        replayCount: 0
                    })
                });
            }
            if (String(url).startsWith('/api/recordings/places')) {
                return Promise.resolve({ ok: true, json: async () => ({ success: true, places: [] }) });
            }
            return Promise.resolve({
                ok: true,
                json: async () => ({
                    success: true,
                    recordings: [],
                    totalCount: 0,
                    totalPages: 1,
                    page: 1,
                    pageSize: 12
                })
            });
        }
    };

    vm.createContext(sandbox);
    vm.runInContext(src, sandbox, { filename: 'events.js' });

    const events = BYD.events;
    events.wireQuadrantBar = () => {};
    events.wirePlaceSearch = () => {};
    events.loadThumbnailsAsync = () => {};

    return {
        events,
        fetched,
        replacedUrls,
        parkingFilterBar,
        parkingFilterText,
        recordingsTitle,
        recordingsList,
        recordingsCount
    };
}

async function flush() {
    await new Promise(resolve => setImmediate(resolve));
    await new Promise(resolve => setImmediate(resolve));
}

async function run() {
    // HTML + Chrome 58 safety contract
    assert.ok(html.includes('id="parkingFilterBar"'), 'events.html must include #parkingFilterBar');
    assert.ok(html.includes('id="parkingFilterText"'), 'events.html must include #parkingFilterText');
    assert.ok(html.includes('id="parkingFilterClear"'), 'events.html must include #parkingFilterClear');
    assert.ok(html.includes('clearParkingSessionFilter()'), 'events.html clear button must call clearParkingSessionFilter()');
    assert.ok(!html.includes('?.'), 'events.html must not use optional chaining');
    assert.ok(!html.includes('??'), 'events.html must not use nullish coalescing');
    assert.ok(!src.includes('?.'), 'events.js must not use optional chaining');
    assert.ok(!src.includes('??'), 'events.js must not use nullish coalescing');
    assert.ok(!extractRule(html, '.parking-filter-bar {').includes('gap:'),
        '.parking-filter-bar must not use flexbox gap (Chrome 58)');
    assert.ok(!extractRule(html, '.parking-filter-info {').includes('gap:'),
        '.parking-filter-info must not use flexbox gap (Chrome 58)');

    // 1. init() with ?filter=sentry&parkingSessionId=park_20261226_125844
    {
        const s = setup('?filter=sentry&parkingSessionId=park_20261226_125844');
        await s.events.init();
        await flush();

        assert.strictEqual(s.events.parkingSessionId, 'park_20261226_125844');
        assert.strictEqual(s.parkingFilterBar.classList.contains('active'), true,
            'parking banner must be active on parking deep link');
        assert.ok(s.parkingFilterText.textContent.includes('12:58'),
            'banner text must include formatted parking time, got: ' + s.parkingFilterText.textContent);
        assert.strictEqual(s.recordingsTitle.textContent, '本次停车哨兵事件');
        assert.ok(s.fetched.some(u => u.startsWith('/api/recordings?') && u.includes('parkingSessionId=park_20261226_125844')),
            '/api/recordings must include parkingSessionId');
        assert.ok(s.fetched.some(u => u.startsWith('/api/recordings/places?') && u.includes('parkingSessionId=park_20261226_125844')),
            '/api/recordings/places must include parkingSessionId');
        assert.ok(s.recordingsList.innerHTML.includes('本次停车暂无事件录像'),
            'empty state must show parking-specific title');
        assert.ok(s.recordingsList.innerHTML.includes('BYD.events.clearParkingSessionFilter()'),
            'empty state must include clear button');

        // 2. clearParkingSessionFilter() strips URL param, hides banner, restores title, refetches unfiltered
        s.fetched.length = 0;
        s.events.clearParkingSessionFilter();
        await flush();

        assert.strictEqual(s.events.parkingSessionId, '');
        assert.strictEqual(s.parkingFilterBar.classList.contains('active'), false);
        assert.strictEqual(s.recordingsTitle.textContent, '全部哨兵事件');
        assert.ok(s.replacedUrls.length > 0 && !s.replacedUrls[s.replacedUrls.length - 1].includes('parkingSessionId'),
            'history.replaceState must remove parkingSessionId');
        assert.ok(s.fetched.some(u => u.startsWith('/api/recordings?') && !u.includes('parkingSessionId')),
            'clearParkingSessionFilter must refetch without parkingSessionId');
    }

    // 3. setFilter('sentry') keeps parkingSessionId; setFilter('all') and setFilter('normal') drop it
    {
        const s1 = setup('?filter=sentry&parkingSessionId=park_20261226_125844');
        await s1.events.init();
        await flush();
        s1.fetched.length = 0;
        s1.events.setFilter('sentry');
        await flush();
        assert.strictEqual(s1.events.parkingSessionId, 'park_20261226_125844');
        assert.ok(s1.fetched.some(u => u.startsWith('/api/recordings?') && u.includes('parkingSessionId=park_20261226_125844')));

        s1.fetched.length = 0;
        s1.events.setFilter('all');
        await flush();
        assert.strictEqual(s1.events.parkingSessionId, '');
        assert.strictEqual(s1.parkingFilterBar.classList.contains('active'), false);
        assert.ok(s1.fetched.some(u => u.startsWith('/api/recordings?') && !u.includes('parkingSessionId')));

        const s2 = setup('?filter=sentry&parkingSessionId=park_20261226_125844');
        await s2.events.init();
        await flush();
        s2.fetched.length = 0;
        s2.events.setFilter('normal');
        await flush();
        assert.strictEqual(s2.events.parkingSessionId, '');
        assert.ok(s2.fetched.some(u => u.startsWith('/api/recordings?') && u.includes('type=normal') && !u.includes('parkingSessionId')));
    }

    // 4. selectDate() drops parkingSessionId and queries selected date
    {
        const s = setup('?filter=sentry&parkingSessionId=park_20261226_125844');
        await s.events.init();
        await flush();
        s.fetched.length = 0;
        s.events.selectDate('2026-12-25');
        await flush();

        assert.strictEqual(s.events.parkingSessionId, '');
        assert.strictEqual(s.parkingFilterBar.classList.contains('active'), false);
        assert.ok(s.fetched.some(u => u.startsWith('/api/recordings?')
            && u.includes('date=2026-12-25')
            && !u.includes('parkingSessionId')));
    }

    console.log('events_parking_session_filter_harness: all scenarios passed');
}

run().catch(err => { console.error(err); process.exitCode = 1; });
