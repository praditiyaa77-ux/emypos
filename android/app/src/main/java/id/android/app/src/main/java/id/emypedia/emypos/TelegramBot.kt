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
import java.io.File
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
                    JSONObject().put("timeout", 25).put("offset", offset).put("allowed_updates", JSONArray().put("message").put("callback_query")),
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
                    u.optJSONObject("callback_query")?.let { cq ->
                        try { TelegramBot.button(applicationContext, token, cq) }
                        catch (e: Exception) { Log.e("EmyPos", "Bot gagal memproses tombol", e) }
                    }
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
    private const val LOW_PAGE = 8

    /** Tombol yang selalu tampil di bawah kolom ketik → perintah yang dijalankan. */
    private val quick = mapOf("📋 Menu" to "menu", "⚠️ Stok menipis" to "stok", "📊 Hari ini" to "hari", "💾 Backup" to "backup")

    private class Draft(var step: Int = 0) {
        var name = ""; var price = 0L; var cost = 0L; var stock = 0L
        var sku: String? = null; var category = "Umum"; var photo: String? = null
        var at = System.currentTimeMillis()
    }

    private val drafts = HashMap<String, Draft>()

    /** Input teks/foto yang ditunggu setelah sebuah tombol ditekan. */
    private class Ask(val kind: String, val id: Long, val at: Long = System.currentTimeMillis())
    private val asks = HashMap<String, Ask>()

    private fun btn(text: String, data: String) = JSONObject().put("text", text).put("callback_data", data)
    private fun kb(vararg rows: List<JSONObject>) = JSONArray().apply { rows.forEach { r -> put(JSONArray().apply { r.forEach { put(it) } }) } }
    private val backKb get() = kb(listOf(btn("⬅️ Menu", "menu")))

    private val menuKb get() = kb(
        listOf(btn("📊 Hari ini", "r:hari"), btn("Kemarin", "r:kemarin")),
        listOf(btn("7 hari", "r:minggu"), btn("Bulan ini", "r:bulan")),
        listOf(btn("📦 Daftar produk", "list:0"), btn("🔎 Cari produk", "find")),
        listOf(btn("➕ Tambah produk", "add"), btn("⚠️ Stok menipis", "low")),
        listOf(btn("🔔 Batas stok", "thr"), btn("💾 Backup database", "backup")),
        listOf(btn("♻️ Cara pulihkan data", "restore"), btn("❓ Bantuan", "help"))
    )

    private val reportKb get() = kb(
        listOf(btn("📊 Hari ini", "r:hari"), btn("Kemarin", "r:kemarin")),
        listOf(btn("7 hari", "r:minggu"), btn("Bulan ini", "r:bulan")),
        listOf(btn("📋 Menu", "menu"))
    )

    private val thresholdKb get() = kb(
        listOf(btn("3", "thr:3"), btn("5", "thr:5"), btn("10", "thr:10"), btn("20", "thr:20")),
        listOf(btn("📋 Menu", "menu"))
    )

    private const val RESTORE_HELP = "♻️ <b>Pulihkan data</b>\n1. Unduh file emypos-backup-….zip dari chat ini.\n" +
        "2. Sesudah instal ulang: di layar login tekan <b>Pulihkan dari file backup</b>.\n" +
        "Atau dari dalam app: Pengaturan → Backup &amp; Pulihkan.\n<i>Memulihkan menimpa seluruh data.</i>"

    private fun menu(token: String, chatId: String) = reply(token, chatId, "<b>Emy Pos</b> · pilih menu:", menuKb)

    /** Pasang tombol tetap di bawah chat, lalu tampilkan menu. */
    private fun start(token: String, chatId: String) {
        val rows = JSONArray()
        quick.keys.chunked(2).forEach { r -> rows.put(JSONArray().apply { r.forEach { put(JSONObject().put("text", it)) } }) }
        Telegram.call(token, "sendMessage", JSONObject().put("chat_id", chatId).put("text", "Tombol cepat dipasang di bawah 👇")
            .put("reply_markup", JSONObject().put("keyboard", rows).put("resize_keyboard", true).put("is_persistent", true)))
        menu(token, chatId)
    }

    private fun wizardKb(d: Draft): JSONArray {
        val cancel = btn("❌ Batal", "cancel")
        return when (d.step) {
            2, 3, 4, 5 -> kb(listOf(btn("Lewati", "w:-"), cancel))
            6 -> kb(listOf(btn("🔎 Cari foto otomatis", "w:cari")), listOf(btn("Tanpa foto", "w:-"), cancel))
            else -> kb(listOf(cancel))
        }
    }

    private fun productButtons(rows: JSONArray): MutableList<List<JSONObject>> = MutableList(rows.length()) {
        val p = rows.getJSONObject(it)
        listOf(btn("${p.getString("name").take(30)} · ${p.getLong("stock")}", "p:${p.getLong("id")}"))
    }

    private fun product(db: Db, id: Long) = db.row("SELECT * FROM products WHERE id=?", id) ?: throw ApiError(404, "Produk tidak ditemukan.")

    private fun card(db: Db, token: String, chatId: String, id: Long, note: String = "") {
        val p = product(db, id)
        reply(token, chatId, note + "<b>${esc(p.getString("name"))}</b>\nHarga jual: ${Payments.rupiah(p.getLong("price"))}\nModal: ${Payments.rupiah(p.getLong("cost"))}\nStok: <b>${p.getLong("stock")}</b>", kb(
            listOf(btn("Stok +1", "st:$id:1"), btn("+5", "st:$id:5"), btn("+10", "st:$id:10"), btn("✏️ Lain", "ask:stok:$id")),
            listOf(btn("💰 Harga jual", "ask:harga:$id"), btn("Modal", "ask:modal:$id")),
            listOf(btn("🏷 Label 1", "lb:$id:1"), btn("3", "lb:$id:3"), btn("10", "lb:$id:10"), btn("Lain", "ask:label:$id")),
            listOf(btn("🖼 Ganti foto", "ask:foto:$id")),
            listOf(btn("⬅️ Daftar", "list:0"), btn("Menu", "menu"))
        ))
    }

    /** Kunci unik produk untuk fungsi perintah teks yang sudah ada. */
    private fun key(p: JSONObject) = if (p.isNull("sku")) p.getString("name") else p.getString("sku")

    private fun backup(ctx: Context, token: String, chatId: String) {
        reply(token, chatId, "⏳ Membuat backup…")
        val msg = try { "✅ " + Backup.send(ctx) } catch (e: Exception) { "⚠️ " + esc(ReceiptSender.reason(e)) }
        reply(token, chatId, msg, backKb)
    }

    private fun answer(ctx: Context, token: String, chatId: String, a: Ask, text: String, photoId: String?) {
        val db = Db.get(ctx)
        when (a.kind) {
            "find" -> {
                val rows = db.rows("SELECT * FROM products WHERE name LIKE ? OR sku LIKE ? ORDER BY name COLLATE NOCASE LIMIT 10", "%$text%", "%$text%")
                val buttons = productButtons(rows).apply { add(listOf(btn("⬅️ Menu", "menu"))) }
                reply(token, chatId, if (rows.length() == 0) "Tidak ditemukan. Ketik kata lain." else "Pilih produk:", kb(*buttons.toTypedArray()))
                return
            }
            "thr" -> reply(token, chatId, setThreshold(db, text), backKb)
            "stok" -> { val m = restock(db, "${key(product(db, a.id))} | $text"); card(db, token, chatId, a.id, "$m\n\n") }
            "harga" -> { val m = changePrice(db, "${key(product(db, a.id))} | $text | -"); card(db, token, chatId, a.id, "$m\n\n") }
            "modal" -> { val m = changePrice(db, "${key(product(db, a.id))} | - | $text"); card(db, token, chatId, a.id, "$m\n\n") }
            "label" -> {
                val n = text.toIntOrNull()?.takeIf { it in 1..100 } ?: throw ApiError(400, "Ketik angka 1 sampai 100.")
                printLabel(ctx, token, chatId, "${key(product(db, a.id))} $n")
            }
            "foto" -> {
                if (photoId == null) throw ApiError(400, "Kirim foto, bukan teks.")
                setPhoto(ctx, token, chatId, key(product(db, a.id)), photoId)
            }
        }
        asks.remove(chatId)
    }

    fun button(ctx: Context, token: String, cq: JSONObject) {
        val db = Db.get(ctx)
        runCatching { Telegram.call(token, "answerCallbackQuery", JSONObject().put("callback_query_id", cq.optString("id"))) }
        val chatId = cq.optJSONObject("message")?.optJSONObject("chat")?.optLong("id")?.toString() ?: return
        val from = cq.optJSONObject("from")?.optLong("id")?.toString() ?: return
        if (from !in Telegram.chatIds(db)) return
        val d = cq.optString("data").split(':')
        val arg = d.getOrNull(1).orEmpty()
        try {
            if (d[0] != "w") { asks.remove(chatId); drafts.remove(chatId) }
            when (d[0]) {
                "menu" -> menu(token, chatId)
                "cancel" -> menu(token, chatId)
                "r" -> reply(token, chatId, report(db, arg), reportKb)
                "low" -> showLowStock(ctx, token, chatId, arg.toIntOrNull() ?: 0)
                "restore" -> reply(token, chatId, RESTORE_HELP)
                "help" -> reply(token, chatId, HELP, menuKb)
                "backup" -> backup(ctx, token, chatId)
                "find" -> { asks[chatId] = Ask("find", 0); reply(token, chatId, "Ketik nama atau barcode produk.", backKb) }
                "thr" -> if (arg.isEmpty()) {
                    asks[chatId] = Ask("thr", 0)
                    reply(token, chatId, "Batas stok sekarang ${lowStockThreshold(db)}. Pilih atau ketik angka baru.", thresholdKb)
                } else reply(token, chatId, setThreshold(db, arg))
                "add" -> startAdd(ctx, token, chatId, "", null)
                "list" -> {
                    val page = arg.toIntOrNull() ?: 0
                    val rows = db.rows("SELECT * FROM products ORDER BY name COLLATE NOCASE LIMIT 8 OFFSET ?", page * 8)
                    val buttons = productButtons(rows)
                    val nav = ArrayList<JSONObject>()
                    if (page > 0) nav.add(btn("◀️", "list:${page - 1}"))
                    if (db.scalarLong("SELECT COUNT(*) FROM products") > (page + 1) * 8) nav.add(btn("▶️", "list:${page + 1}"))
                    if (nav.isNotEmpty()) buttons.add(nav)
                    buttons.add(listOf(btn("⬅️ Menu", "menu")))
                    reply(token, chatId, "Produk (nama · stok), halaman ${page + 1}:", kb(*buttons.toTypedArray()))
                }
                "p" -> card(db, token, chatId, arg.toLong())
                "st" -> {
                    val m = restock(db, "${key(product(db, arg.toLong()))} | ${d[2]}")
                    card(db, token, chatId, arg.toLong(), "$m\n\n")
                }
                "lb" -> printLabel(ctx, token, chatId, "${key(product(db, arg.toLong()))} ${d[2]}")
                "ask" -> {
                    val id = d[2].toLong()
                    asks[chatId] = Ask(arg, id)
                    val hint = mapOf("stok" to "Ketik jumlah tambahan stok (minus = kurangi).", "harga" to "Ketik harga jual baru.",
                        "modal" to "Ketik harga modal baru.", "label" to "Ketik jumlah label.", "foto" to "Kirim foto produknya.")
                    reply(token, chatId, "${esc(product(db, id).getString("name"))}\n${hint[arg].orEmpty()}", kb(listOf(btn("❌ Batal", "p:$id"))))
                }
                "w" -> drafts[chatId]?.let { wizard(ctx, token, chatId, it, arg, null) } ?: menu(token, chatId)
            }
        } catch (e: ApiError) {
            reply(token, chatId, "⚠️ ${esc(e.message ?: "Gagal.")}", backKb)
        }
    }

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
        "/label Kopi Susu 3 — cetak label produk\n\n" +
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

    /** Dipanggil setelah penjualan (id produk, sisa stok). Kirim peringatan berfoto bila di bawah batas. */
    fun lowStockAlert(ctx: Context, sold: List<Pair<Long, Long>>) {
        val db = Db.get(ctx)
        if (sold.isEmpty() || !Telegram.ready(db)) return
        val thr = lowStockThreshold(db)
        val low = sold.filter { it.second <= thr }
        if (low.isEmpty()) return
        Thread {
            runCatching {
                val token = db.getSetting("telegram_token").orEmpty()
                for ((id, stock) in low) for (chat in Telegram.chatIds(db))
                    runCatching { sendLow(ctx, db, token, chat, id, stock) }
            }
        }.start()
    }

    /** File foto lokal dari URL WebView (…/files/products/x.jpg). */
    private fun photoFile(ctx: Context, p: JSONObject): File? {
        if (p.isNull("image_url")) return null
        val name = p.getString("image_url").substringAfter("/files/products/", "")
        if (name.isEmpty() || name.contains("/") || name.contains("..")) return null
        return File(ImageSearch.mediaDir(ctx, "products"), name).takeIf { it.isFile }
    }

    /** Satu pesan per produk: foto + sisa stok + tombol isi stok. */
    private fun sendLow(ctx: Context, db: Db, token: String, chatId: String, id: Long, stock: Long) {
        val p = product(db, id)
        val caption = "⚠️ <b>${esc(p.getString("name"))}</b>\n" + (if (stock <= 0) "Stok: <b>HABIS</b>" else "Sisa stok: <b>$stock</b>")
        val keys = kb(
            listOf(btn("+1", "st:$id:1"), btn("+5", "st:$id:5"), btn("+10", "st:$id:10"), btn("✏️ Lain", "ask:stok:$id")),
            listOf(btn("🔍 Detail", "p:$id"), btn("📋 Menu", "menu"))
        )
        val file = photoFile(ctx, p)
        val sent = file != null && runCatching { Telegram.sendPhoto(token, chatId, file, caption, keys) }.getOrDefault(false)
        if (!sent) reply(token, chatId, caption + "\n<i>(belum ada foto)</i>".takeIf { file == null }.orEmpty(), keys)
    }

    private fun showLowStock(ctx: Context, token: String, chatId: String, page: Int) {
        val db = Db.get(ctx)
        val thr = lowStockThreshold(db)
        val total = db.scalarLong("SELECT COUNT(*) FROM products WHERE stock<=?", thr)
        if (total == 0L) { reply(token, chatId, "✅ Tidak ada produk dengan stok ≤ $thr."); return }
        val rows = db.rows("SELECT id,stock FROM products WHERE stock<=? ORDER BY stock ASC, name COLLATE NOCASE LIMIT $LOW_PAGE OFFSET ?", thr, page * LOW_PAGE)
        for (i in 0 until rows.length()) {
            val r = rows.getJSONObject(i)
            sendLow(ctx, db, token, chatId, r.getLong("id"), r.getLong("stock"))
        }
        val keys = ArrayList<List<JSONObject>>()
        if (total > (page + 1L) * LOW_PAGE) keys.add(listOf(btn("▶️ Tampilkan berikutnya", "low:${page + 1}")))
        keys.add(listOf(btn("📋 Menu", "menu")))
        reply(token, chatId, "Stok menipis (≤ $thr): $total produk · halaman ${page + 1}", kb(*keys.toTypedArray()))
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
        val cmd = quick[text] ?: m?.groupValues?.get(1)?.lowercase().orEmpty()
        val args = if (m != null) m.groupValues[2].trim() else text
        val photoId = photoFileId(msg)

        if (cmd == "id") { reply(token, chatId, "ID Telegram kamu: <code>$fromId</code>\nID chat ini: <code>$chatId</code>", null); return }

        val admins = Telegram.chatIds(db)
        if (fromId !in admins) {
            if (chat.optString("type") == "private")
                reply(token, chatId, "⛔ Kamu belum terdaftar sebagai admin.\nMinta pemilik menambahkan ID <code>$fromId</code> di Emy Pos → Pengaturan → Telegram Bot → Chat ID.", null)
            return
        }

        try {
            if (cmd.isNotEmpty()) {
                asks.remove(chatId)
                if (cmd != "tambah" && cmd != "add") drafts.remove(chatId)
                when (cmd) {
                    "start" -> start(token, chatId)
                    "menu" -> menu(token, chatId)
                    "help", "bantuan" -> reply(token, chatId, HELP, menuKb)
                    "backup" -> backup(ctx, token, chatId)
                    "hari", "today" -> reply(token, chatId, report(db, "hari"), reportKb)
                    "kemarin", "minggu", "bulan" -> reply(token, chatId, report(db, cmd), reportKb)
                    "laporan" -> reply(token, chatId, report(db, args.ifEmpty { "hari" }), reportKb)
                    "stok", "lowstock" -> showLowStock(ctx, token, chatId, 0)
                    "cari" -> reply(token, chatId, searchProducts(db, args))
                    "batas" -> reply(token, chatId, setThreshold(db, args), thresholdKb)
                    "isi", "restok" -> reply(token, chatId, restock(db, args))
                    "harga" -> reply(token, chatId, changePrice(db, args))
                    "batal" -> reply(token, chatId, "Dibatalkan.")
                    "label" -> printLabel(ctx, token, chatId, args)
                    "tambah", "add" -> startAdd(ctx, token, chatId, args, photoId)
                    "foto" -> setPhoto(ctx, token, chatId, args, photoId)
                    else -> reply(token, chatId, "Perintah tidak dikenal. Ketik /help.")
                }
                return
            }
            asks[chatId]?.takeIf { System.currentTimeMillis() - it.at < DRAFT_TTL }?.let { answer(ctx, token, chatId, it, text, photoId); return }
            val d = drafts[chatId]?.takeIf { System.currentTimeMillis() - it.at < DRAFT_TTL }
            if (d == null) {
                drafts.remove(chatId)
                if (photoId != null) reply(token, chatId, "Untuk produk baru dengan foto, kirim foto dengan caption:\n/tambah Nama | harga jual | modal | stok | barcode | kategori\nUntuk foto produk yang sudah ada: caption /foto BARCODE atau /foto nama.")
                else menu(token, chatId)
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
        reply(token, chatId, "➕ <b>Produk baru</b> (/batal untuk membatalkan)\n" + (if (d.name.isNotEmpty()) "Nama: ${esc(d.name)}\n" else "") + (if (d.photo != null) "Foto: ✔\n" else "") + prompts[d.step], wizardKb(d))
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
        reply(token, chatId, prompts[d.step], wizardKb(d))
    }

    private fun finish(ctx: Context, token: String, chatId: String, d: Draft, photo: String?) {
        val id = createProduct(ctx, d.name, d.price, d.cost, d.stock, d.sku, d.category, photo)
        drafts.remove(chatId)
        reply(token, chatId, savedMessage(ctx, id, photo != null), menuKb)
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
    /** /label nama-atau-barcode [jumlah] */
    private fun printLabel(ctx: Context, token: String, chatId: String, args: String) {
        val db = Db.get(ctx)
        if (args.isBlank()) throw ApiError(400, "Format: /label Kopi Susu 3")
        val tail = args.substringAfterLast(' ').toIntOrNull()?.takeIf { args.contains(' ') && it in 1..100 }
        val p = findProduct(db, if (tail == null) args else args.substringBeforeLast(' ').trim().trimEnd('|').trim())
        val item = LabelItem(p.getString("name"), p.getLong("price"), if (p.isNull("sku")) "" else p.getString("sku"), tail ?: 1)
        val data = try { LabelBuilder.build(listOf(item), LabelPrinter.config(db)) }
        catch (e: IllegalArgumentException) { throw ApiError(400, e.message ?: "Label tidak valid.") }
        LabelPrinter.print(ctx, data) { err ->
            reply(token, chatId, if (err == null) "🏷️ ${item.copies} label ${esc(item.name)} dikirim ke printer." else "⚠️ ${esc(err)}")
        }
    }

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

    private fun reply(token: String, chatId: String, text: String, keyboard: JSONArray? = backKb) {
        val body = JSONObject().put("chat_id", chatId).put("text", text.take(4000)).put("parse_mode", "HTML").put("disable_web_page_preview", true)
        if (keyboard != null) body.put("reply_markup", JSONObject().put("inline_keyboard", keyboard))
        Telegram.call(token, "sendMessage", body)
    }
}
