/**
 * Diagnostics — per-daemon log send (braveheart only).
 *
 * On the About page, queries /api/logs/available. When upload and/or download
 * is available, reveals the #diagSection and renders one row per daemon. Send
 * POSTs /api/logs/upload?daemon=<key>, which uploads the (redacted) log to the
 * Worker and returns a short code shown for the user to share. Each row also
 * offers GET /api/logs/download?daemon=<key> to save the same redacted bundle.
 *
 * ES5-only (Chrome 58 head unit): var + string concat + fetch(). POST uses
 * fetch (the WebView eats XHR write bodies). No flex `gap`.
 */
(function () {
    'use strict';

    function $(id) { return document.getElementById(id); }
    function t(key, fb) {
        if (window.BYD && BYD.i18n && BYD.i18n.t) {
            var v = BYD.i18n.t(key);
            if (v && v !== key) return v;
        }
        return fb;
    }
    function toast(msg, type) {
        if (window.BYD && BYD.utils && BYD.utils.toast) BYD.utils.toast(msg, type || 'info');
        else if (window.BYD && BYD.toast) BYD.toast(msg, type || 'info');
    }

    var STYLE_INJECTED = false;
    function injectStyles() {
        if (STYLE_INJECTED) return;
        STYLE_INJECTED = true;
        var css =
            '.diag-row{display:flex;align-items:center;padding:12px 14px;border-bottom:1px solid var(--border-subtle);color:var(--text-primary);}' +
            '.diag-row:last-child{border-bottom:0;}' +
            '.diag-row:hover{background:var(--bg-hover);}' +
            '.diag-row .diag-name{flex:1;font-size:15px;}' +
            '.diag-row .diag-actions{flex-shrink:0;display:flex;align-items:center;margin-left:12px;}' +
            '.diag-toolbar{display:flex;justify-content:flex-end;margin:0 0 8px;}' +
            '.diag-toolbar:empty{display:none;}' +
            '.diag-btn{display:inline-block;padding:7px 12px;border-radius:8px;border:1px solid var(--border-subtle);background:var(--bg-surface);color:var(--text-primary);font-size:13px;font-weight:600;font-family:inherit;cursor:pointer;white-space:nowrap;}' +
            '.diag-btn + .diag-btn{margin-left:8px;}' +
            '.diag-btn.diag-btn-primary{background:var(--brand-primary,#3b82f6);border-color:var(--brand-primary,#3b82f6);color:#fff;}' +
            '.diag-btn.busy{opacity:0.6;pointer-events:none;}' +
            '.diag-row.busy{opacity:0.6;pointer-events:none;}' +
            '.diag-code{font-family:ui-monospace,monospace;font-size:18px;font-weight:700;letter-spacing:1px;color:var(--brand-primary);}';
        var s = document.createElement('style');
        s.textContent = css;
        document.head.appendChild(s);
    }

    function prettyName(key) {
        // Map the stable daemon key to a localized readable label; fall back to Chinese/key.
        var names = {
            camera: t('logs.daemon_camera', '摄像头守护进程'),
            accsentry: t('logs.daemon_accsentry', 'ACC 哨兵守护进程'),
            sentry: t('logs.daemon_sentry', '驻车哨兵守护进程'),
            telegram: t('logs.daemon_telegram', 'Telegram 机器人'),
            cloudflared: t('logs.daemon_cloudflared', 'Cloudflared 隧道'),
            zrok: t('logs.daemon_zrok', 'Zrok 隧道'),
            tailscale: t('logs.daemon_tailscale', 'Tailscale'),
            wireguard: t('logs.daemon_wireguard', 'WireGuard'),
            singbox: t('logs.daemon_singbox', 'Sing-box 代理'),
            bydevent: t('logs.daemon_bydevent', 'BYD 事件守护进程')
        };
        return names[key] || key;
    }

    function normalizeUploadError(status, errText) {
        var raw = String(errText || '');
        if (status === 429 || raw.indexOf('Upload rate limit reached') >= 0) {
            return t('logs.rate_limited', '日志上传过于频繁，请稍后再试');
        }
        if (status === 413 || raw.indexOf('Log payload exceeds') >= 0) {
            return t('logs.payload_too_large', '日志体积超过 2 MiB 上限');
        }
        return raw || ('HTTP ' + (status || 'error'));
    }

    function filenameFromDisposition(header, fallback) {
        if (!header) return fallback;
        var m = /filename\*?=(?:UTF-8''|")?([^";]+)/i.exec(header);
        if (!m || !m[1]) return fallback;
        try { return decodeURIComponent(m[1].replace(/"/g, '')); } catch (e) { return m[1]; }
    }

    function downloadDaemon(btn, key) {
        if (btn.className.indexOf('busy') >= 0) return;
        var oldLabel = btn.textContent;
        btn.className = 'diag-btn busy';
        btn.textContent = t('logs.downloading', '下载中…');
        var url = '/api/logs/download?daemon=' + encodeURIComponent(key);
        fetch(url, { method: 'GET', credentials: 'same-origin' })
            .then(function (r) {
                return r.text().then(function (txt) {
                    if (!r.ok) {
                        var res = null;
                        try { res = txt ? JSON.parse(txt) : null; } catch (e) {}
                        throw new Error((res && res.error) || ('HTTP ' + r.status));
                    }
                    var disp = r.headers && r.headers.get ? r.headers.get('Content-Disposition') : null;
                    var name = filenameFromDisposition(disp, 'overdrive-' + key + '-log.txt');
                    var blob = new Blob([txt], { type: 'text/plain;charset=utf-8' });
                    var objUrl = URL.createObjectURL(blob);
                    var a = document.createElement('a');
                    a.href = objUrl;
                    a.download = name;
                    a.style.display = 'none';
                    document.body.appendChild(a);
                    a.click();
                    document.body.removeChild(a);
                    URL.revokeObjectURL(objUrl);
                });
            })
            .then(function () {
                btn.className = 'diag-btn';
                btn.textContent = oldLabel;
                toast(t('logs.download_started', '开始下载'), 'success');
            })
            .catch(function (e) {
                btn.className = 'diag-btn';
                btn.textContent = oldLabel;
                toast(t('logs.download_failed', '下载失败') + ': ' + ((e && e.message) || t('errors.network', '网络错误')), 'error');
            });
    }

    function downloadAll(btn) {
        if (btn.className.indexOf('busy') >= 0) return;
        var oldLabel = btn.textContent;
        btn.className = 'diag-btn busy';
        btn.textContent = t('logs.downloading', '下载中…');
        fetch('/api/logs/download-all', { method: 'GET', credentials: 'same-origin' })
            .then(function (r) {
                var contentType = r.headers && r.headers.get ? (r.headers.get('Content-Type') || '') : '';
                if (!r.ok || contentType.indexOf('application/json') >= 0) {
                    return r.text().then(function (txt) {
                        var res = null;
                        try { res = txt ? JSON.parse(txt) : null; } catch (e) {}
                        throw new Error((res && res.error) || ('HTTP ' + r.status));
                    });
                }
                var disp = r.headers && r.headers.get ? r.headers.get('Content-Disposition') : null;
                var name = filenameFromDisposition(disp, 'overdrive-logs.zip');
                return r.blob().then(function (blob) {
                    var objUrl = URL.createObjectURL(blob);
                    var a = document.createElement('a');
                    a.href = objUrl;
                    a.download = name;
                    a.style.display = 'none';
                    document.body.appendChild(a);
                    a.click();
                    document.body.removeChild(a);
                    setTimeout(function () { URL.revokeObjectURL(objUrl); }, 1000);
                });
            })
            .then(function () {
                btn.className = 'diag-btn';
                btn.textContent = oldLabel;
                toast(t('logs.download_started', '开始下载'), 'success');
            })
            .catch(function (e) {
                btn.className = 'diag-btn';
                btn.textContent = oldLabel;
                toast(t('logs.download_failed', '下载失败') + ': ' + ((e && e.message) || t('errors.network', '网络错误')), 'error');
            });
    }

    function uploadBundle(btn) {
        if (btn.className.indexOf('busy') >= 0) return;
        var oldLabel = btn.textContent;
        btn.className = 'diag-btn diag-btn-primary busy';
        btn.textContent = t('logs.uploading', '上传中…');

        fetch('/api/logs/upload-bundle', { method: 'POST', credentials: 'same-origin' })
            .then(function (r) { return r.text().then(function (txt) { return { ok: r.ok, status: r.status, body: txt }; }); })
            .then(function (resp) {
                btn.className = 'diag-btn diag-btn-primary';
                btn.textContent = t('logs.upload_all', oldLabel);
                var res = null;
                try { res = resp.body ? JSON.parse(resp.body) : null; } catch (e) {}
                if (!res || res.error || !res.code) {
                    toast(t('logs.upload_failed', '上传失败') + ': ' + normalizeUploadError(resp.status, res && res.error), 'error');
                    return;
                }
                showCode(t('logs.upload_all', '全部诊断日志'), res.code);
            })
            .catch(function (e) {
                btn.className = 'diag-btn diag-btn-primary';
                btn.textContent = oldLabel;
                toast(t('logs.upload_failed', '上传失败') + ': ' + ((e && e.message) || t('errors.network', '网络错误')), 'error');
            });
    }

    function uploadDaemon(btn, rowEl, key) {
        if (rowEl.className.indexOf('busy') >= 0) return;
        rowEl.className = 'diag-row busy';
        var oldLabel = btn.textContent;
        btn.className = 'diag-btn busy';
        btn.textContent = t('logs.uploading', '上传中…');

        fetch('/api/logs/upload?daemon=' + encodeURIComponent(key), { method: 'POST' })
            .then(function (r) { return r.text().then(function (txt) { return { ok: r.ok, status: r.status, body: txt }; }); })
            .then(function (resp) {
                rowEl.className = 'diag-row';
                btn.className = 'diag-btn';
                var res = null;
                try { res = resp.body ? JSON.parse(resp.body) : null; } catch (e) {}
                if (!res || res.error || !res.code) {
                    btn.textContent = t('logs.send', oldLabel);
                    toast(t('logs.upload_failed', '上传失败') + ': ' + normalizeUploadError(resp.status, res && res.error), 'error');
                    return;
                }
                btn.textContent = '✓';
                showCode(prettyName(key), res.code);
            })
            .catch(function (e) {
                rowEl.className = 'diag-row';
                btn.className = 'diag-btn';
                btn.textContent = oldLabel;
                toast(t('logs.upload_failed', '上传失败') + ': ' + ((e && e.message) || t('errors.network', '网络错误')), 'error');
            });
    }

    function showCode(name, code) {
        // Reuse the update modal styling shell if present; otherwise a minimal
        // inline modal. Keep it ES5 + no external deps.
        var bg = document.createElement('div');
        bg.style.cssText = 'position:fixed;inset:0;background:rgba(0,0,0,0.72);z-index:9000;display:flex;align-items:center;justify-content:center;padding:16px;';
        var card = document.createElement('div');
        card.style.cssText = 'background:#0e1218;color:#e8eef5;padding:24px;max-width:420px;width:100%;border-radius:14px;border:1px solid #232a35;text-align:center;';
        var h = document.createElement('h2');
        h.style.cssText = 'margin:0 0 10px;font-size:17px;color:#fff;';
        h.textContent = t('logs.uploaded_title', '日志已上传');
        var p = document.createElement('p');
        p.style.cssText = 'font-size:13px;color:#9aa6b3;margin:0 0 16px;line-height:1.5;';
        p.textContent = t('logs.uploaded_body', '请将此 8 位提取码发给维护者，并简述遇到的问题现象：');
        var codeEl = document.createElement('div');
        codeEl.className = 'diag-code';
        codeEl.style.cssText = 'margin:0 0 14px;';
        codeEl.textContent = code;

        // Where to report — the community links the user shares the code on.
        var whereEl = document.createElement('div');
        whereEl.style.cssText = 'font-size:12px;color:#9aa6b3;margin:0 0 8px;line-height:1.5;';
        whereEl.textContent = t('logs.uploaded_where', '可通过小红书私信或 GitHub Issues 反馈：');
        var privacyEl = document.createElement('div');
        privacyEl.style.cssText = 'font-size:11px;color:#7e8b99;margin:0 0 12px;line-height:1.4;';
        privacyEl.textContent = t('logs.uploaded_privacy', '敏感信息已脱敏 · 7 天后自动过期销毁');
        var linkRow = document.createElement('div');
        linkRow.style.cssText = 'margin:0 0 18px;';
        var rdefs = [
            { label: t('update.report_github', 'GitHub Issues'), url: t('update.report_github_url', 'https://github.com/komes2018/Overdrive-release-cn/issues') }
        ];
        for (var ri = 0; ri < rdefs.length; ri++) {
            var ra = document.createElement('a');
            ra.href = rdefs[ri].url;
            ra.target = '_blank';
            ra.rel = 'noopener noreferrer';
            ra.textContent = rdefs[ri].label;
            ra.style.cssText = 'display:inline-block;font-size:12px;font-weight:600;color:#3b82f6;text-decoration:none;padding:6px 12px;border:1px solid #2a3340;border-radius:8px;' + (ri > 0 ? 'margin-left:8px;' : '');
            linkRow.appendChild(ra);
        }

        var btnRow = document.createElement('div');
        btnRow.style.cssText = 'display:flex;justify-content:center;';
        var copyBtn = document.createElement('button');
        copyBtn.style.cssText = 'padding:10px 18px;border-radius:8px;border:0;background:#3b82f6;color:#fff;font-weight:600;font-size:13px;cursor:pointer;margin-right:8px;font-family:inherit;';
        copyBtn.textContent = t('logs.copy_code', '复制提取码');
        copyBtn.onclick = function () {
            try {
                if (navigator.clipboard && navigator.clipboard.writeText) {
                    navigator.clipboard.writeText(code);
                    toast(t('common.copied', '已复制'), 'success');
                }
            } catch (e) {}
        };
        var closeBtn = document.createElement('button');
        closeBtn.style.cssText = 'padding:10px 18px;border-radius:8px;border:0;background:transparent;color:#cdd6e0;font-weight:600;font-size:13px;cursor:pointer;font-family:inherit;';
        closeBtn.textContent = t('common.close', '关闭');
        closeBtn.onclick = function () { document.body.removeChild(bg); };
        btnRow.appendChild(copyBtn);
        btnRow.appendChild(closeBtn);
        card.appendChild(h); card.appendChild(p); card.appendChild(codeEl);
        card.appendChild(privacyEl); card.appendChild(whereEl); card.appendChild(linkRow); card.appendChild(btnRow);
        bg.appendChild(card);
        bg.addEventListener('click', function (e) { if (e.target === bg) document.body.removeChild(bg); });
        document.body.appendChild(bg);
    }

    function render(daemons, uploadAvailable, downloadAvailable) {
        var list = $('diagDaemonList');
        var section = $('diagSection');
        if (!list || !section) return;
        list.innerHTML = '';
        var toolbar = $('diagToolbar');
        if (toolbar) {
            toolbar.innerHTML = '';
            if (uploadAvailable) {
                var uploadAllBtn = document.createElement('button');
                uploadAllBtn.type = 'button';
                uploadAllBtn.className = 'diag-btn diag-btn-primary';
                uploadAllBtn.setAttribute('data-i18n', 'logs.upload_all');
                uploadAllBtn.textContent = t('logs.upload_all', '一键上传全部日志');
                uploadAllBtn.addEventListener('click', function (e) {
                    e.stopPropagation();
                    uploadBundle(uploadAllBtn);
                });
                toolbar.appendChild(uploadAllBtn);
            }
            if (downloadAvailable) {
                var allBtn = document.createElement('button');
                allBtn.type = 'button';
                allBtn.className = 'diag-btn';
                allBtn.setAttribute('data-i18n', 'logs.download_all');
                allBtn.textContent = t('logs.download_all', '全部下载');
                allBtn.addEventListener('click', function (e) {
                    e.stopPropagation();
                    downloadAll(allBtn);
                });
                toolbar.appendChild(allBtn);
            }
        }
        for (var i = 0; i < daemons.length; i++) {
            (function (key) {
                var row = document.createElement('div');
                row.className = 'diag-row';
                var name = document.createElement('span');
                name.className = 'diag-name';
                name.setAttribute('data-i18n', 'logs.daemon_' + key);
                name.textContent = prettyName(key);

                var actions = document.createElement('div');
                actions.className = 'diag-actions';

                if (uploadAvailable) {
                    var sendBtn = document.createElement('button');
                    sendBtn.type = 'button';
                    sendBtn.className = 'diag-btn';
                    sendBtn.setAttribute('data-i18n', 'logs.send');
                    sendBtn.textContent = t('logs.send', '发送');
                    sendBtn.addEventListener('click', function (e) {
                        e.stopPropagation();
                        uploadDaemon(sendBtn, row, key);
                    });
                    actions.appendChild(sendBtn);
                }

                if (downloadAvailable) {
                    var dlBtn = document.createElement('button');
                    dlBtn.type = 'button';
                    dlBtn.className = 'diag-btn';
                    dlBtn.setAttribute('data-i18n', 'logs.download');
                    dlBtn.textContent = t('logs.download', '下载');
                    dlBtn.addEventListener('click', function (e) {
                        e.stopPropagation();
                        downloadDaemon(dlBtn, key);
                    });
                    actions.appendChild(dlBtn);
                }

                row.appendChild(name);
                row.appendChild(actions);
                list.appendChild(row);
            })(daemons[i]);
        }
        section.style.display = '';
    }

    var lastRenderState = null;

    function loadAvailableLogs() {
        fetch('/api/logs/available').then(function (r) { return r.json(); }).then(function (res) {
            if (!res || !res.daemons || !res.daemons.length) return;
            var uploadAvailable = !!res.available;
            // The car app's WebView has no download handler (its Daemons screen saves logs itself).
            var inCarApp = typeof window.AndroidBridge !== 'undefined'
                || document.documentElement.getAttribute('data-android-embed') === '1';
            var downloadAvailable = res.downloadAvailable === true && !inCarApp;
            if (!uploadAvailable && !downloadAvailable) return;
            injectStyles();
            lastRenderState = { daemons: res.daemons, upload: uploadAvailable, download: downloadAvailable };
            render(res.daemons, uploadAvailable, downloadAvailable);
        }).catch(function () { /* endpoint missing on old daemon — stay hidden */ });
    }

    function init() {
        if (window.BYD && BYD.i18n && typeof BYD.i18n.onChange === 'function') {
            BYD.i18n.onChange(function () {
                if (lastRenderState) {
                    render(lastRenderState.daemons, lastRenderState.upload, lastRenderState.download);
                }
            });
        }
        var ready = (window.BYD && BYD.i18n && typeof BYD.i18n.init === 'function')
            ? BYD.i18n.init() : Promise.resolve();
        Promise.resolve(ready).then(loadAvailableLogs, loadAvailableLogs);
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', init);
    } else {
        setTimeout(init, 0);
    }
})();
