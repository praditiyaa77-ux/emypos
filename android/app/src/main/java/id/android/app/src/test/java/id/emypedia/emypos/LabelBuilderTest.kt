package id.emypedia.emypos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LabelBuilderTest {
    private val item = LabelItem("Kopi Susu \"Aren\" ☕", 18000, "4006381333931", 3)

    @Test fun bersihkanTeks() = assertEquals("Cafe", LabelBuilder.clean("Café ☕"))

    @Test fun jenisBarcode() {
        assertTrue(LabelBuilder.barcode("4006381333931").ean13)
        assertEquals("4006381333931", LabelBuilder.barcode("400638133393").code)
        assertFalse(LabelBuilder.barcode("4006381333932").ean13)
        assertFalse(LabelBuilder.barcode("ABC-1").ean13)
    }

    @Test fun tspl() {
        val s = LabelBuilder.tspl(item, LabelConfig())
        assertTrue(s.startsWith("SIZE 40 mm,30 mm\r\n"))
        assertTrue(s.contains("\"EAN13\"") && s.contains("\"400638133393\""))
        assertTrue(s.contains("'Aren'"))
        assertTrue(s.endsWith("PRINT 1,3\r\n"))
    }

    @Test fun namaPanjangDuaBaris() {
        val l = LabelBuilder.layout(item.copy(name = "sangat panjang ".repeat(20)), LabelConfig(30, 20))
        assertEquals(2, l.nameLines.size)
    }

    @Test fun escPos() {
        val b = LabelBuilder.escPos(item.copy(copies = 1), LabelConfig(lang = "escpos"))
        assertEquals(27, b[0].toInt())
        assertEquals(64, b[1].toInt())
        assertTrue((0 until b.size - 2).any { b[it].toInt() == 29 && b[it + 1].toInt() == 107 && b[it + 2].toInt() == 67 })
    }
}
