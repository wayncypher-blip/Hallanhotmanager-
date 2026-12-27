package com.hallan.hotmanager

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/** Shared state of the MWC SHARE session, so it survives leaving or recreating the Share screen. */
object ShareHub {
    val items = CopyOnWriteArrayList<ShareItem>()
    val log = ArrayList<String>()
    var server: ShareServer? = null
    var url: String? = null
    var port = 0
    var onChange: (() -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private var wifiLock: WifiManager.WifiLock? = null

    val running: Boolean get() = server != null

    fun recvDir(): File = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "MWC SHARE")

    fun add(msg: String) {
        main.post { log.add(0, msg); if (log.size > 60) log.removeAt(log.size - 1); onChange?.invoke() }
    }

    fun start(c: Context, ip: String): Boolean {
        val app = c.applicationContext
        Mwc.init(app)
        if (server != null) return true
        val s = ShareServer(items, recvDir(), { add(it) }, { f ->
            MediaScannerConnection.scanFile(app, arrayOf(f.path), null, null); Scan.invalidate()
        })
        s.allowReceive = U.prefs(app).getBoolean("share_recv", true)
        s.deviceName = Mwc.deviceName(app)
        s.avatarIndex = Mwc.avatarIndex(app)
        s.onHello = { Mwc.connectPeer(it) }
        s.onProgress = { id, name, done, total, fin, ok -> Mwc.incoming(id, name, done, total, fin, ok) }
        val port = try { s.start() } catch (e: IOException) { return false }
        server = s; this.port = port; url = "http://$ip:$port/${s.token}"
        runCatching {
            val wm = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifiLock = wm.createWifiLock(mode, "hallan:share").apply { setReferenceCounted(false); acquire() }
        }
        ShareService.start(app)
        add("MWC SHARE started")
        return true
    }

    fun updateNotice(c: Context, text: String?) {
        if (!running) return
        ShareService.updateText(c.applicationContext, text)
    }

    fun stop(c: Context) {
        server?.stop(); server = null; url = null; port = 0
        WifiLink.stopAll(c); Mwc.reset()
        runCatching { wifiLock?.release() }; wifiLock = null
        ShareService.stop(c.applicationContext)
        add("MWC SHARE stopped")
    }
}

/** Keeps the Wi-Fi share alive in the background and shows live transfer status + Stop button. */
class ShareService : Service() {
    companion object {
        private const val CH = "hhm_share"
        private const val ID = 78

        fun start(c: Context) { runCatching { ContextCompat.startForegroundService(c, Intent(c, ShareService::class.java)) } }
        fun stop(c: Context) { runCatching { c.stopService(Intent(c, ShareService::class.java)) } }

        fun updateText(c: Context, text: String?) {
            runCatching {
                val nm = c.getSystemService(NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(ID, build(c, text ?: ShareHub.url ?: "Ready to send and receive files"))
            }
        }

        private fun build(c: Context, bodyText: String): Notification {
            val open = PendingIntent.getActivity(c, 0, Intent(c, ShareActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val stop = PendingIntent.getService(c, 1, Intent(c, ShareService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE)
            return NotificationCompat.Builder(c, CH)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle("MWC SHARE is active")
                .setContentText(bodyText)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .addAction(0, "Disconnect", stop)
                .build()
        }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (i?.action == "STOP") {
            ShareHub.stop(this); stopForeground(true); stopSelf(); return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= 26)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(NotificationChannel(CH, "MWC SHARE", NotificationManager.IMPORTANCE_LOW))
        val n = build(this, ShareHub.url ?: "Ready to send and receive files")
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(ID, n)
        return START_NOT_STICKY
    }
}
