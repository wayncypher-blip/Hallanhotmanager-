package com.hallan.hotmanager

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.content.pm.ServiceInfo
import android.net.TrafficStats
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Background Foreground VpnService for MWCvpn.
 *
 * Modes:
 *  - V2RAY_CORE: Runs embedded Xray/V2Ray core via `MwcV2RayCoreBridge` (`app/libs/libv2ray.aar`).
 *  - DNS_SHIELD: No VPS local DNS ad/tracker blocker & private DNS resolver.
 *  - APP_FIREWALL: No VPS no-root per-app internet blocker via local TUN sinkhole.
 *
 * Keeps a persistent notification with a key icon (`ic_vpn_key`), live uptime, and speed meter.
 */
class MwcVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.hallan.hotmanager.MWCVPN_START"
        const val ACTION_STOP = "com.hallan.hotmanager.MWCVPN_STOP"
        const val EXTRA_MODE = "mode"

        private const val CHANNEL_ID = "mwcvpn_status"
        private const val NOTIF_ID = 4401
        private const val VIRTUAL_IP = "10.88.0.2"
        private const val VIRTUAL_DNS = "10.88.0.254"

        fun start(context: Context, mode: MwcVpnEngine.Mode) {
            val intent = Intent(context, MwcVpnService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_MODE, mode.id)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, MwcVpnService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }

    private var vpnInterface: ParcelFileDescriptor? = null
    private var dnsttTunnel: MwcDnsttTunnel? = null
    private var sniTunnel: MwcSniTunnel? = null
    private var udpTunnel: MwcUdpTunnel? = null
    private var readerThread: Thread? = null
    private var dnsPool: ExecutorService? = null
    private val running = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor()
    private val outLock = Any()

    // Background speed meter + live notification updater
    private val speedHandler = Handler(Looper.getMainLooper())
    private var lastRxTotal = -1L
    private var lastTxTotal = -1L
    private var lastSpeedTickMs = 0L
    private var notifTickCount = 0

    private val speedRunnable = object : Runnable {
        override fun run() {
            if (!running.get()) return
            updateSpeedMetrics()
            notifTickCount++
            if (notifTickCount % 2 == 0) {
                updateNotification(buildLiveStatusLine())
            }
            MwcVpnEngine.notifyChange()
            speedHandler.postDelayed(this, 1000L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START
        if (action == ACTION_STOP) {
            stopVpn("Stopped by user")
            stopSelf()
            return START_NOT_STICKY
        }

        val modeId = intent?.getStringExtra(EXTRA_MODE)
        val mode = MwcVpnEngine.Mode.values().firstOrNull { it.id == modeId }
            ?: MwcVpnEngine.getMode(this)

        startForegroundCompat(buildNotification("Connecting ${mode.label}...", "Initializing background service"))
        worker.execute { startVpn(mode) }
        return START_STICKY
    }

    override fun onRevoke() {
        stopVpn("VPN permission revoked by system")
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopVpn(null)
        runCatching { worker.shutdownNow() }
        super.onDestroy()
    }

    private fun startVpn(mode: MwcVpnEngine.Mode) {
        stopVpn(null)

        MwcVpnEngine.connecting = true
        MwcVpnEngine.activeMode = mode
        MwcVpnEngine.resetCounters()
        MwcVpnEngine.notifyChange()

        try {
            val (dnsIp, dnsName) = MwcVpnEngine.resolveDns(this)
            val (_, dns2) = MwcVpnEngine.resolveDnsPair(this)
            val mtu = MwcVpnEngine.getMtu(this)
            MwcVpnEngine.activeDnsIp = dnsIp
            MwcVpnEngine.activeDnsName = dnsName

            when (mode) {
                MwcVpnEngine.Mode.V2RAY_CORE -> startV2RayMode(dnsIp, dns2, mtu)
                MwcVpnEngine.Mode.DNS_SHIELD -> startDnsShieldMode(dnsIp, dnsName, mtu)
                MwcVpnEngine.Mode.DNSTT -> startDnsttMode(dnsIp, dns2, mtu)
                MwcVpnEngine.Mode.SNI_TUNNEL -> startSniMode(dnsIp, dns2, mtu)
                MwcVpnEngine.Mode.UDP_TUNNEL -> startUdpMode(dnsIp, dns2, mtu)
                MwcVpnEngine.Mode.APP_FIREWALL -> startFirewallMode(mtu)
            }
        } catch (e: Exception) {
            failStart(e.message ?: "Failed to start MWCvpn")
        }
    }

    private fun startV2RayMode(dnsIp: String, dns2: String, mtu: Int) {
        val node = MwcV2RayConfig.getActiveNode(this)
        if (node == null) {
            failStart("No V2Ray config selected. Import a VMess/VLESS/Trojan/SS link or QR code first.")
            return
        }

        // Dispatch special tunnel schemes seamlessly if selected in Saved Configs
        when (node.protocol) {
            "DNSTT" -> {
                MwcVpnEngine.setDnsttConfig(
                    this,
                    MwcVpnEngine.DnsttConfig(node.host, node.sni, node.uuidOrPass, node.network == "doh")
                )
                startDnsttMode(dnsIp, dns2, mtu)
                return
            }
            "SNI" -> {
                MwcVpnEngine.setSniConfig(
                    this,
                    MwcVpnEngine.SniConfig(node.host, node.port, node.sni, node.alpn, node.wsPath, true)
                )
                startSniMode(dnsIp, dns2, mtu)
                return
            }
            "UDP" -> {
                MwcVpnEngine.setUdpConfig(
                    this,
                    MwcVpnEngine.UdpConfig(node.host, node.port, obfs = node.sni)
                )
                startUdpMode(dnsIp, dns2, mtu)
                return
            }
        }

        val sniOverride = MwcVpnEngine.getSniOverride(this)
        val udpEnabled = MwcVpnEngine.isUdpEnabled(this)

        MwcVpnEngine.activeNodeName = node.remark
        MwcVpnEngine.activeNodeEndpoint = "${node.host}:${node.port}"

        val configJson = MwcV2RayConfig.buildXrayJson(
            node = node,
            dnsServerIp = dnsIp,
            secondaryDnsIp = dns2,
            sniOverride = sniOverride,
            udpEnabled = udpEnabled
        )
        MwcVpnEngine.addLog(
            "V2Ray: ${node.remark}",
            "V2RAY",
            "${node.protocol} · ${node.host}:${node.port} (DNS=$dnsIp, MTU=$mtu, UDP=$udpEnabled)"
        )

        if (!MwcV2RayCoreBridge.isCorePresent()) {
            failStart(
                "libv2ray.aar is not bundled yet. Place libv2ray.aar in app/libs/ and rebuild in Android Studio, " +
                    "or use DNS Shield, SNI Tunnel, UDP Tunnel, or App Firewall."
            )
            return
        }

        val builder = Builder()
            .setSession("MWCvpn · ${node.remark}")
            .setMtu(mtu)
            .addAddress(VIRTUAL_IP, 30)
            .addDnsServer(dnsIp)
            .addDnsServer(dns2)
            .addRoute("0.0.0.0", 0)
            .addDisallowedApplication(packageName)
            .setBlocking(false)

        val pfd = builder.establish()
        if (pfd == null) {
            failStart("Could not establish V2Ray TUN interface.")
            return
        }
        vpnInterface = pfd

        val result = MwcV2RayCoreBridge.startCore(this, configJson, pfd.fd) { msg ->
            MwcVpnEngine.addLog("Xray-core", "V2RAY", msg)
        }
        if (result.isFailure) {
            runCatching { pfd.close() }
            vpnInterface = null
            failStart(result.exceptionOrNull()?.message ?: "Xray-core failed to start")
            return
        }

        val startMode = result.getOrNull() ?: MwcV2RayCoreBridge.StartMode.TUN_AAR
        if (startMode == MwcV2RayCoreBridge.StartMode.HTTP_PROXY) {
            runCatching { pfd.close() }
            if (Build.VERSION.SDK_INT >= 29) {
                val proxyPfd = Builder()
                    .setSession("MWCvpn · ${node.remark}")
                    .setMtu(1500)
                    .addAddress(VIRTUAL_IP, 30)
                    .addDnsServer(dnsIp)
                    .addDisallowedApplication(packageName)
                    .setHttpProxy(
                        ProxyInfo.buildDirectProxy("127.0.0.1", 10809, listOf("localhost", "127.0.0.1"))
                    )
                    .establish()
                if (proxyPfd == null) {
                    MwcV2RayCoreBridge.stopCore()
        runCatching { dnsttTunnel?.stop() }; dnsttTunnel = null
        runCatching { sniTunnel?.stop() }; sniTunnel = null
        runCatching { udpTunnel?.stop() }; udpTunnel = null
                    failStart("Could not establish HTTP Proxy VPN interface.")
                    return
                }
                vpnInterface = proxyPfd
                MwcVpnEngine.addLog(
                    "V2Ray Proxy Mode",
                    "V2RAY",
                    "1-arg libv2ray.aar detected — routing HTTP/HTTPS via 127.0.0.1:10809 (SOCKS5 :10808)"
                )
            } else {
                MwcV2RayCoreBridge.stopCore()
                failStart("1-arg libv2ray.aar requires Android 10+ for HTTP Proxy mode or libtun2socks.so.")
                return
            }
        }

        val modeNote = if (startMode == MwcV2RayCoreBridge.StartMode.HTTP_PROXY) "HTTP Proxy :10809" else "Full TUN"
        markConnected(
            "MWCvpn connected · ${node.remark}",
            "${node.protocol} · ${node.host}:${node.port} ($modeNote)"
        )
    }

    private fun startDnsShieldMode(dnsIp: String, dnsName: String, mtu: Int) {
        val builder = Builder()
            .setSession("MWCvpn · DNS Shield")
            .setMtu(mtu)
            .addAddress(VIRTUAL_IP, 32)
            .addDnsServer(VIRTUAL_DNS)
            .addRoute(VIRTUAL_DNS, 32)
            .setBlocking(true)

        MwcVpnEngine.activeBlockedAppCount = 0
        val pfd = builder.establish() ?: run {
            failStart("Could not establish local VPN interface.")
            return
        }
        vpnInterface = pfd
        dnsPool = Executors.newFixedThreadPool(8)
        readerThread = Thread({ runDnsLoop(pfd, dnsIp) }, "mwcvpn-dns").apply { start() }

        markConnected(
            "MWCvpn connected · DNS Shield",
            "$dnsName ($dnsIp) · MTU $mtu · No VPS"
        )
    }

    private fun startDnsttMode(dnsIp: String, dns2: String, mtu: Int) {
        val cfg = MwcVpnEngine.getDnsttConfig(this)
        if (cfg.domain.isBlank() || cfg.pubkeyHex.isBlank()) {
            failStart("Enter DNSTT Domain and Server Public Key before connecting.")
            return
        }
        val dnstt = MwcDnsttTunnel(this)
        dnsttTunnel = dnstt
        dnstt.start(cfg.resolver, cfg.domain, cfg.pubkeyHex, cfg.useDoh, MwcDnsttTunnel.LOCAL_DNSTT_PORT)

        MwcVpnEngine.activeNodeName = cfg.domain
        MwcVpnEngine.activeNodeEndpoint = "127.0.0.1:${MwcDnsttTunnel.LOCAL_DNSTT_PORT}"

        val b = Builder()
            .setSession("MWCvpn · DNSTT")
            .setMtu(mtu)
            .addAddress(VIRTUAL_IP, 30)
            .addDnsServer(dnsIp)
            .addDnsServer(dns2)
            .addDisallowedApplication(packageName)
        if (Build.VERSION.SDK_INT >= 29) {
            b.setHttpProxy(ProxyInfo.buildDirectProxy("127.0.0.1", MwcDnsttTunnel.LOCAL_DNSTT_PORT))
        } else {
            MwcVpnEngine.addLog("DNSTT", "INFO", "Android <10 detected: set manual Wi-Fi/APN proxy 127.0.0.1:${MwcDnsttTunnel.LOCAL_DNSTT_PORT} (VPN setHttpProxy requires Android 10+)")
        }
        val pfd = b.establish() ?: run {
            failStart("Could not establish DNSTT VPN interface.")
            return
        }
        vpnInterface = pfd
        val note = if (Build.VERSION.SDK_INT >= 29) "${cfg.domain} -> 127.0.0.1:${MwcDnsttTunnel.LOCAL_DNSTT_PORT}"
        else "Proxy 127.0.0.1:${MwcDnsttTunnel.LOCAL_DNSTT_PORT} (Android <10 manual proxy)"
        markConnected("MWCvpn connected · DNSTT", note)
    }

    private fun startSniMode(dnsIp: String, dns2: String, mtu: Int) {
        val cfg = MwcVpnEngine.getSniConfig(this)
        if (cfg.remoteHost.isBlank()) {
            failStart("Enter SNI Server Host before connecting.")
            return
        }
        val sni = MwcSniTunnel(this)
        sniTunnel = sni
        sni.start(
            remoteHost = cfg.remoteHost,
            remotePort = cfg.remotePort,
            sniHost = cfg.sniHost,
            alpnCsv = cfg.alpn,
            payloadTemplate = cfg.payload,
            allowInsecure = cfg.allowInsecure,
            localPort = MwcSniTunnel.LOCAL_SNI_PORT
        )

        val effSni = cfg.sniHost.ifBlank { cfg.remoteHost }
        MwcVpnEngine.activeNodeName = "SNI · $effSni"
        MwcVpnEngine.activeNodeEndpoint = "${cfg.remoteHost}:${cfg.remotePort}"

        val b = Builder()
            .setSession("MWCvpn · SNI Tunnel")
            .setMtu(mtu)
            .addAddress(VIRTUAL_IP, 30)
            .addDnsServer(dnsIp)
            .addDnsServer(dns2)
            .addDisallowedApplication(packageName)
        if (Build.VERSION.SDK_INT >= 29) {
            b.setHttpProxy(
                ProxyInfo.buildDirectProxy("127.0.0.1", MwcSniTunnel.LOCAL_SNI_PORT, listOf("localhost", "127.0.0.1"))
            )
        } else {
            MwcVpnEngine.addLog("SNI Tunnel", "INFO", "Android <10 detected: set manual Wi-Fi/APN proxy 127.0.0.1:${MwcSniTunnel.LOCAL_SNI_PORT} (auto setHttpProxy requires Android 10+)")
        }
        val pfd = b.establish() ?: run {
            failStart("Could not establish SNI Tunnel VPN interface.")
            return
        }
        vpnInterface = pfd
        val note = if (Build.VERSION.SDK_INT >= 29) "SNI: $effSni -> ${cfg.remoteHost}:${cfg.remotePort}"
        else "SNI Proxy 127.0.0.1:${MwcSniTunnel.LOCAL_SNI_PORT} (Android <10 manual proxy)"
        markConnected("MWCvpn connected · SNI Tunnel", note)
    }

    private fun startUdpMode(dnsIp: String, dns2: String, mtu: Int) {
        val cfg = MwcVpnEngine.getUdpConfig(this)
        if (cfg.remoteHost.isBlank()) {
            failStart("Enter UDP Server Host & Port before connecting.")
            return
        }
        val udp = MwcUdpTunnel(this)
        udpTunnel = udp
        udp.startRelay(cfg.remoteHost, cfg.remotePort, MwcUdpTunnel.LOCAL_UDP_PORT)

        MwcVpnEngine.activeNodeName = "UDP · ${cfg.remoteHost}"
        MwcVpnEngine.activeNodeEndpoint = "${cfg.remoteHost}:${cfg.remotePort}"

        val pfd = Builder()
            .setSession("MWCvpn · UDP Tunnel")
            .setMtu(mtu)
            .addAddress(VIRTUAL_IP, 32)
            .addDnsServer(VIRTUAL_DNS)
            .addRoute(VIRTUAL_DNS, 32)
            .addDisallowedApplication(packageName)
            .setBlocking(true)
            .establish() ?: run {
            failStart("Could not establish UDP Tunnel interface.")
            return
        }
        vpnInterface = pfd
        dnsPool = Executors.newFixedThreadPool(8)
        readerThread = Thread({ runDnsLoop(pfd, dnsIp) }, "mwcvpn-udp-dns").apply { start() }

        markConnected(
            "MWCvpn connected · UDP Tunnel",
            "${cfg.remoteHost}:${cfg.remotePort} (Relay :${MwcUdpTunnel.LOCAL_UDP_PORT})"
        )
    }

    private fun startFirewallMode(mtu: Int) {
        val builder = Builder()
            .setSession("MWCvpn · App Firewall")
            .setMtu(mtu)
            .addAddress(VIRTUAL_IP, 32)
            .setBlocking(true)

        val blockedApps = MwcVpnEngine.getFirewallApps(this)
        var added = 0
        for (pkg in blockedApps) {
            if (pkg == packageName) continue
            try {
                builder.addAllowedApplication(pkg)
                added++
            } catch (_: Exception) {
            }
        }
        if (added == 0) {
            failStart("Select at least 1 app to block before starting App Firewall.")
            return
        }
        builder.addRoute("0.0.0.0", 0)
        builder.addRoute("::", 0)
        MwcVpnEngine.activeBlockedAppCount = added

        val pfd = builder.establish() ?: run {
            failStart("Could not establish firewall TUN interface.")
            return
        }
        vpnInterface = pfd
        readerThread = Thread({ runFirewallLoop(pfd) }, "mwcvpn-fw").apply { start() }

        markConnected(
            "MWCvpn connected · App Firewall",
            "Blocking $added app(s) locally · No root"
        )
    }

    private fun markConnected(title: String, detail: String) {
        running.set(true)
        MwcVpnEngine.connecting = false
        MwcVpnEngine.connected = true
        MwcVpnEngine.connectedAtMs = System.currentTimeMillis()
        lastRxTotal = safeTotalRx()
        lastTxTotal = safeTotalTx()
        lastSpeedTickMs = System.currentTimeMillis()
        notifTickCount = 0

        MwcVpnEngine.addLog("MWCvpn", "INFO", "$title — $detail")
        updateNotification(detail, title)
        speedHandler.removeCallbacks(speedRunnable)
        speedHandler.postDelayed(speedRunnable, 1000L)
        MwcVpnEngine.notifyChange()
    }

    private fun failStart(msg: String) {
        MwcVpnEngine.connecting = false
        MwcVpnEngine.connected = false
        MwcVpnEngine.lastError = msg
        MwcVpnEngine.addLog("MWCvpn", "ERROR", msg)
        MwcVpnEngine.notifyChange()
        stopForegroundCompat()
        stopSelf()
    }

    private fun stopVpn(reason: String?) {
        val wasRunning = running.getAndSet(false)
        speedHandler.removeCallbacks(speedRunnable)
        MwcV2RayCoreBridge.stopCore()
        runCatching { dnsPool?.shutdownNow() }
        dnsPool = null
        runCatching { vpnInterface?.close() }
        vpnInterface = null
        runCatching { readerThread?.interrupt() }
        readerThread = null

        MwcVpnEngine.connected = false
        MwcVpnEngine.connecting = false
        MwcVpnEngine.connectedAtMs = 0L
        MwcVpnEngine.downSpeedBps.set(0)
        MwcVpnEngine.upSpeedBps.set(0)

        if (wasRunning && !reason.isNullOrBlank()) {
            MwcVpnEngine.addLog("MWCvpn", "INFO", reason)
        }
        MwcVpnEngine.notifyChange()
        if (reason != null) {
            stopForegroundCompat()
        }
    }

    // ---- Real-time speed meter ----

    private fun safeTotalRx(): Long = try {
        val v = TrafficStats.getTotalRxBytes()
        if (v >= 0L) v else MwcVpnEngine.bytesIn.get()
    } catch (_: Exception) {
        MwcVpnEngine.bytesIn.get()
    }

    private fun safeTotalTx(): Long = try {
        val v = TrafficStats.getTotalTxBytes()
        if (v >= 0L) v else MwcVpnEngine.bytesOut.get()
    } catch (_: Exception) {
        MwcVpnEngine.bytesOut.get()
    }

    private fun updateSpeedMetrics() {
        val now = System.currentTimeMillis()
        val dtMs = (now - lastSpeedTickMs).coerceAtLeast(250L)
        val curRx = safeTotalRx()
        val curTx = safeTotalTx()

        val dRx = if (lastRxTotal >= 0L && curRx >= lastRxTotal) curRx - lastRxTotal else 0L
        val dTx = if (lastTxTotal >= 0L && curTx >= lastTxTotal) curTx - lastTxTotal else 0L

        lastRxTotal = curRx
        lastTxTotal = curTx
        lastSpeedTickMs = now

        val downBps = (dRx * 1000L) / dtMs
        val upBps = (dTx * 1000L) / dtMs
        MwcVpnEngine.downSpeedBps.set(downBps)
        MwcVpnEngine.upSpeedBps.set(upBps)
        MwcVpnEngine.sessionRxBytes.addAndGet(dRx)
        MwcVpnEngine.sessionTxBytes.addAndGet(dTx)
    }

    private fun buildLiveStatusLine(): String {
        val elapsed = if (MwcVpnEngine.connectedAtMs > 0L) {
            System.currentTimeMillis() - MwcVpnEngine.connectedAtMs
        } else 0L
        val time = MwcVpnEngine.formatDuration(elapsed)
        val down = MwcVpnEngine.formatSpeed(MwcVpnEngine.downSpeedBps.get())
        val up = MwcVpnEngine.formatSpeed(MwcVpnEngine.upSpeedBps.get())
        return "$time  ·  ↓ $down  ↑ $up"
    }

    // ---- Firewall sinkhole loop ----

    private fun runFirewallLoop(pfd: ParcelFileDescriptor) {
        val buf = ByteArray(4096)
        try {
            FileInputStream(pfd.fileDescriptor).use { input ->
                while (running.get()) {
                    val len = input.read(buf)
                    if (len < 0) break
                    if (len > 0) {
                        MwcVpnEngine.firewallDropped.incrementAndGet()
                        MwcVpnEngine.bytesIn.addAndGet(len.toLong())
                        val count = MwcVpnEngine.firewallDropped.get()
                        if (count <= 5L || count % 50L == 0L) {
                            MwcVpnEngine.addLog(
                                "Blocked app traffic",
                                "DROPPED",
                                "$count packets sinkholed locally"
                            )
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    // ---- Local DNS proxy & ad-blocker loop ----

    private fun runDnsLoop(pfd: ParcelFileDescriptor, upstreamIp: String) {
        val buf = ByteArray(4096)
        val out = FileOutputStream(pfd.fileDescriptor)
        val upstreamAddr = try {
            InetAddress.getByName(upstreamIp)
        } catch (_: Exception) {
            InetAddress.getByName("1.1.1.1")
        }

        try {
            FileInputStream(pfd.fileDescriptor).use { input ->
                while (running.get()) {
                    val len = input.read(buf)
                    if (len < 0) break
                    if (len < 28) continue

                    MwcVpnEngine.bytesIn.addAndGet(len.toLong())

                    val version = (buf[0].toInt() ushr 4) and 0x0F
                    if (version != 4) continue
                    val ihl = (buf[0].toInt() and 0x0F) * 4
                    if (ihl < 20 || len < ihl + 8) continue
                    val proto = buf[9].toInt() and 0xFF
                    if (proto != 17) continue

                    val srcPort = readU16(buf, ihl)
                    val dstPort = readU16(buf, ihl + 2)
                    if (dstPort != 53) continue

                    val udpLen = readU16(buf, ihl + 4)
                    val dnsOffset = ihl + 8
                    val dnsLen = minOf(len - dnsOffset, (udpLen - 8).coerceAtLeast(0))
                    if (dnsLen < 12) continue

                    val packetCopy = buf.copyOfRange(0, len)
                    val srcIp = packetCopy.copyOfRange(12, 16)
                    val dstIp = packetCopy.copyOfRange(16, 20)
                    val dnsQuery = packetCopy.copyOfRange(dnsOffset, dnsOffset + dnsLen)

                    val pool = dnsPool ?: break
                    pool.execute {
                        handleDnsQuery(out, srcIp, dstIp, srcPort, dstPort, dnsQuery, upstreamAddr)
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { out.close() }
        }
    }

    private fun handleDnsQuery(
        tunOut: FileOutputStream,
        srcIp: ByteArray,
        dstIp: ByteArray,
        srcPort: Int,
        dstPort: Int,
        dnsQuery: ByteArray,
        upstreamAddr: InetAddress
    ) {
        if (!running.get()) return
        val parsed = parseDnsQuestion(dnsQuery)
        val domain = parsed?.first ?: ""
        val qType = parsed?.second ?: 0

        val blockReason = if (domain.isNotEmpty()) {
            MwcVpnEngine.shouldBlockDomain(
                domain,
                MwcVpnEngine.isAdBlockEnabled(this),
                MwcVpnEngine.getCustomBlocklist(this),
                MwcVpnEngine.getAllowlist(this)
            )
        } else null

        if (blockReason != null) {
            val blockedResp = buildBlockedDnsResponse(dnsQuery, qType)
            if (blockedResp != null) {
                writeUdpReply(tunOut, dstIp, srcIp, dstPort, srcPort, blockedResp)
            }
            MwcVpnEngine.dnsBlocked.incrementAndGet()
            MwcVpnEngine.addLog(domain, "BLOCKED", blockReason)
            return
        }

        val responseBytes = forwardDnsUdp(dnsQuery, upstreamAddr)
        if (responseBytes != null && running.get()) {
            writeUdpReply(tunOut, dstIp, srcIp, dstPort, srcPort, responseBytes)
            MwcVpnEngine.dnsAllowed.incrementAndGet()
            if (domain.isNotEmpty()) {
                MwcVpnEngine.addLog(domain, "ALLOWED", upstreamAddr.hostAddress ?: "")
            }
        }
    }

    private fun forwardDnsUdp(query: ByteArray, upstream: InetAddress): ByteArray? {
        var sock: DatagramSocket? = null
        return try {
            sock = DatagramSocket()
            if (!protect(sock)) return null
            sock.soTimeout = 3000
            sock.send(DatagramPacket(query, query.size, upstream, 53))
            val recvBuf = ByteArray(2048)
            val inPkt = DatagramPacket(recvBuf, recvBuf.size)
            sock.receive(inPkt)
            recvBuf.copyOfRange(0, inPkt.length)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { sock?.close() }
        }
    }

    private fun writeUdpReply(
        tunOut: FileOutputStream,
        replySrcIp: ByteArray,
        replyDstIp: ByteArray,
        replySrcPort: Int,
        replyDstPort: Int,
        payload: ByteArray
    ) {
        val totalLen = 20 + 8 + payload.size
        if (totalLen > 65535) return
        val pkt = ByteArray(totalLen)

        pkt[0] = 0x45.toByte()
        pkt[1] = 0
        writeU16(pkt, 2, totalLen)
        writeU16(pkt, 4, 0)
        writeU16(pkt, 6, 0x4000)
        pkt[8] = 64
        pkt[9] = 17
        System.arraycopy(replySrcIp, 0, pkt, 12, 4)
        System.arraycopy(replyDstIp, 0, pkt, 16, 4)
        writeU16(pkt, 10, computeIpChecksum(pkt, 0, 20))

        writeU16(pkt, 20, replySrcPort)
        writeU16(pkt, 22, replyDstPort)
        writeU16(pkt, 24, 8 + payload.size)
        writeU16(pkt, 26, 0)
        System.arraycopy(payload, 0, pkt, 28, payload.size)

        synchronized(outLock) {
            if (!running.get()) return
            runCatching {
                tunOut.write(pkt)
                MwcVpnEngine.bytesOut.addAndGet(pkt.size.toLong())
            }
        }
    }

    private fun parseDnsQuestion(dns: ByteArray): Pair<String, Int>? {
        if (dns.size < 12 || readU16(dns, 4) < 1) return null
        var pos = 12
        val sb = StringBuilder()
        var safety = 0
        while (pos < dns.size && safety < 64) {
            safety++
            val labelLen = dns[pos].toInt() and 0xFF
            if (labelLen == 0) { pos++; break }
            if ((labelLen and 0xC0) != 0) return null
            if (pos + 1 + labelLen > dns.size) return null
            if (sb.isNotEmpty()) sb.append('.')
            for (i in 0 until labelLen) {
                sb.append(((dns[pos + 1 + i].toInt() and 0xFF).toChar()).lowercaseChar())
            }
            pos += 1 + labelLen
        }
        if (pos + 4 > dns.size) return null
        return sb.toString() to readU16(dns, pos)
    }

    private fun buildBlockedDnsResponse(query: ByteArray, qType: Int): ByteArray? {
        if (query.size < 12) return null
        var qEnd = 12
        while (qEnd < query.size) {
            val l = query[qEnd].toInt() and 0xFF
            if (l == 0) { qEnd += 5; break }
            if ((l and 0xC0) != 0) return null
            qEnd += 1 + l
        }
        if (qEnd > query.size) return null
        val isA = qType == 1
        val resp = ByteArray(qEnd + if (isA) 16 else 0)
        System.arraycopy(query, 0, resp, 0, qEnd)
        resp[2] = 0x81.toByte()
        resp[3] = if (isA) 0x80.toByte() else 0x83.toByte()
        writeU16(resp, 4, 1)
        writeU16(resp, 6, if (isA) 1 else 0)
        writeU16(resp, 8, 0)
        writeU16(resp, 10, 0)
        if (isA) {
            resp[qEnd] = 0xC0.toByte()
            resp[qEnd + 1] = 0x0C.toByte()
            writeU16(resp, qEnd + 2, 1)
            writeU16(resp, qEnd + 4, 1)
            resp[qEnd + 9] = 60
            writeU16(resp, qEnd + 10, 4)
        }
        return resp
    }

    private fun readU16(b: ByteArray, offset: Int): Int =
        ((b[offset].toInt() and 0xFF) shl 8) or (b[offset + 1].toInt() and 0xFF)

    private fun writeU16(b: ByteArray, offset: Int, value: Int) {
        b[offset] = ((value ushr 8) and 0xFF).toByte()
        b[offset + 1] = (value and 0xFF).toByte()
    }

    private fun computeIpChecksum(buf: ByteArray, offset: Int, length: Int): Int {
        var sum = 0L
        var i = offset
        val end = offset + length
        while (i < end - 1) { sum += readU16(buf, i).toLong(); i += 2 }
        if (i < end) sum += ((buf[i].toInt() and 0xFF) shl 8).toLong()
        while ((sum ushr 16) != 0L) sum = (sum and 0xFFFFL) + (sum ushr 16)
        return sum.inv().toInt() and 0xFFFF
    }

    // ---- Foreground notification with key icon ----

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "MWCvpn Status", NotificationManager.IMPORTANCE_LOW).apply {
                        description = "Shows when MWCvpn is connected and running in the background."
                        setShowBadge(false)
                    }
                )
            }
        }
    }

    private fun buildNotification(title: String, text: String): Notification {
        ensureChannel()
        val openPi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MwcVpnActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getService(
            this, 1,
            Intent(this, MwcVpnService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vpn_key)
            .setLargeIcon(runCatching { BitmapFactory.decodeResource(resources, R.drawable.mwcvpn_bg) }.getOrNull())
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPi)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPi)
            .build()
    }

    private fun updateNotification(text: String, customTitle: String? = null) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val title = customTitle ?: when (MwcVpnEngine.activeMode) {
            MwcVpnEngine.Mode.V2RAY_CORE -> "MWCvpn connected · ${MwcVpnEngine.activeNodeName.ifBlank { "V2Ray" }}"
            MwcVpnEngine.Mode.DNS_SHIELD -> "MWCvpn connected · DNS Shield"
            MwcVpnEngine.Mode.DNSTT -> "MWCvpn connected · DNSTT"
            MwcVpnEngine.Mode.SNI_TUNNEL -> "MWCvpn connected · SNI Tunnel"
            MwcVpnEngine.Mode.UDP_TUNNEL -> "MWCvpn connected · UDP Tunnel"
            MwcVpnEngine.Mode.APP_FIREWALL -> "MWCvpn connected · App Firewall"
        }
        nm.notify(NOTIF_ID, buildNotification(title, text))
    }

    private fun startForegroundCompat(notif: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }
}
