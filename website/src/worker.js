// Cloudflare Worker (static assets + /api/latest) for the OverDrive website.
//
// Static files are served from Workers Assets (env.ASSETS). The only
// dynamic route is GET /api/latest, which returns a compact summary of the
// latest stable APK release for the homepage download buttons.
//
// Source of truth is the existing edge worker (overdrive.komes2018.cloud): it
// caches GitHub Releases metadata in D1 and serves China-friendly /dl/ links.
// Results are cached at the edge for 10 minutes so homepage traffic barely
// touches the edge worker (and does not skew its update-check statistics).
//
// wrangler.toml run_worker_first limits worker invocations to /api/* so static traffic stays free.

const UPSTREAM = 'https://overdrive.komes2018.cloud/releases/latest';
const FALLBACK_PAGE = 'https://github.com/komes2018/Overdrive-release-cn/releases/latest';
const TTL_SECONDS = 600;

function json(body, status, cacheControl = `public, max-age=${TTL_SECONDS}`) {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      'Content-Type': 'application/json; charset=utf-8',
      'Cache-Control': cacheControl,
      'X-Content-Type-Options': 'nosniff',
    },
  });
}

export function summarize(rel) {
  const assets = Array.isArray(rel?.assets) ? rel.assets : [];
  const apk = assets.find((a) => typeof a?.name === 'string' && a.name.toLowerCase().endsWith('.apk'));
  const tag = String(rel?.tag_name || '');
  const version = tag.replace(/-cn-sec$/i, '') || tag;
  const rawName = String(rel?.name || '');
  // "OverDrive v50.2.1 - 更新摘要" -> "更新摘要"
  const title = rawName.includes(' - ') ? rawName.split(' - ').slice(1).join(' - ').trim() : '';
  const apkUrl = String(apk?.browser_download_url || '');
  return {
    version,
    tag,
    title,
    publishedAt: String(rel?.published_at || ''),
    apkName: String(apk?.name || ''),
    apkSize: Number(apk?.size) || 0,
    apkUrl: /^https:\/\//.test(apkUrl) ? apkUrl : '',
    pageUrl: FALLBACK_PAGE,
  };
}

async function latest(request, ctx) {
  const cache = typeof caches !== 'undefined' ? caches.default : null;
  const cacheKey = new Request(new URL('/api/latest', request.url).toString(), { method: 'GET' });

  if (cache) {
    const hit = await cache.match(cacheKey);
    if (hit) return hit;
  }

  const fail = (msg) => json({ error: msg, pageUrl: FALLBACK_PAGE }, 502, 'no-store');

  let upstream;
  try {
    upstream = await fetch(UPSTREAM, {
      headers: { Accept: 'application/json', 'User-Agent': 'OverDrive-Website/1.0' },
    });
  } catch {
    return fail('upstream unreachable');
  }
  if (!upstream.ok) return fail(`upstream HTTP ${upstream.status}`);

  let rel;
  try {
    rel = await upstream.json();
  } catch {
    return fail('invalid upstream JSON');
  }

  const summary = summarize(rel);
  if (!summary.version) return fail('no release');

  const resp = json(summary, 200);
  if (cache && ctx?.waitUntil) ctx.waitUntil(cache.put(cacheKey, resp.clone()));
  return resp;
}

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    if (url.pathname === '/api/latest') {
      if (request.method !== 'GET' && request.method !== 'HEAD') {
        return json({ error: 'method not allowed' }, 405, 'no-store');
      }
      return latest(request, ctx);
    }
    if (url.pathname.startsWith('/api/')) {
      return json({ error: 'not found' }, 404, 'no-store');
    }
    return env.ASSETS.fetch(request);
  },
};
