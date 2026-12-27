package com.hallan.hotmanager

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

/**
 * V2Ray / Xray node storage, URI parser (vmess, vless, trojan, ss),
 * Xray JSON config generator, subscription fetcher, TCP ping tester,
 * and offline ZXing QR code encoder / gallery image decoder.
 */
object MwcV2RayConfig {

    private const val PREF_NODES = "mwcvpn_v2ray_nodes_v1"
    private const val PREF_ACTIVE_NODE = "mwcvpn_v2ray_active_id"
    private const val PREF_SUBS = "mwcvpn_v2ray_subs_v1"

    data class Node(
        val id: String,
        val remark: String,
        val protocol: String, // "VMESS", "VLESS", "TROJAN", "SS"
        val host: String,
        val port: Int,
        val uuidOrPass: String,
        val method: String = "auto",
        val network: String = "tcp", // tcp, ws, grpc, h2, httpupgrade
        val security: String = "none", // none, tls, reality
        val sni: String = "",
        val wsPath: String = "",
        val wsHost: String = "",
        val serviceName: String = "",
        val alpn: String = "",
        val fingerprint: String = "",
        val publicKey: String = "",
        val shortId: String = "",
        val spiderX: String = "",
        val flow: String = "",
        val alterId: Int = 0,
        val allowInsecure: Boolean = false,
        val rawUri: String = "",
        val subscription: String = "",
        val pingMs: Long = -1L,
        val addedAt: Long = System.currentTimeMillis()
    )

    data class Subscription(
        val id: String,
        val name: String,
        val url: String,
        val lastUpdated: Long = 0L,
        val nodeCount: Int = 0
    )

    // ---- Persistent Storage ----

    fun listNodes(c: Context): List<Node> {
        val raw = U.prefs(c).getString(PREF_NODES, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<Node>(arr.length())
            for (i in 0 until arr.length()) {
                out.add(nodeFromJson(arr.getJSONObject(i)))
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getActiveNodeId(c: Context): String? =
        U.prefs(c).getString(PREF_ACTIVE_NODE, null)

    fun setActiveNodeId(c: Context, id: String?) {
        U.prefs(c).edit().putString(PREF_ACTIVE_NODE, id).apply()
    }

    fun getActiveNode(c: Context): Node? {
        val list = listNodes(c)
        if (list.isEmpty()) return null
        val id = getActiveNodeId(c)
        return list.firstOrNull { it.id == id } ?: list[0]
    }

    fun saveNode(c: Context, node: Node, selectNow: Boolean = true): Node {
        val list = listNodes(c).toMutableList()
        val idx = list.indexOfFirst { it.id == node.id }
        if (idx >= 0) list[idx] = node else list.add(0, node)
        writeNodes(c, list)
        if (selectNow || getActiveNodeId(c) == null) setActiveNodeId(c, node.id)
        return node
    }

    fun saveNodesBulk(c: Context, nodes: List<Node>, replaceSub: String? = null): Int {
        if (nodes.isEmpty()) return 0
        val current = listNodes(c).toMutableList()
        if (!replaceSub.isNullOrBlank()) {
            current.removeAll { it.subscription == replaceSub }
        }
        val existingUris = current.map { it.rawUri }.toMutableSet()
        var added = 0
        for (n in nodes) {
            if (n.rawUri.isNotBlank() && n.rawUri in existingUris && replaceSub.isNullOrBlank()) continue
            current.add(0, n)
            if (n.rawUri.isNotBlank()) existingUris.add(n.rawUri)
            added++
        }
        writeNodes(c, current)
        if (getActiveNodeId(c) == null && current.isNotEmpty()) {
            setActiveNodeId(c, current[0].id)
        }
        return added
    }

    fun updateNodePing(c: Context, nodeId: String, pingMs: Long) {
        val list = listNodes(c).toMutableList()
        val idx = list.indexOfFirst { it.id == nodeId }
        if (idx >= 0) {
            list[idx] = list[idx].copy(pingMs = pingMs)
            writeNodes(c, list)
        }
    }

    fun deleteNode(c: Context, nodeId: String) {
        val list = listNodes(c).filterNot { it.id == nodeId }
        writeNodes(c, list)
        if (getActiveNodeId(c) == nodeId) {
            setActiveNodeId(c, list.firstOrNull()?.id)
        }
    }

    fun clearNodes(c: Context) {
        U.prefs(c).edit().remove(PREF_NODES).remove(PREF_ACTIVE_NODE).apply()
    }

    private fun writeNodes(c: Context, list: List<Node>) {
        val arr = JSONArray()
        list.take(300).forEach { arr.put(nodeToJson(it)) }
        U.prefs(c).edit().putString(PREF_NODES, arr.toString()).apply()
    }

    fun listSubscriptions(c: Context): List<Subscription> {
        val raw = U.prefs(c).getString(PREF_SUBS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<Subscription>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    Subscription(
                        id = o.optString("id"),
                        name = o.optString("name", "Subscription"),
                        url = o.optString("url"),
                        lastUpdated = o.optLong("lastUpdated", 0L),
                        nodeCount = o.optInt("nodeCount", 0)
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveSubscription(c: Context, sub: Subscription) {
        val list = listSubscriptions(c).toMutableList()
        val idx = list.indexOfFirst { it.id == sub.id || it.url == sub.url }
        if (idx >= 0) list[idx] = sub else list.add(0, sub)
        val arr = JSONArray()
        list.forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.id); put("name", s.name); put("url", s.url)
                put("lastUpdated", s.lastUpdated); put("nodeCount", s.nodeCount)
            })
        }
        U.prefs(c).edit().putString(PREF_SUBS, arr.toString()).apply()
    }

    fun deleteSubscription(c: Context, id: String) {
        val list = listSubscriptions(c).filterNot { it.id == id }
        val arr = JSONArray()
        list.forEach { s ->
            arr.put(JSONObject().apply {
                put("id", s.id); put("name", s.name); put("url", s.url)
                put("lastUpdated", s.lastUpdated); put("nodeCount", s.nodeCount)
            })
        }
        U.prefs(c).edit().putString(PREF_SUBS, arr.toString()).apply()
    }

    // ---- JSON serialization ----

    private fun nodeToJson(n: Node): JSONObject = JSONObject().apply {
        put("id", n.id)
        put("remark", n.remark)
        put("protocol", n.protocol)
        put("host", n.host)
        put("port", n.port)
        put("uuidOrPass", n.uuidOrPass)
        put("method", n.method)
        put("network", n.network)
        put("security", n.security)
        put("sni", n.sni)
        put("wsPath", n.wsPath)
        put("wsHost", n.wsHost)
        put("serviceName", n.serviceName)
        put("alpn", n.alpn)
        put("fingerprint", n.fingerprint)
        put("publicKey", n.publicKey)
        put("shortId", n.shortId)
        put("spiderX", n.spiderX)
        put("flow", n.flow)
        put("alterId", n.alterId)
        put("allowInsecure", n.allowInsecure)
        put("rawUri", n.rawUri)
        put("subscription", n.subscription)
        put("pingMs", n.pingMs)
        put("addedAt", n.addedAt)
    }

    private fun nodeFromJson(o: JSONObject): Node = Node(
        id = o.optString("id", "n_${System.nanoTime()}"),
        remark = o.optString("remark", "V2Ray Node"),
        protocol = o.optString("protocol", "VLESS"),
        host = o.optString("host", ""),
        port = o.optInt("port", 443),
        uuidOrPass = o.optString("uuidOrPass", ""),
        method = o.optString("method", "auto"),
        network = o.optString("network", "tcp"),
        security = o.optString("security", "none"),
        sni = o.optString("sni", ""),
        wsPath = o.optString("wsPath", ""),
        wsHost = o.optString("wsHost", ""),
        serviceName = o.optString("serviceName", ""),
        alpn = o.optString("alpn", ""),
        fingerprint = o.optString("fingerprint", ""),
        publicKey = o.optString("publicKey", ""),
        shortId = o.optString("shortId", ""),
        spiderX = o.optString("spiderX", ""),
        flow = o.optString("flow", ""),
        alterId = o.optInt("alterId", 0),
        allowInsecure = o.optBoolean("allowInsecure", false),
        rawUri = o.optString("rawUri", ""),
        subscription = o.optString("subscription", ""),
        pingMs = o.optLong("pingMs", -1L),
        addedAt = o.optLong("addedAt", System.currentTimeMillis())
    )

    // ---- URI Parsers ----

    fun parseMultiple(input: String, subscriptionName: String = ""): List<Node> {
        val text = input.trim()
        if (text.isEmpty()) return emptyList()
        val lines = if (containsScheme(text)) {
            text.lines()
        } else {
            // Try base64 decode (common subscription format)
            val decoded = tryDecodeBase64(text)
            if (decoded != null && containsScheme(decoded)) decoded.lines() else text.lines()
        }
        return lines.mapNotNull { parseUri(it.trim(), subscriptionName) }
    }

    private fun containsScheme(s: String): Boolean {
        val l = s.lowercase(Locale.US)
        return "vmess://" in l || "vless://" in l || "trojan://" in l || "ss://" in l || "dnstt://" in l || "sni://" in l || "udp://" in l
    }

    fun parseUri(raw: String, subscriptionName: String = ""): Node? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        val low = t.lowercase(Locale.US)
        return when {
            low.startsWith("vmess://") -> parseVmess(t, subscriptionName)
            low.startsWith("vless://") -> parseVless(t, subscriptionName)
            low.startsWith("trojan://") -> parseTrojan(t, subscriptionName)
            low.startsWith("ss://") -> parseShadowsocks(t, subscriptionName)
            low.startsWith("dnstt://") -> parseDnsttUri(t, subscriptionName)
            low.startsWith("sni://") -> parseSniUri(t, subscriptionName)
            low.startsWith("udp://") -> parseUdpUri(t, subscriptionName)
            else -> null
        }
    }

    private fun parseVmess(uri: String, sub: String): Node? {
        val b64 = uri.substring(8).trim()
        val jsonStr = tryDecodeBase64(b64) ?: return null
        return try {
            val o = JSONObject(jsonStr)
            val host = o.optString("add").trim()
            val port = o.optString("port").toIntOrNull() ?: o.optInt("port", 443)
            val id = o.optString("id").trim()
            if (host.isEmpty() || id.isEmpty() || port !in 1..65535) return null
            val ps = o.optString("ps").ifBlank { "$host:$port" }
            val net = o.optString("net", "tcp").lowercase(Locale.US).ifBlank { "tcp" }
            val tls = o.optString("tls", "").lowercase(Locale.US)
            Node(
                id = "vm_${System.nanoTime()}",
                remark = ps,
                protocol = "VMESS",
                host = host,
                port = port,
                uuidOrPass = id,
                method = o.optString("scy", "auto").ifBlank { "auto" },
                network = net,
                security = if (tls == "tls") "tls" else "none",
                sni = o.optString("sni").ifBlank { o.optString("host") },
                wsPath = o.optString("path"),
                wsHost = o.optString("host"),
                alpn = o.optString("alpn"),
                fingerprint = o.optString("fp"),
                alterId = o.optString("aid").toIntOrNull() ?: o.optInt("aid", 0),
                rawUri = uri,
                subscription = sub
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseVless(uri: String, sub: String): Node? {
        return try {
            val parsed = Uri.parse(uri)
            val uuid = parsed.userInfo?.trim().orEmpty()
            val host = parsed.host?.trim().orEmpty()
            val port = if (parsed.port > 0) parsed.port else 443
            if (uuid.isEmpty() || host.isEmpty()) return null
            val remark = urlDecode(parsed.fragment ?: "").ifBlank { "$host:$port" }
            val net = qp(parsed, "type", "tcp").lowercase(Locale.US)
            val sec = qp(parsed, "security", "none").lowercase(Locale.US)
            Node(
                id = "vl_${System.nanoTime()}",
                remark = remark,
                protocol = "VLESS",
                host = host,
                port = port,
                uuidOrPass = uuid,
                method = qp(parsed, "encryption", "none"),
                network = net,
                security = sec,
                sni = qp(parsed, "sni", ""),
                wsPath = urlDecode(qp(parsed, "path", "")),
                wsHost = qp(parsed, "host", ""),
                serviceName = qp(parsed, "serviceName", ""),
                alpn = urlDecode(qp(parsed, "alpn", "")),
                fingerprint = qp(parsed, "fp", ""),
                publicKey = qp(parsed, "pbk", ""),
                shortId = qp(parsed, "sid", ""),
                spiderX = urlDecode(qp(parsed, "spx", "")),
                flow = qp(parsed, "flow", ""),
                allowInsecure = qp(parsed, "allowInsecure", "0") == "1",
                rawUri = uri,
                subscription = sub
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseTrojan(uri: String, sub: String): Node? {
        return try {
            val parsed = Uri.parse(uri)
            val pass = urlDecode(parsed.userInfo ?: "").trim()
            val host = parsed.host?.trim().orEmpty()
            val port = if (parsed.port > 0) parsed.port else 443
            if (pass.isEmpty() || host.isEmpty()) return null
            val remark = urlDecode(parsed.fragment ?: "").ifBlank { "$host:$port" }
            Node(
                id = "tr_${System.nanoTime()}",
                remark = remark,
                protocol = "TROJAN",
                host = host,
                port = port,
                uuidOrPass = pass,
                network = qp(parsed, "type", "tcp").lowercase(Locale.US),
                security = qp(parsed, "security", "tls").lowercase(Locale.US),
                sni = qp(parsed, "sni", host),
                wsPath = urlDecode(qp(parsed, "path", "")),
                wsHost = qp(parsed, "host", ""),
                serviceName = qp(parsed, "serviceName", ""),
                alpn = urlDecode(qp(parsed, "alpn", "")),
                fingerprint = qp(parsed, "fp", ""),
                allowInsecure = qp(parsed, "allowInsecure", "0") == "1",
                rawUri = uri,
                subscription = sub
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseShadowsocks(uri: String, sub: String): Node? {
        return try {
            val withoutScheme = uri.substring(5)
            val fragIdx = withoutScheme.indexOf('#')
            val remark = if (fragIdx >= 0) urlDecode(withoutScheme.substring(fragIdx + 1)) else ""
            val main = if (fragIdx >= 0) withoutScheme.substring(0, fragIdx) else withoutScheme
            val clean = main.substringBefore("?")

            val userPart: String
            val hostPortPart: String
            if (clean.contains("@")) {
                val at = clean.lastIndexOf("@")
                val rawUser = clean.substring(0, at)
                userPart = if (rawUser.contains(":")) rawUser else (tryDecodeBase64(rawUser) ?: rawUser)
                hostPortPart = clean.substring(at + 1)
            } else {
                val decoded = tryDecodeBase64(clean) ?: return null
                val at = decoded.lastIndexOf("@")
                if (at <= 0) return null
                userPart = decoded.substring(0, at)
                hostPortPart = decoded.substring(at + 1)
            }

            val colonUser = userPart.indexOf(':')
            if (colonUser <= 0) return null
            val method = userPart.substring(0, colonUser).trim()
            val password = userPart.substring(colonUser + 1).trim()

            val lastColon = hostPortPart.lastIndexOf(':')
            if (lastColon <= 0) return null
            val host = hostPortPart.substring(0, lastColon).trim().trim('[', ']')
            val port = hostPortPart.substring(lastColon + 1).toIntOrNull() ?: return null
            if (host.isEmpty() || port !in 1..65535) return null

            Node(
                id = "ss_${System.nanoTime()}",
                remark = remark.ifBlank { "$host:$port" },
                protocol = "SS",
                host = host,
                port = port,
                uuidOrPass = password,
                method = method,
                network = "tcp",
                security = "none",
                rawUri = uri,
                subscription = sub
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseDnsttUri(uri: String, sub: String): Node? {
        return try {
            val u = Uri.parse(uri)
            val resolver = qp(u, "resolver", u.host ?: "1.1.1.1:53")
            val domain = qp(u, "domain", u.host ?: "")
            val pub = qp(u, "pubkey", "")
            val remark = urlDecode(u.fragment ?: "").ifBlank { "DNSTT · $domain" }
            if (domain.isBlank()) return null
            Node(
                id = "dnstt_${System.nanoTime()}",
                remark = remark,
                protocol = "DNSTT",
                host = resolver,
                port = 7000,
                uuidOrPass = pub,
                sni = domain,
                network = if (resolver.startsWith("https://")) "doh" else "udp",
                rawUri = uri,
                subscription = sub
            )
        } catch (_: Exception) { null }
    }

    private fun parseSniUri(uri: String, sub: String): Node? {
        return try {
            val u = Uri.parse(uri)
            val host = u.host?.trim().orEmpty()
            val port = if (u.port > 0) u.port else 443
            val sni = qp(u, "sni", host)
            val alpn = qp(u, "alpn", "http/1.1")
            val payload = urlDecode(qp(u, "payload", ""))
            val remark = urlDecode(u.fragment ?: "").ifBlank { "SNI · $sni" }
            if (host.isEmpty()) return null
            Node(
                id = "sni_${System.nanoTime()}",
                remark = remark,
                protocol = "SNI",
                host = host,
                port = port,
                uuidOrPass = u.userInfo ?: "",
                sni = sni,
                alpn = alpn,
                wsPath = payload,
                network = "tls",
                security = "tls",
                rawUri = uri,
                subscription = sub
            )
        } catch (_: Exception) { null }
    }

    private fun parseUdpUri(uri: String, sub: String): Node? {
        return try {
            val u = Uri.parse(uri)
            val host = u.host?.trim().orEmpty()
            val port = if (u.port > 0) u.port else 36712
            val obfs = qp(u, "obfs", "")
            val remark = urlDecode(u.fragment ?: "").ifBlank { "UDP · $host:$port" }
            if (host.isEmpty()) return null
            Node(
                id = "udp_${System.nanoTime()}",
                remark = remark,
                protocol = "UDP",
                host = host,
                port = port,
                uuidOrPass = u.userInfo ?: "",
                sni = obfs,
                network = "udp",
                rawUri = uri,
                subscription = sub
            )
        } catch (_: Exception) { null }
    }

    fun toShareUri(n: Node): String {
        if (n.rawUri.isNotBlank()) return n.rawUri
        return when (n.protocol) {
            "VMESS" -> {
                val o = JSONObject().apply {
                    put("v", "2"); put("ps", n.remark); put("add", n.host); put("port", n.port.toString())
                    put("id", n.uuidOrPass); put("aid", n.alterId.toString()); put("scy", n.method)
                    put("net", n.network); put("type", "none"); put("host", n.wsHost); put("path", n.wsPath)
                    put("tls", if (n.security == "tls") "tls" else ""); put("sni", n.sni)
                    put("alpn", n.alpn); put("fp", n.fingerprint)
                }
                "vmess://" + Base64.encodeToString(o.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            }
            "VLESS" -> {
                val q = mutableListOf("type=${n.network}", "security=${n.security}", "encryption=${n.method.ifBlank { "none" }}")
                if (n.sni.isNotBlank()) q.add("sni=${urlEncode(n.sni)}")
                if (n.wsPath.isNotBlank()) q.add("path=${urlEncode(n.wsPath)}")
                if (n.wsHost.isNotBlank()) q.add("host=${urlEncode(n.wsHost)}")
                if (n.serviceName.isNotBlank()) q.add("serviceName=${urlEncode(n.serviceName)}")
                if (n.fingerprint.isNotBlank()) q.add("fp=${urlEncode(n.fingerprint)}")
                if (n.publicKey.isNotBlank()) q.add("pbk=${urlEncode(n.publicKey)}")
                if (n.shortId.isNotBlank()) q.add("sid=${urlEncode(n.shortId)}")
                if (n.flow.isNotBlank()) q.add("flow=${urlEncode(n.flow)}")
                "vless://${n.uuidOrPass}@${n.host}:${n.port}?${q.joinToString("&")}#${urlEncode(n.remark)}"
            }
            "TROJAN" -> {
                val q = mutableListOf("type=${n.network}", "security=${n.security.ifBlank { "tls" }}")
                if (n.sni.isNotBlank()) q.add("sni=${urlEncode(n.sni)}")
                if (n.wsPath.isNotBlank()) q.add("path=${urlEncode(n.wsPath)}")
                if (n.wsHost.isNotBlank()) q.add("host=${urlEncode(n.wsHost)}")
                "trojan://${urlEncode(n.uuidOrPass)}@${n.host}:${n.port}?${q.joinToString("&")}#${urlEncode(n.remark)}"
            }
            else -> {
                val creds = Base64.encodeToString("${n.method}:${n.uuidOrPass}".toByteArray(Charsets.UTF_8), Base64.NO_WRAP or Base64.URL_SAFE)
                "ss://$creds@${n.host}:${n.port}#${urlEncode(n.remark)}"
            }
        }
    }

    // ---- Xray-core JSON Config Generator ----

    fun buildXrayJson(
        node: Node,
        dnsServerIp: String = "1.1.1.1",
        socksPort: Int = 10808,
        httpPort: Int = 10809,
        secondaryDnsIp: String = "8.8.8.8",
        sniOverride: String = "",
        udpEnabled: Boolean = true
    ): String {
        val outbound = when (node.protocol) {
            "VMESS" -> JSONObject().apply {
                put("tag", "proxy")
                put("protocol", "vmess")
                put("settings", JSONObject().apply {
                    put("vnext", JSONArray().put(JSONObject().apply {
                        put("address", node.host)
                        put("port", node.port)
                        put("users", JSONArray().put(JSONObject().apply {
                            put("id", node.uuidOrPass)
                            put("alterId", node.alterId)
                            put("security", node.method.ifBlank { "auto" })
                        }))
                    }))
                })
                put("streamSettings", buildStreamSettings(node, sniOverride))
            }
            "VLESS" -> JSONObject().apply {
                put("tag", "proxy")
                put("protocol", "vless")
                put("settings", JSONObject().apply {
                    put("vnext", JSONArray().put(JSONObject().apply {
                        put("address", node.host)
                        put("port", node.port)
                        put("users", JSONArray().put(JSONObject().apply {
                            put("id", node.uuidOrPass)
                            put("encryption", node.method.ifBlank { "none" })
                            if (node.flow.isNotBlank()) put("flow", node.flow)
                        }))
                    }))
                })
                put("streamSettings", buildStreamSettings(node, sniOverride))
            }
            "TROJAN" -> JSONObject().apply {
                put("tag", "proxy")
                put("protocol", "trojan")
                put("settings", JSONObject().apply {
                    put("servers", JSONArray().put(JSONObject().apply {
                        put("address", node.host)
                        put("port", node.port)
                        put("password", node.uuidOrPass)
                    }))
                })
                put("streamSettings", buildStreamSettings(node, sniOverride))
            }
            else -> JSONObject().apply {
                put("tag", "proxy")
                put("protocol", "shadowsocks")
                put("settings", JSONObject().apply {
                    put("address", node.host)
                    put("port", node.port)
                    put("method", node.method.ifBlank { "aes-256-gcm" })
                    put("password", node.uuidOrPass)
                })
                put(
                    "streamSettings",
                    if (node.network != "tcp" || node.security != "none") {
                        buildStreamSettings(node, sniOverride)
                    } else {
                        JSONObject().apply { put("network", "tcp") }
                    }
                )
            }
        }

        val root = JSONObject().apply {
            put("log", JSONObject().apply { put("loglevel", "warning") })
            put("dns", JSONObject().apply {
                put("servers", JSONArray().put(dnsServerIp).put(secondaryDnsIp.ifBlank { "8.8.8.8" }))
            })
            put("inbounds", JSONArray()
                .put(JSONObject().apply {
                    put("tag", "socks")
                    put("port", socksPort)
                    put("listen", "127.0.0.1")
                    put("protocol", "socks")
                    put("settings", JSONObject().apply {
                        put("auth", "noauth"); put("udp", udpEnabled)
                    })
                    put("sniffing", JSONObject().apply {
                        put("enabled", true)
                        put("destOverride", JSONArray().put("http").put("tls"))
                    })
                })
                .put(JSONObject().apply {
                    put("tag", "http")
                    put("port", httpPort)
                    put("listen", "127.0.0.1")
                    put("protocol", "http")
                    put("settings", JSONObject().apply { put("allowTransparent", false) })
                })
            )
            put("outbounds", JSONArray()
                .put(outbound)
                .put(JSONObject().apply { put("tag", "direct"); put("protocol", "freedom") })
                .put(JSONObject().apply { put("tag", "block"); put("protocol", "blackhole") })
            )
            put("routing", JSONObject().apply {
                put("domainStrategy", "AsIs")
                put("rules", JSONArray().put(JSONObject().apply {
                    put("type", "field")
                    put("ip", JSONArray().put("127.0.0.0/8").put("10.0.0.0/8").put("172.16.0.0/12").put("192.168.0.0/16"))
                    put("outboundTag", "direct")
                }))
            })
        }
        return root.toString(2)
    }

    private fun buildStreamSettings(node: Node, sniOverride: String = ""): JSONObject = JSONObject().apply {
        val effSni = sniOverride.trim().ifBlank { node.sni }
        val net = node.network.ifBlank { "tcp" }
        put("network", net)
        if (node.security == "tls") {
            put("security", "tls")
            put("tlsSettings", JSONObject().apply {
                if (effSni.isNotBlank()) put("serverName", effSni)
                if (node.allowInsecure) put("allowInsecure", true)
                if (node.fingerprint.isNotBlank()) put("fingerprint", node.fingerprint)
                if (node.alpn.isNotBlank()) {
                    val arr = JSONArray()
                    node.alpn.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { arr.put(it) }
                    put("alpn", arr)
                }
            })
        } else if (node.security == "reality") {
            put("security", "reality")
            put("realitySettings", JSONObject().apply {
                if (effSni.isNotBlank()) put("serverName", effSni)
                if (node.fingerprint.isNotBlank()) put("fingerprint", node.fingerprint) else put("fingerprint", "chrome")
                if (node.publicKey.isNotBlank()) put("publicKey", node.publicKey)
                if (node.shortId.isNotBlank()) put("shortId", node.shortId)
                if (node.spiderX.isNotBlank()) put("spiderX", node.spiderX)
            })
        } else {
            put("security", "none")
        }

        when (net) {
            "ws" -> put("wsSettings", JSONObject().apply {
                put("path", node.wsPath.ifBlank { "/" })
                val effHost = sniOverride.trim().ifBlank { node.wsHost }
                if (effHost.isNotBlank()) {
                    put("headers", JSONObject().apply { put("Host", effHost) })
                }
            })
            "grpc" -> put("grpcSettings", JSONObject().apply {
                put("serviceName", node.serviceName)
            })
            "httpupgrade" -> put("httpupgradeSettings", JSONObject().apply {
                put("path", node.wsPath.ifBlank { "/" })
                if (node.wsHost.isNotBlank()) put("host", node.wsHost)
            })
            "h2", "http" -> put("httpSettings", JSONObject().apply {
                put("path", node.wsPath.ifBlank { "/" })
                if (node.wsHost.isNotBlank()) put("host", JSONArray().put(node.wsHost))
            })
        }
    }

    // ---- Xray-core Schema Normalization & Cross-Version Fallback ----

    fun normalizeOutboundShadowsocks(configJson: String): String {
        return try {
            val root = JSONObject(configJson)
            val outbounds = root.optJSONArray("outbounds") ?: return configJson
            var changed = false
            for (i in 0 until outbounds.length()) {
                val ob = outbounds.optJSONObject(i) ?: continue
                if (!ob.optString("protocol").equals("shadowsocks", ignoreCase = true)) continue
                val settings = ob.optJSONObject("settings") ?: continue
                val servers = settings.optJSONArray("servers") ?: continue
                val first = servers.optJSONObject(0) ?: continue
                val flat = JSONObject()
                val keys = first.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    flat.put(k, first.get(k))
                }
                if (settings.has("uot") && !flat.has("uot")) {
                    flat.put("uot", settings.optBoolean("uot"))
                }
                ob.put("settings", flat)
                changed = true
            }
            if (changed) root.toString(2) else configJson
        } catch (_: Exception) {
            configJson
        }
    }

    fun adaptConfigForCoreError(configJson: String, errorMsg: String): String? {
        val low = errorMsg.lowercase(Locale.US)
        return try {
            val root = JSONObject(configJson)
            val outbounds = root.optJSONArray("outbounds") ?: return null
            var changed = false

            val serversRemoved = ("settings.servers" in low && ("removed" in low || "flat" in low))
            val vnextRemoved = ("settings.vnext" in low && ("removed" in low || "flat" in low))
            val allowInsecureRemoved = ("allowinsecure" in low && "removed" in low)
            val flatSsRejected = (
                "shadowsocks" in low &&
                    ("unknown field" in low || "no server" in low || "empty server" in low ||
                        ("servers" in low && "removed" !in low && "migrated" !in low))
            )

            for (i in 0 until outbounds.length()) {
                val ob = outbounds.optJSONObject(i) ?: continue
                val proto = ob.optString("protocol").lowercase(Locale.US)
                val settings = ob.optJSONObject("settings")

                if (serversRemoved && settings != null && settings.has("servers")) {
                    val first = settings.optJSONArray("servers")?.optJSONObject(0)
                    if (first != null) {
                        val flat = JSONObject()
                        val keys = first.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            flat.put(k, first.get(k))
                        }
                        if (settings.has("uot") && !flat.has("uot")) {
                            flat.put("uot", settings.optBoolean("uot"))
                        }
                        ob.put("settings", flat)
                        changed = true
                    }
                }

                if (vnextRemoved && settings != null && settings.has("vnext")) {
                    val first = settings.optJSONArray("vnext")?.optJSONObject(0)
                    if (first != null) {
                        val flat = JSONObject()
                        if (first.has("address")) flat.put("address", first.get("address"))
                        if (first.has("port")) flat.put("port", first.get("port"))
                        val firstUser = first.optJSONArray("users")?.optJSONObject(0)
                        if (firstUser != null) {
                            val uKeys = firstUser.keys()
                            while (uKeys.hasNext()) {
                                val k = uKeys.next()
                                flat.put(k, firstUser.get(k))
                            }
                        }
                        ob.put("settings", flat)
                        changed = true
                    }
                }

                if (flatSsRejected && proto == "shadowsocks" && settings != null && !settings.has("servers") && settings.has("address")) {
                    val srv = JSONObject()
                    val keys = settings.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        srv.put(k, settings.get(k))
                    }
                    ob.put("settings", JSONObject().put("servers", JSONArray().put(srv)))
                    changed = true
                }

                if (allowInsecureRemoved) {
                    val tls = ob.optJSONObject("streamSettings")?.optJSONObject("tlsSettings")
                    if (tls != null && tls.has("allowInsecure")) {
                        tls.remove("allowInsecure")
                        changed = true
                    }
                }
            }

            if (changed) root.toString(2) else null
        } catch (_: Exception) {
            null
        }
    }

    // ---- Subscription Fetch & TCP Ping ----

    fun fetchSubscription(url: String, subName: String): Result<List<Node>> {
        return try {
            val conn = (URL(url.trim()).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", "MWCvpn/1.0 v2rayNG")
            }
            val code = conn.responseCode
            if (code !in 200..299) return Result.failure(IllegalStateException("HTTP $code"))
            val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            conn.disconnect()
            val nodes = parseMultiple(body, subName)
            if (nodes.isEmpty()) Result.failure(IllegalStateException("No valid V2Ray nodes found in subscription"))
            else Result.success(nodes)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun tcpPing(host: String, port: Int, timeoutMs: Int = 3500): Long {
        val start = System.currentTimeMillis()
        var sock: Socket? = null
        return try {
            sock = Socket()
            sock.connect(InetSocketAddress(host, port), timeoutMs)
            (System.currentTimeMillis() - start).coerceAtLeast(1L)
        } catch (_: Exception) {
            -1L
        } finally {
            runCatching { sock?.close() }
        }
    }

    // ---- Offline ZXing QR Code Encode / Save / Image Decode ----

    fun generateQrBitmap(content: String, sizePx: Int = 640): Bitmap? {
        return try {
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
            val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val pixels = IntArray(sizePx * sizePx)
            for (y in 0 until sizePx) {
                val row = y * sizePx
                for (x in 0 until sizePx) {
                    pixels[row + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            bmp.setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
            bmp
        } catch (_: Exception) {
            null
        }
    }

    fun saveQrToGallery(c: Context, bmp: Bitmap, fileNameBase: String): Result<String> {
        val safeName = fileNameBase.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(40).ifBlank { "mwcvpn_qr" }
        val fileName = "${safeName}_${System.currentTimeMillis()}.png"
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val vals = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/MWCvpn")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = c.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, vals)
                    ?: return Result.failure(IllegalStateException("Could not create MediaStore image"))
                c.contentResolver.openOutputStream(uri)?.use { out ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                vals.clear()
                vals.put(MediaStore.Images.Media.IS_PENDING, 0)
                c.contentResolver.update(uri, vals, null, null)
                Result.success("Pictures/MWCvpn/$fileName")
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "MWCvpn").apply { mkdirs() }
                val outFile = File(dir, fileName)
                FileOutputStream(outFile).use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
                MediaScannerConnection.scanFile(c, arrayOf(outFile.path), arrayOf("image/png"), null)
                Result.success(outFile.path)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun decodeQrFromUri(c: Context, uri: Uri): Result<String> {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            val maxDim = maxOf(opts.outWidth, opts.outHeight)
            var sample = 1
            while (maxDim / sample > 1280) sample *= 2

            val loadOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = c.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, loadOpts)
            } ?: return Result.failure(IllegalStateException("Could not read selected image"))

            val w = bmp.width
            val h = bmp.height
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            bmp.recycle()

            val source = RGBLuminanceSource(w, h, pixels)
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            val hints = mapOf(
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)
            )
            val result = MultiFormatReader().decode(bitmap, hints)
            val text = result.text?.trim().orEmpty()
            if (text.isEmpty()) Result.failure(IllegalStateException("QR code is empty"))
            else Result.success(text)
        } catch (e: Exception) {
            Result.failure(IllegalStateException("No readable QR code found in this image"))
        }
    }

    // ---- Helpers ----

    private fun qp(uri: Uri, key: String, fallback: String): String =
        try { uri.getQueryParameter(key)?.ifBlank { fallback } ?: fallback } catch (_: Exception) { fallback }

    private fun urlDecode(s: String): String =
        try { URLDecoder.decode(s, "UTF-8") } catch (_: Exception) { s }

    private fun urlEncode(s: String): String =
        try { URLEncoder.encode(s, "UTF-8") } catch (_: Exception) { s }

    private fun tryDecodeBase64(input: String): String? {
        val clean = input.replace("\n", "").replace("\r", "").replace(" ", "").trim()
        val padded = when (clean.length % 4) {
            2 -> "$clean=="
            3 -> "$clean="
            else -> clean
        }
        return try {
            String(Base64.decode(padded, Base64.DEFAULT), Charsets.UTF_8)
        } catch (_: Exception) {
            try {
                String(Base64.decode(padded, Base64.URL_SAFE or Base64.NO_WRAP), Charsets.UTF_8)
            } catch (_: Exception) {
                null
            }
        }
    }
}
