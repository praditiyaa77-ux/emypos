package id.emypedia.emypos

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Fitur native yang butuh Activity (kamera, galeri, layar pengaturan). */
interface Host {
    fun pickImage(cb: (Uri?) -> Unit)
    /** cb(nilai, pesanError). Keduanya null = dibatalkan pengguna. */
    fun scanBarcode(qrOnly: Boolean, cb: (String?, String?) -> Unit)
    /** Ambil foto dengan kamera. cb(null) = dibatalkan / kamera tidak tersedia. */
    fun takePhoto(cb: (Uri?) -> Unit)
    /** purpose: connect | scan | display. cb(null) = izin diberikan. */
    fun bluetooth(purpose: String, cb: (String?) -> Unit)
    fun applyDisplayMode(on: Boolean)
    fun makeDiscoverable()
    fun printPdf(items: List<LabelItem>, cfg: LabelConfig)
    fun pickBackup(cb: (Uri?) -> Unit)
    fun openNotificationAccess()
    fun openBatterySettings()
    fun isNotificationAccessEnabled(): Boolean
}

/**
 * Pengganti server Express: endpoint-nya sengaja sama dengan versi web (/api/...),
 * jadi UI React tidak perlu tahu bedanya.
 */
class Api(private val ctx: Context, private val host: Host) {
    private val db get() = Db.get(ctx)
    val extra = ExtraRoutes(ctx, host)
    private val auth = ctx.getSharedPreferences("emypos_auth", Context.MODE_PRIVATE)

    private fun j(vararg p: Pair<String, Any?>) = JSONObject().apply { p.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) } }

    fun handle(method: String, rawPath: String, body: String, token: String, reply: (Int, String) -> Unit) {
        try {
            val uri = Uri.parse("http://local$rawPath")
            val path = uri.path ?: "/"
            val json = if (body.isBlank()) JSONObject() else try { JSONObject(body) } catch (e: Exception) { throw ApiError(400, "Data tidak valid.") }
            fun ok(o: Any?, status: Int = 200) = reply(status, o?.toString() ?: "null")

            if (method == "GET" && path == "/api/health") return ok(j("ok" to true, "app" to "Emy Pos"))
            if (method == "POST" && path == "/api/auth/login") return ok(login(json))
            if (extra.public(method, path, json, uri, reply)) return
            // Pulihkan boleh tanpa login HANYA bila belum ada akun (baru diinstal).
            if (method == "POST" && path == "/api/backup/restore") {
                if (auth.getString("hash", null) != null) requireAuth(token)
                return restoreBackup(reply)
            }
            requireAuth(token)
            if (extra.handle(method, path, json, reply)) return

            val txIdMatch = Regex("^/api/transactions/(\\d+)(?:/(confirm|cancel|qris|items|receipt))?$").find(path)
            val productIdMatch = Regex("^/api/products/(\\d+)$").find(path)

            when {
                method == "GET" && path == "/api/auth/me" -> ok(j("user" to j("id" to 1, "username" to auth.getString("user", "admin"), "role" to "admin")))
                method == "GET" && path == "/api/summary" -> ok(summary())

                method == "GET" && path == "/api/products" -> {
                    val q = uri.getQueryParameter("q")?.trim().orEmpty()
                    ok(if (q.isEmpty()) db.rows("SELECT * FROM products ORDER BY name COLLATE NOCASE")
                    else db.rows("SELECT * FROM products WHERE name LIKE ? OR sku LIKE ? OR category LIKE ? ORDER BY name COLLATE NOCASE", "%$q%", "%$q%", "%$q%"))
                }
                method == "POST" && path == "/api/products" -> { ok(saveProduct(null, json), 201); DisplayLink.refreshCatalog() }
                method == "PUT" && productIdMatch != null -> { ok(saveProduct(productIdMatch.groupValues[1].toLong(), json)); DisplayLink.refreshCatalog() }
                method == "DELETE" && productIdMatch != null -> {
                    val id = productIdMatch.groupValues[1].toLong()
                    if (db.scalarLong("SELECT COUNT(*) FROM transaction_items WHERE product_id=?", id) > 0)
                        throw ApiError(409, "Produk sudah punya riwayat transaksi. Ubah stok menjadi 0 atau arsipkan dengan mengubah namanya.")
                    db.writableDatabase.delete("stock_movements", "product_id=?", arrayOf(id.toString()))
                    db.writableDatabase.delete("products", "id=?", arrayOf(id.toString()))
                    reply(204, "null")
                    DisplayLink.refreshCatalog()
                }

                method == "POST" && path == "/api/checkout" -> {
                    val out = checkout(json) // sudah commit saat fungsi kembali
                    if (out.getString("status") == "paid") {
                        ReceiptSender.auto(ctx, out.getLong("id"))
                        DisplayLink.receipt(ctx, out.getLong("id"))
                    }
                    ok(out, 201)
                }
                method == "GET" && path == "/api/transactions" -> {
                    val limit = (uri.getQueryParameter("limit")?.toIntOrNull() ?: 50).coerceIn(1, 100)
                    ok(db.rows("SELECT * FROM transactions ORDER BY id DESC LIMIT ?", limit))
                }
                txIdMatch != null -> {
                    val id = txIdMatch.groupValues[1].toLong()
                    val action = txIdMatch.groupValues[2]
                    val txn = db.row("SELECT * FROM transactions WHERE id=?", id) ?: throw ApiError(404, "Transaksi tidak ditemukan.")
                    when {
                        method == "GET" && action == "" -> ok(txn.put("items", db.rows("SELECT * FROM transaction_items WHERE transaction_id=?", id)))
                        method == "GET" && action == "items" -> ok(db.rows("SELECT * FROM transaction_items WHERE transaction_id=?", id))
                        method == "GET" && action == "qris" -> ok(txQris(txn))
                        method == "POST" && action == "confirm" -> {
                            if (txn.getString("payment_method") == "cash") throw ApiError(400, "Pembayaran tunai sudah otomatis lunas.")
                            val note = json.optString("note").trim()
                            if (note.isNotEmpty()) db.writableDatabase.execSQL("UPDATE transactions SET note=? WHERE id=?", arrayOf(note.take(250), id))
                            ok(j("ok" to true, "changed" to Payments.markPaid(ctx, txn.getString("invoice"))))
                        }
                        method == "POST" && action == "receipt" -> Thread {
                            // Thread sendiri agar jaringan lambat tidak menahan antrean API.
                            try { ReceiptSender.send(ctx, id); ok(j("ok" to true)) }
                            catch (e: Throwable) { reply(400, j("error" to ReceiptSender.reason(e)).toString()) }
                        }.start()
                        method == "POST" && action == "cancel" -> {
                            when (txn.getString("payment_status")) {
                                "paid" -> throw ApiError(400, "Transaksi sudah lunas, tidak bisa dibatalkan.")
                                "cancelled" -> {}
                                else -> db.writableDatabase.execSQL("UPDATE transactions SET payment_status='cancelled' WHERE id=?", arrayOf(id))
                            }
                            DisplayLink.cancelled(id)
                            ok(j("ok" to true))
                        }
                        else -> throw ApiError(404, "Endpoint tidak ditemukan.")
                    }
                }
                method == "GET" && path == "/api/stock-movements" ->
                    ok(db.rows("SELECT sm.*, p.name product_name FROM stock_movements sm JOIN products p ON p.id=sm.product_id ORDER BY sm.id DESC LIMIT 100"))
                method == "GET" && path == "/api/gopay-notifications" ->
                    ok(db.rows("SELECT id,title,body,amount,match_status,matched_invoice,received_at FROM gopay_notifications ORDER BY id DESC LIMIT 20"))

                // ---- pengaturan ----
                method == "GET" && path == "/api/settings/integrations" -> ok(integrations())
                method == "POST" && path == "/api/settings/telegram" -> {
                    db.setSetting("telegram_token", json.optString("token").trim().ifBlank { null } ?: db.getSetting("telegram_token"))
                    db.setSetting("telegram_chat", json.optString("chatId").trim().ifBlank { null })
                    BotService.ensure(ctx)
                    ok(j("ok" to true))
                }
                method == "POST" && path == "/api/settings/telegram/test" -> { Telegram.sendNow(db, "✅ Tes koneksi Emy Pos berhasil."); ok(j("ok" to true)) }
                method == "POST" && path == "/api/settings/listener" -> {
                    val pkg = json.optString("package").trim()
                    if (pkg.isNotEmpty() && !Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+(,\\s*[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+)*$").matches(pkg))
                        throw ApiError(400, "Package name tidak valid. Contoh: com.gojek.gopaymerchant")
                    db.setSetting("listener_package", pkg.ifEmpty { null })
                    ok(j("ok" to true))
                }
                method == "POST" && path == "/api/settings/notification-access" -> { host.openNotificationAccess(); ok(j("ok" to true)) }
                method == "POST" && path == "/api/settings/battery" -> { host.openBatterySettings(); ok(j("ok" to true)) }

                // ---- backup ----
                method == "GET" && path == "/api/backup" -> ok(Backup.info(ctx))
                method == "POST" && path == "/api/backup/send" -> Thread {
                    try { ok(j("message" to Backup.send(ctx))) }
                    catch (e: Throwable) { reply(400, j("error" to ReceiptSender.reason(e)).toString()) }
                }.start()

                // ---- struk ----
                method == "GET" && path == "/api/receipt/notice" -> ok(j("message" to ReceiptSender.failure.getAndSet(null)))
                method == "GET" && path == "/api/settings/store" -> ok(storeSettings())
                method == "POST" && path == "/api/settings/store" -> {
                    for ((key, max) in listOf("store_name" to 60, "store_address" to 200, "store_phone" to 40, "store_footer" to 200))
                        db.setSetting(key, json.optString(key).trim().take(max).ifEmpty { null })
                    db.setSetting("receipt_auto", if (json.optBoolean("receipt_auto", true)) "1" else "0")
                    ok(storeSettings())
                }

                // ---- QRIS ----
                method == "GET" && path == "/api/qris" -> ok(qrisInfo())
                method == "DELETE" && path == "/api/qris" -> {
                    listOf("qris_payload", "qris_merchant", "qris_nmid", "qris_image", "qris_gopay").forEach { db.setSetting(it, null) }
                    File(ImageSearch.mediaDir(ctx, "qris"), "static.jpg").delete()
                    ok(qrisInfo())
                }
                method == "POST" && path == "/api/qris/import" -> importQris(json.optString("source", "image"), reply)
                method == "POST" && path == "/api/qris/preview" -> {
                    val amount = json.optLong("amount", 1000)
                    val payload = db.getSetting("qris_payload") ?: throw ApiError(400, "QRIS belum diunggah.")
                    val dyn = Qris.toDynamic(payload, amount)
                    ok(j("qris" to Qris.renderPngDataUri(dyn), "amount" to amount))
                }

                // ---- gambar & barcode ----
                method == "GET" && path == "/api/images/search" -> {
                    val q = uri.getQueryParameter("q")?.trim().orEmpty()
                    if (q.isEmpty()) throw ApiError(400, "Masukkan kata kunci.")
                    ok(try { ImageSearch.search(q, uri.getQueryParameter("source") ?: "google") } catch (e: Exception) { throw ApiError(502, e.message ?: "Pencarian gambar gagal.") })
                }
                method == "POST" && path == "/api/images/save" -> {
                    val url = json.optString("url")
                    if (url.isBlank()) throw ApiError(400, "URL gambar kosong.")
                    ok(j("url" to try { ImageSearch.saveRemote(ctx, url, json.optString("fallback").ifBlank { null }) } catch (e: Exception) { throw ApiError(502, e.message ?: "Gagal menyimpan gambar.") }))
                }
                method == "GET" && path == "/api/barcode/lookup" -> {
                    val code = uri.getQueryParameter("code")?.trim().orEmpty()
                    if (code.isEmpty()) throw ApiError(400, "Kode barcode kosong.")
                    val res = ImageSearch.lookupBarcode(code)
                    res.put("code", code)
                    res.put("local", db.row("SELECT * FROM products WHERE sku=?", code) ?: JSONObject.NULL)
                    ok(res)
                }
                method == "POST" && path == "/api/native/photo" -> {
                    val cb: (Uri?) -> Unit = { uri ->
                        if (uri == null) reply(200, j("cancelled" to true).toString())
                        else Thread {
                            try { reply(200, j("url" to ImageSearch.saveFromUri(ctx, uri)).toString()) }
                            catch (e: Exception) { reply(400, j("error" to (e.message ?: "Foto gagal disimpan.")).toString()) }
                        }.start()
                    }
                    if (json.optString("source") == "camera") host.takePhoto(cb) else host.pickImage(cb)
                }
                method == "POST" && path == "/api/native/scan" -> host.scanBarcode(false) { value, err ->
                    when {
                        value != null -> reply(200, j("code" to value).toString())
                        err != null -> reply(400, j("error" to err).toString())
                        else -> reply(200, j("cancelled" to true).toString())
                    }
                }
                else -> throw ApiError(404, "Endpoint tidak ditemukan.")
            }
        } catch (e: ApiError) {
            reply(e.status, j("error" to e.message).toString())
        } catch (e: IllegalArgumentException) {
            reply(400, j("error" to e.message).toString())
        } catch (e: SQLiteConstraintException) {
            reply(400, j("error" to (if (e.message?.contains("UNIQUE") == true) "SKU / barcode sudah digunakan." else "Data tidak valid.")).toString())
        } catch (e: Exception) {
            reply(500, j("error" to "Terjadi kesalahan: ${e.message}").toString())
        }
    }

    // ================= auth =================
    private fun hash(pw: String, salt: ByteArray): String {
        val k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pw.toCharArray(), salt, 120_000, 256))
        return k.encoded.joinToString("") { "%02x".format(it) }
    }

    private fun login(json: JSONObject): JSONObject {
        val user = json.optString("username").trim()
        val pw = json.optString("password")
        if (user.isEmpty() || pw.isEmpty()) throw ApiError(400, "Username dan password wajib diisi.")
        val stored = auth.getString("hash", null)
        if (stored == null) {
            if (pw.length < 6) throw ApiError(400, "Password minimal 6 karakter.")
            val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            auth.edit().putString("user", user).putString("salt", salt.joinToString("") { "%02x".format(it) }).putString("hash", hash(pw, salt)).apply()
        } else {
            val salt = auth.getString("salt", "")!!.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val okUser = auth.getString("user", "") == user
            val okPw = MessageDigest.isEqual(hash(pw, salt).toByteArray(), stored.toByteArray())
            if (!okUser || !okPw) { Thread.sleep(400); throw ApiError(401, "Username atau password salah.") }
        }
        val token = UUID.randomUUID().toString() + UUID.randomUUID().toString()
        auth.edit().putString("token", token).putLong("exp", System.currentTimeMillis() + 30L * 24 * 3600 * 1000).apply()
        return j("token" to token, "user" to j("id" to 1, "username" to user, "role" to "admin"))
    }

    private fun requireAuth(token: String) {
        val saved = auth.getString("token", null)
        if (token.isEmpty() || saved == null || !MessageDigest.isEqual(token.toByteArray(), saved.toByteArray()) || System.currentTimeMillis() > auth.getLong("exp", 0))
            throw ApiError(401, "Sesi tidak valid. Silakan login kembali.")
    }

    // ================= ringkasan =================
    private fun summary(): JSONObject {
        fun agg(from: Long): JSONObject {
            val r = db.row("SELECT COUNT(*) count, COALESCE(SUM(total),0) revenue FROM transactions WHERE payment_status='paid' AND COALESCE(paid_at,created_at)>=?", Db.iso(from))!!
            return r
        }
        return j("today" to agg(Db.startOfDayMs()), "month" to agg(Db.startOfMonthMs()),
            "lowStock" to db.scalarLong("SELECT COUNT(*) FROM products WHERE stock<=?", TelegramBot.lowStockThreshold(db)),
            "productCount" to db.scalarLong("SELECT COUNT(*) FROM products"),
            "recent" to db.rows("SELECT invoice,total,payment_method,payment_status,created_at FROM transactions ORDER BY id DESC LIMIT 6"))
    }

    // ================= produk =================
    private fun saveProduct(id: Long?, b: JSONObject): JSONObject {
        val name = b.optString("name").trim()
        if (name.isEmpty() || name.length > 120) throw ApiError(400, "Nama produk wajib diisi (maks 120 karakter).")
        val price = b.optLong("price", -1); val cost = b.optLong("cost", 0); val stock = b.optLong("stock", 0)
        if (price < 0 || cost < 0 || stock < 0) throw ApiError(400, "Harga dan stok tidak boleh negatif.")
        // SKU kosong → dibuatkan barcode otomatis (EAN-13 internal).
        val sku = b.optString("sku").trim().ifEmpty { null } ?: db.nextBarcode()
        val image = b.optString("image_url").trim().ifEmpty { null }
        if (image != null && !(image.startsWith("https://") || image.startsWith("http://"))) throw ApiError(400, "URL foto harus diawali https://")
        val category = b.optString("category").trim().ifEmpty { "Umum" }
        val now = Db.nowIso()
        val w = db.writableDatabase
        val cv = ContentValues().apply {
            put("name", name); put("sku", sku); put("category", category); put("price", price); put("cost", cost); put("stock", stock); put("image_url", image); put("updated_at", now)
        }
        w.beginTransaction()
        try {
            val pid: Long
            if (id == null) {
                cv.put("created_at", now)
                pid = w.insertOrThrow("products", null, cv)
                if (stock > 0) w.insert("stock_movements", null, ContentValues().apply { put("product_id", pid); put("change_qty", stock); put("reason", "Stok awal"); put("created_at", now) })
            } else {
                val old = db.row("SELECT * FROM products WHERE id=?", id) ?: throw ApiError(404, "Produk tidak ditemukan.")
                w.update("products", cv, "id=?", arrayOf(id.toString()))
                pid = id
                if (old.getLong("stock") != stock) w.insert("stock_movements", null, ContentValues().apply { put("product_id", pid); put("change_qty", stock - old.getLong("stock")); put("reason", "Penyesuaian stok"); put("created_at", now) })
            }
            w.setTransactionSuccessful()
            return db.row("SELECT * FROM products WHERE id=?", pid)!!
        } finally { w.endTransaction() }
    }

    // ================= checkout =================
    private fun checkout(b: JSONObject): JSONObject {
        val method = b.optString("paymentMethod")
        if (method !in listOf("cash", "manual", "gopay")) throw ApiError(400, "Metode pembayaran tidak valid.")
        val itemsIn = b.optJSONArray("items") ?: JSONArray()
        if (itemsIn.length() == 0) throw ApiError(400, "Keranjang kosong.")
        val qrisPayload = db.getSetting("qris_payload")
        if (method == "gopay" && qrisPayload.isNullOrBlank())
            throw ApiError(400, "QRIS belum diatur. Buka Pengaturan → QRIS Toko, lalu unggah QRIS statis dari GoPay Merchant.")

        val w = db.writableDatabase
        val now = System.currentTimeMillis()
        val nowIso = Db.iso(now)
        w.beginTransaction()
        try {
            var subtotal = 0L
            val lines = ArrayList<Triple<JSONObject, Long, Long>>()
            val sold = ArrayList<Pair<Long, Long>>()
            for (i in 0 until itemsIn.length()) {
                val it = itemsIn.getJSONObject(i)
                val qty = it.optLong("qty"); if (qty < 1 || qty > 999) throw ApiError(400, "Jumlah produk tidak valid.")
                val p = db.row("SELECT * FROM products WHERE id=?", it.optLong("productId")) ?: throw ApiError(400, "Produk tidak ditemukan.")
                if (p.getLong("stock") < qty) throw ApiError(400, "Stok ${p.getString("name")} tidak mencukupi.")
                subtotal += p.getLong("price") * qty
                lines.add(Triple(p, qty, p.getLong("price")))
            }
            val discount = minOf(b.optLong("discount", 0).coerceAtLeast(0), subtotal)
            val total = subtotal - discount
            if (total <= 0) throw ApiError(400, "Total transaksi harus lebih dari nol.")
            val received = if (method == "cash" && b.has("cashReceived")) b.optLong("cashReceived") else null
            if (received != null && received < total) throw ApiError(400, "Uang diterima kurang dari total.")
            val invoice = "EMY-$now-" + (1..5).map { "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".random() }.joinToString("")
            val status = when (method) { "cash" -> "paid"; "manual" -> "pending_manual"; else -> "pending" }
            val user = auth.getString("user", "admin")
            val txId = w.insertOrThrow("transactions", null, ContentValues().apply {
                put("invoice", invoice); put("subtotal", subtotal); put("discount", discount); put("total", total)
                put("payment_method", method); put("payment_status", status); put("note", b.optString("note").trim().ifEmpty { null }?.take(250))
                put("cash_received", received)
                put("cashier", user); put("created_at", nowIso); if (status == "paid") put("paid_at", nowIso)
            })
            for ((p, qty, price) in lines) {
                w.insertOrThrow("transaction_items", null, ContentValues().apply {
                    put("transaction_id", txId); put("product_id", p.getLong("id")); put("product_name", p.getString("name"))
                    put("qty", qty); put("price", price); put("line_total", price * qty); put("cost", p.getLong("cost"))
                })
                if (status == "paid") {
                    w.execSQL("UPDATE products SET stock=stock-?, updated_at=? WHERE id=?", arrayOf(qty, nowIso, p.getLong("id")))
                    w.insert("stock_movements", null, ContentValues().apply { put("product_id", p.getLong("id")); put("change_qty", -qty); put("reason", "Penjualan tunai"); put("transaction_id", txId); put("created_at", nowIso) })
                    sold.add(p.getLong("id") to (p.getLong("stock") - qty))
                }
            }
            w.setTransactionSuccessful()
            val out = j("id" to txId, "invoice" to invoice, "subtotal" to subtotal, "discount" to discount, "total" to total, "status" to status, "method" to method)
            when (method) {
                "gopay" -> {
                    out.put("qris", Qris.renderPngDataUri(Qris.toDynamic(qrisPayload!!, total)))
                    out.put("expiresAt", now + Payments.MATCH_WINDOW_MS)
                    out.put("merchant", db.getSetting("qris_merchant") ?: "")
                    Telegram.sendAsync(ctx, "🟢 <b>MENUNGGU GOPAY MERCHANT</b>\nInvoice: $invoice\nTotal: ${Payments.rupiah(total)}\nMenunggu notifikasi pembayaran.")
                }
                "cash" -> {
                    Telegram.sendAsync(ctx, "💵 <b>TRANSAKSI TUNAI</b>\nInvoice: $invoice\nTotal: ${Payments.rupiah(total)}")
                    TelegramBot.lowStockAlert(ctx, sold)
                }
                else -> Telegram.sendAsync(ctx, "🕒 <b>MENUNGGU VERIFIKASI MANUAL</b>\nInvoice: $invoice\nTotal: ${Payments.rupiah(total)}")
            }
            return out
        } finally { w.endTransaction() }
    }

    private fun txQris(txn: JSONObject): JSONObject {
        if (txn.getString("payment_method") != "gopay" || txn.getString("payment_status") != "pending") throw ApiError(400, "Transaksi ini tidak menunggu pembayaran QRIS.")
        val payload = db.getSetting("qris_payload") ?: throw ApiError(400, "QRIS belum diatur.")
        val created = java.time.Instant.parse(txn.getString("created_at")).toEpochMilli()
        return j("qris" to Qris.renderPngDataUri(Qris.toDynamic(payload, txn.getLong("total"))), "expiresAt" to created + Payments.MATCH_WINDOW_MS,
            "total" to txn.getLong("total"), "invoice" to txn.getString("invoice"), "merchant" to (db.getSetting("qris_merchant") ?: ""))
    }

    // ================= pengaturan & QRIS =================
    private fun qrisInfo(): JSONObject {
        val payload = db.getSetting("qris_payload")
        return j("configured" to !payload.isNullOrBlank(), "merchant" to db.getSetting("qris_merchant"), "nmid" to db.getSetting("qris_nmid"),
            "image" to db.getSetting("qris_image"), "isGopay" to (db.getSetting("qris_gopay") == "1"))
    }

    private fun restoreBackup(reply: (Int, String) -> Unit) = host.pickBackup { uri ->
        if (uri == null) reply(200, j("cancelled" to true).toString())
        else Thread {
            val tmp = File(ctx.cacheDir, "pilihan-backup")
            try {
                ctx.contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                Backup.restore(ctx, tmp)
                BotService.ensure(ctx)
                DisplayLink.refreshCatalog()
                reply(200, j("ok" to true).toString())
            } catch (e: Throwable) {
                reply(400, j("error" to if (e is ApiError) e.message else "Gagal memulihkan. Data lama tidak diubah.").toString())
            } finally { tmp.delete() }
        }.start()
    }

    private fun storeSettings(): JSONObject {
        val o = j("receipt_auto" to (db.getSetting("receipt_auto") != "0"))
        listOf("store_name", "store_address", "store_phone", "store_footer").forEach { o.put(it, db.getSetting(it).orEmpty()) }
        return o
    }

    private fun integrations(): JSONObject = j(
        "telegram" to Telegram.ready(db),
        "telegramChat" to db.getSetting("telegram_chat"),
        "telegramTokenSet" to !db.getSetting("telegram_token").isNullOrBlank(),
        "botStatus" to db.getSetting("bot_status"),
        "lowStockThreshold" to TelegramBot.lowStockThreshold(db),
        "gopayListener" to host.isNotificationAccessEnabled(),
        "listenerPackage" to (db.getSetting("listener_package") ?: Payments.DEFAULT_PACKAGE),
        "lastSeen" to db.getSetting("listener_last_seen")?.let { runCatching { JSONObject(it) }.getOrNull() },
        "qris" to qrisInfo(),
        "native" to true
    )

    private fun importQris(source: String, reply: (Int, String) -> Unit) {
        fun fail(msg: String) = reply(400, j("error" to msg).toString())
        fun finish(raw: String, imageUri: Uri?) {
            try {
                val payload = Qris.validate(raw)
                val info = Qris.info(payload)
                if (!info.optBoolean("isStatic")) throw ApiError(400, "QRIS ini bukan QRIS statis (sudah berisi nominal). Gunakan QRIS statis dari menu QRIS di GoPay Merchant.")
                if (Qris.parse(payload).any { it.tag == "54" }) throw ApiError(400, "QRIS ini sudah memuat nominal. Gunakan QRIS statis tanpa nominal.")
                db.setSetting("qris_payload", payload)
                db.setSetting("qris_merchant", info.optString("merchant"))
                db.setSetting("qris_nmid", if (info.isNull("nmid")) null else info.optString("nmid"))
                db.setSetting("qris_gopay", if (info.optBoolean("isGopay")) "1" else "0")
                val target = File(ImageSearch.mediaDir(ctx, "qris"), "static.jpg")
                if (imageUri != null) {
                    runCatching { ctx.contentResolver.openInputStream(imageUri)?.use { ins -> target.outputStream().use { ins.copyTo(it) } } }
                    db.setSetting("qris_image", "${ImageSearch.ASSET_HOST}/files/qris/static.jpg?v=${System.currentTimeMillis()}")
                } else { target.delete(); db.setSetting("qris_image", null) }
                reply(200, qrisInfo().put("warning", if (info.optBoolean("isGopay")) JSONObject.NULL else "QRIS ini tidak terdeteksi sebagai GoPay. Pastikan memang QRIS dari GoPay Merchant agar notifikasi pembayaran terbaca.").toString())
            } catch (e: ApiError) { reply(e.status, j("error" to e.message).toString()) }
            catch (e: Exception) { fail(e.message ?: "QRIS tidak valid.") }
        }
        if (source == "camera") {
            host.scanBarcode(true) { value, err ->
                when { value != null -> Thread { finish(value, null) }.start(); err != null -> fail(err); else -> reply(200, j("cancelled" to true).toString()) }
            }
        } else {
            host.pickImage { uri ->
                if (uri == null) { reply(200, j("cancelled" to true).toString()); return@pickImage }
                Thread {
                    val text = runCatching { Qris.decodeFromUri(ctx, uri) }.getOrNull()
                    if (text == null) fail("Kode QR tidak terbaca di gambar itu. Gunakan screenshot/foto QRIS yang jelas, utuh, dan tidak terpotong.") else finish(text, uri)
                }.start()
            }
        }
    }
}
