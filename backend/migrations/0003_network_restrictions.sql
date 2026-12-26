ALTER TABLE ip_restrictions ADD COLUMN target_user_id TEXT REFERENCES users(id);

CREATE TABLE IF NOT EXISTS user_networks (
  user_id TEXT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
  ip_hash TEXT NOT NULL,
  last_seen_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS user_networks_last_seen_idx ON user_networks(last_seen_at);
