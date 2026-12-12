package id.emypedia.emypos

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Database lokal Emy Pos (SQLite). Skema sama dengan versi server/web. */
class Db private constructor(ctx: Context) : SQLiteOpenHelper(ctx.applicationContext, "emypos.db", null, 3) {

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE products (
            id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, sku TEXT UNIQUE,
            category TEXT NOT NULL DEFAULT 'Umum', price INTEGER NOT NULL CHECK(price >= 0),
            cost INTEGER NOT NULL DEFAULT 0 CHECK(cost >= 0), stock INTEGER NOT NULL DEFAULT 0 CHECK(stock >= 0),
            image_url TEXT, created_at TEXT NOT NULL, updated_at TEXT NOT NULL)""")
        db.execSQL("""CREATE TABLE transactions (
            id INTEGER PRIMARY KEY AUTOINCREMENT, invoice TEXT NOT NULL UNIQUE, subtotal INTEGER NOT NULL,
            discount INTEGER NOT NULL DEFAULT 0, total INTEGER NOT NULL, payment_method TEXT NOT NULL,
            payment_status TEXT NOT NULL DEFAULT 'pending', note TEXT, cashier TEXT NOT NULL,
            created_at TEXT NOT NULL, paid_at TEXT,
            cash_received INTEGER, receipt_sent_at TEXT)""")
        db.execSQL("""CREATE TABLE transaction_items (
            id INTEGER PRIMARY KEY AUTOINCREMENT, transaction_id INTEGER NOT NULL REFERENCES transactions(id),
            product_id INTEGER REFERENCES products(id), product_name TEXT NOT NULL,
            qty INTEGER NOT NULL, price INTEGER NOT NULL, line_total INTEGER NOT NULL, cost INTEGER)""")
        db.execSQL("""CREATE TABLE gopay_notifications (
            id INTEGER PRIMARY KEY AUTOINCREMENT, event_id TEXT NOT NULL UNIQUE, package_name TEXT NOT NULL,
            title TEXT NOT NULL DEFAULT '', body TEXT NOT NULL DEFAULT '', amount INTEGER,
            match_status TEXT NOT NULL DEFAULT 'unmatched', matched_invoice TEXT, received_at TEXT NOT NULL)""")
        db.execSQL("""CREATE TABLE stock_movements (
            id INTEGER PRIMARY KEY AUTOINCREMENT, product_id INTEGER NOT NULL REFERENCES products(id),
            change_qty INTEGER NOT NULL, reason TEXT NOT NULL, transaction_id INTEGER REFERENCES transactions(id),
            created_at TEXT NOT NULL)""")
        db.execSQL("CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT)")
        db.execSQL("CREATE INDEX idx_tx_created ON transactions(created_at)")
        db.execSQL("CREATE INDEX idx_tx_status ON transactions(payment_status)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v2: simpan modal per item saat transaksi, supaya laba akurat walau modal produk berubah.
        if (oldVersion < 2) db.execSQL("ALTER TABLE transaction_items ADD COLUMN cost INTEGER")
        // v3: data struk digital.
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE transactions ADD COLUMN cash_received INTEGER")
            db.execSQL("ALTER TABLE transactions ADD COLUMN receipt_sent_at TEXT")
        }
    }

    // ---- settings ----
    fun getSetting(key: String): String? =
        readableDatabase.rawQuery("SELECT value FROM settings WHERE key=?", arrayOf(key)).use { if (it.moveToFirst()) it.getString(0) else null }

    fun setSetting(key: String, value: String?) {
        if (value == null) writableDatabase.delete("settings", "key=?", arrayOf(key))
        else writableDatabase.execSQL("INSERT INTO settings(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value", arrayOf(key, value))
    }

    /**
     * Barcode otomatis bila SKU dikosongkan: EAN-13 internal (awalan 2 = pemakaian toko sendiri),
     * berurutan, dengan digit cek yang benar sehingga bisa dicetak dan dipindai scanner biasa.
     */
    @Synchronized
    fun nextBarcode(): String {
        while (true) {
            val seq = (getSetting("auto_sku_seq")?.toLongOrNull() ?: 0L) + 1
            setSetting("auto_sku_seq", seq.toString())
            val body = "2000" + seq.toString().padStart(8, '0')
            var sum = 0
            body.forEachIndexed { i, c -> val d = c - '0'; sum += if (i % 2 == 0) d else d * 3 }
            val code = body + ((10 - sum % 10) % 10)
            if (scalarLong("SELECT COUNT(*) FROM products WHERE sku=?", code) == 0L) return code
        }
    }

    // ---- query helpers ----
    fun rows(sql: String, vararg args: Any?): JSONArray {
        val out = JSONArray()
        readableDatabase.rawQuery(sql, args.map { it?.toString() ?: "" }.toTypedArray()).use { c -> while (c.moveToNext()) out.put(c.toJson()) }
        return out
    }

    fun row(sql: String, vararg args: Any?): JSONObject? = rows(sql, *args).let { if (it.length() > 0) it.getJSONObject(0) else null }

    fun scalarLong(sql: String, vararg args: Any?): Long =
        readableDatabase.rawQuery(sql, args.map { it?.toString() ?: "" }.toTypedArray()).use { if (it.moveToFirst()) it.getLong(0) else 0L }

    companion object {
        @Volatile private var instance: Db? = null
        fun get(ctx: Context): Db = instance ?: synchronized(this) { instance ?: Db(ctx).also { instance = it } }

        private val isoFmt get() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        fun iso(ms: Long): String = isoFmt.format(Date(ms))
        fun nowIso(): String = iso(System.currentTimeMillis())
        fun startOfDayMs(): Long = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
        fun startOfMonthMs(): Long = Calendar.getInstance().apply { set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    }
}

fun Cursor.toJson(): JSONObject {
    val o = JSONObject()
    for (i in 0 until columnCount) {
        val n = getColumnName(i)
        when (getType(i)) {
            Cursor.FIELD_TYPE_NULL -> o.put(n, JSONObject.NULL)
            Cursor.FIELD_TYPE_INTEGER -> o.put(n, getLong(i))
            Cursor.FIELD_TYPE_FLOAT -> o.put(n, getDouble(i))
            else -> o.put(n, getString(i))
        }
    }
    return o
}
