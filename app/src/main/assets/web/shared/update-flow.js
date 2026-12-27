/**
 * Update Flow — sidebar entry + check + confirmation modal + progress + reconnect.
 *
 * Loads on every page that has core.js. Auto-injects a "Check for Updates"
 * link into .sidebar-nav at DOMContentLoaded. Click → /api/update/check →
 * confirmation modal (with cloudflared rotation warning + LAN-IP hint +
 * in-car-app recommendation) → /api/update/install → polls /api/update/progress
 * → handles the inevitable mid-install daemon disconnect by polling /status
 * until appVersion advances, then shows a "✅ Updated" banner.
 */
(function () {
    'use strict';

    var STYLE_INJECTED = false;
    var pollTimer = null;
    var reconnectTimer = null;

    function $(id) { return document.getElementById(id); }
    function toast(msg, type) {
        if (window.BYD && BYD.utils && BYD.utils.toast) BYD.utils.toast(msg, type || 'info');
        else console.log('[Update] ' + msg);
    }

    // ─────────────────────────── Styles ───────────────────────────

    function injectStyles() {
        if (STYLE_INJECTED) return;
        STYLE_INJECTED = true;
        var css = `
        .upd-modal-bg { position:fixed; inset:0; background:rgba(0,0,0,0.72); z-index:9000; display:flex; align-items:center; justify-content:center; padding:16px; }
        .upd-modal { background:#0e1218; color:#e8eef5; padding:24px; max-width:520px; width:100%; border-radius:14px; border:1px solid #232a35; box-shadow:0 24px 60px rgba(0,0,0,0.6); max-height:90vh; overflow:auto; }
        .upd-modal h2 { margin:0 0 6px; font-size:18px; font-weight:600; color:#fff; }
        .upd-modal h2 span.upd-newv { color:#3b82f6; }
        .upd-modal .upd-current { color:#9aa6b3; font-size:12px; margin-bottom:14px; }
        .upd-rel-notes { background:#0a0d12; border:1px solid #1a1f28; border-radius:8px; padding:10px 12px; color:#cdd6e0; font-size:12px; line-height:1.55; max-height:140px; overflow:auto; white-space:pre-wrap; margin-bottom:14px; }
        .upd-warn { background:#1a1f28; border:1px solid #2a3340; border-radius:10px; padding:4px 14px; }
        .upd-row { display:flex; gap:12px; align-items:flex-start; padding:12px 0; font-size:13px; line-height:1.5; }
        .upd-row + .upd-row { border-top:1px solid #232a35; }
        .upd-row .upd-icon { font-size:18px; flex:none; line-height:1.2; }
        .upd-row strong { color:#fff; font-weight:600; }
        .upd-row code { background:#0a0d12; padding:1px 6px; border-radius:4px; font-family:ui-monospace,monospace; font-size:12px; }
        .upd-row.upd-rec { background:linear-gradient(0deg,rgba(245,158,11,0.05),rgba(245,158,11,0.05)); margin:0 -14px; padding:12px 14px; border-radius:8px; }
        .upd-row.upd-rec strong { color:#f59e0b; }
        .upd-actions { display:flex; gap:10px; justify-content:flex-end; margin-top:18px; }
        .upd-btn { padding:10px 20px; border-radius:8px; font-weight:600; font-size:13px; border:0; cursor:pointer; font-family:inherit; }
        .upd-btn-cancel { background:transparent; color:#cdd6e0; }
        .upd-btn-cancel:hover { background:#1a1f28; }
        .upd-btn-primary { background:#3b82f6; color:#fff; }
        .upd-btn-primary:hover { background:#2563eb; }
        .upd-btn-primary:disabled { background:#374151; cursor:not-allowed; }

        /* Progress card */
        .upd-progress { padding:8px 0 4px; }
        .upd-progress-phase { font-size:13px; color:#cdd6e0; margin-bottom:10px; min-height:18px; }
        .upd-progress-bar { height:8px; background:#0a0d12; border-radius:4px; overflow:hidden; margin-bottom:8px; }
        .upd-progress-fill { height:100%; background:linear-gradient(90deg,#3b82f6,#60a5fa); transition:width 0.4s ease; width:0%; }
        .upd-progress-fill.indeterminate { background:linear-gradient(90deg,#1a1f28 0%,#3b82f6 50%,#1a1f28 100%); background-size:200% 100%; animation:updIndet 1.4s linear infinite; width:100%; }
        @keyframes updIndet { 0% { background-position:200% 0; } 100% { background-position:-200% 0; } }
        .upd-progress-meta { display:flex; align-items:center; justify-content:space-between; font-size:12px; color:#9aa6b3; font-variant-numeric:tabular-nums; margin-bottom:6px; min-height:16px; }
        .upd-progress-size { color:#cdd6e0; }
        .upd-progress-speed { margin-left:12px; color:#60a5fa; font-weight:600; white-space:nowrap; }
        .upd-progress-msg { font-size:11px; color:#9aa6b3; min-height:14px; }
        .upd-disconnect { background:#0a0d12; border:1px dashed #2a3340; border-radius:8px; padding:14px; margin-top:14px; font-size:12px; color:#cdd6e0; line-height:1.55; }
        .upd-disconnect strong { color:#f59e0b; }

        /* Sidebar entry — match existing .nav-link visual treatment */
        .nav-link.nav-link-update .upd-badge { margin-left:auto; background:#e53935; color:#fff; font-size:10px; font-weight:700; padding:2px 7px; border-radius:999px; line-height:1.3; flex:none; }
        .nav-link.nav-link-update.has-update svg { color:#e53935; }
        .nav-link.nav-link-update .upd-compact-dot { display:none; position:absolute; top:9px; right:16px; width:8px; height:8px; border-radius:50%; background:#e53935; border:1.5px solid var(--bg-surface, #1a1f1d); pointer-events:none; }
        .nav-group-header .upd-group-badge { display:none; background:#e53935; color:#fff; font-size:9px; font-weight:700; padding:1px 6px; border-radius:999px; line-height:1.3; flex:none; letter-spacing:0; text-transform:none; }
        .nav-group-header[data-collapsed="true"].has-update-group .upd-group-badge { display:inline-flex; align-items:center; }

        /* Channel switcher (segmented control) */
        .upd-channel { display:flex; border:1px solid #232a35; border-radius:10px; overflow:hidden; margin-bottom:16px; }
        .upd-channel-seg { flex:1; padding:10px 8px; background:#0a0d12; color:#9aa6b3; font-size:13px; font-weight:600; text-align:center; cursor:pointer; border:0; font-family:inherit; }
        .upd-channel-seg + .upd-channel-seg { border-left:1px solid #232a35; }
        .upd-channel-seg.active { background:#16202c; color:#fff; }
        .upd-channel-seg:disabled { cursor:default; opacity:0.7; }
        .upd-channel-desc { font-size:11px; color:#9aa6b3; line-height:1.5; margin:-8px 0 16px; }

        /* Report-a-bug block (Braveheart beta channel) */
        .upd-report { background:rgba(245,158,11,0.06); border:1px solid rgba(245,158,11,0.28); border-radius:10px; padding:12px 14px; margin:0 0 16px; }
        .upd-report-how { font-size:12px; color:#cdd6e0; line-height:1.5; margin-bottom:10px; }
        .upd-report-links { display:flex; flex-wrap:wrap; }
        .upd-report-link { font-size:12px; font-weight:600; color:#f59e0b; text-decoration:none; padding:6px 12px; border:1px solid rgba(245,158,11,0.4); border-radius:8px; }
        /* Margin-based gap (Chrome 58 head unit lacks flex gap) */
        .upd-report-link + .upd-report-link { margin-left:8px; }

        /* Alpha version catalog */
        .upd-catalog { display:block; max-height:48vh; overflow:auto; margin:4px 0 4px; }
        .upd-ver { display:block; width:100%; text-align:left; background:#0a0d12; border:1px solid #1a1f28; border-radius:10px; padding:12px 14px; color:#e8eef5; font-family:inherit; cursor:pointer; }
        /* Sibling spacing via margin (NOT flex gap — Chrome 58 head-unit). */
        .upd-ver + .upd-ver { margin-top:8px; }
        .upd-ver:hover { background:#11161d; border-color:#2a3340; }
        .upd-ver-top { display:flex; align-items:center; }
        .upd-ver-name { font-size:14px; font-weight:600; color:#fff; }
        .upd-ver-pill { margin-left:8px; font-size:10px; font-weight:700; padding:1px 7px; border-radius:9px; line-height:1.4; white-space:nowrap; flex:none; }
        .upd-ver-pill.current { background:#1f6f4a; color:#d6ffe8; }
        .upd-ver-pill.older { background:#3a2a18; color:#f3c98b; }
        .upd-ver-meta { margin-left:auto; display:flex; align-items:center; font-size:11px; color:#9aa6b3; font-variant-numeric:tabular-nums; flex:none; }
        .upd-ver-size { color:#cdd6e0; white-space:nowrap; }
        .upd-ver-date { margin-left:8px; font-size:11px; color:#9aa6b3; white-space:nowrap; }
        .upd-ver-notes { font-size:11px; color:#9aa6b3; line-height:1.5; margin-top:6px; max-height:54px; overflow:hidden; white-space:pre-wrap; }
        .upd-catalog-empty { padding:18px 4px; font-size:13px; color:#9aa6b3; text-align:center; }
        `;
        var s = document.createElement('style');
        s.textContent = css;
        document.head.appendChild(s);
    }

    // ─────────────────────── Sidebar entry ───────────────────────

    function injectSidebarEntry() {
        var nav = document.querySelector('.sidebar-nav');
        if (!nav) return;
        // Don't double-inject
        if (nav.querySelector('.nav-link-update')) return;

        var a = document.createElement('a');
        a.href = '#';
        a.className = 'nav-link nav-link-update';
        a.id = 'navUpdateLink';
        // aria-label doubles as the tooltip text in collapsed-rail variants.
        a.setAttribute('aria-label', (window.BYD && BYD.i18n && BYD.i18n.t('update.check_for_updates')) || '查看更新');
        a.innerHTML =
            '<svg class="nav-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">' +
            '<polyline points="23 4 23 10 17 10"/>' +
            '<polyline points="1 20 1 14 7 14"/>' +
            '<path d="M3.51 9a9 9 0 0 1 14.85-3.36L23 10M1 14l4.64 4.36A9 9 0 0 0 20.49 15"/>' +
            '</svg>' +
            // Mark the span with data-i18n so the runtime re-translates it
            // once the catalog finishes loading. Without this attribute, the
            // initial t() call returns the literal key ("update.check_for_updates")
            // when run before BYD.i18n.init() resolves, and there's nothing to
            // re-evaluate later. BYD.i18n.t() returns null while the catalog
            // is still loading — guard with the default fallback so we never
            // render the literal "null" while the user waits for the first
            // hydrate() pass.
            '<span data-i18n="update.check_for_updates">' + ((window.BYD && BYD.i18n && BYD.i18n.t('update.check_for_updates')) || '查看更新') + '</span>';
        a.addEventListener('click', function (e) {
            e.preventDefault();
            startCheckFlow();
        });

        // Place the link UNDER the About entry so the two share the About
        // group — "Check for Updates" is conceptually meta information about
        // the app, not a top-level destination. Falls back to appendChild
        // for pages that don't render an About link.
        var aboutLink = nav.querySelector('.nav-link[href="about.html"]');
        if (aboutLink && aboutLink.parentNode) {
            // insertBefore(a, aboutLink.nextSibling) lands the new link
            // immediately after About, which is where the About group ends
            // (no further dividers after the About header in NAV_ITEMS).
            aboutLink.parentNode.insertBefore(a, aboutLink.nextSibling);
        } else {
            nav.appendChild(a);
        }

        // app-shell.js wired the About group BEFORE we injected this link,
        // so the new sibling isn't tracked as a member yet. Ask the shell
        // to rewire — the call is idempotent (headers stay wired once,
        // the collapse state is reapplied to current siblings).
        if (window.OverdriveAppShell && typeof window.OverdriveAppShell.rewireNavGroups === 'function') {
            window.OverdriveAppShell.rewireNavGroups();
        }
        try {
            if (typeof localStorage !== 'undefined' && localStorage.getItem('upd_availableBadge') === '1') {
                setBadge(true);
            }
        } catch (e) {}
    }

    // ─────────────────────── Check + Modal ───────────────────────

    function startCheckFlow() {
        var link = $('navUpdateLink');
        if (link) link.style.opacity = '0.6';
        toast(BYD.i18n.t('update.checking'), 'info');

        // Defensive: parse body as text first so we can surface a useful
        // error when the server returns an empty body (the previous "JSON
        // parse: unexpected end of data" crash) or non-JSON content. The
        // common cause is a 20s update-check that hits an upstream
        // exception and is swallowed by the HTTP loop's outer catch — the
        // socket closes with no body. We treat that as a generic "check
        // failed" and surface it cleanly instead of crashing the toast.
        fetch('/api/update/check').then(function (r) {
            return r.text().then(function (text) {
                return { status: r.status, ok: r.ok, body: text };
            });
        }).then(function (resp) {
            if (link) link.style.opacity = '';
            var res;
            try {
                res = resp.body ? JSON.parse(resp.body) : null;
            } catch (e) {
                res = null;
            }
            if (!res) {
                var hint = !resp.body
                    ? BYD.i18n.t('errors.network')
                    : ('HTTP ' + resp.status);
                toast(BYD.i18n.t('update.check_failed', {error: hint}), 'error');
                return;
            }
            if (res.error) {
                toast(BYD.i18n.t('update.check_failed', {error: res.error}), 'error');
                return;
            }
            // Alpha (archive): "Check for Updates" opens the version catalog
            // rather than a single install prompt. The /check response tells
            // us the channel so we don't need a second round-trip to decide.
            if (res.channel === 'alpha') {
                startCatalogFlow();
                return;
            }
            if (!res.available) {
                // Braveheart, up to date. Show a small modal (not just a toast)
                // so the channel switcher is reachable — this is where a
                // braveheart user goes to switch back to Alpha.
                showUpToDateModal(res.currentVersion || '', res.channel || 'braveheart');
                return;
            }
            // Braveheart update available — fetch preview metadata + show modal.
            // Same defensive body parse on the preview endpoint.
            fetch('/api/update/preview').then(function (r) {
                return r.text().then(function (text) { return text; });
            }).then(function (text) {
                var preview = null;
                try { preview = text ? JSON.parse(text) : null; } catch (e) {}
                showConfirmModal(res, preview || {});
            }).catch(function () {
                showConfirmModal(res, {});
            });
        }).catch(function (e) {
            if (link) link.style.opacity = '';
            toast(BYD.i18n.t('update.check_failed', {error: (e && e.message) ? e.message : BYD.i18n.t('errors.network')}), 'error');
        });
    }

    function shouldWarnTunnelRotation(preview, hostname, pathname) {
        var host = String(hostname || '').toLowerCase();
        var path = String(pathname || '');
        if (host.indexOf('.trycloudflare.com') !== -1) {
            return true;
        }
        if (!preview || !preview.tunnelUrlMayChange) {
            return false;
        }
        if (path.indexOf('/app/') === 0) {
            return false;
        }
        if (host === 'localhost' || host === '127.0.0.1' || host === '::1' ||
            host.indexOf('.ts.net') !== -1 ||
            /^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.|100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.)/.test(host)) {
            return false;
        }
        return true;
    }

    function formatTunnelDisplayName(type) {
        var key = String(type || '').toLowerCase();
        if (key === 'wireguard') return 'WireGuard';
        if (key === 'tailscale') return 'Tailscale';
        if (key === 'zrok') return 'Zrok';
        if (key === 'cloudflared') return 'Cloudflared';
        return String(type || '');
    }

    function showConfirmModal(res, preview) {
        injectStyles();
        // Replace any existing modal (e.g. the alpha catalog) rather than
        // stacking a second #updModalBg — duplicate ids would make $() and
        // the Cancel/close handlers target the wrong element.
        closeModal();
        var bg = document.createElement('div');
        bg.className = 'upd-modal-bg';
        bg.id = 'updModalBg';

        var rotates = shouldWarnTunnelRotation(
            preview,
            window.location && window.location.hostname,
            window.location && window.location.pathname
        );
        var tunnelType = preview.tunnelType || 'unknown';
        var lanIps = (preview.localIpAddresses || []).join(', ');
        var downSec = preview.estimatedDowntimeSeconds || 150;
        var localSec = preview.localRecoverySeconds || 60;
        var DEFAULT_INAPP_REASON = 'BYD clears the auto-start whitelist on every install. The in-car app prompts you to re-enable it; the webapp can\'t.';
        var recommend = preview.recommendInApp !== false;
        var rawRecommendReason = (preview.recommendInAppReason || '').replace(/^\s+|\s+$/g, '');
        var recommendReason = (rawRecommendReason && rawRecommendReason !== DEFAULT_INAPP_REASON)
            ? rawRecommendReason
            : '';

        var rotationRowHtml = rotates ?
            '<div class="upd-row">' +
              '<span class="upd-icon">🔁</span>' +
              '<div>' + BYD.i18n.t('update.rotation_warning') + '</div>' +
            '</div>' : (
                tunnelType !== 'unknown' && tunnelType !== 'none' && tunnelType !== 'cloudflared' ?
                '<div class="upd-row">' +
                  '<span class="upd-icon">🔗</span>' +
                  '<div>' + BYD.i18n.t('update.tunnel_stable', {type: escapeHtml(formatTunnelDisplayName(tunnelType))}) + '</div>' +
                '</div>' : ''
            );

        var lanRowHtml = lanIps ?
            '<div class="upd-row">' +
              '<span class="upd-icon">🏠</span>' +
              '<div>' + BYD.i18n.t('update.lan_hint', {ips: escapeHtml(lanIps), seconds: Math.round((downSec - localSec))}) + '</div>' +
            '</div>' : '';

        var recommendRowHtml = recommend ?
            '<div class="upd-row upd-rec">' +
              '<span class="upd-icon">⚠️</span>' +
              '<div>' + BYD.i18n.t('update.recommend_inapp_intro', {reason: escapeHtml(recommendReason || BYD.i18n.t('update.recommend_inapp_default'))}) +
              '</div>' +
            '</div>' : '';

        // Downgrade note — only for an alpha pick that's older than installed.
        var downgradeRowHtml = res._isDowngrade ?
            '<div class="upd-row">' +
              '<span class="upd-icon">⬇️</span>' +
              '<div>' + BYD.i18n.t('update.downgrade_note') + '</div>' +
            '</div>' : '';

        var currentText = BYD.i18n.t('update.currently_on', {version: res.currentVersion || ''});
        if (typeof res.apkSizeBytes === 'number' && res.apkSizeBytes > 0) {
            currentText += ' · ' + BYD.i18n.t('update.package_size', {size: formatUpdateBytes(res.apkSizeBytes)});
        }

        bg.innerHTML =
            '<div class="upd-modal" role="dialog" aria-labelledby="updTitle">' +
              '<h2 id="updTitle">' + BYD.i18n.t('update.title_update_to', {version: escapeHtml(res.remoteVersion || '')}) + '</h2>' +
              '<div class="upd-current">' + escapeHtml(currentText) + '</div>' +
              (res.releaseNotes ? '<div class="upd-rel-notes">' + escapeHtml(res.releaseNotes) + '</div>' : '') +
              '<div class="upd-warn">' +
                '<div class="upd-row">' +
                  '<span class="upd-icon">⏱️</span>' +
                  '<div>' + BYD.i18n.t('update.downtime_warning', {minutes: Math.round(downSec / 60)}) + '</div>' +
                '</div>' +
                rotationRowHtml +
                lanRowHtml +
                downgradeRowHtml +
                recommendRowHtml +
              '</div>' +
              '<div class="upd-actions">' +
                '<button class="upd-btn upd-btn-cancel" id="updCancel">' + escapeHtml(BYD.i18n.t('common.cancel')) + '</button>' +
                '<button class="upd-btn upd-btn-primary" id="updConfirm">' + escapeHtml(recommend ? BYD.i18n.t('update.install_anyway') : BYD.i18n.t('update.install')) + '</button>' +
              '</div>' +
            '</div>';

        document.body.appendChild(bg);
        $('updCancel').addEventListener('click', closeModal);
        $('updConfirm').addEventListener('click', function () {
            startInstall(res.currentVersion, res.remoteVersion, res._targetTag, res.apkSizeBytes);
        });
        bg.addEventListener('click', function (e) { if (e.target === bg) closeModal(); });
    }

    function closeModal() {
        var bg = $('updModalBg');
        if (bg) bg.remove();
    }

    // Braveheart "up to date" — a small modal carrying the channel switcher so
    // the user can drop back to Alpha (the switcher is otherwise only in the
    // alpha catalog / braveheart confirm).
    function showUpToDateModal(currentVersion, channel) {
        injectStyles();
        closeModal();
        var bg = document.createElement('div');
        bg.className = 'upd-modal-bg';
        bg.id = 'updModalBg';
        bg.innerHTML =
            '<div class="upd-modal" role="dialog">' +
              '<h2>' + escapeHtml(BYD.i18n.t('update.latest_version', {version: currentVersion})) + '</h2>' +
              '<div id="updChannelMount"></div>' +
              '<div class="upd-channel-desc">' + escapeHtml(BYD.i18n.t('update.channel_braveheart_desc')) + '</div>' +
              '<div id="updReportMount"></div>' +
              '<div class="upd-actions">' +
                '<button class="upd-btn upd-btn-cancel" id="updCatClose">' + escapeHtml(BYD.i18n.t('common.close')) + '</button>' +
              '</div>' +
            '</div>';
        document.body.appendChild(bg);
        $('updCatClose').addEventListener('click', closeModal);
        bg.addEventListener('click', function (e) { if (e.target === bg) closeModal(); });
        var mount = $('updChannelMount');
        if (mount) {
            mount.appendChild(buildChannelSwitcher(channel, function (newCh) {
                closeModal();
                // Re-run the check on the newly-selected channel.
                startCheckFlow();
            }));
        }
        // Report-a-bug links (braveheart only).
        var reportMount = $('updReportMount');
        var report = buildReportBlock(channel);
        if (reportMount && report) reportMount.appendChild(report);
    }

    // ─────────────────────── Channel switcher ───────────────────────

    // Build the segmented channel control. onSwitch(newChannel) is called
    // after the server confirms the change. Rendered at the top of the alpha
    // catalog and the braveheart confirm modal so the user can flip channels
    // from either surface.
    function buildChannelSwitcher(activeChannel, onSwitch) {
        var wrap = document.createElement('div');
        wrap.className = 'upd-channel';
        var channels = [
            { id: 'alpha', label: BYD.i18n.t('update.channel_alpha') },
            { id: 'braveheart', label: BYD.i18n.t('update.channel_braveheart') }
        ];
        channels.forEach(function (c) {
            var b = document.createElement('button');
            b.type = 'button';
            b.className = 'upd-channel-seg' + (c.id === activeChannel ? ' active' : '');
            b.textContent = c.label;
            b.addEventListener('click', function () {
                if (c.id === activeChannel) return;
                // Disable both segments while the switch is in flight.
                var segs = wrap.querySelectorAll('.upd-channel-seg');
                for (var i = 0; i < segs.length; i++) segs[i].disabled = true;
                fetch('/api/update/channel?value=' + encodeURIComponent(c.id), { method: 'POST' })
                    .then(function (r) { return r.json(); })
                    .then(function (res) {
                        if (res && res.channel === c.id) {
                            // Braveheart gets an instability heads-up instead of
                            // the bland "switched" confirmation.
                            if (c.id === 'braveheart') {
                                toast(BYD.i18n.t('update.switched_to_braveheart_warn'), 'info');
                            } else {
                                toast(BYD.i18n.t('update.switched_to_channel', {channel: c.label}), 'success');
                            }
                            onSwitch(c.id);
                        } else {
                            for (var i = 0; i < segs.length; i++) segs[i].disabled = false;
                            toast(BYD.i18n.t('update.switch_channel_failed', {error: (res && res.error) || BYD.i18n.t('common.unknown')}), 'error');
                        }
                    })
                    .catch(function (e) {
                        for (var i = 0; i < segs.length; i++) segs[i].disabled = false;
                        toast(BYD.i18n.t('update.switch_channel_failed', {error: (e && e.message) ? e.message : BYD.i18n.t('errors.network')}), 'error');
                    });
            });
            wrap.appendChild(b);
        });
        return wrap;
    }

    // Report-a-bug block for the Braveheart (beta) channel: the "send logs →
    // share the code" instruction + the community links. Returns null for
    // non-braveheart channels (no clutter on the stable channel).
    function buildReportBlock(channel) {
        if (channel !== 'braveheart') return null;
        var wrap = document.createElement('div');
        wrap.className = 'upd-report';
        var how = document.createElement('div');
        how.className = 'upd-report-how';
        how.textContent = BYD.i18n.t('update.report_how');
        wrap.appendChild(how);

        var links = document.createElement('div');
        links.className = 'upd-report-links';
        var defs = [
            { key: 'report_github', url: 'report_github_url', fb: 'https://github.com/komes2018/Overdrive-release-cn/issues' }
        ];
        defs.forEach(function (d) {
            var url = BYD.i18n.t('update.' + d.url);
            if (!url || url === ('update.' + d.url)) url = d.fb; // fall back if key missing
            if (!url) return;
            var a = document.createElement('a');
            a.className = 'upd-report-link';
            a.href = url;
            a.target = '_blank';
            a.rel = 'noopener noreferrer';
            a.textContent = BYD.i18n.t('update.' + d.key);
            links.appendChild(a);
        });
        wrap.appendChild(links);
        return wrap;
    }

    // ─────────────────────── Alpha version catalog ───────────────────────

    function startCatalogFlow() {
        injectStyles();
        var bg = document.createElement('div');
        bg.className = 'upd-modal-bg';
        bg.id = 'updModalBg';
        bg.innerHTML =
            '<div class="upd-modal" role="dialog" aria-labelledby="updCatTitle">' +
              '<h2 id="updCatTitle">' + escapeHtml(BYD.i18n.t('update.catalog_title')) + '</h2>' +
              '<div id="updChannelMount"></div>' +
              '<div class="upd-channel-desc">' + escapeHtml(BYD.i18n.t('update.channel_alpha_desc')) + '</div>' +
              '<div class="upd-catalog" id="updCatalog">' +
                '<div class="upd-catalog-empty">' + escapeHtml(BYD.i18n.t('update.checking')) + '</div>' +
              '</div>' +
              '<div class="upd-actions">' +
                '<button class="upd-btn upd-btn-cancel" id="updCatClose">' + escapeHtml(BYD.i18n.t('common.close') || 'Close') + '</button>' +
              '</div>' +
            '</div>';
        document.body.appendChild(bg);
        $('updCatClose').addEventListener('click', closeModal);
        bg.addEventListener('click', function (e) { if (e.target === bg) closeModal(); });

        var mount = $('updChannelMount');
        if (mount) {
            mount.appendChild(buildChannelSwitcher('alpha', function (newCh) {
                // Switched to braveheart from the catalog — close and run the
                // braveheart check so the user immediately sees its flow.
                closeModal();
                if (newCh === 'braveheart') startCheckFlow();
            }));
        }
        loadCatalog();
    }

    function loadCatalog() {
        fetch('/api/update/versions').then(function (r) {
            return r.text().then(function (t) { return t; });
        }).then(function (text) {
            var data = null;
            try { data = text ? JSON.parse(text) : null; } catch (e) {}
            var cat = $('updCatalog');
            if (!cat) return;
            if (!data || data.error) {
                renderCatalogMessage(cat, BYD.i18n.t('update.check_failed', {error: (data && data.error) || BYD.i18n.t('errors.network')}), true);
                return;
            }
            var versions = data.versions || [];
            if (!versions.length) {
                renderCatalogMessage(cat, BYD.i18n.t('update.catalog_empty'), false);
                return;
            }
            renderCatalog(cat, versions, data.currentVersion || '');
        }).catch(function (e) {
            var cat = $('updCatalog');
            if (cat) renderCatalogMessage(cat, BYD.i18n.t('update.check_failed', {error: (e && e.message) ? e.message : BYD.i18n.t('errors.network')}), true);
        });
    }

    function renderCatalogMessage(cat, msg, withRetry) {
        cat.innerHTML = '';
        var empty = document.createElement('div');
        empty.className = 'upd-catalog-empty';
        empty.textContent = msg;
        cat.appendChild(empty);
        if (withRetry) {
            var retry = document.createElement('button');
            retry.type = 'button';
            retry.className = 'upd-btn upd-btn-cancel';
            retry.style.marginTop = '10px';
            retry.textContent = BYD.i18n.t('update.catalog_retry') || BYD.i18n.t('common.retry') || 'Retry';
            retry.addEventListener('click', function () {
                cat.innerHTML = '<div class="upd-catalog-empty">' + escapeHtml(BYD.i18n.t('update.checking')) + '</div>';
                loadCatalog();
            });
            cat.appendChild(retry);
        }
    }

    function renderCatalog(cat, versions, currentVersion) {
        cat.innerHTML = '';
        versions.forEach(function (v) {
            var row = document.createElement('button');
            row.type = 'button';
            row.className = 'upd-ver';

            var top = document.createElement('div');
            top.className = 'upd-ver-top';

            var name = document.createElement('span');
            name.className = 'upd-ver-name';
            name.textContent = v.version || v.tag || '';
            top.appendChild(name);

            // Relation pill: only "current" and "older" get a chip; "newer"
            // and "unknown" stay unmarked to avoid clutter.
            if (v.relation === 'current') {
                top.appendChild(makePill('current', BYD.i18n.t('update.pill_installed')));
            } else if (v.relation === 'older') {
                top.appendChild(makePill('older', BYD.i18n.t('update.pill_older') || BYD.i18n.t('update.install_downgrade')));
            }

            var hasSize = typeof v.apkSizeBytes === 'number' && v.apkSizeBytes > 0;
            if (hasSize || v.publishedAt) {
                var meta = document.createElement('span');
                meta.className = 'upd-ver-meta';
                if (hasSize) {
                    var sizeEl = document.createElement('span');
                    sizeEl.className = 'upd-ver-size';
                    sizeEl.textContent = formatUpdateBytes(v.apkSizeBytes);
                    meta.appendChild(sizeEl);
                }
                if (v.publishedAt) {
                    var date = document.createElement('span');
                    date.className = 'upd-ver-date';
                    if (!hasSize) date.style.marginLeft = '0';
                    date.textContent = formatDate(v.publishedAt);
                    meta.appendChild(date);
                }
                top.appendChild(meta);
            }
            row.appendChild(top);

            if (v.releaseNotes) {
                var notes = document.createElement('div');
                notes.className = 'upd-ver-notes';
                notes.textContent = firstLines(v.releaseNotes, 3);
                row.appendChild(notes);
            }

            row.addEventListener('click', function () {
                // Installing the currently-installed version is a no-op for
                // the user; still allow it (re-install) but make downgrades
                // explicit via the confirm modal's downgrade note.
                var isDowngrade = v.relation === 'older';
                showCatalogConfirm(v, currentVersion, isDowngrade);
            });
            cat.appendChild(row);
        });
    }

    function makePill(cls, text) {
        var pill = document.createElement('span');
        pill.className = 'upd-ver-pill ' + cls;
        pill.textContent = text;
        return pill;
    }

    // A specific archived version was tapped — reuse the confirm modal shape,
    // then install with &version=<tag>. Fetches preview for the tunnel/LAN
    // warnings, same as the braveheart path.
    function showCatalogConfirm(v, currentVersion, isDowngrade) {
        fetch('/api/update/preview').then(function (r) {
            return r.text().then(function (t) { return t; });
        }).then(function (text) {
            var preview = null;
            try { preview = text ? JSON.parse(text) : null; } catch (e) {}
            var res = {
                currentVersion: currentVersion,
                remoteVersion: v.version || v.tag,
                releaseNotes: v.releaseNotes || '',
                apkSizeBytes: v.apkSizeBytes || 0,
                _targetTag: v.tag,
                _isDowngrade: isDowngrade
            };
            showConfirmModal(res, preview || {});
        }).catch(function () {
            showConfirmModal({
                currentVersion: currentVersion,
                remoteVersion: v.version || v.tag,
                releaseNotes: v.releaseNotes || '',
                apkSizeBytes: v.apkSizeBytes || 0,
                _targetTag: v.tag,
                _isDowngrade: isDowngrade
            }, {});
        });
    }

    // ─────────────────────── Install + Progress ───────────────────────

    // targetTag is set for alpha picks (a specific archived version) and
    // omitted for braveheart (rolling head). When present it is appended as
    // &version=<tag> so the server resolves that exact release.
    function startInstall(currentVersion, newVersion, targetTag, apkSizeBytes) {
        var btn = $('updConfirm');
        if (btn) { btn.disabled = true; btn.textContent = BYD.i18n.t('update.starting'); }

        // Remember the pre-install version so we can detect the bump on
        // reconnect even if the install marker is gone by then. For a
        // downgrade the target is "older" than current — store it so the
        // reconnect banner fires on ANY version change, not just an increase.
        try { localStorage.setItem('upd_preInstallVersion', currentVersion || ''); } catch (e) {}
        try { localStorage.setItem('upd_targetVersion', newVersion || ''); } catch (e) {}

        var url = '/api/update/install?confirm=true';
        if (targetTag) url += '&version=' + encodeURIComponent(targetTag);
        fetch(url, { method: 'POST' })
            .then(function (r) { return r.json(); })
            .then(function (res) {
                if (res && res.status === 'scheduled') {
                    swapToProgressCard(currentVersion, newVersion, apkSizeBytes);
                    startProgressPolling();
                } else if (res && (res.error || res.success === false)) {
                    if (btn) { btn.disabled = false; btn.textContent = BYD.i18n.t('update.install_anyway'); }
                    toast(BYD.i18n.t('update.install_rejected', {error: res.error || BYD.i18n.t('common.unknown')}), 'error');
                } else {
                    if (btn) { btn.disabled = false; btn.textContent = BYD.i18n.t('update.install_anyway'); }
                    toast(BYD.i18n.t('update.install_failed_start'), 'error');
                }
            })
            .catch(function (e) {
                if (btn) { btn.disabled = false; btn.textContent = BYD.i18n.t('update.install_anyway'); }
                toast(BYD.i18n.t('update.install_request_failed', {error: (e && e.message) ? e.message : BYD.i18n.t('errors.network')}), 'error');
            });
    }

    function swapToProgressCard(currentVersion, newVersion, apkSizeBytes) {
        var modal = document.querySelector('.upd-modal');
        if (!modal) return;
        _lastDlPercent = -2;
        _lastDlPercentAt = 0;
        _lastDlBytes = -1;
        _holdAt100 = false;
        var hasSize = typeof apkSizeBytes === 'number' && apkSizeBytes > 0;
        var initialSize = hasSize
            ? BYD.i18n.t('update.package_size', {size: formatUpdateBytes(apkSizeBytes)})
            : '';
        modal.innerHTML =
            '<h2>' + escapeHtml(BYD.i18n.t('update.updating')) + '</h2>' +
            '<div class="upd-current">' + escapeHtml(currentVersion || '') + ' → ' + escapeHtml(newVersion || '') + '</div>' +
            '<div class="upd-progress">' +
              '<div class="upd-progress-phase" id="updPhase">' + escapeHtml(BYD.i18n.t('update.starting')) + '</div>' +
              '<div class="upd-progress-bar"><div class="upd-progress-fill indeterminate" id="updFill"></div></div>' +
              '<div class="upd-progress-meta" id="updMeta" style="display:' + (hasSize ? 'flex' : 'none') + '">' +
                '<span class="upd-progress-size" id="updSize">' + escapeHtml(initialSize) + '</span>' +
                '<span class="upd-progress-speed" id="updSpeed"></span>' +
              '</div>' +
              '<div class="upd-progress-msg" id="updMsg"></div>' +
            '</div>' +
            '<div class="upd-disconnect" id="updDisconnect" style="display:none">' +
              '<strong>' + escapeHtml(BYD.i18n.t('update.reconnecting')) + '</strong> ' + escapeHtml(BYD.i18n.t('update.headunit_installing')) +
              '<div id="updReconnectHint" style="margin-top:8px;color:#9aa6b3;"></div>' +
              '<div class="upd-actions" style="margin-top:12px;">' +
                '<button class="upd-btn upd-btn-cancel" id="updManualReloadBtn">' + escapeHtml(BYD.i18n.t('update.refresh_now') || 'Refresh now') + '</button>' +
              '</div>' +
            '</div>' +
            '<div class="upd-actions" id="updErrorActions" style="display:none;margin-top:14px;">' +
              '<button class="upd-btn upd-btn-cancel" id="updErrorClose">' + escapeHtml(BYD.i18n.t('common.close') || 'Close') + '</button>' +
            '</div>';
        var reloadBtn = $('updManualReloadBtn');
        if (reloadBtn) reloadBtn.addEventListener('click', function () { location.reload(); });
        var closeBtn = $('updErrorClose');
        if (closeBtn) closeBtn.addEventListener('click', closeModal);
    }

    function startProgressPolling() {
        if (pollTimer) clearInterval(pollTimer);
        var consecutiveFailures = 0;
        var sawTerminalPhase = false;  // stopping_daemons or installing — daemon dies here
        var sawActivePhase = false;    // downloading/verifying/stopping/installing
        var idleAfterActive = 0;
        var pollInFlight = false;
        var preInstallVersion = '';
        try { preInstallVersion = localStorage.getItem('upd_preInstallVersion') || ''; } catch (e) {}

        function recordPollFailure() {
            consecutiveFailures++;
            // After 2 consecutive failures (~3s), assume the daemon is
            // dying mid-install and switch to reconnect-watch mode IF we
            // already saw stopping_daemons or installing. Otherwise wait
            // for 4 failures (~6s) — covers transient network blips
            // without false-positive "lost" state on a healthy daemon.
            if (consecutiveFailures >= 2 && sawTerminalPhase) {
                clearInterval(pollTimer); pollTimer = null;
                enterReconnectMode(true);  // install was underway → reconnect = success
            } else if (consecutiveFailures >= 4) {
                clearInterval(pollTimer); pollTimer = null;
                enterReconnectMode(sawTerminalPhase);
            }
        }

        function checkCompletedAfterIdle() {
            fetch('/status', { cache: 'no-store' })
                .then(function (sr) { return sr.ok ? sr.json() : null; })
                .then(function (s) {
                    if (!s) return;
                    var newV = s.appVersion || '';
                    if ((newV && preInstallVersion && newV !== preInstallVersion) || sawTerminalPhase) {
                        clearInterval(pollTimer); pollTimer = null;
                        showSuccessAndReload(newV || preInstallVersion);
                    }
                })
                .catch(function () { /* keep polling */ });
        }

        pollTimer = setInterval(function () {
            if (pollInFlight) return;
            pollInFlight = true;
            var timedOut = false;
            var timeoutId = setTimeout(function () {
                timedOut = true;
                pollInFlight = false;
                recordPollFailure();
            }, 8000);

            fetch('/api/update/progress', { cache: 'no-store' })
                .then(function (r) {
                    if (!r.ok) {
                        throw new Error('HTTP ' + r.status);
                    }
                    return r.json();
                })
                .then(function (p) {
                    if (timedOut) return;
                    clearTimeout(timeoutId);
                    pollInFlight = false;
                    if (!p || typeof p.phase !== 'string' || !p.phase) {
                        throw new Error('Invalid progress payload');
                    }
                    consecutiveFailures = 0;
                    // The idle sentinel is returned both for a brief torn-file
                    // read mid-write AND after the new daemon boots and clears
                    // the progress file. If we already saw an active phase
                    // (especially installing/100% download) and receive idle
                    // repeatedly (e.g. phone screen was off during restart),
                    // probe /status so we don't sit stuck on the modal forever.
                    if (p.phase === 'idle') {
                        if (sawActivePhase) {
                            idleAfterActive++;
                            if (idleAfterActive >= 2) {
                                checkCompletedAfterIdle();
                            }
                        }
                        return;
                    }
                    idleAfterActive = 0;
                    if (p.phase !== 'queued') {
                        sawActivePhase = true;
                    }
                    renderProgress(p);
                    if (p.phase === 'stopping_daemons' || p.phase === 'installing') {
                        sawTerminalPhase = true;
                    }
                    if (p.phase === 'error') {
                        clearInterval(pollTimer); pollTimer = null;
                        toast(BYD.i18n.t('update.install_failed', {error: p.error || p.message || BYD.i18n.t('common.unknown')}), 'error');
                    }
                }).catch(function () {
                    if (timedOut) return;
                    clearTimeout(timeoutId);
                    pollInFlight = false;
                    recordPollFailure();
                });
        }, 1500);
    }

    // Stall detection: track when the download percent last changed so we
    // can replace the message with a stall hint after 60s of no progress.
    // Reset when phase changes off downloading (so verify/install don't
    // count their own pauses as stalls).
    var _lastDlPercent = -2;
    var _lastDlPercentAt = 0;
    var _lastDlBytes = -1;
    // Bar latch: once the download hits 100, hold the bar at 100 across
    // the verify → stopping → installing transitions even though the
    // backend reports percent=-1 for those phases. Without the latch, the
    // bar visibly snaps from 100% to indeterminate-shimmer the moment the
    // phase flips, which reads as "the bar broke" right after a successful
    // download. The latch is dropped if we ever come back to a
    // determinate downloading state (retry case).
    var _holdAt100 = false;

    function renderProgress(p) {
        var phaseEl = $('updPhase');
        var msgEl = $('updMsg');
        var fillEl = $('updFill');
        var metaEl = $('updMeta');
        var sizeEl = $('updSize');
        var speedEl = $('updSpeed');
        if (!phaseEl) return;

        var phaseLabels = {
            queued:           BYD.i18n.t('update.phase_queued'),
            downloading:      BYD.i18n.t('update.phase_downloading'),
            verifying:        BYD.i18n.t('update.phase_verifying'),
            stopping_daemons: BYD.i18n.t('update.phase_stopping'),
            installing:       BYD.i18n.t('update.phase_installing'),
            error:            BYD.i18n.t('update.phase_error')
        };
        phaseEl.textContent = phaseLabels[p.phase] || p.phase || '';

        var dlBytes = (typeof p.downloadedBytes === 'number' && p.downloadedBytes >= 0) ? p.downloadedBytes : -1;
        var totalBytes = (typeof p.totalBytes === 'number' && p.totalBytes > 0) ? p.totalBytes : -1;
        var speedBps = (typeof p.speedBytesPerSec === 'number' && p.speedBytesPerSec > 0) ? p.speedBytesPerSec : 0;
        var pct = (typeof p.percent === 'number') ? p.percent : -1;

        var msg = p.message || '';
        if (p.phase === 'error' && p.error) {
            var errDetail = String(p.error);
            if (!msg) {
                msg = errDetail;
            } else if (msg.indexOf(errDetail) === -1) {
                msg = msg + ' — ' + errDetail;
            }
        }
        // Stall hint while downloading. The poll runs every 1.5s so a
        // genuine slow download still ticks; treat either a percent change
        // or an increase in downloadedBytes as active progress so slow
        // connections making byte progress do not trip a false stall hint.
        var isStalled = false;
        if (p.phase === 'downloading') {
            var now = Date.now();
            var pctChanged = (typeof p.percent === 'number' && p.percent !== _lastDlPercent);
            var bytesChanged = (dlBytes >= 0 && dlBytes !== _lastDlBytes);
            if (pctChanged || bytesChanged) {
                if (typeof p.percent === 'number') _lastDlPercent = p.percent;
                if (dlBytes >= 0) _lastDlBytes = dlBytes;
                _lastDlPercentAt = now;
            } else if (_lastDlPercentAt === 0) {
                _lastDlPercentAt = now;
            }
            if (now - _lastDlPercentAt > 60000) {
                isStalled = true;
                msg = BYD.i18n.t('update.download_stalled') ||
                      'Download seems stuck — check the head unit’s connection or retry.';
            }
        } else {
            // Reset the watch so a slow verify/install phase doesn't
            // inherit the download's stall timer.
            _lastDlPercent = -2;
            _lastDlPercentAt = 0;
            _lastDlBytes = -1;
        }

        var sizeText = '';
        var speedText = '';
        if (p.phase === 'downloading') {
            if (totalBytes > 0 && dlBytes > 0) {
                sizeText = formatUpdateBytes(dlBytes) + ' / ' + formatUpdateBytes(totalBytes) +
                    (pct >= 0 ? ' (' + pct + '%)' : '');
            } else if (totalBytes > 0) {
                sizeText = BYD.i18n.t('update.package_size', {size: formatUpdateBytes(totalBytes)}) +
                    (pct >= 0 ? ' (' + pct + '%)' : '');
            } else if (dlBytes > 0) {
                sizeText = BYD.i18n.t('update.downloaded_size', {size: formatUpdateBytes(dlBytes)});
            }
            if (pct < 100 && speedBps > 0 && !isStalled) {
                speedText = formatUpdateSpeed(speedBps);
            }
            if ((sizeText || speedText) && !isStalled) {
                msg = '';
            }
        } else if (p.phase !== 'error' && p.phase !== 'idle') {
            if (totalBytes > 0) {
                sizeText = BYD.i18n.t('update.package_size', {size: formatUpdateBytes(totalBytes)});
            }
        }

        if (metaEl) {
            metaEl.style.display = (sizeText || speedText) ? 'flex' : 'none';
        }
        if (sizeEl) sizeEl.textContent = sizeText;
        if (speedEl) speedEl.textContent = speedText;
        if (msgEl) msgEl.textContent = msg;

        var errActions = $('updErrorActions');
        if (errActions) {
            errActions.style.display = p.phase === 'error' ? 'flex' : 'none';
        }

        // Track whether we should latch at 100% for the post-download phases.
        if (p.phase === 'downloading' && typeof p.percent === 'number' && p.percent >= 100) {
            _holdAt100 = true;
        } else if (p.phase === 'downloading' && typeof p.percent === 'number' && p.percent >= 0 && p.percent < 100) {
            // Came back to determinate downloading (e.g. user clicked Retry).
            _holdAt100 = false;
        }

        if (fillEl) {
            if (p.phase === 'error') {
                fillEl.classList.remove('indeterminate');
                fillEl.style.width = '100%';
                fillEl.style.background = '#ef4444';
            } else if (typeof p.percent === 'number' && p.percent >= 0) {
                fillEl.style.background = '';
                fillEl.classList.remove('indeterminate');
                fillEl.style.width = p.percent + '%';
            } else if (_holdAt100 && p.phase !== 'idle') {
                fillEl.style.background = '';
                fillEl.classList.remove('indeterminate');
                fillEl.style.width = '100%';
            } else {
                fillEl.style.background = '';
                fillEl.classList.add('indeterminate');
            }
        }
    }

    // ─────────────────────── Reconnect ───────────────────────

    // installWasUnderway: true when the progress poll saw stopping_daemons /
    // installing before the daemon died — i.e. the install actually started, so
    // a successful reconnect means SUCCESS even if the version string is
    // unchanged. This matters for the braveheart rolling channel: it replaces
    // the APK on the same tag, and if the re-uploaded asset filename keeps the
    // same version label (or has no parseable version) the VERSION_FILE-derived
    // appVersion does NOT change across a successful in-place update. (appVersion
    // comes from getDisplayVersionFromFile() = VERSION_FILE-first, so it usually
    // DOES advance when the asset filename version bumps — we just can't RELY on
    // it.) Keying success on a version change would falsely report "install may
    // have failed" on every same-label braveheart update, so we don't.
    function enterReconnectMode(installWasUnderway) {
        var disc = $('updDisconnect');
        if (disc) disc.style.display = 'block';
        var metaEl = $('updMeta');
        if (metaEl) metaEl.style.display = 'none';
        var phaseEl = $('updPhase');
        if (phaseEl) phaseEl.textContent = BYD.i18n.t('update.waiting_for_headunit');
        var msgEl = $('updMsg');
        if (msgEl) {
            msgEl.textContent = BYD.i18n.t('update.reconnect_wait_hint') ||
                'Installing and restarting head unit daemons typically takes 1-3 minutes. No manual car reboot needed — this page will reconnect automatically.';
        }
        var fillEl = $('updFill');
        if (fillEl) {
            fillEl.style.background = '';
            fillEl.classList.add('indeterminate');
        }

        var preInstallVersion = '';
        try { preInstallVersion = localStorage.getItem('upd_preInstallVersion') || ''; } catch (e) {}

        var attempts = 0;
        var maxAttempts = 60;  // 60 * 5s = 5 minutes
        var probeInFlight = false;
        var hintEl = $('updReconnectHint');
        if (hintEl) {
            hintEl.textContent = BYD.i18n.t('update.attempt_of', {n: 1, total: maxAttempts, remaining: maxAttempts * 5});
        }

        function probeOnce() {
            if (probeInFlight) return;
            probeInFlight = true;
            attempts++;
            if (hintEl) {
                hintEl.textContent = BYD.i18n.t('update.attempt_of', {n: attempts, total: maxAttempts, remaining: Math.max(0, (maxAttempts - attempts) * 5)});
            }
            fetch('/status', { cache: 'no-store' })
                .then(function (r) { return r.ok ? r.json() : null; })
                .then(function (s) {
                    probeInFlight = false;
                    if (!s) return;
                    var newV = s.appVersion || '';
                    // The daemon is back online.
                    if (installWasUnderway) {
                        clearInterval(reconnectTimer); reconnectTimer = null;
                        fetch('/api/update/progress', { cache: 'no-store' })
                            .then(function (pr) { return pr.ok ? pr.json() : null; })
                            .then(function (p) {
                                if (p && p.phase === 'error') {
                                    renderProgress(p);
                                    toast(BYD.i18n.t('update.install_failed', {error: p.error || p.message || BYD.i18n.t('common.unknown')}), 'error');
                                    return;
                                }
                                showSuccessAndReload(newV || preInstallVersion);
                            })
                            .catch(function () {
                                // Progress unreadable on the race (relaunched
                                // activity may have already cleared it). The
                                // version-unchanged hint below can't run from here,
                                // so keep the existing optimistic behaviour.
                                showSuccessAndReload(newV || preInstallVersion);
                            });
                        return;
                    }
                    // Install never reached a terminal phase. A version change
                    // still proves something landed; otherwise it's a rejected /
                    // no-op install — stop the spinner with the unchanged note.
                    if (newV && (newV !== preInstallVersion || preInstallVersion === '')) {
                        clearInterval(reconnectTimer); reconnectTimer = null;
                        showSuccessAndReload(newV);
                    } else if (newV && preInstallVersion && newV === preInstallVersion && attempts > 6) {
                        clearInterval(reconnectTimer); reconnectTimer = null;
                        var phEl = $('updPhase');
                        if (phEl) phEl.textContent = BYD.i18n.t('update.version_unchanged');
                    }
                })
                .catch(function () { probeInFlight = false; /* still down */ });

            if (attempts >= maxAttempts) {
                clearInterval(reconnectTimer); reconnectTimer = null;
                var phEl = $('updPhase');
                if (phEl) phEl.textContent = BYD.i18n.t('update.cannot_reach_headunit');
            }
        }

        if (reconnectTimer) clearInterval(reconnectTimer);
        // Probe once right away (in case daemon already restarted during gateway timeout)
        probeOnce();
        reconnectTimer = setInterval(probeOnce, 5000);
    }

    function showSuccessAndReload(newVersion) {
        var modal = document.querySelector('.upd-modal');
        if (modal) {
            modal.innerHTML =
                '<h2>' + escapeHtml(BYD.i18n.t('update.updated_to', {version: newVersion})) + '</h2>' +
                '<div class="upd-current">' + escapeHtml(BYD.i18n.t('update.reloading')) + '</div>' +
                '<div class="upd-actions" style="margin-top:14px;">' +
                  '<button class="upd-btn upd-btn-confirm" id="updSuccessReloadBtn">' + escapeHtml(BYD.i18n.t('update.refresh_now') || 'Refresh now') + '</button>' +
                '</div>';
            var btn = $('updSuccessReloadBtn');
            if (btn) btn.addEventListener('click', function () { window.location.reload(); });
        }
        try {
            localStorage.setItem('upd_lastSeenVersion', newVersion);
            localStorage.setItem('upd_availableBadge', '');
            localStorage.removeItem('upd_preInstallVersion');
            localStorage.removeItem('upd_targetVersion');
        } catch (e) {}
        setBadge(false);
        setTimeout(function () { window.location.reload(); }, 1500);
    }

    // ─────────────────────── Version-drift banner ───────────────────────

    /**
     * Watch /status appVersion. If it changes from a previously-seen value
     * (and we weren't actively running an install), show a one-shot toast.
     * This catches sideloads / Play Store updates / out-of-band installs.
     */
    function startVersionDriftWatch() {
        if (!window.BYD || !BYD.core) return;
        var origRefresh = BYD.core.refreshStatus.bind(BYD.core);
        BYD.core.refreshStatus = async function () {
            var status = await origRefresh();
            try {
                if (status && status.appVersion) {
                    var lastSeen = localStorage.getItem('upd_lastSeenVersion') || '';
                    if (lastSeen && lastSeen !== status.appVersion) {
                        toast(BYD.i18n.t('update.updated_to', {version: status.appVersion}), 'success');
                        setBadge(false);
                    }
                    localStorage.setItem('upd_lastSeenVersion', status.appVersion);
                }
                // Passive update notification — piggybacks on the status poll
                // so we don't add another timer. ACC state from /status gates
                // the auto-modal (never interrupt while driving).
                maybePassiveCheck(status);
            } catch (e) {}
            return status;
        };
    }

    // ─────────────────────── Passive notify ───────────────────────
    //
    // Channel decides the posture (the channel toggle IS the opt-in):
    //   braveheart → throttled notify-only check: light the red "NEW" badge,
    //                fire a one-shot toast per new build, and auto-open the
    //                install modal when next foregrounded AND parked (ACC off).
    //   alpha      → pull-only: light the red "NEW" badge silently when a
    //                newer alpha version exists. No toast, no modal.
    // NOTE: a passive check NEVER installs — it stops at "available" and the
    // user still taps to install, so the disabled-auto-update footgun (which
    // auto-installed) does not recur.

    var CHECK_THROTTLE_MS = 6 * 60 * 60 * 1000; // 6h

    function maybePassiveCheck(status) {
        var now = Date.now();
        var last = 0;
        try { last = parseInt(localStorage.getItem('upd_lastAutoCheck') || '0', 10) || 0; } catch (e) {}
        // A persisted timestamp can be in the future after a clock correction.
        var age = now - last;
        if (last > 0 && age >= 0 && age < CHECK_THROTTLE_MS) return;
        try { localStorage.setItem('upd_lastAutoCheck', String(now)); } catch (e) {}

        var accOff = !(status && status.acc);
        fetch('/api/update/check').then(function (r) { return r.text(); }).then(function (text) {
            var res = null;
            try { res = text ? JSON.parse(text) : null; } catch (e) {}
            if (!res || res.error) return;
            if (res.channel === 'braveheart') {
                if (res.available) {
                    setBadge(true);
                    notifyBraveheartAvailable(res, accOff);
                } else {
                    setBadge(false);
                }
            } else {
                // Alpha — silent red "NEW" badge when a newer version exists.
                checkAlphaNewer();
            }
        }).catch(function () { /* offline — try again next throttle window */ });
    }

    function notifyBraveheartAvailable(res, accOff) {
        var target = res.remoteVersion || '';
        var lastNotified = '', lastModal = '';
        try { lastNotified = localStorage.getItem('upd_lastNotifiedVersion') || ''; } catch (e) {}
        try { lastModal = localStorage.getItem('upd_lastModalVersion') || ''; } catch (e) {}

        // Toast: one-shot per build, fired whether parked or driving.
        if (lastNotified !== target) {
            try { localStorage.setItem('upd_lastNotifiedVersion', target); } catch (e) {}
            toast(BYD.i18n.t('update.notify_available', {version: target}), 'info');
        }

        // Auto-open the install modal the FIRST time we're parked for this
        // build — tracked by a SEPARATE key so a first check that happens
        // while driving (modal correctly skipped) doesn't permanently suppress
        // the modal on the next parked check. While driving (ACC on) the badge
        // is the only surface.
        if (accOff && lastModal !== target && !$('updModalBg')) {
            try { localStorage.setItem('upd_lastModalVersion', target); } catch (e) {}
            fetch('/api/update/preview').then(function (r) { return r.text(); }).then(function (t) {
                var preview = null;
                try { preview = t ? JSON.parse(t) : null; } catch (e) {}
                if (!$('updModalBg')) showConfirmModal(res, preview || {});
            }).catch(function () {
                if (!$('updModalBg')) showConfirmModal(res, {});
            });
        }
    }

    function checkAlphaNewer() {
        fetch('/api/update/versions').then(function (r) { return r.text(); }).then(function (text) {
            var data = null;
            try { data = text ? JSON.parse(text) : null; } catch (e) {}
            if (!data || !data.versions) { setBadge(false); return; }
            var hasNewer = false;
            for (var i = 0; i < data.versions.length; i++) {
                if (data.versions[i].relation === 'newer') { hasNewer = true; break; }
            }
            setBadge(hasNewer);
        }).catch(function () {});
    }

    function findGroupHeader(link) {
        var el = link ? link.previousElementSibling : null;
        while (el) {
            if (el.classList && el.classList.contains('nav-group-header')) return el;
            if (el.classList && el.classList.contains('nav-divider')) return null;
            el = el.previousElementSibling;
        }
        return null;
    }

    // Unified red "新版本" pill across alpha & braveheart + compact dot + collapsed group badge.
    function setBadge(show) {
        var visible = !!show;
        try {
            if (typeof localStorage !== 'undefined') {
                localStorage.setItem('upd_availableBadge', visible ? '1' : '');
            }
        } catch (e) {}

        var link = $('navUpdateLink');
        if (!link) return;
        var labelText = (window.BYD && BYD.i18n && BYD.i18n.t('update.badge_new')) || '新版本';

        link.classList.toggle('has-update', visible);
        var prev = link.querySelectorAll('.upd-badge, .upd-dot, .upd-compact-dot');
        for (var i = 0; i < prev.length; i++) {
            if (prev[i].parentNode) prev[i].parentNode.removeChild(prev[i]);
        }
        if (visible) {
            var b = document.createElement('span');
            b.className = 'upd-badge';
            b.setAttribute('data-i18n', 'update.badge_new');
            b.textContent = labelText;
            link.appendChild(b);

            var dot = document.createElement('i');
            dot.className = 'upd-compact-dot';
            dot.setAttribute('aria-hidden', 'true');
            link.appendChild(dot);
        }

        var groupHeader = findGroupHeader(link);
        if (groupHeader) {
            groupHeader.classList.toggle('has-update-group', visible);
            var prevGrp = groupHeader.querySelectorAll('.upd-group-badge');
            for (var j = 0; j < prevGrp.length; j++) {
                if (prevGrp[j].parentNode) prevGrp[j].parentNode.removeChild(prevGrp[j]);
            }
            if (visible) {
                var gb = document.createElement('span');
                gb.className = 'upd-group-badge';
                gb.setAttribute('data-i18n', 'update.badge_new');
                gb.textContent = labelText;
                var chev = groupHeader.querySelector('.nav-group-chevron');
                if (chev) groupHeader.insertBefore(gb, chev);
                else groupHeader.appendChild(gb);
            }
        }
    }

    // ─────────────────────── Utility ───────────────────────

    function escapeHtml(s) {
        if (s == null) return '';
        return String(s)
            .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
    }

    function formatUpdateBytes(bytes) {
        if (typeof bytes !== 'number' || !isFinite(bytes) || bytes < 0) return '';
        if (bytes < 1024) return Math.floor(bytes) + ' B';
        if (bytes < 1024 * 1024) {
            if (bytes < 10 * 1024) return (bytes / 1024).toFixed(1) + ' KB';
            return (bytes / 1024).toFixed(0) + ' KB';
        }
        if (bytes < 1024 * 1024 * 1024) {
            return (bytes / (1024 * 1024)).toFixed(1) + ' MB';
        }
        return (bytes / (1024 * 1024 * 1024)).toFixed(2) + ' GB';
    }

    function formatUpdateSpeed(bytesPerSec) {
        if (typeof bytesPerSec !== 'number' || !isFinite(bytesPerSec) || bytesPerSec <= 0) return '';
        return formatUpdateBytes(bytesPerSec) + '/s';
    }

    // "2026-05-29T10:00:00Z" → a short locale date; falls back to the raw
    // date portion if Date parsing isn't reliable on this WebView.
    function formatDate(iso) {
        if (!iso) return '';
        if (window.BYD && BYD.formatDate) {
            return BYD.formatDate(iso);
        }
        try {
            var d = new Date(iso);
            if (!isNaN(d.getTime())) {
                var curLang = (window.BYD && BYD.i18n && BYD.i18n.getLang) ? BYD.i18n.getLang() : '';
                return d.toLocaleDateString(curLang || undefined, { year: 'numeric', month: 'short', day: 'numeric' });
            }
        } catch (e) {}
        return String(iso).split('T')[0];
    }

    // First N non-empty lines of release notes, joined — keeps the catalog
    // row compact without rendering full markdown.
    function firstLines(text, n) {
        if (!text) return '';
        var lines = String(text).split('\n');
        var out = [];
        for (var i = 0; i < lines.length && out.length < n; i++) {
            var t = lines[i].trim().replace(/^#+\s*/, '').replace(/^[-*]\s*/, '• ');
            if (t) out.push(t);
        }
        return out.join('\n');
    }

    // ─────────────────────── Bootstrap ───────────────────────

    function init() {
        injectStyles();
        injectSidebarEntry();
        startVersionDriftWatch();
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', init);
    } else {
        // DOM already parsed (script loaded after page) — defer one tick so
        // BYD.core has initialized.
        setTimeout(init, 0);
    }
})();
