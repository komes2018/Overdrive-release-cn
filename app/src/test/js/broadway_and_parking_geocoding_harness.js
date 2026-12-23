'use strict';

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const repoRoot = path.resolve(__dirname, '../../../..');
const read = (rel) => fs.readFileSync(path.join(repoRoot, rel), 'utf8');

const streamJs = read('app/src/main/assets/web/shared/stream.js');
const decoderJs = read('app/src/main/assets/web/shared/Decoder.js');
const playerJs = read('app/src/main/assets/web/shared/Player.js');
const parkingSettingsJs = read('app/src/main/assets/web/shared/parking-settings.js');
const parkingJs = read('app/src/main/assets/web/shared/parking.js');
const appTabsJs = read('app/src/main/assets/web/shared/app-tabs.js');

// 1. Test Broadway Annex-B NAL inspection and bounded inflight drop policy.
const streamSandbox = {
  window: { BYD: {} },
  document: { addEventListener: () => {}, hidden: false },
  console: { log: () => {}, warn: () => {}, error: () => {} },
  Promise,
  navigator: { userAgent: '' },
};
streamSandbox.BYD = streamSandbox.window.BYD;
vm.runInNewContext(streamJs, streamSandbox);
const stream = streamSandbox.BYD.stream;
assert.strictEqual(stream.BROADWAY_MAX_INFLIGHT, 6);

const sps = new Uint8Array([0, 0, 0, 1, 0x67, 0x42, 0xc0, 0x1f]);
const pps = new Uint8Array([0, 0, 0, 1, 0x68, 0xce, 0x38, 0x80]);
const idr = new Uint8Array([0, 0, 0, 1, 0x65, 0x88, 0x84, 0x21]);
const pFrame = new Uint8Array([0, 0, 1, 0x41, 0x9a, 0x24]);
const spsPpsIdr = new Uint8Array([0, 0, 0, 1, 0x67, 0x42, 0x00, 0x00, 0x01, 0x68, 0xce, 0x00, 0x00, 0x00, 0x01, 0x65, 0x88]);

const flagsOf = (buf) => Object.assign({}, stream._inspectAnnexBNalFlags(buf));
assert.deepStrictEqual(flagsOf(sps), { hasConfig: true, hasIdr: false, hasSlice: false });
assert.deepStrictEqual(flagsOf(pps), { hasConfig: true, hasIdr: false, hasSlice: false });
assert.deepStrictEqual(flagsOf(idr), { hasConfig: false, hasIdr: true, hasSlice: false });
assert.deepStrictEqual(flagsOf(pFrame), { hasConfig: false, hasIdr: false, hasSlice: true });
assert.deepStrictEqual(flagsOf(spsPpsIdr), { hasConfig: true, hasIdr: true, hasSlice: false });

stream._broadwayDroppingUntilIdr = false;
assert.strictEqual(stream._shouldDecodeBroadwayPacket(pFrame, 0), true);
assert.strictEqual(stream._shouldDecodeBroadwayPacket(pFrame, 5), true);
assert.strictEqual(stream._shouldDecodeBroadwayPacket(pFrame, 6), false, 'must drop P-frame at cap');
assert.strictEqual(stream._broadwayDroppingUntilIdr, true);
assert.strictEqual(stream._shouldDecodeBroadwayPacket(pFrame, 0), false, 'must stay dropping until IDR');
assert.strictEqual(stream._shouldDecodeBroadwayPacket(sps, 10), true, 'must keep SPS/PPS config packets');
assert.strictEqual(stream._shouldDecodeBroadwayPacket(pps, 10), true, 'must keep PPS config packets');
assert.strictEqual(stream._shouldDecodeBroadwayPacket(idr, 10), true, 'IDR must pass and clear latch');
assert.strictEqual(stream._broadwayDroppingUntilIdr, false);
assert.strictEqual(stream._shouldDecodeBroadwayPacket(pFrame, 2), true, 'P-frame resumes after IDR');

// 2. Test Decoder.js worker emits decodeDone ack when seq is provided.
assert(decoderJs.includes('if (e.data.seq !== undefined)'), 'Decoder.js missing seq check');
assert(decoderJs.includes('postMessage({ decodeDone: e.data.seq });'), 'Decoder.js missing decodeDone postMessage');

// 3. Test Player.js tracks seq / decodeDone / getPendingDecodeCount / destroy.
let workerMsgHandler = null;
let terminated = false;
const posted = [];
class FakeWorker {
  constructor() {}
  addEventListener(type, fn) { if (type === 'message') workerMsgHandler = fn; }
  postMessage(msg) { posted.push(msg); }
  terminate() { terminated = true; }
}
const playerSandbox = {
  console: { log: () => {}, warn: () => {}, error: () => {} },
  Worker: FakeWorker,
  Decoder: { nowValue: () => 0 },
  YUVCanvas: function () {},
  Uint8Array,
  window: {},
  document: { createElement: () => ({ width: 0, height: 0, style: {}, getContext: () => null }) },
};
playerSandbox.root = playerSandbox;
playerSandbox.self = playerSandbox;
vm.runInNewContext(playerJs, playerSandbox);
const player = new playerSandbox.Player({ useWorker: true, transferMemory: true, webgl: false, render: false });
assert.strictEqual(player.getPendingDecodeCount(), 0);
player.decode(new Uint8Array([0, 0, 1, 0x41]));
player.decode(new Uint8Array([0, 0, 1, 0x41]));
assert.strictEqual(posted[1].seq, 1);
assert.strictEqual(posted[2].seq, 2);
assert.strictEqual(player.getPendingDecodeCount(), 2);
workerMsgHandler({ data: { decodeDone: 1 } });
assert.strictEqual(player.getPendingDecodeCount(), 1);
workerMsgHandler({ data: { decodeDone: 2 } });
assert.strictEqual(player.getPendingDecodeCount(), 0);
player.destroy();
assert.strictEqual(terminated, true);
assert.strictEqual(player.getPendingDecodeCount(), 0);

// 4. Test ParkingSettings exports loadGeocoding and hydrates toggles from API.
const elements = {
  parkingGeocodingEnabled: { checked: false, parentNode: null },
  parkingGeocodingOnline: { checked: false, disabled: false, parentNode: null },
  parkingGeocodingNote: { textContent: '', style: {} },
};
const psSandbox = {
  window: { BYD: { i18n: { t: (k) => k }, utils: { toast: () => {} } } },
  BYD: { i18n: { t: (k) => k }, utils: { toast: () => {} } },
  document: { getElementById: (id) => elements[id] || null },
  fetch: () => Promise.resolve({
    json: () => Promise.resolve({ parking: { enabled: true, allowOnline: true, inherited: false } }),
  }),
  Promise,
};
vm.runInNewContext(parkingSettingsJs, psSandbox);
assert.strictEqual(typeof psSandbox.window.ParkingSettings.loadGeocoding, 'function');
assert(parkingJs.includes('if (ParkingSettings.loadGeocoding) ParkingSettings.loadGeocoding();'));
assert(parkingJs.includes("ev.detail.id === 'settings'"));

// 5. Test app-tabs.js uses BYD.i18n.hydrate(nav) and subscribes to onChange.
assert(appTabsJs.includes('window.BYD.i18n.hydrate(nav)'));
assert(appTabsJs.includes('window.BYD.i18n.onChange(hydrateTabBar)'));
assert(appTabsJs.includes("window.addEventListener('load', subscribeI18n)"));

// 6. Test every HTML page loading app-tabs.js busts the WebView cache (?v=2)
//    and ships zh-CN default labels matching zh-CN.json.
const zhCatalog = JSON.parse(read('app/src/main/assets/web/i18n/zh-CN.json'));
function lookupZh(dottedKey) {
  return dottedKey.split('.').reduce((acc, part) => (acc && acc[part] !== undefined ? acc[part] : undefined), zhCatalog);
}
const localDir = path.join(repoRoot, 'app/src/main/assets/web/local');
const htmlFiles = fs.readdirSync(localDir).filter((f) => f.endsWith('.html')).sort();
let tabPagesChecked = 0;
for (const file of htmlFiles) {
  const html = fs.readFileSync(path.join(localDir, file), 'utf8');
  if (!html.includes('../shared/app-tabs.js')) continue;
  tabPagesChecked++;
  assert(
    html.includes('<script src="../shared/app-tabs.js?v=2"></script>'),
    `${file} must cache-bust app-tabs.js with ?v=2 for in-app WebView`
  );
  const head = html.split('</head>')[0];
  const tabObjs = head.match(/\{[^}]*?\bid\s*:\s*'[^']+'[^}]*?\}/g) || [];
  assert(tabObjs.length > 0, `${file} must declare OT_TABS entries in <head>`);
  for (const obj of tabObjs) {
    const keyMatch = obj.match(/i18n\s*:\s*'([^']+)'/);
    const labelMatch = obj.match(/label\s*:\s*'([^']*)'/);
    if (!keyMatch || !labelMatch) continue;
    const expected = lookupZh(keyMatch[1]);
    assert.strictEqual(
      labelMatch[1],
      expected,
      `${file} tab ${keyMatch[1]} default label mismatch`
    );
  }
}
assert(tabPagesChecked >= 17, `Expected >= 17 pages loading app-tabs.js, got ${tabPagesChecked}`);

psSandbox.window.ParkingSettings.loadGeocoding().then(() => {
  assert.strictEqual(elements.parkingGeocodingEnabled.checked, true);
  assert.strictEqual(elements.parkingGeocodingOnline.checked, true);
  assert.strictEqual(elements.parkingGeocodingOnline.disabled, false);
  assert.strictEqual(elements.parkingGeocodingNote.style.display, 'none');
  console.log('broadway_and_parking_geocoding_harness: ALL CHECKS PASSED');
}).catch((err) => {
  console.error(err);
  process.exit(1);
});
