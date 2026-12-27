package com.hallan.hotmanager

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import android.telephony.TelephonyManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

/**
 * Built-in Check IP & DNS Diagnostic Tool + APN Settings Profile Manager for MWCvpn.
 */
object MwcIpChecker {

    data class IpResult(
        val publicIp: String,
        val country: String,
        val city: String,
        val isp: String,
        val asn: String,
        val latencyMs: Long,
        val dnsTest: String,
        val networkType: String
    )

    fun check(ctx: Context): Result<IpResult> {
        return try {
            val netType = detectNetworkType(ctx)

            // 1. Latency check (HEAD gstatic generate_204)
            val t0 = System.nanoTime()
            val latConn = (URL("https://www.gstatic.com/generate_204").openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = 5500
                readTimeout = 5500
                useCaches = false
            }
            latConn.connect()
            latConn.responseCode
            latConn.disconnect()
            val pingMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)

            // 2. DNS test
            val dnsStart = System.nanoTime()
            val dnsResolved = runCatching {
                val addr = InetAddress.getByName("cloudflare.com").hostAddress ?: "ok"
                val dnsMs = ((System.nanoTime() - dnsStart) / 1_000_000L).coerceAtLeast(1L)
                "$addr (${dnsMs}ms)"
            }.getOrElse { "Failed (${it.message})" }

            // 3. Public IP & Geo lookup (primary: ipwho.is, fallback: ipapi.co / api.ipify.org)
            val geo = fetchJson("https://ipwho.is/")
            var ip = geo?.optString("ip").orEmpty()
            var country = geo?.optString("country").orEmpty()
            var city = geo?.optString("city").orEmpty()
            var isp = geo?.optJSONObject("connection")?.optString("isp").orEmpty()
            var asn = geo?.optJSONObject("connection")?.let { c ->
                val num = c.optInt("asn", 0)
                val org = c.optString("org")
                if (num > 0) "AS$num $org".trim() else org
            }.orEmpty()

            if (ip.isBlank()) {
                val alt = fetchJson("https://ipapi.co/json/")
                if (alt != null) {
                    ip = alt.optString("ip")
                    country = alt.optString("country_name")
                    city = alt.optString("city")
                    isp = alt.optString("org")
                    asn = alt.optString("asn")
                }
            }
            if (ip.isBlank()) {
                val plain = fetchText("https://api.ipify.org")
                if (!plain.isNullOrBlank()) ip = plain.trim()
            }
            if (ip.isBlank()) {
                return Result.failure(IllegalStateException("Could not reach IP lookup endpoint. Check internet or active tunnel."))
            }

            val res = IpResult(
                publicIp = ip,
                country = country.ifBlank { "Unknown" },
                city = city.ifBlank { "Unknown" },
                isp = isp.ifBlank { "Unknown ISP" },
                asn = asn.ifBlank { "—" },
                latencyMs = pingMs,
                dnsTest = dnsResolved,
                networkType = netType
            )
            MwcVpnEngine.addLog("Check IP", "INFO", "${res.publicIp} · ${res.country} (${res.isp}) · ${res.latencyMs}ms")
            Result.success(res)
        } catch (e: Exception) {
            val msg = e.message ?: "IP check failed"
            MwcVpnEngine.addLog("Check IP", "ERROR", msg)
            Result.failure(IllegalStateException(msg))
        }
    }

    fun detectNetworkType(ctx: Context): String {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return "Unknown"
        val net = cm.activeNetwork ?: return "Offline"
        val caps = cm.getNetworkCapabilities(net) ?: return "Unknown"
        val hasVpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        val base = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile Data"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "Connected"
        }
        return if (hasVpn) "$base + VPN" else base
    }

    private fun fetchJson(url: String): JSONObject? = runCatching {
        val text = fetchText(url) ?: return null
        JSONObject(text)
    }.getOrNull()

    private fun fetchText(url: String): String? = runCatching {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 6000
            readTimeout = 7000
            useCaches = false
            setRequestProperty("User-Agent", "MWCvpn/1.0")
        }
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            return null
        }
        val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
        conn.disconnect()
        body
    }.getOrNull()
}

object MwcApnManager {

    private const val PREF_APNS = "mwcvpn_apn_profiles_v1"

    data class ApnProfile(
        val id: String,
        val name: String,
        val apn: String,
        val proxy: String = "",
        val port: String = "",
        val username: String = "",
        val password: String = "",
        val mcc: String = "",
        val mnc: String = "",
        val apnType: String = "default,supl",
        val protocol: String = "IP", // "IP" (IPv4), "IPV6", "IPV4V6"
        val roamingProtocol: String = "IP",
        val note: String = ""
    ) {
        fun toCopyText(): String = buildString {
            appendLine("Name: $name")
            appendLine("APN: $apn")
            if (proxy.isNotBlank()) appendLine("Proxy: $proxy")
            if (port.isNotBlank()) appendLine("Port: $port")
            if (username.isNotBlank()) appendLine("Username: $username")
            if (password.isNotBlank()) appendLine("Password: $password")
            if (mcc.isNotBlank()) appendLine("MCC: $mcc")
            if (mnc.isNotBlank()) appendLine("MNC: $mnc")
            appendLine("APN type: $apnType")
            appendLine("APN protocol: $protocol")
            append("APN roaming protocol: $roamingProtocol")
        }
    }

    data class CarrierStatus(
        val operatorName: String,
        val mcc: String,
        val mnc: String,
        val networkTransport: String,
        val privateDnsMode: String
    )

    val BUILTIN_PRESETS = listOf(
        ApnProfile(
            id = "preset_ipv4",
            name = "MWCvpn IPv4 Stable",
            apn = "internet",
            apnType = "default,supl",
            protocol = "IP",
            roamingProtocol = "IP",
            note = "Best for VPN tunnels: forces clean IPv4 without IPv6 DNS leaks"
        ),
        ApnProfile(
            id = "preset_dual",
            name = "MWCvpn Dual-Stack 4G/5G",
            apn = "internet",
            apnType = "default,supl,dun",
            protocol = "IPV4V6",
            roamingProtocol = "IPV4V6",
            note = "Standard IPv4+IPv6 mobile data with hotspot tethering (dun)"
        ),
        ApnProfile(
            id = "preset_proxy",
            name = "MWCvpn Local HTTP Proxy APN",
            apn = "internet",
            proxy = "127.0.0.1",
            port = "10809",
            apnType = "default,supl",
            protocol = "IP",
            roamingProtocol = "IP",
            note = "Routes browser/HTTP APN traffic through MWCvpn local proxy port 10809"
        )
    )

    fun readCarrierStatus(c: Context): CarrierStatus {
        val tm = c.getSystemService(TelephonyManager::class.java)
        val opName = runCatching { tm?.networkOperatorName }.getOrNull().orEmpty().ifBlank { "No SIM / Wi-Fi Only" }
        val opCode = runCatching { tm?.networkOperator }.getOrNull().orEmpty()
        val mcc = if (opCode.length >= 3) opCode.substring(0, 3) else "—"
        val mnc = if (opCode.length >= 5) opCode.substring(3) else "—"
        val netTransport = MwcIpChecker.detectNetworkType(c)
        val privateDns = runCatching {
            if (Build.VERSION.SDK_INT >= 28) {
                Settings.Global.getString(c.contentResolver, "private_dns_mode") ?: "opportunistic"
            } else "N/A"
        }.getOrDefault("opportunistic")
        return CarrierStatus(opName, mcc, mnc, netTransport, privateDns)
    }

    fun listSavedProfiles(c: Context): List<ApnProfile> {
        val raw = U.prefs(c).getString(PREF_APNS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<ApnProfile>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    ApnProfile(
                        id = o.optString("id"),
                        name = o.optString("name"),
                        apn = o.optString("apn"),
                        proxy = o.optString("proxy"),
                        port = o.optString("port"),
                        username = o.optString("username"),
                        password = o.optString("password"),
                        mcc = o.optString("mcc"),
                        mnc = o.optString("mnc"),
                        apnType = o.optString("apnType", "default,supl"),
                        protocol = o.optString("protocol", "IP"),
                        roamingProtocol = o.optString("roamingProtocol", "IP"),
                        note = o.optString("note")
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveProfile(c: Context, p: ApnProfile) {
        val list = listSavedProfiles(c).toMutableList()
        val idx = list.indexOfFirst { it.id == p.id }
        if (idx >= 0) list[idx] = p else list.add(0, p)
        writeProfiles(c, list)
    }

    fun deleteProfile(c: Context, id: String) {
        writeProfiles(c, listSavedProfiles(c).filterNot { it.id == id })
    }

    private fun writeProfiles(c: Context, list: List<ApnProfile>) {
        val arr = JSONArray()
        list.forEach { p ->
            arr.put(JSONObject().apply {
                put("id", p.id); put("name", p.name); put("apn", p.apn)
                put("proxy", p.proxy); put("port", p.port)
                put("username", p.username); put("password", p.password)
                put("mcc", p.mcc); put("mnc", p.mnc)
                put("apnType", p.apnType); put("protocol", p.protocol)
                put("roamingProtocol", p.roamingProtocol); put("note", p.note)
            })
        }
        U.prefs(c).edit().putString(PREF_APNS, arr.toString()).apply()
    }


    fun hasRootBinary(): Boolean {
        val paths = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/su/bin/su",
            "/data/local/xbin/su",
            "/data/local/bin/su",
            "/vendor/bin/su"
        )
        return paths.any { java.io.File(it).exists() }
    }

    fun testRootAccess(): Boolean {
        return try {
            val p = ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            val code = p.waitFor()
            code == 0 && out.contains("uid=0")
        } catch (_: Exception) {
            false
        }
    }

    private fun shQuote(s: String): String =
        "'" + s.replace("'", "'\"'\"'") + "'"

    /**
     * One-tap Root (`su`) APN insertion and activation via Android's Telephony Carriers provider.
     * Requires a rooted device (Magisk / KernelSU / APatch) with superuser permission granted.
     */
    fun applyApnWithRoot(c: Context, p: ApnProfile): Result<String> {
        return try {
            if (!testRootAccess()) {
                return Result.failure(
                    IllegalStateException(
                        "Root (su) not available or denied. Root requires an unlocked bootloader + Magisk/KernelSU, or use Open System APN."
                    )
                )
            }

            val carrier = readCarrierStatus(c)
            val mcc = p.mcc.ifBlank { if (carrier.mcc != "—") carrier.mcc else "310" }
            val mnc = p.mnc.ifBlank { if (carrier.mnc != "—") carrier.mnc else "260" }
            val numeric = mcc + mnc

            val binds = mutableListOf(
                "--bind name:s:" + shQuote(p.name.ifBlank { "MWCvpn APN" }),
                "--bind apn:s:" + shQuote(p.apn.ifBlank { "internet" }),
                "--bind numeric:s:" + shQuote(numeric),
                "--bind mcc:s:" + shQuote(mcc),
                "--bind mnc:s:" + shQuote(mnc),
                "--bind type:s:" + shQuote(p.apnType.ifBlank { "default,supl" }),
                "--bind protocol:s:" + shQuote(p.protocol.ifBlank { "IP" }),
                "--bind roaming_protocol:s:" + shQuote(p.roamingProtocol.ifBlank { "IP" }),
                "--bind current:i:1",
                "--bind carrier_enabled:i:1"
            )
            if (p.proxy.isNotBlank()) binds.add("--bind proxy:s:" + shQuote(p.proxy))
            if (p.port.isNotBlank()) binds.add("--bind port:s:" + shQuote(p.port))
            if (p.username.isNotBlank()) binds.add("--bind user:s:" + shQuote(p.username))
            if (p.password.isNotBlank()) binds.add("--bind password:s:" + shQuote(p.password))

            val insertCmd = "content insert --uri content://telephony/carriers " + binds.joinToString(" ")
            val p1 = ProcessBuilder("su", "-c", insertCmd).redirectErrorStream(true).start()
            val out1 = p1.inputStream.bufferedReader().readText().trim()
            val code1 = p1.waitFor()
            if (code1 != 0) {
                return Result.failure(IllegalStateException("Insert failed: $out1"))
            }

            // Parse inserted row id from output (e.g. "Row: 42" or ".../carriers/42")
            var rowId = Regex("""(?:Row:\s*|carriers/)(\d+)""").find(out1)?.groupValues?.getOrNull(1)
            if (rowId == null) {
                val queryCmd = "content query --uri content://telephony/carriers --projection _id --where " +
                    shQuote("apn='" + p.apn.replace("'", "") + "' AND name='" + p.name.replace("'", "") + "'")
                val p2 = ProcessBuilder("su", "-c", queryCmd).redirectErrorStream(true).start()
                val out2 = p2.inputStream.bufferedReader().readText()
                p2.waitFor()
                rowId = Regex("""_id=(\d+)""").findAll(out2).lastOrNull()?.groupValues?.getOrNull(1)
            }

            if (rowId != null) {
                val prefCmd = "content insert --uri content://telephony/carriers/preferapn --bind apn_id:l:$rowId"
                val p3 = ProcessBuilder("su", "-c", prefCmd).redirectErrorStream(true).start()
                val out3 = p3.inputStream.bufferedReader().readText().trim()
                val code3 = p3.waitFor()
                if (code3 != 0) {
                    MwcVpnEngine.addLog("Root APN", "ERROR", "Inserted APN #$rowId but preferapn failed: $out3")
                    return Result.success("Inserted APN #$rowId (${p.apn}). Select it in System APN if not auto-active.")
                }
                MwcVpnEngine.addLog("Root APN", "INFO", "Applied & activated APN #$rowId: ${p.name} (${p.apn})")
                Result.success("Applied & activated APN #${rowId}: ${p.name} (${p.apn})")
            } else {
                MwcVpnEngine.addLog("Root APN", "INFO", "Inserted APN ${p.name} ($out1)")
                Result.success("Inserted APN ${p.name}. Toggle airplane mode or select it in System APN.")
            }
        } catch (e: Exception) {
            val msg = e.message ?: "Root APN apply failed"
            MwcVpnEngine.addLog("Root APN", "ERROR", msg)
            Result.failure(IllegalStateException(msg))
        }
    }

    fun openSystemApnSettings(c: Context): Boolean {
        val intents = listOf(
            Intent(Settings.ACTION_APN_SETTINGS),
            Intent(Settings.ACTION_DATA_ROAMING_SETTINGS),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (i in intents) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val ok = runCatching { c.startActivity(i); true }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }
}
