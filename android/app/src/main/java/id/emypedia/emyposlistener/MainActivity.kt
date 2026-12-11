package id.emypedia.emyposlistener

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.text.InputType

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("listener", MODE_PRIVATE) }
    private lateinit var server: EditText
    private lateinit var token: EditText
    private lateinit var merchantPackage: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 36, 28, 24)
            setBackgroundColor(0xFFF7F8F5.toInt())
        }
        root.addView(TextView(this).apply {
            text = "emypos / DEVICE LINK"
            textSize = 12f
            setTextColor(0xFF315BDB.toInt())
        })
        root.addView(TextView(this).apply {
            text = "GoPay Merchant Listener"
            textSize = 25f
            setTextColor(0xFF20231F.toInt())
            setPadding(0, 12, 0, 8)
        })
        root.addView(TextView(this).apply {
            text = "Hubungkan HP kasir ke server EmyPOS. Listener hanya meneruskan notifikasi dari package merchant yang kamu tentukan."
            textSize = 14f
            setTextColor(0xFF656B62.toInt())
        })
        server = field("URL server (wajib HTTPS)", prefs.getString("server", "") ?: "")
        token = field("Device token", prefs.getString("token", "") ?: "").apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        merchantPackage = field("Package name GoPay Merchant", prefs.getString("package", "") ?: "")
        root.addView(server); root.addView(token); root.addView(merchantPackage)
        root.addView(Button(this).apply {
            text = "Simpan konfigurasi"
            setOnClickListener {
                val url = server.text.toString().trim().trimEnd('/')
                val secret = token.text.toString().trim()
                val pkg = merchantPackage.text.toString().trim()
                if (!url.startsWith("https://") || secret.length < 24 || pkg.isBlank()) {
                    Toast.makeText(this@MainActivity, "Isi URL HTTPS, token minimal 24 karakter, dan package name.", Toast.LENGTH_LONG).show()
                } else {
                    prefs.edit().putString("server", url).putString("token", secret).putString("package", pkg).apply()
                    Toast.makeText(this@MainActivity, "Konfigurasi tersimpan.", Toast.LENGTH_SHORT).show()
                }
            }
        }.apply { layoutParams = marginParams() })
        root.addView(Button(this).apply {
            text = "Aktifkan Notification Access"
            setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }.apply { layoutParams = marginParams() })
        root.addView(TextView(this).apply {
            text = "Catatan: masukkan package name resmi dari App info GoPay Merchant pada HP ini. Jangan menebak package name. Android akan menampilkan izin akses notifikasi yang harus kamu aktifkan sendiri."
            textSize = 12f
            setTextColor(0xFF777D73.toInt())
            setPadding(0, 18, 0, 0)
        })
        setContentView(root)
    }

    private fun field(label: String, value: String): EditText {
        val input = EditText(this).apply {
            hint = label
            setText(value)
            textSize = 14f
            setSingleLine(true)
            setPadding(14, 8, 14, 8)
            setBackgroundColor(0xFFFFFFFF.toInt())
        }
        input.layoutParams = marginParams()
        return input
    }

    private fun marginParams() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = 14
    }
}
