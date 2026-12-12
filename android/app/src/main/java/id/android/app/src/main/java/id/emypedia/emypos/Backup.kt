package id.emypedia.emypos

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Cadangan = zip berisi emypos.db + foto (media/). Pulihkan = salin isi tabel ke database aktif. */
object Backup {
    private const val MAX_UPLOAD = 49L * 1024 * 1024 // batas sendDocument bot: 50 MB
    private val tables = listOf("settings", "products", "transactions", "transaction_items", "stock_movements", "gopay_notifications")

    private fun workDir(ctx: Context, name: String) = File(ctx.cacheDir, name).apply { deleteRecursively(); mkdirs() }

    /** Salinan database yang konsisten: WAL dikosongkan lalu disalin selagi penulisan dikunci. */
    private fun copyDb(ctx: Context, dest: File) {
        val w = Db.get(ctx).writableDatabase
        val main = ctx.getDatabasePath("emypos.db")
        val wal = File(main.path + "-wal")
        repeat(10) {
            w.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { c -> c.moveToFirst() }
            w.beginTransaction()
            try {
                if (wal.length() == 0L) { main.copyTo(dest, true); return }
            } finally { w.endTransaction() }
            Thread.sleep(200)
        }
        throw ApiError(503, "Database sedang sibuk. Coba lagi.")
    }

    private fun zip(out: File, db: File, media: File?) {
        ZipOutputStream(out.outputStream()).use { z ->
            fun add(name: String, f: File) { z.putNextEntry(ZipEntry(name)); f.inputStream().use { it.copyTo(z) }; z.closeEntry() }
            add("emypos.db", db)
            media?.walkTopDown()?.filter { it.isFile }?.forEach { add("media/" + it.relativeTo(media).invariantSeparatorsPath, it) }
        }
    }

    /** Blocking. Kirim ke semua Chat ID admin; mengembalikan keterangan hasil. */
    @Synchronized
    fun send(ctx: Context): String {
        val db = Db.get(ctx)
        val token = db.getSetting("telegram_token").orEmpty()
        val chats = Telegram.chatIds(db)
        if (token.isBlank() || chats.isEmpty()) throw ApiError(400, "Telegram belum diatur.")
        val dir = workDir(ctx, "backup")
        try {
            val snapshot = File(dir, "emypos.db").also { copyDb(ctx, it) }
            val name = "emypos-backup-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".zip"
            val file = File(dir, name)
            zip(file, snapshot, File(ctx.filesDir, "media"))
            var note = ""
            if (file.length() > MAX_UPLOAD) {
                zip(file, snapshot, null)
                note = " Foto tidak ikut karena ukurannya melebihi batas Telegram."
            }
            if (file.length() > MAX_UPLOAD) throw ApiError(400, "Database melebihi batas 50 MB Telegram.")
            var sent = 0
            for (chat in chats) if (runCatching { upload(token, chat, file) }.getOrDefault(false)) sent++
            if (sent == 0) throw ApiError(400, "Backup gagal dikirim. Periksa internet, token, dan Chat ID.")
            db.setSetting("backup_last", Db.nowIso())
            return "Backup terkirim ke Telegram.$note"
        } finally { dir.deleteRecursively() }
    }

    private fun upload(token: String, chat: String, file: File): Boolean {
        val boundary = "emy${System.currentTimeMillis()}"
        val c = URL("https://api.telegram.org/bot$token/sendDocument").openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15000; c.readTimeout = 60000
            c.setChunkedStreamingMode(64 * 1024)
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            c.outputStream.use { o ->
                fun text(s: String) = o.write(s.toByteArray(Charsets.UTF_8))
                fun field(k: String, v: String) = text("--$boundary\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n")
                field("chat_id", chat)
                field("caption", "💾 Backup Emy Pos. Simpan file ini. Jangan diteruskan: berisi data toko dan token bot.")
                text("--$boundary\r\nContent-Disposition: form-data; name=\"document\"; filename=\"${file.name}\"\r\nContent-Type: application/zip\r\n\r\n")
                file.inputStream().use { it.copyTo(o) }
                text("\r\n--$boundary--\r\n")
            }
            return c.responseCode in 200..299
        } finally { c.disconnect() }
    }

    /** input = file .zip dari backup, atau file .db langsung. Menimpa SELURUH data. */
    @Synchronized
    fun restore(ctx: Context, input: File) {
        val dir = workDir(ctx, "restore")
        try {
            val dbFile = File(dir, "emypos.db")
            val mediaTmp = File(dir, "media")
            val head = ByteArray(2).also { b -> input.inputStream().use { it.read(b) } }
            if (head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) {
                ZipInputStream(input.inputStream()).use { z ->
                    while (true) {
                        val e = z.nextEntry ?: break
                        if (e.isDirectory || e.name.contains("..") || !(e.name == "emypos.db" || e.name.startsWith("media/"))) continue
                        val out = File(dir, e.name)
                        out.parentFile?.mkdirs()
                        out.outputStream().use { z.copyTo(it) }
                    }
                }
            } else input.copyTo(dbFile, true)
            if (!dbFile.exists()) throw ApiError(400, "File ini bukan backup Emy Pos.")
            copyTables(ctx, dbFile)
            if (mediaTmp.exists()) mediaTmp.copyRecursively(File(ctx.filesDir, "media"), true)
        } finally { dir.deleteRecursively() }
    }

    private fun copyTables(ctx: Context, file: File) {
        val invalid = ApiError(400, "File backup rusak atau bukan dari Emy Pos.")
        val src = try { SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE) } catch (e: Exception) { throw invalid }
        try {
            val found = HashSet<String>()
            try {
                src.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { while (it.moveToNext()) found.add(it.getString(0)) }
            } catch (e: Exception) { throw invalid }
            if (!found.containsAll(tables)) throw invalid
            val w = Db.get(ctx).writableDatabase
            if (src.version > w.version) throw ApiError(400, "Backup berasal dari aplikasi versi lebih baru. Perbarui aplikasi dulu.")
            w.beginTransaction()
            try {
                for (t in tables.asReversed()) w.delete(t, if (t == "settings") "key <> 'app_mode'" else null, null)
                for (t in tables) {
                    val columns = HashSet<String>()
                    w.rawQuery("PRAGMA table_info($t)", null).use { while (it.moveToNext()) columns.add(it.getString(1)) }
                    src.rawQuery("SELECT * FROM $t", null).use { c ->
                        while (c.moveToNext()) {
                            if (t == "settings" && c.getString(c.getColumnIndexOrThrow("key")) in listOf("app_mode", "bot_status")) continue
                            val cv = ContentValues()
                            for (i in 0 until c.columnCount) {
                                val n = c.getColumnName(i)
                                if (n !in columns) continue
                                when (c.getType(i)) {
                                    Cursor.FIELD_TYPE_NULL -> cv.putNull(n)
                                    Cursor.FIELD_TYPE_INTEGER -> cv.put(n, c.getLong(i))
                                    Cursor.FIELD_TYPE_FLOAT -> cv.put(n, c.getDouble(i))
                                    Cursor.FIELD_TYPE_BLOB -> cv.put(n, c.getBlob(i))
                                    else -> cv.put(n, c.getString(i))
                                }
                            }
                            w.insertOrThrow(t, null, cv)
                        }
                    }
                }
                w.setTransactionSuccessful()
            } finally { w.endTransaction() }
        } finally { src.close() }
    }

    fun info(ctx: Context): JSONObject = JSONObject().put("last", Db.get(ctx).getSetting("backup_last") ?: "")
}
