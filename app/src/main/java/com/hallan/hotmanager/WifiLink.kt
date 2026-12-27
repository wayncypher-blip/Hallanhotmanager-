package com.hallan.hotmanager

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.net.Inet4Address

/**
 * Makes the two phones meet on one network without a router.
 * The sending phone opens a local-only hotspot; the receiving phone joins it after scanning the QR code.
 */
object WifiLink {
    class Creds(val ssid: String, val pass: String)

    private val main = Handler(Looper.getMainLooper())
    private var hotspot: WifiManager.LocalOnlyHotspotReservation? = null
    private var netCb: ConnectivityManager.NetworkCallback? = null
    private var joined: Network? = null

    @Suppress("DEPRECATION")
    fun startHotspot(c: Context, ok: (Creds) -> Unit, fail: (String) -> Unit) {
        val wm = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        if (!wm.isWifiEnabled) { fail("Wi-Fi is off. Turn it on first."); return }
        stopHotspot()
        try {
            wm.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                    hotspot = r
                    val ssid: String?; val pass: String?
                    if (Build.VERSION.SDK_INT >= 30) {
                        val sc = r.softApConfiguration
                        ssid = sc.ssid; pass = sc.passphrase
                    } else {
                        val wc = r.wifiConfiguration
                        ssid = wc?.SSID?.trim('"'); pass = wc?.preSharedKey?.trim('"')
                    }
                    if (ssid.isNullOrEmpty()) { stopHotspot(); fail("The hotspot name could not be read"); return }
                    ok(Creds(ssid, pass ?: ""))
                }
                override fun onStopped() { hotspot = null }
                override fun onFailed(reason: Int) {
                    fail(when (reason) {
                        ERROR_NO_CHANNEL -> "No free Wi-Fi channel for a hotspot"
                        ERROR_TETHERING_DISALLOWED -> "Hotspot is not allowed on this phone"
                        ERROR_INCOMPATIBLE_MODE -> "Turn off your own Mobile hotspot, then try again"
                        else -> "The hotspot could not start"
                    })
                }
            }, main)
        } catch (e: SecurityException) { fail("Permission is needed to create the connection")
        } catch (e: Exception) { fail(e.message ?: "The hotspot could not start") }
    }

    fun stopHotspot() { runCatching { hotspot?.close() }; hotspot = null }

    /** Joins the sender's hotspot. [ok] runs on the main thread once the phone is on that network. */
    @Suppress("DEPRECATION")
    fun join(c: Context, ssid: String, pass: String, ok: () -> Unit, fail: (String) -> Unit) {
        val app = c.applicationContext
        leave(app)
        if (Build.VERSION.SDK_INT >= 29) {
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val b = WifiNetworkSpecifier.Builder().setSsid(ssid)
            if (pass.isNotEmpty()) b.setWpa2Passphrase(pass)
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(b.build()).build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    joined = network
                    runCatching { cm.bindProcessToNetwork(network) }
                    main.post { ok() }
                }
                override fun onUnavailable() { main.post { fail("Could not join the other phone's network") } }
            }
            netCb = cb
            try { cm.requestNetwork(req, cb, 40_000) } catch (e: Exception) { fail(e.message ?: "Could not join the network") }
        } else {
            val wm = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
            Thread {
                try {
                    val conf = WifiConfiguration().apply {
                        SSID = "\"$ssid\""
                        if (pass.isEmpty()) allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE) else preSharedKey = "\"$pass\""
                    }
                    val id = wm.addNetwork(conf)
                    if (id < 0) { main.post { fail("Could not add the network") }; return@Thread }
                    wm.disconnect(); wm.enableNetwork(id, true); wm.reconnect()
                    for (i in 1..25) {
                        Thread.sleep(1000)
                        if (wm.connectionInfo?.ssid?.trim('"') == ssid && ShareServer.localAddress() != null) { main.post { ok() }; return@Thread }
                    }
                    main.post { fail("Could not join the other phone's network") }
                } catch (e: Exception) { main.post { fail(e.message ?: "Could not join the network") } }
            }.start()
        }
    }

    /** The other phone's address on the network we just joined (the hotspot owner is the gateway). */
    @Suppress("DEPRECATION")
    fun gateway(c: Context): String? {
        val app = c.applicationContext
        try {
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val n = joined
            if (n != null) {
                val g = cm.getLinkProperties(n)?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
                if (g != null) return g
            }
            val wm = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val gw = wm.dhcpInfo?.gateway ?: 0
            if (gw != 0) return "${gw and 255}.${gw shr 8 and 255}.${gw shr 16 and 255}.${gw shr 24 and 255}"
        } catch (e: Exception) { }
        return null
    }

    fun leave(c: Context) {
        try {
            val cm = c.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.bindProcessToNetwork(null)
            netCb?.let { cm.unregisterNetworkCallback(it) }
        } catch (e: Exception) { }
        netCb = null; joined = null
    }

    fun stopAll(c: Context) { stopHotspot(); leave(c) }
}
