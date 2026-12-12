package id.emypedia.emypos

import android.annotation.SuppressLint
import android.content.Context
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Printer label lewat Bluetooth SPP. Antrean satu thread = satu job pada satu waktu. */
object LabelPrinter {
    private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private val queue = Executors.newSingleThreadExecutor()
    private val timer = Executors.newSingleThreadScheduledExecutor()
    @Volatile var status = "Terputus"

    fun config(db: Db): LabelConfig {
        fun n(key: String, def: Int, range: IntRange) = (db.getSetting(key)?.toIntOrNull() ?: def).coerceIn(range)
        return LabelConfig(
            n("label_w", 40, 20..110), n("label_h", 30, 20..100), n("label_gap", 2, 0..10),
            n("label_density", 8, 0..15), n("label_dir", 1, 0..1), db.getSetting("label_lang") ?: "tspl",
            if (db.getSetting("label_store") == "0") "" else db.getSetting("store_name") ?: "Emy Pos"
        )
    }

    /** cb(null) = data terkirim ke printer. */
    @SuppressLint("MissingPermission")
    fun print(ctx: Context, data: ByteArray, cb: (String?) -> Unit) {
        val db = Db.get(ctx)
        queue.execute {
            val mac = db.getSetting("label_mac")
            if (mac == null) { cb("Printer label belum dipilih di Pengaturan."); return@execute }
            var error: String? = null
            var written = false
            // Coba ulang 1x, hanya bila belum ada byte terkirim (mencegah label ganda).
            for (attempt in 1..2) {
                try {
                    val adapter = Bt.adapter(ctx)?.takeIf { it.isEnabled } ?: throw ApiError(400, "Bluetooth mati.")
                    val socket = adapter.getRemoteDevice(mac).createRfcommSocketToServiceRecord(SPP)
                    socket.use { s ->
                        runCatching { adapter.cancelDiscovery() }
                        val timeout = timer.schedule(Runnable { runCatching { s.close() } }, 8, TimeUnit.SECONDS)
                        try { s.connect() } finally { timeout.cancel(false) }
                        status = "Terhubung"
                        // Batas waktu tulis, agar printer macet tidak menahan antrean selamanya.
                        val guard = timer.schedule(Runnable { runCatching { s.close() } }, 30L + data.size / 2000, TimeUnit.SECONDS)
                        try {
                            var i = 0
                            while (i < data.size) {
                                val len = minOf(512, data.size - i)
                                written = true
                                s.outputStream.write(data, i, len); i += len
                                Thread.sleep(30)
                            }
                            s.outputStream.flush()
                            Thread.sleep(600)
                        } finally { guard.cancel(false) }
                    }
                    error = null
                } catch (e: SecurityException) {
                    error = "Izin Bluetooth ditolak."
                } catch (e: ApiError) {
                    error = e.message
                } catch (e: Exception) {
                    error = "Printer tidak terhubung. Pastikan menyala dan dekat."
                }
                if (error == null || written) break
            }
            status = if (error == null) "Terputus (cetak terakhir berhasil)" else "Terputus: $error"
            runCatching { cb(error) }
        }
    }
}
