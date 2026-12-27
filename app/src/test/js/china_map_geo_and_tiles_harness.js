'use strict';

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const repoRoot = path.resolve(__dirname, '../../../..');
const read = (rel) => fs.readFileSync(path.join(repoRoot, rel), 'utf8');

const themeSrc = read('app/src/main/assets/web/shared/theme.js');
const indexHtml = read('app/src/main/assets/web/local/index.html');
const liveViewHtml = read('app/src/main/assets/web/local/live-view.html');
const parkingHtml = read('app/src/main/assets/web/local/parking.html');
const chargingHtml = read('app/src/main/assets/web/local/charging.html');
const surveillanceHtml = read('app/src/main/assets/web/local/surveillance.html');
const tripsHtml = read('app/src/main/assets/web/local/trips.html');
const mapJs = read('app/src/main/assets/web/shared/map.js');
const chargingJs = read('app/src/main/assets/web/shared/charging.js');
const parkingJs = read('app/src/main/assets/web/shared/parking.js');
const webViewKt = read('app/src/main/java/com/overdrive/app/ui/fragment/WebViewFragment.kt');

function createMockElement(tagName) {
  const el = {
    tagName: String(tagName || 'div').toUpperCase(),
    id: '',
    className: '',
    textContent: '',
    href: '',
    target: '',
    rel: '',
    type: '',
    style: {},
    attrs: {},
    children: [],
    parentNode: null,
    _listeners: {},
    setAttribute(k, v) {
      this.attrs[k] = String(v);
      if (k === 'id') this.id = String(v);
      if (k === 'href') this.href = String(v);
      if (k === 'target') this.target = String(v);
      if (k === 'rel') this.rel = String(v);
    },
    getAttribute(k) { return Object.prototype.hasOwnProperty.call(this.attrs, k) ? this.attrs[k] : null; },
    hasAttribute(k) { return Object.prototype.hasOwnProperty.call(this.attrs, k); },
    appendChild(child) {
      if (child) {
        child.parentNode = this;
        this.children.push(child);
      }
      return child;
    },
    removeChild(child) {
      const idx = this.children.indexOf(child);
      if (idx >= 0) {
        this.children.splice(idx, 1);
        child.parentNode = null;
      }
      return child;
    },
    addEventListener(ev, fn) {
      (this._listeners[ev] = this._listeners[ev] || []).push(fn);
    },
    removeEventListener(ev, fn) {
      const list = this._listeners[ev];
      if (!list) return;
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    dispatchEvent(evObj) {
      const list = (this._listeners[evObj.type] || []).slice();
      list.forEach((fn) => fn(evObj));
    },
    click() {
      this.dispatchEvent({ type: 'click', target: this });
    },
    select() {},
    setSelectionRange() {},
    querySelector(sel) {
      if (sel && sel.startsWith('#')) {
        return findById(this, sel.slice(1));
      }
      return null;
    },
    querySelectorAll() { return []; },
  };
  return el;
}

function findById(root, id) {
  if (!root) return null;
  if (root.id === id) return root;
  const kids = root.children || [];
  for (let i = 0; i < kids.length; i++) {
    const hit = findById(kids[i], id);
    if (hit) return hit;
  }
  return null;
}

// Build a minimal DOM + Leaflet sandbox to execute theme.js directly.
function runTheme(langOrOpts) {
  const opts = (typeof langOrOpts === 'string' || !langOrOpts)
    ? { lang: langOrOpts || 'zh-CN' }
    : langOrOpts;
  const lang = opts.lang || 'zh-CN';
  const attrs = { 'data-theme': 'dark' };
  const addedLayers = [];
  const listeners = {};
  const docListeners = {};
  const winListeners = {};
  const openCalls = [];
  const locationSets = [];
  const timers = [];
  let nextTimerId = 1;
  let currentCenter = { lat: 31.8206, lng: 117.2272 };
  let currentZoom = 16;

  function Point(x, y) { this.x = x; this.y = y; }
  Point.prototype.add = function (p) { return new Point(this.x + p.x, this.y + p.y); };
  Point.prototype.subtract = function (p) { return new Point(this.x - p.x, this.y - p.y); };
  Point.prototype.round = function () { return new Point(Math.round(this.x), Math.round(this.y)); };
  Point.prototype.scaleBy = function (p) { return new Point(this.x * p.x, this.y * p.y); };

  function Bounds(min, max) { this.min = min; this.max = max; }

  // Web Mercator projection matching Leaflet's EPSG:3857 pixel math.
  function project(latlng, z) {
    const scale = 256 * Math.pow(2, z);
    const x = (latlng.lng + 180) / 360 * scale;
    const sin = Math.sin(latlng.lat * Math.PI / 180);
    const y = (0.5 - Math.log((1 + sin) / (1 - sin)) / (4 * Math.PI)) * scale;
    return new Point(x, y);
  }

  function BaseTileLayer(url, options) {
    this._url = url;
    this.options = options || {};
    this._container = { style: {} };
    this._tileZoom = currentZoom;
    this._level = { origin: new Point(1000, 2000) };
  }
  BaseTileLayer.prototype.addTo = function (map) {
    this._map = map;
    addedLayers.push(this);
    return this;
  };
  BaseTileLayer.prototype.getContainer = function () { return this._container; };
  BaseTileLayer.prototype.getTileSize = function () { return new Point(256, 256); };
  BaseTileLayer.prototype._getTiledPixelBounds = function (center) {
    const p = project(center, this._tileZoom);
    return new Bounds(new Point(p.x - 400, p.y - 300), new Point(p.x + 400, p.y + 300));
  };
  BaseTileLayer.prototype._getTilePos = function (coords) {
    return coords.scaleBy(this.getTileSize()).subtract(this._level.origin);
  };
  BaseTileLayer.prototype.redraw = function () { this._redrawn = (this._redrawn || 0) + 1; };
  BaseTileLayer.extend = function (props) {
    function Sub(url, options) { BaseTileLayer.call(this, url, options); }
    Sub.prototype = Object.create(BaseTileLayer.prototype);
    Sub.prototype.constructor = Sub;
    Object.keys(props).forEach((k) => { Sub.prototype[k] = props[k]; });
    return Sub;
  };

  const L = {
    TileLayer: BaseTileLayer,
    tileLayer: (url, opts2) => new BaseTileLayer(url, opts2),
    point: (x, y) => new Point(x, y),
    bounds: (min, max) => new Bounds(min, max),
    latLng: (lat, lng) => ({ lat, lng }),
    control: { attribution: () => ({ addTo: () => ({}) }) },
  };

  const map = {
    attributionControl: null,
    getCenter: () => currentCenter,
    getZoom: () => currentZoom,
    project,
    hasLayer: (layer) => addedLayers.indexOf(layer) >= 0,
    removeLayer: (layer) => {
      const idx = addedLayers.indexOf(layer);
      if (idx >= 0) addedLayers.splice(idx, 1);
    },
    on: (ev, fn) => {
      ev.split(/\s+/).forEach((name) => {
        (listeners[name] = listeners[name] || []).push(fn);
      });
    },
    off: () => {},
    _setCenter: (lat, lng, z) => {
      currentCenter = { lat, lng };
      if (typeof z === 'number') currentZoom = z;
      (listeners.moveend || []).forEach((fn) => fn());
    },
  };

  const head = createMockElement('head');
  const body = createMockElement('body');
  body.hasAttribute = (k) => k === 'data-no-theme-picker';

  const document = {
    readyState: 'complete',
    hidden: false,
    webkitHidden: false,
    documentElement: {
      lang,
      getAttribute: (k) => attrs[k] || null,
      setAttribute: (k, v) => { attrs[k] = v; },
      style: { setProperty: () => {} },
    },
    getElementById: (id) => findById(body, id) || findById(head, id),
    querySelector: () => null,
    querySelectorAll: () => [],
    addEventListener: (ev, fn) => { (docListeners[ev] = docListeners[ev] || []).push(fn); },
    removeEventListener: (ev, fn) => {
      const list = docListeners[ev];
      if (!list) return;
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    createElement: createMockElement,
    execCommand: opts.execCommand || (() => true),
    head,
    body,
  };

  const locationObj = {};
  let hrefVal = 'https://car.example.com/index.html';
  Object.defineProperty(locationObj, 'href', {
    get: () => hrefVal,
    set: (v) => { hrefVal = String(v); locationSets.push(String(v)); },
  });

  const sandbox = {
    window: null,
    document,
    location: locationObj,
    navigator: {
      language: lang,
      userAgent: opts.userAgent || 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36',
      maxTouchPoints: typeof opts.maxTouchPoints === 'number' ? opts.maxTouchPoints : 0,
      clipboard: opts.clipboard || undefined,
    },
    localStorage: { getItem: () => null, setItem: () => {} },
    MutationObserver: function () { this.observe = () => {}; this.disconnect = () => {}; },
    matchMedia: () => ({ matches: true, addEventListener: () => {}, addListener: () => {} }),
    L,
    console,
    Math,
    Number,
    String,
    Object,
    encodeURIComponent,
    isFinite,
    setTimeout: (fn, ms) => {
      const id = nextTimerId++;
      timers.push({ id, fn, ms, cleared: false });
      return id;
    },
    clearTimeout: (id) => {
      timers.forEach((t) => { if (t.id === id) t.cleared = true; });
    },
  };
  sandbox.window = sandbox;
  sandbox.self = sandbox;
  sandbox.top = opts.inIframe ? {} : sandbox;
  if (opts.hasAndroidBridge) {
    sandbox.AndroidBridge = { getAppTheme: () => 'dark' };
  }
  sandbox.open = (url, target, features) => {
    openCalls.push({ url, target, features });
    return null; // matches real browser behavior when 'noopener' is passed
  };
  sandbox.addEventListener = (ev, fn) => { (winListeners[ev] = winListeners[ev] || []).push(fn); };
  sandbox.removeEventListener = (ev, fn) => {
    const list = winListeners[ev];
    if (!list) return;
    const idx = list.indexOf(fn);
    if (idx >= 0) list.splice(idx, 1);
  };
  sandbox.dispatchEvent = (evObj) => {
    const list = (winListeners[evObj.type] || []).slice();
    list.forEach((fn) => fn(evObj));
  };
  vm.runInNewContext(themeSrc, sandbox, { filename: 'theme.js' });
  return {
    BYD: sandbox.window.BYD,
    L,
    map,
    addedLayers,
    project,
    document,
    head,
    body,
    openCalls,
    locationSets,
    timers,
    docListeners,
    winListeners,
    fireDocEvent: (ev) => { (docListeners[ev] || []).slice().forEach((fn) => fn({ type: ev })); },
    fireWinEvent: (ev) => { (winListeners[ev] || []).slice().forEach((fn) => fn({ type: ev })); },
    flushTimers: () => { timers.filter((t) => !t.cleared).forEach((t) => t.fn()); },
  };
}

// 1. Geo boundary & GCJ-02 conversion tests
const env = runTheme('zh-CN');
const geo = env.BYD.geo;
assert(geo && typeof geo.isInChina === 'function', 'BYD.geo must be defined');

assert.strictEqual(geo.isInChina(31.8206, 117.2272), true, 'Hefei is in China');
assert.strictEqual(geo.isInChina(18.2528, 109.5120), true, 'Sanya is in China');
assert.strictEqual(geo.isInChina(3.1390, 101.6869), false, 'Kuala Lumpur must NOT be in China');
assert.strictEqual(geo.isInChina(25.0330, 121.5654), false, 'Taipei must NOT be in China');
assert.strictEqual(geo.isInChina(35.6762, 139.6503), false, 'Tokyo must NOT be in China');
assert.strictEqual(geo.isInChina(28.6139, 77.2090), false, 'New Delhi must NOT be in China');

const gcj = geo.wgs84ToGcj02(31.8206, 117.2272);
assert(gcj.lat < 31.8206 && gcj.lat > 31.816, 'Hefei GCJ-02 lat shift in expected range');
assert(gcj.lng > 117.229 && gcj.lng < 117.236, 'Hefei GCJ-02 lng shift in expected range');

const navCn = geo.navigationUrl(31.8206, 117.2272, '我的车');
assert(navCn.startsWith('https://uri.amap.com/navigation?to=' + gcj.lng.toFixed(6) + ',' + gcj.lat.toFixed(6) + ','),
  'China nav URL must use AMap with GCJ-02 lng,lat: ' + navCn);
assert(navCn.includes('coordinate=gaode&callnative=1&src=overdrive'), 'China nav URL must include src=overdrive');

const locCn = geo.locationUrl(31.8206, 117.2272, '充电站');
assert(locCn.startsWith('https://uri.amap.com/marker?position=' + gcj.lng.toFixed(6) + ',' + gcj.lat.toFixed(6) + '&name='),
  'China location URL must use AMap marker: ' + locCn);
assert(locCn.includes('coordinate=gaode&callnative=1&src=overdrive'), 'China location URL must include src=overdrive');

const navMy = geo.navigationUrl(3.1390, 101.6869, 'My Car');
assert.strictEqual(navMy, 'https://www.google.com/maps/dir/?api=1&destination=3.139000,101.686900&travelmode=driving');

const locMy = geo.locationUrl(3.1390, 101.6869, 'Mid Valley');
assert.strictEqual(locMy, 'https://maps.google.com/?q=3.139000,101.686900');

// 1.5. amapAppUrl builder tests (Android scheme, Android intent, iOS scheme, overseas null)
const gcjLatStr = gcj.lat.toFixed(6);
const gcjLngStr = gcj.lng.toFixed(6);
const navAnd = geo.amapAppUrl('navigation', 31.8206, 117.2272, '我的车', 'android');
assert.strictEqual(
  navAnd,
  'androidamap://route/plan/?sourceApplication=overdrive&dlat=' + gcjLatStr + '&dlon=' + gcjLngStr + '&dname=' + encodeURIComponent('我的车') + '&dev=0&t=0'
);
const locAnd = geo.amapAppUrl('location', 31.8206, 117.2272, '充电站', 'android');
assert.strictEqual(
  locAnd,
  'androidamap://viewMap?sourceApplication=overdrive&poiname=' + encodeURIComponent('充电站') + '&lat=' + gcjLatStr + '&lon=' + gcjLngStr + '&dev=0'
);
const navIntent = geo.amapAppUrl('navigation', 31.8206, 117.2272, '我的车', 'android-intent');
assert(navIntent.startsWith('intent://route/plan/?sourceApplication=overdrive&dlat=' + gcjLatStr + '&dlon=' + gcjLngStr));
assert(navIntent.includes('#Intent;scheme=androidamap;package=com.autonavi.minimap;S.browser_fallback_url=' + encodeURIComponent(navCn) + ';end'));
const locIntent = geo.amapAppUrl('location', 31.8206, 117.2272, '充电站', 'android-intent');
assert(locIntent.startsWith('intent://viewMap?sourceApplication=overdrive&poiname=' + encodeURIComponent('充电站')));
assert(locIntent.includes('S.browser_fallback_url=' + encodeURIComponent(locCn) + ';end'));
const navIos = geo.amapAppUrl('navigation', 31.8206, 117.2272, '我的车', 'ios');
assert.strictEqual(
  navIos,
  'iosamap://path?sourceApplication=overdrive&dlat=' + gcjLatStr + '&dlon=' + gcjLngStr + '&dname=' + encodeURIComponent('我的车') + '&dev=0&t=0'
);
const locIos = geo.amapAppUrl('location', 31.8206, 117.2272, '充电站', 'ios');
assert.strictEqual(
  locIos,
  'iosamap://viewMap?sourceApplication=overdrive&poiname=' + encodeURIComponent('充电站') + '&lat=' + gcjLatStr + '&lon=' + gcjLngStr + '&dev=0'
);
assert.strictEqual(geo.amapAppUrl('navigation', 3.1390, 101.6869, 'My Car', 'android'), null);
assert.strictEqual(geo.amapAppUrl('location', 3.1390, 101.6869, 'Mid Valley', 'ios'), null);

// 2. Tile provider switching & GCJ-02 pixel alignment proof
const active = env.BYD.theme.attachMapTiles(env.map);
assert(active._url.includes('is.autonavi.com'), 'China center should attach AMap tile layer');

const wgsCenter = { lat: 31.8206, lng: 117.2272 };
const pWgs = env.project(wgsCenter, 16);
const pGcj = env.project(gcj, 16);
const bounds = active._getTiledPixelBounds(wgsCenter);
const expectedDeltaX = Math.round(pGcj.x - pWgs.x);
const expectedDeltaY = Math.round(pGcj.y - pWgs.y);
assert(Math.abs(expectedDeltaX) > 5 || Math.abs(expectedDeltaY) > 5, 'GCJ-02 pixel shift at z16 must be non-trivial');
assert.strictEqual(Math.round(bounds.min.x - (pWgs.x - 400)), expectedDeltaX, 'Tile pixel bounds must shift by +delta.x');
assert.strictEqual(Math.round(bounds.min.y - (pWgs.y - 300)), expectedDeltaY, 'Tile pixel bounds must shift by +delta.y');

// Verify rendered tile pixel under WGS-84 marker matches AMap GCJ-02 pixel within <= 1px.
const tileCoord = env.L.point(Math.floor(pGcj.x / 256), Math.floor(pGcj.y / 256));
const tileScreenPos = active._getTilePos(tileCoord);
const markerScreenPos = pWgs.subtract(active._level.origin);
const pixelInsideTileX = markerScreenPos.x - tileScreenPos.x;
const pixelInsideTileY = markerScreenPos.y - tileScreenPos.y;
const worldAmapPixelX = tileCoord.x * 256 + pixelInsideTileX;
const worldAmapPixelY = tileCoord.y * 256 + pixelInsideTileY;
assert(Math.abs(worldAmapPixelX - pGcj.x) <= 1.0, 'AMap tile X must align with GCJ-02 road pixel');
assert(Math.abs(worldAmapPixelY - pGcj.y) <= 1.0, 'AMap tile Y must align with GCJ-02 road pixel');

// Moving map outside China must automatically switch to OSM.de.
env.map._setCenter(3.1390, 101.6869, 16);
assert.strictEqual(env.addedLayers.length, 1);
assert(env.addedLayers[0]._url.includes('tile.openstreetmap.de'), 'Overseas center must switch to OSM.de');

// Moving back into China must switch back to AMap.
env.map._setCenter(39.9042, 116.4074, 16);
assert.strictEqual(env.addedLayers.length, 1);
assert(env.addedLayers[0]._url.includes('is.autonavi.com'), 'China center must switch back to AMap');

// 3. Cross-platform openNavigation / openLocation routing matrix
const UA_DESKTOP = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36';
const UA_ANDROID_CHROME = 'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36';
const UA_ANDROID_MIUI = 'Mozilla/5.0 (Linux; U; Android 14; zh-cn; 23127PN0CC) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/118.0.0.0 Mobile Safari/537.36 XiaoMi/MiuiBrowser/18.0';
const UA_ANDROID_WEBVIEW = 'Mozilla/5.0 (Linux; Android 13; SM-S9180 Build/TP1A; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/120.0.0.0 Mobile Safari/537.36';
const UA_IOS_SAFARI = 'Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Mobile/15E148 Safari/604.1';
const UA_IPADOS_DESKTOP = 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Safari/605.1.15';
const UA_WECHAT = 'Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/UQ1A; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/122.0.0.0 Mobile Safari/537.36 MicroMessenger/8.0.48';

// 3a. Desktop direct & desktop fnOS iframe -> always 'web', never overwrite location.href even when window.open returns null
[false, true].forEach((inIframe) => {
  const e = runTheme({ userAgent: UA_DESKTOP, inIframe });
  const r = e.BYD.geo.openNavigation(31.8206, 117.2272, '我的车');
  assert.strictEqual(r.strategy, 'web');
  assert.strictEqual(e.openCalls.length, 1);
  assert.strictEqual(e.openCalls[0].target, '_blank');
  assert.strictEqual(e.openCalls[0].features, 'noopener');
  assert(e.openCalls[0].url.startsWith('https://uri.amap.com/navigation?'));
  assert.strictEqual(e.locationSets.length, 0, 'Desktop must never overwrite location.href');
  assert.strictEqual(e.document.getElementById('bydGeoActionSheet'), null);
});

// 3b. Android Chrome top-level -> intent:// with fallback URL
{
  const e = runTheme({ userAgent: UA_ANDROID_CHROME, inIframe: false });
  const r = e.BYD.geo.openNavigation(31.8206, 117.2272, '我的车');
  assert.strictEqual(r.strategy, 'android-intent');
  assert.strictEqual(e.locationSets.length, 1);
  assert(e.locationSets[0].startsWith('intent://route/plan/?'));
  assert(e.locationSets[0].includes('S.browser_fallback_url=' + encodeURIComponent(navCn) + ';end'));
  assert.strictEqual(e.openCalls.length, 0);
}

// 3c. Android non-Chrome (MiuiBrowser) -> androidamap:// with timeout fallback AND visibilitychange cancel
{
  const eFallback = runTheme({ userAgent: UA_ANDROID_MIUI, inIframe: false });
  const r1 = eFallback.BYD.geo.openLocation(31.8206, 117.2272, '充电站');
  assert.strictEqual(r1.strategy, 'android-scheme');
  assert.strictEqual(eFallback.locationSets[0], locAnd);
  assert.strictEqual(eFallback.timers.length, 1);
  assert.strictEqual(eFallback.timers[0].ms, 1500);
  eFallback.flushTimers();
  assert.strictEqual(eFallback.locationSets[1], locCn, 'Should fall back to web URL when timer fires');

  const eCancel = runTheme({ userAgent: UA_ANDROID_MIUI, inIframe: false });
  eCancel.BYD.geo.openLocation(31.8206, 117.2272, '充电站');
  eCancel.document.hidden = true;
  eCancel.fireDocEvent('visibilitychange');
  assert.strictEqual(eCancel.timers[0].cleared, true, 'visibilitychange hidden must cancel fallback timer');
  eCancel.flushTimers();
  assert.strictEqual(eCancel.locationSets.length, 1, 'Cancelled timer must not overwrite location.href');
}

// 3d. iOS Safari & iPadOS desktop UA -> iosamap:// with cancel & timeout fallback
[
  { name: 'iPhone Safari', ua: UA_IOS_SAFARI, tp: 5 },
  { name: 'iPadOS desktop UA', ua: UA_IPADOS_DESKTOP, tp: 5 },
].forEach((tc) => {
  const eFb = runTheme({ userAgent: tc.ua, maxTouchPoints: tc.tp, inIframe: false });
  const r = eFb.BYD.geo.openNavigation(31.8206, 117.2272, '我的车');
  assert.strictEqual(r.strategy, 'ios-scheme', tc.name);
  assert.strictEqual(eFb.locationSets[0], navIos, tc.name);
  assert.strictEqual(eFb.timers[0].ms, 1800, tc.name);
  eFb.flushTimers();
  assert.strictEqual(eFb.locationSets[1], navCn, tc.name + ' fallback');

  const eCan = runTheme({ userAgent: tc.ua, maxTouchPoints: tc.tp, inIframe: false });
  eCan.BYD.geo.openNavigation(31.8206, 117.2272, '我的车');
  eCan.fireWinEvent('pagehide');
  assert.strictEqual(eCan.timers[0].cleared, true, tc.name + ' pagehide cancel');
  eCan.flushTimers();
  assert.strictEqual(eCan.locationSets.length, 1, tc.name + ' cancelled');
});

// 3e. Restricted in-app browsers (WeChat, WeCom, DingTalk, Feishu, QQ, including WeChat in iframe) -> 'web'
[
  { name: 'WeChat', ua: UA_WECHAT, inIframe: false },
  { name: 'WeChat iframe', ua: UA_WECHAT, inIframe: true },
  { name: 'WeCom', ua: UA_ANDROID_WEBVIEW + ' wxwork/4.1.20', inIframe: false },
  { name: 'DingTalk', ua: UA_ANDROID_WEBVIEW + ' DingTalk/7.5.0', inIframe: false },
  { name: 'Feishu', ua: UA_ANDROID_WEBVIEW + ' Feishu/7.10.0', inIframe: false },
  { name: 'QQ', ua: UA_ANDROID_WEBVIEW + ' QQ/9.0.0', inIframe: false },
].forEach((tc) => {
  const e = runTheme({ userAgent: tc.ua, inIframe: tc.inIframe });
  const r = e.BYD.geo.openNavigation(31.8206, 117.2272, '我的车');
  assert.strictEqual(r.strategy, 'web', tc.name);
  assert.strictEqual(e.openCalls.length, 1, tc.name);
  assert.strictEqual(e.locationSets.length, 0, tc.name);
  assert.strictEqual(e.document.getElementById('bydGeoActionSheet'), null, tc.name);
});

// 3e2. Non-iframe mobile WebViews (e.g. companion app Android WebView / iOS WKWebView) -> 'sheet'
[
  { name: 'Android WebView standalone', ua: UA_ANDROID_WEBVIEW, expectedAppPrefix: 'androidamap://route/plan/?' },
  { name: 'iOS WKWebView standalone', ua: 'Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148', expectedAppPrefix: 'iosamap://path?' },
].forEach((tc) => {
  const e = runTheme({ userAgent: tc.ua, inIframe: false });
  const r = e.BYD.geo.openNavigation(31.8206, 117.2272, '我的车');
  assert.strictEqual(r.strategy, 'sheet', tc.name);
  assert.strictEqual(e.locationSets.length, 0, tc.name + ' must never touch location.href');
  const sheet = e.document.getElementById('bydGeoActionSheet');
  assert(sheet, tc.name + ' must mount #bydGeoActionSheet');
  const appLink = sheet.children[0].children[2];
  assert(appLink.href.startsWith(tc.expectedAppPrefix), tc.name + ' app href: ' + appLink.href);
});

// 3f. Mobile fnOS iframe (Android Chrome / Android WebView / iOS) -> action sheet, never touch location.href
[
  { name: 'Android Chrome iframe', ua: UA_ANDROID_CHROME, expectedAppPrefix: 'intent://route/plan/?' },
  { name: 'Android WebView iframe', ua: UA_ANDROID_WEBVIEW, expectedAppPrefix: 'androidamap://route/plan/?' },
  { name: 'iOS iframe', ua: UA_IOS_SAFARI, expectedAppPrefix: 'iosamap://path?' },
].forEach((tc) => {
  let copied = '';
  const e = runTheme({
    userAgent: tc.ua,
    inIframe: true,
    execCommand: () => { copied = 'exec'; return true; },
  });
  const r = e.BYD.geo.openNavigation(31.8206, 117.2272, '<script>alert(1)</script>');
  assert.strictEqual(r.strategy, 'sheet', tc.name);
  assert.strictEqual(e.locationSets.length, 0, tc.name + ' must never touch location.href');
  const sheet = e.document.getElementById('bydGeoActionSheet');
  assert(sheet, tc.name + ' must mount #bydGeoActionSheet');
  const panel = sheet.children[0];
  const sub = panel.children[1];
  const appLink = panel.children[2];
  const webLink = panel.children[3];
  const copyBtn = panel.children[4];
  assert(sub.textContent.includes('<script>alert(1)</script>'), 'label must be written via textContent');
  assert.strictEqual(appLink.tagName, 'A');
  assert.strictEqual(appLink.target, '_blank');
  assert.strictEqual(appLink.rel, 'noopener');
  assert(appLink.href.startsWith(tc.expectedAppPrefix), tc.name + ' app href: ' + appLink.href);
  assert.strictEqual(webLink.tagName, 'A');
  assert.strictEqual(webLink.target, '_blank');
  assert.strictEqual(webLink.rel, 'noopener');
  assert(webLink.href.startsWith('https://uri.amap.com/navigation?'));
  // appLink / webLink click must close asynchronously so default navigation is not cancelled
  appLink.click();
  assert(e.document.getElementById('bydGeoActionSheet'), tc.name + ' appLink click must not remove sheet synchronously');
  e.flushTimers();
  assert.strictEqual(e.document.getElementById('bydGeoActionSheet'), null, tc.name + ' appLink delayed close');

  e.BYD.geo.openNavigation(31.8206, 117.2272, '31.82060, 117.22720');
  const sheet2 = e.document.getElementById('bydGeoActionSheet');
  assert.strictEqual(sheet2.children[0].children[1].textContent, '31.82060, 117.22720', 'coord-like label must not duplicate coords');
  sheet2.children[0].children[3].click();
  assert(e.document.getElementById('bydGeoActionSheet'), tc.name + ' webLink click must not remove sheet synchronously');
  e.flushTimers();
  assert.strictEqual(e.document.getElementById('bydGeoActionSheet'), null, tc.name + ' webLink delayed close');

  e.BYD.geo.openNavigation(31.8206, 117.2272, '停车位');
  const sheet3 = e.document.getElementById('bydGeoActionSheet');
  sheet3.children[0].children[4].click();
  assert.strictEqual(copied, 'exec', tc.name + ' copy fallback must run');
  assert.strictEqual(e.document.getElementById('bydGeoActionSheet'), null, tc.name + ' copy success closes sheet');
});

// 3f2. Invalid coordinates must return null without opening or mutating location
{
  const e = runTheme({ userAgent: UA_ANDROID_CHROME, inIframe: false });
  [
    [null, 117.2272],
    [31.8206, null],
    ['', 117.2272],
    [31.8206, ''],
    [NaN, 117.2272],
    [31.8206, Infinity],
  ].forEach(([la, ln]) => {
    assert.strictEqual(e.BYD.geo.openNavigation(la, ln, 'bad'), null);
    assert.strictEqual(e.BYD.geo.openLocation(la, ln, 'bad'), null);
  });
  assert.strictEqual(e.openCalls.length, 0);
  assert.strictEqual(e.locationSets.length, 0);
  assert.strictEqual(e.document.getElementById('bydGeoActionSheet'), null);
}

// 3g. Car head-unit WebView (AndroidBridge present) -> 'web'
{
  const e = runTheme({ userAgent: UA_ANDROID_WEBVIEW, inIframe: false, hasAndroidBridge: true });
  const r = e.BYD.geo.openNavigation(31.8206, 117.2272, '我的车');
  assert.strictEqual(r.strategy, 'web');
  assert.strictEqual(e.openCalls.length, 1);
  assert.strictEqual(e.locationSets.length, 0);
}

// 3h. Overseas coordinates on mobile -> 'web' (Google Maps)
{
  const e = runTheme({ userAgent: UA_ANDROID_CHROME, inIframe: false });
  const r = e.BYD.geo.openNavigation(3.1390, 101.6869, 'My Car');
  assert.strictEqual(r.strategy, 'web');
  assert.strictEqual(e.openCalls.length, 1);
  assert.strictEqual(e.openCalls[0].url, navMy);
  assert.strictEqual(e.locationSets.length, 0);
}

// 4. Static wiring & cache-bust checks across all 4 web callers, 6 map HTMLs, theme tokens, and WebViewFragment allowlist
assert(themeSrc.includes('z-index: 100000'), 'geo action sheet must stay above fnOS gateway bar (99990)');
assert(themeSrc.includes('var(--on-primary'), 'geo action sheet primary button must use --on-primary for light/dark contrast');
assert(indexHtml.includes('BYD.geo.openNavigation('), 'index.html must use BYD.geo.openNavigation');
assert(mapJs.includes('BYD.geo.openNavigation('), 'map.js must use BYD.geo.openNavigation');
assert(chargingJs.includes('BYD.geo.openLocation('), 'charging.js must use BYD.geo.openLocation');
assert(parkingJs.includes('BYD.geo.openLocation('), 'parking.js must use BYD.geo.openLocation');
assert(webViewKt.includes('url.contains("is.autonavi.com")'), 'WebViewFragment must allow is.autonavi.com tiles');
[
  ['index.html', indexHtml],
  ['live-view.html', liveViewHtml],
  ['parking.html', parkingHtml],
  ['charging.html', chargingHtml],
  ['surveillance.html', surveillanceHtml],
  ['trips.html', tripsHtml],
].forEach(([name, html]) => {
  assert(html.includes('../shared/theme.js?v=10'), name + ' must pin theme.js?v=10');
});
assert(indexHtml.includes('../shared/map.js?v=7'), 'index.html must pin map.js?v=7');
assert(liveViewHtml.includes('../shared/map.js?v=7'), 'live-view.html must pin map.js?v=7');
assert(parkingHtml.includes('../shared/parking.js?v=10'), 'parking.html must pin parking.js?v=10');
assert(chargingHtml.includes('../shared/charging.js?v=47'), 'charging.html must pin charging.js?v=47');

console.log('china_map_geo_and_tiles_harness: all assertions passed');
