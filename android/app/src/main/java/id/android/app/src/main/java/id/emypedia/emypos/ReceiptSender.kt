package id.emypedia.emypos

import android.content.Context
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/** Ambil data transaksi, format, kirim ke Telegram. Tidak pernah mengubah status/stok. */
object ReceiptSender {
    private val inFlight = ConcurrentHashMap.newKeySet<Long>()
    /** Pesan gagal kirim otomatis terakhir; diambil (sekali) oleh UI. */
    val failure = AtomicReference<String?>(null)

    /** Dipanggil SETELAH transaksi database di-commit. */
    fun auto(ctx: Context, txId: Long) {
        val app = ctx.applicationContext
        Thread {
            runCatching {
                if (Db.get(app).getSetting("receipt_auto") != "0") send(app, txId)
            }.onFailure { failure.set("Struk belum terkirim: ${reason(it)} Kirim ulang dari Transaksi.") }
        }.start()
    }

    fun reason(e: Throwable): String = when (e) {
        is ApiError -> e.message ?: "Gagal."
        is IOException -> "Tidak ada koneksi internet."
        else -> "Terjadi kesalahan (${e.javaClass.simpleName})."
    }

    /** Blocking (jaringan): panggil dari thread latar. Melempar error bila gagal. */
    fun send(ctx: Context, txId: Long) {
        val db = Db.get(ctx)
        if (!inFlight.add(txId)) throw ApiError(409, "Struk sedang dikirim.")
        try {
            val t = db.row("SELECT * FROM transactions WHERE id=?", txId) ?: throw ApiError(404, "Transaksi tidak ditemukan.")
            if (t.getString("payment_status") != "paid") throw ApiError(400, "Transaksi belum lunas.")
            val token = db.getSetting("telegram_token").orEmpty()
            val targets = Telegram.chatIds(db) // hanya admin toko
            if (token.isBlank() || targets.isEmpty()) throw ApiError(400, "Telegram belum diatur.")
            val messages = ReceiptFormatter.format(data(db, txId, text(t, "receipt_sent_at") != null))

            var delivered = 0
            var error: Throwable? = null
            for (chat in targets) {
                runCatching {
                    for (m in messages) {
                        val r = Telegram.call(token, "sendMessage", JSONObject().put("chat_id", chat).put("text", m).put("parse_mode", "HTML"))
                        if (!r.optBoolean("ok")) throw ApiError(400, "Chat $chat ditolak Telegram (${r.optString("description")}).")
                    }
                }.onSuccess { delivered++ }.onFailure { error = it }
            }
            if (delivered > 0) db.writableDatabase.execSQL("UPDATE transactions SET receipt_sent_at=? WHERE id=?", arrayOf<Any>(Db.nowIso(), txId))
            error?.let { throw ApiError(400, reason(it)) }
        } finally { inFlight.remove(txId) }
    }

    fun data(db: Db, txId: Long, copy: Boolean): ReceiptData {
        val t = db.row("SELECT * FROM transactions WHERE id=?", txId) ?: throw ApiError(404, "Transaksi tidak ditemukan.")
        if (t.getString("payment_status") != "paid") throw ApiError(400, "Transaksi belum lunas.")
        val rows = db.rows("SELECT * FROM transaction_items WHERE transaction_id=?", txId)
        val items = (0 until rows.length()).map {
            val r = rows.getJSONObject(it)
            ReceiptItem(r.getString("product_name"), r.getLong("qty"), r.getLong("price"), r.getLong("line_total"))
        }
        return ReceiptData(
            db.getSetting("store_name") ?: db.getSetting("qris_merchant") ?: "Emy Pos",
            db.getSetting("store_address").orEmpty(), db.getSetting("store_phone").orEmpty(),
            db.getSetting("store_footer") ?: "Terima kasih sudah berbelanja.",
            t.getString("invoice"),
            java.time.Instant.parse(text(t, "paid_at") ?: t.getString("created_at")).toEpochMilli(),
            t.getString("cashier"), items, t.getLong("subtotal"), t.getLong("discount"), t.getLong("total"),
            t.getString("payment_method"),
            if (t.isNull("cash_received")) null else t.getLong("cash_received"), copy
        )
    }

    private fun text(o: JSONObject, key: String): String? = if (o.isNull(key)) null else o.getString(key).ifBlank { null }
}
