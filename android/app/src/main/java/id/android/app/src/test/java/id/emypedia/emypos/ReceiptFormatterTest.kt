package id.emypedia.emypos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiptFormatterTest {
    private fun data(name: String = "Kopi <Susu> & Gula", n: Int = 1, copy: Boolean = false) = ReceiptData(
        "Toko Emy", "Jl. Melati 1", "0812", "Terima kasih", "EMY-1-ABCDE", 0L, "admin",
        List(n) { ReceiptItem(name, 2, 12500, 25000) }, 25000, 0, 25000, "cash", 30000, copy
    )

    @Test fun rupiah() {
        assertEquals("0", ReceiptFormatter.money(0))
        assertEquals("1.000", ReceiptFormatter.money(1000))
        assertEquals("12.345.678", ReceiptFormatter.money(12345678))
    }

    @Test fun lebarTidakTerlampaui() {
        val lines = ReceiptFormatter.lines(data("Sangat".repeat(20) + " panjang sekali nama produknya"))
        assertTrue(lines.all { it.length <= ReceiptFormatter.WIDTH })
    }

    @Test fun isiTunaiDanEscape() {
        val s = ReceiptFormatter.format(data()).single()
        assertTrue(s.startsWith("<pre>") && s.endsWith("</pre>"))
        assertTrue(s.contains("&lt;Susu&gt; &amp;"))
        assertTrue(s.contains("01/01/1970 07:00 WIB"))
        assertTrue(s.lines().any { it.startsWith("Kembalian") && it.endsWith("5.000") })
        assertTrue(s.contains("LUNAS"))
    }

    @Test fun salinan() = assertTrue(ReceiptFormatter.format(data(copy = true)).single().contains("SALINAN"))

    @Test fun strukPanjangDipecah() {
        val parts = ReceiptFormatter.format(data(n = 300))
        assertTrue(parts.size > 1)
        assertTrue(parts.all { it.length <= 4096 })
    }
}
