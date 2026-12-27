'use strict';

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const repoRoot = path.resolve(__dirname, '../../../..');
const liveViewHtml = fs.readFileSync(
  path.join(repoRoot, 'app/src/main/assets/web/local/live-view.html'),
  'utf8'
);
const survHtml = fs.readFileSync(
  path.join(repoRoot, 'app/src/main/assets/web/local/surveillance.html'),
  'utf8'
);
const survJs = fs.readFileSync(
  path.join(repoRoot, 'app/src/main/assets/web/shared/surveillance.js'),
  'utf8'
);

// Extract _describeViewError, retryCurrentView, and setStagePhase from live-view.html.
const helperStart = liveViewHtml.indexOf('BYD.stream._describeViewError = function');
const selectStart = liveViewHtml.indexOf('BYD.stream.selectCamera = async function');
const phaseStart = liveViewHtml.indexOf('BYD.stream.setStagePhase = function');
const phaseEnd = liveViewHtml.indexOf('BYD.stream.showStartupStatus = function', phaseStart);
assert(helperStart > 0 && selectStart > helperStart, 'Missing _describeViewError / retryCurrentView');
assert(phaseStart > 0 && phaseEnd > phaseStart, 'Missing setStagePhase');

const heatmapEl = { style: { visibility: 'visible' } };
const stageClasses = new Set();
const textEl = { textContent: '' };
const subEl = { textContent: '' };
const stageEl = {
  classList: {
    add: (c) => stageClasses.add(c),
    remove: (c) => stageClasses.delete(c),
  },
  querySelector: (sel) => (sel === '.idle-text' ? textEl : sel === '.idle-subtext' ? subEl : null),
};

const dict = {
  'stream.daemon_unavailable': '摄像头后台服务暂不可用（HTTP {status}）',
  'stream.auth_expired': '登录状态已过期，请刷新页面（HTTP {status}）',
  'stream.view_unavailable': '视图模式不可用',
  'stream.idle_hint': '点击下方车辆示意图上的摄像头',
  'stream.start_failed': '摄像头未启动',
  'pip.connecting': '连接中…',
};

let retriedMode = -1;
const sandbox = {
  console: { error: () => {} },
  BYD: {
    i18n: {
      t: (key, params) => {
        let out = dict[key] || key;
        if (params) {
          Object.keys(params).forEach((k) => {
            out = out.replace('{' + k + '}', String(params[k]));
          });
        }
        return out;
      },
    },
    stream: {
      selectCamera: (mode) => { retriedMode = mode; },
    },
  },
  document: {
    getElementById: (id) => {
      if (id === 'heatmapOverlay') return heatmapEl;
      if (id === 'videoIdleState') return stageEl;
      return null;
    },
  },
};

vm.runInNewContext(
  liveViewHtml.slice(helperStart, selectStart) + '\n' + liveViewHtml.slice(phaseStart, phaseEnd),
  sandbox
);

assert.strictEqual(
  sandbox.BYD.stream._describeViewError(new Error('view route failed: 503')),
  '摄像头后台服务暂不可用（HTTP 503）'
);
assert.strictEqual(
  sandbox.BYD.stream._describeViewError(new Error('view route failed: 401')),
  '登录状态已过期，请刷新页面（HTTP 401）'
);
assert.strictEqual(
  sandbox.BYD.stream._describeViewError(new Error('view route failed: 500')),
  '视图模式不可用 (HTTP 500)'
);
assert.strictEqual(
  sandbox.BYD.stream._describeViewError(new Error('Failed to fetch')),
  '视图模式不可用 (Failed to fetch)'
);

sandbox.BYD.stream._lastRequestedViewMode = 3;
sandbox.BYD.stream.retryCurrentView();
assert.strictEqual(retriedMode, 3);

sandbox.BYD.stream._lastRequestedViewMode = -1;
sandbox.BYD.stream.retryCurrentView();
assert.strictEqual(retriedMode, 0);

// Heatmap overlay must be hidden on non-live phases and shown on live.
sandbox.BYD.stream.setStagePhase('error', '摄像头后台服务暂不可用（HTTP 503）');
assert.strictEqual(sandbox.BYD.stream._stagePhase, 'error');
assert.strictEqual(heatmapEl.style.visibility, 'hidden');
assert(stageClasses.has('is-error'));
assert.strictEqual(textEl.textContent, '摄像头后台服务暂不可用（HTTP 503）');

sandbox.BYD.stream.setStagePhase('live');
assert.strictEqual(sandbox.BYD.stream._stagePhase, 'live');
assert.strictEqual(heatmapEl.style.visibility, 'visible');
assert(stageClasses.has('hidden'));

assert(liveViewHtml.includes('id="videoIdleRetryBtn"'), 'Missing retry button in live-view.html');
assert(liveViewHtml.includes('BYD.stream.retryCurrentView()'), 'Retry button not wired');

// Camera label pill and deterrent controls must live outside #videoDisplayArea
// so they never occlude camera feeds in portrait, landscape, or fullscreen.
const topBarIdx = liveViewHtml.indexOf('class="camera-top-bar"');
const labelOverlayIdx = liveViewHtml.indexOf('id="cameraLabelOverlay"');
const videoAreaIdx = liveViewHtml.indexOf('id="videoDisplayArea"');
const deterrentIdx = liveViewHtml.indexOf('id="deterrentControls"');
const utilityRailIdx = liveViewHtml.indexOf('id="liveUtilityRail"');
assert(
  topBarIdx > 0 && labelOverlayIdx > topBarIdx && labelOverlayIdx < videoAreaIdx,
  'cameraLabelOverlay must sit inside camera-top-bar, outside videoDisplayArea'
);
assert(
  videoAreaIdx > 0 && deterrentIdx > videoAreaIdx && deterrentIdx < utilityRailIdx,
  'deterrentControls must sit docked below videoDisplayArea'
);
const labelRuleStart = liveViewHtml.indexOf('.camera-label-overlay {');
const labelRule = liveViewHtml.slice(labelRuleStart, liveViewHtml.indexOf('}', labelRuleStart) + 1);
assert(!labelRule.includes('position: absolute') && !labelRule.includes('top: 70px'), 'camera-label-overlay must not float over video at top: 70px');
const deterrentRuleStart = liveViewHtml.indexOf('.deterrent-controls {');
const deterrentRule = liveViewHtml.slice(deterrentRuleStart, liveViewHtml.indexOf('}', deterrentRuleStart) + 1);
assert(!deterrentRule.includes('position: absolute'), 'deterrent-controls must not float over video');
assert(
  liveViewHtml.includes('html:not(.is-app-webview) #panelCameras .location-expand-button'),
  'Portrait expand-map button must keep clearance for the floating theme picker'
);
assert(
  liveViewHtml.includes('html:not(.is-app-webview) .seamless-camera-view.fullscreen .deterrent-controls'),
  'Fullscreen browser deterrent bar must keep clearance for the floating theme picker'
);

// Preview button in surveillance.html must sit outside hidden #screenDeterrentPreview.
const previewIdx = survHtml.indexOf('id="screenDeterrentPreview"');
const testRowIdx = survHtml.indexOf('id="screenDeterrentTestRow"');
const testBtnIdx = survHtml.indexOf('SurvSettings.testScreenDeterrent()');
assert(previewIdx > 0 && testRowIdx > previewIdx && testBtnIdx > testRowIdx, 'Preview button still trapped inside hidden container');

// surveillance.js must downscale large static images and gate heatmap polling on stage phase.
assert(survJs.includes('_compressStaticDeterrentImage: function(file, maxDim, callback)'));
assert(survJs.includes('BYD.stream._stagePhase && BYD.stream._stagePhase !== \'live\''));

// Theme GIFs must load from self-hosted komes2018.cloud with CORS headers (not upstream raw GitHub).
assert(survHtml.includes('https://komes2018.cloud/assets/themes/sentry1.gif'), 'Missing self-hosted sentry1.gif URL');
assert(survHtml.includes('https://komes2018.cloud/assets/themes/sentry2.gif'), 'Missing self-hosted sentry2.gif URL');
assert(!survHtml.includes('yash-srivastava/Overdrive-release'), 'Must not point deterrent themes at upstream GitHub');
const websiteHeaders = fs.readFileSync(path.join(repoRoot, 'website/public/_headers'), 'utf8');
const themesHeaderBlock = websiteHeaders.slice(websiteHeaders.indexOf('/assets/themes/*'));
assert(websiteHeaders.includes('/assets/themes/*') && themesHeaderBlock.includes('Access-Control-Allow-Origin: *'), 'Missing CORS header for /assets/themes/*');
assert(fs.existsSync(path.join(repoRoot, 'website/public/assets/themes/sentry1.gif')), 'Missing hosted sentry1.gif');
assert(fs.existsSync(path.join(repoRoot, 'website/public/assets/themes/sentry2.gif')), 'Missing hosted sentry2.gif');

// jmuxer must be bundled locally on all three streaming pages.
const recHtml = fs.readFileSync(path.join(repoRoot, 'app/src/main/assets/web/local/recording.html'), 'utf8');
for (const [name, html] of [['live-view.html', liveViewHtml], ['recording.html', recHtml], ['surveillance.html', survHtml]]) {
  assert(html.includes('../shared/jmuxer.min.js?v=2.0.4'), name + ' missing local jmuxer');
  assert(!html.includes('cdn.jsdelivr.net/npm/jmuxer'), name + ' still references jsdelivr jmuxer');
}

// Verify downloadAndSetTheme localization, fallback URL, and failure button text.
const dlStart = survJs.indexOf('downloadAndSetTheme: function(');
const dlEnd = survJs.indexOf('testScreenDeterrent: function(', dlStart);
assert(dlStart > 0 && dlEnd > dlStart, 'Missing downloadAndSetTheme');
const dlBody = survJs.slice(dlStart, dlEnd).replace(/,\s*$/, '');
const zhDict = {
  'surveillance.downloading': '下载中…',
  'surveillance.applied': '已应用！',
  'surveillance.failed': '失败',
  'surveillance.theme_download_failed': '下载主题失败',
};

function makeThemeSandbox(fetchImpl) {
  const toasts = [];
  const uploaded = [];
  const box = {
    console: { warn: () => {}, error: () => {} },
    setTimeout: () => 0,
    File: function File(parts, name, opts) { this.parts = parts; this.name = name; this.type = opts && opts.type; },
    fetch: fetchImpl,
    BYD: {
      i18n: { t: (k) => zhDict[k] || k },
      utils: { toast: (msg, type) => toasts.push({ msg, type }) },
    },
    _toasts: toasts,
    _uploaded: uploaded,
  };
  box.window = box;
  vm.runInNewContext(
    'var obj = { uploadScreenDeterrentImage: function(f) { _uploaded.push(f.name); }, ' + dlBody + ' };',
    box
  );
  return box;
}

const flush = () => new Promise((resolve) => setImmediate(() => setImmediate(resolve)));

(async () => {
  // Case 1: primary succeeds -> localized downloading -> applied.
  let btn1 = { innerHTML: '<span>下载并应用</span>', textContent: '', disabled: false };
  const s1 = makeThemeSandbox(async (u) => ({ ok: true, status: 200, blob: async () => ({ type: 'image/gif' }) }));
  s1.obj.downloadAndSetTheme('https://primary/s1.gif', 'sentry1.gif', btn1, 'https://fallback/s1.gif');
  assert.strictEqual(btn1.textContent, '下载中…');
  await flush();
  assert.strictEqual(btn1.textContent, '已应用！');
  assert.deepStrictEqual(s1._uploaded, ['sentry1.gif']);

  // Case 2: primary fails -> falls back to fallbackUrl and succeeds.
  const calls2 = [];
  let btn2 = { innerHTML: '<span>下载并应用</span>', textContent: '', disabled: false };
  const s2 = makeThemeSandbox(async (u) => {
    calls2.push(u);
    if (u.includes('primary')) return { ok: false, status: 502 };
    return { ok: true, status: 200, blob: async () => ({ type: 'image/gif' }) };
  });
  s2.obj.downloadAndSetTheme('https://primary/s2.gif', 'sentry2.gif', btn2, 'https://fallback/s2.gif');
  await flush();
  await flush();
  assert.deepStrictEqual(calls2, ['https://primary/s2.gif', 'https://fallback/s2.gif']);
  assert.strictEqual(btn2.textContent, '已应用！');
  assert.deepStrictEqual(s2._uploaded, ['sentry2.gif']);

  // Case 3: both fail -> localized '失败' (not English 'Failed') and toast shown.
  let btn3 = { innerHTML: '<span>下载并应用</span>', textContent: '', disabled: false };
  const s3 = makeThemeSandbox(async () => { throw new Error('network down'); });
  s3.obj.downloadAndSetTheme('https://primary/s1.gif', 'sentry1.gif', btn3, 'https://fallback/s1.gif');
  await flush();
  await flush();
  assert.strictEqual(btn3.textContent, '失败');
  assert.strictEqual(s3._toasts.length, 1);
  assert.strictEqual(s3._toasts[0].msg, '下载主题失败');

  console.log('live_view_error_and_deterrent_harness: ALL CHECKS PASSED');
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
