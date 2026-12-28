import test from "node:test";
import assert from "node:assert/strict";

import worker, {
  validatePingPayload,
  validateCompanionPingPayload,
  sanitizeRelease,
  pickLatestApkRelease,
  rewriteReleaseAssetsForR2,
  summarizeGithubDownloads,
  constantTimeEqual,
  parseAdminToken,
  renderDashboardHtml,
  renderLogsHtml,
  generateLogCode,
  normalizeLogCode,
  sanitizeLogHeaders,
  validateLogPayload,
  bytesToBase64,
  base64ToBytes,
  LOG_CHUNK_RAW_BYTES,
  MAX_LOG_UPLOAD_BYTES,
  MAX_LOGS_PER_HOUR,
  RUNTIME_ASSET_ALLOWLIST,
} from "../src/worker.js";

function createMockDb() {
  const dailyPings = new Map(); // `${day}::${install_id}` -> row
  const companionDailyPings = new Map(); // `${day}::${install_id}` -> row
  const updateChecks = new Map(); // `${day}::${endpoint}` -> hits
  const releaseCache = new Map(); // cache_key -> { cache_key, body, etag, updated_at }
  const supportLogs = new Map(); // code -> row
  const supportLogChunks = new Map(); // `${code}::${chunk_index}` -> { code, chunk_index, data_b64 }

  function prepare(sql) {
    const normalized = sql.replace(/\s+/g, " ").trim();
    const bound = (...args) => ({
          async run() {
            if (normalized.startsWith("INSERT INTO companion_daily_pings")) {
              const [day, id, ver, connMode, deviceBrand, androidSdk, carVer, firstSeenAt] = args;
              const key = `${day}::${id}`;
              const prev = companionDailyPings.get(key);
              if (!prev) {
                companionDailyPings.set(key, {
                  day,
                  install_id: id,
                  ver,
                  conn_mode: connMode,
                  device_brand: deviceBrand,
                  android_sdk: androidSdk,
                  car_ver: carVer,
                  first_seen_at: firstSeenAt,
                });
              } else {
                companionDailyPings.set(key, {
                  ...prev,
                  ver: ver !== "" ? ver : prev.ver,
                  conn_mode: connMode !== "" ? connMode : prev.conn_mode,
                  device_brand: deviceBrand !== "" ? deviceBrand : prev.device_brand,
                  android_sdk: androidSdk > 0 ? androidSdk : prev.android_sdk,
                  car_ver: carVer !== "" ? carVer : prev.car_ver,
                });
              }
              return { success: true };
            }
            if (normalized.startsWith("INSERT INTO daily_pings")) {
              const [day, id, ver, dilinkGen, vehicleModel, androidSdk, firstSeenAt] = args;
              const key = `${day}::${id}`;
              const prev = dailyPings.get(key);
              if (!prev) {
                dailyPings.set(key, {
                  day,
                  install_id: id,
                  ver,
                  dilink_gen: dilinkGen,
                  vehicle_model: vehicleModel,
                  android_sdk: androidSdk,
                  first_seen_at: firstSeenAt,
                });
              } else {
                dailyPings.set(key, {
                  ...prev,
                  ver: ver !== "" ? ver : prev.ver,
                  dilink_gen: dilinkGen !== "" ? dilinkGen : prev.dilink_gen,
                  vehicle_model: vehicleModel !== "" ? vehicleModel : prev.vehicle_model,
                  android_sdk: androidSdk > 0 ? androidSdk : prev.android_sdk,
                });
              }
              return { success: true };
            }
            if (normalized.startsWith("INSERT INTO release_cache")) {
              const [cacheKey, body, etag, updatedAt] = args;
              releaseCache.set(cacheKey, {
                cache_key: cacheKey,
                body,
                etag,
                updated_at: updatedAt,
              });
              return { success: true };
            }
            if (normalized.startsWith("INSERT INTO daily_update_checks")) {
              const [day, endpoint] = args;
              const key = `${day}::${endpoint}`;
              updateChecks.set(key, (updateChecks.get(key) || 0) + 1);
              return { success: true };
            }
            if (normalized.startsWith("INSERT INTO support_logs")) {
              const [
                code, kind, daemon, appVersion, dilinkGen, vehicleModel, androidSdk,
                issueTag, contentType, contentEncoding, byteSize, chunkCount, createdAt, expiresAt,
              ] = args;
              supportLogs.set(code, {
                code,
                kind,
                daemon,
                app_version: appVersion,
                dilink_gen: dilinkGen,
                vehicle_model: vehicleModel,
                android_sdk: androidSdk,
                issue_tag: issueTag,
                content_type: contentType,
                content_encoding: contentEncoding,
                byte_size: byteSize,
                chunk_count: chunkCount,
                created_at: createdAt,
                expires_at: expiresAt,
              });
              return { success: true };
            }
            if (normalized.startsWith("INSERT INTO support_log_chunks")) {
              const [code, chunkIndex, dataB64] = args;
              supportLogChunks.set(`${code}::${chunkIndex}`, {
                code,
                chunk_index: chunkIndex,
                data_b64: dataB64,
              });
              return { success: true };
            }
            if (normalized === "DELETE FROM support_log_chunks WHERE code IN (SELECT code FROM support_logs WHERE expires_at <= ?1)") {
              const cutoff = args[0];
              const expiredCodes = new Set();
              for (const row of supportLogs.values()) {
                if (row.expires_at <= cutoff) expiredCodes.add(row.code);
              }
              for (const [k, chunk] of supportLogChunks.entries()) {
                if (expiredCodes.has(chunk.code)) supportLogChunks.delete(k);
              }
              return { success: true };
            }
            if (normalized === "DELETE FROM support_logs WHERE expires_at <= ?1") {
              const cutoff = args[0];
              for (const [code, row] of supportLogs.entries()) {
                if (row.expires_at <= cutoff) supportLogs.delete(code);
              }
              return { success: true };
            }
            if (normalized === "DELETE FROM support_log_chunks WHERE code = ?1") {
              const code = args[0];
              for (const [k, chunk] of supportLogChunks.entries()) {
                if (chunk.code === code) supportLogChunks.delete(k);
              }
              return { success: true };
            }
            if (normalized === "DELETE FROM support_logs WHERE code = ?1") {
              supportLogs.delete(args[0]);
              return { success: true };
            }
            throw new Error("Unexpected run SQL: " + normalized);
          },
          async first() {
            if (normalized.startsWith("SELECT cache_key, body, etag, updated_at FROM release_cache")) {
              return releaseCache.get(args[0]) || null;
            }
            if (normalized === "SELECT COUNT(*) AS c FROM support_logs WHERE created_at >= ?1") {
              const since = args[0];
              let c = 0;
              for (const row of supportLogs.values()) if (row.created_at >= since) c++;
              return { c };
            }
            if (normalized === "SELECT COUNT(*) AS c FROM support_logs") {
              return { c: supportLogs.size };
            }
            if (normalized === "SELECT code FROM support_logs WHERE code = ?1") {
              const row = supportLogs.get(args[0]);
              return row ? { code: row.code } : null;
            }
            if (normalized === "SELECT * FROM support_logs WHERE code = ?1 AND expires_at > ?2") {
              const row = supportLogs.get(args[0]);
              return row && row.expires_at > args[1] ? row : null;
            }
            if (normalized === "SELECT COUNT(*) AS c FROM companion_daily_pings WHERE day = ?1") {
              const day = args[0];
              let c = 0;
              for (const row of companionDailyPings.values()) if (row.day === day) c++;
              return { c };
            }
            if (normalized === "SELECT COUNT(DISTINCT install_id) AS c FROM companion_daily_pings WHERE day >= ?1") {
              const since = args[0];
              const set = new Set();
              for (const row of companionDailyPings.values()) if (row.day >= since) set.add(row.install_id);
              return { c: set.size };
            }
            if (normalized === "SELECT COUNT(DISTINCT install_id) AS c FROM companion_daily_pings") {
              const set = new Set();
              for (const row of companionDailyPings.values()) set.add(row.install_id);
              return { c: set.size };
            }
            if (normalized === "SELECT COUNT(*) AS c FROM daily_pings WHERE day = ?1") {
              const day = args[0];
              let c = 0;
              for (const row of dailyPings.values()) if (row.day === day) c++;
              return { c };
            }
            if (normalized === "SELECT COUNT(DISTINCT install_id) AS c FROM daily_pings WHERE day >= ?1") {
              const since = args[0];
              const set = new Set();
              for (const row of dailyPings.values()) if (row.day >= since) set.add(row.install_id);
              return { c: set.size };
            }
            if (normalized === "SELECT COUNT(DISTINCT install_id) AS c FROM daily_pings") {
              const set = new Set();
              for (const row of dailyPings.values()) set.add(row.install_id);
              return { c: set.size };
            }
            if (normalized === "SELECT COALESCE(SUM(hits), 0) AS c FROM daily_update_checks WHERE day = ?1") {
              const day = args[0];
              let c = 0;
              for (const [k, hits] of updateChecks.entries()) {
                if (k.startsWith(`${day}::`)) c += hits;
              }
              return { c };
            }
            throw new Error("Unexpected first SQL: " + normalized);
          },
          async all() {
            if (normalized.startsWith("SELECT day, COUNT(*) AS dau FROM companion_daily_pings")) {
              const since = args[0];
              const byDay = new Map();
              for (const row of companionDailyPings.values()) {
                if (row.day >= since) byDay.set(row.day, (byDay.get(row.day) || 0) + 1);
              }
              return {
                results: [...byDay.entries()]
                  .sort((a, b) => a[0].localeCompare(b[0]))
                  .map(([day, dau]) => ({ day, dau })),
              };
            }
            if (normalized.startsWith("SELECT day, COUNT(*) AS dau FROM daily_pings")) {
              const since = args[0];
              const byDay = new Map();
              for (const row of dailyPings.values()) {
                if (row.day >= since) byDay.set(row.day, (byDay.get(row.day) || 0) + 1);
              }
              return {
                results: [...byDay.entries()]
                  .sort((a, b) => a[0].localeCompare(b[0]))
                  .map(([day, dau]) => ({ day, dau })),
              };
            }
            if (normalized.includes("MIN(day) AS first_day") && normalized.includes("FROM companion_daily_pings")) {
              const since = args[0];
              const firstByInstall = new Map();
              for (const row of companionDailyPings.values()) {
                const cur = firstByInstall.get(row.install_id);
                if (!cur || row.day < cur) firstByInstall.set(row.install_id, row.day);
              }
              const byDay = new Map();
              for (const fd of firstByInstall.values()) {
                if (fd >= since) byDay.set(fd, (byDay.get(fd) || 0) + 1);
              }
              return {
                results: [...byDay.entries()].map(([day, new_installs]) => ({ day, new_installs })),
              };
            }
            if (normalized.includes("MIN(day) AS first_day") && normalized.includes("FROM daily_pings")) {
              const since = args[0];
              const firstByInstall = new Map();
              for (const row of dailyPings.values()) {
                const cur = firstByInstall.get(row.install_id);
                if (!cur || row.day < cur) firstByInstall.set(row.install_id, row.day);
              }
              const byDay = new Map();
              for (const fd of firstByInstall.values()) {
                if (fd >= since) byDay.set(fd, (byDay.get(fd) || 0) + 1);
              }
              return {
                results: [...byDay.entries()].map(([day, new_installs]) => ({ day, new_installs })),
              };
            }
            if (normalized.startsWith("SELECT day, COALESCE(SUM(hits), 0) AS hits FROM daily_update_checks")) {
              const since = args[0];
              const byDay = new Map();
              for (const [k, hits] of updateChecks.entries()) {
                const day = k.split("::")[0];
                if (day >= since) byDay.set(day, (byDay.get(day) || 0) + hits);
              }
              return { results: [...byDay.entries()].map(([day, hits]) => ({ day, hits })) };
            }
            if (normalized.startsWith("WITH latest AS") && normalized.includes("FROM companion_daily_pings")) {
              const since = args[0];
              const latest = new Map();
              for (const row of companionDailyPings.values()) {
                if (row.day < since) continue;
                const prev = latest.get(row.install_id);
                if (!prev || row.day > prev.day) latest.set(row.install_id, row);
              }
              let field = "ver";
              let emptyLabel = "unknown";
              if (normalized.includes("conn_mode")) {
                field = "conn_mode";
              } else if (normalized.includes("device_brand")) {
                field = "device_brand";
              } else if (normalized.includes("android_sdk")) {
                field = "android_sdk";
                emptyLabel = null;
              } else if (normalized.includes("car_ver")) {
                field = "car_ver";
                emptyLabel = "unpaired";
              }
              const counts = new Map();
              for (const row of latest.values()) {
                const val = row[field];
                const key = emptyLabel !== null && val === "" ? emptyLabel : val;
                counts.set(key, (counts.get(key) || 0) + 1);
              }
              return {
                results: [...counts.entries()]
                  .sort((a, b) => b[1] - a[1])
                  .map(([key, count]) => ({ key, count })),
              };
            }
            if (normalized.startsWith("WITH latest AS") && normalized.includes("FROM daily_pings")) {
              const since = args[0];
              const latest = new Map();
              for (const row of dailyPings.values()) {
                if (row.day < since) continue;
                const prev = latest.get(row.install_id);
                if (!prev || row.day > prev.day) latest.set(row.install_id, row);
              }
              let field = "ver";
              let emptyLabel = "unknown";
              if (normalized.includes("dilink_gen")) {
                field = "dilink_gen";
              } else if (normalized.includes("vehicle_model")) {
                field = "vehicle_model";
                emptyLabel = "unset";
              } else if (normalized.includes("android_sdk")) {
                field = "android_sdk";
                emptyLabel = null;
              }
              const counts = new Map();
              for (const row of latest.values()) {
                const val = row[field];
                const key = emptyLabel !== null && val === "" ? emptyLabel : val;
                counts.set(key, (counts.get(key) || 0) + 1);
              }
              return {
                results: [...counts.entries()]
                  .sort((a, b) => b[1] - a[1])
                  .map(([key, count]) => ({ key, count })),
              };
            }
            if (normalized === "SELECT code FROM support_logs ORDER BY created_at ASC LIMIT ?1") {
              const limit = args[0];
              return {
                results: [...supportLogs.values()]
                  .sort((a, b) => a.created_at - b.created_at)
                  .slice(0, limit)
                  .map((r) => ({ code: r.code })),
              };
            }
            if (normalized === "SELECT * FROM support_logs WHERE expires_at > ?1 ORDER BY created_at DESC LIMIT 100") {
              const nowMs = args[0];
              return {
                results: [...supportLogs.values()]
                  .filter((r) => r.expires_at > nowMs)
                  .sort((a, b) => b.created_at - a.created_at)
                  .slice(0, 100),
              };
            }
            if (normalized === "SELECT chunk_index, data_b64 FROM support_log_chunks WHERE code = ?1 ORDER BY chunk_index ASC") {
              const code = args[0];
              return {
                results: [...supportLogChunks.values()]
                  .filter((c) => c.code === code)
                  .sort((a, b) => a.chunk_index - b.chunk_index)
                  .map((c) => ({ chunk_index: c.chunk_index, data_b64: c.data_b64 })),
              };
            }
            throw new Error("Unexpected all SQL: " + normalized);
          },
    });
    return {
      bind(...args) {
        return bound(...args);
      },
      run() {
        return bound().run();
      },
      first() {
        return bound().first();
      },
      all() {
        return bound().all();
      },
    };
  }

  return {
    prepare,
    async batch(stmts) {
      const results = [];
      for (const s of stmts) results.push(await s.run());
      return results;
    },
    _dailyPings: dailyPings,
    _companionDailyPings: companionDailyPings,
    _updateChecks: updateChecks,
    _releaseCache: releaseCache,
    _supportLogs: supportLogs,
    _supportLogChunks: supportLogChunks,
  };
}

function makeFakeZip(size = 26) {
  const len = Math.max(26, size);
  const out = new Uint8Array(len);
  out[0] = 0x50;
  out[1] = 0x4b;
  out[2] = 0x03;
  out[3] = 0x04;
  for (let i = 4; i < len - 22; i++) out[i] = (i * 31) & 0xff;
  // Valid minimal EOCD record (PK\x05\x06) at tail
  const eocd = len - 22;
  out[eocd] = 0x50;
  out[eocd + 1] = 0x4b;
  out[eocd + 2] = 0x05;
  out[eocd + 3] = 0x06;
  return out;
}

function makeCtx() {
  const promises = [];
  return {
    waitUntil(p) {
      promises.push(p);
    },
    async flush() {
      await Promise.all(promises);
    },
  };
}

test("validatePingPayload validates UUID v4, clamps fields, and normalizes stale day", () => {
  const now = new Date("2026-12-18T10:00:00Z");

  const valid = validatePingPayload(
    {
      id: "550E8400-E29B-41D4-A716-446655440000",
      day: "2026-12-18",
      ver: "alpha-v50.1.0",
      dilinkGen: "DiLink3",
      vehicleModel: "SealUDmi",
      androidSdk: 30,
    },
    now,
  );
  assert.equal(valid.ok, true);
  assert.deepEqual(valid.data, {
    id: "550e8400-e29b-41d4-a716-446655440000",
    day: "2026-12-18",
    ver: "alpha-v50.1.0",
    dilinkGen: "dilink3",
    vehicleModel: "sealudmi",
    androidSdk: 30,
  });

  // Stale day is normalized to server UTC day
  const stale = validatePingPayload(
    { id: "550e8400-e29b-41d4-a716-446655440000", day: "2020-01-01" },
    now,
  );
  assert.equal(stale.ok, true);
  assert.equal(stale.data.day, "2026-12-18");

  // Unknown dilinkGen dropped, non-UUIDv4 rejected
  const invalidId = validatePingPayload({ id: "not-a-uuid" }, now);
  assert.equal(invalidId.ok, false);

  const nonV4 = validatePingPayload({ id: "550e8400-e29b-11d4-a716-446655440000" }, now);
  assert.equal(nonV4.ok, false);
});

test("POST /ping stores ping idempotently, ignores IP/X-Device-Id, rejects invalid or oversized payloads", async () => {
  const db = createMockDb();
  const env = { DB: db, ADMIN_TOKEN: "secret-token-123" };
  const ctx = makeCtx();
  const uuid = "123e4567-e89b-42d3-a456-426614174000";

  const r1 = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/ping", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "CF-Connecting-IP": "1.2.3.4",
        "X-Device-Id": "should-never-be-stored",
      },
      body: JSON.stringify({ id: uuid, ver: "alpha-v50.1.0", dilinkGen: "dilink3" }),
    }),
    env,
    ctx,
  );
  assert.equal(r1.status, 204);
  assert.equal(db._dailyPings.size, 1);

  // Repeat ping same day updates optional non-empty metadata without duplicating row
  const r2 = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/ping", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ id: uuid, vehicleModel: "seal", androidSdk: 30 }),
    }),
    env,
    ctx,
  );
  assert.equal(r2.status, 204);
  assert.equal(db._dailyPings.size, 1);
  const stored = [...db._dailyPings.values()][0];
  assert.equal(stored.ver, "alpha-v50.1.0");
  assert.equal(stored.vehicle_model, "seal");
  assert.equal(stored.android_sdk, 30);
  assert.equal("ip" in stored, false);

  // Invalid UUID -> 400
  const rBad = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/ping", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ id: "bad" }),
    }),
    env,
    ctx,
  );
  assert.equal(rBad.status, 400);

  // Oversized body -> 413
  const rBig = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/ping", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ id: uuid, ver: "x".repeat(3000) }),
    }),
    env,
    ctx,
  );
  assert.equal(rBig.status, 413);
});

test("sanitizeRelease, rewriteReleaseAssetsForR2, and pickLatestApkRelease work correctly", () => {
  const fnosRel = sanitizeRelease({
    tag_name: "fnos-v2.0.0",
    name: "fnos v2.0.0",
    draft: false,
    prerelease: false,
    published_at: "2026-12-16T01:29:12Z",
    body: "NAS gateway",
    author: { login: "private-info" },
    assets: [
      {
        name: "overdrive-fnos-2.0.0.fpk",
        browser_download_url: "https://github.com/example/overdrive-fnos-2.0.0.fpk",
        size: 58000,
        download_count: 3,
        updated_at: "2026-12-16T01:29:12Z",
        content_type: "application/octet-stream",
      },
    ],
  });
  assert.equal("author" in fnosRel, false);
  assert.equal(fnosRel.assets[0].download_count, 3);

  const apkRel = sanitizeRelease(
    {
      tag_name: "v50.1.0-cn-sec",
      name: "v50.1.0",
      draft: false,
      prerelease: false,
      published_at: "2026-12-15T03:47:45Z",
      body: "x".repeat(5000),
      assets: [
        {
          name: "Overdrive-v50.1.0-cn-sec.apk",
          browser_download_url: "https://github.com/example/Overdrive-v50.1.0-cn-sec.apk",
          size: 125000000,
          download_count: 58,
          updated_at: "2026-12-15T03:47:45Z",
          content_type: "application/vnd.android.package-archive",
        },
      ],
    },
    "https://dl.komes2018.cloud/",
  );

  assert.equal(apkRel.body.length, 4096);
  assert.equal(
    apkRel.assets[0].browser_download_url,
    "https://dl.komes2018.cloud/v50.1.0-cn-sec/Overdrive-v50.1.0-cn-sec.apk",
  );
  assert.equal(apkRel.assets[0].download_count, 58);

  const dlSummary = summarizeGithubDownloads([fnosRel, apkRel]);
  assert.equal(dlSummary.releaseCount, 2);
  assert.equal(dlSummary.totalDownloads, 61);
  assert.equal(dlSummary.apkDownloads, 58);
  assert.equal(dlSummary.fpkDownloads, 3);
  assert.equal(dlSummary.byRelease[0].kind, "fpk");
  assert.equal(dlSummary.byRelease[1].kind, "apk");

  const braveheartPre = {
    tag_name: "braveheart",
    draft: false,
    prerelease: true,
    assets: [{ name: "Overdrive-braveheart-v50.2.1-cn-sec.apk" }],
  };
  const picked = pickLatestApkRelease([braveheartPre, fnosRel, apkRel]);
  assert.equal(picked.tag_name, "v50.1.0-cn-sec");

  // Non-APK assets are not rewritten by R2 helper
  const rewrittenMixed = rewriteReleaseAssetsForR2(
    [
      { name: "app.apk", browser_download_url: "https://gh/app.apk" },
      { name: "notes.txt", browser_download_url: "https://gh/notes.txt" },
    ],
    "v50.2.0",
    "https://dl.komes2018.cloud",
  );
  assert.equal(rewrittenMixed[0].browser_download_url, "https://dl.komes2018.cloud/v50.2.0/app.apk");
  assert.equal(rewrittenMixed[1].browser_download_url, "https://gh/notes.txt");
});

test("Streaming /dl/:tag/:filename proxies APK assets strictly and forwards Range/Content-Length", async () => {
  const db = createMockDb();
  const env = { DB: db, GITHUB_REPO: "komes2018/Overdrive-release-cn" };
  const ctx = makeCtx();
  const origFetch = globalThis.fetch;
  const seenCalls = [];

  globalThis.fetch = async (url, init = {}) => {
    seenCalls.push({ url: String(url), method: init.method || "GET", headers: init.headers || {} });
    if (String(url).includes("missing.apk")) {
      return new Response("Not Found", { status: 404 });
    }
    const payload = new Uint8Array([0x50, 0x4b, 0x03, 0x04, 0x14, 0x00]);
    const isRange = Boolean(init.headers && init.headers.Range);
    return new Response(init.method === "HEAD" ? null : payload, {
      status: isRange ? 206 : 200,
      headers: {
        "Content-Type": "application/vnd.android.package-archive",
        "Content-Length": String(payload.byteLength),
        ...(isRange ? { "Content-Range": "bytes 0-5/6" } : {}),
        "Accept-Ranges": "bytes",
      },
    });
  };

  try {
    // Reject non-apk, traversal, and extra path segments
    for (const badPath of [
      "/dl/braveheart/notes.txt",
      "/dl/braveheart/..%2Fevil.apk",
      "/dl/braveheart/a/b.apk",
      "/dl/bad%20tag!/app.apk",
    ]) {
      const r = await worker.fetch(new Request(`https://overdrive.komes2018.cloud${badPath}`), env, ctx);
      assert.equal(r.status, 400, badPath);
    }
    assert.equal(seenCalls.length, 0);

    // Valid GET streams payload & preserves Content-Length
    const okGet = await worker.fetch(
      new Request("https://overdrive.komes2018.cloud/dl/braveheart/Overdrive-braveheart-v50.2.1-cn-sec.apk"),
      env,
      ctx,
    );
    assert.equal(okGet.status, 200);
    assert.equal(okGet.headers.get("Content-Length"), "6");
    assert.equal(okGet.headers.get("Accept-Ranges"), "bytes");
    assert.equal(seenCalls[0].url, "https://github.com/komes2018/Overdrive-release-cn/releases/download/braveheart/Overdrive-braveheart-v50.2.1-cn-sec.apk");
    const bytes = new Uint8Array(await okGet.arrayBuffer());
    assert.deepEqual([...bytes], [0x50, 0x4b, 0x03, 0x04, 0x14, 0x00]);

    // Valid Range GET forwards Range and returns 206
    const okRange = await worker.fetch(
      new Request("https://overdrive.komes2018.cloud/dl/braveheart/Overdrive-braveheart-v50.2.1-cn-sec.apk", {
        headers: { Range: "bytes=0-5" },
      }),
      env,
      ctx,
    );
    assert.equal(okRange.status, 206);
    assert.equal(okRange.headers.get("Content-Range"), "bytes 0-5/6");

    // Upstream 404 propagates cleanly
    const notFound = await worker.fetch(
      new Request("https://overdrive.komes2018.cloud/dl/braveheart/missing.apk"),
      env,
      ctx,
    );
    assert.equal(notFound.status, 404);
    await ctx.flush();
  } finally {
    globalThis.fetch = origFetch;
  }
});

test("Releases proxy serves D1 cache hit, handles ETag 304, falls back to stale on 403, and filters /latest", async () => {
  const db = createMockDb();
  const env = { DB: db, GITHUB_REPO: "komes2018/Overdrive-release-cn", R2_PUBLIC_BASE_URL: "" };
  const ctx = makeCtx();
  const origFetch = globalThis.fetch;

  const sampleReleases = [
    {
      tag_name: "fnos-v2.0.0",
      draft: false,
      prerelease: false,
      published_at: "2026-12-16T00:00:00Z",
      body: "NAS",
      assets: [{ name: "overdrive.fpk", browser_download_url: "https://gh/overdrive.fpk", size: 100 }],
    },
    {
      tag_name: "v50.1.0-cn-sec",
      draft: false,
      prerelease: false,
      published_at: "2026-12-15T00:00:00Z",
      body: "APK",
      assets: [{ name: "Overdrive.apk", browser_download_url: "https://gh/Overdrive.apk", size: 200 }],
    },
  ];

  let fetchCalls = 0;
  let mode = "ok";
  globalThis.fetch = async (_url, init) => {
    fetchCalls++;
    if (mode === "ok") {
      return new Response(JSON.stringify(sampleReleases), {
        status: 200,
        headers: { ETag: '"etag-v1"' },
      });
    }
    if (mode === "304") {
      assert.equal(init.headers["If-None-Match"], '"etag-v1"');
      return new Response(null, { status: 304 });
    }
    return new Response("rate limited", { status: 403 });
  };

  try {
    // 1. MISS
    const res1 = await worker.fetch(new Request("https://overdrive.komes2018.cloud/releases"), env, ctx);
    assert.equal(res1.status, 200);
    assert.equal(res1.headers.get("X-Cache"), "MISS");
    assert.equal(fetchCalls, 1);

    // 2. HIT-D1 (no upstream fetch)
    const resLatest = await worker.fetch(
      new Request("https://overdrive.komes2018.cloud/releases/latest"),
      env,
      ctx,
    );
    assert.equal(resLatest.status, 200);
    assert.equal(resLatest.headers.get("X-Cache"), "HIT-D1");
    assert.equal(fetchCalls, 1);
    const latestJson = await resLatest.json();
    assert.equal(latestJson.tag_name, "v50.1.0-cn-sec");

    // 3. Expire cache & test 304 revalidation
    const cached = db._releaseCache.get("releases_list");
    cached.updated_at = 0;
    mode = "304";
    const resTag = await worker.fetch(
      new Request("https://overdrive.komes2018.cloud/releases/tags/v50.1.0-cn-sec"),
      env,
      ctx,
    );
    assert.equal(resTag.status, 200);
    assert.equal(resTag.headers.get("X-Cache"), "REVALIDATED-304");
    assert.equal(fetchCalls, 2);

    // 4. Expire cache & test 403 stale fallback
    db._releaseCache.get("releases_list").updated_at = 0;
    mode = "403";
    const resStale = await worker.fetch(new Request("https://overdrive.komes2018.cloud/releases"), env, ctx);
    assert.equal(resStale.status, 200);
    assert.equal(resStale.headers.get("X-Cache"), "STALE-D1");

    // 5. Missing tag (e.g. braveheart channel) returns 404 even when upstream is 403 rate-limited,
    // and with a fresh cached list makes zero upstream GitHub calls.
    const resMissingStale = await worker.fetch(
      new Request("https://overdrive.komes2018.cloud/releases/tags/braveheart"),
      env,
      ctx,
    );
    assert.equal(resMissingStale.status, 404);
    db._releaseCache.get("releases_list").updated_at = Date.now();
    const callsBeforeFreshMissing = fetchCalls;
    const resMissingFresh = await worker.fetch(
      new Request("https://overdrive.komes2018.cloud/releases/tags/braveheart"),
      env,
      ctx,
    );
    assert.equal(resMissingFresh.status, 404);
    assert.equal(fetchCalls, callsBeforeFreshMissing);

    // 6. Invalid tag -> 400
    const resBadTag = await worker.fetch(
      new Request("https://overdrive.komes2018.cloud/releases/tags/bad%20tag!"),
      env,
      ctx,
    );
    assert.equal(resBadTag.status, 400);

    await ctx.flush();
    assert.equal(db._updateChecks.size > 0, true);
  } finally {
    globalThis.fetch = origFetch;
  }
});

test("Stats auth enforces constant-time token check, query redirect cookie, and JSON aggregation", async () => {
  const db = createMockDb();
  const env = { DB: db, ADMIN_TOKEN: "super-secret-admin-token" };
  const ctx = makeCtx();
  const origFetch = globalThis.fetch;

  assert.equal(constantTimeEqual("abc", "abc"), true);
  assert.equal(constantTimeEqual("abc", "abd"), false);
  assert.equal(constantTimeEqual("abc", "ab"), false);

  // Unauthenticated /api/stats -> 401
  const unauthApi = await worker.fetch(new Request("https://overdrive.komes2018.cloud/api/stats"), env, ctx);
  assert.equal(unauthApi.status, 401);

  // Unauthenticated /stats -> 401 HTML
  const unauthHtml = await worker.fetch(new Request("https://overdrive.komes2018.cloud/stats"), env, ctx);
  assert.equal(unauthHtml.status, 401);

  // Query token redirects & sets HttpOnly cookie
  const queryLogin = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/stats?token=super-secret-admin-token"),
    env,
    ctx,
  );
  assert.equal(queryLogin.status, 302);
  assert.equal(queryLogin.headers.get("Location"), "/stats");
  const cookie = queryLogin.headers.get("Set-Cookie") || "";
  assert.match(cookie, /od_stats_token=/);
  assert.match(cookie, /HttpOnly/);

  // Seed one ping and query /api/stats via Bearer with mocked GitHub fetch
  await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/ping", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        id: "550e8400-e29b-41d4-a716-446655440000",
        ver: "alpha-v50.1.0",
        dilinkGen: "dilink3",
        vehicleModel: "sealudmi",
        androidSdk: 30,
      }),
    }),
    env,
    ctx,
  );

  // Pre-seed legacy cache without download_count to verify seamless refresh (no If-None-Match)
  db._releaseCache.set("releases_list", {
    cache_key: "releases_list",
    body: JSON.stringify([
      {
        tag_name: "v50.2.0-cn-sec",
        assets: [{ name: "Overdrive-v50.2.0-cn-sec.apk", browser_download_url: "https://gh/app.apk", size: 100 }],
      },
    ]),
    etag: '"legacy-etag"',
    updated_at: Date.now(),
  });

  let sawIfNoneMatch = false;
  globalThis.fetch = async (_url, init) => {
    if (init?.headers?.["If-None-Match"]) {
      sawIfNoneMatch = true;
    }
    return new Response(
      JSON.stringify([
        {
          tag_name: "v50.2.0-cn-sec",
          name: "v50.2.0-cn-sec",
          draft: false,
          published_at: "2026-12-18T13:31:19Z",
          assets: [
            {
              name: "Overdrive-v50.2.0-cn-sec.apk",
              browser_download_url: "https://gh/Overdrive-v50.2.0-cn-sec.apk",
              size: 125000000,
              download_count: 33,
            },
          ],
        },
        {
          tag_name: "fnos-v2.0.0",
          name: "fnos-v2.0.0",
          draft: false,
          published_at: "2026-12-16T01:29:12Z",
          assets: [
            {
              name: "overdrive-fnos-2.0.0.fpk",
              browser_download_url: "https://gh/overdrive-fnos-2.0.0.fpk",
              size: 56000,
              download_count: 3,
            },
          ],
        },
      ]),
      { status: 200, headers: { ETag: '"etag-v2"' } },
    );
  };

  try {
    const bearerReq = new Request("https://overdrive.komes2018.cloud/api/stats?days=7", {
      headers: { Authorization: "Bearer super-secret-admin-token" },
    });
    assert.deepEqual(parseAdminToken(bearerReq), {
      token: "super-secret-admin-token",
      source: "bearer",
    });

    const statsResp = await worker.fetch(bearerReq, env, ctx);
    assert.equal(statsResp.status, 200);
    assert.equal(sawIfNoneMatch, false);
    const statsJson = await statsResp.json();
    assert.equal(statsJson.windowDays, 7);
    assert.equal(statsJson.kpis.todayDau, 1);
    assert.equal(statsJson.dailyTrend.length, 7);
    assert.equal(statsJson.byVehicleModel[0].key, "sealudmi");
    assert.equal(statsJson.byVehicleModel[0].label, "宋 PLUS DM-i (Seal U DM-i)");
    assert.equal(statsJson.githubDownloads.ok, true);
    assert.equal(statsJson.githubDownloads.totalDownloads, 36);
    assert.equal(statsJson.githubDownloads.apkDownloads, 33);
    assert.equal(statsJson.githubDownloads.fpkDownloads, 3);
    assert.equal(statsJson.githubDownloads.byRelease.length, 2);
    assert.match(renderDashboardHtml(), /OverDrive 国内版装车统计看板/);
    assert.match(renderDashboardHtml(), /数据获取时间/);
    assert.match(renderDashboardHtml(), /GitHub 累计下载/);
    assert.equal(Number.isNaN(Date.parse(statsJson.generatedAt)), false);

    // Verify graceful degradation when GitHub is unavailable and cache is empty
    db._releaseCache.clear();
    globalThis.fetch = async () => new Response("upstream down", { status: 502 });
    const degradedResp = await worker.fetch(
      new Request("https://overdrive.komes2018.cloud/api/stats?days=7", {
        headers: { Authorization: "Bearer super-secret-admin-token" },
      }),
      env,
      ctx,
    );
    assert.equal(degradedResp.status, 200);
    const degradedJson = await degradedResp.json();
    assert.equal(degradedJson.kpis.todayDau, 1);
    assert.equal(degradedJson.githubDownloads.ok, false);
  } finally {
    globalThis.fetch = origFetch;
  }
});

test("GitHub token header and admin /api/cache/releases push and force refresh", async () => {
  const db = createMockDb();
  const env = {
    DB: db,
    ADMIN_TOKEN: "super-secret-admin-token",
    GITHUB_TOKEN: "ghp_test_token_123",
    GITHUB_REPO: "komes2018/Overdrive-release-cn",
    R2_PUBLIC_BASE_URL: "https://overdrive.komes2018.cloud/dl",
  };
  const ctx = { waitUntil(p) { return p; } };
  const origFetch = globalThis.fetch;

  try {
    let seenAuth = "";
    let fetchCalls = 0;
    let upstreamTag = "v50.2.1-cn-sec";
    globalThis.fetch = async (_url, init) => {
      fetchCalls++;
      seenAuth = init?.headers?.Authorization || "";
      return new Response(
        JSON.stringify([
          {
            tag_name: "braveheart",
            name: "Braveheart " + upstreamTag,
            prerelease: true,
            draft: false,
            published_at: "2026-12-21T12:40:47Z",
            assets: [
              {
                name: "Overdrive-braveheart-v50.2.2-cn-sec.apk",
                size: 97848551,
                updated_at: "2026-12-21T12:40:47Z",
                browser_download_url: "https://github.com/komes2018/Overdrive-release-cn/releases/download/braveheart/Overdrive-braveheart-v50.2.2-cn-sec.apk",
                download_count: 5,
              },
            ],
          },
        ]),
        { status: 200, headers: { "Content-Type": "application/json", ETag: '"etag-1"' } },
      );
    };

    // Unauthenticated cache refresh must be rejected
    const unauth = await worker.fetch(
      new Request("https://overdrive.komes2018.cloud/api/cache/releases", { method: "POST" }),
      env,
      ctx,
    );
    assert.equal(unauth.status, 401);

    // Push releases directly into D1 cache (bypasses GitHub fetch)
    const pushedResp = await worker.fetch(
      new Request("https://overdrive.komes2018.cloud/api/cache/releases", {
        method: "POST",
        headers: {
          Authorization: "Bearer super-secret-admin-token",
          "Content-Type": "application/json",
        },
        body: JSON.stringify({
          releases: [
            {
              tag_name: "braveheart",
              name: "OverDrive braveheart-v50.2.2",
              prerelease: true,
              draft: false,
              published_at: "2026-12-21T12:40:47Z",
              assets: [
                {
                  name: "Overdrive-braveheart-v50.2.2-cn-sec.apk",
                  size: 97848551,
                  updated_at: "2026-12-21T12:40:47Z",
                  browser_download_url: "https://github.com/komes2018/Overdrive-release-cn/releases/download/braveheart/Overdrive-braveheart-v50.2.2-cn-sec.apk",
                  download_count: 1,
                },
              ],
            },
            { tag_name: "draft-skip", draft: true, assets: [] },
          ],
        }),
      }),
      env,
      ctx,
    );
    assert.equal(pushedResp.status, 200);
    const pushedJson = await pushedResp.json();
    assert.equal(pushedJson.ok, true);
    assert.equal(pushedJson.mode, "pushed");
    assert.equal(pushedJson.releaseCount, 1);
    assert.equal(fetchCalls, 0);

    // Immediately readable from /releases/tags/braveheart with HIT-D1
    const tagResp = await worker.fetch(
      new Request("https://overdrive.komes2018.cloud/releases/tags/braveheart"),
      env,
      ctx,
    );
    assert.equal(tagResp.status, 200);
    assert.equal(tagResp.headers.get("X-Cache"), "HIT-D1");
    const tagJson = await tagResp.json();
    assert.equal(tagJson.assets[0].name, "Overdrive-braveheart-v50.2.2-cn-sec.apk");

    // Empty body forces upstream refresh even while D1 TTL is still fresh, sending Bearer GITHUB_TOKEN
    upstreamTag = "v50.2.2-refreshed";
    const refreshResp = await worker.fetch(
      new Request("https://overdrive.komes2018.cloud/api/cache/releases", {
        method: "POST",
        headers: { Authorization: "Bearer super-secret-admin-token" },
      }),
      env,
      ctx,
    );
    assert.equal(refreshResp.status, 200);
    const refreshJson = await refreshResp.json();
    assert.equal(refreshJson.mode, "refreshed");
    assert.equal(refreshJson.cacheStatus, "MISS");
    assert.equal(fetchCalls, 1);
    assert.equal(seenAuth, "Bearer ghp_test_token_123");

    const afterRefresh = await worker.fetch(
      new Request("https://overdrive.komes2018.cloud/releases/tags/braveheart"),
      env,
      ctx,
    );
    assert.equal(afterRefresh.status, 200);
    assert.equal((await afterRefresh.json()).name, "Braveheart v50.2.2-refreshed");

    // When upstream fails during force refresh, endpoint returns 502 (no silent STALE-D1 fallback)
    globalThis.fetch = async () => new Response("rate limited", { status: 403 });
    const failResp = await worker.fetch(
      new Request("https://overdrive.komes2018.cloud/api/cache/releases", {
        method: "POST",
        headers: { Authorization: "Bearer super-secret-admin-token" },
      }),
      env,
      ctx,
    );
    assert.equal(failResp.status, 502);
    const failJson = await failResp.json();
    assert.equal(failJson.ok, false);
    assert.equal(failJson.upstreamStatus, 403);
  } finally {
    globalThis.fetch = origFetch;
  }
});

test("log code helpers, header sanitization, base64 roundtrip, and payload validation", () => {
  const code = generateLogCode(() => new Uint8Array([0, 1, 2, 3, 4, 5, 6, 7]));
  assert.match(code, /^[23456789ABCDEFGHJKMNPQRSTUVWXYZ]{4}-[23456789ABCDEFGHJKMNPQRSTUVWXYZ]{4}$/);
  assert.equal(normalizeLogCode("  7f3k9qx2 "), "7F3K-9QX2");
  assert.equal(normalizeLogCode("7f3k-9qx2"), "7F3K-9QX2");
  assert.equal(normalizeLogCode("0O1I-LLLL"), null);
  assert.equal(normalizeLogCode("ABC"), null);

  const meta = sanitizeLogHeaders(
    new Headers({
      "Content-Type": "application/zip",
      "X-Overdrive-Kind": "bundle",
      "X-Overdrive-Daemon": "ALL",
      "X-Overdrive-Version": "braveheart-v50.2.7",
      "X-Overdrive-Dilink": "DiLink4",
      "X-Overdrive-Model": "SealUDmi",
      "X-Overdrive-Sdk": "29",
      "X-Overdrive-Issue": "SENTRY",
    }),
  );
  assert.equal(meta.kind, "bundle");
  assert.equal(meta.daemon, "all");
  assert.equal(meta.dilinkGen, "dilink4");
  assert.equal(meta.vehicleModel, "sealudmi");
  assert.equal(meta.androidSdk, 29);
  assert.equal(meta.issueTag, "sentry");

  const sample = new Uint8Array(64 * 1024);
  for (let i = 0; i < sample.length; i++) sample[i] = i & 0xff;
  assert.deepEqual(base64ToBytes(bytesToBase64(sample)), sample);

  assert.equal(validateLogPayload(new Uint8Array(0), "bundle", "", "application/zip").status, 400);
  assert.equal(validateLogPayload(new Uint8Array([1, 2, 3, 4]), "bundle", "", "application/zip").status, 400);
  assert.equal(validateLogPayload(new Uint8Array([0x50, 0x4b, 0x03, 0x04, 0x00]), "bundle", "", "application/zip").status, 400);
  assert.equal(validateLogPayload(makeFakeZip(26), "bundle", "", "application/zip").ok, true);
  assert.equal(validateLogPayload(new Uint8Array([1, 2]), "single", "gzip", "application/octet-stream").status, 400);
  assert.equal(validateLogPayload(new Uint8Array([0x1f, 0x8b, 0x08]), "single", "gzip", "application/octet-stream").ok, true);
  assert.equal(
    validateLogPayload(new Uint8Array(MAX_LOG_UPLOAD_BYTES + 1), "single", "", "text/plain").status,
    413,
  );
});

test("POST /logs/upload stores chunked ZIP bundles and serves authenticated download/query/delete", async () => {
  const db = createMockDb();
  const env = { DB: db, ADMIN_TOKEN: "test-example-admin-token" };
  const ctx = makeCtx();

  // Build > 1 chunk fake ZIP (> 384 KiB) with valid PK\x03\x04 magic and EOCD trailer
  const zipBytes = makeFakeZip(LOG_CHUNK_RAW_BYTES + 5000);

  const uploadResp = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/logs/upload", {
      method: "POST",
      headers: {
        "Content-Type": "application/zip",
        "X-Overdrive-Kind": "bundle",
        "X-Overdrive-Daemon": "all",
        "X-Overdrive-Version": "v50.2.7",
        "X-Overdrive-Dilink": "dilink4",
        "X-Overdrive-Model": "sealudmi",
        "X-Overdrive-Sdk": "29",
        "X-Overdrive-Issue": "sentry",
        "CF-Connecting-IP": "1.2.3.4",
      },
      body: zipBytes,
    }),
    env,
    ctx,
  );
  await ctx.flush();
  assert.equal(uploadResp.status, 200);
  const uploadJson = await uploadResp.json();
  assert.equal(uploadJson.ok, true);
  assert.equal(uploadJson.kind, "bundle");
  assert.equal(uploadJson.size, zipBytes.byteLength);
  assert.ok(normalizeLogCode(uploadJson.code));
  assert.equal(db._supportLogChunks.size, 2);

  // Unauthenticated reads/deletes must return 401
  assert.equal(
    (await worker.fetch(new Request("https://overdrive.komes2018.cloud/api/logs"), env, ctx)).status,
    401,
  );
  assert.equal(
    (await worker.fetch(new Request(`https://overdrive.komes2018.cloud/api/logs/${uploadJson.code}/download`), env, ctx)).status,
    401,
  );
  assert.equal(
    (await worker.fetch(new Request(`https://overdrive.komes2018.cloud/api/logs/${uploadJson.code}`, { method: "DELETE" }), env, ctx)).status,
    401,
  );

  // Lookup accepts lowercase without hyphen
  const looseCode = uploadJson.code.replace("-", "").toLowerCase();
  const listResp = await worker.fetch(
    new Request(`https://overdrive.komes2018.cloud/api/logs?code=${looseCode}`, {
      headers: { Authorization: "Bearer test-example-admin-token" },
    }),
    env,
    ctx,
  );
  assert.equal(listResp.status, 200);
  const listJson = await listResp.json();
  assert.equal(listJson.logs.length, 1);
  assert.equal(listJson.logs[0].code, uploadJson.code);
  assert.equal(listJson.logs[0].issueLabel, "驻车哨兵");
  assert.equal(listJson.logs[0].dilinkLabel, "DiLink 4.0");
  assert.equal(listJson.logs[0].vehicleLabel, "宋 PLUS DM-i (Seal U DM-i)");

  // Download returns exact byte-for-byte ZIP payload
  const dlResp = await worker.fetch(
    new Request(`https://overdrive.komes2018.cloud/api/logs/${looseCode}/download`, {
      headers: { Authorization: "Bearer test-example-admin-token" },
    }),
    env,
    ctx,
  );
  assert.equal(dlResp.status, 200);
  assert.equal(dlResp.headers.get("Content-Type"), "application/zip");
  assert.match(dlResp.headers.get("Content-Disposition") || "", new RegExp(`overdrive-diag-${uploadJson.code}\\.zip`));
  const dlBytes = new Uint8Array(await dlResp.arrayBuffer());
  assert.deepEqual(dlBytes, zipBytes);

  // Delete removes both metadata and chunks
  const badEncDl = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/api/logs/%E0%A4%A/download", {
      headers: { Authorization: "Bearer test-example-admin-token" },
    }),
    env,
    ctx,
  );
  assert.equal(badEncDl.status, 400);
  const badEncDel = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/api/logs/%E0%A4%A", {
      method: "DELETE",
      headers: { Authorization: "Bearer test-example-admin-token" },
    }),
    env,
    ctx,
  );
  assert.equal(badEncDel.status, 400);

  const delResp = await worker.fetch(
    new Request(`https://overdrive.komes2018.cloud/api/logs/${looseCode}`, {
      method: "DELETE",
      headers: { Authorization: "Bearer test-example-admin-token" },
    }),
    env,
    ctx,
  );
  assert.equal(delResp.status, 200);
  assert.equal((await delResp.json()).deleted, true);
  assert.equal(db._supportLogs.size, 0);
  assert.equal(db._supportLogChunks.size, 0);
});

test("POST /upload supports gzip single logs with streaming decompression on download, expiry pruning, and rate limit", async () => {
  const db = createMockDb();
  const env = { DB: db, ADMIN_TOKEN: "test-example-admin-token" };
  const ctx = makeCtx();

  const rawText = "2026-12-24 camera ok\nsecond line 中文测试\n";
  const gzBuf = await new Response(
    new Response(rawText).body.pipeThrough(new CompressionStream("gzip")),
  ).arrayBuffer();

  // Compat /upload endpoint
  const up = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/upload", {
      method: "POST",
      headers: {
        "Content-Type": "application/octet-stream",
        "X-Overdrive-Kind": "single",
        "X-Overdrive-Encoding": "gzip",
        "X-Overdrive-Daemon": "camera",
      },
      body: gzBuf,
    }),
    env,
    ctx,
  );
  assert.equal(up.status, 200);
  const upJson = await up.json();

  const dl = await worker.fetch(
    new Request(`https://overdrive.komes2018.cloud/api/logs/${upJson.code}/download`, {
      headers: { Authorization: "Bearer test-example-admin-token" },
    }),
    env,
    ctx,
  );
  assert.equal(dl.status, 200);
  assert.equal(dl.headers.get("Content-Type"), "text/plain; charset=utf-8");
  assert.equal(await dl.text(), rawText);

  // Expired record is pruned on next query
  db._supportLogs.set("AAAA-BBBB", {
    code: "AAAA-BBBB",
    kind: "bundle",
    daemon: "all",
    created_at: Date.now() - 8 * 24 * 3600 * 1000,
    expires_at: Date.now() - 1000,
  });
  db._supportLogChunks.set("AAAA-BBBB::0", { code: "AAAA-BBBB", chunk_index: 0, data_b64: "AAAA" });
  const listAfterPrune = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/api/logs", {
      headers: { Authorization: "Bearer test-example-admin-token" },
    }),
    env,
    ctx,
  );
  assert.equal((await listAfterPrune.json()).logs.length, 1);
  assert.equal(db._supportLogs.has("AAAA-BBBB"), false);
  assert.equal(db._supportLogChunks.has("AAAA-BBBB::0"), false);

  // Hourly rate limit (60 total)
  const now = Date.now();
  for (let i = 0; i < MAX_LOGS_PER_HOUR; i++) {
    db._supportLogs.set(`RL-${i}`, { code: `RL-${i}`, created_at: now - 1000, expires_at: now + 3600_000 });
  }
  const limited = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/logs/upload", {
      method: "POST",
      headers: { "Content-Type": "application/zip", "X-Overdrive-Kind": "bundle" },
      body: makeFakeZip(30),
    }),
    env,
    ctx,
  );
  assert.equal(limited.status, 429);
});

test("/logs page auth redirect, next whitelist, and rendered HTML links", async () => {
  const db = createMockDb();
  const env = { DB: db, ADMIN_TOKEN: "test-example-admin-token" };
  const ctx = makeCtx();

  const unauthPage = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/logs"),
    env,
    ctx,
  );
  assert.equal(unauthPage.status, 401);
  const loginHtml = await unauthPage.text();
  assert.ok(loginHtml.includes('name="next" value="/logs"'));

  const loginOk = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/stats/login", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: "token=test-example-admin-token&next=/logs",
    }),
    env,
    ctx,
  );
  assert.equal(loginOk.status, 302);
  assert.equal(loginOk.headers.get("Location"), "/logs");

  const loginBadNext = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/stats/login", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: "token=test-example-admin-token&next=https://evil.example",
    }),
    env,
    ctx,
  );
  assert.equal(loginBadNext.status, 302);
  assert.equal(loginBadNext.headers.get("Location"), "/stats");

  const queryAuth = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/logs?token=test-example-admin-token"),
    env,
    ctx,
  );
  assert.equal(queryAuth.status, 302);
  assert.equal(queryAuth.headers.get("Location"), "/logs");
  assert.match(queryAuth.headers.get("Set-Cookie") || "", /od_stats_token=/);

  const logsPage = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/logs", {
      headers: { Authorization: "Bearer test-example-admin-token" },
    }),
    env,
    ctx,
  );
  assert.equal(logsPage.status, 200);
  const html = await logsPage.text();
  assert.equal(html, renderLogsHtml());
  assert.ok(html.includes('href="/stats"'));
  assert.ok(renderDashboardHtml().includes('href="/logs"'));
});

test("/dl-asset streams allowlisted runtime binaries with Range support and does not pollute APK dl stats", async () => {
  assert.equal(RUNTIME_ASSET_ALLOWLIST.has("libzrok.so"), true);
  assert.equal(RUNTIME_ASSET_ALLOWLIST.has("libsingbox.so"), true);
  assert.equal(RUNTIME_ASSET_ALLOWLIST.has("Overdrive.apk"), false);

  const db = createMockDb();
  const env = { DB: db, GITHUB_REPO: "komes2018/Overdrive-release-cn" };
  const ctx = makeCtx();

  // Reject non-allowlisted filename and path traversal
  const badName = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/dl-asset/runtime-assets-v1/libevil.so"),
    env,
    ctx,
  );
  assert.equal(badName.status, 400);

  const badPath = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/dl-asset/runtime-assets-v1/sub/libzrok.so"),
    env,
    ctx,
  );
  assert.equal(badPath.status, 400);

  const origFetch = globalThis.fetch;
  const seenCalls = [];
  globalThis.fetch = async (url, init = {}) => {
    seenCalls.push({ url: String(url), method: init.method, headers: init.headers || {} });
    if (init.headers && init.headers.Range === "bytes=4-7") {
      return new Response(new Uint8Array([0x04, 0x05, 0x06, 0x07]), {
        status: 206,
        headers: {
          "Content-Length": "4",
          "Content-Range": "bytes 4-7/8",
          "Accept-Ranges": "bytes",
        },
      });
    }
    return new Response(new Uint8Array([0x7f, 0x45, 0x4c, 0x46]), {
      status: 200,
      headers: {
        "Content-Length": "4",
        "Accept-Ranges": "bytes",
        ETag: '"test-etag"',
      },
    });
  };
  try {
    const res = await worker.fetch(
      new Request("https://overdrive.komes2018.cloud/dl-asset/runtime-assets-v1/libzrok.so"),
      env,
      ctx,
    );
    assert.equal(res.status, 200);
    assert.equal(res.headers.get("Content-Type"), "application/octet-stream");
    assert.equal(res.headers.get("Cache-Control"), "public, max-age=86400");
    assert.equal(res.headers.get("Accept-Ranges"), "bytes");
    assert.equal(
      seenCalls[0].url,
      "https://github.com/komes2018/Overdrive-release-cn/releases/download/runtime-assets-v1/libzrok.so",
    );
    const bytes = new Uint8Array(await res.arrayBuffer());
    assert.deepEqual([...bytes], [0x7f, 0x45, 0x4c, 0x46]);

    // Range resume + HEAD
    const partial = await worker.fetch(
      new Request("https://overdrive.komes2018.cloud/dl-asset/runtime-assets-v1/libsingbox.so", {
        headers: { Range: "bytes=4-7" },
      }),
      env,
      ctx,
    );
    assert.equal(partial.status, 206);
    assert.equal(partial.headers.get("Content-Range"), "bytes 4-7/8");
    assert.deepEqual([...new Uint8Array(await partial.arrayBuffer())], [0x04, 0x05, 0x06, 0x07]);

    const head = await worker.fetch(
      new Request("https://overdrive.komes2018.cloud/dl-asset/runtime-assets-v1/libzrok.so", {
        method: "HEAD",
      }),
      env,
      ctx,
    );
    assert.equal(head.status, 200);
    assert.equal((await head.arrayBuffer()).byteLength, 0);

    // R2_PUBLIC_BASE_URL pointing at /dl (used by deploy.py for APKs) must NOT hijack /dl-asset
    const apkR2Env = { ...env, R2_PUBLIC_BASE_URL: "https://overdrive.komes2018.cloud/dl" };
    const apkR2Res = await worker.fetch(
      new Request("https://overdrive.komes2018.cloud/dl-asset/runtime-assets-v1/libzrok.so"),
      apkR2Env,
      ctx,
    );
    assert.equal(apkR2Res.status, 200);
    assert.equal(
      seenCalls[seenCalls.length - 1].url,
      "https://github.com/komes2018/Overdrive-release-cn/releases/download/runtime-assets-v1/libzrok.so",
    );

    // Dedicated ASSET_R2_PUBLIC_BASE_URL routes directly to R2
    const r2Env = { ...env, ASSET_R2_PUBLIC_BASE_URL: "https://dl.komes2018.cloud/" };
    const r2Res = await worker.fetch(
      new Request("https://overdrive.komes2018.cloud/dl-asset/runtime-assets-v1/libsingbox.so"),
      r2Env,
      ctx,
    );
    assert.equal(r2Res.status, 200);
    assert.equal(
      seenCalls[seenCalls.length - 1].url,
      "https://dl.komes2018.cloud/runtime-assets-v1/libsingbox.so",
    );

    // Must not count as APK /dl/ download
    assert.equal(db._updateChecks.size, 0);
  } finally {
    globalThis.fetch = origFetch;
  }
});

test("validateCompanionPingPayload validates fields, clamps sdk, and normalizes stale day", () => {
  const now = new Date("2026-12-27T12:00:00Z");

  const valid = validateCompanionPingPayload(
    {
      id: "550E8400-E29B-41D4-A716-446655440000",
      day: "2026-12-27",
      ver: "2.3.0",
      connMode: "EasyTier",
      deviceBrand: "Xiaomi",
      androidSdk: 35,
      carVer: "51.0.2",
    },
    now,
  );
  assert.equal(valid.ok, true);
  assert.deepEqual(valid.data, {
    id: "550e8400-e29b-41d4-a716-446655440000",
    day: "2026-12-27",
    ver: "2.3.0",
    connMode: "easytier",
    deviceBrand: "xiaomi",
    androidSdk: 35,
    carVer: "51.0.2",
  });

  // Unknown connMode & bad brand dropped; stale day normalized; sdk clamped
  const sanitized = validateCompanionPingPayload(
    {
      id: "550e8400-e29b-41d4-a716-446655440000",
      day: "2019-05-01",
      ver: "2.3.0/bad!",
      connMode: "bluetooth",
      deviceBrand: "bad brand!",
      androidSdk: 99,
      carVer: "v51.0.0*",
    },
    now,
  );
  assert.equal(sanitized.ok, true);
  assert.deepEqual(sanitized.data, {
    id: "550e8400-e29b-41d4-a716-446655440000",
    day: "2026-12-27",
    ver: "2.3.0bad",
    connMode: "",
    deviceBrand: "",
    androidSdk: 60,
    carVer: "v51.0.0",
  });

  assert.equal(validateCompanionPingPayload({ id: "bad-id" }, now).ok, false);
  assert.equal(validateCompanionPingPayload(null, now).ok, false);
});

test("POST /companion/ping is isolated from daily_pings and feeds /api/stats companion section", async () => {
  const db = createMockDb();
  const env = { DB: db, ADMIN_TOKEN: "test-example-admin-token" };
  const ctx = makeCtx();
  const carId = "123e4567-e89b-42d3-a456-426614174000";
  const appId = "223e4567-e89b-42d3-a456-426614174000";

  // Non-POST rejected
  const getRes = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/companion/ping", { method: "GET" }),
    env,
    ctx,
  );
  assert.equal(getRes.status, 405);

  // Car ping
  const carPing = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/ping", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ id: carId, ver: "51.0.0", dilinkGen: "dilink5" }),
    }),
    env,
    ctx,
  );
  assert.equal(carPing.status, 204);

  // Companion ping (ignores IP/device id headers)
  const r1 = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/companion/ping", {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "CF-Connecting-IP": "1.2.3.4",
        "X-Device-Id": "should-ignore",
      },
      body: JSON.stringify({
        id: appId,
        ver: "2.3.0",
        connMode: "lan",
        deviceBrand: "huawei",
        androidSdk: 34,
      }),
    }),
    env,
    ctx,
  );
  assert.equal(r1.status, 204);

  // Idempotent update on same day fills carVer without clobbering existing fields
  const r2 = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/companion/ping", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        id: appId,
        carVer: "51.0.2",
        connMode: "",
      }),
    }),
    env,
    ctx,
  );
  assert.equal(r2.status, 204);
  assert.equal(db._dailyPings.size, 1);
  assert.equal(db._companionDailyPings.size, 1);
  const stored = [...db._companionDailyPings.values()][0];
  assert.equal(stored.ver, "2.3.0");
  assert.equal(stored.conn_mode, "lan");
  assert.equal(stored.device_brand, "huawei");
  assert.equal(stored.android_sdk, 34);
  assert.equal(stored.car_ver, "51.0.2");
  assert.equal("ip" in stored, false);

  // Invalid UUID / oversized payload
  const badRes = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/companion/ping", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ id: "nope" }),
    }),
    env,
    ctx,
  );
  assert.equal(badRes.status, 400);

  const bigRes = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/companion/ping", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ id: appId, ver: "x".repeat(3000) }),
    }),
    env,
    ctx,
  );
  assert.equal(bigRes.status, 413);

  // Verify /api/stats separates car vs companion cleanly
  const statsRes = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/api/stats?days=7", {
      headers: { Authorization: "Bearer test-example-admin-token" },
    }),
    env,
    ctx,
  );
  assert.equal(statsRes.status, 200);
  const stats = await statsRes.json();
  assert.equal(stats.kpis.todayDau, 1);
  assert.equal(stats.kpis.totalUniqueInstalls, 1);
  assert.ok(stats.companion);
  assert.equal(stats.companion.kpis.todayDau, 1);
  assert.equal(stats.companion.kpis.totalUniqueInstalls, 1);
  assert.equal(stats.companion.dailyTrend.length, 7);
  assert.equal(stats.companion.byVersion[0].key, "2.3.0");
  assert.equal(stats.companion.byConnMode[0].label, "家庭 Wi-Fi 直连");
  assert.equal(stats.companion.byDeviceBrand[0].key, "huawei");
  assert.equal(stats.companion.byAndroidSdk[0].label, "Android 14 (API 34)");
  assert.equal(stats.companion.byCarVersion[0].key, "51.0.2");

  // Verify /stats HTML includes tab switcher & companion panel IDs
  const html = renderDashboardHtml();
  assert.ok(html.includes('id="tabCar"'));
  assert.ok(html.includes('id="tabCompanion"'));
  assert.ok(html.includes('id="panelCar"'));
  assert.ok(html.includes('id="panelCompanion"'));
  assert.ok(html.includes('id="ckToday"'));
  assert.ok(html.includes('id="cTrendSvg"'));
  assert.ok(html.includes('id="cListCarVer"'));
});

test("POST /logs/upload supports companion/companion-car daemons and control/app issue tags", async () => {
  const db = createMockDb();
  const env = { DB: db, ADMIN_TOKEN: "test-example-admin-token" };
  const ctx = makeCtx();
  const fakeZip = makeFakeZip(32);

  const up1 = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/logs/upload", {
      method: "POST",
      headers: {
        "Content-Type": "application/zip",
        "X-Overdrive-Kind": "bundle",
        "X-Overdrive-Daemon": "companion-car",
        "X-Overdrive-Version": "app-2.3.0 + car-51.0.2",
        "X-Overdrive-Issue": "control",
        "X-Overdrive-Sdk": "35",
      },
      body: fakeZip,
    }),
    env,
    ctx,
  );
  assert.equal(up1.status, 200);
  const j1 = await up1.json();
  assert.equal(j1.ok, true);
  assert.equal(j1.daemon, "companion-car");

  const up2 = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/logs/upload", {
      method: "POST",
      headers: {
        "Content-Type": "application/zip",
        "X-Overdrive-Kind": "bundle",
        "X-Overdrive-Daemon": "companion",
        "X-Overdrive-Version": "app-2.3.0",
        "X-Overdrive-Issue": "app",
        "X-Overdrive-Sdk": "34",
      },
      body: fakeZip,
    }),
    env,
    ctx,
  );
  assert.equal(up2.status, 200);
  const j2 = await up2.json();
  assert.equal(j2.ok, true);
  assert.equal(j2.daemon, "companion");

  const listRes = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/api/logs", {
      headers: { Authorization: "Bearer test-example-admin-token" },
    }),
    env,
    ctx,
  );
  assert.equal(listRes.status, 200);
  const { logs } = await listRes.json();
  const byDaemon = new Map(logs.map((r) => [r.daemon, r]));
  assert.equal(byDaemon.get("companion-car").issueLabel, "远程控车/车况");
  assert.equal(byDaemon.get("companion-car").appVersion, "app-2.3.0 + car-51.0.2");
  assert.equal(byDaemon.get("companion").issueLabel, "App 闪退/界面");

  const logsHtml = renderLogsHtml();
  assert.ok(logsHtml.includes("App+车机合包"));
  assert.ok(logsHtml.includes("App 诊断包"));
  assert.ok(logsHtml.includes("车机整包 ZIP"));
});

test("chunked oversized uploads and logins return 413 without Content-Length", async () => {
  const db = createMockDb();
  const env = { DB: db, ADMIN_TOKEN: "test-example-admin-token" };
  const ctx = makeCtx();
  const hugeStream = new ReadableStream({
    start(controller) {
      controller.enqueue(new Uint8Array(1024 * 1024 + 10));
      controller.enqueue(new Uint8Array(1024 * 1024 + 10));
      controller.close();
    },
  });
  const resp = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/logs/upload", {
      method: "POST",
      headers: { "Content-Type": "application/zip", "X-Overdrive-Kind": "bundle" },
      body: hugeStream,
      duplex: "half",
    }),
    env,
    ctx,
  );
  assert.equal(resp.status, 413);

  const loginStream = new ReadableStream({
    start(controller) {
      controller.enqueue(new Uint8Array(5000));
      controller.close();
    },
  });
  const loginResp = await worker.fetch(
    new Request("https://overdrive.komes2018.cloud/stats/login", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: loginStream,
      duplex: "half",
    }),
    env,
    ctx,
  );
  assert.equal(loginResp.status, 413);
});
