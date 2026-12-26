require("dotenv").config();

const fs = require("node:fs");
const path = require("node:path");
const http = require("node:http");
const express = require("express");
const cors = require("cors");
const { Server } = require("socket.io");
const Database = require("better-sqlite3");
const { normalizeUsername, normalizeMessage } = require("./validation");

const HOST = process.env.HOST || "0.0.0.0";
const PORT = Number(process.env.PORT || 3000);
const MAX_MESSAGE_LENGTH = Number(process.env.MAX_MESSAGE_LENGTH || 2000);
const DB_FILE = path.resolve(process.env.DB_FILE || "./data/chat.sqlite");

fs.mkdirSync(path.dirname(DB_FILE), { recursive: true });

const db = new Database(DB_FILE);
db.pragma("journal_mode = WAL");
db.pragma("foreign_keys = ON");
db.exec(`
  CREATE TABLE IF NOT EXISTS users (
    id TEXT PRIMARY KEY,
    username TEXT NOT NULL,
    created_at TEXT NOT NULL DEFAULT (datetime('now')),
    last_seen TEXT NOT NULL DEFAULT (datetime('now'))
  );
  CREATE UNIQUE INDEX IF NOT EXISTS users_username_unique
    ON users(username COLLATE NOCASE);
  CREATE TABLE IF NOT EXISTS messages (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    sender_id TEXT NOT NULL,
    sender_name TEXT NOT NULL,
    recipient_id TEXT,
    room TEXT NOT NULL,
    body TEXT NOT NULL,
    created_at TEXT NOT NULL DEFAULT (datetime('now'))
  );
  CREATE INDEX IF NOT EXISTS messages_room_id ON messages(room, id);
  CREATE INDEX IF NOT EXISTS messages_private_ids ON messages(sender_id, recipient_id, id);
`);

const insertMessage = db.prepare(`
  INSERT INTO messages(sender_id, sender_name, recipient_id, room, body)
  VALUES (?, ?, ?, ?, ?)
`);
const selectPublicHistory = db.prepare(`
  SELECT id, sender_id, sender_name, recipient_id, room, body, created_at
  FROM messages WHERE room = 'general' ORDER BY id DESC LIMIT 100
`);
const selectPrivateHistory = db.prepare(`
  SELECT id, sender_id, sender_name, recipient_id, room, body, created_at
  FROM messages
  WHERE (sender_id = ? AND recipient_id = ?)
     OR (sender_id = ? AND recipient_id = ?)
  ORDER BY id DESC LIMIT 100
`);
const onlineSockets = new Map();

function getOnlineUsers() {
  const users = [];
  for (const [userId, sockets] of onlineSockets.entries()) {
    if (!sockets.size) continue;
    const socketId = sockets.values().next().value;
    const socket = io.sockets.sockets.get(socketId);
    if (socket?.data?.user) users.push(socket.data.user);
  }
  return users.sort((a, b) => a.username.localeCompare(b.username));
}

function broadcastPresence() {
  io.emit("users:online", getOnlineUsers());
}

function emitError(socket, message) {
  socket.emit("chat:error", { message });
}

const app = express();
app.disable("x-powered-by");
app.use(cors({ origin: true }));
app.use(express.json({ limit: "32kb" }));

app.get("/health", (_req, res) => {
  res.json({ ok: true, service: "local-network-messenger", usersOnline: getOnlineUsers().length });
});
app.get("/api/users/online", (_req, res) => res.json(getOnlineUsers()));

const server = http.createServer(app);
const io = new Server(server, {
  cors: { origin: "*" },
  maxHttpBufferSize: 32 * 1024,
  pingInterval: 25000,
  pingTimeout: 20000
});

io.on("connection", (socket) => {
  socket.data.messageWindow = [];

  socket.on("user:register", (payload) => {
    const username = normalizeUsername(payload?.username);
    const userId = String(payload?.userId || "").trim().slice(0, 80);

    if (!username || !/^[A-Za-z0-9-]{12,80}$/.test(userId)) {
      return emitError(socket, "بيانات المستخدم غير صحيحة");
    }

    try {
      const existing = db.prepare(
        "SELECT id FROM users WHERE username = ? COLLATE NOCASE"
      ).get(username);
      if (existing && existing.id !== userId) {
        return emitError(socket, "اسم المستخدم مستخدم بالفعل");
      }

      db.prepare(`
        INSERT INTO users(id, username, last_seen)
        VALUES (?, ?, datetime('now'))
        ON CONFLICT(id) DO UPDATE SET
          username = excluded.username,
          last_seen = datetime('now')
      `).run(userId, username);

      socket.data.user = { id: userId, username };
      if (!onlineSockets.has(userId)) onlineSockets.set(userId, new Set());
      onlineSockets.get(userId).add(socket.id);

      socket.emit("user:registered", { ok: true, user: socket.data.user });
      socket.emit("chat:history", selectPublicHistory.all().reverse());
      broadcastPresence();
    } catch (error) {
      emitError(socket, "تعذر تسجيل المستخدم. جرّب اسماً آخر.");
    }
  });

  socket.on("chat:load-private", (payload) => {
    const user = socket.data.user;
    const targetId = String(payload?.targetId || "").trim().slice(0, 80);
    if (!user) return emitError(socket, "سجّل الدخول أولاً");
    if (!targetId || targetId === user.id) return emitError(socket, "المستخدم المحدد غير صالح");

    const history = selectPrivateHistory.all(user.id, targetId, targetId, user.id).reverse();
    socket.emit("chat:private-history", { targetId, messages: history });
  });

  socket.on("chat:send", (payload) => {
    const user = socket.data.user;
    if (!user) return emitError(socket, "سجّل الدخول أولاً");

    const now = Date.now();
    socket.data.messageWindow = socket.data.messageWindow.filter((time) => now - time < 1000);
    if (socket.data.messageWindow.length >= 8) {
      return emitError(socket, "أرسل الرسائل ببطء أكبر");
    }

    const body = normalizeMessage(payload?.body, MAX_MESSAGE_LENGTH);
    const recipientId = payload?.recipientId
      ? String(payload.recipientId).trim().slice(0, 80)
      : null;
    if (!body) return emitError(socket, `الرسالة فارغة أو تتجاوز ${MAX_MESSAGE_LENGTH} حرفاً`);
    if (recipientId && recipientId === user.id) return emitError(socket, "لا يمكنك مراسلة نفسك");
    if (recipientId && !db.prepare("SELECT id FROM users WHERE id = ?").get(recipientId)) {
      return emitError(socket, "هذا المستخدم غير مسجل");
    }

    socket.data.messageWindow.push(now);
    const room = recipientId ? `private:${[user.id, recipientId].sort().join(":")}` : "general";
    const result = insertMessage.run(user.id, user.username, recipientId, room, body);
    const row = db.prepare(`
      SELECT id, sender_id, sender_name, recipient_id, room, body, created_at
      FROM messages WHERE id = ?
    `).get(result.lastInsertRowid);

    if (!recipientId) {
      io.emit("chat:new", row);
      return;
    }

    const recipientSockets = onlineSockets.get(recipientId) || new Set();
    for (const socketId of recipientSockets) io.to(socketId).emit("chat:new", row);
    const senderSockets = onlineSockets.get(user.id) || new Set();
    for (const socketId of senderSockets) io.to(socketId).emit("chat:new", row);
  });

  socket.on("disconnect", () => {
    const user = socket.data.user;
    if (!user) return;
    const sessions = onlineSockets.get(user.id);
    if (sessions) {
      sessions.delete(socket.id);
      if (!sessions.size) {
        onlineSockets.delete(user.id);
        db.prepare("UPDATE users SET last_seen = datetime('now') WHERE id = ?").run(user.id);
      }
    }
    broadcastPresence();
  });
});

server.listen(PORT, HOST, () => {
  console.log(`Local Messenger listening on http://${HOST}:${PORT}`);
});

function shutdown() {
  io.close();
  db.close();
  process.exit(0);
}
process.on("SIGINT", shutdown);
process.on("SIGTERM", shutdown);
