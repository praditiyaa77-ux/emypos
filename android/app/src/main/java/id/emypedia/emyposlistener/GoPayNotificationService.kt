
package id.emypedia.emyposlistener

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

class GoPayNotificationService : NotificationListenerService() {

    private val executor = Executors.newSingleThreadExecutor()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val prefs = getSharedPreferences("listener", MODE_PRIVATE)
        val allowedPackage = prefs.getString("package", "") ?: ""
        val baseUrl = prefs.getString("server", "") ?: ""
        val token = prefs.getString("token", "") ?: ""

        if (allowedPackage.isBlank() || sbn.packageName != allowedPackage) return
        if (!baseUrl.startsWith("https://") || token.length < 24) return

        val extras = sbn.notification.extras

        val title = extras.getCharSequence("android.title")
            ?.toString().orEmpty().take(300)

        val text = buildString {
            append(extras.getCharSequence("android.text")?.toString().orEmpty())

            val lines = extras.getCharSequenceArray("android.textLines")
            lines?.forEach {
                append(" ").append(it.toString())
            }

            append(" ").append(
                extras.getCharSequence("android.bigText")?.toString().orEmpty()
            )
        }.trim().take(2000)

        val combined = "$title $text"

        if (!Regex(
                "berhasil|diterima|sukses|successful|received|paid",
                RegexOption.IGNORE_CASE
            ).containsMatchIn(combined)
        ) return

        val amountMatch = Regex(
            "(?i)rp\\s*([0-9][0-9.]{0,18})"
        ).find(combined) ?: return

        val amount = amountMatch.groupValues[1]
            .replace(".", "")
            .toLongOrNull() ?: return

        if (amount <= 0 || amount > Int.MAX_VALUE) return

        val packageName = sbn.packageName
        val postedAt = sbn.postTime

        val identity = "$packageName:${sbn.key}:$postedAt:$title:$text"

        val eventId = MessageDigest.getInstance("SHA-256")
            .digest(identity.toByteArray())
            .joinToString("") { "%02x".format(it) }

        executor.execute {
            postEvent(
                baseUrl,
                token,
                packageName,
                title,
                text,
                amount.toInt(),
                eventId,
                postedAt
            )
        }
    }

    private fun postEvent(
        baseUrl: String,
        token: String,
        pkg: String,
        title: String,
        text: String,
        amount: Int,
        eventId: String,
        postedAt: Long
    ) {
        var connection: HttpURLConnection? = null

        try {
            connection = (
                URL("$baseUrl/api/device/gopay-notification")
                    .openConnection() as HttpURLConnection
            ).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 10000
                doOutput = true

                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty(
                    "Content-Type",
                    "application/json; charset=utf-8"
                )
            }

            val payload = JSONObject().apply {
                put("packageName", pkg)
                put("title", title)
                put("text", text)
                put("amount", amount)
                put("postedAt", postedAt)
                put("eventId", eventId)
            }.toString()

            connection.outputStream.use {
                it.write(payload.toByteArray(Charsets.UTF_8))
            }

            val code = connection.responseCode

            if (code !in 200..299) {
                Log.w("EmyPOSListener", "Server returned HTTP $code")
            }

        } catch (e: Exception) {
            Log.e("EmyPOSListener", "Could not deliver notification", e)
        } finally {
            connection?.disconnect()
        }
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }
}
