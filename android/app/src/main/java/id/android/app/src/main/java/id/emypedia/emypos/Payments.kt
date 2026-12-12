package id.emypedia.emypos

import android.content.ContentValues
import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

class ApiError(val status: Int, message: String) : RuntimeException(message)

object Telegram {
    /** Beberapa Chat ID boleh diisi, dipisah koma / spasi / baris baru. Semua admin menerima notifikasi dan boleh memakai perintah bot. */
    fun chatIds(db: Db): List<String> =
        db.getSetting("telegram_chat").orEmpty().split(',', ';', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() }

    fun ready(db: Db) = !db.getSetting("telegram_token").isNullOrBlank() && chatIds(db).isNotEmpty()

    /** Panggil method Bot API. Mengembalikan JSON respons Telegram (ok=false bila ditolak). */
    fun call(token: String, method: String, body: JSONObject, readTimeoutMs: Int = 15000): JSONObject {
        val c = URL("https://api.telegram.org/bot$token/$method").openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"; c.connectTimeout = 10000; c.readTimeout = readTimeoutMs; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return try { JSONObject(text) } catch (e: Exception) { JSONObject().put("ok", false).put("description", "HTTP $code") }
        } finally { c.disconnect() }
    }

    /** Unggah file (foto) dengan multipart. Mengembalikan true bila diterima Telegram. */
    fun sendPhoto(token: String, chat: String, file: java.io.File, caption: String, keyboard: org.json.JSONArray?): Boolean {
        val boundary = "emy${System.nanoTime()}"
        val c = URL("https://api.telegram.org/bot$token/sendPhoto").openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 10000; c.readTimeout = 30000
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            c.outputStream.use { o ->
                fun text(s: String) = o.write(s.toByteArray(Charsets.UTF_8))
                fun field(k: String, v: String) = text("--$boundary\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n")
                field("chat_id", chat)
                field("caption", caption)
                field("parse_mode", "HTML")
                if (keyboard != null) field("reply_markup", JSONObject().put("inline_keyboard", keyboard).toString())
                text("--$boundary\r\nContent-Disposition: form-data; name=\"photo\"; filename=\"${file.name}\"\r\nContent-Type: image/jpeg\r\n\r\n")
                file.inputStream().use { it.copyTo(o) }
                text("\r\n--$boundary--\r\n")
            }
            return c.responseCode in 200..299
        } finally { c.disconnect() }
    }

    /** Kirim di thread terpisah; gagal diam-diam (tidak boleh menggagalkan transaksi). */
    fun sendAsync(ctx: Context, text: String) {
        val db = Db.get(ctx)
        if (!ready(db)) return
        Thread { runCatching { sendNow(db, text) } }.start()
    }

    fun sendNow(db: Db, text: String) {
        val token = db.getSetting("telegram_token").orEmpty()
        val chats = chatIds(db)
        if (token.isBlank() || chats.isEmpty()) throw ApiError(400, "Isi Bot Token dan Chat ID Telegram dulu.")
        var sent = 0
        var lastErr = ""
        for (chat in chats) {
            val r = call(token, "sendMessage", JSONObject().put("chat_id", chat).put("text", text).put("parse_mode", "HTML").put("disable_web_page_preview", true))
            if (r.optBoolean("ok")) sent++ else lastErr = r.optString("description")
        }
        if (sent == 0) throw ApiError(400, "Telegram menolak pesan ($lastErr). Periksa token dan chat ID.")
    }
}

object Payments {
    const val DEFAULT_PACKAGE = "com.gojek.gopaymerchant"
    const val MATCH_WINDOW_MS = 15 * 60 * 1000L
    private val lock = Any()

    fun rupiah(n: Long): String = "Rp" + "%,d".format(java.util.Locale("id", "ID"), n)

    /** Tandai transaksi lunas + kurangi stok (idempoten). Mengembalikan true bila status benar-benar berubah. */
    fun markPaid(ctx: Context, invoice: String, receivedAmount: Long? = null): Boolean {
        synchronized(lock) {
            val db = Db.get(ctx)
            val txn = db.row("SELECT * FROM transactions WHERE invoice=?", invoice) ?: throw ApiError(404, "Transaksi tidak ditemukan.")
            when (txn.getString("payment_status")) {
                "paid" -> return false
                "cancelled" -> throw ApiError(400, "Transaksi ini sudah dibatalkan.")
            }
            if (receivedAmount != null && receivedAmount != txn.getLong("total")) throw ApiError(400, "Nominal pembayaran tidak cocok.")
            val w = db.writableDatabase
            val txnId = txn.getLong("id")
            val now = Db.nowIso()
            val sold = ArrayList<Pair<Long, Long>>()
            w.beginTransaction()
            try {
                val items = db.rows("SELECT * FROM transaction_items WHERE transaction_id=?", txnId)
                for (i in 0 until items.length()) {
                    val it = items.getJSONObject(i)
                    if (it.isNull("product_id")) continue
                    val pid = it.getLong("product_id")
                    val stock = db.scalarLong("SELECT stock FROM products WHERE id=?", pid)
                    val exists = db.scalarLong("SELECT COUNT(*) FROM products WHERE id=?", pid) > 0
                    if (!exists || stock < it.getLong("qty")) throw ApiError(400, "Stok tidak cukup untuk ${it.getString("product_name")}.")
                    w.execSQL("UPDATE products SET stock=stock-?, updated_at=? WHERE id=?", arrayOf(it.getLong("qty"), now, pid))
                    sold.add(pid to (stock - it.getLong("qty")))
                    w.insert("stock_movements", null, ContentValues().apply {
                        put("product_id", pid); put("change_qty", -it.getLong("qty")); put("reason", "Penjualan"); put("transaction_id", txnId); put("created_at", now)
                    })
                }
                w.execSQL("UPDATE transactions SET payment_status='paid', paid_at=? WHERE id=?", arrayOf(now, txnId))
                w.setTransactionSuccessful()
            } finally { w.endTransaction() }
            val methodLabel = when (txn.getString("payment_method")) { "gopay" -> "GoPay Merchant (QRIS)"; "cash" -> "Tunai"; else -> "Manual" }
            Telegram.sendAsync(ctx, "✅ <b>PEMBAYARAN DITERIMA</b>\nInvoice: $invoice\nTotal: ${rupiah(txn.getLong("total"))}\nMetode: $methodLabel")
            TelegramBot.lowStockAlert(ctx, sold)
            ReceiptSender.auto(ctx, txnId)
            DisplayLink.receipt(ctx, txnId, auto = true)
            return true
        }
    }

    private val amountRegex = Regex("(?i)rp\\.?\\s*([0-9]{1,3}(?:\\.[0-9]{3})+|[0-9]+)(?:,[0-9]{1,2})?")
    private val positive = Regex("(?i)diterima|berhasil|sukses|successful|received|paid|masuk")
    private val negative = Regex("(?i)gagal|dibatalkan|tidak\\s+berhasil|belum\\s+berhasil|failed|cancel")
    // Notifikasi sisi PEMBAYAR (aplikasi GoPay biasa): "kamu barusan bayar Rp1 ke ...". Bukan uang masuk toko.
    private val payerSide = Regex("(?i)barusan\\s+bayar|kamu\\s+(sudah\\s+)?(bayar|membayar)|pembayaranmu")

    fun parseAmount(text: String): Long? =
        amountRegex.find(text)?.groupValues?.get(1)?.replace(".", "")?.toLongOrNull()?.takeIf { it > 0 }

    /** Dipanggil oleh NotificationListenerService untuk setiap notifikasi baru. */
    fun handleNotification(ctx: Context, pkg: String, key: String, postedAt: Long, title: String, text: String, appLabel: String?) {
        val db = Db.get(ctx)
        val allowed = (db.getSetting("listener_package") ?: DEFAULT_PACKAGE).split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val isMerchantApp = pkg in allowed || appLabel.equals("GoPay Merchant", ignoreCase = true)
        val gopayish = isMerchantApp || pkg.contains("gopay", true) || pkg.contains("gojek", true) || (appLabel ?: "").contains("gopay", true)
        val content = "$title $text".trim()

        fun lastSeen(verdict: String) {
            if (!gopayish) return
            db.setSetting("listener_last_seen", JSONObject().put("package", pkg).put("app", appLabel ?: JSONObject.NULL)
                .put("title", title.take(80)).put("text", text.take(140)).put("at", Db.nowIso()).put("verdict", verdict).toString())
        }

        if (!isMerchantApp) { lastSeen("Diabaikan: bukan aplikasi GoPay Merchant"); return }
        if (negative.containsMatchIn(content)) { lastSeen("Diabaikan: bukan pembayaran berhasil"); return }
        if (payerSide.containsMatchIn(content)) { lastSeen("Diabaikan: notifikasi pembayar, bukan uang masuk"); return }
        if (!positive.containsMatchIn(content)) { lastSeen("Diabaikan: bukan notifikasi pembayaran"); return }
        if (kotlin.math.abs(System.currentTimeMillis() - postedAt) > 10 * 60 * 1000L) { lastSeen("Diabaikan: notifikasi terlalu lama"); return }

        val amount = parseAmount(content)
        val eventId = MessageDigest.getInstance("SHA-256").digest("$pkg:$key:$postedAt:$title:$text".toByteArray()).joinToString("") { "%02x".format(it) }
        val w = db.writableDatabase
        val inserted = w.insertWithOnConflict("gopay_notifications", null, ContentValues().apply {
            put("event_id", eventId); put("package_name", pkg); put("title", title.take(200)); put("body", text.take(500))
            if (amount != null) put("amount", amount); put("match_status", "unmatched"); put("received_at", Db.nowIso())
        }, android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE)
        if (inserted == -1L) return // duplikat
        if (amount == null) {
            w.execSQL("UPDATE gopay_notifications SET match_status='unreadable' WHERE event_id=?", arrayOf(eventId))
            lastSeen("Nominal tidak terbaca, cek manual"); return
        }
        val since = Db.iso(System.currentTimeMillis() - MATCH_WINDOW_MS)
        val candidates = db.rows("SELECT invoice FROM transactions WHERE payment_method='gopay' AND payment_status='pending' AND total=? AND created_at>=? ORDER BY id ASC", amount, since)
        if (candidates.length() == 0) {
            lastSeen("Uang masuk ${rupiah(amount)} tapi tidak ada transaksi menunggu dengan nominal itu")
            Telegram.sendAsync(ctx, "⚠️ <b>UANG MASUK TANPA TRANSAKSI</b>\nNominal: ${rupiah(amount)}\nTidak ada transaksi GoPay menunggu dengan nominal itu. Periksa manual.")
            return
        }
        // Bila ada beberapa transaksi dengan nominal sama, yang paling lama menunggu dilunasi lebih dulu (FIFO).
        val invoice = candidates.getJSONObject(0).getString("invoice")
        val status = if (candidates.length() > 1) "matched_fifo" else "matched"
        try {
            markPaid(ctx, invoice, amount)
            w.execSQL("UPDATE gopay_notifications SET match_status=?, matched_invoice=? WHERE event_id=?", arrayOf(status, invoice, eventId))
            lastSeen("Cocok → $invoice lunas")
        } catch (e: Exception) {
            w.execSQL("UPDATE gopay_notifications SET match_status='error' WHERE event_id=?", arrayOf(eventId))
            lastSeen("Gagal melunasi $invoice: ${e.message}")
        }
    }
}
