-- Indexes used by scheduled retention cleanup.
-- Safe to apply to existing FED-MINAL D1 databases.
CREATE INDEX IF NOT EXISTS sessions_expiry_idx ON sessions(expires_at);
CREATE INDEX IF NOT EXISTS sessions_revoked_expiry_idx ON sessions(revoked_at, expires_at);
CREATE INDEX IF NOT EXISTS github_oauth_states_expiry_idx ON github_oauth_states(expires_at);
CREATE INDEX IF NOT EXISTS rate_limits_window_idx ON rate_limits(window_start);
