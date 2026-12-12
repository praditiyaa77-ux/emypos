package id.emypedia.emypos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * Pencarian gambar produk TANPA API key: membaca halaman hasil pencarian Google / Pinterest
 * (dengan cadangan Bing bila Google menolak). Format halaman bisa berubah sewaktu-waktu,
 * jadi semua parser dibuat longgar dan selalu ada fallback.
 */
object ImageSearch {
    const val ASSET_HOST = "https://appassets.androidplatform.net"
    private const val UA_DESKTOP = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    private const val UA_MOBILE = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun httpGet(url: String, ua: String = UA_DESKTOP, headers: Map<String, String> = emptyMap(), maxBytes: Int = 3_000_000): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000; c.readTimeout = 10000; c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", ua)
            c.setRequestProperty("Accept-Language", "id-ID,id;q=0.9,en;q=0.8")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (c.responseCode !in 200..299) throw RuntimeException("HTTP ${c.responseCode}")
            val out = ByteArrayOutputStream()
            c.inputStream.use { ins -> val buf = ByteArray(16384); var n: Int; while (ins.read(buf).also { n = it } > 0 && out.size() < maxBytes) out.write(buf, 0, n) }
            return out.toString("UTF-8")
        } finally { c.disconnect() }
    }

    private fun unescape(s: String): String = s
        .replace("\\u003d", "=").replace("\\u0026", "&").replace("\\u002F", "/").replace("\\/", "/")
        .replace("&amp;", "&").replace("&quot;", "\"")

    private fun item(title: String, image: String, thumb: String, source: String, via: String) =
        JSONObject().put("title", title).put("image", image).put("thumbnail", thumb).put("source", source).put("via", via)

    fun search(query: String, source: String): JSONArray {
        val q = query.trim()
        val tries: List<Pair<String, () -> List<JSONObject>>> = if (source == "pinterest")
            listOf("pinterest" to { pinterest(q) }, "google" to { google(q) }, "bing" to { bing(q) })
        else
            listOf("google" to { google(q) }, "bing" to { bing(q) }, "pinterest" to { pinterest(q) })
        var lastError: Exception? = null
        for ((name, fn) in tries) {
            try {
                val r = fn()
                if (r.isNotEmpty()) return JSONArray(r.take(12))
            } catch (e: Exception) { lastError = e }
        }
        throw RuntimeException("Tidak ada gambar ditemukan${lastError?.let { " (${it.message})" } ?: ""}. Coba kata kunci lain atau periksa koneksi internet.")
    }

    // ---------- Google ----------
    fun google(q: String): List<JSONObject> {
        val html = httpGet("https://www.google.com/search?tbm=isch&hl=id&gl=id&safe=active&q=${enc(q)}", UA_MOBILE,
            mapOf("Cookie" to "CONSENT=YES+cb; SOCS=CAI"))
        val thumbs = Regex("https://encrypted-tbn\\d\\.gstatic\\.com/images\\?q=tbn:[A-Za-z0-9_\\-]+").findAll(unescape(html)).map { it.value }.distinct().toList()
        val originals = Regex("\\[\"(https?://[^\"\\s]+?\\.(?:jpg|jpeg|png|webp))\"\\s*,\\s*(\\d{2,4})\\s*,\\s*(\\d{2,4})\\]", RegexOption.IGNORE_CASE)
            .findAll(html).map { unescape(it.groupValues[1]) }
            .filter { !it.contains("gstatic.com") && !it.contains("google.com") }.distinct().toList()
        if (thumbs.isEmpty() && originals.isEmpty()) return emptyList()
        val n = maxOf(thumbs.size, originals.size)
        return (0 until n).map { i ->
            val thumb = thumbs.getOrNull(i) ?: originals[i]
            val full = if (originals.size == thumbs.size) originals[i] else thumb
            item("Google Images", full, thumb, "google.com", "google")
        }
    }

    // ---------- Pinterest ----------
    fun pinterest(q: String): List<JSONObject> {
        val results = ArrayList<JSONObject>()
        try {
            val opts = JSONObject().put("options", JSONObject().put("query", q).put("scope", "pins").put("rs", "typed")).put("context", JSONObject()).toString()
            val src = "/search/pins/?q=${enc(q)}&rs=typed"
            val url = "https://www.pinterest.com/resource/BaseSearchResource/get/?source_url=${enc(src)}&data=${enc(opts)}&_=${System.currentTimeMillis()}"
            val body = httpGet(url, UA_DESKTOP, mapOf("Accept" to "application/json, text/javascript, */*, q=0.01", "X-Requested-With" to "XMLHttpRequest", "X-Pinterest-AppState" to "active", "X-Pinterest-PWS-Handler" to "www/search/[scope].js"), 4_000_000)
            val arr = JSONObject(body).getJSONObject("resource_response").getJSONObject("data").optJSONArray("results") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val pin = arr.optJSONObject(i) ?: continue
                val imgs = pin.optJSONObject("images") ?: continue
                val orig = imgs.optJSONObject("orig")?.optString("url").orEmpty().ifBlank { imgs.optJSONObject("736x")?.optString("url").orEmpty() }
                val thumb = imgs.optJSONObject("236x")?.optString("url").orEmpty().ifBlank { imgs.optJSONObject("474x")?.optString("url").orEmpty() }.ifBlank { orig }
                if (orig.isNotBlank()) results.add(item(pin.optString("grid_title").ifBlank { "Pinterest" }, orig, thumb, "pinterest.com", "pinterest"))
            }
        } catch (_: Exception) { /* lanjut ke cara HTML */ }
        if (results.isNotEmpty()) return results
        val html = httpGet("https://www.pinterest.com/search/pins/?q=${enc(q)}", UA_DESKTOP)
        val found = Regex("https://i\\.pinimg\\.com/(?:236x|474x|564x|736x|originals)/[a-f0-9]{2}/[a-f0-9]{2}/[a-f0-9]{2}/[a-f0-9]+\\.(?:jpg|png|webp)").findAll(unescape(html)).map { it.value }.toList()
        val byId = LinkedHashMap<String, String>()
        for (u in found) { val id = u.substringAfterLast('/').substringBefore('.'); if (!byId.containsKey(id) || u.contains("/736x/") || u.contains("/originals/")) byId[id] = u }
        return byId.values.map { item("Pinterest", it, it.replace("/originals/", "/474x/"), "pinterest.com", "pinterest") }
    }

    // ---------- Bing (cadangan) ----------
    fun bing(q: String): List<JSONObject> {
        val html = httpGet("https://www.bing.com/images/search?q=${enc(q)}&form=HDRSC2&first=1&safeSearch=Moderate", UA_DESKTOP)
        val clean = html.replace("&quot;", "\"").replace("&amp;", "&")
        val murl = Regex("\"murl\":\"(https?://[^\"]+)\"").findAll(clean).map { it.groupValues[1] }.toList()
        val turl = Regex("\"turl\":\"(https?://[^\"]+)\"").findAll(clean).map { it.groupValues[1] }.toList()
        return murl.mapIndexed { i, m -> item("Bing Images", m, turl.getOrNull(i) ?: m, "bing.com", "bing") }
    }

    // ---------- Simpan gambar ke penyimpanan HP ----------
    fun mediaDir(ctx: Context, sub: String): File = File(ctx.filesDir, "media/$sub").apply { mkdirs() }

    /** Unduh gambar, kecilkan (maks 640px), simpan sebagai JPEG lokal. Mengembalikan URL lokal untuk WebView. */
    fun saveRemote(ctx: Context, url: String, fallback: String?): String {
        val candidates = listOfNotNull(url, fallback).distinct().filter { it.startsWith("https://") || it.startsWith("http://") }
        var err: Exception? = null
        for (u in candidates) {
            try {
                return storeBytes(ctx, download(u), u)
            } catch (e: Exception) { err = e }
        }
        throw RuntimeException("Gagal mengunduh gambar${err?.let { ": ${it.message}" } ?: ""}. Pilih gambar lain.")
    }


    /** Foto dari kamera / galeri HP (content URI) → kecilkan, putar sesuai EXIF, simpan lokal. */
    fun saveFromUri(ctx: Context, uri: android.net.Uri): String {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { ins ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16384); var n: Int
            while (ins.read(buf).also { n = it } > 0) { out.write(buf, 0, n); if (out.size() > 30_000_000) throw RuntimeException("Foto terlalu besar") }
            out.toByteArray()
        } ?: throw RuntimeException("Foto tidak bisa dibuka")
        return storeBytes(ctx, bytes, "local:" + System.nanoTime())
    }

    /** Decode, kecilkan (maks 640px), putar sesuai EXIF, ratakan ke latar putih, simpan sebagai JPEG. */
    private fun storeBytes(ctx: Context, bytes: ByteArray, seed: String): String {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth <= 0) throw RuntimeException("Bukan gambar yang valid")
        var sample = 1
        while (maxOf(opts.outWidth, opts.outHeight) / (sample * 2) >= 640) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: throw RuntimeException("Gagal membaca gambar")
        val degrees = runCatching {
            when (android.media.ExifInterface(java.io.ByteArrayInputStream(bytes)).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL)) {
                android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        }.getOrDefault(0f)
        val upright = if (degrees != 0f) Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, android.graphics.Matrix().apply { postRotate(degrees) }, true) else bmp
        val r = 640f / maxOf(upright.width, upright.height)
        val scaled = if (r < 1f) Bitmap.createScaledBitmap(upright, (upright.width * r).toInt(), (upright.height * r).toInt(), true) else upright
        val flat = Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.ARGB_8888).also { b ->
            val cv = android.graphics.Canvas(b); cv.drawColor(0xFFFFFFFF.toInt()); cv.drawBitmap(scaled, 0f, 0f, null)
        }
        val name = MessageDigest.getInstance("SHA-1").digest(seed.toByteArray()).joinToString("") { "%02x".format(it) }.take(16) + ".jpg"
        File(mediaDir(ctx, "products"), name).outputStream().use { flat.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        return "$ASSET_HOST/files/products/$name"
    }

    private fun download(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000; c.readTimeout = 12000; c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", UA_DESKTOP)
            c.setRequestProperty("Accept", "image/avif,image/webp,image/*,*/*;q=0.8")
            if (url.contains("pinimg.com")) c.setRequestProperty("Referer", "https://www.pinterest.com/")
            if (c.responseCode !in 200..299) throw RuntimeException("HTTP ${c.responseCode}")
            val out = ByteArrayOutputStream()
            c.inputStream.use { ins -> val buf = ByteArray(16384); var n: Int; while (ins.read(buf).also { n = it } > 0) { out.write(buf, 0, n); if (out.size() > 8_000_000) throw RuntimeException("Gambar terlalu besar") } }
            return out.toByteArray()
        } finally { c.disconnect() }
    }

    // ---------- Info produk dari barcode (Open Food Facts, gratis tanpa key) ----------
    fun lookupBarcode(code: String): JSONObject {
        val out = JSONObject().put("found", false)
        try {
            val body = httpGet("https://world.openfoodfacts.org/api/v2/product/${enc(code)}.json?fields=product_name,brands,quantity,image_front_url,image_url", UA_MOBILE, emptyMap(), 500_000)
            val j = JSONObject(body)
            if (j.optInt("status") == 1) {
                val p = j.getJSONObject("product")
                val name = listOf(p.optString("brands").split(",").first().trim(), p.optString("product_name").trim(), p.optString("quantity").trim()).filter { it.isNotBlank() }.joinToString(" ")
                if (name.isNotBlank()) {
                    out.put("found", true).put("name", name)
                    val img = p.optString("image_front_url").ifBlank { p.optString("image_url") }
                    if (img.isNotBlank()) out.put("image", img)
                }
            }
        } catch (_: Exception) {}
        return out
    }
}
