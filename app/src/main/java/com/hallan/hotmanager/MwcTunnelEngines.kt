package com.hallan.hotmanager

import android.content.Context
import android.net.VpnService
import android.os.Build
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Collections
import java.util.concurrent.Executors
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * DNSTT (DNS Tunnel) runtime manager.
 * Runs `libdnstt.so` (if placed in app/src/main/jniLibs/<abi>/libdnstt.so) listening on
 * 127.0.0.1:7000, or supports DoH/UDP resolver reachability checks.
 */
class MwcDnsttTunnel(private val ctx: Context) {

    companion object {
        const val LOCAL_DNSTT_PORT = 7000
    }

    private var proc: Process? = null

    fun hasBinary(): Boolean =
        File(ctx.applicationInfo.nativeLibraryDir, "libdnstt.so").exists()

    fun start(resolver: String, domain: String, pubkeyHex: String, useDoh: Boolean, localPort: Int = LOCAL_DNSTT_PORT) {
        val bin = File(ctx.applicationInfo.nativeLibraryDir, "libdnstt.so")
        if (!bin.exists()) {
            throw IOException(
                "libdnstt.so not found in jniLibs/<abi>/. Place the dnstt-client binary as app/src/main/jniLibs/<abi>/libdnstt.so and rebuild, or use SNI / V2Ray / DNS Shield."
            )
        }
        val cleanDomain = domain.trim()
        val cleanPub = pubkeyHex.trim()
        val cleanRes = resolver.trim()
        if (cleanDomain.isEmpty() || cleanPub.isEmpty() || cleanRes.isEmpty()) {
            throw IOException("DNSTT requires Resolver, Domain, and Public Key")
        }

        val keyFile = File(ctx.filesDir, "mwcvpn_dnstt.pub").apply { writeText(cleanPub) }
        val transportFlag = if (useDoh) "-doh" else "-udp"
        val resArg = if (!useDoh && !cleanRes.contains(":")) "$cleanRes:53" else cleanRes

        MwcVpnEngine.addLog("DNSTT", "INFO", "Starting dnstt ($transportFlag $resArg, domain=$cleanDomain -> 127.0.0.1:$localPort)")
        val p = ProcessBuilder(
            bin.path,
            transportFlag, resArg,
            "-pubkey-file", keyFile.path,
            cleanDomain,
            "127.0.0.1:$localPort"
        ).redirectErrorStream(true).start()
        proc = p

        val logs = Collections.synchronizedList(mutableListOf<String>())
        Thread({
            runCatching {
                p.inputStream.bufferedReader().forEachLine { line ->
                    if (logs.size < 20) logs.add(line)
                    MwcVpnEngine.addLog("DNSTT", "INFO", line)
                }
            }
        }, "mwcvpn-dnstt-log").start()

        val deadline = System.currentTimeMillis() + 10_000L
        while (System.currentTimeMillis() < deadline) {
            try {
                Socket().use { it.connect(InetSocketAddress("127.0.0.1", localPort), 300) }
                MwcVpnEngine.addLog("DNSTT", "INFO", "DNSTT tunnel listening on 127.0.0.1:$localPort")
                return
            } catch (_: Exception) {
                if (!alive(p)) {
                    val detail = logs.joinToString(" | ").ifEmpty { "check domain, pubkey & resolver" }
                    throw IOException("DNSTT exited: $detail")
                }
                Thread.sleep(250)
            }
        }
        throw IOException("DNSTT did not open 127.0.0.1:$localPort within 10s")
    }

    private fun alive(p: Process): Boolean = try {
        p.exitValue()
        false
    } catch (_: IllegalThreadStateException) {
        true
    }

    fun stop() {
        runCatching { proc?.destroy() }
        proc = null
    }
}

/**
 * Built-in pure-Kotlin TLS SNI Bug-Host & Payload Proxy Tunnel.
 * Requires NO external binary: opens 127.0.0.1:10811 and forwards connections over TLS
 * with custom SNIHostName + ALPN + expandable HTTP payload ([host], [port], [sni], [crlf]).
 */
class MwcSniTunnel(private val vpn: VpnService) {

    companion object {
        const val LOCAL_SNI_PORT = 10811
    }

    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    private val activeSockets = Collections.synchronizedSet(mutableSetOf<Socket>())
    @Volatile private var running = false

    fun isRunning(): Boolean = running && server?.isClosed == false

    fun start(
        remoteHost: String,
        remotePort: Int,
        sniHost: String,
        alpnCsv: String = "",
        payloadTemplate: String = "",
        allowInsecure: Boolean = true,
        localPort: Int = LOCAL_SNI_PORT
    ) {
        val host = remoteHost.trim()
        if (host.isEmpty() || remotePort !in 1..65535) {
            throw IOException("Invalid SNI remote server: $remoteHost:$remotePort")
        }
        val effectiveSni = sniHost.trim().ifEmpty { host }
        val srv = ServerSocket(localPort, 64, InetAddress.getByName("127.0.0.1"))
        server = srv
        running = true

        val factory = createSslFactory(allowInsecure)
        val alpnList = alpnCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }

        MwcVpnEngine.addLog(
            "SNI Tunnel",
            "INFO",
            "Listening on 127.0.0.1:$localPort -> $host:$remotePort (SNI=$effectiveSni)"
        )

        pool.execute {
            while (running) {
                val client = try {
                    srv.accept()
                } catch (_: Exception) {
                    break
                }
                activeSockets.add(client)
                pool.execute {
                    handleClient(client, host, remotePort, effectiveSni, factory, alpnList, payloadTemplate)
                }
            }
        }
    }

    private fun handleClient(
        client: Socket,
        remoteHost: String,
        remotePort: Int,
        sniHost: String,
        factory: SSLSocketFactory,
        alpnList: List<String>,
        payloadTemplate: String
    ) {
        var ssl: SSLSocket? = null
        try {
            val raw = Socket()
            runCatching { vpn.protect(raw) }
            raw.connect(InetSocketAddress(remoteHost, remotePort), 12_000)

            val tls = factory.createSocket(raw, sniHost, remotePort, true) as SSLSocket
            ssl = tls
            activeSockets.add(tls)

            if (Build.VERSION.SDK_INT >= 24) {
                val params = tls.sslParameters
                Api24Sni.setSni(params, sniHost)
                if (Build.VERSION.SDK_INT >= 29 && alpnList.isNotEmpty()) {
                    params.applicationProtocols = alpnList.toTypedArray()
                }
                tls.sslParameters = params
            } else {
                runCatching { tls.javaClass.getMethod("setHostname", String::class.java).invoke(tls, sniHost) }
            }
            tls.soTimeout = 0
            tls.startHandshake()

            if (payloadTemplate.isNotBlank()) {
                val expanded = expandPayload(payloadTemplate, remoteHost, remotePort, sniHost)
                tls.outputStream.write(expanded.toByteArray(Charsets.ISO_8859_1))
                tls.outputStream.flush()
            }

            val t1 = Thread { pipe(client.getInputStream(), tls.outputStream) }
            val t2 = Thread { pipe(tls.inputStream, client.getOutputStream()) }
            t1.start()
            t2.start()
            t1.join()
            t2.join()
        } catch (e: Exception) {
            MwcVpnEngine.addLog("SNI Tunnel", "INFO", "Stream closed ($sniHost): ${e.message ?: "eof"}")
        } finally {
            runCatching { client.close() }
            runCatching { ssl?.close() }
            activeSockets.remove(client)
            ssl?.let { activeSockets.remove(it) }
        }
    }

    private fun expandPayload(template: String, host: String, port: Int, sni: String): String =
        template
            .replace("[host]", host)
            .replace("[port]", port.toString())
            .replace("[sni]", sni)
            .replace("[crlf]", "\r\n")
            .replace("[lf]", "\n")
            .replace("[cr]", "\r")
            .replace("\\r\\n", "\r\n")
            .replace("\\n", "\n")

    private fun pipe(input: InputStream, output: OutputStream) {
        val buf = ByteArray(16384)
        try {
            while (running) {
                val n = input.read(buf)
                if (n <= 0) break
                output.write(buf, 0, n)
                output.flush()
                MwcVpnEngine.bytesIn.addAndGet(n.toLong())
            }
        } catch (_: Exception) {
        }
    }

    private fun createSslFactory(allowInsecure: Boolean): SSLSocketFactory {
        if (!allowInsecure) return SSLSocketFactory.getDefault() as SSLSocketFactory
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        return SSLContext.getInstance("TLS").apply {
            init(null, trustAll, SecureRandom())
        }.socketFactory
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
        synchronized(activeSockets) {
            activeSockets.forEach { s -> runCatching { s.close() } }
            activeSockets.clear()
        }
        runCatching { pool.shutdownNow() }
    }

    private object Api24Sni {
        fun setSni(params: SSLParameters, sniHost: String) {
            if (Build.VERSION.SDK_INT >= 24) {
                params.serverNames = listOf(SNIHostName(sniHost))
            }
        }
    }
}

/**
 * Built-in UDP Tunnel Engine for MWCvpn.
 * Supports:
 *  - Pure-Kotlin UDP-over-UDP relay & packet forwarder (no extra binary required) for forwarding
 *    local TUN/app UDP datagrams cleanly over `protect()`-ed sockets to a target UDP server
 *    or Hysteria/Custom UDP endpoint, plus optional `libhysteria.so` / `libudpgw.so` if present.
 */
class MwcUdpTunnel(private val vpn: VpnService) {

    companion object {
        const val LOCAL_UDP_PORT = 10813
    }

    private var localSocket: DatagramSocket? = null
    private var upstreamSocket: DatagramSocket? = null
    private var proc: Process? = null
    private var relayThread: Thread? = null
    private var returnThread: Thread? = null
    @Volatile private var running = false

    fun hasHysteriaBinary(ctx: Context): Boolean =
        File(ctx.applicationInfo.nativeLibraryDir, "libhysteria.so").exists()

    fun hasUdpgwBinary(ctx: Context): Boolean =
        File(ctx.applicationInfo.nativeLibraryDir, "libudpgw.so").exists()

    fun startRelay(remoteHost: String, remotePort: Int, localPort: Int = LOCAL_UDP_PORT) {
        stop()
        val host = remoteHost.trim()
        if (host.isEmpty() || remotePort !in 1..65535) {
            throw IOException("Invalid UDP tunnel server: $remoteHost:$remotePort")
        }

        val remoteAddr = InetAddress.getByName(host)
        val local = DatagramSocket(localPort, InetAddress.getByName("127.0.0.1"))
        val upstream = DatagramSocket()
        if (!vpn.protect(upstream)) {
            runCatching { local.close() }
            runCatching { upstream.close() }
            throw IOException("Could not protect UDP socket from VPN loop")
        }
        localSocket = local
        upstreamSocket = upstream
        running = true

        @Volatile var lastClientAddr: InetAddress? = null
        @Volatile var lastClientPort = 0

        MwcVpnEngine.addLog("UDP Tunnel", "INFO", "UDP relay 127.0.0.1:$localPort <-> $host:$remotePort active")

        relayThread = Thread({
            val buf = ByteArray(4096)
            while (running) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    local.receive(pkt)
                    lastClientAddr = pkt.address
                    lastClientPort = pkt.port
                    val fwd = DatagramPacket(pkt.data, pkt.length, remoteAddr, remotePort)
                    upstream.send(fwd)
                    MwcVpnEngine.bytesOut.addAndGet(pkt.length.toLong())
                } catch (_: Exception) {
                    if (!running) break
                }
            }
        }, "mwcvpn-udp-out").apply { start() }

        returnThread = Thread({
            val buf = ByteArray(4096)
            while (running) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    upstream.receive(pkt)
                    val ca = lastClientAddr
                    val cp = lastClientPort
                    if (ca != null && cp > 0) {
                        local.send(DatagramPacket(pkt.data, pkt.length, ca, cp))
                        MwcVpnEngine.bytesIn.addAndGet(pkt.length.toLong())
                    }
                } catch (_: Exception) {
                    if (!running) break
                }
            }
        }, "mwcvpn-udp-in").apply { start() }
    }

    /**
     * Tests UDP reachability/DNS-over-UDP to a remote host or DNS port using a protected socket.
     */
    fun probeUdp(host: String, port: Int, timeoutMs: Int = 2500): Long {
        var sock: DatagramSocket? = null
        val t0 = System.currentTimeMillis()
        return try {
            val addr = InetAddress.getByName(host.trim())
            sock = DatagramSocket()
            runCatching { vpn.protect(sock) }
            sock.soTimeout = timeoutMs
            // Standard minimal DNS query payload for port 53, or keepalive probe for custom UDP ports
            val payload = if (port == 53) {
                byteArrayOf(
                    0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                    0x01, 'a'.code.toByte(), 0x0c,
                    'r'.code.toByte(), 'o'.code.toByte(), 'o'.code.toByte(), 't'.code.toByte(), '-',
                    's'.code.toByte(), 'e'.code.toByte(), 'r'.code.toByte(), 'v'.code.toByte(), 'e'.code.toByte(),
                    'r'.code.toByte(), 's'.code.toByte(), 0x03,
                    'n'.code.toByte(), 'e'.code.toByte(), 't'.code.toByte(), 0x00,
                    0x00, 0x01, 0x00, 0x01
                )
            } else {
                "MWCVPN_UDP_PROBE".toByteArray(Charsets.UTF_8)
            }
            sock.send(DatagramPacket(payload, payload.size, addr, port))
            val recv = ByteArray(1024)
            sock.receive(DatagramPacket(recv, recv.size))
            (System.currentTimeMillis() - t0).coerceAtLeast(1L)
        } catch (_: Exception) {
            -1L
        } finally {
            runCatching { sock?.close() }
        }
    }

    fun stop() {
        running = false
        runCatching { localSocket?.close() }
        runCatching { upstreamSocket?.close() }
        localSocket = null
        upstreamSocket = null
        runCatching { proc?.destroy() }
        proc = null
        runCatching { relayThread?.interrupt() }
        runCatching { returnThread?.interrupt() }
        relayThread = null
        returnThread = null
    }
}
