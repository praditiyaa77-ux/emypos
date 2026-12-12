package id.emypedia.emypos

import android.annotation.SuppressLint
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

val DISPLAY_UUID: UUID = UUID.fromString("8ce255c0-200a-11e0-ac64-0800200c9a66")

/** Sisi KASIR: klien RFCOMM. Hanya state terbaru yang dikirim; pemanggil tidak pernah menunggu. */
@SuppressLint("MissingPermission")
object DisplayLink {
    @Volatile var status = "Terputus"
    @Volatile private var worker: Thread? = null
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var state = JSONObject().put("view", "idle")
    @Volatile private var stateAt = 0L
    @Volatile private var version = 0L
    @Volatile private var catalogVersion = 0L
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private val builder = Executors.newSingleThreadExecutor()

    fun seconds(db: Db) = (db.getSetting("display_seconds")?.toIntOrNull() ?: 12).coerceIn(3, 600)

    @Synchronized
    fun push(s: JSONObject) { state = s; stateAt = System.currentTimeMillis(); version++ }
    fun idle() = push(JSONObject().put("view", "idle"))
    fun refreshCatalog() { catalogVersion++ }

    fun cancelled(txId: Long) { if (state.optString("view") == "pay" && state.optLong("txId") == txId) idle() }

    /** auto = lunas dari latar: jangan timpa keranjang baru atau QR transaksi lain. */
    fun receipt(ctx: Context, txId: Long, copy: Boolean = false, auto: Boolean = false) {
        val app = ctx.applicationContext
        builder.execute {
            runCatching {
                val view = state.optString("view")
                if (auto && (view == "cart" || (view == "pay" && state.optLong("txId") != txId))) return@runCatching
                val db = Db.get(app)
                val d = ReceiptSender.data(db, txId, copy)
                val items = JSONArray()
                d.items.forEach { items.put(JSONObject().put("name", it.name).put("qty", it.qty).put("price", it.price).put("total", it.lineTotal)) }
                val time = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("Asia/Jakarta") }.format(Date(d.paidAtMs))
                push(JSONObject().put("view", "receipt").put("seconds", seconds(db)).put("store", d.storeName).put("address", d.address)
                    .put("invoice", d.invoice).put("time", "$time WIB").put("cashier", d.cashier).put("items", items)
                    .put("subtotal", d.subtotal).put("discount", d.discount).put("total", d.total).put("method", d.method)
                    .put("received", d.cashReceived ?: d.total).put("copy", d.copy).put("footer", d.footer))
            }
        }
    }

    @Synchronized
    fun start(ctx: Context) {
        if (worker != null) return
        val app = ctx.applicationContext
        worker = Thread { run(app) }.also { it.start() }
    }

    @Synchronized
    fun stop() { worker = null; runCatching { socket?.close() }; status = "Terputus" }

    private fun current() = worker === Thread.currentThread()

    private fun snapshot(): JSONObject {
        val s = JSONObject(state.toString())
        if (s.has("expiresAt")) s.put("left", s.getLong("expiresAt") - System.currentTimeMillis())
        if (s.optString("view") == "receipt" && System.currentTimeMillis() - stateAt > s.optLong("seconds") * 1000) return JSONObject().put("view", "idle")
        return s
    }

    private fun run(ctx: Context) {
        val db = Db.get(ctx)
        while (current()) {
            try {
                val mac = db.getSetting("display_mac") ?: throw ApiError(400, "Belum dipilih")
                status = "Menghubungkan"
                val adapter = Bt.ready(ctx)
                val s = adapter.getRemoteDevice(mac).createRfcommSocketToServiceRecord(DISPLAY_UUID)
                socket = s
                s.use {
                    runCatching { adapter.cancelDiscovery() }
                    val timeout = timer.schedule(Runnable { runCatching { s.close() } }, 8, TimeUnit.SECONDS)
                    try { s.connect() } finally { timeout.cancel(false) }
                    status = "Terhubung"
                    val out = s.outputStream
                    fun send(o: JSONObject) { out.write((o.toString() + "\n").toByteArray(Charsets.UTF_8)); out.flush() }
                    var sentState = -1L
                    var sentCatalog = -1L
                    var last = 0L
                    while (current()) {
                        val cv = catalogVersion
                        val v = version
                        if (cv != sentCatalog) { send(catalog(ctx, db)); sentCatalog = cv; last = System.currentTimeMillis() }
                        if (v != sentState) { send(JSONObject().put("t", "state").put("s", snapshot())); sentState = v; last = System.currentTimeMillis() }
                        else if (System.currentTimeMillis() - last > 3000) { send(JSONObject().put("t", "ping")); last = System.currentTimeMillis() }
                        Thread.sleep(100)
                    }
                }
            } catch (e: Exception) {
                if (current()) status = if (e is SecurityException) "Terputus: izin Bluetooth ditolak" else "Terputus"
            }
            if (current()) runCatching { Thread.sleep(2500) }
        }
    }

    private fun catalog(ctx: Context, db: Db): JSONObject {
        val cats = db.getSetting("display_categories").orEmpty().split('\n').filter { it.isNotEmpty() }.toSet()
        val ids = db.getSetting("display_products").orEmpty().split(',').mapNotNull { it.toLongOrNull() }.toSet()
        val rows = db.rows("SELECT * FROM products ORDER BY category COLLATE NOCASE, name COLLATE NOCASE")
        val items = JSONArray()
        for (i in 0 until rows.length()) {
            val p = rows.getJSONObject(i)
            val shown = (cats.isEmpty() && ids.isEmpty()) || p.getString("category") in cats || p.getLong("id") in ids
            if (!shown || items.length() >= 150) continue
            val img = if (p.isNull("image_url")) "" else thumbnail(ctx, p.getString("image_url"))
            items.put(JSONObject().put("name", p.getString("name")).put("category", p.getString("category")).put("price", p.getLong("price")).put("img", img))
        }
        return JSONObject().put("t", "catalog").put("store", db.getSetting("store_name") ?: db.getSetting("qris_merchant") ?: "Emy Pos")
            .put("address", db.getSetting("store_address").orEmpty()).put("phone", db.getSetting("store_phone").orEmpty()).put("items", items)
    }

    /** Foto lokal dikirim sebagai thumbnail; URL internet diteruskan apa adanya. */
    private fun thumbnail(ctx: Context, url: String): String = runCatching {
        val prefix = "https://appassets.androidplatform.net/files/"
        if (!url.startsWith(prefix)) return@runCatching url
        val file = File(File(ctx.filesDir, "media"), url.removePrefix(prefix).substringBefore('?'))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val opts = BitmapFactory.Options().apply { inSampleSize = (maxOf(bounds.outWidth, bounds.outHeight) / 140).coerceAtLeast(1) }
        val bmp = BitmapFactory.decodeFile(file.path, opts) ?: return@runCatching ""
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 70, out)
        "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }.getOrDefault("")
}

/** Sisi LAYAR PELANGGAN: server RFCOMM; UI mengambil data lewat /api/display/feed. */
@SuppressLint("MissingPermission")
object DisplayServer {
    @Volatile private var worker: Thread? = null
    @Volatile private var server: BluetoothServerSocket? = null
    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var connected = false
    @Volatile private var catalog: JSONObject? = null
    @Volatile private var catalogSeq = 0L
    @Volatile private var state = JSONObject().put("view", "idle")
    @Volatile private var stateAt = 0L
    @Volatile private var seq = 0L
    @Volatile private var error = ""

    @Synchronized
    fun start(ctx: Context) {
        if (worker != null) return
        val app = ctx.applicationContext
        worker = Thread { run(app) }.also { it.start() }
    }

    @Synchronized
    fun stop() { worker = null; runCatching { server?.close() }; runCatching { socket?.close() }; connected = false }

    fun feed(have: Long): JSONObject {
        var s = JSONObject(state.toString())
        val age = System.currentTimeMillis() - stateAt
        if (s.has("left")) s.put("left", s.getLong("left") - age)
        if (s.optString("view") == "receipt" && age > s.optLong("seconds") * 1000) s = JSONObject().put("view", "idle")
        val o = JSONObject().put("connected", connected).put("error", error).put("state", s).put("seq", seq).put("catalogSeq", catalogSeq)
        if (have != catalogSeq) o.put("catalog", catalog ?: JSONObject.NULL)
        return o
    }

    private fun run(ctx: Context) {
        val me = Thread.currentThread()
        while (worker === me) {
            try {
                val listening = Bt.ready(ctx).listenUsingRfcommWithServiceRecord("EmyPosDisplay", DISPLAY_UUID)
                server = listening
                error = ""
                val s = try { listening.accept() } finally { listening.close() }
                socket = s
                connected = true
                val seen = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
                Thread {
                    while (socket === s && connected && System.currentTimeMillis() - seen.get() < 12000) runCatching { Thread.sleep(1000) }
                    if (socket === s) runCatching { s.close() }
                }.start()
                s.use {
                    s.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                        seen.set(System.currentTimeMillis())
                        val m = runCatching { JSONObject(line) }.getOrNull()
                        when (m?.optString("t")) {
                            "catalog" -> { catalog = m; catalogSeq++ }
                            "state" -> m?.optJSONObject("s")?.let { state = it; stateAt = System.currentTimeMillis(); seq++ }
                        }
                    }
                }
            } catch (e: SecurityException) {
                error = "Izin Bluetooth ditolak."
            } catch (e: ApiError) {
                error = e.message.orEmpty()
            } catch (e: Exception) { /* terputus: dengarkan lagi */ }
            connected = false
            if (worker === me) runCatching { Thread.sleep(1500) }
        }
    }
}
