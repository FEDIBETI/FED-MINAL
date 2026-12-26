# FED-MINAL online backend (v0.3.0 development)

This is the Cloudflare Workers + D1 backend foundation. It is not deployed yet.

## Included in this foundation
- D1 schema for unique case-insensitive usernames, password accounts, GitHub identity fields, roles, sessions, moderation actions, IP-restriction records and audit events.
- Registration and login with server-side PBKDF2-HMAC-SHA-256 password hashing (310,000 iterations), random salts and opaque 256-bit sessions. The raw session token is returned once; only its SHA-256 hash is stored.
- Per-IP rate limits for registration, password login and GitHub OAuth start/callback. IP identifiers are HMAC-hashed with `IP_HASH_SECRET`; raw IP addresses are not stored in the rate-limit table.
- Enforcement of active IP restriction records before protected API routes.
- Logout and current-account endpoints.
- Creator-only overview, user search, audit listing and account status changes.
- Account status changes revoke all target sessions. Creator accounts cannot be moderated through this endpoint; a creator cannot modify their own account.
- No credentials or privileged authorization are embedded in the Android app.

## Required Cloudflare setup
1. Create a Cloudflare D1 database named `fed-minal`.
2. For a new database, apply `schema.sql` using `wrangler d1 execute fed-minal --remote --file=backend/schema.sql`. For an existing database, apply the incremental migration `migrations/0002_github_oauth_handoff.sql` before deploying the updated Worker: `wrangler d1 execute fed-minal --remote --file=backend/migrations/0002_github_oauth_handoff.sql`.
3. Replace the placeholder database ID in `wrangler.toml`.
4. Configure secrets with Wrangler: `SESSION_SECRET`, `IP_HASH_SECRET`, `GITHUB_CLIENT_ID`, `GITHUB_CLIENT_SECRET`, and `CREATOR_GITHUB_ID` (the numeric GitHub account ID for `FEDIBETI`, verified independently from GitHub).
5. Deploy from this directory with Wrangler.

Do not put secret values in GitHub files, Android resources, or the APK. Do not share them in chat.

## Important implementation status
The API foundation is not yet production-ready. GitHub OAuth login/link/unlink now use single-use state values, PKCE, server-side GitHub identity verification, and the configured numeric `CREATOR_GITHUB_ID`. The Android app receives only a short-lived flow ID; the callback stores the verified account against a one-time handoff, and the app retrieves its session through `POST /auth/github/poll`. The browser callback never displays or redirects with the session token. A matching verified identity is the only path that can receive the Creator role; unlinking GitHub removes that role. The current rate limits and IP restriction lookup are an initial abuse-control layer, not a complete anti-abuse system. User report submission and Creator report review endpoints are now present. Account appeals can now be submitted by a suspended/banned password-account owner and reviewed by the Creator; approval restores the account but does not restore old sessions. Creator-facing IP restriction management, role delegation, privacy retention controls, stronger automated tests, and end-to-end deployment testing remain before public account registration is enabled.

## API (current foundation)
- `GET /health`
- `POST /auth/register` JSON: `{"username":"...","password":"..."}`
- `POST /auth/login` JSON: `{"username":"...","password":"..."}`
- `GET /auth/github/start?mode=login` to begin GitHub login; use `mode=link` with an existing Bearer session to link an identity. The response contains an authorization URL and short-lived one-time flow ID.
- `GET /auth/github/callback` (GitHub OAuth callback; completes verification without exposing a session token)
- `POST /auth/github/poll` JSON: `{"flowId":"..."}` (returns pending status or consumes the one-time handoff and creates a FED-MINAL session)
- `POST /auth/github/unlink` with Bearer session (requires a password account to remain linked)
- `POST /auth/logout` with Bearer session
- `GET /account` with Bearer session
- Creator Bearer endpoints: `GET /creator/overview`, `GET /creator/users?q=...`, `GET /creator/audit`, `POST /creator/user/status`

Passwords must be at least 12 characters in this initial backend policy. There is deliberately no email collection or email-based login.
