-- Apply once to an existing FED-MINAL D1 database before deploying the OAuth handoff Worker update.
ALTER TABLE github_oauth_states ADD COLUMN flow_hash TEXT;

CREATE TABLE IF NOT EXISTS github_oauth_handoffs (
  flow_hash TEXT PRIMARY KEY,
  user_id TEXT REFERENCES users(id) ON DELETE CASCADE,
  expires_at INTEGER NOT NULL,
  completed_at INTEGER
);
CREATE INDEX IF NOT EXISTS github_oauth_handoffs_expiry_idx ON github_oauth_handoffs(expires_at);
