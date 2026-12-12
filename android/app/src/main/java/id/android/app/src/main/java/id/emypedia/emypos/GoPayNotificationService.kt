package id.emypedia.emypos

import android.content.pm.ApplicationInfo
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import java.util.concurrent.Executors

/** Membaca notifikasi GoPay Merchant di HP ini dan langsung melunasi transaksi yang cocok (tanpa server). */
class GoPayNotificationService : NotificationListenerService() {
    private val executor = Executors.newSingleThreadExecutor()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val n = sbn.notification ?: return
        val extras = n.extras ?: return
        val title = extras.getCharSequence("android.title")?.toString().orEmpty()
        val text = buildString {
            append(extras.getCharSequence("android.text")?.toString().orEmpty())
            extras.getCharSequenceArray("android.textLines")?.forEach { append(' ').append(it) }
            append(' ').append(extras.getCharSequence("android.bigText")?.toString().orEmpty())
        }.trim().take(1500)
        val label = runCatching {
            @Suppress("DEPRECATION")
            val ai: ApplicationInfo? = if (Build.VERSION.SDK_INT >= 33) extras.getParcelable("android.appInfo", ApplicationInfo::class.java) else extras.getParcelable("android.appInfo")
            ai?.loadLabel(packageManager)?.toString()
        }.getOrNull()
        val pkg = sbn.packageName; val key = sbn.key; val posted = sbn.postTime
        executor.execute {
            try { Payments.handleNotification(applicationContext, pkg, key, posted, title, text, label) }
            catch (e: Exception) { Log.e("EmyPos", "Gagal memproses notifikasi", e) }
        }
    }

    /** Sistem mengikat listener ini saat HP menyala; sekalian pastikan bot Telegram ikut hidup. */
    override fun onListenerConnected() { BotService.ensure(applicationContext) }

    override fun onDestroy() { executor.shutdown(); super.onDestroy() }
}
