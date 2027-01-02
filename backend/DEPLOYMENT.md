# FED-MINAL account backend deployment

This guide is for the repository owner. The online-account service is not live until every step below is completed and verified. Do not publish the Worker URL as production-ready before the checks pass.

## 1. Prerequisites

- A Cloudflare account with Workers and D1 access.
- Node.js 22 or newer and Wrangler CLI.
- A GitHub OAuth App owned by the project maintainer.
- The FEDIBETI GitHub account's numeric user ID (the stable `id` field from GitHub's public user profile API). The Creator role must be granted only to this verified ID, never from a typed username.

Run Wrangler from the `backend/` directory. Authenticate locally with `npx wrangler login`; do not share account tokens.

## 2. Create and bind the D1 database

From `backend/`:

```sh
npx wrangler d1 create fed-minal
```

Copy the database ID shown by Wrangler into `wrangler.toml` as `database_id`. Keep the database name and binding as `fed-minal` and `DB`.

Apply the schema to the remote database:

```sh
npx wrangler d1 execute fed-minal --remote --file=./schema.sql
```

Confirm that the expected tables exist before deploying the Worker. Do not run the schema against a production database until reviewing the target database name and account.



### Existing D1 database upgrades

The checked-in `schema.sql` is the complete schema for a **new, empty** D1 database. It already includes the objects represented by the incremental migration files, so do not apply those migrations again after loading `schema.sql`.

If you are upgrading a D1 database created by an older FED-MINAL backend version:

1. Take and verify a D1 backup before changing the database.
2. Inspect the current tables and columns in the target database. Do not assume its migration level from the Worker version.
3. Apply only migrations that are not already present, in numeric order: `0002_github_oauth_handoff.sql`, `0003_network_restrictions.sql`, then `0004_retention_cleanup_indexes.sql`.
4. For each missing migration, run it from `backend/` with:

   ```sh
   npx wrangler d1 execute fed-minal --remote --file=./migrations/0002_github_oauth_handoff.sql
   ```

   Replace the filename for the next migration. The first two migrations add columns and are not safe to run twice; check that their columns/tables are absent before applying them. Migration 0004 uses idempotent index creation.
5. Verify the resulting schema before deploying the Worker.

Do not run the complete `schema.sql` against an existing populated database as a substitute for upgrades. If the database's migration level is unclear, stop and inspect it rather than guessing.

## 3. Configure GitHub OAuth

Create a GitHub OAuth App in GitHub Developer Settings. Set its **Authorization callback URL** to the exact HTTPS Worker callback:

`https://YOUR_WORKER_HOST/auth/github/callback`

Use the same exact URL for `GITHUB_OAUTH_REDIRECT_URI` in the Worker configuration. Do not use a placeholder URL. Keep the OAuth client secret private.

## 4. Configure Worker settings and secrets

Update `wrangler.toml`:
- Replace the D1 placeholder with the real database ID.
- Replace the OAuth callback placeholder with the exact Worker callback URL.
- Set `APP_ORIGIN` only to a trusted web origin that should be allowed by CORS. The native Android client does not need a browser origin for ordinary API calls.

Set secrets interactively from the `backend/` directory. Wrangler prompts for each value; enter them locally, never in source files:

```sh
npx wrangler secret put SESSION_SECRET
npx wrangler secret put IP_HASH_SECRET
npx wrangler secret put GITHUB_CLIENT_ID
npx wrangler secret put GITHUB_CLIENT_SECRET
npx wrangler secret put CREATOR_GITHUB_ID
```

Use independently generated high-entropy values for `SESSION_SECRET` and `IP_HASH_SECRET`. The Creator ID is the numeric GitHub account ID, not the login name. Never commit secret values.

## 5. Deploy and verify

From `backend/`:

```sh
npm install
npm test
npx wrangler deploy
```

Record the deployed HTTPS Worker base URL. In FED-MINAL, open Settings / account backend configuration and enter that HTTPS base URL. The app intentionally does not ship with a guessed or placeholder production endpoint.

Verify all of the following against the deployed service before announcing account availability:
- `GET /health` reports healthy service and database connectivity.
- Registration rejects invalid usernames, weak/oversized passwords, mismatched confirmation, and duplicate usernames.
- Login, logout, session expiry, and account lookup work.
- GitHub OAuth state and PKCE checks succeed, callback URL matches exactly, and GitHub linking cannot take over an existing account.
- Only the configured numeric Creator GitHub ID receives Creator role.
- Non-Creator users cannot access Creator-only staff, security, network, appeals, or moderation operations.
- Rate limits, CORS, request-size limits, security headers, reports, appeals, and scheduled cleanup work.
- Test a fresh account and a linked GitHub account on more than one Android device.

If any check fails, keep online accounts marked unavailable and fix it before production use. Do not put real user credentials into test logs or screenshots.

## 6. Operational safety

- Keep Worker secrets in Cloudflare, not Git.
- Restrict access to the Cloudflare account and GitHub OAuth App.
- Review D1 backups and retention before onboarding users.
- Re-run `npm test` after every backend change and review the Actions result.
- Rotate exposed credentials immediately; never paste them into ChatGPT or GitHub issues.
