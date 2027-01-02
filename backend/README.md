# FED-MINAL online backend (v0.2.0 development)

This is the Cloudflare Workers + D1 backend foundation. It is not deployed yet.

## Included in this foundation
- D1 schema for unique case-insensitive usernames, password accounts, GitHub identity fields, roles, sessions, moderation actions, privacy-preserving network records/restrictions and audit events.
- Registration and login with server-side PBKDF2-HMAC-SHA-256 password hashing (310,000 iterations), random salts and opaque 256-bit sessions. The raw session token is returned once; only its SHA-256 hash is stored.
- Per-IP rate limits for registration, password login, account-appeal password verification, and GitHub OAuth start/callback. IP identifiers are HMAC-hashed with `IP_HASH_SECRET`; raw IP addresses are not stored in the rate-limit table.
- Enforcement of active network restriction records before protected API routes.
- Creator-only network restriction management: the Worker stores only HMAC-hashed network identifiers, lists restrictions without revealing hashes or raw IP addresses, requires a reason and explicit shared-network impact confirmation, limits restrictions to 1–720 hours, and records/revokes each action in the audit log. Only the most recently observed network for an account can be targeted; accounts with no recent network record cannot be restricted.
- A network restriction may affect unrelated people sharing the same Wi-Fi, school, workplace, mobile carrier NAT, or VPN. It is a limited abuse-control feature, not proof that every person on that network did anything wrong.
- Logout and current-account endpoints.
- Role-scoped staff overview, user search by username, account ID or linked GitHub login, report review, appeals, audit listing and account status changes.
- Creator-only staff directory listing for current administrators and moderators; staff role changes remain Creator-only and audited.
- Creator-only active-session listing and session revocation for a selected non-Creator account. Each revocation requires a reason, protects the Creator account and writes an audit event; session listings do not expose raw IP addresses or device fingerprints.
- Account status changes revoke all target sessions. Creator accounts cannot be moderated through this endpoint; a creator cannot modify their own account.
- Scheduled maintenance runs every six hours: expired OAuth state/handoffs and rate-limit buckets are deleted, expired or long-revoked sessions are pruned, and network observations older than 30 days are removed. Moderation and audit history is retained.
- Central HTTP handling applies security headers to successful responses, errors, and CORS preflight responses; untrusted origins are not reflected.
- Request parsing enforces JSON content type, strict UTF-8, valid object payloads, and a 16 KB body limit before route processing.
- Automated backend tests cover permission boundaries, moderation and appeal flows, OAuth cleanup, scheduled retention cleanup, request validation, CORS, and security headers.
- No credentials or privileged authorization are embedded in the Android app.

## Required Cloudflare setup
1. Create a Cloudflare D1 database named `fed-minal`.
2. For a new database, apply `schema.sql` using `wrangler d1 execute fed-minal --remote --file=backend/schema.sql`. For an existing database, apply pending migrations in order, including `migrations/0002_github_oauth_handoff.sql`, `migrations/0003_network_restrictions.sql`, and `migrations/0004_retention_cleanup_indexes.sql`, before deploying the updated Worker.
3. Replace the placeholder database ID in `wrangler.toml`.
4. Configure secrets with Wrangler: `SESSION_SECRET`, `IP_HASH_SECRET`, `GITHUB_CLIENT_ID`, `GITHUB_CLIENT_SECRET`, and `CREATOR_GITHUB_ID` (the numeric GitHub account ID for `FEDIBETI`, verified independently from GitHub).
5. Deploy from this directory with Wrangler.

Do not put secret values in GitHub files, Android resources, or the APK. Do not share them in chat.

## Important implementation status
The API foundation is not yet production-ready. GitHub OAuth login/link/unlink now use single-use state values, PKCE, server-side GitHub identity verification, and the configured numeric `CREATOR_GITHUB_ID`. The Android app receives only a short-lived flow ID; the callback stores the verified account against a one-time handoff, and the app retrieves its session through `POST /auth/github/poll`. The browser callback never displays or redirects with the session token. A matching verified identity is the only path that can receive the Creator role; unlinking GitHub removes that role. The current rate limits and IP restriction lookup are an initial abuse-control layer, not a complete anti-abuse system. User report submission and Creator report review endpoints are now present. Account appeals can now be submitted by a suspended/banned password-account owner and reviewed by the Creator; approval restores the account but does not restore old sessions. The Creator dashboard now exposes network restriction controls, including temporary restrictions and revocation. The backend stores only HMAC-hashed network identifiers; if Cloudflare does not provide a client IP header, network recording and restriction enforcement fail open rather than grouping all clients under a shared placeholder address. Remaining before public account registration: deploy and configure the Worker and D1 database, configure GitHub OAuth and production app settings, run end-to-end tests against the deployed services, complete a privacy and security review, and verify account lifecycle and recovery behavior. The automated tests are currently local/CI tests and do not replace deployed-service testing.

## API (current foundation)
- `GET /health`
- `POST /auth/register` JSON: `{"username":"...","password":"...","confirmPassword":"..."}`
- `POST /auth/login` JSON: `{"username":"...","password":"..."}`
- `GET /auth/github/start?mode=login` to begin GitHub login; use `mode=link` with an existing Bearer session to link an identity. The response contains an authorization URL and short-lived one-time flow ID.
- `GET /auth/github/callback` (GitHub OAuth callback; completes verification without exposing a session token)
- `POST /auth/github/poll` JSON: `{"flowId":"..."}` (returns pending status or consumes the one-time handoff and creates a FED-MINAL session)
- `POST /auth/github/unlink` with Bearer session (requires a password account to remain linked)
- `POST /auth/logout` with Bearer session
- `GET /account` with Bearer session
- Staff Bearer endpoints are role-scoped. Creator-only staff management endpoints: `GET /creator/staff` (lists current administrators and moderators) and `POST /creator/user/role` (assigns/removes admin or moderator roles with a reason). Creator-only security endpoints: `GET /creator/sessions` and `POST /creator/session/revoke` JSON `{"userId":"...","reason":"..."}`. Session revocation removes all active sessions for the selected non-Creator account. Creator-only network endpoints: `GET /creator/networks`, `POST /creator/network/restrict` JSON `{"userId":"...","reason":"...","durationHours":24,"confirmSharedNetworkImpact":true}`, and `POST /creator/network/revoke` JSON `{"restrictionId":"...","reason":"..."}`. Restrictions are temporary (1–720 hours) and may affect others sharing that network.

Passwords must be at least 12 characters in this initial backend policy. There is deliberately no email collection or email-based login.
