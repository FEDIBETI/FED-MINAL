import test from "node:test";
import assert from "node:assert/strict";
import worker from "../src/index.ts";

function makeEnv(role, actorId = "actor-1") {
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
          if (sql.includes("SELECT id,role FROM users WHERE id=?")) {\n            const target = call.values[0];\n            if (target === "creator-target") return { id: target, role: "creator" };\n            if (target === "ordinary-target") return { id: target, role: "user" };\n            return null;\n          }
          return null;
        },
        async all() { return { results: [] }; },
        async run() { return { meta: { changes: 0 } }; }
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
