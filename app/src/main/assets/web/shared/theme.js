/**
 * BYD Champ — Web-shell theme bootstrap
 *
 * SOTA pattern:
 *   1. **Instant first paint** — read localStorage synchronously and stamp
 *      <html data-theme="…"> BEFORE any other CSS evaluates. Eliminates the
 *      dark-flash that plagues "load JS, fetch, then apply" approaches.
 *   2. **Server-of-truth sync** — async-fetch /api/settings/appearance to
 *      pick up changes made on another device (or the Android shell). If the
 *      server value differs from localStorage, re-stamp + cache. Idempotent.
 *   3. **System mode** — when the user picks "auto", follow
 *      prefers-color-scheme and listen for changes so the app flips with the
 *      OS in real time. The picker remembers the auto choice; we don't store
 *      a derived dark/light value.
 *   4. **API surface** — BYD.theme.{get(), set(value), apply()} so the
 *      settings UI / dropdown picker works the same on every page.
 *
 * Default: dark. The Android WebViewFragment ALSO stamps data-theme on every
 * page-load — when running in-app, that wins (set later) and overrides this
 * file's stamp. Outside the app (Chrome / tunnel / standalone PWA), this
 * bootstrap is the only theme source.
 */
(function () {
    'use strict';
    var STORAGE_KEY = 'overdrive_theme';
    var DEFAULT_THEME = 'dark';

    // ─── Step 0: viewport-height stabilizer ─────────────────────────────────
    // Android System WebView (and iOS Safari) resolve vh / dvh / svh / lvh
    // ONCE and don't reliably recompute them when the device rotates. After a
    // landscape→portrait flip the layout root keeps the OLD (taller-landscape)
    // height, so the bottom of the page is pushed past the visible viewport —
    // i.e. "the page is cut off". This was previously papered over with a
    // standalone-PWA @media svh/lvh dance in styles.css; the real fix is to
    // publish the live height as a CSS custom property and keep it fresh.
    //
    // Layout roots consume `calc(var(--vh, 1vh) * 100)` (and the raw
    // `var(--app-height)` where a px value is wanted). Because this script is
    // a synchronous <head> include on every page, --vh is set BEFORE first
    // paint — no flash, no stale first frame.
    //
    // orientationchange does not reliably emit a `resize`, and the new
    // dimensions aren't ready the instant it fires, so we re-read on a couple
    // of deferred ticks and broadcast a synthetic `resize`. That synthetic
    // event transparently drives every existing resize-consumer —
    // performance.js (chart canvas), vehicle-control.js (WebGL renderer),
    // map.js (Leaflet invalidateSize), and this file's own theme-picker
    // anchor — so canvases / maps / 3D re-measure on rotation without each
    // page needing its own orientation handler.
    function setViewportUnit() {
        var h = window.innerHeight;
        var root = document.documentElement;
        // Runs in <head> before <body> parses; <html> always exists by spec,
        // but guard anyway to mirror the innerHeight check and stay null-safe.
        if (!h || !root) return;
        root.style.setProperty('--vh', (h * 0.01) + 'px');
        root.style.setProperty('--app-height', h + 'px');
    }
    setViewportUnit();

    var vhDebounce = null;
    function onViewportResize() {
        if (vhDebounce) clearTimeout(vhDebounce);
        vhDebounce = setTimeout(setViewportUnit, 80);
    }
    window.addEventListener('resize', onViewportResize);

    function dispatchSyntheticResize() {
        try {
            window.dispatchEvent(new Event('resize'));
        } catch (e) {
            // Defensive: very old engines without the Event constructor.
            var ev = document.createEvent('Event');
            ev.initEvent('resize', true, false);
            window.dispatchEvent(ev);
        }
    }
    window.addEventListener('orientationchange', function () {
        // Pass 0 reflows instantly (dims may still be stale); the deferred
        // passes correct it once the WebView settles the post-rotation size.
        [0, 250].forEach(function (delay) {
            setTimeout(function () {
                setViewportUnit();
                dispatchSyntheticResize();
            }, delay);
        });
    });

    // ─── Step 1: instant first paint ────────────────────────────────────────
    function readStoredTheme() {
        try {
            var v = localStorage.getItem(STORAGE_KEY);
            if (v === 'dark' || v === 'light' || v === 'auto') return v;
        } catch (e) {}
        return DEFAULT_THEME;
    }

    function resolveEffective(theme) {
        if (theme === 'auto') {
            var mq = window.matchMedia && window.matchMedia('(prefers-color-scheme: light)');
            return mq && mq.matches ? 'light' : 'dark';
        }
        return theme === 'light' ? 'light' : 'dark';
    }

    function stamp(effective) {
        document.documentElement.setAttribute('data-theme', effective);
    }

    // The bootstrap runs at <script> include time — for the first-paint
    // guarantee, this file MUST be loaded synchronously in <head> BEFORE
    // any stylesheet that depends on the variables. (CSS files cascade
    // from the top down: if data-theme isn't on <html> yet when CSS parses,
    // the page paints dark, then re-paints light a moment later — visible
    // flash.)
    //
    // Inside the Android WebView, the AndroidBridge interface is injected
    // by WebViewFragment.kt; the fragment ALSO stamps `data-theme` from the
    // app's appearance setting on every page-load. The web picker is
    // pointless there (it would be immediately overridden) so we suppress
    // the picker UI and the server sync, and just leave the fragment's
    // stamp as the only theme source. Detection is done via a feature
    // probe (typeof AndroidBridge) — a tunneled / external browser doesn't
    // see this interface.
    var IN_APP_WEBVIEW = (typeof window !== 'undefined' && typeof window.AndroidBridge !== 'undefined');

    if (IN_APP_WEBVIEW) {
        // Inside the Android WebView the app theme wins. Read it
        // synchronously via AndroidBridge.getAppTheme() so the very first
        // paint already uses the right palette (no dark→light flash on
        // light-mode devices). The fragment ALSO re-stamps in
        // onPageFinished as a belt-and-suspenders against any race where
        // CSS evaluates before this script runs.
        try {
            var appTheme = window.AndroidBridge.getAppTheme();
            stamp(appTheme === 'light' ? 'light' : 'dark');
        } catch (e) {
            // Bridge probe failed — fall back to dark default. The
            // fragment's onPageFinished injection will correct it shortly.
            stamp('dark');
        }
    } else {
        var stored = readStoredTheme();
        stamp(resolveEffective(stored));
    }

    // ─── Step 2: server sync ────────────────────────────────────────────────
    // Defer the fetch until DOMContentLoaded so it doesn't block first paint.
    // Skipped inside the Android WebView (the app theme is the source of
    // truth there; syncing the web preference would let it flicker over
    // the app's value on the next data-theme stamp).
    function syncWithServer() {
        if (IN_APP_WEBVIEW) return;
        try {
            fetch('/api/settings/appearance', { credentials: 'same-origin' })
                .then(function (r) { return r.ok ? r.json() : null; })
                .then(function (j) {
                    if (!j || !j.theme) return;
                    var serverTheme = j.theme;
                    var local = readStoredTheme();
                    if (serverTheme !== local) {
                        try { localStorage.setItem(STORAGE_KEY, serverTheme); } catch (e) {}
                        stamp(resolveEffective(serverTheme));
                    }
                })
                .catch(function () { /* offline / no server — keep local */ });
        } catch (e) { /* fetch unavailable */ }
    }
    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', syncWithServer);
    } else {
        syncWithServer();
    }

    // ─── Step 3: system-mode listener ──────────────────────────────────────
    if (window.matchMedia) {
        var sysMq = window.matchMedia('(prefers-color-scheme: light)');
        var sysListener = function () {
            if (readStoredTheme() === 'auto') {
                stamp(resolveEffective('auto'));
            }
        };
        // Older Safari uses addListener instead of addEventListener.
        if (sysMq.addEventListener) sysMq.addEventListener('change', sysListener);
        else if (sysMq.addListener) sysMq.addListener(sysListener);
    }

    // ─── Step 4: public API ─────────────────────────────────────────────────
    window.BYD = window.BYD || {};
    window.BYD.theme = {
        /** "dark" | "light" | "auto" — the preference the user picked. */
        get: function () { return readStoredTheme(); },

        /**
         * Set a new theme. Persists locally (instant) AND to the server
         * (best-effort). If the server write fails, the local copy still
         * applies — an offline mode toggle survives the next page-load.
         *
         * @param value  "dark" | "light" | "auto"
         */
        set: function (value) {
            if (value !== 'dark' && value !== 'light' && value !== 'auto') return;
            try { localStorage.setItem(STORAGE_KEY, value); } catch (e) {}
            stamp(resolveEffective(value));
            try {
                fetch('/api/settings/appearance', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({ theme: value })
                }).catch(function () { /* offline — local copy is still applied */ });
            } catch (e) {}
        },

        /** Re-apply the stored theme (e.g. after dynamic DOM changes). */
        apply: function () { stamp(resolveEffective(readStoredTheme())); }
    };

    // ─── Step 5: floating theme picker ──────────────────────────────────────
    // Mini-picker injected once per page so the user can toggle without
    // navigating to a settings panel. Its 48px target remains collision-free
    // with the camera top bar / vehicle-control bar by
    // anchoring to bottom-right with backdrop-filter glass.
    function injectPickerStyles() {
        if (document.getElementById('byd-theme-picker-style')) return;
        var s = document.createElement('style');
        s.id = 'byd-theme-picker-style';
        // Position is set inline by `applyPickerAnchor()` so per-page layout
        // hints (vehicle-control's vc-bar, live view's car selector) can
        // shift the picker out of the way without specificity wars. The
        // popup direction (`up` vs `down`) and horizontal alignment also
        // come from data attributes set by applyPickerAnchor().
        s.textContent = [
            '#bydThemePicker { position: fixed; z-index: 9000;',
            '   font-family: var(--family-sans, system-ui, sans-serif); }',
            '#bydThemePicker .byd-theme-fab {',
            '   width: 48px; height: 48px; border-radius: 50%;',
            '   display: flex; align-items: center; justify-content: center;',
            '   background: var(--bg-elevated, #1E1E24);',
            '   color: var(--text-primary, #fff);',
            '   border: 1px solid var(--border-default, rgba(255,255,255,0.1));',
            '   box-shadow: 0 4px 16px rgba(0,0,0,0.25);',
            '   cursor: pointer; transition: transform .15s ease, background .15s ease, opacity .15s ease;',
            '   -webkit-backdrop-filter: blur(12px); backdrop-filter: blur(12px); }',
            '#bydThemePicker .byd-theme-fab:hover { transform: scale(1.08); }',
            '#bydThemePicker .byd-theme-fab:active { transform: scale(0.94); }',
            '#bydThemePicker .byd-theme-fab:focus { outline: 2px solid var(--primary, #5DDBB6); outline-offset: 2px; }',
            '#bydThemePicker .byd-theme-fab svg { width: 18px; height: 18px; }',
            // Idle dim — fade the picker to 0.45 when the user isn\'t hovering
            // so it never competes with content underneath. Comes back to full
            // opacity on hover/focus AND while the popup is open.
            '#bydThemePicker:not(:hover):not(.open) .byd-theme-fab { opacity: 0.55; }',
            '#bydThemePicker .byd-theme-popup {',
            '   position: absolute; display: none; flex-direction: column;',
            '   padding: 6px; min-width: 140px;',
            '   background: var(--bg-elevated, #1E1E24);',
            '   border: 1px solid var(--border-default, rgba(255,255,255,0.1));',
            '   border-radius: 12px; box-shadow: 0 8px 24px rgba(0,0,0,0.3); }',
            // Popup anchored above the FAB (default).
            '#bydThemePicker[data-popup="up"] .byd-theme-popup { right: 0; bottom: 56px; }',
            // Popup anchored below the FAB (used when picker sits high on the page).
            '#bydThemePicker[data-popup="down"] .byd-theme-popup { right: 0; top: 56px; }',
            // Left-aligned variants (when picker is at left edge of screen).
            '#bydThemePicker[data-popup="up-left"] .byd-theme-popup { left: 0; bottom: 56px; }',
            '#bydThemePicker[data-popup="down-left"] .byd-theme-popup { left: 0; top: 56px; }',
            '#bydThemePicker.open .byd-theme-popup { display: flex; }',
            '#bydThemePicker .byd-theme-opt {',
            '   display: flex; align-items: center; min-height: 48px;',
            '   padding: 8px 12px; border-radius: 8px;',
            '   color: var(--text-secondary, #A1A1AA); font-size: 13px; font-weight: 500;',
            '   cursor: pointer; transition: background .12s ease, color .12s ease; }',
            '#bydThemePicker .byd-theme-opt + .byd-theme-opt { margin-top: 4px; }',
            '#bydThemePicker .byd-theme-opt > * + * { margin-left: 10px; }',
            '[dir="rtl"] #bydThemePicker .byd-theme-opt > * + * { margin-left: 0; margin-right: 10px; }',
            '#bydThemePicker .byd-theme-opt:hover {',
            '   background: var(--bg-hover, rgba(255,255,255,0.06));',
            '   color: var(--text-primary, #fff); }',
            '#bydThemePicker .byd-theme-opt.active {',
            '   background: var(--status-success-container, rgba(91, 211, 130, 0.14));',
            '   color: var(--primary, #5DDBB6); }',
            '#bydThemePicker .byd-theme-opt svg { width: 16px; height: 16px; flex-shrink: 0; }'
        ].join(' ');
        document.head.appendChild(s);
    }

    /**
     * Smart placement so the FAB doesn\'t collide with per-page bottom bars
     * (vehicle-control\'s vc-bar tabbed control panel, events\' tab-bar,
     * live view\'s car selector). Detection is structural — we look for the
     * element classes the host pages use and shift the FAB accordingly,
     * rather than baking page names into the picker. Re-runs on resize so
     * landscape rotation on the head unit picks the right corner each time.
     */
    function applyPickerAnchor(wrap) {
        if (!wrap) return;
        // Reset all positioning properties; the branch below re-sets only
        // the ones that apply. Transform is reset too so a previous
        // mid-edge placement doesn\'t carry over to a corner placement.
        wrap.style.top = wrap.style.bottom = wrap.style.left = wrap.style.right = '';
        wrap.style.transform = '';

        // Ensure we have a MutationObserver watching for footer-bar /
        // mobile-nav appearing AFTER first mount. Without this, on
        // pages like recording.html / trips.html / surveillance.html
        // the footer-bar is added by per-page JS after DOMContentLoaded
        // — well after mountPicker runs — so the first applyPickerAnchor
        // sees no sticky bar and falls through to the bottom-right
        // default. The picker then visibly sits on top of the Apply
        // Changes button until the user hard-refreshes (which by chance
        // races the page-JS to mount the footer first).
        if (!wrap._domObs) {
            wrap._domObs = new MutationObserver(function () {
                // Coalesce — many pages add multiple sticky elements in
                // quick succession during init. 80ms throttle matches the
                // resize debounce.
                if (wrap._domObsTimer) clearTimeout(wrap._domObsTimer);
                wrap._domObsTimer = setTimeout(function () {
                    applyPickerAnchor(wrap);
                }, 80);
            });
            wrap._domObs.observe(document.body, { childList: true, subtree: true });
        }

        // Vehicle Control — keep on the RIGHT (per design), but stay clear
        // of the 3D Surround button at top:56-100 and the vc-bar tab panel
        // at bottom (which has an expandable panel that grows up to ~200px
        // tall). Mid-height on the right edge sits inside the empty 3D
        // viewport area between the secondary status row and the control
        // bar. Popup opens upward so it never clips the secondary row.
        if (document.querySelector('.vc-bar')) {
            wrap.style.top = '50%';
            wrap.style.right = '14px';
            wrap.style.transform = 'translateY(-50%)';
            wrap.setAttribute('data-popup', 'up');
            return;
        }

        // Events / Trips / Notifications / Recording / Surveillance — these
        // are scrollable list/form pages with a top filter bar and (on mobile)
        // a bottom mobile-nav OR a sticky `.footer-bar` Apply-Changes panel
        // OR the bottom-tabs bar from app-tabs.js (which also hosts the
        // relocated Apply button via .bottom-tab-action). The footer-bar
        // grows with `padding-bottom: calc(12px + 40px + safe-area)` on
        // mobile (~108px tall), which means the FAB landed INSIDE the
        // footer-bar overlapping the Apply Changes button. Same risk on
        // pages with .bottom-tabs (recording/surveillance/events/trips):
        // the picker falls through to default bottom-right and lands ON
        // TOP of the Apply slot inside the tab bar. Match either chrome
        // and measure its actual rendered height + 12px clearance so the
        // picker always sits above whatever sticky chrome the page has.
        var stickyBottom = document.querySelector('.footer-bar, .mobile-nav, .tab-bar, .bottom-tabs');
        if (stickyBottom) {
            var stickyH = stickyBottom.getBoundingClientRect().height || 0;
            // Defensive minimum — if the bar hasn't laid out yet (zero
            // height), use 80px as the legacy fallback so the picker still
            // clears a typical mobile-nav. The ResizeObserver below also
            // re-measures once layout completes.
            var clearance = Math.max(stickyH + 12, 80);
            wrap.style.bottom = 'calc(' + clearance + 'px + env(safe-area-inset-bottom, 0px))';
            wrap.style.right = '16px';
            wrap.setAttribute('data-popup', 'up');
            // Re-measure when the sticky bar resizes (Apply Changes button
            // toggling disabled state, footer becoming visible, soft keyboard
            // appearing). Stash the observer on the wrap so re-runs of
            // applyPickerAnchor don't stack duplicate observers.
            if (typeof ResizeObserver !== 'undefined' && !wrap._stickyRO) {
                wrap._stickyRO = new ResizeObserver(function () {
                    var h = stickyBottom.getBoundingClientRect().height || 0;
                    var c = Math.max(h + 12, 80);
                    wrap.style.bottom = 'calc(' + c + 'px + env(safe-area-inset-bottom, 0px))';
                });
                wrap._stickyRO.observe(stickyBottom);
            }
            return;
        }

        // Default — bottom-right floating, popup opens upward.
        wrap.style.bottom = 'calc(16px + env(safe-area-inset-bottom, 0px))';
        wrap.style.right = '16px';
        wrap.setAttribute('data-popup', 'up');
    }

    function buildPickerDom() {
        if (document.getElementById('bydThemePicker')) return;
        var zhDefault = isChineseLocale();
        var lang = (window.BYD && window.BYD.i18n) ? window.BYD.i18n.t : null;
        var t = function (key, zhFb, enFb) {
            var fb = zhDefault ? zhFb : enFb;
            if (!lang) return fb;
            var v = lang(key);
            return v && v !== key ? v : fb;
        };
        var wrap = document.createElement('div');
        wrap.id = 'bydThemePicker';
        // Default popup direction; applyPickerAnchor() may override.
        wrap.setAttribute('data-popup', 'up');
        wrap.innerHTML =
            '<button class="byd-theme-fab" type="button" aria-label="' + t('theme.title', '主题', 'Theme') + '" data-i18n-attr="aria-label:theme.title">' +
              '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">' +
                '<circle cx="12" cy="12" r="4"></circle>' +
                '<path d="M12 2v2M12 20v2M4.93 4.93l1.41 1.41M17.66 17.66l1.41 1.41M2 12h2M20 12h2M4.93 19.07l1.41-1.41M17.66 6.34l1.41-1.41"/>' +
              '</svg>' +
            '</button>' +
            '<div class="byd-theme-popup" role="menu">' +
              '<div class="byd-theme-opt" data-theme="dark" role="menuitem">' +
                '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z"/></svg>' +
                '<span data-i18n="theme.dark">' + t('theme.dark', '深色', 'Dark') + '</span>' +
              '</div>' +
              '<div class="byd-theme-opt" data-theme="light" role="menuitem">' +
                '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="12" cy="12" r="5"/><path d="M12 1v2M12 21v2M4.22 4.22l1.42 1.42M18.36 18.36l1.42 1.42M1 12h2M21 12h2M4.22 19.78l1.42-1.42M18.36 5.64l1.42-1.42"/></svg>' +
                '<span data-i18n="theme.light">' + t('theme.light', '浅色', 'Light') + '</span>' +
              '</div>' +
              '<div class="byd-theme-opt" data-theme="auto" role="menuitem">' +
                '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="12" cy="12" r="9"/><path d="M12 3v18"/><path d="M12 3a9 9 0 0 1 0 18z" fill="currentColor"/></svg>' +
                '<span data-i18n="theme.auto">' + t('theme.auto', '自动', 'Auto') + '</span>' +
              '</div>' +
            '</div>';
        document.body.appendChild(wrap);

        var pickerSubscribed = false;
        function hydratePicker() {
            if (window.BYD && window.BYD.i18n && typeof window.BYD.i18n.hydrate === 'function') {
                try { window.BYD.i18n.hydrate(wrap); } catch (e) {}
            }
        }
        function subscribePickerI18n() {
            hydratePicker();
            if (!pickerSubscribed && window.BYD && window.BYD.i18n && typeof window.BYD.i18n.onChange === 'function') {
                pickerSubscribed = true;
                try { window.BYD.i18n.onChange(hydratePicker); } catch (e) {}
            }
        }
        subscribePickerI18n();
        if (!pickerSubscribed && window.addEventListener) {
            if (document.readyState !== 'complete') {
                window.addEventListener('load', subscribePickerI18n);
            } else {
                setTimeout(subscribePickerI18n, 200);
            }
        }

        var fab = wrap.querySelector('.byd-theme-fab');
        var opts = wrap.querySelectorAll('.byd-theme-opt');
        var refresh = function () {
            var cur = window.BYD.theme.get();
            for (var i = 0; i < opts.length; i++) {
                opts[i].classList.toggle('active', opts[i].dataset.theme === cur);
            }
        };
        refresh();
        fab.addEventListener('click', function (e) {
            e.stopPropagation();
            wrap.classList.toggle('open');
            refresh();
        });
        opts.forEach(function (o) {
            o.addEventListener('click', function () {
                window.BYD.theme.set(o.dataset.theme);
                refresh();
                wrap.classList.remove('open');
            });
        });
        document.addEventListener('click', function (e) {
            if (!wrap.contains(e.target)) wrap.classList.remove('open');
        });
        // Initial placement; recompute on resize so landscape ↔ portrait
        // rotation on the head unit picks the right corner each time.
        applyPickerAnchor(wrap);
        var anchorTimer = null;
        window.addEventListener('resize', function () {
            if (anchorTimer) clearTimeout(anchorTimer);
            anchorTimer = setTimeout(function () { applyPickerAnchor(wrap); }, 80);
        });
    }

    function mountPicker() {
        // Skip on login (no body yet during head load) — runs after DOMContentLoaded.
        // Skip if a host page explicitly opted out by setting body[data-no-theme-picker].
        // Skip inside the Android WebView — the app's Settings → Appearance
        // panel is the source of truth there; showing a redundant web picker
        // that gets overridden on next page-load would just confuse users.
        if (IN_APP_WEBVIEW) return;
        if (document.body && document.body.hasAttribute('data-no-theme-picker')) return;
        if (!document.body) return;
        injectPickerStyles();
        buildPickerDom();
    }
    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', mountPicker);
    } else {
        mountPicker();
    }

    // ─── Step 6: dynamic favicon / brand-logo selection ────────────────
    // Two icon families:
    //   • Baked tile (app-icon-{light,dark}.webp) — bg + glyph, used for
    //     favicon / apple-touch-icon where the surface has to be self-contained.
    //   • Transparent glyph (app-icon-glyph-{light,dark}.webp) — alpha + glyph
    //     only, used for in-page .brand-logo so the container can paint its
    //     own background from design-system tokens (no luminance mismatch).
    function applyThemeIcons(effective) {
        try {
            var isDark = (effective === 'dark');
            var tile = isDark ? '/shared/app-icon-dark.webp'        : '/shared/app-icon-light.webp';
            var glyph = isDark ? '/shared/app-icon-glyph-dark.webp' : '/shared/app-icon-glyph-light.webp';
            var fav = document.querySelector('link[rel~="icon"]');
            var at = document.querySelector('link[rel~="apple-touch-icon"]');
            var imgs = document.querySelectorAll('.brand-logo img');
            if (fav) fav.href = tile;
            if (at) at.href = tile;
            for (var i = 0; i < imgs.length; i++) imgs[i].src = glyph;
        } catch (e) { console.warn('applyThemeIcons', e); }
    }

    // Expose so late-mounted markup (sidebar injected by app-shell.js after
    // DOMContentLoaded) can re-apply once its <img> elements exist.
    window.BYD.theme.applyIcons = function () {
        var v = document.documentElement.getAttribute('data-theme');
        applyThemeIcons(v === 'light' ? 'light' : 'dark');
    };

    // ─── Step 6.5: China WGS-84 → GCJ-02 & AMap/Google deep-link helper ─
    // BYD GPS reports WGS-84. Inside Mainland China, external map links
    // use AMap (uri.amap.com) with GCJ-02 coordinates so links work without
    // a proxy and land accurately; outside Mainland China, Google Maps and
    // raw WGS-84 stay untouched.
    var GEO_PI = Math.PI;
    var GEO_A = 6378245.0;
    var GEO_EE = 0.00669342162296594323;

    function geoTransformLat(x, y) {
        var ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y
            + 0.1 * x * y + 0.2 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * GEO_PI) + 20.0 * Math.sin(2.0 * x * GEO_PI)) * 2.0 / 3.0;
        ret += (20.0 * Math.sin(y * GEO_PI) + 40.0 * Math.sin(y / 3.0 * GEO_PI)) * 2.0 / 3.0;
        ret += (160.0 * Math.sin(y / 12.0 * GEO_PI) + 320.0 * Math.sin(y * GEO_PI / 30.0)) * 2.0 / 3.0;
        return ret;
    }

    function geoTransformLng(x, y) {
        var ret = 300.0 + x + 2.0 * y + 0.1 * x * x
            + 0.1 * x * y + 0.1 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * GEO_PI) + 20.0 * Math.sin(2.0 * x * GEO_PI)) * 2.0 / 3.0;
        ret += (20.0 * Math.sin(x * GEO_PI) + 40.0 * Math.sin(x / 3.0 * GEO_PI)) * 2.0 / 3.0;
        ret += (150.0 * Math.sin(x / 12.0 * GEO_PI) + 300.0 * Math.sin(x / 30.0 * GEO_PI)) * 2.0 / 3.0;
        return ret;
    }

    function geoIsInChina(lat, lng) {
        if (typeof lat !== 'number' || typeof lng !== 'number'
                || !isFinite(lat) || !isFinite(lng)) {
            return false;
        }
        if (lat < 18.15 || lat > 53.6 || lng < 73.5 || lng > 135.1) return false;
        if (lat >= 21.8 && lat <= 25.4 && lng >= 119.3 && lng <= 122.1) return false;
        if (lng > 124.4 && lat < 40.5) return false;
        if (lat < 21.1 && (lng < 108.5 || lng > 111.5)) return false;
        if (lat < 27.3 && lng < 97.4) return false;
        if (lat < 35.2 && lng < 78.8) return false;
        return true;
    }

    function geoWgs84ToGcj02(lat, lng) {
        if (!geoIsInChina(lat, lng)) return { lat: lat, lng: lng };
        var dLat = geoTransformLat(lng - 105.0, lat - 35.0);
        var dLng = geoTransformLng(lng - 105.0, lat - 35.0);
        var radLat = lat / 180.0 * GEO_PI;
        var magic = Math.sin(radLat);
        magic = 1.0 - GEO_EE * magic * magic;
        var sqrtMagic = Math.sqrt(magic);
        dLat = (dLat * 180.0) / ((GEO_A * (1.0 - GEO_EE)) / (magic * sqrtMagic) * GEO_PI);
        dLng = (dLng * 180.0) / (GEO_A / sqrtMagic * Math.cos(radLat) * GEO_PI);
        return { lat: lat + dLat, lng: lng + dLng };
    }

    function geoEncodeLabel(label, fallback) {
        var text = (label && String(label).trim()) ? String(label).trim() : fallback;
        return encodeURIComponent(text);
    }

    function geoT(key, zhFb, enFb) {
        var fb = isChineseLocale() ? zhFb : enFb;
        try {
            var fn = window.BYD && window.BYD.i18n && window.BYD.i18n.t;
            if (typeof fn === 'function') {
                var v = fn(key);
                if (v && v !== key) return v;
            }
        } catch (e) {}
        return fb;
    }

    function geoNotify(msg, kind) {
        try {
            if (window.BYD && window.BYD.utils && typeof window.BYD.utils.toast === 'function') {
                window.BYD.utils.toast(msg, kind || 'info');
            }
        } catch (e) {}
    }

    function geoDetectOpenEnv() {
        var ua = '';
        var touchPoints = 0;
        try {
            if (typeof navigator !== 'undefined') {
                if (navigator.userAgent) ua = String(navigator.userAgent);
                if (typeof navigator.maxTouchPoints === 'number') touchPoints = navigator.maxTouchPoints;
            }
        } catch (e) {}
        var inApp = false;
        try {
            inApp = (typeof window !== 'undefined' && typeof window.AndroidBridge !== 'undefined');
        } catch (e) {}
        var inIframe = false;
        try {
            inIframe = (typeof window !== 'undefined' && window.self !== window.top);
        } catch (e) {
            inIframe = true;
        }
        var isIos = /iPhone|iPad|iPod/i.test(ua) || (/Macintosh/i.test(ua) && touchPoints > 1);
        var isAndroid = /Android/i.test(ua);
        var isMobile = isIos || isAndroid;
        var isWeChat = /MicroMessenger/i.test(ua);
        var isRestrictedAppBrowser = /(?:MicroMessenger|wxwork|DingTalk|Lark|Feishu|QQ\/)/i.test(ua);
        var isKnownThirdPartyBrowser = /(?:MQQBrowser|UCBrowser|Quark|baiduboxapp|SamsungBrowser|MiuiBrowser|HuaweiBrowser|HeyTapBrowser|VivoBrowser|OPR\/|Firefox)/i.test(ua);
        var isWebView = (isAndroid && (/(?:;\s*wv\)|WebView)/i.test(ua)
                || (/Version\/[\d.]+.*Chrome\//i.test(ua) && !isKnownThirdPartyBrowser && !/EdgA\/\d+/i.test(ua))))
            || (isIos && !/(?:Safari\/|CriOS\/|FxiOS\/|EdgiOS\/)/i.test(ua));
        var isChromeAndroid = isAndroid && !isWebView && !isRestrictedAppBrowser
            && /(?:Chrome|EdgA)\/\d+/i.test(ua)
            && !isKnownThirdPartyBrowser;
        return {
            inAppWebView: inApp,
            inIframe: inIframe,
            isIos: isIos,
            isAndroid: isAndroid,
            isMobile: isMobile,
            isWeChat: isWeChat,
            isRestrictedAppBrowser: isRestrictedAppBrowser,
            isWebView: isWebView,
            isChromeAndroid: isChromeAndroid
        };
    }

    function geoResolveOpenStrategy(lat, lng, env) {
        var nLat = Number(lat), nLng = Number(lng);
        if (!geoIsInChina(nLat, nLng)) return 'web';
        var info = env || geoDetectOpenEnv();
        if (info.inAppWebView) return 'web';
        if (!info.isMobile) return 'web';
        if (info.isRestrictedAppBrowser) return 'web';
        if (info.inIframe || info.isWebView) return 'sheet';
        if (info.isChromeAndroid) return 'android-intent';
        if (info.isAndroid) return 'android-scheme';
        if (info.isIos) return 'ios-scheme';
        return 'web';
    }

    function geoOpenWebTab(url) {
        try {
            // Note: window.open(..., '_blank', 'noopener') always returns null per spec;
            // never fall back to overwriting window.location.href on a falsy return value.
            window.open(url, '_blank', 'noopener');
            return;
        } catch (e) {}
        try {
            var a = document.createElement('a');
            a.href = url;
            a.target = '_blank';
            a.rel = 'noopener';
            if (a.style) a.style.display = 'none';
            if (document.body && typeof document.body.appendChild === 'function') {
                document.body.appendChild(a);
                if (typeof a.click === 'function') a.click();
                if (typeof document.body.removeChild === 'function') document.body.removeChild(a);
            }
        } catch (e2) {}
    }

    function geoLaunchSchemeWithFallback(schemeUrl, fallbackUrl, timeoutMs) {
        var cancelled = false;
        var timer = null;

        function cleanup() {
            if (timer !== null) {
                try { clearTimeout(timer); } catch (e) {}
                timer = null;
            }
            try {
                if (document && typeof document.removeEventListener === 'function') {
                    document.removeEventListener('visibilitychange', onVisibilityChange);
                }
            } catch (e) {}
            try {
                if (typeof window !== 'undefined' && typeof window.removeEventListener === 'function') {
                    window.removeEventListener('pagehide', cancel);
                    window.removeEventListener('blur', cancel);
                }
            } catch (e) {}
        }

        function cancel() {
            cancelled = true;
            cleanup();
        }

        function onVisibilityChange() {
            if (document && (document.hidden || document.webkitHidden)) {
                cancel();
            }
        }

        try {
            if (document && typeof document.addEventListener === 'function') {
                document.addEventListener('visibilitychange', onVisibilityChange);
            }
        } catch (e) {}
        try {
            if (typeof window !== 'undefined' && typeof window.addEventListener === 'function') {
                window.addEventListener('pagehide', cancel);
                window.addEventListener('blur', cancel);
            }
        } catch (e) {}

        timer = setTimeout(function () {
            if (cancelled) return;
            cleanup();
            try {
                window.location.href = fallbackUrl;
            } catch (e) {}
        }, timeoutMs);

        try {
            window.location.href = schemeUrl;
        } catch (e) {
            cancel();
            geoOpenWebTab(fallbackUrl);
        }
    }

    function geoCopyText(text, onDone) {
        function finish(ok) {
            geoNotify(
                ok
                    ? geoT('map.link_copied', '已复制高德链接', 'Map link copied')
                    : geoT('map.copy_failed', '复制失败', 'Copy failed'),
                ok ? 'success' : 'error'
            );
            if (typeof onDone === 'function') onDone(ok);
        }

        function execFallback() {
            var ok = false;
            var ta = null;
            try {
                ta = document.createElement('textarea');
                ta.value = text;
                ta.setAttribute('readonly', '');
                ta.style.position = 'fixed';
                ta.style.top = '-9999px';
                ta.style.left = '-9999px';
                ta.style.opacity = '0';
                document.body.appendChild(ta);
                if (typeof ta.select === 'function') ta.select();
                if (typeof ta.setSelectionRange === 'function') ta.setSelectionRange(0, text.length);
                if (typeof document.execCommand === 'function') {
                    ok = !!document.execCommand('copy');
                }
            } catch (e) {
                ok = false;
            } finally {
                if (ta && ta.parentNode && typeof ta.parentNode.removeChild === 'function') {
                    try { ta.parentNode.removeChild(ta); } catch (e2) {}
                }
            }
            finish(ok);
        }

        try {
            if (typeof navigator !== 'undefined' && navigator.clipboard
                    && typeof navigator.clipboard.writeText === 'function') {
                navigator.clipboard.writeText(text).then(function () {
                    finish(true);
                }, function () {
                    execFallback();
                });
                return;
            }
        } catch (e) {}
        execFallback();
    }

    var geoSheetKeyHandler = null;

    function geoCloseActionSheet() {
        try {
            if (geoSheetKeyHandler && typeof document.removeEventListener === 'function') {
                document.removeEventListener('keydown', geoSheetKeyHandler);
            }
        } catch (e) {}
        geoSheetKeyHandler = null;
        try {
            var existing = document.getElementById ? document.getElementById('bydGeoActionSheet') : null;
            if (existing && existing.parentNode && typeof existing.parentNode.removeChild === 'function') {
                existing.parentNode.removeChild(existing);
            }
        } catch (e) {}
    }

    function geoInjectSheetStyles() {
        try {
            if (document.getElementById && document.getElementById('byd-geo-sheet-style')) return;
            var s = document.createElement('style');
            s.id = 'byd-geo-sheet-style';
            s.textContent = [
                '#bydGeoActionSheet { position: fixed; left: 0; right: 0; top: 0; bottom: 0;',
                '   z-index: 100000; background: rgba(0, 0, 0, 0.56);',
                '   display: flex; align-items: flex-end; justify-content: center;',
                '   padding: 12px; padding-bottom: calc(12px + env(safe-area-inset-bottom, 0px));',
                '   font-family: var(--family-sans, system-ui, sans-serif); box-sizing: border-box; }',
                '#bydGeoActionSheet .byd-geo-sheet-panel {',
                '   width: 100%; max-width: 440px; border-radius: 16px;',
                '   background: var(--bg-elevated, #1E1E24);',
                '   border: 1px solid var(--border-default, rgba(255,255,255,0.12));',
                '   box-shadow: 0 12px 32px rgba(0,0,0,0.45);',
                '   padding: 16px; box-sizing: border-box; color: var(--text-primary, #fff); }',
                '#bydGeoActionSheet .byd-geo-sheet-title {',
                '   font-size: 16px; font-weight: 600; margin: 0 0 4px 0;',
                '   color: var(--text-primary, #fff); }',
                '#bydGeoActionSheet .byd-geo-sheet-sub {',
                '   font-size: 12px; margin: 0 0 14px 0; word-break: break-all;',
                '   color: var(--text-secondary, #A1A1AA); }',
                '#bydGeoActionSheet .byd-geo-sheet-btn {',
                '   display: flex; align-items: center; justify-content: center;',
                '   width: 100%; min-height: 48px; padding: 10px 14px; margin: 0 0 8px 0;',
                '   border-radius: 12px; box-sizing: border-box; text-decoration: none;',
                '   font-size: 15px; font-weight: 500; cursor: pointer;',
                '   background: var(--bg-hover, rgba(255,255,255,0.06)); color: var(--text-primary, #fff);',
                '   border: 1px solid var(--outline-variant, rgba(255,255,255,0.12)); }',
                '#bydGeoActionSheet .byd-geo-sheet-btn:active { opacity: 0.85; }',
                '#bydGeoActionSheet .byd-geo-sheet-primary {',
                '   background: var(--primary, #5DDBB6); color: var(--on-primary, #003828); border-color: transparent;',
                '   font-weight: 600; }',
                '#bydGeoActionSheet .byd-geo-sheet-cancel {',
                '   margin-bottom: 0; color: var(--text-secondary, #A1A1AA);',
                '   background: transparent; }'
            ].join(' ');
            if (document.head && typeof document.head.appendChild === 'function') {
                document.head.appendChild(s);
            }
        } catch (e) {}
    }

    function geoShowMobileIframeActionSheet(options) {
        if (!document || !document.body || typeof document.body.appendChild !== 'function') {
            geoOpenWebTab(options.webUrl);
            return;
        }
        geoCloseActionSheet();
        geoInjectSheetStyles();

        var backdrop = document.createElement('div');
        backdrop.id = 'bydGeoActionSheet';
        backdrop.setAttribute('role', 'dialog');
        backdrop.setAttribute('aria-modal', 'true');
        backdrop.setAttribute('aria-labelledby', 'bydGeoSheetTitle');

        var panel = document.createElement('div');
        panel.className = 'byd-geo-sheet-panel';

        var title = document.createElement('div');
        title.id = 'bydGeoSheetTitle';
        title.className = 'byd-geo-sheet-title';
        title.textContent = geoT('map.choose_open_method', '选择打开方式', 'Choose how to open');

        var sub = document.createElement('div');
        sub.className = 'byd-geo-sheet-sub';
        var coordText = (isFinite(options.lat) && isFinite(options.lng))
            ? (options.lat.toFixed(6) + ', ' + options.lng.toFixed(6)) : '';
        var labelIsCoord = options.label
            && /^\s*[+-]?\d+(?:\.\d+)?\s*,\s*[+-]?\d+(?:\.\d+)?\s*$/.test(options.label);
        sub.textContent = options.label
            ? ((coordText && !labelIsCoord) ? (options.label + ' · ' + coordText) : options.label)
            : coordText;

        var appLink = document.createElement('a');
        appLink.className = 'byd-geo-sheet-btn byd-geo-sheet-primary';
        appLink.href = options.appUrl;
        appLink.target = '_blank';
        appLink.rel = 'noopener';
        appLink.textContent = geoT('map.open_in_amap_app', '在高德地图 App 中打开', 'Open in AMap App');
        appLink.addEventListener('click', function () {
            setTimeout(geoCloseActionSheet, 150);
        });

        var webLink = document.createElement('a');
        webLink.className = 'byd-geo-sheet-btn';
        webLink.href = options.webUrl;
        webLink.target = '_blank';
        webLink.rel = 'noopener';
        webLink.textContent = geoT('map.open_in_amap_web', '高德网页版打开', 'Open AMap Web');
        webLink.addEventListener('click', function () {
            setTimeout(geoCloseActionSheet, 150);
        });

        var copyBtn = document.createElement('button');
        copyBtn.type = 'button';
        copyBtn.className = 'byd-geo-sheet-btn';
        copyBtn.textContent = geoT('map.copy_map_link', '复制高德链接', 'Copy Map Link');
        copyBtn.addEventListener('click', function () {
            geoCopyText(options.webUrl, function (ok) {
                copyBtn.textContent = ok
                    ? geoT('map.link_copied', '已复制高德链接', 'Map link copied')
                    : geoT('map.copy_failed', '复制失败', 'Copy failed');
                if (ok) geoCloseActionSheet();
            });
        });

        var cancelBtn = document.createElement('button');
        cancelBtn.type = 'button';
        cancelBtn.className = 'byd-geo-sheet-btn byd-geo-sheet-cancel';
        cancelBtn.textContent = geoT('common.cancel', '取消', 'Cancel');
        cancelBtn.addEventListener('click', function () {
            geoCloseActionSheet();
        });

        panel.appendChild(title);
        panel.appendChild(sub);
        panel.appendChild(appLink);
        panel.appendChild(webLink);
        panel.appendChild(copyBtn);
        panel.appendChild(cancelBtn);
        backdrop.appendChild(panel);

        backdrop.addEventListener('click', function (ev) {
            if (ev && ev.target === backdrop) geoCloseActionSheet();
        });

        geoSheetKeyHandler = function (ev) {
            if (ev && (ev.key === 'Escape' || ev.keyCode === 27)) {
                geoCloseActionSheet();
            }
        };
        if (typeof document.addEventListener === 'function') {
            document.addEventListener('keydown', geoSheetKeyHandler);
        }

        document.body.appendChild(backdrop);
    }

    function geoOpenMap(mode, lat, lng, label) {
        if (lat == null || lng == null || lat === '' || lng === '') return null;
        var nLat = Number(lat), nLng = Number(lng);
        if (!isFinite(nLat) || !isFinite(nLng)) return null;
        var isNav = (mode === 'navigation');
        var webUrl = isNav
            ? window.BYD.geo.navigationUrl(nLat, nLng, label)
            : window.BYD.geo.locationUrl(nLat, nLng, label);
        var env = geoDetectOpenEnv();
        var strategy = geoResolveOpenStrategy(nLat, nLng, env);
        var targetUrl = webUrl;

        if (strategy === 'android-intent') {
            targetUrl = window.BYD.geo.amapAppUrl(mode, nLat, nLng, label, 'android-intent');
            try {
                window.location.href = targetUrl;
            } catch (e) {
                geoOpenWebTab(webUrl);
            }
        } else if (strategy === 'android-scheme') {
            targetUrl = window.BYD.geo.amapAppUrl(mode, nLat, nLng, label, 'android');
            geoLaunchSchemeWithFallback(targetUrl, webUrl, 1500);
        } else if (strategy === 'ios-scheme') {
            targetUrl = window.BYD.geo.amapAppUrl(mode, nLat, nLng, label, 'ios');
            geoLaunchSchemeWithFallback(targetUrl, webUrl, 1800);
        } else if (strategy === 'sheet') {
            var appPlatform = env.isIos ? 'ios' : (env.isChromeAndroid ? 'android-intent' : 'android');
            targetUrl = window.BYD.geo.amapAppUrl(mode, nLat, nLng, label, appPlatform);
            var fallbackLabel = geoT('map.your_vehicle', '车辆位置', 'Your Vehicle');
            geoShowMobileIframeActionSheet({
                label: (label && String(label).trim()) ? String(label).trim() : fallbackLabel,
                lat: nLat,
                lng: nLng,
                appUrl: targetUrl,
                webUrl: webUrl
            });
        } else {
            geoOpenWebTab(webUrl);
        }

        return { strategy: strategy, webUrl: webUrl, targetUrl: targetUrl };
    }

    window.BYD.geo = {
        isInChina: geoIsInChina,
        wgs84ToGcj02: geoWgs84ToGcj02,
        navigationUrl: function (lat, lng, label) {
            var nLat = Number(lat), nLng = Number(lng);
            if (geoIsInChina(nLat, nLng)) {
                var gcj = geoWgs84ToGcj02(nLat, nLng);
                return 'https://uri.amap.com/navigation?to='
                    + gcj.lng.toFixed(6) + ',' + gcj.lat.toFixed(6) + ','
                    + geoEncodeLabel(label, '车辆位置')
                    + '&mode=car&policy=1&coordinate=gaode&callnative=1&src=overdrive';
            }
            return 'https://www.google.com/maps/dir/?api=1&destination='
                + nLat.toFixed(6) + ',' + nLng.toFixed(6) + '&travelmode=driving';
        },
        locationUrl: function (lat, lng, label) {
            var nLat = Number(lat), nLng = Number(lng);
            if (geoIsInChina(nLat, nLng)) {
                var gcj = geoWgs84ToGcj02(nLat, nLng);
                return 'https://uri.amap.com/marker?position='
                    + gcj.lng.toFixed(6) + ',' + gcj.lat.toFixed(6)
                    + '&name=' + geoEncodeLabel(label, '车辆位置')
                    + '&coordinate=gaode&callnative=1&src=overdrive';
            }
            return 'https://maps.google.com/?q=' + nLat.toFixed(6) + ',' + nLng.toFixed(6);
        },
        amapAppUrl: function (mode, lat, lng, label, platform) {
            var nLat = Number(lat), nLng = Number(lng);
            if (!geoIsInChina(nLat, nLng)) return null;
            var gcj = geoWgs84ToGcj02(nLat, nLng);
            var latStr = gcj.lat.toFixed(6);
            var lngStr = gcj.lng.toFixed(6);
            var name = geoEncodeLabel(label, '车辆位置');
            var isNav = (mode === 'navigation');
            if (platform === 'ios') {
                if (isNav) {
                    return 'iosamap://path?sourceApplication=overdrive&dlat=' + latStr
                        + '&dlon=' + lngStr + '&dname=' + name + '&dev=0&t=0';
                }
                return 'iosamap://viewMap?sourceApplication=overdrive&poiname=' + name
                    + '&lat=' + latStr + '&lon=' + lngStr + '&dev=0';
            }
            var pathPart = isNav
                ? ('route/plan/?sourceApplication=overdrive&dlat=' + latStr
                    + '&dlon=' + lngStr + '&dname=' + name + '&dev=0&t=0')
                : ('viewMap?sourceApplication=overdrive&poiname=' + name
                    + '&lat=' + latStr + '&lon=' + lngStr + '&dev=0');
            if (platform === 'android-intent') {
                var webUrl = isNav
                    ? window.BYD.geo.navigationUrl(nLat, nLng, label)
                    : window.BYD.geo.locationUrl(nLat, nLng, label);
                return 'intent://' + pathPart
                    + '#Intent;scheme=androidamap;package=com.autonavi.minimap;S.browser_fallback_url='
                    + encodeURIComponent(webUrl) + ';end';
            }
            return 'androidamap://' + pathPart;
        },
        openNavigation: function (lat, lng, label) {
            return geoOpenMap('navigation', lat, lng, label);
        },
        openLocation: function (lat, lng, label) {
            return geoOpenMap('location', lat, lng, label);
        },
        _detectOpenEnv: geoDetectOpenEnv,
        _resolveOpenStrategy: geoResolveOpenStrategy
    };

    // ─── Step 7: Leaflet tile-layer theming ─────────────────────────────
    // Embedded maps automatically use fast domestic AMap tiles (with
    // seamless WGS-84 ↔ GCJ-02 pixel alignment so all markers, safe zones,
    // and trip polylines stay accurate) inside Mainland China, and keyless
    // OSM.de raster tiles outside China. Filtering gives day/night styling
    // without fetching a second tile set.
    var TILE_URL = 'https://tile.openstreetmap.de/{z}/{x}/{y}.png';
    var TILE_ATTRIBUTION = '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap contributors</a>';
    var AMAP_TILE_URL = 'https://webrd0{s}.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x={x}&y={y}&z={z}';
    var AMAP_ATTRIBUTION = '&copy; 高德地图';

    function isChineseLocale() {
        try {
            var i18nLang = (window.BYD && window.BYD.i18n && window.BYD.i18n.getLang)
                ? window.BYD.i18n.getLang() : '';
            var stored = '';
            try {
                stored = localStorage.getItem('overdrive_locale')
                    || localStorage.getItem('byd_lang')
                    || localStorage.getItem('overdrive_lang') || '';
            } catch (e) {}
            var docLang = (document.documentElement && document.documentElement.lang) || '';
            var navLang = (typeof navigator !== 'undefined' && navigator.language) ? navigator.language : '';
            var candidate = String(i18nLang || stored || docLang || navLang).toLowerCase();
            if (!candidate) return true;
            return candidate.indexOf('zh') === 0;
        } catch (e) {
            return true;
        }
    }

    function shouldUseAmapForMap(map) {
        try {
            var c = map && map.getCenter ? map.getCenter() : null;
            if (c && isFinite(c.lat) && isFinite(c.lng)
                    && (Math.abs(c.lat) > 0.1 || Math.abs(c.lng) > 0.1)) {
                return geoIsInChina(c.lat, c.lng);
            }
        } catch (e) { /* fall through to locale heuristic */ }
        return isChineseLocale();
    }

    function createGcj02TileLayer(url, options) {
        var GcjLayer = L.TileLayer.extend({
            _computeGcjOffset: function (center, zoom) {
                var map = this._map;
                if (!map || !center || typeof zoom !== 'number' || zoom < 4
                        || !geoIsInChina(center.lat, center.lng)) {
                    return L.point(0, 0);
                }
                var gcj = geoWgs84ToGcj02(center.lat, center.lng);
                var pWgs = map.project(center, zoom);
                var pGcj = map.project(L.latLng(gcj.lat, gcj.lng), zoom);
                return pGcj.subtract(pWgs).round();
            },
            _levelGcjOffset: function (center) {
                var level = this._level;
                if (!level) return L.point(0, 0);
                if (!level._gcjOffset) {
                    var ref = center || (this._map ? this._map.getCenter() : null);
                    level._gcjOffset = this._computeGcjOffset(ref, this._tileZoom);
                }
                return level._gcjOffset;
            },
            _getTiledPixelBounds: function (center) {
                var bounds = L.TileLayer.prototype._getTiledPixelBounds.call(this, center);
                var delta = this._levelGcjOffset(center);
                if (delta.x === 0 && delta.y === 0) return bounds;
                return L.bounds(bounds.min.add(delta), bounds.max.add(delta));
            },
            _getTilePos: function (coords) {
                var pos = L.TileLayer.prototype._getTilePos.call(this, coords);
                var delta = this._levelGcjOffset(null);
                if (delta.x === 0 && delta.y === 0) return pos;
                return pos.subtract(delta);
            },
            _syncGcjDrift: function () {
                var level = this._level;
                if (!level || !level._gcjOffset || !this._map) return;
                var latest = this._computeGcjOffset(this._map.getCenter(), this._tileZoom);
                if (Math.abs(latest.x - level._gcjOffset.x) > 4
                        || Math.abs(latest.y - level._gcjOffset.y) > 4) {
                    level._gcjOffset = latest;
                    this.redraw();
                }
            }
        });
        return new GcjLayer(url, options);
    }

    function tileFilterForTheme() {
        return document.documentElement.getAttribute('data-theme') === 'light'
            ? 'saturate(.62) brightness(1.04) contrast(.93)'
            : 'invert(.91) hue-rotate(180deg) brightness(.66) contrast(.92) saturate(.68)';
    }
    function applyTileTheme(layer) {
        var container = layer && layer.getContainer && layer.getContainer();
        if (!container) return;
        var filter = tileFilterForTheme();
        container.style.filter = filter;
        container.style.webkitFilter = filter;
    }
    /**
     * Attach the theme-aware tile layer (AMap with GCJ-02 alignment inside
     * Mainland China, OSM.de elsewhere) and keep its filter in sync with the
     * current theme. The caller still owns the map and layer lifecycle.
     */
    window.BYD.theme.attachMapTiles = function (map) {
        if (!map || typeof L === 'undefined') return null;
        if (!map.attributionControl) {
            map.attributionControl = L.control.attribution({
                position: 'bottomright',
                prefix: false
            }).addTo(map);
        }
        var amapLayer = createGcj02TileLayer(AMAP_TILE_URL, {
            subdomains: '1234',
            maxZoom: 19,
            maxNativeZoom: 18,
            attribution: AMAP_ATTRIBUTION
        });
        var osmLayer = L.tileLayer(TILE_URL, {
            maxZoom: 19,
            attribution: TILE_ATTRIBUTION
        });
        var activeIsAmap = shouldUseAmapForMap(map);
        var activeLayer = activeIsAmap ? amapLayer : osmLayer;
        activeLayer.addTo(map);
        applyTileTheme(activeLayer);

        function syncProvider() {
            try {
                var wantAmap = shouldUseAmapForMap(map);
                if (wantAmap !== activeIsAmap) {
                    if (map.hasLayer(activeLayer)) map.removeLayer(activeLayer);
                    activeIsAmap = wantAmap;
                    activeLayer = activeIsAmap ? amapLayer : osmLayer;
                    activeLayer.addTo(map);
                    applyTileTheme(activeLayer);
                } else if (activeIsAmap && activeLayer._syncGcjDrift) {
                    activeLayer._syncGcjDrift();
                }
            } catch (e) { /* map may be mid-teardown — ignore */ }
        }

        map.on('moveend zoomend', syncProvider);
        var obs = new MutationObserver(function () {
            try { applyTileTheme(activeLayer); }
            catch (e) { /* map may be mid-teardown — ignore */ }
        });
        obs.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });
        map.on('remove', function () {
            obs.disconnect();
            map.off('moveend zoomend', syncProvider);
        });
        return activeLayer;
    };

    // Initial apply (favicon only — brand-logo imgs may not exist yet) and
    // observe future data-theme changes.
    try {
        applyThemeIcons(resolveEffective(readStoredTheme()));
        // Re-apply on DOMContentLoaded so any markup injected synchronously
        // during parse (or by scripts running before us) picks up the right
        // icon. app-shell.js also calls BYD.theme.applyIcons() after mount.
        if (document.readyState === 'loading') {
            document.addEventListener('DOMContentLoaded', window.BYD.theme.applyIcons);
        } else {
            window.BYD.theme.applyIcons();
        }
        var mo = new MutationObserver(function (mutations) {
            mutations.forEach(function (m) {
                if (m.attributeName === 'data-theme') {
                    window.BYD.theme.applyIcons();
                }
            });
        });
        mo.observe(document.documentElement, { attributes: true });
    } catch (e) { /* noop */ }
})();
