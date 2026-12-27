package com.hallan.hotmanager

import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Talks to the other phone's MWC SHARE server: hello handshake, resume offset check, and fast streaming upload. */
object ShareClient {
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Tells the phone that showed the QR / Radar beacon how to reach this phone. Returns PeerName or null. */
    fun hello(base: String, myName: String, myPort: Int, myToken: String, myAvatar: Int = 0): PeerHello? {
        var c: HttpURLConnection? = null
        return try {
            c = URL("$base/hello?port=$myPort&token=${enc(myToken)}&name=${enc(myName)}&avatar=$myAvatar").openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.connectTimeout = 4500; c.readTimeout = 6000
            c.doOutput = true; c.setFixedLengthStreamingMode(0)
            c.outputStream.close()
            if (c.responseCode == 200) {
                val raw = c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }.trim()
                val parts = raw.split('\t')
                val n = parts.firstOrNull()?.ifEmpty { "Phone" } ?: "Phone"
                val av = parts.getOrNull(1)?.toIntOrNull() ?: 0
                PeerHello(n, av)
            } else null
        } catch (_: Exception) { null } finally { runCatching { c?.disconnect() } }
    }

    class PeerHello(val name: String, val avatar: Int)

    /** How many bytes of this file the other phone already has from an earlier try. */
    fun have(base: String, name: String, key: String): Long {
        var c: HttpURLConnection? = null
        return try {
            c = URL("$base/have?name=${enc(name)}&key=${enc(key)}").openConnection() as HttpURLConnection
            c.connectTimeout = 4000; c.readTimeout = 6000
            if (c.responseCode == 200) c.inputStream.use { it.readBytes().toString(Charsets.UTF_8).trim().toLongOrNull() ?: 0L } else 0L
        } catch (_: Exception) { 0L } finally { runCatching { c?.disconnect() } }
    }

    /**
     * Sends one file at high throughput (128 KB chunks), continuing from what the other phone already has.
     */
    fun push(
        base: String,
        name: String,
        size: Long,
        id: String,
        key: String,
        open: () -> InputStream,
        cancelled: () -> Boolean = { false },
        progress: (Long) -> Unit
    ): Boolean {
        if (size < 0) return false
        var off = have(base, name, key)
        if (off >= size) off = 0
        var c: HttpURLConnection? = null
        return try {
            c = URL("$base/up?name=${enc(name)}&id=${enc(id)}&key=${enc(key)}&offset=$off&total=$size").openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.connectTimeout = 8000; c.readTimeout = 120_000
            c.doOutput = true; c.setFixedLengthStreamingMode(size - off)
            c.outputStream.use { o ->
                open().use { i ->
                    var skip = off
                    while (skip > 0) {
                        val n = i.skip(skip)
                        if (n <= 0) throw java.io.IOException("cannot seek")
                        skip -= n
                    }
                    val buf = ByteArray(128 * 1024)
                    var total = off
                    progress(total)
                    while (true) {
                        if (cancelled()) throw java.io.IOException("stopped")
                        val n = i.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        total += n
                        progress(total)
                    }
                    o.flush()
                }
            }
            c.responseCode == 200
        } catch (_: Exception) { false } finally { runCatching { c?.disconnect() } }
    }
}
