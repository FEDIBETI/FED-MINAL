# FED-MINAL online backend (v0.3.0 development)

This is the Cloudflare Workers + D1 backend foundation. It is not deployed yet.

## Included in this foundation
- D1 schema for unique case-insensitive usernames, password accounts, GitHub identity fields, roles, sessions, moderation actions, IP-restriction records and audit events.
- Registration and login with server-side PBKDF2-HMAC-SHA-256 password hashing (310,000 iterations), random salts and opaque 256-bit sessions. The raw session token is returned once; only its SHA-256 hash is stored.
- Logout and current-account endpoints.
- Creator-only overview, user search, audit listing and account status changes.
- Account status changes revoke all target sessions. Creator accounts cannot be moderated through this endpoint; a creator cannot modify their own account.
- No credentials or privileged authorization are embedded in the Android app.

## Required Cloudflare setup
1. Create a Cloudflare D1 database named `fed-minal`.
2. Apply `schema.sql` using `wrangler d1 execute fed-minal --remote --file=backend/schema.sql`.
3. Replace the placeholder database ID in `wrangler.toml`.
4. Configure secrets with Wrangler: `SESSION_SECRET`, `IP_HASH_SECRET`, `GITHUB_CLIENT_ID`, and `GITHUB_CLIENT_SECRET`.
5. Deploy from this directory with Wrangler.

Do not put secret values in GitHub files, Android resources, or the APK. Do not share them in chat.

## Important implementation status
The API foundation is not yet production-ready. GitHub OAuth callback/linking, rate limiting, abuse-resistant IP restriction enforcement, moderation appeals/reports, role delegation, privacy retention controls, and Android client integration remain to be implemented and tested before public account registration is enabled. The creator role must be provisioned directly in D1 by the owner after verifying the GitHub OAuth identity; never grant it based on a username supplied by the client.

## API (current foundation)
- `GET /health`
- `POST /auth/register` JSON: `{"username":"...","password":"..."}`
- `POST /auth/login` JSON: `{"username":"...","password":"..."}`
- `POST /auth/logout` with Bearer session
- `GET /account` with Bearer session
- Creator Bearer endpoints: `GET /creator/overview`, `GET /creator/users?q=...`, `GET /creator/audit`, `POST /creator/user/status`

Passwords must be at least 12 characters in this initial backend policy. There is deliberately no email collection or email-based login.
