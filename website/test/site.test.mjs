import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const html = fs.readFileSync(path.join(__dirname, '../public/index.html'), 'utf8');
const css = fs.readFileSync(path.join(__dirname, '../public/styles.css'), 'utf8');
const js = fs.readFileSync(path.join(__dirname, '../public/app.js'), 'utf8');

const EXPECTED_TABS = ['setup', 'camera', 'sentry', 'storage', 'remote', 'extra'];

test('nav renames 安装 to 安装与配置 and uses default muted style for 小红书 link', () => {
  assert.match(html, /href="#install">安装与配置</);
  assert.doesNotMatch(html, /href="#install">安装</);
  assert.match(html, /class="link-muted" href="#contact">小红书</);
  assert.doesNotMatch(html, /nav-xhs/);
  assert.doesNotMatch(css, /nav-xhs/);
});

test('manual defines all 6 accessible tabs and matching panels', () => {
  const tabMatches = [...html.matchAll(/<button[^>]*class="manual-tab"[^>]*>/g)].map((m) => m[0]);
  assert.equal(tabMatches.length, EXPECTED_TABS.length);

  let selectedCount = 0;
  for (const id of EXPECTED_TABS) {
    const tabRe = new RegExp(`<button[^>]*id="tab-${id}"[^>]*data-manual="${id}"[^>]*aria-controls="panel-${id}"[^>]*>`);
    const tabTag = html.match(tabRe)?.[0];
    assert.ok(tabTag, `missing tab button for ${id}`);
    if (/aria-selected="true"/.test(tabTag)) selectedCount += 1;

    const panelRe = new RegExp(`<section[^>]*role="tabpanel"[^>]*id="panel-${id}"[^>]*aria-labelledby="tab-${id}"[^>]*data-manual-panel="${id}"([^>]*)>`);
    const panelMatch = html.match(panelRe);
    assert.ok(panelMatch, `missing panel for ${id}`);

    const attrs = panelMatch[1];
    if (id === 'setup') {
      assert.doesNotMatch(attrs, /\bhidden\b/, 'first panel setup should start visible');
    } else {
      assert.match(attrs, /\bhidden\b/, `panel ${id} should start hidden`);
    }
  }
  assert.equal(selectedCount, 1, 'exactly one tab should start selected');
});

test('app.js wires activateManual and copiedLabel', () => {
  assert.match(js, /activateManual/);
  assert.match(js, /copiedLabel/);
});

test('faq covers warranty, driving safety, battery protection, and remote privacy', () => {
  const faqMatch = html.match(/<section[^>]*id="faq"[\s\S]*?<div class="faq">([\s\S]*?)<\/div>/);
  assert.ok(faqMatch, 'missing #faq section or .faq container');
  const faq = faqMatch[1];

  for (const snippet of [
    '会影响整车或三电质保吗？',
    '不破线、不拆车、不 Root、不改底层固件',
    '会影响行车安全吗？',
    '非 P 挡或车速大于 2 km/h',
    'ACC 关闭',
    '原车高压自动补电 + 软件默认 10% 低电量自动停止',
    'Tailscale / WireGuard',
    '切勿把链接发到公开群聊',
  ]) {
    assert.ok(faq.includes(snippet), `missing FAQ snippet: ${snippet}`);
  }
});
