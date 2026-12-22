import { test } from 'node:test';
import assert from 'node:assert/strict';
import worker, { summarize } from '../src/worker.js';

const env = { ASSETS: { fetch: async (r) => new Response('asset:' + new URL(r.url).pathname) } };
const ctx = { waitUntil() {} };

const SAMPLE = {
  tag_name: 'v50.2.1-cn-sec',
  name: 'OverDrive v50.2.1 - 四路环视重映射、仅驻车省资源哨兵',
  published_at: '2026-12-21T06:08:26Z',
  assets: [
    { name: 'checksums.txt', size: 1, browser_download_url: 'https://example.com/c.txt' },
    {
      name: 'Overdrive-v50.2.1-cn-sec.apk',
      size: 126050093,
      browser_download_url: 'https://overdrive.komes2018.cloud/dl/v50.2.1-cn-sec/Overdrive-v50.2.1-cn-sec.apk',
    },
  ],
};

function withFetch(impl, fn) {
  const original = globalThis.fetch;
  globalThis.fetch = impl;
  return fn().finally(() => { globalThis.fetch = original; });
}

test('summarize extracts version, title and apk', () => {
  const s = summarize(SAMPLE);
  assert.equal(s.version, 'v50.2.1');
  assert.equal(s.title, '四路环视重映射、仅驻车省资源哨兵');
  assert.equal(s.apkName, 'Overdrive-v50.2.1-cn-sec.apk');
  assert.equal(s.apkSize, 126050093);
  assert.match(s.apkUrl, /^https:\/\/overdrive\.komes2018\.cloud\/dl\//);
});

test('summarize rejects non-https download urls and empty input', () => {
  assert.equal(summarize({}).version, '');
  const s = summarize({ tag_name: 'v1-cn-sec', assets: [{ name: 'a.apk', browser_download_url: 'javascript:alert(1)' }] });
  assert.equal(s.apkUrl, '');
});

test('GET /api/latest proxies the edge worker', () =>
  withFetch(async () => Response.json(SAMPLE), async () => {
    const r = await worker.fetch(new Request('https://site.dev/api/latest'), env, ctx);
    assert.equal(r.status, 200);
    assert.match(r.headers.get('Cache-Control'), /max-age=600/);
    const body = await r.json();
    assert.equal(body.version, 'v50.2.1');
  }));

test('GET /api/latest returns 502 when upstream fails', () =>
  withFetch(async () => new Response('x', { status: 503 }), async () => {
    const r = await worker.fetch(new Request('https://site.dev/api/latest'), env, ctx);
    assert.equal(r.status, 502);
    assert.equal(r.headers.get('Cache-Control'), 'no-store');
  }));

test('non-api paths fall through to static assets; unknown api is 404; POST is 405', async () => {
  let r = await worker.fetch(new Request('https://site.dev/'), env, ctx);
  assert.equal(await r.text(), 'asset:/');
  r = await worker.fetch(new Request('https://site.dev/api/nope'), env, ctx);
  assert.equal(r.status, 404);
  r = await worker.fetch(new Request('https://site.dev/api/latest', { method: 'POST' }), env, ctx);
  assert.equal(r.status, 405);
});
