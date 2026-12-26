import test from "node:test";
import assert from "node:assert/strict";
import { canAccessStaffCapability } from "../src/permissions.ts";

test("Creator has every staff capability", () => {
  for (const capability of [
    "dashboard.read", "users.read", "audit.read", "reports.read",
    "reports.review", "users.moderate", "appeals.review", "staff.manage", "network.manage"
  ]) assert.equal(canAccessStaffCapability("creator", capability), true);
});

test("Network restrictions are Creator-only", () => {
  assert.equal(canAccessStaffCapability("creator", "network.manage"), true);
  for (const role of ["admin", "moderator", "user", "unknown"]) assert.equal(canAccessStaffCapability(role, "network.manage"), false);
});

test("Admin can manage moderation but cannot manage staff or appeals", () => {
  assert.equal(canAccessStaffCapability("admin", "users.moderate"), true);
  assert.equal(canAccessStaffCapability("admin", "reports.review"), true);
  assert.equal(canAccessStaffCapability("admin", "appeals.review"), false);
  assert.equal(canAccessStaffCapability("admin", "staff.manage"), false);
});

test("Moderator is limited to reports", () => {
  assert.equal(canAccessStaffCapability("moderator", "reports.read"), true);
  assert.equal(canAccessStaffCapability("moderator", "reports.review"), true);
  for (const capability of [
    "dashboard.read", "users.read", "audit.read", "users.moderate",
    "appeals.review", "staff.manage", "network.manage"
  ]) assert.equal(canAccessStaffCapability("moderator", capability), false);
});

test("Ordinary and unknown roles receive no staff capabilities", () => {
  for (const role of ["user", "unknown", "", "CREATOR"]) {
    for (const capability of [
      "dashboard.read", "users.read", "audit.read", "reports.read",
      "reports.review", "users.moderate", "appeals.review", "staff.manage", "network.manage"
    ]) assert.equal(canAccessStaffCapability(role, capability), false);
  }
});
