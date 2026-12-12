package id.emypedia.emypos

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * Foreground service yang menjalankan bot Telegram DI DALAM app (long polling getUpdates, tanpa server).
 * HP kasir harus online. Bila bot tidak merespons, cek status di Pengaturan → Telegram Bot.
 */
class BotService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        synchronized(lockObj) {
            val a = active
            if (a == null || !a.isAlive) {
                val t = Thread({ loop() }, "emypos-telegram-bot")
                t.isDaemon = true
                active = t
                t.start()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        synchronized(lockObj) { active?.interrupt(); active = null }
        super.onDestroy()
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Bot Telegram", NotificationManager.IMPORTANCE_MIN))
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("Emy Pos · Bot Telegram aktif")
            .setContentText("Menerima perintah admin lewat Telegram")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIF_ID, n)
    }

    private fun loop() {
        val me = Thread.currentThread()
        val db = Db.get(applicationContext)
        var offset = 0L
        var webhookClearedFor = ""
        var lastStatus = ""
        fun status(s: String) { if (s != lastStatus) { lastStatus = s; runCatching { db.setSetting("bot_status", s) } } }

        while (active === me) {
            try {
                val token = db.getSetting("telegram_token").orEmpty()
                if (token.isBlank() || Telegram.chatIds(db).isEmpty()) {
                    status("Belum diatur (isi Bot token dan Chat ID)")
                    stopSelf()
                    return
                }
                // Bila token ini pernah dipakai dengan webhook, getUpdates akan ditolak (409).
                if (webhookClearedFor != token) {
                    Telegram.call(token, "deleteWebhook", JSONObject().put("drop_pending_updates", false))
                    webhookClearedFor = token
                }
                val r = Telegram.call(
                    token, "getUpdates",
                    JSONObject().put("timeout", 25).put("offset", offset).put("allowed_updates", JSONArray().put("message")),
                    40000
                )
                if (!r.optBoolean("ok")) {
                    val code = r.optInt("error_code")
                    status(
                        when (code) {
                            401 -> "Token bot salah (401). Periksa Bot token."
                            409 -> "Konflik (409): token ini sedang dipakai bot lain (mis. server lama). Matikan yang lain."
                            else -> "Error Telegram: ${r.optString("description")}"
                        }
                    )
                    Thread.sleep(if (code == 409) 10000 else 5000)
                    continue
                }
                status("Aktif · menerima perintah")
                val arr = r.optJSONArray("result") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val u = arr.getJSONObject(i)
                    offset = u.getLong("update_id") + 1
                    val msg = u.optJSONObject("message") ?: continue
                    try { TelegramBot.handle(applicationContext, token, msg) }
                    catch (e: Exception) { Log.e("EmyPos", "Bot gagal memproses pesan", e) }
                }
            } catch (e: InterruptedException) {
                return
            } catch (e: Exception) {
                status("Koneksi gagal: ${e.message ?: "tidak ada internet?"}")
                try { Thread.sleep(5000) } catch (_: InterruptedException) { return }
            }
        }
    }

    companion object {
        private const val CHANNEL = "emypos_bot"
        private const val NOTIF_ID = 1201
        private val lockObj = Any()
        @Volatile private var active: Thread? = null

        /** Jalankan bot bila Telegram sudah diatur. Aman dipanggil berulang. */
        fun ensure(ctx: Context) {
            try {
                if (!Telegram.ready(Db.get(ctx))) return
                val i = Intent(ctx, BotService::class.java)
                ctx.startForegroundService(i)
            } catch (e: Exception) {
                Log.w("EmyPos", "Bot tidak bisa dijalankan dari sini: ${e.message}")
            }
        }
    }
}

/** Logika perintah bot: tambah produk (+foto), laporan omzet/laba, stok menipis. */
object TelegramBot {
    private const val DAY = 24L * 3600 * 1000
    private const val DRAFT_TTL = 15L * 60 * 1000

    private class Draft(var step: Int = 0) {
        var name = ""; var price = 0L; var cost = 0L; var stock = 0L
        var sku: String? = null; var category = "Umum"; var photo: String? = null
        var at = System.currentTimeMillis()
    }

    private val drafts = HashMap<String, Draft>()

    private val prompts = listOf(
        "Nama produk?",
        "Harga jual? (contoh: 15000 atau 15k)",
        "Harga modal? (ketik - bila belum tahu)",
        "Stok awal? (angka, - = 0)",
        "Barcode / SKU? (ketik - = dibuatkan otomatis)",
        "Kategori? (- = Umum)",
        "Kirim <b>foto produk</b>, atau ketik <b>cari</b> untuk cari otomatis dari internet, atau <b>-</b> tanpa foto."
    )

    private const val HELP = "<b>Emy Pos Bot</b>\n\n" +
        "<b>Laporan</b>\n" +
        "/hari — transaksi, omzet, laba hari ini\n" +
        "/kemarin · /minggu · /bulan\n\n" +
        "<b>Stok</b>\n" +
        "/stok — produk stok menipis\n" +
        "/cari kata — cari produk (nama / barcode)\n" +
        "/batas 5 — ubah batas stok menipis\n" +
        "/isi Kopi Susu 10 — tambah stok (angka minus = kurangi)\n" +
        "/harga Kopi Susu 18000 — ubah harga jual\n" +
        "/harga Kopi Susu | 18000 | 10000 — harga jual | modal (- = tidak diubah)\n\n" +
        "<b>Tambah produk</b>\n" +
        "/tambah — ditanya satu per satu\n" +
        "Atau sekali kirim (bisa dengan foto sebagai caption):\n" +
        "/tambah Nama | harga jual | modal | stok | barcode | kategori\n" +
        "Contoh: /tambah Kopi Susu | 15000 | 9000 | 20 | 8991234567890 | Minuman\n" +
        "Barcode dikosongkan (atau -) = dibuatkan otomatis.\n" +
        "Foto susulan: kirim foto dengan caption /foto BARCODE atau /foto nama\n\n" +
        "/batal — batalkan proses tambah produk\n" +
        "/id — lihat ID Telegram kamu"

    // ---------------------------------------------------------------- notifikasi stok
    fun lowStockThreshold(db: Db): Long = (db.getSetting("low_stock_threshold")?.toLongOrNull() ?: 5L).coerceAtLeast(0)

    /** Dipanggil setelah penjualan menyimpan stok baru (nama, sisa stok). Kirim peringatan bila di bawah batas. */
    fun lowStockAlert(ctx: Context, sold: List<Pair<String, Long>>) {
        if (sold.isEmpty()) return
        val thr = lowStockThreshold(Db.get(ctx))
        val low = sold.filter { it.second <= thr }
        if (low.isEmpty()) return
        val lines = low.joinToString("\n") { "• ${esc(it.first)}: ${if (it.second <= 0) "HABIS" else "sisa ${it.second}"}" }
        Telegram.sendAsync(ctx, "⚠️ <b>STOK MENIPIS</b> (batas $thr)\n$lines")
    }

    // ---------------------------------------------------------------- pesan masuk
    fun handle(ctx: Context, token: String, msg: JSONObject) {
        val db = Db.get(ctx)
        val chat = msg.optJSONObject("chat") ?: return
        val chatId = chat.optLong("id").toString()
        val fromId = msg.optJSONObject("from")?.optLong("id")?.toString().orEmpty()
        if (System.currentTimeMillis() / 1000 - msg.optLong("date") > 600) return // abaikan pesan lama

        val text = msg.optString("text").ifEmpty { msg.optString("caption") }.trim()
        val m = Regex("^/([A-Za-z_]+)(?:@\\w+)?\\s*([\\s\\S]*)$").find(text)
        val cmd = m?.groupValues?.get(1)?.lowercase().orEmpty()
        val args = if (m != null) m.groupValues[2].trim() else text
        val photoId = photoFileId(msg)

        if (cmd == "id") { reply(token, chatId, "ID Telegram kamu: <code>$fromId</code>\nID chat ini: <code>$chatId</code>"); return }

        val admins = Telegram.chatIds(db)
        if (fromId !in admins) {
            if (chat.optString("type") == "private")
                reply(token, chatId, "⛔ Kamu belum terdaftar sebagai admin.\nMinta pemilik menambahkan ID <code>$fromId</code> di Emy Pos → Pengaturan → Telegram Bot → Chat ID.")
            return
        }

        try {
            if (cmd.isNotEmpty()) {
                if (cmd != "tambah" && cmd != "add") drafts.remove(chatId)
                when (cmd) {
                    "start", "help", "bantuan" -> reply(token, chatId, HELP)
                    "hari", "today" -> reply(token, chatId, report(db, "hari"))
                    "kemarin", "minggu", "bulan" -> reply(token, chatId, report(db, cmd))
                    "laporan" -> reply(token, chatId, report(db, args.ifEmpty { "hari" }))
                    "stok", "lowstock" -> reply(token, chatId, lowStockList(db))
                    "cari" -> reply(token, chatId, searchProducts(db, args))
                    "batas" -> reply(token, chatId, setThreshold(db, args))
                    "isi", "restok" -> reply(token, chatId, restock(db, args))
                    "harga" -> reply(token, chatId, changePrice(db, args))
                    "batal" -> reply(token, chatId, "Dibatalkan.")
                    "tambah", "add" -> startAdd(ctx, token, chatId, args, photoId)
                    "foto" -> setPhoto(ctx, token, chatId, args, photoId)
                    else -> reply(token, chatId, "Perintah tidak dikenal. Ketik /help.")
                }
                return
            }
            val d = drafts[chatId]?.takeIf { System.currentTimeMillis() - it.at < DRAFT_TTL }
            if (d == null) {
                drafts.remove(chatId)
                if (photoId != null) reply(token, chatId, "Untuk produk baru dengan foto, kirim foto dengan caption:\n/tambah Nama | harga jual | modal | stok | barcode | kategori\nUntuk foto produk yang sudah ada: caption /foto BARCODE atau /foto nama.")
                return
            }
            wizard(ctx, token, chatId, d, text, photoId)
        } catch (e: ApiError) {
            reply(token, chatId, "⚠️ ${esc(e.message ?: "Gagal.")}")
        } catch (e: Exception) {
            reply(token, chatId, "⚠️ Terjadi kesalahan: ${esc(e.message ?: e.javaClass.simpleName)}")
        }
    }

    // ---------------------------------------------------------------- tambah produk
    private fun startAdd(ctx: Context, token: String, chatId: String, args: String, photoId: String?) {
        if (args.contains('|')) {
            val f = args.split('|').map { it.trim() }
            val name = f[0]
            if (name.isEmpty()) throw ApiError(400, "Nama produk wajib diisi.")
            val price = parseMoney(f.getOrNull(1), "Harga jual") ?: throw ApiError(400, "Harga jual wajib diisi. Contoh: /tambah Kopi Susu | 15000 | 9000 | 20")
            val cost = parseMoney(f.getOrNull(2), "Modal") ?: 0L
            val stock = parseMoney(f.getOrNull(3), "Stok") ?: 0L
            val sku = f.getOrNull(4)?.takeIf { it.isNotEmpty() && it != "-" }
            val category = f.getOrNull(5)?.takeIf { it.isNotEmpty() && it != "-" } ?: "Umum"
            val photo = photoId?.let { downloadPhoto(ctx, token, it) }
            val id = createProduct(ctx, name, price, cost, stock, sku, category, photo)
            reply(token, chatId, savedMessage(ctx, id, photo != null))
            return
        }
        val d = Draft()
        if (args.isNotEmpty()) {
            d.name = args.take(120); d.step = 1
        }
        if (photoId != null) d.photo = downloadPhoto(ctx, token, photoId)
        drafts[chatId] = d
        reply(token, chatId, "➕ <b>Produk baru</b> (/batal untuk membatalkan)\n" + (if (d.name.isNotEmpty()) "Nama: ${esc(d.name)}\n" else "") + (if (d.photo != null) "Foto: ✔\n" else "") + prompts[d.step])
    }

    private fun wizard(ctx: Context, token: String, chatId: String, d: Draft, text: String, photoId: String?) {
        d.at = System.currentTimeMillis()
        val skip = text == "-" || text.isEmpty()
        when (d.step) {
            0 -> { if (text.isEmpty() || text.length > 120) throw ApiError(400, "Nama produk wajib diisi (maks 120 karakter)."); d.name = text }
            1 -> d.price = parseMoney(text, "Harga jual") ?: throw ApiError(400, "Harga jual wajib diisi. Contoh: 15000")
            2 -> d.cost = parseMoney(text, "Modal") ?: 0L
            3 -> d.stock = parseMoney(text, "Stok") ?: 0L
            4 -> {
                val sku = if (skip) null else text
                if (sku != null) Db.get(ctx).row("SELECT name FROM products WHERE sku=?", sku)?.let { throw ApiError(400, "Barcode $sku sudah dipakai produk ${it.getString("name")}.") }
                d.sku = sku
            }
            5 -> d.category = if (skip) "Umum" else text.take(80)
            6 -> {
                val url: String? = when {
                    photoId != null -> downloadPhoto(ctx, token, photoId)
                    text.equals("cari", true) -> searchPhoto(ctx, d.name)
                    skip -> null
                    else -> throw ApiError(400, "Kirim foto, ketik cari, atau ketik -.")
                }
                finish(ctx, token, chatId, d, url)
                return
            }
        }
        d.step++
        if (d.step == 6 && d.photo != null) { finish(ctx, token, chatId, d, d.photo); return }
        reply(token, chatId, prompts[d.step])
    }

    private fun finish(ctx: Context, token: String, chatId: String, d: Draft, photo: String?) {
        val id = createProduct(ctx, d.name, d.price, d.cost, d.stock, d.sku, d.category, photo)
        drafts.remove(chatId)
        reply(token, chatId, savedMessage(ctx, id, photo != null))
    }

    private fun savedMessage(ctx: Context, id: Long, hasPhoto: Boolean): String {
        // Dibaca ulang dari DB agar tampilan sama persis dengan yang tersimpan.
        val p = Db.get(ctx).row("SELECT * FROM products WHERE id=?", id) ?: return "✅ Produk tersimpan."
        val sku = if (p.isNull("sku")) "—" else esc(p.getString("sku"))
        return "✅ <b>Produk ditambahkan</b>\n${esc(p.getString("name"))}\n" +
            "Harga jual: ${Payments.rupiah(p.getLong("price"))}\n" +
            "Modal: ${Payments.rupiah(p.getLong("cost"))}\n" +
            "Stok: ${p.getLong("stock")}\n" +
            "Barcode: $sku\n" +
            "Kategori: ${esc(p.getString("category"))}\n" +
            "Foto: ${if (hasPhoto) "✔" else "— (kirim foto dengan caption /foto ${if (p.isNull("sku")) "nama produk" else "BARCODE"})"}"
    }

    private fun createProduct(ctx: Context, name: String, price: Long, cost: Long, stock: Long, sku: String?, category: String, image: String?): Long {
        val db = Db.get(ctx)
        if (sku != null) db.row("SELECT name FROM products WHERE sku=?", sku)?.let { throw ApiError(400, "Barcode $sku sudah dipakai produk ${it.getString("name")}.") }
        val finalSku = sku ?: db.nextBarcode() // kosong → barcode otomatis
        val now = Db.nowIso()
        val w = db.writableDatabase
        w.beginTransaction()
        try {
            val pid = w.insertOrThrow("products", null, ContentValues().apply {
                put("name", name); put("sku", finalSku); put("category", category); put("price", price); put("cost", cost)
                put("stock", stock); put("image_url", image); put("created_at", now); put("updated_at", now)
            })
            if (stock > 0) w.insert("stock_movements", null, ContentValues().apply {
                put("product_id", pid); put("change_qty", stock); put("reason", "Stok awal (Telegram)"); put("created_at", now)
            })
            w.setTransactionSuccessful()
            return pid
        } finally { w.endTransaction() }
    }

    private fun setPhoto(ctx: Context, token: String, chatId: String, args: String, photoId: String?) {
        if (photoId == null) throw ApiError(400, "Kirim foto dengan caption /foto BARCODE atau /foto nama produk.")
        if (args.isEmpty()) throw ApiError(400, "Tulis barcode atau nama produk setelah /foto.")
        val db = Db.get(ctx)
        val p = findProduct(db, args)
        val url = downloadPhoto(ctx, token, photoId)
        db.writableDatabase.execSQL("UPDATE products SET image_url=?, updated_at=? WHERE id=?", arrayOf(url, Db.nowIso(), p.getLong("id")))
        reply(token, chatId, "🖼 Foto <b>${esc(p.getString("name"))}</b> diperbarui.")
    }


    // ---------------------------------------------------------------- stok & harga
    private fun findProduct(db: Db, q: String): JSONObject {
        db.row("SELECT * FROM products WHERE sku=?", q)?.let { return it }
        db.row("SELECT * FROM products WHERE lower(name)=lower(?)", q)?.let { return it }
        val rows = db.rows("SELECT * FROM products WHERE name LIKE ? ORDER BY name COLLATE NOCASE LIMIT 6", "%$q%")
        if (rows.length() == 0) throw ApiError(404, "Produk \"$q\" tidak ditemukan.")
        if (rows.length() > 1) throw ApiError(400, "Ada beberapa produk cocok:\n" + (0 until rows.length()).joinToString("\n") { "• ${rows.getJSONObject(it).getString("name")}" } + "\nPakai barcode atau nama yang lebih lengkap.")
        return rows.getJSONObject(0)
    }

    /** "nama produk 10" atau "nama produk | 10" → ("nama produk", "10"). */
    private fun splitLast(args: String, usage: String): Pair<String, String> {
        val a = args.trim()
        if (a.contains('|')) {
            val q = a.substringBefore('|').trim(); val v = a.substringAfter('|').trim()
            if (q.isEmpty() || v.isEmpty()) throw ApiError(400, usage)
            return q to v
        }
        val i = a.lastIndexOf(' ')
        if (i <= 0) throw ApiError(400, usage)
        return a.substring(0, i).trim() to a.substring(i + 1).trim()
    }

    private fun restock(db: Db, args: String): String {
        val usage = "Format: /isi nama atau barcode jumlah\nContoh: /isi Kopi Susu 10 (tambah) atau /isi Kopi Susu -2 (kurangi)"
        val (q, v) = splitLast(args, usage)
        val qty = v.toLongOrNull() ?: throw ApiError(400, usage)
        if (qty == 0L) throw ApiError(400, "Jumlah tidak boleh 0.")
        val p = findProduct(db, q)
        val old = p.getLong("stock"); val now = old + qty
        if (now < 0) throw ApiError(400, "Stok ${p.getString("name")} hanya $old, tidak bisa dikurangi ${-qty}.")
        val w = db.writableDatabase
        val ts = Db.nowIso()
        w.beginTransaction()
        try {
            w.execSQL("UPDATE products SET stock=?, updated_at=? WHERE id=?", arrayOf(now, ts, p.getLong("id")))
            w.insert("stock_movements", null, ContentValues().apply {
                put("product_id", p.getLong("id")); put("change_qty", qty)
                put("reason", if (qty > 0) "Tambah stok (Telegram)" else "Koreksi stok (Telegram)"); put("created_at", ts)
            })
            w.setTransactionSuccessful()
        } finally { w.endTransaction() }
        return "📦 <b>${esc(p.getString("name"))}</b>\nStok: $old → <b>$now</b>"
    }

    private fun changePrice(db: Db, args: String): String {
        val usage = "Format: /harga nama atau barcode harga jual\nContoh: /harga Kopi Susu 18000\nUbah modal juga: /harga Kopi Susu | 18000 | 10000"
        val q: String; val price: Long?; val cost: Long?
        if (args.contains('|')) {
            val f = args.split('|').map { it.trim() }
            q = f[0]; price = parseMoney(f.getOrNull(1), "Harga jual"); cost = parseMoney(f.getOrNull(2), "Modal")
        } else {
            val (name, v) = splitLast(args, usage)
            q = name; price = parseMoney(v, "Harga jual"); cost = null
        }
        if (q.isEmpty() || (price == null && cost == null)) throw ApiError(400, usage)
        val p = findProduct(db, q)
        val newPrice = price ?: p.getLong("price"); val newCost = cost ?: p.getLong("cost")
        db.writableDatabase.execSQL("UPDATE products SET price=?, cost=?, updated_at=? WHERE id=?", arrayOf(newPrice, newCost, Db.nowIso(), p.getLong("id")))
        return "💰 <b>${esc(p.getString("name"))}</b>\nHarga jual: ${Payments.rupiah(p.getLong("price"))} → <b>${Payments.rupiah(newPrice)}</b>\nModal: ${Payments.rupiah(p.getLong("cost"))} → <b>${Payments.rupiah(newCost)}</b>"
    }

    // ---------------------------------------------------------------- foto
    private fun photoFileId(msg: JSONObject): String? {
        val arr = msg.optJSONArray("photo") ?: return null
        if (arr.length() == 0) return null
        return arr.getJSONObject(arr.length() - 1).optString("file_id").ifEmpty { null } // ukuran terbesar ada di akhir
    }

    private fun downloadPhoto(ctx: Context, token: String, fileId: String): String {
        val r = Telegram.call(token, "getFile", JSONObject().put("file_id", fileId))
        val path = r.optJSONObject("result")?.optString("file_path").orEmpty()
        if (!r.optBoolean("ok") || path.isEmpty()) throw ApiError(400, "Gagal mengambil foto dari Telegram.")
        try { return ImageSearch.saveRemote(ctx, "https://api.telegram.org/file/bot$token/$path", null) }
        catch (e: Exception) { throw ApiError(400, "Foto gagal disimpan. Coba kirim ulang.") }
    }

    private fun searchPhoto(ctx: Context, name: String): String {
        val results = try { ImageSearch.search(name, "google") } catch (e: Exception) { throw ApiError(502, "Pencarian foto gagal. Kirim foto manual atau ketik -.") }
        for (i in 0 until minOf(results.length(), 5)) {
            val it = results.getJSONObject(i)
            try { return ImageSearch.saveRemote(ctx, it.getString("image"), it.optString("thumbnail").ifEmpty { null }) } catch (_: Exception) {}
        }
        throw ApiError(502, "Tidak ada foto yang bisa diunduh. Kirim foto manual atau ketik -.")
    }

    // ---------------------------------------------------------------- laporan
    private fun report(db: Db, label: String): String {
        val now = System.currentTimeMillis()
        val day = Db.startOfDayMs()
        val (fromMs, toMs, title) = when (label.lowercase()) {
            "hari", "today", "" -> Triple(day, now + 60_000, "Hari ini")
            "kemarin" -> Triple(day - DAY, day, "Kemarin")
            "minggu", "7hari" -> Triple(day - 6 * DAY, now + 60_000, "7 hari terakhir")
            "bulan" -> Triple(Db.startOfMonthMs(), now + 60_000, "Bulan ini")
            else -> throw ApiError(400, "Pilihan laporan: hari, kemarin, minggu, bulan.")
        }
        val from = Db.iso(fromMs); val to = Db.iso(toMs)
        val paid = "payment_status='paid' AND COALESCE(paid_at,created_at)>=? AND COALESCE(paid_at,created_at)<?"
        val t = db.row("SELECT COUNT(*) c, COALESCE(SUM(total),0) rev, COALESCE(SUM(discount),0) disc FROM transactions WHERE $paid", from, to)!!
        val items = db.row(
            "SELECT COALESCE(SUM(ti.qty),0) qty, COALESCE(SUM(ti.line_total - ti.qty*COALESCE(ti.cost,p.cost,0)),0) gross " +
                "FROM transaction_items ti JOIN transactions t ON t.id=ti.transaction_id LEFT JOIN products p ON p.id=ti.product_id " +
                "WHERE t.payment_status='paid' AND COALESCE(t.paid_at,t.created_at)>=? AND COALESCE(t.paid_at,t.created_at)<?", from, to)!!
        val pending = db.scalarLong("SELECT COUNT(*) FROM transactions WHERE payment_status IN ('pending','pending_manual') AND created_at>=? AND created_at<?", from, to)
        val profit = items.getLong("gross") - t.getLong("disc")
        return "📊 <b>Laporan · $title</b>\n" +
            "Transaksi: <b>${t.getLong("c")}</b>\n" +
            "Barang terjual: ${items.getLong("qty")}\n" +
            "Omzet: <b>${Payments.rupiah(t.getLong("rev"))}</b>\n" +
            "Laba: <b>${Payments.rupiah(profit)}</b>\n" +
            (if (pending > 0) "Menunggu pembayaran: $pending\n" else "") +
            "<i>Laba = penjualan − modal − diskon. Hanya transaksi lunas.</i>"
    }

    private fun lowStockList(db: Db): String {
        val thr = lowStockThreshold(db)
        val rows = db.rows("SELECT name,stock FROM products WHERE stock<=? ORDER BY stock ASC, name COLLATE NOCASE LIMIT 40", thr)
        if (rows.length() == 0) return "✅ Tidak ada produk dengan stok ≤ $thr."
        return "⚠️ <b>Stok menipis</b> (≤ $thr)\n" + (0 until rows.length()).joinToString("\n") {
            val r = rows.getJSONObject(it)
            "• ${esc(r.getString("name"))}: ${if (r.getLong("stock") <= 0) "HABIS" else r.getLong("stock")}"
        }
    }

    private fun searchProducts(db: Db, q: String): String {
        if (q.isEmpty()) throw ApiError(400, "Tulis kata kunci: /cari kopi")
        val rows = db.rows("SELECT name,sku,price,stock FROM products WHERE name LIKE ? OR sku LIKE ? ORDER BY name COLLATE NOCASE LIMIT 10", "%$q%", "%$q%")
        if (rows.length() == 0) return "Produk \"${esc(q)}\" tidak ditemukan."
        return (0 until rows.length()).joinToString("\n") {
            val r = rows.getJSONObject(it)
            "• <b>${esc(r.getString("name"))}</b> — ${Payments.rupiah(r.getLong("price"))} · stok ${r.getLong("stock")}" + (if (r.isNull("sku")) "" else " · ${esc(r.getString("sku"))}")
        }
    }

    private fun setThreshold(db: Db, args: String): String {
        val n = args.trim().toLongOrNull()
        if (n == null || n < 0 || n > 100000) return "Batas stok menipis sekarang: <b>${lowStockThreshold(db)}</b>\nUbah dengan: /batas 10"
        db.setSetting("low_stock_threshold", n.toString())
        return "✅ Batas stok menipis diubah menjadi <b>$n</b>."
    }

    // ---------------------------------------------------------------- util
    /** Angka dari teks: "15000", "15.000", "Rp15.000", "15k". Kosong atau "-" = null. */
    private fun parseMoney(s: String?, label: String): Long? {
        val t = s?.trim()?.lowercase().orEmpty()
        if (t.isEmpty() || t == "-") return null
        var x = t.replace("rp", "").replace(".", "").replace(",", "").replace(" ", "")
        var mult = 1L
        if (x.endsWith("k")) { mult = 1000L; x = x.dropLast(1) }
        val n = x.toLongOrNull() ?: throw ApiError(400, "$label tidak valid: \"$s\". Tulis angka saja, contoh 15000.")
        if (n < 0) throw ApiError(400, "$label tidak boleh negatif.")
        return n * mult
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun reply(token: String, chatId: String, text: String) {
        Telegram.call(token, "sendMessage", JSONObject().put("chat_id", chatId).put("text", text.take(4000)).put("parse_mode", "HTML").put("disable_web_page_preview", true))
    }
}
