import test from "node:test";
import assert from "node:assert/strict";
import worker from "../src/index.ts";

function makeEnv(role, actorId = "actor-1", appealStatus = "open", appealUpdateChanges = 1) {
  const calls = [];
  const DB = {
    prepare(sql) {
      const call = { sql, values: [] };
      calls.push(call);
      return {
        bind(...values) { call.values = values; return this; },
        async first() {
          if (sql.includes("FROM sessions s JOIN users u")) {
            return { id: actorId, username: "test_actor", role, status: "active", session_id: "session-1" };
          }
          if (sql.includes("SELECT id,role FROM users WHERE id=?")) {
            const target = call.values[0];
            if (target === "creator-target") return { id: target, role: "creator" };
            if (target === "ordinary-target") return { id: target, role: "user" };
            return null;
          }
          if (sql.includes("SELECT id FROM users WHERE id=?")) {
            const target = call.values[0];
            return target === actorId || target === "ordinary-target" ? { id: target } : null;
          }
          if (sql.includes("SELECT id FROM users WHERE username_key=?")) {
            return call.values[0] === "ordinary_user" ? { id: "ordinary-target" } : null;
          }
          if (sql.includes("FROM user_reports WHERE id=?")) return call.values[0] === "missing-report" ? null : { id: call.values[0] };
          if (sql.includes("FROM account_appeals WHERE id=?")) return call.values[0] === "missing-appeal" ? null : { id: call.values[0], user_id: "ordinary-target", status: appealStatus };
          return null;
        },
        async all() { return { results: [] }; },
        async run() { return { meta: { changes: sql.includes("UPDATE account_appeals") ? appealUpdateChanges : 0 } }; }
      };
    }
  };
  return { env: { DB, IP_HASH_SECRET: "", APP_ORIGIN: "https://example.test" }, calls };
}

async function call(env, path, { method = "GET", token = "test-session", body } = {}) {
  const headers = new Headers();
  if (token) headers.set("Authorization", "Bearer " + token);
  if (body !== undefined) headers.set("content-type", "application/json");
  return worker.fetch(new Request("https://api.example.test" + path, {
    method, headers, body: body === undefined ? undefined : JSON.stringify(body)
  }), env);
}

test("Creator user search matches usernames, account IDs, and GitHub logins with literal LIKE characters", async () => {
  const { env, calls } = makeEnv("creator");
  const response = await call(env, "/creator/users?q=acct_50%25");
  assert.equal(response.status, 200);
  const query = calls.find((entry) => entry.sql.includes("FROM users WHERE username LIKE"));
  assert.ok(query);
  assert.match(query.sql, /username LIKE \? ESCAPE '!' OR id LIKE \? ESCAPE '!' OR github_login LIKE \? ESCAPE '!'/);
  assert.deepEqual(query.values, ["%acct!_50!%%", "%acct!_50!%%", "%acct!_50!%%"]);
});

test("Creator-only GET endpoints reject unauthenticated requests", async () => {
  const { env } = makeEnv("creator");
  for (const path of ["/creator/sessions", "/creator/networks", "/creator/staff"]) {
    const response = await call(env, path, { token: null });
    assert.equal(response.status, 403, path);
  }
});

test("Creator-only GET endpoints reject Admin, Moderator, and User roles", async () => {
  for (const role of ["admin", "moderator", "user"]) {
    const { env } = makeEnv(role);
    for (const path of ["/creator/sessions", "/creator/networks", "/creator/staff"]) {
      const response = await call(env, path);
      assert.equal(response.status, 403, role + " " + path);
    }
  }
});

test("Creator can read protected session, network, and staff directories", async () => {
  const { env } = makeEnv("creator");
  for (const path of ["/creator/sessions", "/creator/networks", "/creator/staff"]) {
    const response = await call(env, path);
    assert.equal(response.status, 200, path);
    const data = await response.json();
    assert.ok(Array.isArray(data.sessions || data.restrictions || data.staff));
  }
});

test("Session revocation is Creator-only and validates target existence", async () => {
  const { env: adminEnv } = makeEnv("admin");
  const denied = await call(adminEnv, "/creator/session/revoke", {
    method: "POST", body: { userId: "target-1", reason: "Security review required" }
  });
  assert.equal(denied.status, 403);

  const { env: creatorEnv } = makeEnv("creator");
  const missing = await call(creatorEnv, "/creator/session/revoke", {
    method: "POST", body: { userId: "missing-user", reason: "Security review required" }
  });
  assert.equal(missing.status, 404);
});

test("Role changes are Creator-only and cannot target the acting account", async () => {
  const { env: adminEnv } = makeEnv("admin");
  const denied = await call(adminEnv, "/creator/user/role", {
    method: "POST", body: { userId: "target-1", role: "moderator", reason: "Staff assignment" }
  });
  assert.equal(denied.status, 403);

  const { env: creatorEnv } = makeEnv("creator", "actor-1");
  const selfChange = await call(creatorEnv, "/creator/user/role", {
    method: "POST", body: { userId: "actor-1", role: "admin", reason: "Attempted self change" }
  });
  assert.equal(selfChange.status, 400);
});

test("Session revocation blocks self-targeting and protects Creator accounts", async () => {
  const { env } = makeEnv("creator", "actor-1");
  const self = await call(env, "/creator/session/revoke", {
    method: "POST", body: { userId: "actor-1", reason: "Security review required" }
  });
  assert.equal(self.status, 400);

  const protectedAccount = await call(env, "/creator/session/revoke", {
    method: "POST", body: { userId: "creator-target", reason: "Security review required" }
  });
  assert.equal(protectedAccount.status, 403);
});

test("Role management cannot assign Creator or alter a protected Creator account", async () => {
  const { env } = makeEnv("creator", "actor-1");
  const invalidRole = await call(env, "/creator/user/role", {
    method: "POST", body: { userId: "ordinary-target", role: "creator", reason: "Role policy check" }
  });
  assert.equal(invalidRole.status, 400);

  const protectedAccount = await call(env, "/creator/user/role", {
    method: "POST", body: { userId: "creator-target", role: "moderator", reason: "Role policy check" }
  });
  assert.equal(protectedAccount.status, 403);
});

test("Network restrictions require explicit shared-network confirmation and bounded duration", async () => {
  const { env } = makeEnv("creator");
  const unconfirmed = await call(env, "/creator/network/restrict", {
    method: "POST",
    body: { userId: "ordinary-target", reason: "Repeated verified abuse", durationHours: 24, confirmSharedNetworkImpact: false }
  });
  assert.equal(unconfirmed.status, 400);

  const excessiveDuration = await call(env, "/creator/network/restrict", {
    method: "POST",
    body: { userId: "ordinary-target", reason: "Repeated verified abuse", durationHours: 721, confirmSharedNetworkImpact: true }
  });
  assert.equal(excessiveDuration.status, 400);
});

test("Moderation status changes cannot target the Creator account", async () => {
  const { env } = makeEnv("admin");
  const response = await call(env, "/creator/user/status", {
    method: "POST",
    body: { userId: "creator-target", status: "banned", reason: "Protected account test" }
  });
  assert.equal(response.status, 403);
});


test("Report queues are available to Admins and Moderators, while appeals stay Creator-only", async () => {
  for (const role of ["admin", "moderator", "creator"]) {
    const { env } = makeEnv(role);
    const reports = await call(env, "/creator/reports");
    assert.equal(reports.status, 200, role + " can review reports");
  }

  for (const role of ["admin", "moderator", "user"]) {
    const { env } = makeEnv(role);
    const appeals = await call(env, "/creator/appeals");
    assert.equal(appeals.status, 403, role + " cannot review appeals");
  }

  const { env } = makeEnv("creator");
  const appeals = await call(env, "/creator/appeals");
  assert.equal(appeals.status, 200);
});

test("Report review follows staff permissions and validates report IDs", async () => {
  for (const role of ["admin", "moderator", "creator"]) {
    const { env } = makeEnv(role);
    const reviewed = await call(env, "/creator/report/review", {
      method: "POST", body: { reportId: "report-1", status: "reviewing", note: "Reviewed by staff" }
    });
    assert.equal(reviewed.status, 200, role);
  }

  const { env: userEnv } = makeEnv("user");
  const denied = await call(userEnv, "/creator/report/review", {
    method: "POST", body: { reportId: "report-1", status: "resolved", note: "Not authorized" }
  });
  assert.equal(denied.status, 403);

  const { env: creatorEnv } = makeEnv("creator");
  const missing = await call(creatorEnv, "/creator/report/review", {
    method: "POST", body: { reportId: "missing-report", status: "resolved" }
  });
  assert.equal(missing.status, 404);
});

test("Appeal decisions are Creator-only and validate appeal IDs", async () => {
  for (const role of ["admin", "moderator", "user"]) {
    const { env } = makeEnv(role);
    const denied = await call(env, "/creator/appeal/review", {
      method: "POST", body: { appealId: "appeal-1", status: "denied", note: "Review complete" }
    });
    assert.equal(denied.status, 403, role);
  }

  const { env } = makeEnv("creator");
  const reviewed = await call(env, "/creator/appeal/review", {
    method: "POST", body: { appealId: "appeal-1", status: "denied", note: "Review complete" }
  });
  assert.equal(reviewed.status, 200);

  const missing = await call(env, "/creator/appeal/review", {
    method: "POST", body: { appealId: "missing-appeal", status: "approved" }
  });
  assert.equal(missing.status, 404);
});

test("Appeals with a final decision cannot be reviewed again", async () => {
  const { env, calls } = makeEnv("creator", "actor-1", "approved");
  const response = await call(env, "/creator/appeal/review", {
    method: "POST", body: { appealId: "appeal-1", status: "denied", note: "Second decision attempt" }
  });
  assert.equal(response.status, 409);
  assert.deepEqual(await response.json(), {
    error: "This appeal has already received a final decision."
  });
  assert.equal(calls.some(entry => entry.sql.includes("UPDATE account_appeals")), false);
});


test("Concurrent appeal finalization is rejected when the conditional update changes no rows", async () => {
  const { env, calls } = makeEnv("creator", "actor-1", "open", 0);
  const response = await call(env, "/creator/appeal/review", {
    method: "POST", body: { appealId: "appeal-1", status: "approved", note: "Reviewed and approved" }
  });

  assert.equal(response.status, 409);
  assert.deepEqual(await response.json(), {
    error: "This appeal has already received a final decision."
  });
  const update = calls.find(entry => entry.sql.includes("UPDATE account_appeals"));
  assert.ok(update);
  assert.match(update.sql, /WHERE id=\? AND status IN \('open','reviewing'\)/);
  assert.equal(calls.some(entry => entry.sql.includes("UPDATE users SET status='active'")), false);
  assert.equal(calls.some(entry => entry.sql.includes("INSERT INTO moderation_actions")), false);
  assert.equal(calls.some(entry => entry.sql.includes("INSERT INTO audit_logs")), false);
});

test("Account endpoint requires a valid session and returns the signed-in profile", async () => {
  const { env: anonymousEnv } = makeEnv("user");
  const anonymous = await call(anonymousEnv, "/account", { token: null });
  assert.equal(anonymous.status, 401);

  const { env } = makeEnv("creator", "actor-1");
  const response = await call(env, "/account");
  assert.equal(response.status, 200);
  const profile = await response.json();
  assert.equal(profile.id, "actor-1");
  assert.equal(profile.username, "test_actor");
  assert.equal(profile.role, "creator");
  assert.equal(profile.status, "active");
});

test("Logout revokes the current session and is safe to repeat without a session", async () => {
  const { env, calls } = makeEnv("user");
  const response = await call(env, "/auth/logout", { method: "POST" });
  assert.equal(response.status, 200);
  assert.ok(calls.some(entry => entry.sql.includes("UPDATE sessions SET revoked_at=? WHERE id=?")));

  const { env: anonymousEnv } = makeEnv("user");
  const anonymous = await call(anonymousEnv, "/auth/logout", { method: "POST", token: null });
  assert.equal(anonymous.status, 200);
  assert.deepEqual(await anonymous.json(), { ok: true });
});

test("Registration rejects invalid usernames and passwords before creating accounts", async () => {
  const { env, calls } = makeEnv("user");
  const shortPassword = await call(env, "/auth/register", {
    method: "POST", token: null,
    body: { username: "valid_user", password: "short", confirmPassword: "short" }
  });
  assert.equal(shortPassword.status, 400);

  const invalidUsername = await call(env, "/auth/register", {
    method: "POST", token: null,
    body: { username: "bad name", password: "long-enough-password", confirmPassword: "long-enough-password" }
  });
  assert.equal(invalidUsername.status, 400);
  assert.equal(calls.length, 0);
});

test("Login returns a generic unauthorized response for unknown accounts", async () => {
  const { env } = makeEnv("user");
  const response = await call(env, "/auth/login", {
    method: "POST", token: null,
    body: { username: "unknown_user", password: "long-enough-password" }
  });
  assert.equal(response.status, 401);
  assert.match((await response.json()).error, /Invalid credentials or account unavailable/);
});

test("Report submission requires authentication and validates report details", async () => {
  const { env: anonymousEnv } = makeEnv("user");
  const anonymous = await call(anonymousEnv, "/reports", {
    method: "POST", token: null,
    body: { targetUsername: "other_user", category: "spam", description: "This is a sufficiently detailed report." }
  });
  assert.equal(anonymous.status, 401);

  const { env } = makeEnv("user");
  const invalid = await call(env, "/reports", {
    method: "POST",
    body: { targetUsername: "other_user", category: "invalid", description: "too short" }
  });
  assert.equal(invalid.status, 400);
});

test("Appeal submission validates credentials and message length before lookup", async () => {
  const { env, calls } = makeEnv("user");
  const invalid = await call(env, "/appeals", {
    method: "POST", token: null,
    body: { username: "test_actor", password: "long-enough-password", message: "not enough detail" }
  });
  assert.equal(invalid.status, 400);
  assert.equal(calls.length, 0);
});


test("Report submission rejects missing targets and prevents self-reporting", async () => {
  const { env: missingEnv } = makeEnv("user");
  const missing = await call(missingEnv, "/reports", {
    method: "POST",
    body: { targetUsername: "does_not_exist", category: "spam", description: "This report contains enough detail to pass validation." }
  });
  assert.equal(missing.status, 404);

  const { env: selfEnv } = makeEnv("user", "actor-1");
  const self = await call(selfEnv, "/reports", {
    method: "POST",
    body: { targetUserId: "actor-1", category: "spam", description: "This report contains enough detail to pass validation." }
  });
  assert.equal(self.status, 400);
});


test("Registration rejects mismatched password confirmation before creating accounts", async () => {
  const { env, calls } = makeEnv("user");
  const response = await call(env, "/auth/register", {
    method: "POST", token: null,
    body: { username: "valid_user", password: "long-enough-password", confirmPassword: "different-long-password" }
  });
  assert.equal(response.status, 400);
  assert.match((await response.json()).error, /Passwords do not match/);
  assert.equal(calls.length, 0);
});

test("Login rejects malformed username and password lengths before database lookup", async () => {
  const { env, calls } = makeEnv("user");
  const cases = [
    { username: "ab", password: "long-enough-password" },
    { username: "a".repeat(25), password: "long-enough-password" },
    { username: "valid_user", password: "short" },
    { username: "valid_user", password: "p".repeat(129) }
  ];
  for (const body of cases) {
    const response = await call(env, "/auth/login", {
      method: "POST", token: null, body
    });
    assert.equal(response.status, 401);
    assert.match((await response.json()).error, /Invalid credentials or account unavailable/);
  }
  assert.equal(calls.length, 0);
});


test("Oversized JSON request bodies are rejected before database access", async () => {
  const { env, calls } = makeEnv("user");
  const response = await call(env, "/auth/register", {
    method: "POST", token: null,
    body: { username: "valid_user", password: "long-enough-password", confirmPassword: "long-enough-password", extra: "x".repeat(17 * 1024) }
  });
  assert.equal(response.status, 400);
  assert.equal(calls.length, 0);
});


test("GitHub OAuth start removes expired state and handoff records", async () => {
  const { env, calls } = makeEnv("user");
  env.GITHUB_CLIENT_ID = "test-client";
  env.GITHUB_OAUTH_REDIRECT_URI = "https://api.example.test/auth/github/callback";
  const response = await call(env, "/auth/github/start", { token: null });
  assert.equal(response.status, 200);
  const cleanupState = calls.findIndex(entry => entry.sql.includes("DELETE FROM github_oauth_states WHERE expires_at<=?"));
  const cleanupHandoff = calls.findIndex(entry => entry.sql.includes("DELETE FROM github_oauth_handoffs WHERE expires_at<=?"));
  const insertState = calls.findIndex(entry => entry.sql.includes("INSERT INTO github_oauth_states"));
  assert.ok(cleanupState >= 0 && cleanupState < insertState);
  assert.ok(cleanupHandoff >= 0 && cleanupHandoff < insertState);
  const data = await response.json();
  assert.ok(data.authorizationUrl.startsWith("https://github.com/login/oauth/authorize?"));
  assert.equal(data.expiresIn, 600);
});


test("Scheduled maintenance cleans expired temporary records and stale network observations", async () => {
  const { env, calls } = makeEnv("user");
  await worker.scheduled({}, env, {});
  const sql = calls.map(entry => entry.sql);
  assert.ok(sql.some(statement => statement.includes("DELETE FROM github_oauth_states WHERE expires_at<=?")));
  assert.ok(sql.some(statement => statement.includes("DELETE FROM github_oauth_handoffs WHERE expires_at<=?")));
  assert.ok(sql.some(statement => statement.includes("DELETE FROM sessions WHERE expires_at<=?")));
  assert.ok(sql.some(statement => statement.includes("DELETE FROM rate_limits WHERE window_start<=?")));
  assert.ok(sql.some(statement => statement.includes("DELETE FROM user_networks WHERE last_seen_at<=?")));

  const sessions = calls.find(entry => entry.sql.includes("DELETE FROM sessions WHERE expires_at<=?"));
  const rateLimits = calls.find(entry => entry.sql.includes("DELETE FROM rate_limits WHERE window_start<=?"));
  const networks = calls.find(entry => entry.sql.includes("DELETE FROM user_networks WHERE last_seen_at<=?"));
  assert.equal(sessions.values.length, 2);
  assert.equal(sessions.values[0] - sessions.values[1], 30 * 24 * 60 * 60);
  assert.equal(rateLimits.values[0], sessions.values[0] - 24 * 60 * 60);
  assert.equal(networks.values[0], sessions.values[0] - 30 * 24 * 60 * 60);
});


test("Unexpected backend errors retain CORS and security response headers", async () => {
  const { env } = makeEnv("user");
  env.DB.prepare = () => { throw new Error("simulated database failure"); };
  const response = await worker.fetch(new Request("https://api.example.test/account", {
    headers: {
      Authorization: "Bearer test-session",
      Origin: "https://example.test"
    }
  }), env);
  assert.equal(response.status, 500);
  assert.equal(response.headers.get("access-control-allow-origin"), "https://example.test");
  assert.equal(response.headers.get("cache-control"), "no-store");
  assert.equal(response.headers.get("x-content-type-options"), "nosniff");
  assert.deepEqual(await response.json(), { error: "Internal server error" });
});
