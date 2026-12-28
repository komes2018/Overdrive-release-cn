const DEFAULT_GITHUB_REPO = "komes2018/Overdrive-release-cn";
const CACHE_TTL_MS = 5 * 60 * 1000;
const MAX_PING_BYTES = 2048;
const MAX_RELEASE_BODY_CHARS = 4096;
const COOKIE_NAME = "od_stats_token";

export const LOG_TTL_MS = 7 * 24 * 60 * 60 * 1000;
export const MAX_LOG_UPLOAD_BYTES = 2 * 1024 * 1024;
export const LOG_CHUNK_RAW_BYTES = 384 * 1024;
export const MAX_STORED_LOGS = 300;
export const MAX_LOGS_PER_HOUR = 60;
export const CODE_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
const CODE_CHAR_SET = new Set(CODE_ALPHABET.split(""));
const DAEMON_KEY_RE = /^[a-z0-9._-]{1,32}$/;
const APP_VERSION_RE = /^[A-Za-z0-9._+ -]{1,48}$/;
const ISSUE_TAG_ALLOWLIST = new Set(["sentry", "camera", "liveview", "tunnel", "charging", "control", "app", "other", ""]);
const ISSUE_LABELS_ZH = {
  sentry: "驻车哨兵",
  camera: "摄像头/拼接",
  liveview: "实时监控/延迟",
  tunnel: "内网穿透/网络",
  charging: "充电/电量统计",
  control: "远程控车/车况",
  app: "App 闪退/界面",
  other: "其他/综合排查",
  "": "未选择",
};

const UUID_V4_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const DAY_RE = /^(\d{4})-(\d{2})-(\d{2})$/;
const TAG_RE = /^[A-Za-z0-9._-]{1,64}$/;
const APK_FILENAME_RE = /^[A-Za-z0-9._-]{1,128}\.apk$/i;
export const RUNTIME_ASSET_ALLOWLIST = new Set(["libzrok.so", "libsingbox.so"]);
const MODEL_RE = /^[a-z0-9._-]{1,48}$/;
const BRAND_RE = /^[a-z0-9._-]{1,32}$/;
const DILINK_ALLOWLIST = new Set(["dilink3", "dilink4", "dilink5", "dilink100", "unknown"]);
const CONN_MODE_ALLOWLIST = new Set(["easytier", "direct", "lan", "demo", "unconfigured"]);

const CONN_MODE_LABELS_ZH = {
  easytier: "EasyTier 组网",
  direct: "直连 / 穿透",
  lan: "家庭 Wi-Fi 直连",
  demo: "演示模式",
  unconfigured: "未配置",
  unknown: "未知模式",
};

const VEHICLE_LABELS_ZH = {
  unset: "未选择车型",
  seal: "海豹 (Seal)",
  atto3: "元 PLUS (Atto 3)",
  "atto-3": "元 PLUS (Atto 3)",
  atto3evo: "元 PLUS EVO",
  "atto3-evo": "元 PLUS EVO",
  atto2: "元 UP (Atto 2)",
  "atto-2": "元 UP (Atto 2)",
  atto1: "海鸥 / 元 (Atto 1)",
  han: "汉 (Han)",
  tang: "唐 (Tang)",
  song: "宋 (Song)",
  qin: "秦 (Qin)",
  dolphin: "海豚 (Dolphin)",
  seagull: "海鸥 (Seagull)",
  sealion6: "海狮 06 / 宋 PLUS",
  "sealion-6": "海狮 06 / 宋 PLUS",
  sealion7: "海狮 07 EV",
  "sealion-7": "海狮 07 EV",
  sealu: "宋 PLUS EV (Seal U)",
  "seal-u": "宋 PLUS EV (Seal U)",
  sealudmi: "宋 PLUS DM-i (Seal U DM-i)",
  "seal-u-dmi": "宋 PLUS DM-i (Seal U DM-i)",
  destroyer: "驱逐舰 05 / 海豹 05 DM-i",
  destroyer05: "驱逐舰 05",
  king: "驱逐舰 05 (King)",
  kinggs: "驱逐舰 05 (King GS)",
  seal6ev: "海豹 06 EV",
  "seal6-ev": "海豹 06 EV",
  "song-plus-ev": "宋 PLUS EV",
  songplusev: "宋 PLUS EV",
  "qin-l-dmi": "秦 L DM-i",
  qinldmi: "秦 L DM-i",
  shark: "BYD SHARK",
  m6: "BYD M6",
};

const DILINK_LABELS_ZH = {
  dilink3: "DiLink 3.0",
  dilink4: "DiLink 4.0",
  dilink5: "DiLink 5.0",
  dilink100: "DiLink 100",
  unknown: "未知代际",
};

const ANDROID_SDK_LABELS = {
  0: "未上报",
  29: "Android 10 (API 29)",
  30: "Android 11 (API 30)",
  31: "Android 12 (API 31)",
  32: "Android 12L (API 32)",
  33: "Android 13 (API 33)",
  34: "Android 14 (API 34)",
  35: "Android 15 (API 35)",
  36: "Android 16 (API 36)",
};

function utcDayString(date = new Date()) {
  return date.toISOString().slice(0, 10);
}

function parseUtcDayMs(dayStr) {
  const m = DAY_RE.exec(dayStr);
  if (!m) return null;
  const y = Number(m[1]);
  const mo = Number(m[2]);
  const d = Number(m[3]);
  const ms = Date.UTC(y, mo - 1, d);
  const check = new Date(ms);
  if (
    check.getUTCFullYear() !== y ||
    check.getUTCMonth() !== mo - 1 ||
    check.getUTCDate() !== d
  ) {
    return null;
  }
  return ms;
}

function shiftUtcDay(dayStr, deltaDays) {
  const ms = parseUtcDayMs(dayStr);
  if (ms === null) return utcDayString();
  return new Date(ms + deltaDays * 86_400_000).toISOString().slice(0, 10);
}

function jsonResponse(data, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      ...extraHeaders,
    },
  });
}

export function validatePingPayload(payload, now = new Date()) {
  if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
    return { ok: false, error: "Request body must be a JSON object" };
  }

  const rawId = typeof payload.id === "string" ? payload.id.trim() : "";
  if (!UUID_V4_RE.test(rawId)) {
    return { ok: false, error: "Invalid UUID v4 install id" };
  }
  const id = rawId.toLowerCase();

  const serverToday = utcDayString(now);
  const serverTodayMs = parseUtcDayMs(serverToday);
  let day = serverToday;
  if (typeof payload.day === "string") {
    const candidate = payload.day.trim();
    const parsedMs = parseUtcDayMs(candidate);
    if (parsedMs !== null && Math.abs(parsedMs - serverTodayMs) <= 86_400_000) {
      day = candidate;
    }
  }

  let ver = "";
  if (typeof payload.ver === "string") {
    const cleaned = payload.ver.trim().replace(/[^A-Za-z0-9._-]/g, "").slice(0, 40);
    if (/^[A-Za-z0-9._-]{1,40}$/.test(cleaned)) {
      ver = cleaned;
    }
  }

  let dilinkGen = "";
  if (typeof payload.dilinkGen === "string") {
    const candidate = payload.dilinkGen.trim().toLowerCase();
    if (DILINK_ALLOWLIST.has(candidate)) {
      dilinkGen = candidate;
    }
  }

  let vehicleModel = "";
  if (typeof payload.vehicleModel === "string") {
    const candidate = payload.vehicleModel.trim().toLowerCase();
    if (MODEL_RE.test(candidate)) {
      vehicleModel = candidate;
    }
  }

  let androidSdk = 0;
  if (payload.androidSdk !== undefined && payload.androidSdk !== null && payload.androidSdk !== "") {
    const parsed = Number(payload.androidSdk);
    if (Number.isFinite(parsed) && Math.trunc(parsed) > 0) {
      androidSdk = Math.min(60, Math.max(21, Math.trunc(parsed)));
    }
  }

  return {
    ok: true,
    data: { id, day, ver, dilinkGen, vehicleModel, androidSdk },
  };
}

export function validateCompanionPingPayload(payload, now = new Date()) {
  if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
    return { ok: false, error: "Request body must be a JSON object" };
  }

  const rawId = typeof payload.id === "string" ? payload.id.trim() : "";
  if (!UUID_V4_RE.test(rawId)) {
    return { ok: false, error: "Invalid UUID v4 install id" };
  }
  const id = rawId.toLowerCase();

  const serverToday = utcDayString(now);
  const serverTodayMs = parseUtcDayMs(serverToday);
  let day = serverToday;
  if (typeof payload.day === "string") {
    const candidate = payload.day.trim();
    const parsedMs = parseUtcDayMs(candidate);
    if (parsedMs !== null && Math.abs(parsedMs - serverTodayMs) <= 86_400_000) {
      day = candidate;
    }
  }

  let ver = "";
  if (typeof payload.ver === "string") {
    const cleaned = payload.ver.trim().replace(/[^A-Za-z0-9._-]/g, "").slice(0, 40);
    if (/^[A-Za-z0-9._-]{1,40}$/.test(cleaned)) {
      ver = cleaned;
    }
  }

  let connMode = "";
  if (typeof payload.connMode === "string") {
    const candidate = payload.connMode.trim().toLowerCase();
    if (CONN_MODE_ALLOWLIST.has(candidate)) {
      connMode = candidate;
    }
  }

  let deviceBrand = "";
  if (typeof payload.deviceBrand === "string") {
    const candidate = payload.deviceBrand.trim().toLowerCase();
    if (BRAND_RE.test(candidate)) {
      deviceBrand = candidate;
    }
  }

  let androidSdk = 0;
  if (payload.androidSdk !== undefined && payload.androidSdk !== null && payload.androidSdk !== "") {
    const parsed = Number(payload.androidSdk);
    if (Number.isFinite(parsed) && Math.trunc(parsed) > 0) {
      androidSdk = Math.min(60, Math.max(21, Math.trunc(parsed)));
    }
  }

  let carVer = "";
  if (typeof payload.carVer === "string") {
    const cleaned = payload.carVer.trim().replace(/[^A-Za-z0-9._-]/g, "").slice(0, 40);
    if (/^[A-Za-z0-9._-]{1,40}$/.test(cleaned)) {
      carVer = cleaned;
    }
  }

  return {
    ok: true,
    data: { id, day, ver, connMode, deviceBrand, androidSdk, carVer },
  };
}

export function rewriteReleaseAssetsForR2(assets, tagName, r2PublicBaseUrl = "") {
  if (!Array.isArray(assets)) return [];
  const base = typeof r2PublicBaseUrl === "string" ? r2PublicBaseUrl.trim().replace(/\/+$/, "") : "";
  const safeTag = typeof tagName === "string" ? tagName.trim() : "";

  return assets
    .filter((asset) => asset && typeof asset === "object")
    .map((asset) => {
      const name = typeof asset.name === "string" ? asset.name : "";
      let downloadUrl = typeof asset.browser_download_url === "string" ? asset.browser_download_url : "";
      if (base && safeTag && name.toLowerCase().endsWith(".apk")) {
        downloadUrl = `${base}/${encodeURIComponent(safeTag)}/${encodeURIComponent(name)}`;
      }
      return {
        name,
        browser_download_url: downloadUrl,
        size: Number.isFinite(Number(asset.size)) ? Number(asset.size) : 0,
        download_count: Number.isFinite(Number(asset.download_count))
          ? Math.max(0, Math.floor(Number(asset.download_count)))
          : 0,
        updated_at: typeof asset.updated_at === "string" ? asset.updated_at : "",
        content_type: typeof asset.content_type === "string" ? asset.content_type : "",
      };
    });
}

export function sanitizeRelease(rel, r2PublicBaseUrl = "") {
  if (!rel || typeof rel !== "object") return null;
  const tagName = typeof rel.tag_name === "string" ? rel.tag_name : "";
  const rawBody = typeof rel.body === "string" ? rel.body : "";
  return {
    tag_name: tagName,
    name: typeof rel.name === "string" ? rel.name : tagName,
    draft: Boolean(rel.draft),
    prerelease: Boolean(rel.prerelease),
    published_at: typeof rel.published_at === "string" ? rel.published_at : "",
    body: rawBody.length > MAX_RELEASE_BODY_CHARS ? rawBody.slice(0, MAX_RELEASE_BODY_CHARS) : rawBody,
    assets: rewriteReleaseAssetsForR2(rel.assets, tagName, r2PublicBaseUrl),
  };
}

export function pickLatestApkRelease(releases) {
  if (!Array.isArray(releases)) return null;
  const nonDrafts = releases.filter((rel) => rel && !rel.draft);
  if (nonDrafts.length === 0) return null;
  const stable = nonDrafts.filter((rel) => !rel.prerelease);
  const pool = stable.length > 0 ? stable : nonDrafts;
  const withApk = pool.find(
    (rel) =>
      Array.isArray(rel.assets) &&
      rel.assets.some((a) => typeof a?.name === "string" && a.name.toLowerCase().endsWith(".apk")),
  );
  return withApk || pool[0];
}

function applyR2BaseToRelease(rel, r2PublicBaseUrl) {
  if (!rel) return rel;
  const base = typeof r2PublicBaseUrl === "string" ? r2PublicBaseUrl.trim() : "";
  if (!base) return rel;
  return {
    ...rel,
    assets: rewriteReleaseAssetsForR2(rel.assets, rel.tag_name, base),
  };
}

export function constantTimeEqual(a, b) {
  if (typeof a !== "string" || typeof b !== "string" || a.length === 0 || b.length === 0) {
    return false;
  }
  const encoder = new TextEncoder();
  const bytesA = encoder.encode(a);
  const bytesB = encoder.encode(b);
  const len = Math.max(bytesA.length, bytesB.length);
  let diff = bytesA.length ^ bytesB.length;
  for (let i = 0; i < len; i++) {
    const x = i < bytesA.length ? bytesA[i] : 0;
    const y = i < bytesB.length ? bytesB[i] : 0;
    diff |= x ^ y;
  }
  return diff === 0;
}

export function parseAdminToken(request) {
  const authHeader = request.headers.get("Authorization") || "";
  const bearerMatch = /^Bearer\s+(.+)$/i.exec(authHeader.trim());
  if (bearerMatch && bearerMatch[1].trim()) {
    return { token: bearerMatch[1].trim(), source: "bearer" };
  }

  const cookieHeader = request.headers.get("Cookie") || "";
  if (cookieHeader) {
    const parts = cookieHeader.split(";");
    for (const part of parts) {
      const idx = part.indexOf("=");
      if (idx <= 0) continue;
      const k = part.slice(0, idx).trim();
      const v = part.slice(idx + 1).trim();
      if (k === COOKIE_NAME && v) {
        try {
          return { token: decodeURIComponent(v), source: "cookie" };
        } catch {
          return { token: v, source: "cookie" };
        }
      }
    }
  }

  if (request.method === "GET") {
    try {
      const url = new URL(request.url);
      if (url.pathname === "/stats" || url.pathname === "/logs") {
        const qToken = url.searchParams.get("token");
        if (qToken && qToken.trim()) {
          return { token: qToken.trim(), source: "query" };
        }
      }
    } catch {
      // ignore invalid URL
    }
  }

  return null;
}

function buildAuthCookie(token, maxAgeSeconds = 2_592_000) {
  const encoded = maxAgeSeconds > 0 ? encodeURIComponent(token) : "";
  return `${COOKIE_NAME}=${encoded}; Path=/; HttpOnly; Secure; SameSite=Strict; Max-Age=${maxAgeSeconds}`;
}

async function readCacheRow(db, cacheKey) {
  if (!db) return null;
  try {
    return await db
      .prepare("SELECT cache_key, body, etag, updated_at FROM release_cache WHERE cache_key = ?1")
      .bind(cacheKey)
      .first();
  } catch {
    return null;
  }
}

async function writeCacheRow(db, cacheKey, body, etag, updatedAt) {
  if (!db) return;
  try {
    await db
      .prepare(
        `INSERT INTO release_cache (cache_key, body, etag, updated_at)
         VALUES (?1, ?2, ?3, ?4)
         ON CONFLICT(cache_key) DO UPDATE SET
           body = excluded.body,
           etag = excluded.etag,
           updated_at = excluded.updated_at`,
      )
      .bind(cacheKey, body, etag || "", updatedAt)
      .run();
  } catch {
    // Best-effort cache write
  }
}

async function recordUpdateCheck(db, day, endpoint) {
  if (!db) return;
  try {
    await db
      .prepare(
        `INSERT INTO daily_update_checks (day, endpoint, hits)
         VALUES (?1, ?2, 1)
         ON CONFLICT(day, endpoint) DO UPDATE SET hits = daily_update_checks.hits + 1`,
      )
      .bind(day, endpoint)
      .run();
  } catch {
    // Best-effort counter update
  }
}

async function fetchGithubJson(url, etag, fetchImpl = fetch, githubToken = "") {
  const headers = {
    Accept: "application/vnd.github+json",
    "User-Agent": "Overdrive-Edge/1.0",
  };
  const token = typeof githubToken === "string" ? githubToken.trim() : "";
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }
  if (etag) {
    headers["If-None-Match"] = etag;
  }
  return fetchImpl(url, { headers });
}

function releaseListHasDownloadCounts(releases) {
  if (!Array.isArray(releases)) return false;
  return releases.every(
    (rel) =>
      !Array.isArray(rel?.assets) ||
      rel.assets.every((a) => Object.prototype.hasOwnProperty.call(a, "download_count")),
  );
}

export function summarizeGithubDownloads(releases) {
  const nonDrafts = Array.isArray(releases) ? releases.filter((rel) => rel && !rel.draft) : [];
  let totalDownloads = 0;
  let apkDownloads = 0;
  let fpkDownloads = 0;
  let otherDownloads = 0;
  const byRelease = [];

  for (const rel of nonDrafts) {
    const assets = Array.isArray(rel.assets) ? rel.assets : [];
    let relApk = 0;
    let relFpk = 0;
    let relOther = 0;
    let hasApk = false;
    let hasFpk = false;

    for (const asset of assets) {
      const name = typeof asset?.name === "string" ? asset.name : "";
      const lower = name.toLowerCase();
      const dl = Number.isFinite(Number(asset?.download_count))
        ? Math.max(0, Math.floor(Number(asset.download_count)))
        : 0;
      if (lower.endsWith(".apk")) {
        hasApk = true;
        relApk += dl;
      } else if (lower.endsWith(".fpk")) {
        hasFpk = true;
        relFpk += dl;
      } else {
        relOther += dl;
      }
    }

    const relTotal = relApk + relFpk + relOther;
    totalDownloads += relTotal;
    apkDownloads += relApk;
    fpkDownloads += relFpk;
    otherDownloads += relOther;

    byRelease.push({
      tag: typeof rel.tag_name === "string" ? rel.tag_name : "",
      name: typeof rel.name === "string" ? rel.name : "",
      publishedAt: typeof rel.published_at === "string" ? rel.published_at : "",
      kind: hasApk ? "apk" : hasFpk ? "fpk" : "other",
      downloads: relTotal,
      apkDownloads: relApk,
      fpkDownloads: relFpk,
    });
  }

  return {
    releaseCount: nonDrafts.length,
    totalDownloads,
    apkDownloads,
    fpkDownloads,
    otherDownloads,
    byRelease,
  };
}

async function getCachedReleases(env, nowMs = Date.now(), fetchImpl = fetch, options = {}) {
  const repo = (env.GITHUB_REPO || DEFAULT_GITHUB_REPO).trim();
  const r2Base = env.R2_PUBLIC_BASE_URL || "";
  const githubToken = typeof env.GITHUB_TOKEN === "string" ? env.GITHUB_TOKEN : "";
  const requireDownloadCount = Boolean(options?.requireDownloadCount);
  const forceRefresh = Boolean(options?.forceRefresh);
  const cacheKey = "releases_list";
  const row = await readCacheRow(env.DB, cacheKey);
  let cachedHasDownloadCounts = false;

  if (!forceRefresh && row && row.body) {
    try {
      const parsed = JSON.parse(row.body);
      cachedHasDownloadCounts = releaseListHasDownloadCounts(parsed);
      if (
        nowMs - Number(row.updated_at || 0) < CACHE_TTL_MS &&
        (!requireDownloadCount || cachedHasDownloadCounts)
      ) {
        return {
          ok: true,
          releases: parsed.map((rel) => applyR2BaseToRelease(rel, r2Base)),
          cacheStatus: "HIT-D1",
        };
      }
    } catch {
      // Fall through to refresh
    }
  }

  const upstreamUrl = `https://api.github.com/repos/${repo}/releases?per_page=100`;
  const sendEtag = !forceRefresh && (!requireDownloadCount || cachedHasDownloadCounts) ? row?.etag || "" : "";
  let upstreamStatus = 0;
  try {
    const resp = await fetchGithubJson(upstreamUrl, sendEtag, fetchImpl, githubToken);
    upstreamStatus = resp.status;
    if (resp.status === 304 && row?.body) {
      await writeCacheRow(env.DB, cacheKey, row.body, row.etag || "", nowMs);
      const parsed = JSON.parse(row.body);
      return {
        ok: true,
        releases: parsed.map((rel) => applyR2BaseToRelease(rel, r2Base)),
        cacheStatus: "REVALIDATED-304",
      };
    }
    if (resp.ok) {
      const rawList = await resp.json();
      const sanitized = Array.isArray(rawList)
        ? rawList.filter((r) => r && !r.draft).map((r) => sanitizeRelease(r, ""))
        : [];
      const newEtag = resp.headers.get("ETag") || "";
      await writeCacheRow(env.DB, cacheKey, JSON.stringify(sanitized), newEtag, nowMs);
      return {
        ok: true,
        releases: sanitized.map((rel) => applyR2BaseToRelease(rel, r2Base)),
        cacheStatus: "MISS",
      };
    }
  } catch {
    // Fall back to stale D1 cache if available (unless forceRefresh)
  }

  if (!forceRefresh && row && row.body) {
    try {
      const parsed = JSON.parse(row.body);
      return {
        ok: true,
        releases: parsed.map((rel) => applyR2BaseToRelease(rel, r2Base)),
        cacheStatus: "STALE-D1",
      };
    } catch {
      // ignore corrupted cache
    }
  }

  return { ok: false, status: 502, error: "Upstream GitHub releases unavailable", upstreamStatus };
}

async function getCachedTagRelease(tag, env, nowMs = Date.now(), fetchImpl = fetch) {
  const listResult = await getCachedReleases(env, nowMs, fetchImpl);
  if (listResult.ok) {
    const found = listResult.releases.find((r) => r && r.tag_name === tag);
    if (found) {
      return { ok: true, release: found, cacheStatus: listResult.cacheStatus };
    }
    // getCachedReleases queries per_page=100; when fewer than 100 non-draft
    // releases exist, the cached list is already authoritative. Return 404
    // immediately instead of burning an unauthenticated GitHub tag request
    // (which frequently gets 403 rate-limited on shared egress IPs and turned
    // absent channel tags like "braveheart" into HTTP 502).
    if (listResult.releases.length < 100) {
      return { ok: false, status: 404, error: `Release tag not found: ${tag}` };
    }
  }

  const repo = (env.GITHUB_REPO || DEFAULT_GITHUB_REPO).trim();
  const r2Base = env.R2_PUBLIC_BASE_URL || "";
  const githubToken = typeof env.GITHUB_TOKEN === "string" ? env.GITHUB_TOKEN : "";
  const cacheKey = `tag:${tag}`;
  const row = await readCacheRow(env.DB, cacheKey);

  if (row && row.body && nowMs - Number(row.updated_at || 0) < CACHE_TTL_MS) {
    try {
      return {
        ok: true,
        release: applyR2BaseToRelease(JSON.parse(row.body), r2Base),
        cacheStatus: "HIT-D1",
      };
    } catch {
      // fall through
    }
  }

  const upstreamUrl = `https://api.github.com/repos/${repo}/releases/tags/${encodeURIComponent(tag)}`;
  try {
    const resp = await fetchGithubJson(upstreamUrl, row?.etag || "", fetchImpl, githubToken);
    if (resp.status === 304 && row?.body) {
      await writeCacheRow(env.DB, cacheKey, row.body, row.etag || "", nowMs);
      return {
        ok: true,
        release: applyR2BaseToRelease(JSON.parse(row.body), r2Base),
        cacheStatus: "REVALIDATED-304",
      };
    }
    if (resp.status === 404) {
      return { ok: false, status: 404, error: `Release tag not found: ${tag}` };
    }
    if (resp.ok) {
      const rawRel = await resp.json();
      if (!rawRel || rawRel.draft) {
        return { ok: false, status: 404, error: `Release tag not found: ${tag}` };
      }
      const sanitized = sanitizeRelease(rawRel, "");
      const newEtag = resp.headers.get("ETag") || "";
      await writeCacheRow(env.DB, cacheKey, JSON.stringify(sanitized), newEtag, nowMs);
      return {
        ok: true,
        release: applyR2BaseToRelease(sanitized, r2Base),
        cacheStatus: "MISS",
      };
    }
  } catch {
    // fall back to stale cache if available
  }

  if (row && row.body) {
    try {
      return {
        ok: true,
        release: applyR2BaseToRelease(JSON.parse(row.body), r2Base),
        cacheStatus: "STALE-D1",
      };
    } catch {
      // ignore
    }
  }

  return { ok: false, status: 502, error: "Upstream GitHub release tag unavailable" };
}

function normalizeDaysParam(rawDays) {
  const n = Number(rawDays);
  if (n === 7 || n === 30 || n === 90) return n;
  return 30;
}

async function queryGithubDownloads(env, nowMs) {
  const repo = (env.GITHUB_REPO || DEFAULT_GITHUB_REPO).trim();
  try {
    const res = await getCachedReleases(env, nowMs, fetch, { requireDownloadCount: true });
    if (res.ok) {
      return {
        ok: true,
        repo,
        cacheStatus: res.cacheStatus,
        ...summarizeGithubDownloads(res.releases),
      };
    }
    return {
      ok: false,
      repo,
      cacheStatus: "UNAVAILABLE",
      error: res.error || "GitHub releases unavailable",
      releaseCount: 0,
      totalDownloads: 0,
      apkDownloads: 0,
      fpkDownloads: 0,
      otherDownloads: 0,
      byRelease: [],
    };
  } catch (err) {
    return {
      ok: false,
      repo,
      cacheStatus: "ERROR",
      error: err instanceof Error ? err.message : "Failed to fetch GitHub downloads",
      releaseCount: 0,
      totalDownloads: 0,
      apkDownloads: 0,
      fpkDownloads: 0,
      otherDownloads: 0,
      byRelease: [],
    };
  }
}

async function queryCompanionStatsPayload(db, days, now = new Date()) {
  const today = utcDayString(now);
  const yesterday = shiftUtcDay(today, -1);
  const start7 = shiftUtcDay(today, -6);
  const start30 = shiftUtcDay(today, -29);
  const trendStart = shiftUtcDay(today, -(days - 1));

  const emptyTrend = [];
  for (let i = 0; i < days; i++) {
    emptyTrend.push({ day: shiftUtcDay(trendStart, i), dau: 0, newInstalls: 0 });
  }
  const emptyFallback = {
    kpis: {
      todayDau: 0,
      yesterdayDau: 0,
      wau7: 0,
      mau30: 0,
      totalUniqueInstalls: 0,
    },
    dailyTrend: emptyTrend,
    byVersion: [],
    byConnMode: [],
    byDeviceBrand: [],
    byAndroidSdk: [],
    byCarVersion: [],
  };
  if (!db) return emptyFallback;

  try {
    const [
      todayDauRow,
      yesterdayDauRow,
      wau7Row,
      mau30Row,
      totalInstallsRow,
      dauRowsRes,
      newRowsRes,
      verRowsRes,
      connRowsRes,
      brandRowsRes,
      sdkRowsRes,
      carVerRowsRes,
    ] = await Promise.all([
      db.prepare("SELECT COUNT(*) AS c FROM companion_daily_pings WHERE day = ?1").bind(today).first(),
      db.prepare("SELECT COUNT(*) AS c FROM companion_daily_pings WHERE day = ?1").bind(yesterday).first(),
      db.prepare("SELECT COUNT(DISTINCT install_id) AS c FROM companion_daily_pings WHERE day >= ?1").bind(start7).first(),
      db.prepare("SELECT COUNT(DISTINCT install_id) AS c FROM companion_daily_pings WHERE day >= ?1").bind(start30).first(),
      db.prepare("SELECT COUNT(DISTINCT install_id) AS c FROM companion_daily_pings").bind().first(),
      db
        .prepare("SELECT day, COUNT(*) AS dau FROM companion_daily_pings WHERE day >= ?1 GROUP BY day ORDER BY day ASC")
        .bind(trendStart)
        .all(),
      db
        .prepare(
          `SELECT first_day AS day, COUNT(*) AS new_installs
           FROM (SELECT install_id, MIN(day) AS first_day FROM companion_daily_pings GROUP BY install_id HAVING first_day >= ?1)
           GROUP BY first_day`,
        )
        .bind(trendStart)
        .all(),
      db
        .prepare(
          `WITH latest AS (
             SELECT install_id, ver, ROW_NUMBER() OVER (PARTITION BY install_id ORDER BY day DESC) AS rn
             FROM companion_daily_pings WHERE day >= ?1
           )
           SELECT CASE WHEN ver = '' THEN 'unknown' ELSE ver END AS key, COUNT(*) AS count
           FROM latest WHERE rn = 1 GROUP BY key ORDER BY count DESC, key ASC LIMIT 20`,
        )
        .bind(trendStart)
        .all(),
      db
        .prepare(
          `WITH latest AS (
             SELECT install_id, conn_mode, ROW_NUMBER() OVER (PARTITION BY install_id ORDER BY day DESC) AS rn
             FROM companion_daily_pings WHERE day >= ?1
           )
           SELECT CASE WHEN conn_mode = '' THEN 'unknown' ELSE conn_mode END AS key, COUNT(*) AS count
           FROM latest WHERE rn = 1 GROUP BY key ORDER BY count DESC, key ASC`,
        )
        .bind(trendStart)
        .all(),
      db
        .prepare(
          `WITH latest AS (
             SELECT install_id, device_brand, ROW_NUMBER() OVER (PARTITION BY install_id ORDER BY day DESC) AS rn
             FROM companion_daily_pings WHERE day >= ?1
           )
           SELECT CASE WHEN device_brand = '' THEN 'unknown' ELSE device_brand END AS key, COUNT(*) AS count
           FROM latest WHERE rn = 1 GROUP BY key ORDER BY count DESC, key ASC LIMIT 30`,
        )
        .bind(trendStart)
        .all(),
      db
        .prepare(
          `WITH latest AS (
             SELECT install_id, android_sdk, ROW_NUMBER() OVER (PARTITION BY install_id ORDER BY day DESC) AS rn
             FROM companion_daily_pings WHERE day >= ?1
           )
           SELECT android_sdk AS key, COUNT(*) AS count
           FROM latest WHERE rn = 1 GROUP BY key ORDER BY count DESC, key DESC`,
        )
        .bind(trendStart)
        .all(),
      db
        .prepare(
          `WITH latest AS (
             SELECT install_id, car_ver, ROW_NUMBER() OVER (PARTITION BY install_id ORDER BY day DESC) AS rn
             FROM companion_daily_pings WHERE day >= ?1
           )
           SELECT CASE WHEN car_ver = '' THEN 'unpaired' ELSE car_ver END AS key, COUNT(*) AS count
           FROM latest WHERE rn = 1 GROUP BY key ORDER BY count DESC, key ASC LIMIT 20`,
        )
        .bind(trendStart)
        .all(),
    ]);

    const dauMap = new Map((dauRowsRes?.results || []).map((r) => [r.day, Number(r.dau || 0)]));
    const newMap = new Map((newRowsRes?.results || []).map((r) => [r.day, Number(r.new_installs || 0)]));
    const dailyTrend = [];
    for (let i = 0; i < days; i++) {
      const day = shiftUtcDay(trendStart, i);
      dailyTrend.push({
        day,
        dau: dauMap.get(day) || 0,
        newInstalls: newMap.get(day) || 0,
      });
    }

    const normalizeRows = (res, labelFn) =>
      (res?.results || []).map((r) => {
        const key = r.key === null || r.key === undefined ? "" : String(r.key);
        return {
          key,
          label: labelFn ? labelFn(key) : key,
          count: Number(r.count || 0),
        };
      });

    return {
      kpis: {
        todayDau: Number(todayDauRow?.c || 0),
        yesterdayDau: Number(yesterdayDauRow?.c || 0),
        wau7: Number(wau7Row?.c || 0),
        mau30: Number(mau30Row?.c || 0),
        totalUniqueInstalls: Number(totalInstallsRow?.c || 0),
      },
      dailyTrend,
      byVersion: normalizeRows(verRowsRes, (k) => (k === "unknown" ? "未知版本" : k)),
      byConnMode: normalizeRows(connRowsRes, (k) => CONN_MODE_LABELS_ZH[k] || k),
      byDeviceBrand: normalizeRows(brandRowsRes, (k) => (k === "unknown" ? "未知品牌" : k)),
      byAndroidSdk: normalizeRows(sdkRowsRes, (k) => ANDROID_SDK_LABELS[Number(k)] || `Android API ${k}`),
      byCarVersion: normalizeRows(carVerRowsRes, (k) => (k === "unpaired" ? "未配对/未知" : k)),
    };
  } catch {
    return emptyFallback;
  }
}

async function queryStatsPayload(env, daysParam, now = new Date()) {
  const db = env.DB;
  const days = normalizeDaysParam(daysParam);
  const today = utcDayString(now);
  const yesterday = shiftUtcDay(today, -1);
  const start7 = shiftUtcDay(today, -6);
  const start30 = shiftUtcDay(today, -29);
  const trendStart = shiftUtcDay(today, -(days - 1));

  const [
    todayDauRow,
    yesterdayDauRow,
    wau7Row,
    mau30Row,
    totalInstallsRow,
    todayChecksRow,
    dauRowsRes,
    newRowsRes,
    checkRowsRes,
    verRowsRes,
    dilinkRowsRes,
    modelRowsRes,
    sdkRowsRes,
    githubDownloads,
    companion,
  ] = await Promise.all([
    db.prepare("SELECT COUNT(*) AS c FROM daily_pings WHERE day = ?1").bind(today).first(),
    db.prepare("SELECT COUNT(*) AS c FROM daily_pings WHERE day = ?1").bind(yesterday).first(),
    db.prepare("SELECT COUNT(DISTINCT install_id) AS c FROM daily_pings WHERE day >= ?1").bind(start7).first(),
    db.prepare("SELECT COUNT(DISTINCT install_id) AS c FROM daily_pings WHERE day >= ?1").bind(start30).first(),
    db.prepare("SELECT COUNT(DISTINCT install_id) AS c FROM daily_pings").bind().first(),
    db.prepare("SELECT COALESCE(SUM(hits), 0) AS c FROM daily_update_checks WHERE day = ?1").bind(today).first(),
    db
      .prepare("SELECT day, COUNT(*) AS dau FROM daily_pings WHERE day >= ?1 GROUP BY day ORDER BY day ASC")
      .bind(trendStart)
      .all(),
    db
      .prepare(
        `SELECT first_day AS day, COUNT(*) AS new_installs
         FROM (SELECT install_id, MIN(day) AS first_day FROM daily_pings GROUP BY install_id HAVING first_day >= ?1)
         GROUP BY first_day`,
      )
      .bind(trendStart)
      .all(),
    db
      .prepare("SELECT day, COALESCE(SUM(hits), 0) AS hits FROM daily_update_checks WHERE day >= ?1 GROUP BY day")
      .bind(trendStart)
      .all(),
    db
      .prepare(
        `WITH latest AS (
           SELECT install_id, ver, ROW_NUMBER() OVER (PARTITION BY install_id ORDER BY day DESC) AS rn
           FROM daily_pings WHERE day >= ?1
         )
         SELECT CASE WHEN ver = '' THEN 'unknown' ELSE ver END AS key, COUNT(*) AS count
         FROM latest WHERE rn = 1 GROUP BY key ORDER BY count DESC, key ASC LIMIT 20`,
      )
      .bind(trendStart)
      .all(),
    db
      .prepare(
        `WITH latest AS (
           SELECT install_id, dilink_gen, ROW_NUMBER() OVER (PARTITION BY install_id ORDER BY day DESC) AS rn
           FROM daily_pings WHERE day >= ?1
         )
         SELECT CASE WHEN dilink_gen = '' THEN 'unknown' ELSE dilink_gen END AS key, COUNT(*) AS count
         FROM latest WHERE rn = 1 GROUP BY key ORDER BY count DESC, key ASC`,
      )
      .bind(trendStart)
      .all(),
    db
      .prepare(
        `WITH latest AS (
           SELECT install_id, vehicle_model, ROW_NUMBER() OVER (PARTITION BY install_id ORDER BY day DESC) AS rn
           FROM daily_pings WHERE day >= ?1
         )
         SELECT CASE WHEN vehicle_model = '' THEN 'unset' ELSE vehicle_model END AS key, COUNT(*) AS count
         FROM latest WHERE rn = 1 GROUP BY key ORDER BY count DESC, key ASC LIMIT 30`,
      )
      .bind(trendStart)
      .all(),
    db
      .prepare(
        `WITH latest AS (
           SELECT install_id, android_sdk, ROW_NUMBER() OVER (PARTITION BY install_id ORDER BY day DESC) AS rn
           FROM daily_pings WHERE day >= ?1
         )
         SELECT android_sdk AS key, COUNT(*) AS count
         FROM latest WHERE rn = 1 GROUP BY key ORDER BY count DESC, key DESC`,
      )
      .bind(trendStart)
      .all(),
    queryGithubDownloads(env, now.getTime()),
    queryCompanionStatsPayload(db, days, now),
  ]);

  const dauMap = new Map((dauRowsRes?.results || []).map((r) => [r.day, Number(r.dau || 0)]));
  const newMap = new Map((newRowsRes?.results || []).map((r) => [r.day, Number(r.new_installs || 0)]));
  const checkMap = new Map((checkRowsRes?.results || []).map((r) => [r.day, Number(r.hits || 0)]));

  const dailyTrend = [];
  for (let i = 0; i < days; i++) {
    const day = shiftUtcDay(trendStart, i);
    dailyTrend.push({
      day,
      dau: dauMap.get(day) || 0,
      newInstalls: newMap.get(day) || 0,
      updateChecks: checkMap.get(day) || 0,
    });
  }

  const normalizeRows = (res, labelFn) =>
    (res?.results || []).map((r) => {
      const key = r.key === null || r.key === undefined ? "" : String(r.key);
      return {
        key,
        label: labelFn ? labelFn(key) : key,
        count: Number(r.count || 0),
      };
    });

  return {
    generatedAt: now.toISOString(),
    windowDays: days,
    today,
    kpis: {
      todayDau: Number(todayDauRow?.c || 0),
      yesterdayDau: Number(yesterdayDauRow?.c || 0),
      wau7: Number(wau7Row?.c || 0),
      mau30: Number(mau30Row?.c || 0),
      totalUniqueInstalls: Number(totalInstallsRow?.c || 0),
      todayUpdateChecks: Number(todayChecksRow?.c || 0),
    },
    dailyTrend,
    byVersion: normalizeRows(verRowsRes, (k) => (k === "unknown" ? "未知版本" : k)),
    byDilinkGen: normalizeRows(dilinkRowsRes, (k) => DILINK_LABELS_ZH[k] || k),
    byVehicleModel: normalizeRows(modelRowsRes, (k) => VEHICLE_LABELS_ZH[k] || k),
    byAndroidSdk: normalizeRows(sdkRowsRes, (k) => ANDROID_SDK_LABELS[Number(k)] || `Android API ${k}`),
    githubDownloads,
    companion,
  };
}

export function generateLogCode(randomBytesFn) {
  const bytes = new Uint8Array(8);
  if (typeof randomBytesFn === "function") {
    const provided = randomBytesFn(8);
    for (let i = 0; i < 8; i++) bytes[i] = provided[i] & 0xff;
  } else {
    crypto.getRandomValues(bytes);
  }
  let raw = "";
  for (let i = 0; i < 8; i++) {
    raw += CODE_ALPHABET[bytes[i] % CODE_ALPHABET.length];
  }
  return `${raw.slice(0, 4)}-${raw.slice(4, 8)}`;
}

export function normalizeLogCode(raw) {
  if (typeof raw !== "string") return null;
  const cleaned = raw.trim().toUpperCase().replace(/[\s-]+/g, "");
  if (cleaned.length !== 8) return null;
  for (let i = 0; i < cleaned.length; i++) {
    if (!CODE_CHAR_SET.has(cleaned[i])) return null;
  }
  return `${cleaned.slice(0, 4)}-${cleaned.slice(4, 8)}`;
}

export function sanitizeLogHeaders(headers) {
  const get = (name) => {
    if (!headers) return "";
    if (typeof headers.get === "function") return String(headers.get(name) || "").trim();
    const target = name.toLowerCase();
    for (const k of Object.keys(headers)) {
      if (k.toLowerCase() === target) return String(headers[k] || "").trim();
    }
    return "";
  };

  const contentTypeRaw = get("Content-Type").toLowerCase();
  const rawKind = get("X-Overdrive-Kind").toLowerCase();
  let kind = rawKind === "bundle" || rawKind === "single" ? rawKind : "";
  if (!kind) {
    kind = contentTypeRaw.includes("application/zip") ? "bundle" : "single";
  }

  let daemon = get("X-Overdrive-Daemon").toLowerCase();
  if (!daemon) daemon = kind === "bundle" ? "all" : "unknown";
  if (!DAEMON_KEY_RE.test(daemon)) daemon = kind === "bundle" ? "all" : "unknown";

  let appVersion = get("X-Overdrive-Version");
  if (!APP_VERSION_RE.test(appVersion)) {
    appVersion = appVersion.replace(/[^A-Za-z0-9._+ -]/g, "").slice(0, 48).trim();
  }

  let dilinkGen = get("X-Overdrive-Dilink").toLowerCase();
  if (!DILINK_ALLOWLIST.has(dilinkGen)) dilinkGen = "";

  let vehicleModel = get("X-Overdrive-Model").toLowerCase();
  if (!MODEL_RE.test(vehicleModel)) vehicleModel = "";

  let androidSdk = 0;
  const sdkRaw = get("X-Overdrive-Sdk");
  if (sdkRaw) {
    const parsed = Number(sdkRaw);
    if (Number.isFinite(parsed) && Math.trunc(parsed) > 0) {
      androidSdk = Math.min(60, Math.max(21, Math.trunc(parsed)));
    }
  }

  let issueTag = get("X-Overdrive-Issue").toLowerCase();
  if (!ISSUE_TAG_ALLOWLIST.has(issueTag)) issueTag = "";

  let encoding = get("X-Overdrive-Encoding").toLowerCase();
  if (encoding !== "gzip") encoding = "";

  const contentType =
    kind === "bundle"
      ? "application/zip"
      : encoding === "gzip"
        ? "application/octet-stream"
        : "text/plain; charset=utf-8";

  return {
    kind,
    daemon,
    appVersion,
    dilinkGen,
    vehicleModel,
    androidSdk,
    issueTag,
    encoding,
    contentType,
  };
}

export function bytesToBase64(uint8) {
  const bytes = uint8 instanceof Uint8Array ? uint8 : new Uint8Array(uint8);
  const blockSize = 0x8000;
  let binary = "";
  for (let i = 0; i < bytes.length; i += blockSize) {
    const slice = bytes.subarray(i, Math.min(i + blockSize, bytes.length));
    binary += String.fromCharCode.apply(null, slice);
  }
  return btoa(binary);
}

export function base64ToBytes(b64) {
  const binary = atob(String(b64 || ""));
  const out = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    out[i] = binary.charCodeAt(i);
  }
  return out;
}

export const MAX_DECOMPRESSED_LOG_BYTES = 16 * 1024 * 1024;
const MAX_LOGIN_BODY_BYTES = 4096;

async function readBytesWithLimit(request, maxBytes) {
  const contentLengthHeader = request.headers.get("Content-Length");
  if (contentLengthHeader !== null && contentLengthHeader !== "") {
    const contentLength = Number(contentLengthHeader);
    if (Number.isFinite(contentLength) && contentLength > maxBytes) {
      return { ok: false, status: 413 };
    }
  }
  if (!request.body || typeof request.body.getReader !== "function") {
    const buf = new Uint8Array(await request.arrayBuffer());
    if (buf.byteLength > maxBytes) {
      return { ok: false, status: 413 };
    }
    return { ok: true, bytes: buf };
  }
  const reader = request.body.getReader();
  const chunks = [];
  let total = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (!value) continue;
      total += value.byteLength;
      if (total > maxBytes) {
        try { await reader.cancel(); } catch { /* ignore */ }
        return { ok: false, status: 413 };
      }
      chunks.push(value);
    }
  } finally {
    try { reader.releaseLock(); } catch { /* ignore */ }
  }
  const out = new Uint8Array(total);
  let pos = 0;
  for (const chunk of chunks) {
    out.set(chunk, pos);
    pos += chunk.byteLength;
  }
  return { ok: true, bytes: out };
}

async function readTextWithLimit(request, maxBytes) {
  const res = await readBytesWithLimit(request, maxBytes);
  if (!res.ok) return res;
  return { ok: true, text: new TextDecoder().decode(res.bytes) };
}

function hasZipEndOfCentralDirectory(arr) {
  if (arr.byteLength < 22) return false;
  const searchStart = Math.max(0, arr.byteLength - 65557);
  for (let i = arr.byteLength - 22; i >= searchStart; i--) {
    if (
      arr[i] === 0x50 &&
      arr[i + 1] === 0x4b &&
      arr[i + 2] === 0x05 &&
      arr[i + 3] === 0x06
    ) {
      return true;
    }
  }
  return false;
}

export function validateLogPayload(bytes, kind, encoding, contentType = "") {
  const arr = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes || 0);
  if (arr.byteLength === 0) {
    return { ok: false, status: 400, error: "Empty log payload" };
  }
  if (arr.byteLength > MAX_LOG_UPLOAD_BYTES) {
    return { ok: false, status: 413, error: "Log payload exceeds 2 MiB limit" };
  }
  const ct = String(contentType || "").toLowerCase();
  if (kind === "bundle" || ct.includes("application/zip")) {
    const isZipHeader =
      arr.byteLength >= 4 &&
      arr[0] === 0x50 &&
      arr[1] === 0x4b &&
      arr[2] === 0x03 &&
      arr[3] === 0x04;
    if (!isZipHeader || !hasZipEndOfCentralDirectory(arr)) {
      return { ok: false, status: 400, error: "Invalid ZIP bundle header" };
    }
  } else if (encoding === "gzip") {
    const isGzip = arr.byteLength >= 2 && arr[0] === 0x1f && arr[1] === 0x8b;
    if (!isGzip) {
      return { ok: false, status: 400, error: "Invalid GZIP header" };
    }
  }
  return { ok: true };
}

async function pruneExpiredLogs(db, nowMs) {
  if (!db) return;
  try {
    await db
      .prepare(
        "DELETE FROM support_log_chunks WHERE code IN (SELECT code FROM support_logs WHERE expires_at <= ?1)",
      )
      .bind(nowMs)
      .run();
    await db.prepare("DELETE FROM support_logs WHERE expires_at <= ?1").bind(nowMs).run();
  } catch {
    // Best-effort cleanup
  }
}

async function enforceStoredLogCap(db) {
  if (!db) return;
  try {
    const row = await db.prepare("SELECT COUNT(*) AS c FROM support_logs").bind().first();
    const total = Number(row?.c || 0);
    if (total <= MAX_STORED_LOGS) return;
    const excess = total - MAX_STORED_LOGS;
    const oldest = await db
      .prepare("SELECT code FROM support_logs ORDER BY created_at ASC LIMIT ?1")
      .bind(excess)
      .all();
    for (const item of oldest?.results || []) {
      if (!item?.code) continue;
      await db.prepare("DELETE FROM support_log_chunks WHERE code = ?1").bind(item.code).run();
      await db.prepare("DELETE FROM support_logs WHERE code = ?1").bind(item.code).run();
    }
  } catch {
    // Best-effort cap enforcement
  }
}

function formatSupportLogRow(row) {
  const vehicleKey = row.vehicle_model || "";
  const dilinkKey = row.dilink_gen || "";
  const issueKey = row.issue_tag || "";
  const sdkNum = Number(row.android_sdk || 0);
  return {
    code: row.code,
    kind: row.kind || "bundle",
    daemon: row.daemon || "all",
    appVersion: row.app_version || "",
    dilinkGen: dilinkKey,
    dilinkLabel: dilinkKey ? DILINK_LABELS_ZH[dilinkKey] || dilinkKey : "—",
    vehicleModel: vehicleKey,
    vehicleLabel: vehicleKey ? VEHICLE_LABELS_ZH[vehicleKey] || vehicleKey : "—",
    androidSdk: sdkNum,
    androidLabel: sdkNum > 0 ? ANDROID_SDK_LABELS[sdkNum] || `API ${sdkNum}` : "—",
    issueTag: issueKey,
    issueLabel: ISSUE_LABELS_ZH[issueKey] || issueKey || "未选择",
    contentType: row.content_type || "application/zip",
    contentEncoding: row.content_encoding || "",
    byteSize: Number(row.byte_size || 0),
    chunkCount: Number(row.chunk_count || 0),
    createdAt: Number(row.created_at || 0),
    expiresAt: Number(row.expires_at || 0),
  };
}

function safeNextPath(rawNext) {
  return rawNext === "/logs" ? "/logs" : "/stats";
}

function renderLoginHtml(errorMessage = "", nextPath = "/stats") {
  const target = safeNextPath(nextPath);
  const titleText = target === "/logs" ? "OverDrive 诊断日志 — 登录" : "OverDrive 装车统计 — 登录";
  const headingText = target === "/logs" ? "OverDrive 诊断日志管理" : "OverDrive 装车统计看板";
  const descText =
    target === "/logs"
      ? "请输入管理员访问令牌（ADMIN_TOKEN）以检索和下载脱敏诊断包。"
      : "请输入管理员访问令牌（ADMIN_TOKEN）以查看聚合统计数据。";
  const btnText = target === "/logs" ? "登录日志台" : "登录看板";
  const errBanner = errorMessage
    ? `<div class="err">${errorMessage}</div>`
    : "";
  return `<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="UTF-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
  <meta name="robots" content="noindex,nofollow" />
  <title>${titleText}</title>
  <style>
    :root {
      color-scheme: light dark;
      --bg: #f5f7f9; --card: #ffffff; --text: #111827; --muted: #6b7280;
      --border: #e5e7eb; --primary: #00876c; --err-bg: #fef2f2; --err-fg: #b91c1c;
    }
    @media (prefers-color-scheme: dark) {
      :root {
        --bg: #0b1116; --card: #131c24; --text: #f3f4f6; --muted: #9ca3af;
        --border: #243240; --primary: #10b981; --err-bg: #3b1219; --err-fg: #fca5a5;
      }
    }
    * { box-sizing: border-box; }
    body {
      margin: 0; min-height: 100vh; display: grid; place-items: center; padding: 20px;
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Microsoft YaHei", sans-serif;
      background: var(--bg); color: var(--text);
    }
    .box {
      width: 100%; max-width: 380px; background: var(--card); border: 1px solid var(--border);
      border-radius: 16px; padding: 28px; box-shadow: 0 12px 32px rgba(0,0,0,0.08);
    }
    h1 { margin: 0 0 8px; font-size: 20px; }
    p { margin: 0 0 18px; font-size: 13px; color: var(--muted); line-height: 1.5; }
    .err {
      margin-bottom: 14px; padding: 10px 12px; border-radius: 10px; font-size: 13px;
      background: var(--err-bg); color: var(--err-fg);
    }
    input[type="password"] {
      width: 100%; padding: 11px 13px; border-radius: 10px; border: 1px solid var(--border);
      background: transparent; color: var(--text); font-size: 14px; margin-bottom: 14px;
    }
    button {
      width: 100%; padding: 11px 16px; border: 0; border-radius: 10px; cursor: pointer;
      background: var(--primary); color: #fff; font-size: 14px; font-weight: 600;
    }
  </style>
</head>
<body>
  <form class="box" method="POST" action="/stats/login">
    <h1>${headingText}</h1>
    <p>${descText}</p>
    ${errBanner}
    <input type="hidden" name="next" value="${target}" />
    <input type="password" name="token" placeholder="粘贴 ADMIN_TOKEN" autocomplete="current-password" required autofocus />
    <button type="submit">${btnText}</button>
  </form>
</body>
</html>`;
}

export function renderLogsHtml() {
  return `<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="UTF-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
  <meta name="robots" content="noindex,nofollow" />
  <title>OverDrive 诊断日志管理</title>
  <style>
    :root {
      color-scheme: light dark;
      --bg: #f4f6f8; --card: #ffffff; --text: #111827; --muted: #6b7280;
      --border: #e5e7eb; --primary: #00876c; --accent: #3b82f6; --danger: #dc2626;
      --code-bg: #eef2f6;
    }
    @media (prefers-color-scheme: dark) {
      :root {
        --bg: #0b1116; --card: #131c24; --text: #f3f4f6; --muted: #9ca3af;
        --border: #23303d; --primary: #10b981; --accent: #60a5fa; --danger: #f87171;
        --code-bg: #1c2834;
      }
    }
    * { box-sizing: border-box; }
    body {
      margin: 0; padding: 24px 16px 40px; background: var(--bg); color: var(--text);
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Microsoft YaHei", sans-serif;
    }
    .wrap { max-width: 1120px; margin: 0 auto; }
    header {
      display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 12px;
      margin-bottom: 18px;
    }
    h1 { margin: 0; font-size: 22px; }
    .sub { margin: 4px 0 0; font-size: 13px; color: var(--muted); }
    .actions { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
    .btn {
      padding: 7px 13px; border-radius: 9px; border: 1px solid var(--border);
      background: var(--card); color: var(--text); font-size: 13px; cursor: pointer;
      text-decoration: none; display: inline-flex; align-items: center;
    }
    .btn-primary { background: var(--primary); border-color: var(--primary); color: #fff; font-weight: 600; }
    .btn-danger { color: var(--danger); }
    .btn-sm { padding: 5px 10px; font-size: 12px; }
    .card {
      background: var(--card); border: 1px solid var(--border); border-radius: 14px;
      padding: 16px 18px; margin-bottom: 16px;
    }
    .search-row { display: flex; flex-wrap: wrap; gap: 10px; align-items: center; }
    .search-row input {
      flex: 1; min-width: 200px; padding: 9px 12px; border-radius: 9px;
      border: 1px solid var(--border); background: transparent; color: var(--text);
      font-size: 14px; font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
      letter-spacing: 0.06em; text-transform: uppercase;
    }
    .msg { margin-top: 10px; font-size: 13px; color: var(--muted); min-height: 18px; }
    .table-wrap { overflow-x: auto; }
    table { width: 100%; border-collapse: collapse; font-size: 13px; }
    th, td { text-align: left; padding: 10px 8px; border-bottom: 1px solid var(--border); white-space: nowrap; }
    th { font-size: 12px; color: var(--muted); font-weight: 600; }
    tr:last-child td { border-bottom: 0; }
    .code-pill {
      display: inline-block; padding: 3px 8px; border-radius: 7px;
      background: var(--code-bg); font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
      font-weight: 700; letter-spacing: 0.05em;
    }
    .empty { font-size: 13px; color: var(--muted); padding: 20px 0; text-align: center; }
    footer {
      margin-top: 18px; padding: 12px 16px; border-radius: 12px; border: 1px solid var(--border);
      background: var(--card); font-size: 12px; color: var(--muted);
      display: flex; flex-wrap: wrap; justify-content: space-between; gap: 8px;
    }
  </style>
</head>
<body>
  <div class="wrap">
    <header>
      <div>
        <h1>OverDrive 诊断日志管理</h1>
        <p class="sub" id="metaLine">7 天自动过期 · 仅管理员可检索下载</p>
      </div>
      <div class="actions">
        <a class="btn" href="/stats">装车统计</a>
        <button class="btn" type="button" onclick="loadLogs()">刷新列表</button>
        <form method="POST" action="/stats/logout" style="margin:0">
          <button class="btn" type="submit">退出登录</button>
        </form>
      </div>
    </header>

    <section class="card">
      <form class="search-row" onsubmit="event.preventDefault(); lookupAndDownload(false);">
        <input id="codeInput" type="text" placeholder="输入或粘贴 8 位提取码，如 7F3K-9QX2" maxlength="16" />
        <button class="btn btn-primary" type="submit">检索</button>
        <button class="btn" type="button" onclick="lookupAndDownload(true)">直接下载</button>
        <button class="btn" type="button" onclick="document.getElementById('codeInput').value=''; loadLogs();">显示全部</button>
      </form>
      <div class="msg" id="msgLine">支持大小写与无连字符粘贴（如 7f3k9qx2）。</div>
    </section>

    <section class="card">
      <div class="table-wrap">
        <table>
          <thead>
            <tr>
              <th>提取码</th>
              <th>类型 / 进程</th>
              <th>现象标签</th>
              <th>车型</th>
              <th>DiLink / 系统</th>
              <th>版本</th>
              <th>大小</th>
              <th>上传时间 (UTC+8)</th>
              <th>剩余有效</th>
              <th>操作</th>
            </tr>
          </thead>
          <tbody id="logsBody">
            <tr><td colspan="10" class="empty">正在加载…</td></tr>
          </tbody>
        </table>
      </div>
    </section>

    <footer>
      <span>零 IP 存储 · 端侧已脱敏 · D1 分片自动过期销毁</span>
      <span>overdrive.komes2018.cloud</span>
    </footer>
  </div>

  <script>
    function esc(s) {
      return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) {
        return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
      });
    }
    function fmtSize(n) {
      n = Number(n || 0);
      if (n < 1024) return n + ' B';
      if (n < 1024 * 1024) return (n / 1024).toFixed(1) + ' KB';
      return (n / (1024 * 1024)).toFixed(2) + ' MB';
    }
    function fmtTime(ms) {
      if (!ms) return '—';
      var pad = function (v) { return String(v).padStart(2, '0'); };
      var bj = new Date(Number(ms) + 8 * 3600 * 1000);
      return bj.getUTCFullYear() + '-' + pad(bj.getUTCMonth() + 1) + '-' + pad(bj.getUTCDate()) +
        ' ' + pad(bj.getUTCHours()) + ':' + pad(bj.getUTCMinutes());
    }
    function fmtRemain(expMs) {
      var diff = Number(expMs || 0) - Date.now();
      if (diff <= 0) return '即将过期';
      var hours = Math.floor(diff / 3600000);
      if (hours >= 24) return Math.floor(hours / 24) + ' 天 ' + (hours % 24) + ' 小时';
      if (hours >= 1) return hours + ' 小时';
      return Math.max(1, Math.floor(diff / 60000)) + ' 分钟';
    }
    function renderRows(logs) {
      var tbody = document.getElementById('logsBody');
      if (!logs || !logs.length) {
        tbody.innerHTML = '<tr><td colspan="10" class="empty">暂无匹配的诊断包</td></tr>';
        return;
      }
      tbody.innerHTML = logs.map(function (r) {
        var kindText = r.kind === 'bundle'
          ? (r.daemon === 'companion-car' ? 'App+车机合包' : (r.daemon === 'companion' ? 'App 诊断包' : '车机整包 ZIP'))
          : ('单日志 · ' + r.daemon);
        return '<tr>' +
          '<td><span class="code-pill">' + esc(r.code) + '</span></td>' +
          '<td>' + esc(kindText) + '</td>' +
          '<td>' + esc(r.issueLabel || '未选择') + '</td>' +
          '<td>' + esc(r.vehicleLabel || '—') + '</td>' +
          '<td>' + esc((r.dilinkLabel || '—') + (r.androidSdk ? ' / API ' + r.androidSdk : '')) + '</td>' +
          '<td>' + esc(r.appVersion || '—') + '</td>' +
          '<td>' + esc(fmtSize(r.byteSize)) + '</td>' +
          '<td>' + esc(fmtTime(r.createdAt)) + '</td>' +
          '<td>' + esc(fmtRemain(r.expiresAt)) + '</td>' +
          '<td>' +
            '<a class="btn btn-primary btn-sm" href="/api/logs/' + encodeURIComponent(r.code) + '/download">下载</a> ' +
            '<button class="btn btn-danger btn-sm" type="button" onclick="deleteLog(\\'' + esc(r.code) + '\\')">删除</button>' +
          '</td>' +
        '</tr>';
      }).join('');
    }
    async function loadLogs(code) {
      var url = code ? '/api/logs?code=' + encodeURIComponent(code) : '/api/logs';
      var resp = await fetch(url, { cache: 'no-store' });
      if (resp.status === 401) { location.reload(); return; }
      var data = await resp.json();
      if (!resp.ok) {
        document.getElementById('msgLine').textContent = data.error || ('查询失败 HTTP ' + resp.status);
        renderRows([]);
        return;
      }
      document.getElementById('metaLine').textContent = '共 ' + (data.logs ? data.logs.length : 0) + ' 条有效记录 · 7 天自动过期';
      document.getElementById('msgLine').textContent = code ? ('已筛选提取码：' + (data.logs[0]?.code || code)) : '显示最近上传的有效诊断包。';
      renderRows(data.logs || []);
    }
    async function lookupAndDownload(directDownload) {
      var raw = document.getElementById('codeInput').value.trim();
      if (!raw) { loadLogs(); return; }
      var resp = await fetch('/api/logs?code=' + encodeURIComponent(raw), { cache: 'no-store' });
      if (resp.status === 401) { location.reload(); return; }
      var data = await resp.json();
      if (!resp.ok) {
        document.getElementById('msgLine').textContent = data.error || '提取码格式无效';
        renderRows([]);
        return;
      }
      var logs = data.logs || [];
      renderRows(logs);
      if (!logs.length) {
        document.getElementById('msgLine').textContent = '未找到该提取码（可能已过期或已删除）。';
        return;
      }
      document.getElementById('msgLine').textContent = '已找到：' + logs[0].code;
      if (directDownload) {
        location.href = '/api/logs/' + encodeURIComponent(logs[0].code) + '/download';
      }
    }
    async function deleteLog(code) {
      if (!confirm('确认删除诊断包 ' + code + ' ？')) return;
      var resp = await fetch('/api/logs/' + encodeURIComponent(code), { method: 'DELETE', cache: 'no-store' });
      if (resp.status === 401) { location.reload(); return; }
      var data = await resp.json();
      document.getElementById('msgLine').textContent = data.ok ? ('已删除 ' + code) : (data.error || '删除失败');
      loadLogs();
    }
    loadLogs();
  </script>
</body>
</html>`;
}

export function renderDashboardHtml() {
  return `<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="UTF-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
  <meta name="robots" content="noindex,nofollow" />
  <title>OverDrive 国内版装车与活跃统计看板</title>
  <style>
    :root {
      color-scheme: light dark;
      --bg: #f4f6f8; --card: #ffffff; --text: #111827; --muted: #6b7280;
      --border: #e5e7eb; --primary: #00876c; --accent: #3b82f6; --bar-bg: #e5e7eb;
    }
    @media (prefers-color-scheme: dark) {
      :root {
        --bg: #0b1116; --card: #131c24; --text: #f3f4f6; --muted: #9ca3af;
        --border: #23303d; --primary: #10b981; --accent: #60a5fa; --bar-bg: #1f2d3a;
      }
    }
    * { box-sizing: border-box; }
    body {
      margin: 0; padding: 24px 16px 40px; background: var(--bg); color: var(--text);
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Microsoft YaHei", sans-serif;
    }
    .wrap { max-width: 1100px; margin: 0 auto; }
    header {
      display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 12px;
      margin-bottom: 20px;
    }
    h1 { margin: 0; font-size: 22px; }
    .sub { margin: 4px 0 0; font-size: 13px; color: var(--muted); }
    .actions { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
    .btn {
      padding: 7px 13px; border-radius: 9px; border: 1px solid var(--border);
      background: var(--card); color: var(--text); font-size: 13px; cursor: pointer;
    }
    .btn.active { background: var(--primary); border-color: var(--primary); color: #fff; font-weight: 600; }
    .kpis {
      display: grid; grid-template-columns: repeat(auto-fit, minmax(160px, 1fr)); gap: 12px;
      margin-bottom: 18px;
    }
    .card {
      background: var(--card); border: 1px solid var(--border); border-radius: 14px; padding: 16px 18px;
    }
    .kpi-label { font-size: 12px; color: var(--muted); margin-bottom: 6px; }
    .kpi-val { font-size: 28px; font-weight: 700; letter-spacing: -0.02em; }
    .kpi-sub { font-size: 12px; color: var(--muted); margin-top: 4px; }
    .chart-card { margin-bottom: 18px; }
    .card-head {
      display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px;
      gap: 8px; flex-wrap: wrap;
    }
    .card-title { font-size: 15px; font-weight: 600; margin: 0; }
    .legend { display: flex; gap: 14px; font-size: 12px; color: var(--muted); }
    .dot { display: inline-block; width: 9px; height: 9px; border-radius: 50%; margin-right: 5px; }
    svg.trend { width: 100%; height: 220px; display: block; overflow: visible; }
    .grid-2 { display: grid; grid-template-columns: repeat(auto-fit, minmax(310px, 1fr)); gap: 14px; }
    .bar-list { display: flex; flex-direction: column; gap: 10px; }
    .bar-row { font-size: 13px; }
    .bar-meta { display: flex; justify-content: space-between; margin-bottom: 4px; gap: 8px; }
    .bar-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
    .bar-count { color: var(--muted); font-variant-numeric: tabular-nums; flex-shrink: 0; }
    .bar-track { height: 8px; border-radius: 999px; background: var(--bar-bg); overflow: hidden; }
    .bar-fill { height: 100%; border-radius: 999px; background: var(--primary); }
    .view-tabs {
      display: inline-flex; gap: 6px; padding: 4px; border-radius: 12px;
      background: var(--card); border: 1px solid var(--border); margin-bottom: 16px;
    }
    .tab-btn {
      padding: 7px 15px; border-radius: 9px; border: 0; background: transparent;
      color: var(--muted); font-size: 13px; font-weight: 600; cursor: pointer;
    }
    .tab-btn.active { background: var(--primary); color: #fff; }
    .hidden { display: none; }
    .empty { font-size: 13px; color: var(--muted); padding: 14px 0; }
    footer {
      margin-top: 22px; padding: 14px 16px; border-radius: 12px; border: 1px solid var(--border);
      background: var(--card); font-size: 12px; color: var(--muted);
      display: flex; flex-wrap: wrap; justify-content: space-between; gap: 8px;
    }
  </style>
</head>
<body>
  <div class="wrap">
    <header>
      <div>
        <h1>OverDrive 国内版装车统计看板</h1>
        <p class="sub" id="metaLine">正在加载统计数据…</p>
      </div>
      <div class="actions">
        <button class="btn" data-days="7" onclick="setDays(7)">近 7 天</button>
        <button class="btn active" data-days="30" onclick="setDays(30)">近 30 天</button>
        <button class="btn" data-days="90" onclick="setDays(90)">近 90 天</button>
        <a class="btn" href="/logs" style="text-decoration:none">诊断日志</a>
        <button class="btn" onclick="loadStats()">刷新</button>
        <form method="POST" action="/stats/logout" style="margin:0">
          <button class="btn" type="submit">退出登录</button>
        </form>
      </div>
    </header>

    <div class="view-tabs" role="tablist">
      <button class="tab-btn active" id="tabCar" type="button" onclick="setView('car')">车机端 (OverDrive)</button>
      <button class="tab-btn" id="tabCompanion" type="button" onclick="setView('companion')">手机伴侣 App</button>
    </div>

    <div id="panelCar">
    <section class="kpis">
      <div class="card"><div class="kpi-label">今日日活 (DAU)</div><div class="kpi-val" id="kToday">—</div><div class="kpi-sub" id="kYesterday">昨日: —</div></div>
      <div class="card"><div class="kpi-label">7 日活跃 (WAU)</div><div class="kpi-val" id="kWau">—</div><div class="kpi-sub">近 7 天去重安装</div></div>
      <div class="card"><div class="kpi-label">30 日月活 (MAU)</div><div class="kpi-val" id="kMau">—</div><div class="kpi-sub">近 30 天去重安装</div></div>
      <div class="card"><div class="kpi-label">累计装车 (去重)</div><div class="kpi-val" id="kTotal">—</div><div class="kpi-sub">历史去重匿名 ID</div></div>
      <div class="card"><div class="kpi-label">今日更新检查</div><div class="kpi-val" id="kChecks">—</div><div class="kpi-sub">代理清单请求次数</div></div>
      <div class="card"><div class="kpi-label">GitHub 累计下载</div><div class="kpi-val" id="kGhDl">—</div><div class="kpi-sub" id="kGhSub">APK — · 飞牛 —</div></div>
    </section>

    <section class="card chart-card">
      <div class="card-head">
        <h2 class="card-title">每日活跃与新增趋势 (UTC)</h2>
        <div class="legend">
          <span><i class="dot" style="background:var(--primary)"></i>日活 (DAU)</span>
          <span><i class="dot" style="background:var(--accent)"></i>当日新增</span>
        </div>
      </div>
      <svg class="trend" id="trendSvg" viewBox="0 0 800 220" preserveAspectRatio="none"></svg>
    </section>

    <section class="grid-2">
      <div class="card"><div class="card-head"><h2 class="card-title">应用版本分布</h2></div><div id="listVer" class="bar-list"></div></div>
      <div class="card"><div class="card-head"><h2 class="card-title">DiLink 车机代际分布</h2></div><div id="listDilink" class="bar-list"></div></div>
      <div class="card"><div class="card-head"><h2 class="card-title">比亚迪车型分布</h2></div><div id="listModel" class="bar-list"></div></div>
      <div class="card"><div class="card-head"><h2 class="card-title">Android 系统版本分布</h2></div><div id="listSdk" class="bar-list"></div></div>
    </section>

    <section class="card" style="margin-top:14px">
      <div class="card-head">
        <h2 class="card-title">GitHub Releases 各版本下载统计</h2>
        <div style="display:flex;align-items:center;gap:10px;flex-wrap:wrap">
          <span class="legend" id="ghMeta">仅统计 GitHub 拉取，不含夸克网盘</span>
          <button class="btn" id="btnGhToggle" style="display:none;padding:4px 10px;font-size:12px" onclick="toggleGhAll()">展开全部</button>
        </div>
      </div>
      <div id="listGh" class="bar-list"></div>
    </section>
    </div>

    <div id="panelCompanion" class="hidden">
    <section class="kpis">
      <div class="card"><div class="kpi-label">今日日活 (DAU)</div><div class="kpi-val" id="ckToday">—</div><div class="kpi-sub" id="ckYesterday">昨日: —</div></div>
      <div class="card"><div class="kpi-label">7 日活跃 (WAU)</div><div class="kpi-val" id="ckWau">—</div><div class="kpi-sub">近 7 天去重安装</div></div>
      <div class="card"><div class="kpi-label">30 日月活 (MAU)</div><div class="kpi-val" id="ckMau">—</div><div class="kpi-sub">近 30 天去重安装</div></div>
      <div class="card"><div class="kpi-label">累计用户 (去重)</div><div class="kpi-val" id="ckTotal">—</div><div class="kpi-sub">历史去重匿名 ID</div></div>
    </section>

    <section class="card chart-card">
      <div class="card-head">
        <h2 class="card-title">手机伴侣 App 每日活跃与新增趋势 (UTC)</h2>
        <div class="legend">
          <span><i class="dot" style="background:var(--primary)"></i>日活 (DAU)</span>
          <span><i class="dot" style="background:var(--accent)"></i>当日新增</span>
        </div>
      </div>
      <svg class="trend" id="cTrendSvg" viewBox="0 0 800 220" preserveAspectRatio="none"></svg>
    </section>

    <section class="grid-2">
      <div class="card"><div class="card-head"><h2 class="card-title">App 版本分布</h2></div><div id="cListVer" class="bar-list"></div></div>
      <div class="card"><div class="card-head"><h2 class="card-title">连接模式分布</h2></div><div id="cListConn" class="bar-list"></div></div>
      <div class="card"><div class="card-head"><h2 class="card-title">手机品牌分布</h2></div><div id="cListBrand" class="bar-list"></div></div>
      <div class="card"><div class="card-head"><h2 class="card-title">Android 系统版本分布</h2></div><div id="cListSdk" class="bar-list"></div></div>
      <div class="card"><div class="card-head"><h2 class="card-title">配对车机端版本分布</h2></div><div id="cListCarVer" class="bar-list"></div></div>
    </section>
    </div>

    <footer>
      <span>零 PII · 仅统计 180 天轮换随机 ID 与低基数适配元数据，不存 IP / VIN / 位置</span>
      <span id="footUpdated">overdrive.komes2018.cloud</span>
    </footer>
  </div>

  <script>
    let currentDays = 30;
    let showAllGhReleases = false;
    let lastGithubDownloads = null;
    function esc(s) {
      return String(s).replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
    }
    function formatFetchTime(iso) {
      if (!iso) return '—';
      const dt = new Date(iso);
      if (Number.isNaN(dt.getTime())) return String(iso);
      const pad = (n) => String(n).padStart(2, '0');
      const bj = new Date(dt.getTime() + 8 * 3600 * 1000);
      return bj.getUTCFullYear() + '-' + pad(bj.getUTCMonth() + 1) + '-' + pad(bj.getUTCDate()) +
        ' ' + pad(bj.getUTCHours()) + ':' + pad(bj.getUTCMinutes()) + ':' + pad(bj.getUTCSeconds()) + ' (UTC+8)';
    }
    function setView(view) {
      const isCompanion = view === 'companion';
      document.getElementById('tabCar').classList.toggle('active', !isCompanion);
      document.getElementById('tabCompanion').classList.toggle('active', isCompanion);
      document.getElementById('panelCar').classList.toggle('hidden', isCompanion);
      document.getElementById('panelCompanion').classList.toggle('hidden', !isCompanion);
    }
    function setDays(d) {
      currentDays = d;
      document.querySelectorAll('[data-days]').forEach((b) => {
        b.classList.toggle('active', Number(b.dataset.days) === d);
      });
      loadStats();
    }
    function renderBars(elId, rows) {
      const el = document.getElementById(elId);
      if (!rows || rows.length === 0) {
        el.innerHTML = '<div class="empty">暂无数据</div>';
        return;
      }
      const total = rows.reduce((s, r) => s + Number(r.count || 0), 0) || 1;
      const max = Math.max(...rows.map((r) => Number(r.count || 0)), 1);
      el.innerHTML = rows.map((r) => {
        const pct = Math.round((Number(r.count) / total) * 100);
        const w = Math.max(2, Math.round((Number(r.count) / max) * 100));
        return '<div class="bar-row">' +
          '<div class="bar-meta"><span class="bar-name">' + esc(r.label || r.key) + '</span>' +
          '<span class="bar-count">' + r.count + ' (' + pct + '%)</span></div>' +
          '<div class="bar-track"><div class="bar-fill" style="width:' + w + '%"></div></div>' +
        '</div>';
      }).join('');
    }
    function renderTrendToSvg(svgId, series) {
      const svg = document.getElementById(svgId);
      if (!svg) return;
      if (!series || series.length === 0) { svg.innerHTML = ''; return; }
      const W = 800, H = 220, padL = 34, padR = 12, padT = 14, padB = 26;
      const plotW = W - padL - padR, plotH = H - padT - padB;
      const maxV = Math.max(1, ...series.map((p) => Math.max(p.dau, p.newInstalls)));
      const x = (i) => padL + (series.length === 1 ? plotW / 2 : (i / (series.length - 1)) * plotW);
      const y = (v) => padT + plotH - (v / maxV) * plotH;
      const dauPts = series.map((p, i) => x(i).toFixed(1) + ',' + y(p.dau).toFixed(1)).join(' ');
      const newPts = series.map((p, i) => x(i).toFixed(1) + ',' + y(p.newInstalls).toFixed(1)).join(' ');
      const firstDay = series[0].day.slice(5);
      const midDay = series[Math.floor(series.length / 2)].day.slice(5);
      const lastDay = series[series.length - 1].day.slice(5);
      svg.innerHTML =
        '<line x1="' + padL + '" y1="' + (padT + plotH) + '" x2="' + (W - padR) + '" y2="' + (padT + plotH) + '" stroke="var(--border)" />' +
        '<line x1="' + padL + '" y1="' + padT + '" x2="' + (W - padR) + '" y2="' + padT + '" stroke="var(--border)" stroke-dasharray="4 4" />' +
        '<text x="4" y="' + (padT + 9) + '" fill="var(--muted)" font-size="11">' + maxV + '</text>' +
        '<text x="4" y="' + (padT + plotH) + '" fill="var(--muted)" font-size="11">0</text>' +
        '<text x="' + padL + '" y="' + (H - 6) + '" fill="var(--muted)" font-size="11">' + esc(firstDay) + '</text>' +
        '<text x="' + (padL + plotW / 2 - 16) + '" y="' + (H - 6) + '" fill="var(--muted)" font-size="11">' + esc(midDay) + '</text>' +
        '<text x="' + (W - padR - 36) + '" y="' + (H - 6) + '" fill="var(--muted)" font-size="11">' + esc(lastDay) + '</text>' +
        '<polyline fill="none" stroke="var(--primary)" stroke-width="2.5" points="' + dauPts + '" />' +
        '<polyline fill="none" stroke="var(--accent)" stroke-width="2" stroke-dasharray="5 3" points="' + newPts + '" />';
    }
    function renderTrend(series) {
      renderTrendToSvg('trendSvg', series);
    }
    function toggleGhAll() {
      showAllGhReleases = !showAllGhReleases;
      renderGithubDownloads(lastGithubDownloads);
    }
    function renderGithubDownloads(gh) {
      lastGithubDownloads = gh;
      const valEl = document.getElementById('kGhDl');
      const subEl = document.getElementById('kGhSub');
      const metaEl = document.getElementById('ghMeta');
      const listEl = document.getElementById('listGh');
      const btnEl = document.getElementById('btnGhToggle');
      if (!gh || !gh.ok) {
        valEl.textContent = '—';
        subEl.textContent = '暂无法读取 GitHub';
        metaEl.textContent = '暂无法获取 GitHub Releases 数据';
        listEl.innerHTML = '<div class="empty">暂无 GitHub 下载统计</div>';
        btnEl.style.display = 'none';
        return;
      }
      valEl.textContent = gh.totalDownloads;
      subEl.textContent = 'APK ' + gh.apkDownloads + ' · 飞牛 ' + gh.fpkDownloads;
      metaEl.textContent = gh.repo + ' · ' + gh.releaseCount + ' 个版本（不含夸克网盘 · ' + gh.cacheStatus + '）';
      const rows = gh.byRelease || [];
      if (rows.length === 0) {
        listEl.innerHTML = '<div class="empty">暂无版本数据</div>';
        btnEl.style.display = 'none';
        return;
      }
      const limit = 12;
      if (rows.length > limit) {
        btnEl.style.display = '';
        btnEl.textContent = showAllGhReleases ? '收起（仅显示最近 12 个）' : '展开全部 (' + rows.length + ')';
      } else {
        btnEl.style.display = 'none';
      }
      const visible = showAllGhReleases ? rows : rows.slice(0, limit);
      const total = gh.totalDownloads || 1;
      const max = Math.max(...rows.map((r) => Number(r.downloads || 0)), 1);
      listEl.innerHTML = visible.map((r) => {
        const dl = Number(r.downloads || 0);
        const pct = Math.round((dl / total) * 100);
        const w = dl === 0 ? 0 : Math.max(2, Math.round((dl / max) * 100));
        const kindTag = r.kind === 'fpk' ? '[飞牛 FPK] ' : r.kind === 'apk' ? '[APK] ' : '';
        const dateTag = r.publishedAt ? ' · ' + r.publishedAt.slice(0, 10) : '';
        return '<div class="bar-row">' +
          '<div class="bar-meta"><span class="bar-name">' + esc(kindTag + (r.tag || r.name) + dateTag) + '</span>' +
          '<span class="bar-count">' + dl + ' 次 (' + pct + '%)</span></div>' +
          '<div class="bar-track"><div class="bar-fill" style="width:' + w + '%;background:' + (r.kind === 'fpk' ? 'var(--accent)' : 'var(--primary)') + '"></div></div>' +
        '</div>';
      }).join('');
    }
    async function loadStats() {
      const resp = await fetch('/api/stats?days=' + currentDays, { cache: 'no-store' });
      if (resp.status === 401) { location.reload(); return; }
      const d = await resp.json();
      document.getElementById('kToday').textContent = d.kpis.todayDau;
      document.getElementById('kYesterday').textContent = '昨日: ' + d.kpis.yesterdayDau;
      document.getElementById('kWau').textContent = d.kpis.wau7;
      document.getElementById('kMau').textContent = d.kpis.mau30;
      document.getElementById('kTotal').textContent = d.kpis.totalUniqueInstalls;
      document.getElementById('kChecks').textContent = d.kpis.todayUpdateChecks;
      document.getElementById('metaLine').textContent =
        '统计日期 (UTC): ' + d.today + ' · 数据获取时间: ' + formatFetchTime(d.generatedAt) + ' · 窗口: 近 ' + d.windowDays + ' 天';
      document.getElementById('footUpdated').textContent = '生成时间: ' + d.generatedAt;
      renderTrend(d.dailyTrend);
      renderBars('listVer', d.byVersion);
      renderBars('listDilink', d.byDilinkGen);
      renderBars('listModel', d.byVehicleModel);
      renderBars('listSdk', d.byAndroidSdk);
      renderGithubDownloads(d.githubDownloads);
      const c = d.companion || {};
      const ck = c.kpis || {};
      document.getElementById('ckToday').textContent = ck.todayDau ?? 0;
      document.getElementById('ckYesterday').textContent = '昨日: ' + (ck.yesterdayDau ?? 0);
      document.getElementById('ckWau').textContent = ck.wau7 ?? 0;
      document.getElementById('ckMau').textContent = ck.mau30 ?? 0;
      document.getElementById('ckTotal').textContent = ck.totalUniqueInstalls ?? 0;
      renderTrendToSvg('cTrendSvg', c.dailyTrend || []);
      renderBars('cListVer', c.byVersion || []);
      renderBars('cListConn', c.byConnMode || []);
      renderBars('cListBrand', c.byDeviceBrand || []);
      renderBars('cListSdk', c.byAndroidSdk || []);
      renderBars('cListCarVer', c.byCarVersion || []);
    }
    loadStats();
  </script>
</body>
</html>`;
}

async function handleStatsAuth(request, env) {
  const adminToken = typeof env.ADMIN_TOKEN === "string" ? env.ADMIN_TOKEN.trim() : "";
  if (!adminToken) {
    return { authorized: false, status: 503, reason: "ADMIN_TOKEN not configured" };
  }
  const parsed = parseAdminToken(request);
  if (!parsed || !constantTimeEqual(parsed.token, adminToken)) {
    return { authorized: false, status: 401, reason: "Unauthorized" };
  }
  return { authorized: true, token: parsed.token, source: parsed.source };
}

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    const path = url.pathname;
    const method = request.method.toUpperCase();
    const repo = (env.GITHUB_REPO || DEFAULT_GITHUB_REPO).trim();

    if ((path === "/" || path === "/health") && method === "GET") {
      return jsonResponse({
        ok: true,
        service: "overdrive-edge",
        repo,
        endpoints: ["/ping", "/companion/ping", "/releases", "/releases/latest", "/releases/tags/:tag", "/logs/upload", "/logs", "/api/logs", "/stats"],
      });
    }

    if ((path === "/logs/upload" || path === "/upload") && method === "POST") {
      if (!env.DB) {
        return jsonResponse({ error: "D1 binding missing" }, 500, { "Cache-Control": "no-store" });
      }
      const meta = sanitizeLogHeaders(request.headers);
      const readRes = await readBytesWithLimit(request, MAX_LOG_UPLOAD_BYTES);
      if (!readRes.ok) {
        return jsonResponse({ error: "Log payload exceeds 2 MiB limit" }, 413, {
          "Cache-Control": "no-store",
        });
      }
      const bytes = readRes.bytes;
      const check = validateLogPayload(
        bytes,
        meta.kind,
        meta.encoding,
        request.headers.get("Content-Type") || "",
      );
      if (!check.ok) {
        return jsonResponse({ error: check.error }, check.status, {
          "Cache-Control": "no-store",
        });
      }

      const nowMs = Date.now();
      await pruneExpiredLogs(env.DB, nowMs);

      const hourAgo = nowMs - 3600 * 1000;
      const rateRow = await env.DB
        .prepare("SELECT COUNT(*) AS c FROM support_logs WHERE created_at >= ?1")
        .bind(hourAgo)
        .first();
      if (Number(rateRow?.c || 0) >= MAX_LOGS_PER_HOUR) {
        return jsonResponse({ error: "Upload rate limit reached, please try again later" }, 429, {
          "Cache-Control": "no-store",
        });
      }

      const expiresAt = nowMs + LOG_TTL_MS;
      const chunks = [];
      for (let off = 0; off < bytes.byteLength; off += LOG_CHUNK_RAW_BYTES) {
        chunks.push(bytesToBase64(bytes.subarray(off, Math.min(off + LOG_CHUNK_RAW_BYTES, bytes.byteLength))));
      }

      let code = "";
      for (let attempt = 0; attempt < 5; attempt++) {
        const candidate = generateLogCode();
        const existing = await env.DB
          .prepare("SELECT code FROM support_logs WHERE code = ?1")
          .bind(candidate)
          .first();
        if (!existing) {
          code = candidate;
          break;
        }
      }
      if (!code) {
        return jsonResponse({ error: "Could not allocate retrieval code" }, 503, {
          "Cache-Control": "no-store",
        });
      }

      const stmts = [
        env.DB
          .prepare(
            `INSERT INTO support_logs
              (code, kind, daemon, app_version, dilink_gen, vehicle_model, android_sdk, issue_tag,
               content_type, content_encoding, byte_size, chunk_count, created_at, expires_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14)`,
          )
          .bind(
            code,
            meta.kind,
            meta.daemon,
            meta.appVersion,
            meta.dilinkGen,
            meta.vehicleModel,
            meta.androidSdk,
            meta.issueTag,
            meta.contentType,
            meta.encoding,
            bytes.byteLength,
            chunks.length,
            nowMs,
            expiresAt,
          ),
      ];
      for (let i = 0; i < chunks.length; i++) {
        stmts.push(
          env.DB
            .prepare(
              "INSERT INTO support_log_chunks (code, chunk_index, data_b64) VALUES (?1, ?2, ?3)",
            )
            .bind(code, i, chunks[i]),
        );
      }
      try {
        if (typeof env.DB.batch === "function") {
          await env.DB.batch(stmts);
        } else {
          for (const stmt of stmts) {
            await stmt.run();
          }
        }
      } catch {
        await env.DB.prepare("DELETE FROM support_log_chunks WHERE code = ?1").bind(code).run();
        await env.DB.prepare("DELETE FROM support_logs WHERE code = ?1").bind(code).run();
        return jsonResponse({ error: "Failed to persist log chunks" }, 500, {
          "Cache-Control": "no-store",
        });
      }

      if (ctx?.waitUntil) {
        ctx.waitUntil(enforceStoredLogCap(env.DB));
      } else {
        await enforceStoredLogCap(env.DB);
      }

      return jsonResponse(
        {
          ok: true,
          code,
          kind: meta.kind,
          daemon: meta.daemon,
          size: bytes.byteLength,
          expiresAt,
        },
        200,
        {
          "Cache-Control": "no-store",
          "X-Robots-Tag": "noindex, nofollow",
        },
      );
    }

    if (path === "/companion/ping") {
      if (method !== "POST") {
        return jsonResponse({ error: "Method Not Allowed" }, 405);
      }
      const readRes = await readTextWithLimit(request, MAX_PING_BYTES);
      if (!readRes.ok) {
        return jsonResponse({ error: "Payload too large" }, 413);
      }
      const rawText = readRes.text;
      let body;
      try {
        body = JSON.parse(rawText);
      } catch {
        return jsonResponse({ error: "Invalid JSON" }, 400);
      }
      const now = new Date();
      const validated = validateCompanionPingPayload(body, now);
      if (!validated.ok) {
        return jsonResponse({ error: validated.error }, 400);
      }
      const { id, day, ver, connMode, deviceBrand, androidSdk, carVer } = validated.data;
      if (!env.DB) {
        return jsonResponse({ error: "D1 binding missing" }, 500);
      }
      await env.DB.prepare(
        `INSERT INTO companion_daily_pings (day, install_id, ver, conn_mode, device_brand, android_sdk, car_ver, first_seen_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
         ON CONFLICT(day, install_id) DO UPDATE SET
           ver = CASE WHEN excluded.ver != '' THEN excluded.ver ELSE companion_daily_pings.ver END,
           conn_mode = CASE WHEN excluded.conn_mode != '' THEN excluded.conn_mode ELSE companion_daily_pings.conn_mode END,
           device_brand = CASE WHEN excluded.device_brand != '' THEN excluded.device_brand ELSE companion_daily_pings.device_brand END,
           android_sdk = CASE WHEN excluded.android_sdk > 0 THEN excluded.android_sdk ELSE companion_daily_pings.android_sdk END,
           car_ver = CASE WHEN excluded.car_ver != '' THEN excluded.car_ver ELSE companion_daily_pings.car_ver END`,
      )
        .bind(day, id, ver, connMode, deviceBrand, androidSdk, carVer, now.toISOString())
        .run();

      return new Response(null, { status: 204 });
    }

    if (path === "/ping") {
      if (method !== "POST") {
        return jsonResponse({ error: "Method Not Allowed" }, 405);
      }
      const readRes = await readTextWithLimit(request, MAX_PING_BYTES);
      if (!readRes.ok) {
        return jsonResponse({ error: "Payload too large" }, 413);
      }
      const rawText = readRes.text;
      let body;
      try {
        body = JSON.parse(rawText);
      } catch {
        return jsonResponse({ error: "Invalid JSON" }, 400);
      }
      const now = new Date();
      const validated = validatePingPayload(body, now);
      if (!validated.ok) {
        return jsonResponse({ error: validated.error }, 400);
      }
      const { id, day, ver, dilinkGen, vehicleModel, androidSdk } = validated.data;
      if (!env.DB) {
        return jsonResponse({ error: "D1 binding missing" }, 500);
      }
      await env.DB.prepare(
        `INSERT INTO daily_pings (day, install_id, ver, dilink_gen, vehicle_model, android_sdk, first_seen_at)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
         ON CONFLICT(day, install_id) DO UPDATE SET
           ver = CASE WHEN excluded.ver != '' THEN excluded.ver ELSE daily_pings.ver END,
           dilink_gen = CASE WHEN excluded.dilink_gen != '' THEN excluded.dilink_gen ELSE daily_pings.dilink_gen END,
           vehicle_model = CASE WHEN excluded.vehicle_model != '' THEN excluded.vehicle_model ELSE daily_pings.vehicle_model END,
           android_sdk = CASE WHEN excluded.android_sdk > 0 THEN excluded.android_sdk ELSE daily_pings.android_sdk END`,
      )
        .bind(day, id, ver, dilinkGen, vehicleModel, androidSdk, now.toISOString())
        .run();

      return new Response(null, { status: 204 });
    }

    if (path === "/releases" && method === "GET") {
      const today = utcDayString();
      const result = await getCachedReleases(env);
      if (!result.ok) {
        return jsonResponse({ error: result.error }, result.status || 502);
      }
      if (ctx?.waitUntil) {
        ctx.waitUntil(recordUpdateCheck(env.DB, today, "releases"));
      } else {
        await recordUpdateCheck(env.DB, today, "releases");
      }
      return jsonResponse(result.releases, 200, {
        "Cache-Control": "public, max-age=60",
        "X-Cache": result.cacheStatus,
      });
    }

    if (path === "/releases/latest" && method === "GET") {
      const today = utcDayString();
      const result = await getCachedReleases(env);
      if (!result.ok) {
        return jsonResponse({ error: result.error }, result.status || 502);
      }
      const latest = pickLatestApkRelease(result.releases);
      if (!latest) {
        return jsonResponse({ error: "No release found" }, 404);
      }
      if (ctx?.waitUntil) {
        ctx.waitUntil(recordUpdateCheck(env.DB, today, "latest"));
      } else {
        await recordUpdateCheck(env.DB, today, "latest");
      }
      return jsonResponse(latest, 200, {
        "Cache-Control": "public, max-age=60",
        "X-Cache": result.cacheStatus,
      });
    }

    if (path.startsWith("/dl/") && (method === "GET" || method === "HEAD")) {
      const rest = path.slice("/dl/".length);
      const parts = rest.split("/");
      if (parts.length !== 2 || !parts[0] || !parts[1]) {
        return jsonResponse({ error: "Invalid download path" }, 400);
      }
      let tag = "";
      let filename = "";
      try {
        tag = decodeURIComponent(parts[0]);
        filename = decodeURIComponent(parts[1]);
      } catch {
        return jsonResponse({ error: "Invalid download path encoding" }, 400);
      }
      if (!TAG_RE.test(tag) || !APK_FILENAME_RE.test(filename) || filename.includes("..")) {
        return jsonResponse({ error: "Invalid tag or APK filename" }, 400);
      }
      const repo = (env.GITHUB_REPO || DEFAULT_GITHUB_REPO).trim();
      const upstreamUrl = `https://github.com/${repo}/releases/download/${encodeURIComponent(tag)}/${encodeURIComponent(filename)}`;
      const upstreamHeaders = {
        "User-Agent": "OverDrive-Edge-Worker/1.0",
        Accept: "application/octet-stream",
      };
      const rangeHeader = request.headers.get("Range");
      if (rangeHeader) {
        upstreamHeaders.Range = rangeHeader;
      }
      let upstreamResp;
      try {
        upstreamResp = await fetch(upstreamUrl, {
          method,
          headers: upstreamHeaders,
          redirect: "follow",
        });
      } catch {
        return jsonResponse({ error: "Upstream APK download unreachable" }, 502);
      }
      if (upstreamResp.status === 404) {
        return jsonResponse({ error: "APK asset not found" }, 404);
      }
      if (!upstreamResp.ok && upstreamResp.status !== 206) {
        return jsonResponse({ error: `Upstream APK download HTTP ${upstreamResp.status}` }, 502);
      }
      const today = utcDayString();
      if (method === "GET") {
        if (ctx?.waitUntil) {
          ctx.waitUntil(recordUpdateCheck(env.DB, today, "dl"));
        } else {
          await recordUpdateCheck(env.DB, today, "dl");
        }
      }
      const outHeaders = new Headers();
      outHeaders.set(
        "Content-Type",
        upstreamResp.headers.get("Content-Type") || "application/vnd.android.package-archive",
      );
      for (const h of ["Content-Length", "Content-Range", "Accept-Ranges", "ETag", "Last-Modified"]) {
        const v = upstreamResp.headers.get(h);
        if (v) outHeaders.set(h, v);
      }
      outHeaders.set("Content-Disposition", `attachment; filename="${filename}"`);
      outHeaders.set("Cache-Control", "public, max-age=3600");
      outHeaders.set("X-Robots-Tag", "noindex, nofollow");
      return new Response(method === "HEAD" ? null : upstreamResp.body, {
        status: upstreamResp.status,
        headers: outHeaders,
      });
    }

    if (path.startsWith("/dl-asset/") && (method === "GET" || method === "HEAD")) {
      const rest = path.slice("/dl-asset/".length);
      const parts = rest.split("/");
      if (parts.length !== 2 || !parts[0] || !parts[1]) {
        return jsonResponse({ error: "Invalid runtime asset path" }, 400);
      }
      let tag = "";
      let filename = "";
      try {
        tag = decodeURIComponent(parts[0]);
        filename = decodeURIComponent(parts[1]);
      } catch {
        return jsonResponse({ error: "Invalid runtime asset path encoding" }, 400);
      }
      if (!TAG_RE.test(tag) || !RUNTIME_ASSET_ALLOWLIST.has(filename) || filename.includes("..")) {
        return jsonResponse({ error: "Invalid tag or runtime asset filename" }, 400);
      }
      const assetR2Base = typeof env.ASSET_R2_PUBLIC_BASE_URL === "string"
        ? env.ASSET_R2_PUBLIC_BASE_URL.trim().replace(/\/+$/, "")
        : "";
      const repo = (env.GITHUB_REPO || DEFAULT_GITHUB_REPO).trim();
      const upstreamUrl = assetR2Base
        ? `${assetR2Base}/${encodeURIComponent(tag)}/${encodeURIComponent(filename)}`
        : `https://github.com/${repo}/releases/download/${encodeURIComponent(tag)}/${encodeURIComponent(filename)}`;
      const upstreamHeaders = {
        "User-Agent": "OverDrive-Edge-Worker/1.0",
        Accept: "application/octet-stream",
      };
      const rangeHeader = request.headers.get("Range");
      if (rangeHeader) {
        upstreamHeaders.Range = rangeHeader;
      }
      let upstreamResp;
      try {
        upstreamResp = await fetch(upstreamUrl, {
          method,
          headers: upstreamHeaders,
          redirect: "follow",
        });
      } catch {
        return jsonResponse({ error: "Upstream runtime asset unreachable" }, 502);
      }
      if (upstreamResp.status === 404) {
        return jsonResponse({ error: "Runtime asset not found" }, 404);
      }
      if (!upstreamResp.ok && upstreamResp.status !== 206) {
        return jsonResponse({ error: `Upstream runtime asset HTTP ${upstreamResp.status}` }, 502);
      }
      const outHeaders = new Headers();
      outHeaders.set("Content-Type", "application/octet-stream");
      for (const h of ["Content-Length", "Content-Range", "Accept-Ranges", "ETag", "Last-Modified"]) {
        const v = upstreamResp.headers.get(h);
        if (v) outHeaders.set(h, v);
      }
      outHeaders.set("Content-Disposition", `attachment; filename="${filename}"`);
      outHeaders.set("Cache-Control", "public, max-age=86400");
      outHeaders.set("X-Robots-Tag", "noindex, nofollow");
      return new Response(method === "HEAD" ? null : upstreamResp.body, {
        status: upstreamResp.status,
        headers: outHeaders,
      });
    }

    if (path.startsWith("/releases/tags/") && method === "GET") {
      const rawTag = path.slice("/releases/tags/".length);
      let tag = "";
      try {
        tag = decodeURIComponent(rawTag);
      } catch {
        return jsonResponse({ error: "Invalid tag encoding" }, 400);
      }
      if (!TAG_RE.test(tag)) {
        return jsonResponse({ error: "Invalid tag format" }, 400);
      }
      const today = utcDayString();
      const result = await getCachedTagRelease(tag, env);
      if (!result.ok) {
        return jsonResponse({ error: result.error }, result.status || 502);
      }
      if (ctx?.waitUntil) {
        ctx.waitUntil(recordUpdateCheck(env.DB, today, "tag"));
      } else {
        await recordUpdateCheck(env.DB, today, "tag");
      }
      return jsonResponse(result.release, 200, {
        "Cache-Control": "public, max-age=60",
        "X-Cache": result.cacheStatus,
      });
    }

    if (path === "/stats/login" && method === "POST") {
      const adminToken = typeof env.ADMIN_TOKEN === "string" ? env.ADMIN_TOKEN.trim() : "";
      const contentType = (request.headers.get("Content-Type") || "").toLowerCase();
      const loginBody = await readTextWithLimit(request, MAX_LOGIN_BODY_BYTES);
      if (!loginBody.ok) {
        return jsonResponse({ error: "Payload too large" }, 413, { "Cache-Control": "no-store" });
      }
      let candidate = "";
      let nextPath = "/stats";
      if (contentType.includes("application/json")) {
        try {
          const parsed = JSON.parse(loginBody.text);
          candidate = typeof parsed?.token === "string" ? parsed.token.trim() : "";
          nextPath = safeNextPath(typeof parsed?.next === "string" ? parsed.next.trim() : "");
        } catch {
          candidate = "";
        }
      } else {
        const params = new URLSearchParams(loginBody.text);
        candidate = (params.get("token") || "").trim();
        nextPath = safeNextPath((params.get("next") || "").trim());
      }
      if (!adminToken || !constantTimeEqual(candidate, adminToken)) {
        if (contentType.includes("application/json")) {
          return jsonResponse({ error: "Unauthorized" }, 401, { "Cache-Control": "no-store" });
        }
        return new Response(renderLoginHtml("访问令牌错误，请重试。", nextPath), {
          status: 401,
          headers: {
            "Content-Type": "text/html; charset=utf-8",
            "Cache-Control": "no-store",
            "X-Robots-Tag": "noindex, nofollow",
          },
        });
      }
      const cookie = buildAuthCookie(candidate);
      if (contentType.includes("application/json")) {
        return jsonResponse({ ok: true, next: nextPath }, 200, {
          "Set-Cookie": cookie,
          "Cache-Control": "no-store",
        });
      }
      return new Response(null, {
        status: 302,
        headers: {
          Location: nextPath,
          "Set-Cookie": cookie,
          "Cache-Control": "no-store",
        },
      });
    }

    if (path === "/stats/logout" && method === "POST") {
      return new Response(null, {
        status: 302,
        headers: {
          Location: "/stats",
          "Set-Cookie": buildAuthCookie("", 0),
          "Cache-Control": "no-store",
        },
      });
    }

    if (path === "/api/cache/releases" && method === "POST") {
      const auth = await handleStatsAuth(request, env);
      if (!auth.authorized) {
        return jsonResponse({ error: auth.reason }, auth.status, {
          "Cache-Control": "no-store",
          "X-Robots-Tag": "noindex, nofollow",
        });
      }
      if (!env.DB) {
        return jsonResponse({ error: "D1 binding missing" }, 500, { "Cache-Control": "no-store" });
      }
      const rawText = (await request.text()).trim();
      if (rawText) {
        let parsed;
        try {
          parsed = JSON.parse(rawText);
        } catch {
          return jsonResponse({ ok: false, error: "Invalid JSON body" }, 400, { "Cache-Control": "no-store" });
        }
        if (parsed && Array.isArray(parsed.releases) && parsed.releases.length > 0) {
          const sanitized = parsed.releases
            .filter((r) => r && !r.draft)
            .map((r) => sanitizeRelease(r, ""));
          await writeCacheRow(env.DB, "releases_list", JSON.stringify(sanitized), "", Date.now());
          return jsonResponse(
            {
              ok: true,
              mode: "pushed",
              releaseCount: sanitized.length,
              tags: sanitized.map((r) => r.tag_name),
            },
            200,
            { "Cache-Control": "no-store" },
          );
        }
      }
      const refreshed = await getCachedReleases(env, Date.now(), fetch, { forceRefresh: true });
      if (!refreshed.ok) {
        return jsonResponse(
          {
            ok: false,
            error: refreshed.error,
            upstreamStatus: refreshed.upstreamStatus || 0,
          },
          502,
          { "Cache-Control": "no-store" },
        );
      }
      return jsonResponse(
        {
          ok: true,
          mode: "refreshed",
          cacheStatus: refreshed.cacheStatus,
          releaseCount: refreshed.releases.length,
          tags: refreshed.releases.map((r) => r.tag_name),
        },
        200,
        { "Cache-Control": "no-store" },
      );
    }

    if (path === "/api/logs" && method === "GET") {
      const auth = await handleStatsAuth(request, env);
      if (!auth.authorized) {
        return jsonResponse({ error: auth.reason }, auth.status, {
          "Cache-Control": "no-store",
          "X-Robots-Tag": "noindex, nofollow",
        });
      }
      if (!env.DB) {
        return jsonResponse({ error: "D1 binding missing" }, 500, { "Cache-Control": "no-store" });
      }
      const nowMs = Date.now();
      await pruneExpiredLogs(env.DB, nowMs);
      const qCode = url.searchParams.get("code");
      if (qCode !== null && qCode.trim() !== "") {
        const norm = normalizeLogCode(qCode);
        if (!norm) {
          return jsonResponse({ error: "Invalid retrieval code format" }, 400, {
            "Cache-Control": "no-store",
          });
        }
        const row = await env.DB
          .prepare("SELECT * FROM support_logs WHERE code = ?1 AND expires_at > ?2")
          .bind(norm, nowMs)
          .first();
        return jsonResponse(
          { ok: true, logs: row ? [formatSupportLogRow(row)] : [] },
          200,
          {
            "Cache-Control": "no-store",
            "X-Robots-Tag": "noindex, nofollow",
            "Referrer-Policy": "no-referrer",
          },
        );
      }
      const res = await env.DB
        .prepare("SELECT * FROM support_logs WHERE expires_at > ?1 ORDER BY created_at DESC LIMIT 100")
        .bind(nowMs)
        .all();
      return jsonResponse(
        { ok: true, logs: (res?.results || []).map(formatSupportLogRow) },
        200,
        {
          "Cache-Control": "no-store",
          "X-Robots-Tag": "noindex, nofollow",
          "Referrer-Policy": "no-referrer",
        },
      );
    }

    if (path.startsWith("/api/logs/") && path.endsWith("/download") && method === "GET") {
      const auth = await handleStatsAuth(request, env);
      if (!auth.authorized) {
        return jsonResponse({ error: auth.reason }, auth.status, {
          "Cache-Control": "no-store",
          "X-Robots-Tag": "noindex, nofollow",
        });
      }
      if (!env.DB) {
        return jsonResponse({ error: "D1 binding missing" }, 500, { "Cache-Control": "no-store" });
      }
      let rawCode = "";
      try {
        rawCode = decodeURIComponent(path.slice("/api/logs/".length, -"/download".length));
      } catch {
        return jsonResponse({ error: "Invalid retrieval code encoding" }, 400, {
          "Cache-Control": "no-store",
        });
      }
      const code = normalizeLogCode(rawCode);
      if (!code) {
        return jsonResponse({ error: "Invalid retrieval code format" }, 400, {
          "Cache-Control": "no-store",
        });
      }
      const nowMs = Date.now();
      await pruneExpiredLogs(env.DB, nowMs);
      const row = await env.DB
        .prepare("SELECT * FROM support_logs WHERE code = ?1 AND expires_at > ?2")
        .bind(code, nowMs)
        .first();
      if (!row) {
        return jsonResponse({ error: "Log not found or expired" }, 404, {
          "Cache-Control": "no-store",
        });
      }
      const chunksRes = await env.DB
        .prepare("SELECT chunk_index, data_b64 FROM support_log_chunks WHERE code = ?1 ORDER BY chunk_index ASC")
        .bind(code)
        .all();
      const parts = (chunksRes?.results || []).map((c) => base64ToBytes(c.data_b64));
      let totalLen = 0;
      for (const p of parts) totalLen += p.byteLength;
      const rawBytes = new Uint8Array(totalLen);
      let pos = 0;
      for (const p of parts) {
        rawBytes.set(p, pos);
        pos += p.byteLength;
      }

      const commonHeaders = {
        "Cache-Control": "no-store",
        "X-Robots-Tag": "noindex, nofollow",
        "Referrer-Policy": "no-referrer",
        "X-Content-Type-Options": "nosniff",
      };
      if ((row.kind || "bundle") === "bundle") {
        return new Response(rawBytes, {
          status: 200,
          headers: {
            ...commonHeaders,
            "Content-Type": "application/zip",
            "Content-Disposition": `attachment; filename="overdrive-diag-${code}.zip"`,
          },
        });
      }
      const safeDaemon = String(row.daemon || "daemon").replace(/[^a-z0-9._-]/gi, "_");
      if (row.content_encoding === "gzip") {
        let totalOut = 0;
        const capTransform = new TransformStream({
          transform(chunk, controller) {
            totalOut += chunk.byteLength;
            if (totalOut > MAX_DECOMPRESSED_LOG_BYTES) {
              controller.error(new Error("Decompressed log exceeds safety limit"));
              return;
            }
            controller.enqueue(chunk);
          },
        });
        const decompressedStream = new Response(rawBytes).body
          .pipeThrough(new DecompressionStream("gzip"))
          .pipeThrough(capTransform);
        return new Response(decompressedStream, {
          status: 200,
          headers: {
            ...commonHeaders,
            "Content-Type": "text/plain; charset=utf-8",
            "Content-Disposition": `attachment; filename="overdrive-${safeDaemon}-${code}.txt"`,
          },
        });
      }
      return new Response(rawBytes, {
        status: 200,
        headers: {
          ...commonHeaders,
          "Content-Type": "text/plain; charset=utf-8",
          "Content-Disposition": `attachment; filename="overdrive-${safeDaemon}-${code}.txt"`,
        },
      });
    }

    if (path.startsWith("/api/logs/") && method === "DELETE") {
      const auth = await handleStatsAuth(request, env);
      if (!auth.authorized) {
        return jsonResponse({ error: auth.reason }, auth.status, {
          "Cache-Control": "no-store",
          "X-Robots-Tag": "noindex, nofollow",
        });
      }
      if (!env.DB) {
        return jsonResponse({ error: "D1 binding missing" }, 500, { "Cache-Control": "no-store" });
      }
      let rawCode = "";
      try {
        rawCode = decodeURIComponent(path.slice("/api/logs/".length));
      } catch {
        return jsonResponse({ error: "Invalid retrieval code encoding" }, 400, {
          "Cache-Control": "no-store",
        });
      }
      const code = normalizeLogCode(rawCode);
      if (!code) {
        return jsonResponse({ error: "Invalid retrieval code format" }, 400, {
          "Cache-Control": "no-store",
        });
      }
      const existing = await env.DB
        .prepare("SELECT code FROM support_logs WHERE code = ?1")
        .bind(code)
        .first();
      await env.DB.prepare("DELETE FROM support_log_chunks WHERE code = ?1").bind(code).run();
      await env.DB.prepare("DELETE FROM support_logs WHERE code = ?1").bind(code).run();
      return jsonResponse(
        { ok: true, code, deleted: Boolean(existing) },
        200,
        { "Cache-Control": "no-store", "X-Robots-Tag": "noindex, nofollow" },
      );
    }

    if (path === "/logs" && method === "GET") {
      const auth = await handleStatsAuth(request, env);
      if (!auth.authorized) {
        return new Response(renderLoginHtml("", "/logs"), {
          status: auth.status,
          headers: {
            "Content-Type": "text/html; charset=utf-8",
            "Cache-Control": "no-store",
            "X-Robots-Tag": "noindex, nofollow",
            "Referrer-Policy": "no-referrer",
          },
        });
      }
      if (auth.source === "query") {
        return new Response(null, {
          status: 302,
          headers: {
            Location: "/logs",
            "Set-Cookie": buildAuthCookie(auth.token),
            "Cache-Control": "no-store",
            "Referrer-Policy": "no-referrer",
          },
        });
      }
      return new Response(renderLogsHtml(), {
        status: 200,
        headers: {
          "Content-Type": "text/html; charset=utf-8",
          "Cache-Control": "no-store",
          "X-Robots-Tag": "noindex, nofollow",
          "Referrer-Policy": "no-referrer",
        },
      });
    }

    if (path === "/api/stats" && method === "GET") {
      const auth = await handleStatsAuth(request, env);
      if (!auth.authorized) {
        return jsonResponse({ error: auth.reason }, auth.status, {
          "Cache-Control": "no-store",
          "X-Robots-Tag": "noindex, nofollow",
        });
      }
      if (!env.DB) {
        return jsonResponse({ error: "D1 binding missing" }, 500);
      }
      const data = await queryStatsPayload(env, url.searchParams.get("days"));
      return jsonResponse(data, 200, {
        "Cache-Control": "no-store",
        "X-Robots-Tag": "noindex, nofollow",
        "Referrer-Policy": "no-referrer",
      });
    }

    if (path === "/stats" && method === "GET") {
      const auth = await handleStatsAuth(request, env);
      if (!auth.authorized) {
        return new Response(renderLoginHtml(), {
          status: auth.status,
          headers: {
            "Content-Type": "text/html; charset=utf-8",
            "Cache-Control": "no-store",
            "X-Robots-Tag": "noindex, nofollow",
            "Referrer-Policy": "no-referrer",
          },
        });
      }
      if (auth.source === "query") {
        return new Response(null, {
          status: 302,
          headers: {
            Location: "/stats",
            "Set-Cookie": buildAuthCookie(auth.token),
            "Cache-Control": "no-store",
            "Referrer-Policy": "no-referrer",
          },
        });
      }
      return new Response(renderDashboardHtml(), {
        status: 200,
        headers: {
          "Content-Type": "text/html; charset=utf-8",
          "Cache-Control": "no-store",
          "X-Robots-Tag": "noindex, nofollow",
          "Referrer-Policy": "no-referrer",
        },
      });
    }

    return jsonResponse({ error: "Not Found" }, 404);
  },
};
