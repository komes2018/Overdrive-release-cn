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

// Preview button in surveillance.html must sit outside hidden #screenDeterrentPreview.
const previewIdx = survHtml.indexOf('id="screenDeterrentPreview"');
const testRowIdx = survHtml.indexOf('id="screenDeterrentTestRow"');
const testBtnIdx = survHtml.indexOf('SurvSettings.testScreenDeterrent()');
assert(previewIdx > 0 && testRowIdx > previewIdx && testBtnIdx > testRowIdx, 'Preview button still trapped inside hidden container');

// surveillance.js must downscale large static images and gate heatmap polling on stage phase.
assert(survJs.includes('_compressStaticDeterrentImage: function(file, maxDim, callback)'));
assert(survJs.includes('BYD.stream._stagePhase && BYD.stream._stagePhase !== \'live\''));

console.log('live_view_error_and_deterrent_harness: ALL CHECKS PASSED');
