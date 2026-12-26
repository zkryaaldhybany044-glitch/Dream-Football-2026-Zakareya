const test = require("node:test");
const assert = require("node:assert/strict");
const { normalizeUsername, normalizeMessage } = require("../src/validation");

test("normalizes Arabic and Latin usernames", () => {
  assert.equal(normalizeUsername("  أبو يحيى  "), "أبو يحيى");
  assert.equal(normalizeUsername("user_22"), "user_22");
});

test("rejects invalid usernames", () => {
  assert.equal(normalizeUsername("x"), null);
  assert.equal(normalizeUsername("user/@name"), null);
});

test("validates message body and length", () => {
  assert.equal(normalizeMessage("  مرحباً  "), "مرحباً");
  assert.equal(normalizeMessage(""), null);
  assert.equal(normalizeMessage("12345", 4), null);
});
