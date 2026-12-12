package id.emypedia.emypos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.util.Base64
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream

/** Gambar label untuk pratinjau dan PDF (Android Canvas). */
object LabelRender {
    fun draw(c: Canvas, item: LabelItem, cfg: LabelConfig) {
        val l = LabelBuilder.layout(item, cfg)
        val bar = LabelBuilder.barcode(item.sku)
        val p = Paint().apply { color = Color.BLACK; typeface = Typeface.MONOSPACE }
        fun text(s: String, y: Int, size: Float) { p.textSize = size; c.drawText(s, 8f, y + size * 0.85f, p) }
        l.store?.let { text(it, l.storeY, 13f) }
        l.nameLines.forEachIndexed { i, s -> text(s, l.nameY + i * l.lineH, l.charW / 0.6f) }
        text(l.price, l.priceY, 26f)
        val m = MultiFormatWriter().encode(bar.code, if (bar.ean13) BarcodeFormat.EAN_13 else BarcodeFormat.CODE_128, 1, 1,
            mapOf(EncodeHintType.MARGIN to 0))
        val unit = l.narrow.toFloat()
        val x0 = (l.w - m.width * unit) / 2f
        for (x in 0 until m.width) if (m.get(x, 0)) c.drawRect(x0 + x * unit, l.barY.toFloat(), x0 + (x + 1) * unit, (l.barY + l.barH).toFloat(), p)
        p.textSize = 18f; p.textAlign = Paint.Align.CENTER
        c.drawText(bar.code, l.w / 2f, (l.barY + l.barH + 19).toFloat(), p)
    }

    fun previewDataUri(item: LabelItem, cfg: LabelConfig): String {
        val bmp = Bitmap.createBitmap(cfg.widthMm * 8, cfg.heightMm * 8, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply { drawColor(Color.WHITE); draw(this, item, cfg) }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        return "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    /** Harus dipanggil dari UI thread dengan Context Activity. */
    fun print(activity: Context, items: List<LabelItem>, cfg: LabelConfig) {
        val labels = items.flatMap { i -> List(i.copies) { i } }
        val manager = activity.getSystemService(Context.PRINT_SERVICE) as PrintManager
        val size = PrintAttributes.MediaSize("emy_label", "Label", cfg.widthMm * 1000 * 10 / 254, cfg.heightMm * 1000 * 10 / 254)
        val adapter = object : PrintDocumentAdapter() {
            var pageW = 0; var pageH = 0
            val labelW = cfg.widthMm * 72f / 25.4f
            val labelH = cfg.heightMm * 72f / 25.4f
            fun cols() = (pageW / labelW + 0.05f).toInt().coerceAtLeast(1)
            fun perPage() = cols() * (pageH / labelH + 0.05f).toInt().coerceAtLeast(1)
            fun pages() = (labels.size + perPage() - 1) / perPage()

            override fun onLayout(old: PrintAttributes?, new: PrintAttributes, cancel: CancellationSignal?, cb: LayoutResultCallback, extras: Bundle?) {
                if (cancel?.isCanceled == true) { cb.onLayoutCancelled(); return }
                val media = new.mediaSize ?: size
                pageW = media.widthMils * 72 / 1000; pageH = media.heightMils * 72 / 1000
                cb.onLayoutFinished(PrintDocumentInfo.Builder("label-emypos.pdf")
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(pages()).build(), true)
            }

            override fun onWrite(ranges: Array<out PageRange>, dest: ParcelFileDescriptor, cancel: CancellationSignal?, cb: WriteResultCallback) {
                val doc = PdfDocument()
                try {
                    for (n in 0 until pages()) {
                        val page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, n + 1).create())
                        labels.drop(n * perPage()).take(perPage()).forEachIndexed { i, item ->
                            val c = page.canvas
                            c.save()
                            c.translate((i % cols()) * labelW, (i / cols()) * labelH)
                            c.scale(labelW / (cfg.widthMm * 8), labelH / (cfg.heightMm * 8))
                            draw(c, item, cfg)
                            c.restore()
                        }
                        doc.finishPage(page)
                    }
                    FileOutputStream(dest.fileDescriptor).use { doc.writeTo(it) }
                    cb.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } catch (e: Exception) { cb.onWriteFailed(e.message) } finally { doc.close() }
            }
        }
        manager.print("Label Emy Pos", adapter, PrintAttributes.Builder().setMediaSize(size).build())
    }
}
