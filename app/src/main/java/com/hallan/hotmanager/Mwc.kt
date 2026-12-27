package com.hallan.hotmanager

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * State of the current MWC SHARE session (Xender-style peer transfer + UDP Nearby Radar discovery).
 */
object Mwc {
    val AVATAR_COLORS = intArrayOf(
        0xFF3B82F6.toInt(), // Cobalt
        0xFF10B981.toInt(), // Emerald
        0xFF8B5CF6.toInt(), // Violet
        0xFFF59E0B.toInt(), // Amber
        0xFFEC4899.toInt(), // Rose
        0xFF06B6D4.toInt(), // Cyan
        0xFFEF4444.toInt(), // Coral
        0xFF6366F1.toInt(), // Indigo
    )

    /** One file on its way (sent or received). */
    class Xfer(val id: String, val name: String, @Volatile var total: Long, val incoming: Boolean) {
        @Volatile var done = 0L
        @Volatile var stop = false
        @Volatile var item: ShareItem? = null
        /** Same for the same file, so a later connection can continue where this one stopped. */
        val key: String get() = Integer.toHexString((name + "|" + total).hashCode())
        /** 0 = in progress, 1 = done, 2 = interrupted, 3 = stopped by you. */
        @Volatile var state = 0
        @Volatile var t0 = System.currentTimeMillis()
        @Volatile private var base0 = 0L
        fun restart() { t0 = System.currentTimeMillis(); base0 = done }
        @Volatile var path: String? = null
        fun percent(): Int = if (total > 0) (done * 100L / total).toInt().coerceIn(0, 100) else 0
        fun speed(): Long {
            val dt = System.currentTimeMillis() - t0
            return if (dt > 350) (done - base0).coerceAtLeast(0L) * 1000L / dt else 0L
        }
        fun etaSeconds(): Long {
            val sp = speed()
            val rem = (total - done).coerceAtLeast(0L)
            return if (sp > 1024L && rem > 0L) (rem / sp).coerceAtLeast(1L) else 0L
        }
    }

    /** What the QR code or Radar beacon carries. */
    class Link(
        val host: String,
        val port: Int,
        val token: String,
        val ssid: String?,
        val pass: String?,
        val name: String?,
        val avatar: Int = 0
    ) {
        val base: String get() = "http://$host:$port/$token"
        fun baseWithHost(overrideHost: String): String = "http://${overrideHost.ifBlank { host }}:$port/$token"
    }

    /** A nearby device discovered automatically via UDP Radar on the same Wi-Fi/hotspot. */
    class RadarPeer(
        val key: String,
        val link: Link,
        @Volatile var lastSeen: Long = System.currentTimeMillis()
    )

    val xfers = CopyOnWriteArrayList<Xfer>()
    val radarPeers = CopyOnWriteArrayList<RadarPeer>()
    @Volatile var peer: Peer? = null
    @Volatile var qr: String? = null
    @Volatile var hotspotName: String? = null
    @Volatile var hotspotPass: String? = null
    @Volatile var webOnlyMode: Boolean = false
    @Volatile var onChange: (() -> Unit)? = null
    @Volatile var onRadarChange: (() -> Unit)? = null

    @Volatile private var appCtx: Context? = null
    private val main = Handler(Looper.getMainLooper())
    private val sender = Executors.newSingleThreadExecutor()
    private val idSeq = AtomicLong(System.currentTimeMillis() * 1000L)
    @Volatile private var lastTick = 0L
    @Volatile private var lastNoticeTick = 0L

    private const val RADAR_PORT = 45891
    @Volatile private var beaconThread: Thread? = null
    @Volatile private var beaconRunning = false
    @Volatile private var beaconPayload = ""
    @Volatile private var radarThread: Thread? = null
    @Volatile private var radarRunning = false

    fun init(c: Context) {
        appCtx = c.applicationContext
    }

    fun changed() { main.post { onChange?.invoke() } }

    private fun tick(activeName: String? = null, pct: Int = 0) {
        val now = System.currentTimeMillis()
        if (now - lastTick > 220) {
            lastTick = now
            changed()
        }
        if (activeName != null && now - lastNoticeTick > 1000) {
            lastNoticeTick = now
            appCtx?.let { ShareHub.updateNotice(it, "$activeName ($pct%)") }
        }
    }

    fun deviceName(c: Context): String {
        val saved = U.prefs(c).getString("mwc_name", null)?.trim()
        if (!saved.isNullOrEmpty()) return saved
        val model = Build.MODEL
        return if (!model.isNullOrBlank()) model else "Phone"
    }

    fun avatarIndex(c: Context): Int = U.prefs(c).getInt("mwc_avatar", 0).coerceIn(0, AVATAR_COLORS.size - 1)

    fun avatarColor(idx: Int): Int = AVATAR_COLORS[idx.coerceIn(0, AVATAR_COLORS.size - 1)]

    fun setProfile(c: Context, name: String, avatarIdx: Int) {
        val clean = name.trim().take(28).ifEmpty { deviceName(c) }
        val idx = avatarIdx.coerceIn(0, AVATAR_COLORS.size - 1)
        U.prefs(c).edit().putString("mwc_name", clean).putInt("mwc_avatar", idx).apply()
        ShareHub.server?.deviceName = clean
        ShareHub.server?.avatarIndex = idx
        changed()
    }

    private fun addStats(sentBytes: Long, recvBytes: Long, filesCount: Long) {
        val c = appCtx ?: return
        val p = U.prefs(c)
        val s = p.getLong("mwc_sent_bytes", 0L) + sentBytes
        val r = p.getLong("mwc_recv_bytes", 0L) + recvBytes
        val n = p.getLong("mwc_total_files", 0L) + filesCount
        p.edit().putLong("mwc_sent_bytes", s).putLong("mwc_recv_bytes", r).putLong("mwc_total_files", n).apply()
    }

    /** Returns (totalSentBytes, totalReceivedBytes, totalFilesShared). */
    fun stats(c: Context): Triple<Long, Long, Long> {
        val p = U.prefs(c)
        return Triple(
            p.getLong("mwc_sent_bytes", 0L),
            p.getLong("mwc_recv_bytes", 0L),
            p.getLong("mwc_total_files", 0L)
        )
    }

    fun activeXfers(): List<Xfer> = xfers.filter { it.state == 0 }
    fun activeCount(): Int = xfers.count { it.state == 0 }
    fun activeSpeed(): Long = xfers.filter { it.state == 0 }.sumOf { it.speed() }
    fun activeTotalProgress(): Pair<Long, Long> {
        val running = xfers.filter { it.state == 0 }
        if (running.isEmpty()) return 0L to 0L
        return running.sumOf { it.done } to running.sumOf { it.total.coerceAtLeast(1L) }
    }

    fun connectPeer(p: Peer) {
        peer = p
        main.post { xfers.filter { !it.incoming && it.state == 2 }.forEach { resume(it) } }
        changed()
    }

    fun reset() {
        peer = null; qr = null; hotspotName = null; hotspotPass = null; webOnlyMode = false
        xfers.filter { it.state == 0 }.forEach { it.state = 2 }
        stopBeacon()
        stopRadar()
        changed()
    }

    fun clearFinished() {
        xfers.removeAll { it.state == 1 }
        changed()
    }

    fun retryAll() {
        if (peer == null) return
        xfers.filter { !it.incoming && (it.state == 2 || it.state == 3) }.forEach { resume(it) }
    }

    fun payload(
        host: String,
        port: Int,
        token: String,
        ssid: String?,
        pass: String?,
        name: String,
        avatar: Int = 0
    ): String {
        val sb = StringBuilder("http://$host:$port/$token?mwc=1&n=${Uri.encode(name)}&a=$avatar")
        if (!ssid.isNullOrEmpty()) sb.append("&s=").append(Uri.encode(ssid)).append("&k=").append(Uri.encode(pass ?: ""))
        return sb.toString()
    }

    /** Reads a scanned QR code, Web Connect URL, Radar beacon, or pasted link. */
    fun parse(raw: String): Link? = try {
        var trimmed = raw.trim().removePrefix("MWC_BEACON|").trim()
        if (trimmed.isNotEmpty() && !trimmed.contains("://") && Regex("^[0-9A-Za-z._-]+:\\d+/.*").matches(trimmed)) {
            trimmed = "http://" + trimmed
        }
        if (trimmed.isEmpty()) null else {
            val u = Uri.parse(trimmed)
            if (!u.isHierarchical) null
            else {
                val seg = u.pathSegments.filter { it.isNotBlank() }
                val h = u.host?.takeIf { it.isNotBlank() }
                val tok = seg.firstOrNull()?.takeIf { t -> t.length in 1..32 && t.all { it.isLetterOrDigit() || it == '-' || it == '_' } }
                val hasExplicitPort = u.port in 1..65535
                val port = if (hasExplicitPort) u.port else 80
                val scheme = u.scheme?.lowercase()
                val hasMwcFlag = u.getQueryParameter("mwc") == "1"
                if ((scheme != "http" && scheme != "https") || h == null || seg.size != 1 || tok == null || (!hasMwcFlag && !hasExplicitPort)) null
                else {
                    val av = u.getQueryParameter("a")?.toIntOrNull() ?: 0
                    Link(h, port, tok, u.getQueryParameter("s"), u.getQueryParameter("k"), u.getQueryParameter("n"), av)
                }
            }
        }
    } catch (_: Exception) { null }

    /** Called by the server while a file arrives. */
    fun incoming(id: String, name: String, done: Long, total: Long, finished: Boolean, ok: Boolean) {
        main.post {
            var x = xfers.firstOrNull { it.id == id }
            if (x == null) { x = Xfer(id, name, total, true); xfers.add(0, x) }
            else if (total > 0) x.total = total
            if (x.state == 1) return@post
            if (x.state != 0 && !finished) { x.state = 0; x.stop = false; x.restart() }
            x.done = done.coerceAtLeast(0L)
            if (finished) {
                x.state = if (ok) 1 else if (x.stop) 3 else 2
                if (ok) {
                    x.done = maxOf(x.done, x.total)
                    x.path = File(ShareHub.recvDir(), name).path
                    addStats(0L, x.total, 1L)
                }
                appCtx?.let { ShareHub.updateNotice(it, null) }
                onChange?.invoke()
            } else tick(name, x.percent())
        }
    }

    /** Sends files to the connected peer AND exposes them to Web Connect browsers. */
    fun send(items: List<ShareItem>) {
        if (items.isEmpty()) return
        // Mirror offered items into ShareHub so web/PC browsers can also download them
        for (it in items) {
            if (ShareHub.items.none { existing -> existing.name == it.name && existing.size == it.size }) {
                ShareHub.items.add(0, it)
            }
        }
        if (peer == null) {
            changed()
            return
        }
        val created = items.map { item ->
            val cleanName = item.name.substringAfterLast('/').substringAfterLast('\\').ifBlank { "file" }
            val x = Xfer(idSeq.incrementAndGet().toString(), cleanName, item.size, false)
            x.item = item
            x
        }
        main.post {
            for (x in created.asReversed()) xfers.add(0, x)
            onChange?.invoke()
        }
        for (x in created) run(x)
    }

    private fun run(x: Xfer) {
        val item = x.item ?: return
        sender.execute {
            val p = peer
            if (p == null || x.stop) { if (x.state == 0) x.state = if (x.stop) 3 else 2; changed(); return@execute }
            x.state = 0; x.restart(); changed()
            val ok = try {
                ShareClient.push(p.base, x.name, item.size, x.id, x.key, item.open, { x.stop || peer == null }) { d ->
                    x.done = d
                    tick(x.name, x.percent())
                }
            } catch (_: Exception) { false }
            x.state = if (ok) 1 else if (x.stop) 3 else 2
            if (ok) {
                x.done = x.total
                addStats(x.total, 0L, 1L)
            }
            appCtx?.let { ShareHub.updateNotice(it, null) }
            changed()
        }
    }

    fun stop(x: Xfer) {
        x.stop = true
        if (x.incoming) ShareHub.server?.cancel(x.id)
        changed()
    }

    fun resume(x: Xfer) {
        if (x.incoming || x.state == 0 || x.state == 1) return
        x.stop = false; x.state = 0; x.restart()
        run(x); changed()
    }

    // ---------- UDP Nearby Radar Discovery (Zero-QR one-tap peer connect on shared Wi-Fi) ----------

    fun startBeacon(payloadUrl: String) {
        beaconPayload = payloadUrl
        if (beaconRunning) return
        beaconRunning = true
        beaconThread = Thread {
            var sock: DatagramSocket? = null
            try {
                sock = DatagramSocket(RADAR_PORT).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 1000
                }
                val buf = ByteArray(1024)
                val bcast = InetAddress.getByName("255.255.255.255")
                var lastSent = 0L
                while (beaconRunning && peer == null) {
                    val now = System.currentTimeMillis()
                    if (now - lastSent >= 1200) {
                        lastSent = now
                        val bytes = ("MWC_BEACON|" + beaconPayload).toByteArray(Charsets.UTF_8)
                        runCatching { sock.send(DatagramPacket(bytes, bytes.size, bcast, RADAR_PORT)) }
                    }
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        sock.receive(pkt)
                        val msg = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                        if (msg == "MWC_WHO") {
                            val reply = ("MWC_BEACON|" + beaconPayload).toByteArray(Charsets.UTF_8)
                            sock.send(DatagramPacket(reply, reply.size, pkt.address, pkt.port))
                        }
                    } catch (_: Exception) {
                        // SoTimeout tick
                    }
                }
            } catch (_: Exception) {
                // UDP port busy or hotspot restriction: QR still works smoothly
            } finally {
                beaconRunning = false
                runCatching { sock?.close() }
            }
        }.apply { isDaemon = true; start() }
    }

    fun stopBeacon() {
        beaconRunning = false
        beaconThread = null
    }

    fun startRadar() {
        if (radarRunning) return
        radarRunning = true
        radarPeers.clear()
        radarThread = Thread {
            var sock: DatagramSocket? = null
            try {
                sock = DatagramSocket().apply {
                    broadcast = true
                    soTimeout = 900
                }
                val buf = ByteArray(2048)
                val bcast = InetAddress.getByName("255.255.255.255")
                var lastProbe = 0L
                while (radarRunning) {
                    val now = System.currentTimeMillis()
                    if (now - lastProbe >= 1100) {
                        lastProbe = now
                        val who = "MWC_WHO".toByteArray(Charsets.UTF_8)
                        runCatching { sock.send(DatagramPacket(who, who.size, bcast, RADAR_PORT)) }
                    }
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        sock.receive(pkt)
                        val msg = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                        if (msg.startsWith("MWC_BEACON|")) {
                            val rawUrl = msg.removePrefix("MWC_BEACON|")
                            val link = parse(rawUrl)
                            if (link != null && link.token != ShareHub.server?.token) {
                                val senderHost = pkt.address?.hostAddress ?: link.host
                                val fixedLink = Link(senderHost, link.port, link.token, link.ssid, link.pass, link.name, link.avatar)
                                val key = "${fixedLink.host}:${fixedLink.port}:${fixedLink.token}"
                                val existing = radarPeers.firstOrNull { it.key == key }
                                if (existing != null) existing.lastSeen = System.currentTimeMillis()
                                else {
                                    radarPeers.add(RadarPeer(key, fixedLink))
                                    main.post { onRadarChange?.invoke() }
                                }
                            }
                        }
                    } catch (_: Exception) {
                        // prune stale peers older than 5s
                        val cutoff = System.currentTimeMillis() - 5000L
                        if (radarPeers.removeAll { it.lastSeen < cutoff }) {
                            main.post { onRadarChange?.invoke() }
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                radarRunning = false
                runCatching { sock?.close() }
            }
        }.apply { isDaemon = true; start() }
    }

    fun stopRadar() {
        radarRunning = false
        radarThread = null
        radarPeers.clear()
    }
}
