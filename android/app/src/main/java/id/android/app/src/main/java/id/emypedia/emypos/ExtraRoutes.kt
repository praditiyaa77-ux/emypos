package id.emypedia.emypos

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** Endpoint layar pelanggan, Bluetooth, dan label. Mengembalikan true bila path ditangani. */
class ExtraRoutes(private val ctx: Context, private val host: Host) {
    private val db get() = Db.get(ctx)
    private fun obj() = JSONObject()

    fun displayMode() = db.getSetting("app_mode") == "display"

    fun startConnections() {
        if (displayMode()) {
            host.applyDisplayMode(true)
            DisplayServer.start(ctx)
            host.bluetooth("display") { }
        } else if (db.getSetting("display_enabled") == "1") DisplayLink.start(ctx)
    }

    /** Boleh tanpa login (dipakai HP layar pelanggan). */
    fun public(method: String, path: String, json: JSONObject, uri: Uri, reply: (Int, String) -> Unit): Boolean {
        fun ok(o: JSONObject) = reply(200, o.toString())
        when ("$method $path") {
            "GET /api/mode" -> ok(obj().put("mode", if (displayMode()) "display" else "cashier"))
            "POST /api/mode" -> {
                val display = json.optString("mode") == "display"
                db.setSetting("app_mode", if (display) "display" else null)
                if (display) DisplayLink.stop() else DisplayServer.stop()
                host.applyDisplayMode(display)
                startConnections()
                ok(obj())
            }
            "GET /api/display/feed" -> ok(DisplayServer.feed(uri.getQueryParameter("c")?.toLongOrNull() ?: -1))
            "POST /api/display/discoverable" -> withBt("display", reply) { host.makeDiscoverable(); obj() }
            else -> return false
        }
        return true
    }

    private fun withBt(purpose: String, reply: (Int, String) -> Unit, block: () -> Any) {
        host.bluetooth(purpose) { err ->
            if (err != null) reply(400, obj().put("error", err).toString())
            else try { reply(200, block().toString()) }
            catch (e: Exception) { reply(400, obj().put("error", e.message ?: "Bluetooth gagal.").toString()) }
        }
    }

    private fun items(json: JSONObject): List<LabelItem> {
        val a = json.optJSONArray("items") ?: JSONArray()
        val list = (0 until a.length()).mapNotNull {
            val o = a.getJSONObject(it)
            val copies = o.optInt("copies")
            if (copies <= 0) null else {
                val p = db.row("SELECT * FROM products WHERE id=?", o.optLong("productId")) ?: throw ApiError(404, "Produk tidak ditemukan.")
                LabelItem(p.getString("name"), p.getLong("price"), if (p.isNull("sku")) "" else p.getString("sku"), copies)
            }
        }
        if (list.isEmpty() || list.sumOf { it.copies } > 500) throw ApiError(400, "Jumlah label harus 1 sampai 500.")
        return list
    }

    private val labelKeys = listOf("label_w", "label_h", "label_gap", "label_density", "label_dir", "label_lang", "label_store", "label_mac", "label_name")

    private fun labelConfig(): JSONObject {
        val c = LabelPrinter.config(db)
        return obj().put("label_w", c.widthMm).put("label_h", c.heightMm).put("label_gap", c.gapMm).put("label_density", c.density)
            .put("label_dir", c.direction).put("label_lang", c.lang).put("label_store", db.getSetting("label_store") ?: "1")
            .put("label_mac", db.getSetting("label_mac").orEmpty()).put("label_name", db.getSetting("label_name").orEmpty())
            .put("status", LabelPrinter.status)
    }

    private fun displayConfig(): JSONObject = obj()
        .put("mac", db.getSetting("display_mac").orEmpty()).put("name", db.getSetting("display_name").orEmpty())
        .put("status", DisplayLink.status).put("seconds", DisplayLink.seconds(db))
        .put("categories", JSONArray(db.getSetting("display_categories").orEmpty().split('\n').filter { it.isNotEmpty() }))
        .put("products", JSONArray(db.getSetting("display_products").orEmpty().split(',').mapNotNull { it.toLongOrNull() }))

    private fun JSONArray.joined(sep: String) = (0 until length()).joinToString(sep) { getString(it) }.ifEmpty { null }

    private fun send(data: ByteArray, reply: (Int, String) -> Unit) = withPrinter(reply) {
        LabelPrinter.print(ctx, data) { err -> reply(if (err == null) 200 else 400, obj().put("error", err ?: "").toString()) }
    }

    private fun withPrinter(reply: (Int, String) -> Unit, block: () -> Unit) {
        host.bluetooth("connect") { err -> if (err != null) reply(400, obj().put("error", err).toString()) else block() }
    }

    fun handle(method: String, path: String, json: JSONObject, reply: (Int, String) -> Unit): Boolean {
        fun ok(o: Any) = reply(200, o.toString())
        val receipt = Regex("^/api/display/receipt/(\\d+)$").find(path)
        when {
            method == "POST" && receipt != null -> {
                if (DisplayLink.status != "Terhubung") throw ApiError(400, "Layar pelanggan belum terhubung.")
                DisplayLink.receipt(ctx, receipt.groupValues[1].toLong(), copy = true); ok(obj())
            }
            method == "GET" && path == "/api/bt/devices" -> withBt("connect", reply) { Bt.devices(ctx) }
            method == "POST" && path == "/api/bt/scan" -> withBt("scan", reply) { Bt.scan(ctx); obj() }
            method == "GET" && path == "/api/display/config" -> ok(displayConfig())
            method == "POST" && path == "/api/display/config" -> {
                if (json.has("seconds")) db.setSetting("display_seconds", json.optInt("seconds", 12).toString())
                json.optJSONArray("categories")?.let { db.setSetting("display_categories", it.joined("\n")) }
                json.optJSONArray("products")?.let { db.setSetting("display_products", it.joined(",")) }
                DisplayLink.refreshCatalog()
                if (json.has("mac")) withBt("connect", reply) {
                    Bt.pair(ctx, json.getString("mac"))
                    db.setSetting("display_mac", json.getString("mac")); db.setSetting("display_name", json.optString("name"))
                    db.setSetting("display_enabled", "1")
                    DisplayLink.stop(); DisplayLink.start(ctx); displayConfig()
                } else ok(displayConfig())
            }
            method == "POST" && path == "/api/display/connect" -> withBt("connect", reply) {
                db.setSetting("display_enabled", "1"); DisplayLink.start(ctx); obj()
            }
            method == "POST" && path == "/api/display/disconnect" -> { db.setSetting("display_enabled", null); DisplayLink.stop(); ok(obj()) }
            method == "POST" && path == "/api/display/test" -> {
                if (DisplayLink.status != "Terhubung") throw ApiError(400, "Layar pelanggan belum terhubung.")
                val item = obj().put("id", 1).put("name", "Contoh produk dengan nama yang panjang sekali").put("qty", 2).put("price", 12500)
                DisplayLink.push(obj().put("view", "cart").put("items", JSONArray().put(item)).put("subtotal", 25000).put("discount", 0).put("total", 25000).put("changed", 1))
                ok(obj())
            }
            method == "POST" && path == "/api/display/state" -> {
                if (json.optString("view") in listOf("cart", "pay", "idle")) DisplayLink.push(json)
                ok(obj())
            }
            method == "GET" && path == "/api/label/config" -> ok(labelConfig())
            method == "POST" && path == "/api/label/config" -> {
                labelKeys.filter { json.has(it) }.forEach { db.setSetting(it, json.optString(it).ifEmpty { null }) }
                if (json.has("label_mac")) withBt("connect", reply) { Bt.pair(ctx, json.getString("label_mac")); labelConfig() }
                else ok(labelConfig())
            }
            method == "POST" && path == "/api/label/preview" ->
                ok(obj().put("image", LabelRender.previewDataUri(items(json).first(), LabelPrinter.config(db))))
            method == "POST" && path == "/api/label/print" -> send(LabelBuilder.build(items(json), LabelPrinter.config(db)), reply)
            method == "POST" && path == "/api/label/test" ->
                send(LabelBuilder.build(listOf(LabelItem("Tes Label Emy Pos", 1000, "200000000001", 1)), LabelPrinter.config(db)), reply)
            method == "POST" && path == "/api/label/pdf" -> {
                val list = items(json)
                val cfg = LabelPrinter.config(db)
                list.forEach { LabelBuilder.layout(it, cfg) } // validasi sebelum dialog cetak dibuka
                host.printPdf(list, cfg); ok(obj())
            }
            else -> return false
        }
        return true
    }
}
