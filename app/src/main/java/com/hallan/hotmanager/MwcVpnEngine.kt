package com.hallan.hotmanager

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Shared configuration, built-in ad/tracker DNS blocklist, saved external VPN configs,
 * live speed meter telemetry, and session logs for MWCvpn (V2Ray Core + No-VPS modes).
 */
object MwcVpnEngine {

    enum class Mode(val id: String, val label: String, val subtitle: String) {
        V2RAY_CORE(
            "v2ray",
            "V2Ray Core",
            "VMess · VLESS · Trojan · Shadowsocks"
        ),
        DNS_SHIELD(
            "dns",
            "DNS Shield",
            "No VPS · Ad/tracker blocker & private DNS"
        ),
        DNSTT(
            "dnstt",
            "DNSTT",
            "DNS Tunnel over UDP/DoH (:7000)"
        ),
        SNI_TUNNEL(
            "sni",
            "SNI Tunnel",
            "TLS SNI Bug Host & HTTP Payload (:10811)"
        ),
        UDP_TUNNEL(
            "udp",
            "UDP Tunnel",
            "UDP Relay / Hysteria / Custom UDP (:10813)"
        ),
        APP_FIREWALL(
            "firewall",
            "App Firewall",
            "No VPS · Block internet per app (no root)"
        )
    }

    data class DnsttConfig(
        val resolver: String = "1.1.1.1:53",
        val domain: String = "",
        val pubkeyHex: String = "",
        val useDoh: Boolean = false
    )

    data class SniConfig(
        val remoteHost: String = "",
        val remotePort: Int = 443,
        val sniHost: String = "",
        val alpn: String = "http/1.1",
        val payload: String = "",
        val allowInsecure: Boolean = true
    )

    data class UdpConfig(
        val remoteHost: String = "",
        val remotePort: Int = 36712,
        val username: String = "",
        val password: String = "",
        val obfs: String = "",
        val forwardMode: Boolean = true
    )

    data class DnsPreset(
        val id: String,
        val name: String,
        val primaryIp: String,
        val secondaryIp: String,
        val desc: String
    )

    val DNS_PRESETS = listOf(
        DnsPreset("adguard", "AdGuard DNS", "94.140.14.14", "94.140.15.15", "Blocks ads & trackers globally"),
        DnsPreset("cf_sec", "Cloudflare Security", "1.1.1.2", "1.0.0.2", "Fast + blocks malware sites"),
        DnsPreset("cf", "Cloudflare Fast", "1.1.1.1", "1.0.0.1", "Ultra-fast private DNS"),
        DnsPreset("quad9", "Quad9 Security", "9.9.9.9", "149.112.112.112", "Blocks phishing & malware"),
        DnsPreset("google", "Google DNS", "8.8.8.8", "8.8.4.4", "Reliable global resolver"),
        DnsPreset("custom", "Custom DNS", "1.1.1.1", "1.0.0.1", "Use any IPv4 DNS server")
    )

    data class VpnProfile(
        val id: String,
        val name: String,
        val type: String,
        val endpoint: String,
        val rawConfig: String,
        val addedAt: Long
    )

    data class LogEntry(
        val timeMs: Long,
        val target: String,
        val status: String, // "ALLOWED", "BLOCKED", "DROPPED", "V2RAY", "ERROR", "INFO"
        val detail: String,
        val category: String = "INFO" // "V2RAY", "DNS", "FIREWALL", "ERROR", "INFO"
    )

    private const val PREF_MODE = "mwcvpn_mode"
    private const val PREF_DNS_PRESET = "mwcvpn_dns_preset"
    private const val PREF_CUSTOM_DNS = "mwcvpn_custom_dns"
    private const val PREF_SECONDARY_DNS = "mwcvpn_secondary_dns"
    private const val PREF_MTU = "mwcvpn_mtu"
    private const val PREF_SNI_OVERRIDE = "mwcvpn_sni_override"
    private const val PREF_UDP_ENABLED = "mwcvpn_udp_enabled"
    private const val PREF_DNSTT_JSON = "mwcvpn_dnstt_json"
    private const val PREF_SNI_JSON = "mwcvpn_sni_json"
    private const val PREF_UDP_JSON = "mwcvpn_udp_json"
    private const val PREF_ADBLOCK = "mwcvpn_adblock"
    private const val PREF_CUSTOM_BLOCK = "mwcvpn_custom_block"
    private const val PREF_ALLOWLIST = "mwcvpn_allowlist"
    private const val PREF_FIREWALL_APPS = "mwcvpn_fw_apps"
    private const val PREF_PROFILES = "mwcvpn_profiles_json"

    // Live runtime telemetry
    @Volatile var connected: Boolean = false
    @Volatile var connecting: Boolean = false
    @Volatile var activeMode: Mode = Mode.DNS_SHIELD
    @Volatile var activeDnsIp: String = "94.140.14.14"
    @Volatile var activeDnsName: String = "AdGuard DNS"
    @Volatile var activeNodeName: String = ""
    @Volatile var activeNodeEndpoint: String = ""
    @Volatile var activeBlockedAppCount: Int = 0
    @Volatile var connectedAtMs: Long = 0L
    @Volatile var lastError: String? = null

    val dnsAllowed = AtomicLong(0)
    val dnsBlocked = AtomicLong(0)
    val firewallDropped = AtomicLong(0)
    val bytesIn = AtomicLong(0)
    val bytesOut = AtomicLong(0)

    // Real-time speed meter (bytes per second + session totals)
    val downSpeedBps = AtomicLong(0)
    val upSpeedBps = AtomicLong(0)
    val sessionRxBytes = AtomicLong(0)
    val sessionTxBytes = AtomicLong(0)

    val logs = CopyOnWriteArrayList<LogEntry>()
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile var onChange: (() -> Unit)? = null
    @Volatile var onLogChange: (() -> Unit)? = null

    fun notifyChange() {
        mainHandler.post { onChange?.invoke() }
    }

    fun resetCounters() {
        dnsAllowed.set(0)
        dnsBlocked.set(0)
        firewallDropped.set(0)
        bytesIn.set(0)
        bytesOut.set(0)
        downSpeedBps.set(0)
        upSpeedBps.set(0)
        sessionRxBytes.set(0)
        sessionTxBytes.set(0)
        lastError = null
    }

    fun addLog(target: String, status: String, detail: String = "") {
        val cat = when (status) {
            "V2RAY" -> "V2RAY"
            "ERROR" -> "ERROR"
            "ALLOWED", "BLOCKED" -> "DNS"
            "DROPPED" -> "FIREWALL"
            else -> "INFO"
        }
        logs.add(0, LogEntry(System.currentTimeMillis(), target, status, detail, cat))
        while (logs.size > 300) {
            runCatching { logs.removeAt(logs.size - 1) }
        }
        mainHandler.post {
            onChange?.invoke()
            onLogChange?.invoke()
        }
    }

    fun clearLogs() {
        logs.clear()
        mainHandler.post {
            onChange?.invoke()
            onLogChange?.invoke()
        }
    }

    // ---- Preferences ----

    fun getMode(c: Context): Mode {
        val raw = U.prefs(c).getString(PREF_MODE, Mode.V2RAY_CORE.id)
        return Mode.values().firstOrNull { it.id == raw } ?: Mode.V2RAY_CORE
    }

    fun setMode(c: Context, mode: Mode) {
        U.prefs(c).edit().putString(PREF_MODE, mode.id).apply()
    }

    fun getDnsPresetId(c: Context): String =
        U.prefs(c).getString(PREF_DNS_PRESET, "adguard") ?: "adguard"

    fun setDnsPresetId(c: Context, id: String) {
        U.prefs(c).edit().putString(PREF_DNS_PRESET, id).apply()
    }

    fun getCustomDns(c: Context): String =
        U.prefs(c).getString(PREF_CUSTOM_DNS, "1.1.1.1") ?: "1.1.1.1"

    fun setCustomDns(c: Context, ip: String) {
        U.prefs(c).edit().putString(PREF_CUSTOM_DNS, ip.trim()).apply()
    }

    fun getSecondaryDns(c: Context): String {
        val preset = DNS_PRESETS.firstOrNull { it.id == getDnsPresetId(c) } ?: DNS_PRESETS[0]
        return U.prefs(c).getString(PREF_SECONDARY_DNS, preset.secondaryIp) ?: preset.secondaryIp
    }

    fun setSecondaryDns(c: Context, ip: String) {
        U.prefs(c).edit().putString(PREF_SECONDARY_DNS, ip.trim()).apply()
    }

    fun resolveDnsPair(c: Context): Pair<String, String> {
        val primary = resolveDns(c).first
        val id = getDnsPresetId(c)
        val preset = DNS_PRESETS.firstOrNull { it.id == id } ?: DNS_PRESETS[0]
        val customSec = getSecondaryDns(c)
        val sec = if (id == "custom" && isValidIpv4(customSec)) customSec else preset.secondaryIp
        return primary to sec
    }

    fun getMtu(c: Context): Int = U.prefs(c).getInt(PREF_MTU, 1500).coerceIn(576, 1500)
    fun setMtu(c: Context, mtu: Int) {
        U.prefs(c).edit().putInt(PREF_MTU, mtu.coerceIn(576, 1500)).apply()
    }

    fun getSniOverride(c: Context): String = U.prefs(c).getString(PREF_SNI_OVERRIDE, "") ?: ""
    fun setSniOverride(c: Context, sni: String) {
        U.prefs(c).edit().putString(PREF_SNI_OVERRIDE, sni.trim()).apply()
    }

    fun isUdpEnabled(c: Context): Boolean = U.prefs(c).getBoolean(PREF_UDP_ENABLED, true)
    fun setUdpEnabled(c: Context, enabled: Boolean) {
        U.prefs(c).edit().putBoolean(PREF_UDP_ENABLED, enabled).apply()
    }

    fun getDnsttConfig(c: Context): DnsttConfig {
        val raw = U.prefs(c).getString(PREF_DNSTT_JSON, null) ?: return DnsttConfig()
        return runCatching {
            val o = JSONObject(raw)
            DnsttConfig(
                resolver = o.optString("resolver", "1.1.1.1:53"),
                domain = o.optString("domain", ""),
                pubkeyHex = o.optString("pubkeyHex", ""),
                useDoh = o.optBoolean("useDoh", false)
            )
        }.getOrDefault(DnsttConfig())
    }

    fun setDnsttConfig(c: Context, cfg: DnsttConfig) {
        val o = JSONObject().apply {
            put("resolver", cfg.resolver.trim())
            put("domain", cfg.domain.trim())
            put("pubkeyHex", cfg.pubkeyHex.trim())
            put("useDoh", cfg.useDoh)
        }
        U.prefs(c).edit().putString(PREF_DNSTT_JSON, o.toString()).apply()
    }

    fun getSniConfig(c: Context): SniConfig {
        val raw = U.prefs(c).getString(PREF_SNI_JSON, null) ?: return SniConfig()
        return runCatching {
            val o = JSONObject(raw)
            SniConfig(
                remoteHost = o.optString("remoteHost", ""),
                remotePort = o.optInt("remotePort", 443),
                sniHost = o.optString("sniHost", ""),
                alpn = o.optString("alpn", "http/1.1"),
                payload = o.optString("payload", ""),
                allowInsecure = o.optBoolean("allowInsecure", true)
            )
        }.getOrDefault(SniConfig())
    }

    fun setSniConfig(c: Context, cfg: SniConfig) {
        val o = JSONObject().apply {
            put("remoteHost", cfg.remoteHost.trim())
            put("remotePort", cfg.remotePort.coerceIn(1, 65535))
            put("sniHost", cfg.sniHost.trim())
            put("alpn", cfg.alpn.trim())
            put("payload", cfg.payload)
            put("allowInsecure", cfg.allowInsecure)
        }
        U.prefs(c).edit().putString(PREF_SNI_JSON, o.toString()).apply()
    }

    fun getUdpConfig(c: Context): UdpConfig {
        val raw = U.prefs(c).getString(PREF_UDP_JSON, null) ?: return UdpConfig()
        return runCatching {
            val o = JSONObject(raw)
            UdpConfig(
                remoteHost = o.optString("remoteHost", ""),
                remotePort = o.optInt("remotePort", 36712),
                username = o.optString("username", ""),
                password = o.optString("password", ""),
                obfs = o.optString("obfs", ""),
                forwardMode = o.optBoolean("forwardMode", true)
            )
        }.getOrDefault(UdpConfig())
    }

    fun setUdpConfig(c: Context, cfg: UdpConfig) {
        val o = JSONObject().apply {
            put("remoteHost", cfg.remoteHost.trim())
            put("remotePort", cfg.remotePort.coerceIn(1, 65535))
            put("username", cfg.username.trim())
            put("password", cfg.password)
            put("obfs", cfg.obfs.trim())
            put("forwardMode", cfg.forwardMode)
        }
        U.prefs(c).edit().putString(PREF_UDP_JSON, o.toString()).apply()
    }

    fun resolveDns(c: Context): Pair<String, String> {
        val id = getDnsPresetId(c)
        val preset = DNS_PRESETS.firstOrNull { it.id == id } ?: DNS_PRESETS[0]
        return if (preset.id == "custom") {
            val custom = getCustomDns(c)
            val valid = if (isValidIpv4(custom)) custom else "1.1.1.1"
            valid to "Custom ($valid)"
        } else {
            preset.primaryIp to preset.name
        }
    }

    fun isAdBlockEnabled(c: Context): Boolean =
        U.prefs(c).getBoolean(PREF_ADBLOCK, true)

    fun setAdBlockEnabled(c: Context, enabled: Boolean) {
        U.prefs(c).edit().putBoolean(PREF_ADBLOCK, enabled).apply()
    }

    fun getCustomBlocklist(c: Context): Set<String> = readDomainSet(c, PREF_CUSTOM_BLOCK)
    fun setCustomBlocklist(c: Context, domains: Set<String>) = writeDomainSet(c, PREF_CUSTOM_BLOCK, domains)

    fun addBlockedDomain(c: Context, domain: String) {
        val norm = normalizeDomain(domain) ?: return
        val s = getCustomBlocklist(c).toMutableSet()
        s.add(norm)
        setCustomBlocklist(c, s)
        val a = getAllowlist(c).toMutableSet()
        if (a.remove(norm)) setAllowlist(c, a)
    }

    fun getAllowlist(c: Context): Set<String> = readDomainSet(c, PREF_ALLOWLIST)
    fun setAllowlist(c: Context, domains: Set<String>) = writeDomainSet(c, PREF_ALLOWLIST, domains)

    fun addAllowedDomain(c: Context, domain: String) {
        val norm = normalizeDomain(domain) ?: return
        val s = getAllowlist(c).toMutableSet()
        s.add(norm)
        setAllowlist(c, s)
        val b = getCustomBlocklist(c).toMutableSet()
        if (b.remove(norm)) setCustomBlocklist(c, b)
    }

    fun getFirewallApps(c: Context): Set<String> {
        val saved = U.prefs(c).getStringSet(PREF_FIREWALL_APPS, null) ?: return emptySet()
        return saved.filter { it.isNotBlank() && it != c.packageName }.toSet()
    }

    fun setFirewallApps(c: Context, pkgs: Set<String>) {
        val cleaned = pkgs.filter { it.isNotBlank() && it != c.packageName }.toSet()
        U.prefs(c).edit().putStringSet(PREF_FIREWALL_APPS, cleaned).apply()
    }

    // ---- Saved WireGuard / OpenVPN / Proxy profiles ----

    fun listProfiles(c: Context): List<VpnProfile> {
        val raw = U.prefs(c).getString(PREF_PROFILES, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<VpnProfile>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    VpnProfile(
                        id = o.optString("id", "p_$i"),
                        name = o.optString("name", "Imported Profile"),
                        type = o.optString("type", "WireGuard"),
                        endpoint = o.optString("endpoint", "—"),
                        rawConfig = o.optString("raw", ""),
                        addedAt = o.optLong("addedAt", System.currentTimeMillis())
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveProfile(c: Context, name: String, rawConfig: String): VpnProfile {
        val type = detectConfigType(rawConfig)
        val endpoint = extractEndpoint(rawConfig)
        val profile = VpnProfile(
            id = "vp_${System.currentTimeMillis()}",
            name = name.trim().ifEmpty { "$type Profile" },
            type = type,
            endpoint = endpoint,
            rawConfig = rawConfig.trim(),
            addedAt = System.currentTimeMillis()
        )
        val list = listProfiles(c).toMutableList()
        list.add(0, profile)
        writeProfiles(c, list)
        return profile
    }

    fun deleteProfile(c: Context, id: String) {
        writeProfiles(c, listProfiles(c).filterNot { it.id == id })
    }

    private fun writeProfiles(c: Context, list: List<VpnProfile>) {
        val arr = JSONArray()
        for (p in list) {
            arr.put(JSONObject().apply {
                put("id", p.id); put("name", p.name); put("type", p.type)
                put("endpoint", p.endpoint); put("raw", p.rawConfig); put("addedAt", p.addedAt)
            })
        }
        U.prefs(c).edit().putString(PREF_PROFILES, arr.toString()).apply()
    }

    fun detectConfigType(raw: String): String {
        val low = raw.lowercase(Locale.US)
        return when {
            "[interface]" in low && "[peer]" in low -> "WireGuard"
            "remote " in low && ("client" in low || "<ca>" in low || "proto " in low) -> "OpenVPN"
            low.startsWith("socks") || low.startsWith("http://") || low.startsWith("https://") -> "Proxy"
            else -> "Custom"
        }
    }

    fun extractEndpoint(raw: String): String {
        for (line in raw.lineSequence()) {
            val t = line.trim()
            val low = t.lowercase(Locale.US)
            if (low.startsWith("endpoint")) return t.substringAfter("=", "").trim().ifEmpty { "—" }
            if (low.startsWith("remote ")) return t.removePrefix("remote").trim().split(Regex("\\s+")).take(2).joinToString(":")
            if (low.startsWith("socks5://") || low.startsWith("socks4://") || low.startsWith("http://")) {
                return t.substringAfter("://").substringBefore("/").ifEmpty { "—" }
            }
        }
        return raw.lines().firstOrNull { it.isNotBlank() }?.trim()?.take(40) ?: "—"
    }

    // ---- Validation & domain matching ----

    fun isValidIpv4(ip: String): Boolean {
        val parts = ip.trim().split('.')
        if (parts.size != 4) return false
        return parts.all { p ->
            val n = p.toIntOrNull()
            n != null && n in 0..255 && p == n.toString()
        }
    }

    fun normalizeDomain(input: String): String? {
        var s = input.trim().lowercase(Locale.US)
        s = s.removePrefix("https://").removePrefix("http://")
        s = s.substringBefore("/").substringBefore("?").substringBefore(":")
        s = s.trim('.')
        if (s.isEmpty() || !s.contains('.') || s.contains(' ')) return null
        return s
    }

    private fun readDomainSet(c: Context, key: String): Set<String> {
        val raw = U.prefs(c).getString(key, "") ?: ""
        if (raw.isBlank()) return emptySet()
        return raw.split('\n').mapNotNull { normalizeDomain(it) }.toSet()
    }

    private fun writeDomainSet(c: Context, key: String, set: Set<String>) {
        U.prefs(c).edit().putString(key, set.sorted().joinToString("\n")).apply()
    }

    fun shouldBlockDomain(
        rawDomain: String,
        adBlockEnabled: Boolean,
        customBlocked: Set<String>,
        allowlist: Set<String>
    ): String? {
        val d = rawDomain.trim().trim('.').lowercase(Locale.US)
        if (d.isEmpty()) return null
        if (matchesDomainOrParent(d, allowlist)) return null
        if (matchesDomainOrParent(d, customBlocked)) return "Custom blocklist"
        if (adBlockEnabled) {
            if (matchesDomainOrParent(d, BUILTIN_BLOCK_DOMAINS)) return "Ad / tracker shield"
            if (BUILTIN_BLOCK_KEYWORDS.any { it in d }) return "Tracker keyword"
        }
        return null
    }

    private fun matchesDomainOrParent(domain: String, rules: Set<String>): Boolean {
        if (rules.isEmpty()) return false
        var cur = domain
        while (true) {
            if (cur in rules) return true
            val dot = cur.indexOf('.')
            if (dot < 0 || dot >= cur.length - 1) return false
            cur = cur.substring(dot + 1)
        }
    }

    val BUILTIN_BLOCK_DOMAINS: Set<String> = hashSetOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "google-analytics.com", "googletagmanager.com", "googletagservices.com",
        "adservice.google.com", "pagead2.googlesyndication.com",
        "app-measurement.com", "firebase-settings.crashlytics.com",
        "ads.facebook.com", "an.facebook.com", "pixel.facebook.com",
        "ads.tiktok.com", "analytics.tiktok.com", "log-va.tiktokv.com",
        "ads.twitter.com", "analytics.twitter.com", "static.ads-twitter.com",
        "ads.linkedin.com", "px.ads.linkedin.com", "snap.licdn.com",
        "bat.bing.com", "ads.yahoo.com", "analytics.yahoo.com",
        "taboola.com", "outbrain.com", "mgid.com", "revcontent.com",
        "adnxs.com", "rubiconproject.com", "pubmatic.com", "openx.net",
        "criteo.com", "criteo.net", "casalemedia.com", "scorecardresearch.com",
        "quantserve.com", "moatads.com", "serving-sys.com", "advertising.com",
        "unityads.unity3d.com", "applovin.com", "applvn.com", "ironsrc.com",
        "vungle.com", "chartboost.com", "inmobi.com", "tapjoy.com",
        "adcolony.com", "fyber.com", "mopub.com", "supersonicads.com",
        "adjust.com", "appsflyer.com", "branch.io", "kochava.com",
        "singular.net", "mixpanel.com", "amplitude.com", "segment.io",
        "segment.com", "heapanalytics.com", "hotjar.com", "fullstory.com",
        "bugsnag.com", "flurry.com", "onesignal.com",
        "popads.net", "popcash.net", "propellerads.com", "exoclick.com",
        "juicyads.com", "trafficjunky.net", "adsterra.com", "hilltopads.net",
        "clickadu.com", "monetag.com", "push.house", "coinhive.com",
        "cryptoloot.pro", "tracking.miui.com", "data.mistat.xiaomi.com",
        "metrics.icloud.com", "iadsdk.apple.com", "ads.youtube.com"
    )

    private val BUILTIN_BLOCK_KEYWORDS = listOf(
        "adserver.", "adservice.", "pagead.", "telemetry.", "tracker.", "pixel."
    )

    fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    }

    fun formatSpeed(bytesPerSec: Long): String {
        val b = bytesPerSec.coerceAtLeast(0L).toDouble()
        return when {
            b >= 1_048_576.0 -> String.format(Locale.US, "%.2f MB/s", b / 1_048_576.0)
            b >= 1024.0 -> String.format(Locale.US, "%.1f KB/s", b / 1024.0)
            else -> String.format(Locale.US, "%.0f B/s", b)
        }
    }

    fun formatBytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L).toDouble()
        return when {
            b >= 1_073_741_824.0 -> String.format(Locale.US, "%.2f GB", b / 1_073_741_824.0)
            b >= 1_048_576.0 -> String.format(Locale.US, "%.2f MB", b / 1_048_576.0)
            b >= 1024.0 -> String.format(Locale.US, "%.1f KB", b / 1024.0)
            else -> String.format(Locale.US, "%.0f B", b)
        }
    }
}
