import jwt from "jsonwebtoken";
import bcrypt from "bcryptjs";
import { db } from "./db.js";

const secret = process.env.JWT_SECRET || (process.env.NODE_ENV === "production" ? "" : "development-only-secret-change-before-deploy");
if (secret.length < 32) {
  throw new Error("JWT_SECRET wajib diisi dengan minimal 32 karakter. Buat secret acak di environment server.");
}

export function signToken(user) {
  return jwt.sign({ sub: user.id, username: user.username, role: user.role }, secret, { expiresIn: "12h" });
}
export function requireAuth(req, res, next) {
  const token = (req.headers.authorization || "").replace(/^Bearer\s+/i, "");
  try {
    if (!token) throw new Error("missing");
    req.user = jwt.verify(token, secret);
    next();
  } catch {
    res.status(401).json({ error: "Sesi tidak valid. Silakan login kembali." });
  }
}
export async function login(username, password) {
  const user = db.prepare("SELECT * FROM users WHERE username = ?").get(username);
  if (!user || !(await bcrypt.compare(password, user.password_hash))) return null;
  return { id: user.id, username: user.username, role: user.role };
}
