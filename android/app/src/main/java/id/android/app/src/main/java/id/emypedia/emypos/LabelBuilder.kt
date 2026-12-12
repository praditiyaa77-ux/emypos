package id.emypedia.emypos

import java.io.ByteArrayOutputStream
import java.text.Normalizer

data class LabelItem(val name: String, val price: Long, val sku: String, val copies: Int)

data class LabelConfig(
    val widthMm: Int = 40, val heightMm: Int = 30, val gapMm: Int = 2, val density: Int = 8,
    val direction: Int = 1, val lang: String = "tspl", val storeName: String = ""
)

data class Barcode1D(val ean13: Boolean, val code: String) {
    val modules get() = if (ean13) 95 else 11 * code.length + 35
}

/** Koordinat dalam dot (203 dpi, 8 dot/mm). Dipakai TSPL, pratinjau, dan PDF. */
data class LabelLayout(
    val w: Int, val h: Int, val store: String?, val storeY: Int, val font: Int, val charW: Int,
    val nameLines: List<String>, val nameY: Int, val lineH: Int, val price: String, val priceY: Int,
    val barY: Int, val barH: Int, val narrow: Int
)

/** Fungsi murni (tanpa API Android). */
object LabelBuilder {
    /** ASCII saja: aksen dikonversi, emoji dibuang. */
    fun clean(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "").filter { it.code in 32..126 }
        .replace("\\", "/").replace(Regex(" +"), " ").trim()

    fun checkDigit(body12: String): Int {
        var sum = 0
        body12.forEachIndexed { i, c -> sum += (c - '0') * (if (i % 2 == 0) 1 else 3) }
        return (10 - sum % 10) % 10
    }

    fun barcode(sku: String): Barcode1D {
        val s = clean(sku)
        val digits = s.isNotEmpty() && s.all { it in '0'..'9' }
        return when {
            digits && s.length == 12 -> Barcode1D(true, s + checkDigit(s))
            digits && s.length == 13 && checkDigit(s.take(12)) == s[12] - '0' -> Barcode1D(true, s)
            else -> Barcode1D(false, s)
        }
    }

    /** Maksimal 2 baris; sisa teks dipotong. */
    fun twoLines(text: String, width: Int): List<String> {
        val all = ReceiptFormatter.wrap(text, width.coerceAtLeast(1))
        return all.take(2)
    }

    fun layout(item: LabelItem, cfg: LabelConfig): LabelLayout {
        val w = cfg.widthMm * 8
        val h = cfg.heightMm * 8
        val bar = barcode(item.sku)
        require(bar.code.isNotEmpty()) { "Produk \"${item.name}\" belum punya barcode/SKU." }
        require(bar.modules <= w) { "Barcode \"${bar.code}\" terlalu panjang untuk lebar label ${cfg.widthMm} mm." }
        val name = clean(item.name)
        val fonts = listOf(Triple(3, 16, 26), Triple(2, 12, 22), Triple(1, 8, 14))
        val f = fonts.firstOrNull { ReceiptFormatter.wrap(name, ((w - 16) / it.second).coerceAtLeast(1)).size <= 2 } ?: fonts.last()
        val store = clean(cfg.storeName).take((w - 16) / 8).ifEmpty { null }?.takeIf { h >= 200 }
        val nameY = if (store != null) 22 else 6
        val lines = twoLines(name, (w - 16) / f.second)
        val priceY = nameY + lines.size * f.third + 2
        val barY = priceY + 28
        val barH = h - barY - 26
        require(barH >= 24) { "Label terlalu pendek." }
        val narrow = ((w - 16) / bar.modules).coerceIn(1, 3)
        return LabelLayout(w, h, store, 4, f.first, f.second, lines, nameY, f.third,
            "Rp" + ReceiptFormatter.money(item.price), priceY, barY, barH.coerceAtMost(100), narrow)
    }

    fun tspl(item: LabelItem, cfg: LabelConfig): String {
        val l = layout(item, cfg)
        val bar = barcode(item.sku)
        fun q(s: String) = s.replace("\"", "'")
        val b = StringBuilder()
        fun cmd(s: String) { b.append(s).append("\r\n") }
        cmd("SIZE ${cfg.widthMm} mm,${cfg.heightMm} mm")
        cmd("GAP ${cfg.gapMm} mm,0 mm")
        cmd("DENSITY ${cfg.density}")
        cmd("DIRECTION ${cfg.direction}")
        cmd("CLS")
        l.store?.let { cmd("TEXT 8,${l.storeY},\"1\",0,1,1,\"${q(it)}\"") }
        l.nameLines.forEachIndexed { i, s -> cmd("TEXT 8,${l.nameY + i * l.lineH},\"${l.font}\",0,1,1,\"${q(s)}\"") }
        cmd("TEXT 8,${l.priceY},\"3\",0,1,1,\"${l.price}\"")
        val x = ((l.w - bar.modules * l.narrow) / 2).coerceAtLeast(0)
        val type = if (bar.ean13) "EAN13" else "128"
        val data = if (bar.ean13) bar.code.take(12) else q(bar.code)
        cmd("BARCODE $x,${l.barY},\"$type\",${l.barH},1,0,${l.narrow},${l.narrow},\"$data\"")
        cmd("PRINT 1,${item.copies}")
        return b.toString()
    }

    fun escPos(item: LabelItem, cfg: LabelConfig): ByteArray {
        val dots = minOf(cfg.widthMm, 48) * 8
        val bar = barcode(item.sku)
        require(bar.code.isNotEmpty()) { "Produk \"${item.name}\" belum punya barcode/SKU." }
        require(bar.modules * 2 <= dots) { "Barcode \"${bar.code}\" terlalu panjang untuk printer ini." }
        val chars = dots / 12
        val one = ByteArrayOutputStream()
        fun raw(vararg v: Int) = v.forEach { one.write(it) }
        fun text(s: String) { one.write(s.toByteArray(Charsets.US_ASCII)); raw(10) }
        raw(27, 64, 27, 123, if (cfg.direction == 0) 1 else 0, 27, 97, 1)
        clean(cfg.storeName).ifEmpty { null }?.let { text(it.take(chars)) }
        raw(27, 69, 1)
        twoLines(clean(item.name), chars).forEach { text(it) }
        text("Rp" + ReceiptFormatter.money(item.price))
        raw(27, 69, 0)
        raw(29, 104, (cfg.heightMm * 3).coerceIn(40, 120), 29, 119, 2, 29, 72, 2, 29, 102, 0)
        val data = if (bar.ean13) bar.code.take(12) else "{B" + bar.code.replace("{", "{{")
        raw(29, 107, if (bar.ean13) 67 else 73, data.length)
        one.write(data.toByteArray(Charsets.US_ASCII))
        raw(10, 27, 74, (cfg.gapMm * 8).coerceIn(0, 255), 10)
        val all = ByteArrayOutputStream()
        repeat(item.copies) { all.write(one.toByteArray()) }
        return all.toByteArray()
    }

    fun build(items: List<LabelItem>, cfg: LabelConfig): ByteArray {
        val out = ByteArrayOutputStream()
        for (i in items) out.write(if (cfg.lang == "escpos") escPos(i, cfg) else tspl(i, cfg).toByteArray(Charsets.US_ASCII))
        return out.toByteArray()
    }
}
