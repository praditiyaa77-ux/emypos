import "dotenv/config";
import express from "express";
import helmet from "helmet";
import cors from "cors";
import morgan from "morgan";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { z } from "zod";
import { db } from "./db.js";
import { login, signToken, requireAuth } from "./auth.js";
import { markTransactionPaid } from "./orders.js";
import { sendTelegram, startTelegramPolling, telegramReady } from "./telegram.js";

import crypto from "node:crypto";
const cryptoSafeEqual = (a, b) => crypto.timingSafeEqual(Buffer.from(a), Buffer.from(b));
const app = express();
const PORT = Number(process.env.PORT || 3000);
const __dirname = path.dirname(fileURLToPath(import.meta.url));

app.use(helmet({ crossOriginResourcePolicy: { policy: "cross-origin" }, contentSecurityPolicy: false }));
app.use(cors({ origin: process.env.APP_URL || true }));
app.use(morgan("tiny"));

app.use(express.json({ limit: "1mb" }));

// Android companion sends only GoPay Merchant notification events using a device token.
app.post("/api/device/gopay-notification", (req, res) => {
  const expected = process.env.GOPAY_DEVICE_TOKEN || "";
  const supplied = String(req.headers.authorization || "").replace(/^Bearer\s+/i, "");
  if (!expected || supplied.length !== expected.length || !cryptoSafeEqual(supplied, expected)) {
    return res.status(401).json({ error: "Device token tidak valid." });
  }
  const schema = z.object({ packageName: z.string().min(3).max(200), title: z.string().max(300).default(""), text: z.string().max(2000).default(""), amount: z.number().int().positive().optional(), postedAt: z.number().int().positive(), eventId: z.string().min(8).max(160) });
  const parsed = schema.safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "Notifikasi tidak valid." });
  const { packageName, title, text, amount, postedAt, eventId } = parsed.data;
  if (Math.abs(Date.now() - postedAt) > 5 * 60 * 1000) return res.status(400).json({ error: "Notifikasi sudah terlalu lama." });
  const parsedAmount = /rp\s*([0-9][0-9.]*)/i.exec(`${title} ${text}`);
  const amountFromText = parsedAmount ? Number(parsedAmount[1].replace(/\./g, "")) : null;
  if (amount && amountFromText !== amount) return res.status(400).json({ error: "Nominal tidak sesuai isi notifikasi." });
  const allowed = (process.env.GOPAY_MERCHANT_PACKAGE || "").split(",").map(x => x.trim()).filter(Boolean);
  if (!allowed.includes(packageName)) return res.status(403).json({ error: "Paket aplikasi bukan GoPay Merchant yang diizinkan." });
  const content = `${title} ${text}`;
  if (/(gagal|dibatalkan|tidak\s+berhasil|belum\s+berhasil|failed|cancelled)/i.test(content) || !/(berhasil|diterima|sukses|successful|received|paid)/i.test(content)) return res.json({ accepted: false, reason: "Bukan notifikasi pembayaran berhasil." });
  try {
    const add = db.prepare("INSERT OR IGNORE INTO gopay_notifications(event_id,package_name,title,body,amount,received_at) VALUES(?,?,?,?,?,CURRENT_TIMESTAMP)");
    const saved = add.run(eventId, packageName, "", "[redacted]", amountFromText || null);
    if (!saved.changes) return res.json({ accepted: true, duplicate: true, matched: false });
    if (!amountFromText) return res.json({ accepted: true, matched: false, reason: "Nominal tidak terbaca; verifikasi manual diperlukan." });
    const candidates = db.prepare("SELECT invoice,id,total FROM transactions WHERE payment_method='gopay' AND payment_status='pending' AND total=? AND created_at >= datetime('now','-15 minutes') ORDER BY id DESC").all(amountFromText);
    if (candidates.length !== 1) {
      db.prepare("UPDATE gopay_notifications SET match_status=? WHERE event_id=?").run(candidates.length ? "ambiguous" : "unmatched", eventId);
      return res.json({ accepted: true, matched: false, reason: candidates.length ? "Lebih dari satu transaksi cocok." : "Tidak ada transaksi pending dengan nominal tersebut." });
    }
    const result = markTransactionPaid(candidates[0].invoice, amountFromText);
    db.prepare("UPDATE gopay_notifications SET match_status='matched',matched_invoice=? WHERE event_id=?").run(candidates[0].invoice, eventId);
    return res.json({ accepted: true, matched: result.changed, invoice: candidates[0].invoice });
  } catch (e) { console.error("[GoPay notification]", e); return res.status(500).json({ error: "Gagal memproses notifikasi." }); }
});

app.get("/api/health", (_req, res) => res.json({ ok: true, app: "EmyPOS", time: new Date().toISOString() }));
app.post("/api/auth/login", async (req, res) => {
  const schema = z.object({ username: z.string().min(1), password: z.string().min(1) });
  const parsed = schema.safeParse(req.body);
  if (!parsed.success) return res.status(400).json({ error: "Username dan password wajib diisi." });
  const user = await login(parsed.data.username, parsed.data.password);
  if (!user) return res.status(401).json({ error: "Username atau password salah." });
  res.json({ token: signToken(user), user });
});
app.get("/api/auth/me", requireAuth, (req, res) => res.json({ user: req.user }));

app.use("/api", requireAuth);

app.get("/api/summary", (_req, res) => {
  const today = db.prepare("SELECT COUNT(*) count, COALESCE(SUM(total),0) revenue FROM transactions WHERE payment_status='paid' AND date(created_at,'localtime')=date('now','localtime')").get();
  const month = db.prepare("SELECT COUNT(*) count, COALESCE(SUM(total),0) revenue FROM transactions WHERE payment_status='paid' AND strftime('%Y-%m',created_at)=strftime('%Y-%m','now','localtime')").get();
  const lowStock = db.prepare("SELECT COUNT(*) count FROM products WHERE stock<=5").get().count;
  const productCount = db.prepare("SELECT COUNT(*) count FROM products").get().count;
  const recent = db.prepare("SELECT invoice,total,payment_method,payment_status,created_at FROM transactions ORDER BY id DESC LIMIT 6").all();
  res.json({ today, month, lowStock, productCount, recent });
});

app.get("/api/products", (req, res) => {
  const q = String(req.query.q || "").trim();
  const rows = q
    ? db.prepare("SELECT * FROM products WHERE name LIKE ? OR sku LIKE ? OR category LIKE ? ORDER BY name").all(`%${q}%`,`%${q}%`,`%${q}%`)
    : db.prepare("SELECT * FROM products ORDER BY name").all();
  res.json(rows);
});
app.post("/api/products", (req, res) => {
  const schema = z.object({
    name: z.string().trim().min(1).max(120),
    sku: z.string().trim().max(80).optional().nullable(),
    category: z.string().trim().max(80).default("Umum"),
    price: z.number().int().min(0),
    cost: z.number().int().min(0).default(0),
    stock: z.number().int().min(0).default(0),
    image_url: z.string().url().optional().or(z.literal("")).nullable()
  });
  const p = schema.safeParse(req.body);
  if (!p.success) return res.status(400).json({ error: "Data produk tidak valid.", details: p.error.flatten() });
  try {
    const r = db.prepare("INSERT INTO products(name,sku,category,price,cost,stock,image_url) VALUES(@name,@sku,@category,@price,@cost,@stock,@image_url)").run({ ...p.data, sku: p.data.sku || null, image_url: p.data.image_url || null });
    if (p.data.stock) db.prepare("INSERT INTO stock_movements(product_id,change_qty,reason) VALUES(?,?,?)").run(r.lastInsertRowid, p.data.stock, "Stok awal");
    res.status(201).json(db.prepare("SELECT * FROM products WHERE id=?").get(r.lastInsertRowid));
  } catch (e) { res.status(400).json({ error: e.message.includes("UNIQUE") ? "SKU sudah digunakan." : "Gagal menyimpan produk." }); }
});
app.put("/api/products/:id", (req, res) => {
  const schema = z.object({
    name: z.string().trim().min(1).max(120), sku: z.string().trim().max(80).optional().nullable(),
    category: z.string().trim().max(80), price: z.number().int().min(0), cost: z.number().int().min(0),
    stock: z.number().int().min(0), image_url: z.string().url().optional().or(z.literal("")).nullable()
  });
  const p = schema.safeParse(req.body);
  if (!p.success) return res.status(400).json({ error: "Data produk tidak valid." });
  const old = db.prepare("SELECT * FROM products WHERE id=?").get(req.params.id);
  if (!old) return res.sendStatus(404);
  try {
    const update = db.transaction(() => {
      db.prepare("UPDATE products SET name=@name,sku=@sku,category=@category,price=@price,cost=@cost,stock=@stock,image_url=@image_url,updated_at=CURRENT_TIMESTAMP WHERE id=@id")
        .run({ ...p.data, sku: p.data.sku || null, image_url: p.data.image_url || null, id: req.params.id });
      if (old.stock !== p.data.stock) db.prepare("INSERT INTO stock_movements(product_id,change_qty,reason) VALUES(?,?,?)").run(old.id, p.data.stock - old.stock, "Penyesuaian stok");
    });
    update();
    res.json(db.prepare("SELECT * FROM products WHERE id=?").get(req.params.id));
  } catch (e) { res.status(400).json({ error: e.message.includes("UNIQUE") ? "SKU sudah digunakan." : "Gagal memperbarui produk." }); }
});
app.delete("/api/products/:id", (req, res) => {
  const used = db.prepare("SELECT COUNT(*) n FROM transaction_items WHERE product_id=?").get(req.params.id).n;
  if (used) return res.status(409).json({ error: "Produk sudah memiliki riwayat transaksi. Ubah stok menjadi 0 atau arsipkan dengan mengubah namanya." });
  db.prepare("DELETE FROM products WHERE id=?").run(req.params.id);
  res.sendStatus(204);
});

app.post("/api/checkout", async (req, res) => {
  const schema = z.object({
    items: z.array(z.object({ productId: z.number().int().positive(), qty: z.number().int().positive().max(999) })).min(1),
    discount: z.number().int().min(0).default(0),
    paymentMethod: z.enum(["cash", "manual", "gopay"]),
    note: z.string().max(250).optional()
  });
  const input = schema.safeParse(req.body);
  if (!input.success) return res.status(400).json({ error: "Keranjang tidak valid." });
  try {
    const create = db.transaction(() => {
      let subtotal = 0;
      const lines = input.data.items.map(({ productId, qty }) => {
        const product = db.prepare("SELECT * FROM products WHERE id=?").get(productId);
        if (!product) throw new Error("Produk tidak ditemukan.");
        if (product.stock < qty) throw new Error(`Stok ${product.name} tidak mencukupi.`);
        subtotal += product.price * qty;
        return { product, qty };
      });
      const discount = Math.min(input.data.discount, subtotal);
      const total = subtotal - discount;
      if (total <= 0) throw new Error("Total transaksi harus lebih dari nol.");
      const invoice = `EMY-${Date.now()}-${Math.random().toString(36).slice(2,7).toUpperCase()}`;
      const status = input.data.paymentMethod === "cash" ? "paid" : input.data.paymentMethod === "manual" ? "pending_manual" : "pending";
      const txn = db.prepare("INSERT INTO transactions(invoice,subtotal,discount,total,payment_method,payment_status,note,cashier,paid_at) VALUES(?,?,?,?,?,?,?,?,?)")
        .run(invoice, subtotal, discount, total, input.data.paymentMethod, status, input.data.note || null, req.user.username, status === "paid" ? new Date().toISOString() : null);
      for (const { product, qty } of lines) {
        db.prepare("INSERT INTO transaction_items(transaction_id,product_id,product_name,qty,price,line_total) VALUES(?,?,?,?,?,?)")
          .run(txn.lastInsertRowid, product.id, product.name, qty, product.price, product.price * qty);
      }
      if (status === "paid") {
        for (const { product, qty } of lines) {
          db.prepare("UPDATE products SET stock=stock-?,updated_at=CURRENT_TIMESTAMP WHERE id=?").run(qty, product.id);
          db.prepare("INSERT INTO stock_movements(product_id,change_qty,reason,transaction_id) VALUES(?,?,?,?)").run(product.id, -qty, "Penjualan tunai", txn.lastInsertRowid);
        }
      }
      return { id: txn.lastInsertRowid, invoice, subtotal, discount, total, status, method: input.data.paymentMethod };
    });
    const transaction = create();
    if (transaction.method === "gopay") {
      sendTelegram(`🟢 <b>MENUNGGU GOPAY MERCHANT</b>\nInvoice: ${transaction.invoice}\nTotal: Rp${transaction.total.toLocaleString("id-ID")}\nMenunggu notifikasi pembayaran dari perangkat kasir.`).catch(console.error);
      return res.status(201).json({ ...transaction, method: "gopay" });
    }
    if (transaction.method === "cash") sendTelegram(`💵 <b>TRANSAKSI TUNAI</b>\\nInvoice: ${transaction.invoice}\\nTotal: Rp${transaction.total.toLocaleString("id-ID")}`).catch(console.error);
    if (transaction.method === "manual") sendTelegram(`🕒 <b>MENUNGGU VERIFIKASI MANUAL</b>\\nInvoice: ${transaction.invoice}\\nTotal: Rp${transaction.total.toLocaleString("id-ID")}`).catch(console.error);
    res.status(201).json(transaction);
  } catch (e) { res.status(400).json({ error: e.message || "Checkout gagal." }); }
});

app.post("/api/transactions/:id/confirm", (req, res) => {
  const txn = db.prepare("SELECT * FROM transactions WHERE id=?").get(req.params.id);
  if (!txn) return res.sendStatus(404);
  if (!["manual", "gopay"].includes(txn.payment_method)) return res.status(400).json({ error: "Metode pembayaran ini tidak dapat dikonfirmasi manual." });
  try {
    const result = markTransactionPaid(txn.invoice);
    res.json({ ok: true, changed: result.changed });
  } catch (e) { res.status(400).json({ error: e.message }); }
});
app.get("/api/transactions", (req, res) => {
  const limit = Math.min(100, Math.max(1, Number(req.query.limit || 50)));
  const rows = db.prepare("SELECT * FROM transactions ORDER BY id DESC LIMIT ?").all(limit);
  res.json(rows);
});
app.get("/api/transactions/:id/items", (req, res) => {
  res.json(db.prepare("SELECT * FROM transaction_items WHERE transaction_id=?").all(req.params.id));
});
app.get("/api/stock-movements", (_req, res) => {
  res.json(db.prepare("SELECT sm.*,p.name product_name FROM stock_movements sm JOIN products p ON p.id=sm.product_id ORDER BY sm.id DESC LIMIT 100").all());
});
app.get("/api/settings/integrations", (_req, res) => res.json({ telegram: telegramReady(), gopayListener: Boolean(process.env.GOPAY_DEVICE_TOKEN && process.env.GOPAY_MERCHANT_PACKAGE) }));
app.post("/api/settings/telegram/test", async (_req, res) => {
  try { await sendTelegram("✅ Tes koneksi EmyPOS berhasil."); res.json({ ok: true }); }
  catch (e) { res.status(400).json({ error: e.message }); }
});
app.get("/api/images/search", async (req, res) => {
  const q = String(req.query.q || "").trim();
  if (!q) return res.status(400).json({ error: "Masukkan kata kunci." });
  if (!process.env.GOOGLE_CSE_API_KEY || !process.env.GOOGLE_CSE_ID) return res.status(503).json({ error: "Pencarian gambar belum diatur. Isi GOOGLE_CSE_API_KEY dan GOOGLE_CSE_ID di environment server." });
  try {
    const url = new URL("https://www.googleapis.com/customsearch/v1");
    url.search = new URLSearchParams({ key: process.env.GOOGLE_CSE_API_KEY, cx: process.env.GOOGLE_CSE_ID, q, searchType: "image", num: "8", safe: "active" });
    const r = await fetch(url, { signal: AbortSignal.timeout(12000) });
    const data = await r.json();
    if (!r.ok) throw new Error(data.error?.message || "Image search failed");
    res.json((data.items || []).map(x => ({ title: x.title, image: x.link, thumbnail: x.image?.thumbnailLink, source: x.displayLink, context: x.image?.contextLink })));
  } catch (e) { res.status(502).json({ error: e.message }); }
});

const dist = path.resolve(__dirname, "../dist");
app.use(express.static(dist));
app.get("*", (req, res, next) => {
  if (req.path.startsWith("/api/") || req.path.startsWith("/webhook/")) return next();
  res.sendFile(path.join(dist, "index.html"), err => { if (err) next(); });
});
app.listen(PORT, "0.0.0.0", () => {
  console.log(`EmyPOS listening on :${PORT}`);
  startTelegramPolling();
});
