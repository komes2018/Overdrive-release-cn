/*
 * Shared driver-cluster projection settings, used by any page that can drive the
 * cluster (Automations "Move app to display", Key mapping, and — canonically — the
 * blind-spot + map tabs on the RoadSense page).
 *
 * There is ONE cluster-size source of truth: blindspot.clusterSizeProfile in the
 * unified config. The OEM projection (ClusterProjectionController) is the single reader,
 * shared by blind-spot, the nav map, and the new move-app-to-cluster cast — so a value
 * set on any page applies everywhere. This helper just renders that one selector and
 * persists it, so the automation + key-mapping pages don't each re-implement the fetch.
 *
 * Option values are the OEM size opcodes (31=10.25" / 30=12.3" / 29=8.8"), matching the
 * road-sense.html dropdown. i18n reuses the existing road_sense.* keys (already
 * translated in all locales) so this adds no new strings.
 *
 * ES5 / Chrome-58 safe (the in-app WebView): no arrow functions, no fetch-body via XHR
 * (we use fetch(), which this WebView handles for POST bodies).
 */
window.ClusterProjection = (function () {
  var VALID = [0, 29, 30, 31];
  var loadSeq = {};
  var loadOk = {};

  // Render the shared selector into the container with id `containerId`. `selectId` is
  // the <select> element id (unique per page). Safe to call before or after i18n applies
  // — the labels carry data-i18n and are (re)translated by the page's i18n pass.
  function renderInto(containerId, selectId) {
    var host = document.getElementById(containerId);
    if (!host) return;
    var row = document.createElement('div');
    row.className = 'setting-row';
    row.style.borderBottom = 'none';
    row.innerHTML =
      // Reuse the road_sense.* label + description keys (present in every locale) so
      // this shared selector needs no new translations.
      '<div class="setting-info">' +
        '<div class="setting-name" data-i18n="road_sense.map_cluster_layout">Cluster size</div>' +
        '<div class="setting-desc" data-i18n="road_sense.map_cluster_layout_desc">Match this to your instrument cluster. Shared with the blind-spot cluster view. If the projection looks stretched or cropped, try another option.</div>' +
      '</div>' +
      '<div class="setting-control">' +
        '<select id="' + selectId + '" class="select-control">' +
          '<option value="0" data-i18n="road_sense.bs_layout_oem">Keep OEM default (Recommended)</option>' +
          '<option value="31" data-i18n="road_sense.bs_layout_1025">10.25&quot; cluster</option>' +
          '<option value="30" data-i18n="road_sense.bs_layout_123">12.3&quot; cluster</option>' +
          '<option value="29" data-i18n="road_sense.bs_layout_88">8.8&quot; cluster</option>' +
        '</select>' +
      '</div>';
    host.appendChild(row);
    var sel = document.getElementById(selectId);
    if (sel) {
      sel.addEventListener('change', function () { save(sel.value, sel); });
    }
    load(selectId);
    // Re-apply translations to the freshly-injected nodes if the page's i18n is ready.
    try {
      if (window.BYD && BYD.i18n && BYD.i18n.hydrate) BYD.i18n.hydrate(row);
    } catch (e) { /* i18n hydrates on its own catalog-ready pass otherwise */ }
  }

  // Read the current shared size from unified config → blindspot.clusterSizeProfile.
  // Nothing saved: ask /api/navmap/cluster/status for the car's effective profile (0 = keep OEM).
  function load(selectId) {
    var seq = loadSeq[selectId] = (loadSeq[selectId] || 0) + 1;
    fetch('/api/settings/unified', { cache: 'no-store' }).then(function (r) {
      return r.json();
    }).then(function (data) {
      if (seq < (loadOk[selectId] || 0)) return;
      loadOk[selectId] = seq;
      // Same shape road-sense.js reads: data.config.blindspot.clusterSizeProfile.
      var bs = data && data.config && data.config.blindspot;
      var n = bs && bs.clusterSizeProfile !== undefined ? parseInt(bs.clusterSizeProfile, 10) : NaN;
      if (VALID.indexOf(n) !== -1) { show(selectId, n); return; }
      return fetch('/api/navmap/cluster/status', { cache: 'no-store' }).then(function (r) {
        return r.json();
      }).catch(function () { return null; }).then(function (status) {
        if (seq < (loadOk[selectId] || 0)) return;
        var used = status && status.success ? parseInt(status.clusterSize, 10) : NaN;
        show(selectId, VALID.indexOf(used) !== -1 ? used : 0);
      });
    }).catch(function () { /* leave the default selected */ });
  }

  function show(selectId, n) {
    var sel = document.getElementById(selectId);
    if (sel) sel.value = String(n);
  }

  // Persist to the SHARED key. The daemon relayouts a live cluster projection on this
  // key, so a change takes effect immediately. Saved on change (no staged Apply).
  function save(v, sel) {
    var n = parseInt(v, 10);
    if (VALID.indexOf(n) === -1) return;
    fetch('/api/settings/unified', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ section: 'blindspot', data: { clusterSizeProfile: n } })
    }).then(function (r) {
      return r.json();
    }).then(function (data) {
      var ok = data && data.success;
      if (!ok && sel && sel.id) load(sel.id);
      if (!ok && data && data.error) {
        toastRaw(data.error, 'error');
      } else {
        toast(ok ? 'road_sense.saved' : 'road_sense.save_failed', ok ? 'success' : 'error');
      }
    }).catch(function () {
      if (sel && sel.id) load(sel.id);
      toast('road_sense.save_failed', 'error');
    });
  }

  function toastRaw(msg, kind) {
    try {
      if (window.BYD && BYD.utils && BYD.utils.toast) {
        BYD.utils.toast(msg, kind);
      }
    } catch (e) { /* toast is best-effort */ }
  }

  function toast(key, kind) {
    try {
      if (window.BYD && BYD.utils && BYD.utils.toast) {
        BYD.utils.toast(BYD.i18n.t(key), kind);
      }
    } catch (e) { /* toast is best-effort */ }
  }

  return { renderInto: renderInto };
})();
