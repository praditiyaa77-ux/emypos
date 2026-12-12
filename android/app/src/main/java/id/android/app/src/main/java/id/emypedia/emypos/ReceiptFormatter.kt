package id.emypedia.emypos

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class ReceiptItem(val name: String, val qty: Long, val price: Long, val lineTotal: Long)

data class ReceiptData(
    val storeName: String, val address: String, val phone: String, val footer: String,
    val invoice: String, val paidAtMs: Long, val cashier: String, val items: List<ReceiptItem>,
    val subtotal: Long, val discount: Long, val total: Long,
    val method: String, val cashReceived: Long?, val copy: Boolean
)

/** Fungsi murni (tanpa API Android): data transaksi -> pesan HTML Telegram. */
object ReceiptFormatter {
    const val WIDTH = 30
    private const val MAX_BODY = 3500

    fun money(n: Long): String {
        val s = Math.abs(n).toString().reversed().chunked(3).joinToString(".").reversed()
        return if (n < 0) "-$s" else s
    }

    /** Emoji (surrogate pair) dan karakter kontrol dibuang supaya kolom tetap sejajar. */
    private fun clean(s: String) =
        s.filter { !it.isSurrogate() && (!it.isISOControl() || it == '\n') }.trim()

    /** Bungkus per kata; kata yang lebih panjang dari lebar dipotong. */
    fun wrap(text: String, width: Int = WIDTH): List<String> {
        val out = ArrayList<String>()
        for (para in clean(text).split('\n')) {
            var line = ""
            for (word in para.split(' ').filter { it.isNotEmpty() }) {
                for (part in word.chunked(width)) {
                    if (line.isEmpty()) line = part
                    else if (line.length + 1 + part.length <= width) line += " $part"
                    else { out.add(line); line = part }
                }
            }
            if (line.isNotEmpty()) out.add(line)
        }
        return out
    }

    private fun center(s: String) = wrap(s).map { " ".repeat((WIDTH - it.length) / 2) + it }

    private fun pair(left: String, right: String): List<String> =
        if (left.length + right.length < WIDTH) listOf(left + " ".repeat(WIDTH - left.length - right.length) + right)
        else listOf(left, right.padStart(WIDTH))

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    fun lines(d: ReceiptData): List<String> {
        val time = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("Asia/Jakarta") }.format(Date(d.paidAtMs))
        val sep = "-".repeat(WIDTH)
        val out = ArrayList<String>()
        out += center(d.storeName)
        out += center(d.address)
        out += center(d.phone)
        out += sep
        out += wrap(d.invoice)
        out += "$time WIB"
        out += wrap("Kasir: ${d.cashier}")
        out += sep
        for (i in d.items) {
            out += wrap(i.name)
            out += pair("  ${i.qty} x ${money(i.price)}", money(i.lineTotal))
        }
        out += sep
        out += pair("Subtotal", money(d.subtotal))
        out += pair("Diskon", money(d.discount))
        out += pair("TOTAL", "Rp" + money(d.total))
        out += pair("Metode", when (d.method) { "cash" -> "Tunai"; "gopay" -> "QRIS GoPay"; else -> "Manual" })
        if (d.method == "cash") {
            val received = d.cashReceived ?: d.total
            out += pair("Diterima", money(received))
            out += pair("Kembalian", money(received - d.total))
        }
        out += sep
        out += center(if (d.copy) "*** SALINAN ***" else "*** LUNAS ***")
        out += center(d.footer)
        return out
    }

    /** Satu pesan atau lebih (batas Telegram 4096 karakter). */
    fun format(d: ReceiptData): List<String> {
        val chunks = ArrayList<String>()
        val buf = StringBuilder()
        for (line in lines(d)) {
            if (buf.isNotEmpty() && buf.length + line.length + 1 > MAX_BODY) {
                chunks.add(buf.toString()); buf.setLength(0)
            }
            if (buf.isNotEmpty()) buf.append('\n')
            buf.append(line)
        }
        if (buf.isNotEmpty()) chunks.add(buf.toString())
        return chunks.map { "<pre>${esc(it)}</pre>" }
    }
}
