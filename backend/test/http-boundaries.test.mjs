import test from "node:test";
import assert from "node:assert/strict";
import worker from "../src/index.ts";

const env = {
  APP_ORIGIN: "https://app.example.test",
  IP_HASH_SECRET: "",
  DB: {
    prepare() {
      throw new Error("Database must not be accessed by this test.");
    }
  }
};

test("CORS preflight returns the configured app origin and allowed headers", async () => {
  const response = await worker.fetch(new Request("https://api.example.test/account", {
    method: "OPTIONS",
    headers: {
      Origin: "https://app.example.test",
      "Access-Control-Request-Method": "POST",
      "Access-Control-Request-Headers": "content-type,authorization"
    }
  }), env);

  assert.equal(response.status, 204);
  assert.equal(response.headers.get("access-control-allow-origin"), "https://app.example.test");
  assert.equal(response.headers.get("access-control-allow-methods"), "GET,POST,OPTIONS");
  assert.equal(response.headers.get("access-control-allow-headers"), "content-type,authorization");
  assert.equal(response.headers.get("vary"), "Origin");
});

test("CORS does not reflect an untrusted request origin", async () => {
  const response = await worker.fetch(new Request("https://api.example.test/unknown", {
    headers: { Origin: "https://untrusted.example" }
  }), env);

  assert.equal(response.status, 404);
  assert.equal(response.headers.get("access-control-allow-origin"), "https://app.example.test");
  assert.notEqual(response.headers.get("access-control-allow-origin"), "https://untrusted.example");
});

test("Unknown routes return a JSON 404 without touching the database", async () => {
  const response = await worker.fetch(new Request("https://api.example.test/not-a-route"), env);

  assert.equal(response.status, 404);
  assert.equal(response.headers.get("content-type"), "application/json; charset=utf-8");
  assert.deepEqual(await response.json(), { error: "Not found" });
});

test("Malformed JSON and non-object JSON payloads are rejected safely", async () => {
  for (const body of ["{invalid-json", "[]", "null"]) {
    const response = await worker.fetch(new Request("https://api.example.test/auth/register", {
      method: "POST",
      headers: { "content-type": "application/json" },
      body
    }), env);
    assert.equal(response.status, 400, body);
    assert.deepEqual(await response.json(), { error: "Invalid JSON" });
  }
});

test("Health endpoint reports database unavailability without leaking details", async () => {
  const response = await worker.fetch(new Request("https://api.example.test/health"), env);

  assert.equal(response.status, 503);
  assert.deepEqual(await response.json(), {
    ok: false,
    service: "FED-MINAL API",
    database: "unavailable"
  });
});

test("Browser security headers are present on success, client error, and preflight responses", async () => {
  const healthyEnv = {
    ...env,
    DB: {
      prepare() {
        return { async first() { return { ok: 1 }; } };
      }
    }
  };
  const responses = [
    await worker.fetch(new Request("https://api.example.test/health"), healthyEnv),
    await worker.fetch(new Request("https://api.example.test/not-a-route"), env),
    await worker.fetch(new Request("https://api.example.test/account", { method: "OPTIONS" }), env)
  ];

  for (const response of responses) {
    assert.equal(response.headers.get("x-content-type-options"), "nosniff");
    assert.equal(response.headers.get("x-frame-options"), "DENY");
    assert.equal(response.headers.get("referrer-policy"), "no-referrer");
    assert.equal(response.headers.get("permissions-policy"), "camera=(), microphone=(), geolocation=()");
    assert.equal(response.headers.get("content-security-policy"),
      "default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'; style-src 'unsafe-inline'");
    assert.equal(response.headers.get("x-permitted-cross-domain-policies"), "none");
  }
});

test("Healthy database returns a minimal health response with security headers", async () => {
  const healthyEnv = {
    ...env,
    DB: {
      prepare(sql) {
        assert.equal(sql, "SELECT 1 AS ok");
        return { async first() { return { ok: 1 }; } };
      }
    }
  };
  const response = await worker.fetch(new Request("https://api.example.test/health"), healthyEnv);

  assert.equal(response.status, 200);
  assert.deepEqual(await response.json(), {
    ok: true,
    service: "FED-MINAL API",
    database: "connected"
  });
  assert.equal(response.headers.get("cache-control"), "no-store");
  assert.equal(response.headers.get("x-content-type-options"), "nosniff");
  assert.equal(response.headers.get("x-frame-options"), "DENY");
  assert.equal(response.headers.get("referrer-policy"), "no-referrer");
  assert.equal(response.headers.get("content-security-policy")?.includes("frame-ancestors 'none'"), true);
  assert.equal(response.headers.get("access-control-allow-origin"), "https://app.example.test");
});

test("GitHub OAuth callback rejects missing code or state before database access", async () => {
  for (const query of ["", "?code=test-code", "?state=test-state"]) {
    const response = await worker.fetch(new Request("https://api.example.test/auth/github/callback"+query), env);
    assert.equal(response.status, 400, query);
    assert.deepEqual(await response.json(), {
      error: "GitHub authorization was not completed."
    });
  }
});


test("GitHub OAuth callback rejects an unknown state before contacting GitHub", async () => {
  const statements = [];
  const stateEnv = {
    ...env,
    DB: {
      prepare(sql) {
        statements.push(sql);
        return {
          bind(...values) {
            return {
              async first() { return null; },
              async run() { return { success: true }; }
            };
          }
        };
      }
    }
  };

  const response = await worker.fetch(new Request(
    "https://api.example.test/auth/github/callback?code=authorization-code&state=unknown-state"
  ), stateEnv);

  assert.equal(response.status, 400);
  assert.deepEqual(await response.json(), {
    error: "OAuth state is invalid, expired, or already used. Start again."
  });
  assert.equal(statements.length, 1);
  assert.match(statements[0], /^DELETE FROM github_oauth_states WHERE state_hash=\? AND expires_at>\? RETURNING/);
});


test("Registration rate limit blocks excess attempts before account creation", async () => {
  const statements = [];
  const limitedEnv = {
    ...env,
    IP_HASH_SECRET: "test-rate-limit-secret",
    DB: {
      prepare(sql) {
        statements.push(sql);
        return {
          bind() {
            return {
              async first() {
                if (sql.includes("FROM ip_restrictions")) return null;
                if (sql.includes("INSERT INTO rate_limits")) return { request_count: 6 };
                return null;
              },
              async run() { return { success: true }; }
            };
          }
        };
      }
    }
  };

  const response = await worker.fetch(new Request("https://api.example.test/auth/register", {
    method: "POST",
    headers: {
      "content-type": "application/json",
      "CF-Connecting-IP": "203.0.113.25"
    },
    body: JSON.stringify({
      username: "valid_user",
      password: "long-enough-password",
      confirmPassword: "long-enough-password"
    })
  }), limitedEnv);

  assert.equal(response.status, 429);
  assert.deepEqual(await response.json(), {
    error: "Too many attempts. Please wait before trying again."
  });
  assert.ok(statements.some(sql => sql.includes("INSERT INTO rate_limits")));
  assert.equal(statements.some(sql => sql.includes("INSERT INTO users")), false);
});

test("Login rate limit blocks excess attempts before credential lookup", async () => {
  const statements = [];
  const limitedEnv = {
    ...env,
    IP_HASH_SECRET: "test-rate-limit-secret",
    DB: {
      prepare(sql) {
        statements.push(sql);
        return {
          bind() {
            return {
              async first() {
                if (sql.includes("FROM ip_restrictions")) return null;
                if (sql.includes("INSERT INTO rate_limits")) return { request_count: 11 };
                return null;
              },
              async run() { return { success: true }; }
            };
          }
        };
      }
    }
  };

  const response = await worker.fetch(new Request("https://api.example.test/auth/login", {
    method: "POST",
    headers: {
      "content-type": "application/json",
      "CF-Connecting-IP": "203.0.113.26"
    },
    body: JSON.stringify({
      username: "valid_user",
      password: "long-enough-password"
    })
  }), limitedEnv);

  assert.equal(response.status, 429);
  assert.deepEqual(await response.json(), {
    error: "Too many attempts. Please wait before trying again."
  });
  assert.ok(statements.some(sql => sql.includes("INSERT INTO rate_limits")));
  assert.equal(statements.some(sql => sql.includes("FROM users")), false);
});

test("Login rate limit allows the final permitted attempt to reach credential validation", async () => {
  const statements = [];
  const limitedEnv = {
    ...env,
    IP_HASH_SECRET: "test-rate-limit-secret",
    DB: {
      prepare(sql) {
        statements.push(sql);
        return {
          bind() {
            return {
              async first() {
                if (sql.includes("FROM ip_restrictions")) return null;
                if (sql.includes("INSERT INTO rate_limits")) return { request_count: 10 };
                if (sql.includes("FROM users WHERE username_key=?")) return null;
                return null;
              },
              async run() { return { success: true }; }
            };
          }
        };
      }
    }
  };

  const response = await worker.fetch(new Request("https://api.example.test/auth/login", {
    method: "POST",
    headers: {
      "content-type": "application/json",
      "CF-Connecting-IP": "203.0.113.27"
    },
    body: JSON.stringify({
      username: "valid_user",
      password: "long-enough-password"
    })
  }), limitedEnv);

  assert.equal(response.status, 401);
  assert.deepEqual(await response.json(), {
    error: "Invalid credentials or account unavailable."
  });
  assert.ok(statements.some(sql => sql.includes("INSERT INTO rate_limits")));
  assert.ok(statements.some(sql => sql.includes("FROM users WHERE username_key=?")));
});

test("Appeal password verification is rate-limited before account lookup", async () => {
  const statements = [];
  const limitedEnv = {
    ...env,
    IP_HASH_SECRET: "test-appeal-rate-limit-secret",
    DB: {
      prepare(sql) {
        statements.push(sql);
        return {
          bind() {
            return {
              async first() {
                if (sql.includes("FROM ip_restrictions")) return null;
                if (sql.includes("INSERT INTO rate_limits")) return { request_count: 6 };
                return null;
              },
              async run() { return { success: true }; }
            };
          }
        };
      }
    }
  };

  const response = await worker.fetch(new Request("https://api.example.test/appeals", {
    method: "POST",
    headers: {
      "content-type": "application/json",
      "CF-Connecting-IP": "203.0.113.28"
    },
    body: JSON.stringify({
      username: "locked_user",
      password: "long-enough-password",
      message: "This is a sufficiently detailed appeal message for the account."
    })
  }), limitedEnv);

  assert.equal(response.status, 429);
  assert.deepEqual(await response.json(), {
    error: "Too many attempts. Please wait before trying again."
  });
  assert.ok(statements.some(sql => sql.includes("INSERT INTO rate_limits")));
  assert.equal(statements.some(sql => sql.includes("FROM users WHERE username_key=?")), false);
});

test("Oversized declared JSON bodies are rejected before reading or database access", async () => {
  const response = await worker.fetch(new Request("https://api.example.test/auth/register", {
    method: "POST",
    headers: {
      "content-type": "application/json",
      "content-length": String(16 * 1024 + 1)
    },
    body: "{}"
  }), env);

  assert.equal(response.status, 400);
  assert.deepEqual(await response.json(), { error: "Invalid JSON" });
});

test("Oversized streamed JSON bodies are rejected before database access", async () => {
  const body = " ".repeat(16 * 1024 + 1);
  const response = await worker.fetch(new Request("https://api.example.test/auth/register", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body
  }), env);

  assert.equal(response.status, 400);
  assert.deepEqual(await response.json(), { error: "Invalid JSON" });
});


test("A JSON body exactly at the 16 KB limit is parsed normally", async () => {
  const payload = {
    username: "x",
    password: "long-enough-password",
    confirmPassword: "long-enough-password",
    padding: ""
  };
  const base = JSON.stringify(payload);
  payload.padding = "a".repeat(16 * 1024 - base.length);
  const body = JSON.stringify(payload);
  assert.equal(new TextEncoder().encode(body).byteLength, 16 * 1024);

  const response = await worker.fetch(new Request("https://api.example.test/auth/register", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body
  }), env);

  assert.equal(response.status, 400);
  assert.deepEqual(await response.json(), {
    error: "Use a 3–24 character username (letters, numbers, underscore) and a password of 12–128 characters."
  });
});


test("The 16 KB request limit counts UTF-8 bytes rather than characters", async () => {
  const payload = {
    username: "x",
    password: "long-enough-password",
    confirmPassword: "long-enough-password",
    padding: ""
  };
  const base = JSON.stringify(payload);
  const remaining = 16 * 1024 - new TextEncoder().encode(base).byteLength;
  payload.padding = (remaining % 2 === 1 ? "a" : "") + "é".repeat(Math.floor(remaining / 2));
  const body = JSON.stringify(payload);
  assert.equal(new TextEncoder().encode(body).byteLength, 16 * 1024);
  assert.equal(body.length < 16 * 1024, true);

  const response = await worker.fetch(new Request("https://api.example.test/auth/register", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body
  }), env);

  assert.equal(response.status, 400);
  assert.deepEqual(await response.json(), {
    error: "Use a 3–24 character username (letters, numbers, underscore) and a password of 12–128 characters."
  });
});


test("JSON endpoints reject bodies sent with a non-JSON content type", async () => {
  for (const contentType of ["text/plain", "application/x-www-form-urlencoded", ""]) {
    const headers = new Headers();
    if (contentType) headers.set("content-type", contentType);
    const response = await worker.fetch(new Request("https://api.example.test/auth/register", {
      method: "POST",
      headers,
      body: JSON.stringify({
        username: "valid_user",
        password: "long-enough-password",
        confirmPassword: "long-enough-password"
      })
    }), env);

    assert.equal(response.status, 400, contentType || "missing content type");
    assert.deepEqual(await response.json(), { error: "Invalid JSON" });
  }
});

test("JSON endpoints accept the standard UTF-8 JSON content type", async () => {
  const response = await worker.fetch(new Request("https://api.example.test/auth/register", {
    method: "POST",
    headers: { "content-type": "application/json; charset=utf-8" },
    body: JSON.stringify({
      username: "x",
      password: "long-enough-password",
      confirmPassword: "long-enough-password"
    })
  }), env);

  assert.equal(response.status, 400);
  assert.deepEqual(await response.json(), {
    error: "Use a 3–24 character username (letters, numbers, underscore) and a password of 12–128 characters."
  });
});


test("JSON endpoints reject an empty request body without database access", async () => {
  const response = await worker.fetch(new Request("https://api.example.test/auth/register", {
    method: "POST",
    headers: { "content-type": "application/json" }
  }), env);

  assert.equal(response.status, 400);
  assert.deepEqual(await response.json(), { error: "Invalid JSON" });
});


test("Malformed UTF-8 JSON bodies are rejected before database access", async () => {
  const body = new Uint8Array([
    0x7b, 0x22, 0x75, 0x73, 0x65, 0x72, 0x6e, 0x61, 0x6d, 0x65,
    0x22, 0x3a, 0x22, 0xc3, 0x28, 0x22, 0x7d
  ]);
  const response = await worker.fetch(new Request("https://api.example.test/auth/register", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body
  }), env);

  assert.equal(response.status, 400);
  assert.deepEqual(await response.json(), { error: "Invalid JSON" });
});


test("JSON content type matching is case-insensitive and permits parameters", async () => {
  for (const contentType of [
    "Application/JSON",
    "APPLICATION/JSON; Charset=UTF-8",
    "application/json ; charset=utf-8"
  ]) {
    const response = await worker.fetch(new Request("https://api.example.test/auth/register", {
      method: "POST",
      headers: { "content-type": contentType },
      body: JSON.stringify({
        username: "x",
        password: "long-enough-password",
        confirmPassword: "long-enough-password"
      })
    }), env);

    assert.equal(response.status, 400, contentType);
    assert.deepEqual(await response.json(), {
      error: "Use a 3–24 character username (letters, numbers, underscore) and a password of 12–128 characters."
    });
  }
});


test("Unexpected backend failures return a generic 500 with security headers", async () => {
  const failingEnv = {
    ...env,
    IP_HASH_SECRET: "test-internal-error-secret"
  };
  const response = await worker.fetch(new Request("https://api.example.test/account", {
    headers: { "CF-Connecting-IP": "203.0.113.40" }
  }), failingEnv);

  assert.equal(response.status, 500);
  assert.deepEqual(await response.json(), { error: "Internal server error" });
  assert.equal(response.headers.get("x-content-type-options"), "nosniff");
  assert.equal(response.headers.get("x-frame-options"), "DENY");
  assert.equal(response.headers.get("referrer-policy"), "no-referrer");
  assert.equal(response.headers.get("permissions-policy"), "camera=(), microphone=(), geolocation=()");
  assert.equal(response.headers.get("content-security-policy"),
    "default-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'; style-src 'unsafe-inline'");
  assert.equal(response.headers.get("x-permitted-cross-domain-policies"), "none");
});
