package id.emypedia.emypos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Utilitas QRIS (standar EMVCo Merchant-Presented Mode).
 * QRIS statis (tag 01 = "11") diubah jadi dinamis (tag 01 = "12") dengan menyisipkan nominal (tag 54)
 * lalu menghitung ulang CRC16-CCITT (tag 63).
 */
object Qris {
    data class Tlv(val tag: String, val value: String)

    fun parse(payload: String): List<Tlv> {
        val out = ArrayList<Tlv>()
        var i = 0
        while (i < payload.length) {
            if (i + 4 > payload.length) throw IllegalArgumentException("Format QRIS rusak.")
            val tag = payload.substring(i, i + 2)
            val len = payload.substring(i + 2, i + 4).toIntOrNull() ?: throw IllegalArgumentException("Format QRIS rusak.")
            val end = i + 4 + len
            if (end > payload.length) throw IllegalArgumentException("Format QRIS rusak.")
            out.add(Tlv(tag, payload.substring(i + 4, end)))
            i = end
        }
        return out
    }

    fun crc16(s: String): String {
        var crc = 0xFFFF
        for (b in s.toByteArray(Charsets.US_ASCII)) {
            crc = crc xor ((b.toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if ((crc and 0x8000) != 0) (crc shl 1) xor 0x1021 else crc shl 1
                crc = crc and 0xFFFF
            }
        }
        return "%04X".format(crc)
    }

    /** Pastikan teks hasil scan memang QRIS yang utuh dan CRC-nya benar. */
    fun validate(raw: String): String {
        val p = raw.trim()
        if (!p.startsWith("000201")) throw IllegalArgumentException("Ini bukan kode QRIS. Pastikan gambar yang dipilih adalah QRIS statis GoPay Merchant.")
        if (p.length < 20 || p.substring(p.length - 8, p.length - 4) != "6304") throw IllegalArgumentException("Data QRIS tidak lengkap (tag CRC tidak ditemukan).")
        val expected = crc16(p.substring(0, p.length - 4))
        if (!expected.equals(p.takeLast(4), ignoreCase = true)) throw IllegalArgumentException("QRIS rusak (CRC tidak cocok). Coba gambar yang lebih jelas.")
        parse(p)
        return p.substring(0, p.length - 4) + expected
    }

    fun info(payload: String): JSONObject {
        val t = parse(payload)
        fun find(tag: String) = t.firstOrNull { it.tag == tag }?.value
        var nmid: String? = null
        for (x in t) {
            val n = x.tag.toIntOrNull() ?: continue
            if (n in 26..51) {
                val inner = runCatching { parse(x.value) }.getOrNull() ?: continue
                inner.firstOrNull { it.tag == "02" && it.value.startsWith("ID") }?.let { nmid = it.value }
            }
        }
        val acquirer = t.firstOrNull { it.tag == "26" }?.let { runCatching { parse(it.value).firstOrNull { x -> x.tag == "00" }?.value }.getOrNull() }
        val isGopay = payload.contains("GO-JEK", true) || payload.contains("GOPAY", true)
        return JSONObject().apply {
            put("merchant", find("59") ?: "")
            put("city", find("60") ?: "")
            put("nmid", nmid ?: JSONObject.NULL)
            put("acquirer", acquirer ?: JSONObject.NULL)
            put("isStatic", find("01") == "11")
            put("isGopay", isGopay)
        }
    }

    /** Ubah QRIS statis jadi dinamis dengan nominal tertentu. */
    fun toDynamic(payload: String, amount: Long): String {
        require(amount > 0) { "Nominal harus lebih dari nol." }
        val list = parse(payload.trim()).filter { it.tag != "63" && it.tag != "54" }
            .map { if (it.tag == "01") Tlv("01", "12") else it }.toMutableList()
        val amountTlv = Tlv("54", amount.toString())
        val idx = list.indexOfFirst { (it.tag.toIntOrNull() ?: 0) > 54 }
        if (idx < 0) list.add(amountTlv) else list.add(idx, amountTlv)
        val body = list.joinToString("") { it.tag + "%02d".format(it.value.length) + it.value } + "6304"
        return body + crc16(body)
    }

    fun renderPngDataUri(content: String, size: Int = 640): String {
        val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 2, EncodeHintType.CHARACTER_SET to "UTF-8")
        val m = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
        val bmp = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.ARGB_8888)
        val px = IntArray(m.width * m.height)
        for (y in 0 until m.height) for (x in 0 until m.width) px[y * m.width + x] = if (m.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        bmp.setPixels(px, 0, m.width, 0, 0, m.width, m.height)
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, bos)
        return "data:image/png;base64," + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
    }

    /** Baca isi QR dari gambar (galeri / screenshot). */
    fun decodeFromUri(ctx: Context, uri: Uri): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2400) sample *= 2
        val full = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
        for (target in intArrayOf(0, 1400, 900, 600)) {
            val bmp = if (target == 0 || maxOf(full.width, full.height) <= target) full else {
                val r = target.toFloat() / maxOf(full.width, full.height)
                Bitmap.createScaledBitmap(full, (full.width * r).toInt(), (full.height * r).toInt(), true)
            }
            decodeBitmap(bmp)?.let { return it }
        }
        return null
    }

    private fun decodeBitmap(bmp: Bitmap): String? {
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val src = RGBLuminanceSource(w, h, px)
        val hints = mapOf<DecodeHintType, Any>(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))
        val attempts = listOf(HybridBinarizer(src), GlobalHistogramBinarizer(src), HybridBinarizer(src.invert()))
        for (bin in attempts) {
            try { return MultiFormatReader().decode(BinaryBitmap(bin), hints).text } catch (_: NotFoundException) {}
        }
        return null
    }
}
