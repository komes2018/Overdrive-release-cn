'use strict';

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const repoRoot = path.resolve(__dirname, '../../../..');
const read = (rel) => fs.readFileSync(path.join(repoRoot, rel), 'utf8');

const themeSrc = read('app/src/main/assets/web/shared/theme.js');
const indexHtml = read('app/src/main/assets/web/local/index.html');
const mapJs = read('app/src/main/assets/web/shared/map.js');
const chargingJs = read('app/src/main/assets/web/shared/charging.js');
const parkingJs = read('app/src/main/assets/web/shared/parking.js');
const webViewKt = read('app/src/main/java/com/overdrive/app/ui/fragment/WebViewFragment.kt');

// Build a minimal DOM + Leaflet sandbox to execute theme.js directly.
function runTheme(lang) {
  const attrs = { 'data-theme': 'dark' };
  const addedLayers = [];
  const listeners = {};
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
    tileLayer: (url, opts) => new BaseTileLayer(url, opts),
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

  const sandbox = {
    window: null,
    document: {
      readyState: 'complete',
      documentElement: {
        lang: lang || 'zh-CN',
        getAttribute: (k) => attrs[k] || null,
        setAttribute: (k, v) => { attrs[k] = v; },
        style: { setProperty: () => {} },
      },
      querySelector: () => null,
      querySelectorAll: () => [],
      addEventListener: () => {},
      createElement: () => ({ style: {}, setAttribute: () => {}, appendChild: () => {} }),
      head: { appendChild: () => {} },
      body: { appendChild: () => {}, hasAttribute: () => true },
    },
    navigator: { language: lang || 'zh-CN' },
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
    setTimeout: () => 0,
    clearTimeout: () => {},
  };
  sandbox.window = sandbox;
  sandbox.window.addEventListener = () => {};
  sandbox.window.dispatchEvent = () => {};
  vm.runInNewContext(themeSrc, sandbox, { filename: 'theme.js' });
  return { BYD: sandbox.window.BYD, L, map, addedLayers, project };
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
assert(navCn.includes('coordinate=gaode&callnative=1'));

const locCn = geo.locationUrl(31.8206, 117.2272, '充电站');
assert(locCn.startsWith('https://uri.amap.com/marker?position=' + gcj.lng.toFixed(6) + ',' + gcj.lat.toFixed(6) + '&name='),
  'China location URL must use AMap marker: ' + locCn);

const navMy = geo.navigationUrl(3.1390, 101.6869, 'My Car');
assert.strictEqual(navMy, 'https://www.google.com/maps/dir/?api=1&destination=3.139000,101.686900&travelmode=driving');

const locMy = geo.locationUrl(3.1390, 101.6869, 'Mid Valley');
assert.strictEqual(locMy, 'https://maps.google.com/?q=3.139000,101.686900');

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

// 3. Static wiring checks across all 4 web callers + WebViewFragment allowlist
assert(indexHtml.includes('BYD.geo.navigationUrl('), 'index.html must use BYD.geo.navigationUrl');
assert(mapJs.includes('BYD.geo.navigationUrl('), 'map.js must use BYD.geo.navigationUrl');
assert(chargingJs.includes('BYD.geo.locationUrl('), 'charging.js must use BYD.geo.locationUrl');
assert(parkingJs.includes('BYD.geo.locationUrl('), 'parking.js must use BYD.geo.locationUrl');
assert(webViewKt.includes('url.contains("is.autonavi.com")'), 'WebViewFragment must allow is.autonavi.com tiles');

console.log('china_map_geo_and_tiles_harness: all assertions passed');
