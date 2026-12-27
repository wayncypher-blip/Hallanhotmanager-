package com.hallan.hotmanager

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Persistent browser storage for:
 * 1. Saved website accounts / logins (AES-256-GCM encrypted using AndroidKeyStore — zero plaintext passwords)
 * 2. Browsing history (up to 500 entries with title, URL, and timestamp)
 */
object BrowserAccountsStore {

    data class SavedAccount(
        val id: String,
        val domain: String,
        val username: String,
        val password: String,
        val updatedAt: Long
    )

    data class HistoryItem(
        val url: String,
        val title: String,
        val visitedAt: Long
    )

    private const val KEY_ALIAS = "mwcbrowser_accounts_aes256_v1"
    private const val PREF_ACCOUNTS = "mwcb_accounts_enc_v1"
    private const val PREF_HISTORY = "mwcb_history_v1"
    private const val MAX_HISTORY = 500

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return kg.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val enc = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val packed = ByteArray(1 + iv.size + enc.size)
        packed[0] = iv.size.toByte()
        System.arraycopy(iv, 0, packed, 1, iv.size)
        System.arraycopy(enc, 0, packed, 1 + iv.size, enc.size)
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val packed = Base64.decode(encoded, Base64.NO_WRAP)
        val ivLen = packed[0].toInt() and 0xFF
        val iv = packed.copyOfRange(1, 1 + ivLen)
        val enc = packed.copyOfRange(1 + ivLen, packed.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(enc), Charsets.UTF_8)
    }

    // ---------- Saved Accounts ----------

    fun listAccounts(ctx: Context): List<SavedAccount> {
        val enc = U.prefs(ctx).getString(PREF_ACCOUNTS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(decrypt(enc))
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                SavedAccount(
                    id = o.getString("id"),
                    domain = o.getString("d"),
                    username = o.getString("u"),
                    password = o.getString("p"),
                    updatedAt = o.optLong("t", System.currentTimeMillis())
                )
            }.sortedByDescending { it.updatedAt }
        }.getOrDefault(emptyList())
    }

    private fun persistAccounts(ctx: Context, list: List<SavedAccount>) {
        runCatching {
            val arr = JSONArray()
            list.forEach { a ->
                arr.put(
                    JSONObject()
                        .put("id", a.id)
                        .put("d", a.domain)
                        .put("u", a.username)
                        .put("p", a.password)
                        .put("t", a.updatedAt)
                )
            }
            U.prefs(ctx).edit().putString(PREF_ACCOUNTS, encrypt(arr.toString())).apply()
        }
    }

    fun saveAccount(ctx: Context, domain: String, username: String, password: String) {
        val d = domain.lowercase().removePrefix("www.").trim()
        val u = username.trim()
        if (d.isEmpty() || u.isEmpty() || password.isEmpty()) return
        val cur = listAccounts(ctx).toMutableList()
        val existingIdx = cur.indexOfFirst { it.domain == d && it.username.equals(u, ignoreCase = true) }
        val entry = SavedAccount(
            id = if (existingIdx >= 0) cur[existingIdx].id else UUID.randomUUID().toString(),
            domain = d,
            username = u,
            password = password,
            updatedAt = System.currentTimeMillis()
        )
        if (existingIdx >= 0) cur[existingIdx] = entry else cur.add(0, entry)
        persistAccounts(ctx, cur)
    }

    fun deleteAccount(ctx: Context, id: String) {
        val cur = listAccounts(ctx).filterNot { it.id == id }
        persistAccounts(ctx, cur)
    }

    fun accountsForDomain(ctx: Context, urlOrHost: String): List<SavedAccount> {
        val host = extractDomain(urlOrHost)
        if (host.isEmpty()) return emptyList()
        return listAccounts(ctx).filter { host == it.domain || host.endsWith(".${it.domain}") || it.domain.endsWith(".$host") }
    }

    fun clearAccounts(ctx: Context) {
        U.prefs(ctx).edit().remove(PREF_ACCOUNTS).apply()
    }

    fun extractDomain(raw: String): String {
        val lower = raw.trim().lowercase()
        val noScheme = lower.substringAfter("://", lower)
        val host = noScheme.substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':')
        return host.removePrefix("www.")
    }

    // ---------- Persistent Browsing History ----------

    fun listHistory(ctx: Context): List<HistoryItem> {
        val raw = U.prefs(ctx).getString(PREF_HISTORY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                HistoryItem(
                    url = o.getString("u"),
                    title = o.optString("t", o.getString("u")),
                    visitedAt = o.optLong("ts", System.currentTimeMillis())
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun persistHistory(ctx: Context, list: List<HistoryItem>) {
        runCatching {
            val arr = JSONArray()
            list.take(MAX_HISTORY).forEach { h ->
                arr.put(JSONObject().put("u", h.url).put("t", h.title).put("ts", h.visitedAt))
            }
            U.prefs(ctx).edit().putString(PREF_HISTORY, arr.toString()).apply()
        }
    }

    fun recordVisit(ctx: Context, url: String, title: String) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        val cleanTitle = title.ifBlank { extractDomain(url).ifBlank { url } }.take(120)
        val cur = listHistory(ctx).toMutableList()
        // Deduplicate immediate top entry or update older entry to top
        cur.removeAll { it.url == url }
        cur.add(0, HistoryItem(url, cleanTitle, System.currentTimeMillis()))
        persistHistory(ctx, cur)
    }

    fun removeHistoryItem(ctx: Context, url: String) {
        persistHistory(ctx, listHistory(ctx).filterNot { it.url == url })
    }

    fun clearHistory(ctx: Context) {
        U.prefs(ctx).edit().remove(PREF_HISTORY).apply()
    }
}
