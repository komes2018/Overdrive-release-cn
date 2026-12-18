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
