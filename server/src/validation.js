function normalizeUsername(value) {
  const username = String(value ?? "").trim().replace(/\s+/g, " ");
  if (username.length < 2 || username.length > 32) return null;
  if (!/^[\p{L}\p{N} _.-]+$/u.test(username)) return null;
  return username;
}

function normalizeMessage(value, maxLength = 2000) {
  const body = String(value ?? "").trim();
  if (!body || body.length > maxLength) return null;
  return body;
}

module.exports = { normalizeUsername, normalizeMessage };
