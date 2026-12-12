package id.emypedia.emypos

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.view.WindowInsets
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.webkit.WebViewAssetLoader
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** Satu-satunya layar: WebView yang memuat UI Emy Pos (React) dari aset lokal. Tidak butuh server. */
class MainActivity : Activity(), Host {
    private lateinit var webView: WebView
    private lateinit var api: Api
    private val executor = Executors.newFixedThreadPool(4)
    private var imageCb: ((Uri?) -> Unit)? = null
    private var cameraCb: ((Uri?) -> Unit)? = null
    private var cameraUri: Uri? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        api = Api(applicationContext, this)

        File(filesDir, "media/products").mkdirs(); File(filesDir, "media/qris").mkdirs()
        val loader = WebViewAssetLoader.Builder()
            .setDomain("appassets.androidplatform.net")
            .addPathHandler("/files/", WebViewAssetLoader.InternalStoragePathHandler(this, File(filesDir, "media")))
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        webView = WebView(this).apply {
            setBackgroundColor(0xFFF5F5F2.toInt())
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                textZoom = 100
                mediaPlaybackRequiresUserGesture = true
                cacheMode = WebSettings.LOAD_DEFAULT
            }
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? = loader.shouldInterceptRequest(request.url)
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val u = request.url
                    if (u.host == "appassets.androidplatform.net") return false
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, u)) }
                    return true
                }
            }
            addJavascriptInterface(Bridge(), "EmyNative")
        }

        val root = FrameLayout(this).apply { setBackgroundColor(0xFFF5F5F2.toInt()); addView(webView, FrameLayout.LayoutParams(-1, -1)) }
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(b.left, b.top, b.right, b.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        setContentView(root)
        window.statusBarColor = Color.parseColor("#F5F5F2")
        window.navigationBarColor = Color.parseColor("#F5F5F2")

        api.extra.startConnections()
        webView.loadUrl("https://appassets.androidplatform.net/assets/www/index.html")
        // Izin notifikasi (Android 13+) agar tanda "Bot Telegram aktif" terlihat; bot tetap jalan walau ditolak.
        if (!api.extra.displayMode() && Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 4102)
        BotService.ensure(applicationContext)
        // Unduh modul scanner lebih awal supaya scan pertama tidak menunggu.
        runCatching { ModuleInstall.getClient(this).deferredInstall(GmsBarcodeScanning.getClient(this)) }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { moveTaskToBack(true) }

    override fun onDestroy() { executor.shutdown(); webView.destroy(); super.onDestroy() }

    // ---------------- JS bridge ----------------
    inner class Bridge {
        @JavascriptInterface
        fun request(id: String, method: String, path: String, body: String, token: String) {
            executor.execute {
                try { api.handle(method, path, body, token) { status, json -> resolve(id, status, json) } }
                catch (e: Throwable) { resolve(id, 500, JSONObject().put("error", e.message ?: "Kesalahan tak dikenal").toString()) }
            }
        }
    }

    private fun resolve(id: String, status: Int, json: String) {
        val js = "window.__emyResolve(${JSONObject.quote(id)},$status,${JSONObject.quote(json)})"
        runOnUiThread { if (!isDestroyed) webView.evaluateJavascript(js, null) }
    }

    // ---------------- Host (fitur native) ----------------
    override fun pickImage(cb: (Uri?) -> Unit) {
        runOnUiThread {
            imageCb = cb
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "image/*" }
            try { startActivityForResult(i, REQ_IMAGE) } catch (e: Exception) { imageCb = null; cb(null) }
        }
    }

    override fun takePhoto(cb: (Uri?) -> Unit) {
        runOnUiThread {
            try {
                val dir = File(cacheDir, "camera").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() } // bersihkan foto sementara sebelumnya
                val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", File(dir, "shot-${System.currentTimeMillis()}.jpg"))
                cameraUri = uri; cameraCb = cb
                val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                    putExtra(MediaStore.EXTRA_OUTPUT, uri)
                    clipData = ClipData.newRawUri("", uri)
                    addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivityForResult(i, REQ_CAMERA)
            } catch (e: Exception) {
                cameraCb = null; cameraUri = null
                Toast.makeText(this, "Kamera tidak tersedia di HP ini.", Toast.LENGTH_LONG).show()
                cb(null)
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_BACKUP) {
            val cb = backupCb; backupCb = null
            cb?.invoke(if (resultCode == RESULT_OK) data?.data else null)
        }
        if (requestCode == REQ_CAMERA) {
            val cb = cameraCb; cameraCb = null
            val u = cameraUri; cameraUri = null
            cb?.invoke(if (resultCode == RESULT_OK) u else null)
        }
        if (requestCode == REQ_IMAGE) {
            val cb = imageCb; imageCb = null
            cb?.invoke(if (resultCode == RESULT_OK) data?.data else null)
        }
    }

    override fun scanBarcode(qrOnly: Boolean, cb: (String?, String?) -> Unit) {
        runOnUiThread {
            val opts = GmsBarcodeScannerOptions.Builder().apply {
                if (qrOnly) setBarcodeFormats(Barcode.FORMAT_QR_CODE) else setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
                enableAutoZoom()
            }.build()
            GmsBarcodeScanning.getClient(this, opts).startScan()
                .addOnSuccessListener { b -> val v = b.rawValue; if (v.isNullOrBlank()) cb(null, "Kode tidak terbaca.") else cb(v, null) }
                .addOnCanceledListener { cb(null, null) }
                .addOnFailureListener { e -> cb(null, "Scanner kamera tidak tersedia (${e.message ?: "butuh Google Play Services"}). Ketik kode secara manual.") }
        }
    }

    private var btCb: ((String?) -> Unit)? = null
    private var immersive = false

    private fun btPermissions(purpose: String): Array<String> =
        if (Build.VERSION.SDK_INT >= 31) when (purpose) {
            "scan" -> arrayOf("android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_SCAN")
            "display" -> arrayOf("android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_ADVERTISE")
            else -> arrayOf("android.permission.BLUETOOTH_CONNECT")
        } else if (purpose == "scan") arrayOf("android.permission.ACCESS_FINE_LOCATION") else emptyArray()

    private fun granted(p: Array<String>) = p.all { checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED }

    private val denied = "Izin Bluetooth ditolak. Buka Pengaturan HP → Aplikasi → Emy Pos → Izin, izinkan Perangkat di sekitar (atau Lokasi di Android lama)."

    override fun bluetooth(purpose: String, cb: (String?) -> Unit) {
        runOnUiThread {
            val p = btPermissions(purpose)
            when {
                granted(p) -> executor.execute { cb(null) }
                btCb != null -> executor.execute { cb("Selesaikan dulu dialog izin yang terbuka.") }
                else -> {
                    btCb = { _ -> val ok = granted(p); executor.execute { cb(if (ok) null else denied) } }
                    requestPermissions(p, REQ_BT)
                }
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_BT) { val cb = btCb; btCb = null; cb?.invoke(null) }
    }

    override fun applyDisplayMode(on: Boolean) {
        runOnUiThread {
            immersive = on
            val flag = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            if (on) window.addFlags(flag) else window.clearFlags(flag)
            val bars = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            bars.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            val types = androidx.core.view.WindowInsetsCompat.Type.systemBars()
            if (on) bars.hide(types) else bars.show(types)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && immersive) applyDisplayMode(true)
    }

    override fun makeDiscoverable() {
        runOnUiThread {
            runCatching {
                startActivity(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                    .putExtra(android.bluetooth.BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 180))
            }
        }
    }

    override fun printPdf(items: List<LabelItem>, cfg: LabelConfig) {
        runOnUiThread {
            runCatching { LabelRender.print(this, items, cfg) }
                .onFailure { Toast.makeText(this, "Layanan cetak Android tidak tersedia.", Toast.LENGTH_LONG).show() }
        }
    }

    private var backupCb: ((Uri?) -> Unit)? = null

    override fun pickBackup(cb: (Uri?) -> Unit) {
        runOnUiThread {
            backupCb = cb
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }
            try { startActivityForResult(i, REQ_BACKUP) } catch (e: Exception) { backupCb = null; cb(null) }
        }
    }

    override fun openNotificationAccess() {
        runOnUiThread {
            val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ComponentName(this, GoPayNotificationService::class.java).flattenToString())
            try { if (Build.VERSION.SDK_INT >= 30) startActivity(detail) else startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            catch (e: Exception) { runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }.onFailure { Toast.makeText(this, "Buka Pengaturan → Akses notifikasi secara manual.", Toast.LENGTH_LONG).show() } }
        }
    }

    override fun openBatterySettings() {
        runOnUiThread { runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } }
    }

    override fun isNotificationAccessEnabled(): Boolean {
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return flat.split(":").any { ComponentName.unflattenFromString(it)?.packageName == packageName }
    }

    private companion object { const val REQ_IMAGE = 4101; const val REQ_CAMERA = 4103; const val REQ_BT = 4104; const val REQ_BACKUP = 4105 }
}
