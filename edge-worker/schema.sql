CREATE TABLE IF NOT EXISTS daily_pings (
  day TEXT NOT NULL,
  install_id TEXT NOT NULL,
  ver TEXT NOT NULL DEFAULT '',
  dilink_gen TEXT NOT NULL DEFAULT '',
  vehicle_model TEXT NOT NULL DEFAULT '',
  android_sdk INTEGER NOT NULL DEFAULT 0,
  first_seen_at TEXT NOT NULL,
  PRIMARY KEY (day, install_id)
);

CREATE INDEX IF NOT EXISTS idx_daily_pings_day ON daily_pings(day);
CREATE INDEX IF NOT EXISTS idx_daily_pings_install_day ON daily_pings(install_id, day);

CREATE TABLE IF NOT EXISTS daily_update_checks (
  day TEXT NOT NULL,
  endpoint TEXT NOT NULL,
  hits INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (day, endpoint)
);

CREATE TABLE IF NOT EXISTS release_cache (
  cache_key TEXT PRIMARY KEY,
  body TEXT NOT NULL,
  etag TEXT NOT NULL DEFAULT '',
  updated_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS support_logs (
  code TEXT PRIMARY KEY,
  kind TEXT NOT NULL DEFAULT 'bundle',
  daemon TEXT NOT NULL DEFAULT 'all',
  app_version TEXT NOT NULL DEFAULT '',
  dilink_gen TEXT NOT NULL DEFAULT '',
  vehicle_model TEXT NOT NULL DEFAULT '',
  android_sdk INTEGER NOT NULL DEFAULT 0,
  issue_tag TEXT NOT NULL DEFAULT '',
  content_type TEXT NOT NULL DEFAULT 'application/zip',
  content_encoding TEXT NOT NULL DEFAULT '',
  byte_size INTEGER NOT NULL DEFAULT 0,
  chunk_count INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_support_logs_created_at ON support_logs(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_support_logs_expires_at ON support_logs(expires_at);

CREATE TABLE IF NOT EXISTS support_log_chunks (
  code TEXT NOT NULL,
  chunk_index INTEGER NOT NULL,
  data_b64 TEXT NOT NULL,
  PRIMARY KEY (code, chunk_index)
);

CREATE TABLE IF NOT EXISTS companion_daily_pings (
  day TEXT NOT NULL,
  install_id TEXT NOT NULL,
  ver TEXT NOT NULL DEFAULT '',
  conn_mode TEXT NOT NULL DEFAULT '',
  device_brand TEXT NOT NULL DEFAULT '',
  android_sdk INTEGER NOT NULL DEFAULT 0,
  car_ver TEXT NOT NULL DEFAULT '',
  first_seen_at TEXT NOT NULL,
  PRIMARY KEY (day, install_id)
);

CREATE INDEX IF NOT EXISTS idx_companion_daily_pings_day ON companion_daily_pings(day);
CREATE INDEX IF NOT EXISTS idx_companion_daily_pings_install_day ON companion_daily_pings(install_id, day);
