'use strict';

// Run with: node app/src/test/js/events_video_error_harness.js
// Verifies H.265 / decode failure & network error overlays and Chrome 58 syntax constraints.
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const eventsJsPath = path.resolve(__dirname, '../../main/assets/web/shared/events.js');
const eventsHtmlPath = path.resolve(__dirname, '../../main/assets/web/local/events.html');
const src = fs.readFileSync(eventsJsPath, 'utf8');
const html = fs.readFileSync(eventsHtmlPath, 'utf8');

function makeElement(id) {
    const attrs = {};
    const listeners = {};
    const children = [];
    const classes = new Set();
    let _textContent = '';
    return {
        id,
        children,
        style: {},
        hidden: false,
        get textContent() { return _textContent; },
        set textContent(v) {
            _textContent = String(v);
            children.length = 0;
        },
        innerText: '',
        innerHTML: '',
        src: '',
        paused: false,
        muted: false,
        duration: 0,
        videoWidth: 0,
        videoHeight: 0,
        error: null,
        onerror: null,
        oncanplay: null,
        classList: {
            add(c) { classes.add(c); },
            remove(c) { classes.delete(c); },
            toggle(c, on) { if (on) classes.add(c); else classes.delete(c); },
            contains(c) { return classes.has(c); }
        },
        setAttribute(k, v) {
            attrs[k] = String(v);
            if (k === 'src') this.src = String(v);
        },
        getAttribute(k) {
            if (k === 'src') return this.src;
            return attrs[k] || null;
        },
        addEventListener(type, fn) {
            if (!listeners[type]) listeners[type] = [];
            listeners[type].push(fn);
        },
        removeEventListener(type, fn) {
            if (!listeners[type]) return;
            listeners[type] = listeners[type].filter(f => f !== fn);
        },
        emit(type) {
            for (const fn of (listeners[type] || []).slice()) fn({ type, target: this });
        },
        appendChild(ch) { children.push(ch); return ch; },
        parentNode: { replaceChild(n) { return n; } },
        replaceChild(n) { return n; },
        getBoundingClientRect() { return { width: 100, height: 10 }; },
        querySelector() { return null; },
        pause() { this.paused = true; },
        load() {},
        play() { return Promise.resolve(); }
    };
}

function createHarness() {
    const els = {};
    for (const id of [
        'videoTitle', 'videoDate', 'videoTime', 'videoSize', 'downloadBtn',
        'videoPlayer', 'videoPlayerWrap', 'videoModal', 'videoSourceBtn',
        'videoSourceLabel', 'videoSourceHint', 'videoDeleteOneBtn', 'videoErrorOverlay',
        'quadrantBar', 'timelineScrubber', 'timelineTrack', 'timelineProgress',
        'timelinePlayhead', 'timelineLegend', 'videoPlayPauseBtn', 'videoPlayPauseIcon',
        'videoMuteBtn', 'videoMuteIcon', 'videoFullscreenBtn', 'videoFullscreenIcon',
        'videoCurTime', 'videoDurTime'
    ]) {
        els[id] = makeElement(id);
    }

    const sandbox = {
        window: {
            addEventListener() {},
            removeEventListener() {}
        },
        document: {
            documentElement: makeElement('html'),
            getElementById(id) { return els[id] || null; },
            querySelector() { return makeElement('container'); },
            querySelectorAll() { return []; },
            createElement(tag) { return makeElement(tag); },
            createElementNS(_ns, tag) { return makeElement(tag); },
            addEventListener() {},
            removeEventListener() {}
        },
        localStorage: { getItem: () => null, setItem() {} },
        console,
        setTimeout,
        clearTimeout,
        requestAnimationFrame: (fn) => setTimeout(fn, 0),
        fetch: async () => ({ json: async () => ({ success: false }) })
    };
    sandbox.window.BYD = {
        i18n: { t: (k) => 'tr:' + k },
        core: {}
    };
    sandbox.BYD = sandbox.window.BYD;
    vm.createContext(sandbox);
    vm.runInContext(src, sandbox, { filename: 'events.js' });
    const ev = sandbox.window.BYD.events;
    ev._recordings = [{
        id: '8fc5857b2192292d0c183efd789d36f1',
        filename: 'event_20261215_114447.mp4',
        videoUrl: '/video/id/8fc5857b2192292d0c183efd789d36f1',
        dateFormatted: '2026-12-15',
        timeFormatted: '11:44:47',
        sizeFormatted: '82.2 MB',
        watched: false,
        partners: []
    }];
    ev.recordingKey = (r) => r.id;
    ev.findRecording = (k) => ev._recordings.find(r => r.id === k) || null;
    ev.loadTimeline = () => {};
    ev.destroyTimeline = () => {};
    ev.showQuadrantBar = () => {};
    ev.hideQuadrantBarNow = () => {};
    ev._bindWatchedTracking = () => {};
    ev._cancelWatchedTimer = () => {};
    return { ev, els };
}

(() => {
    // 0. Static contracts: Chrome 58 compatibility + DOM anchor + i18n keys
    assert.ok(!src.includes('?.'), 'events.js must not use optional chaining');
    assert.ok(!src.includes('??'), 'events.js must not use nullish coalescing');
    assert.ok(html.includes('id="videoErrorOverlay"'), 'events.html has videoErrorOverlay element');
    for (const lang of ['en.json', 'zh-CN.json', 'zh-TW.json']) {
        const pack = JSON.parse(
            fs.readFileSync(path.resolve(__dirname, '../../main/assets/web/i18n', lang), 'utf8')
        ).events;
        for (const k of [
            'player_error_title',
            'player_error_codec_hint',
            'player_error_network_hint',
            'player_error_generic_hint'
        ]) {
            assert.ok(pack[k], lang + ' has events.' + k);
        }
    }

    const { ev, els } = createHarness();
    const player = els.videoPlayer;
    const overlay = els.videoErrorOverlay;

    ev.playVideo('8fc5857b2192292d0c183efd789d36f1');
    assert.strictEqual(overlay.hidden, true, 'overlay hidden on initial open');

    // 1. MEDIA_ERR_SRC_NOT_SUPPORTED (code=4, typical H.265 rejection)
    player.error = { code: 4 };
    player.onerror();
    assert.strictEqual(overlay.hidden, false, 'overlay shown on code=4');
    assert.strictEqual(overlay.children[0].textContent, 'tr:events.player_error_title');
    assert.strictEqual(overlay.children[1].textContent, 'tr:events.player_error_codec_hint');

    // 2. MEDIA_ERR_DECODE (code=3)
    player.error = { code: 3 };
    player.onerror();
    assert.strictEqual(overlay.hidden, false, 'overlay shown on code=3');
    assert.strictEqual(overlay.children[1].textContent, 'tr:events.player_error_codec_hint');

    // 3. MEDIA_ERR_NETWORK (code=2)
    player.error = { code: 2 };
    player.onerror();
    assert.strictEqual(overlay.hidden, false, 'overlay shown on code=2');
    assert.strictEqual(overlay.children[1].textContent, 'tr:events.player_error_network_hint');

    // 4. Generic fallback (code=1)
    player.error = { code: 1 };
    player.onerror();
    assert.strictEqual(overlay.hidden, false);
    assert.strictEqual(overlay.children[1].textContent, 'tr:events.player_error_generic_hint');

    // 5. Audio-only / missing video decoder track (videoWidth=0, duration>0)
    player.videoWidth = 0;
    player.videoHeight = 0;
    player.duration = 127;
    overlay.hidden = true;
    player.emit('loadedmetadata');
    assert.strictEqual(overlay.hidden, false, 'overlay shown when videoWidth/Height are 0');
    assert.strictEqual(overlay.children[1].textContent, 'tr:events.player_error_codec_hint');

    // 6. Valid decoded dimensions hide overlay
    player.videoWidth = 2560;
    player.videoHeight = 1920;
    player.emit('loadedmetadata');
    assert.strictEqual(overlay.hidden, true, 'overlay hidden when valid video dimensions present');

    // 7. Re-show then closeVideo() resets cleanly and suppresses stale error
    player.error = { code: 4 };
    player.onerror();
    assert.strictEqual(overlay.hidden, false);
    ev.closeVideo();
    assert.strictEqual(overlay.hidden, true, 'closeVideo hides error overlay');
    assert.strictEqual(player.onerror, null, 'closeVideo clears onerror before src=""');
    ev._showVideoError({ code: 4 });
    assert.strictEqual(overlay.hidden, true, '_showVideoError does nothing after closeVideo');

    console.log('events_video_error_harness: ALL CHECKS PASSED');
})();
