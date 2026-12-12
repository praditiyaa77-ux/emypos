package id.emypedia.emypos

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

@SuppressLint("MissingPermission")
object Bt {
    private val found = ConcurrentHashMap<String, String>()
    private var registered = false

    fun adapter(ctx: Context): BluetoothAdapter? = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    fun ready(ctx: Context): BluetoothAdapter {
        val a = adapter(ctx) ?: throw ApiError(400, "HP ini tidak punya Bluetooth.")
        if (!a.isEnabled) throw ApiError(400, "Bluetooth mati. Nyalakan dulu.")
        return a
    }

    @Synchronized
    fun scan(ctx: Context) {
        val a = ready(ctx)
        if (!registered) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    val d: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33)
                        i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    else @Suppress("DEPRECATION") i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    if (d != null) runCatching { found[d.address] = d.name ?: d.address }
                }
            }
            ContextCompat.registerReceiver(ctx.applicationContext, receiver, IntentFilter(BluetoothDevice.ACTION_FOUND), ContextCompat.RECEIVER_EXPORTED)
            registered = true
        }
        found.clear()
        a.cancelDiscovery()
        if (!a.startDiscovery()) throw ApiError(400, "Pencarian gagal dimulai. Di Android 11 ke bawah, nyalakan juga Lokasi.")
    }

    fun devices(ctx: Context): JSONArray {
        val out = JSONArray()
        val paired = ready(ctx).bondedDevices.orEmpty()
        paired.forEach { out.put(JSONObject().put("mac", it.address).put("name", it.name ?: it.address).put("paired", true)) }
        val macs = paired.map { it.address }.toSet()
        found.filterKeys { it !in macs }.forEach { (mac, name) -> out.put(JSONObject().put("mac", mac).put("name", name).put("paired", false)) }
        return out
    }

    fun pair(ctx: Context, mac: String) {
        val d = ready(ctx).getRemoteDevice(mac)
        if (d.bondState == BluetoothDevice.BOND_NONE) d.createBond()
    }
}
