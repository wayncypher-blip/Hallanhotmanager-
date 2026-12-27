package com.hallan.hotmanager

import android.content.Context
import android.media.MediaScannerConnection
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec

/**
 * BABY BOX encrypted private vault.
 * - Lock credentials (PIN, pattern, recovery code) use PBKDF2WithHmacSHA256 (120,000 iterations)
 *   with per-credential random 16-byte salts and constant-time comparison. Legacy SHA-256 locks
 *   continue to work and automatically upgrade on the next successful unlock.
 * - Files stored in the vault are encrypted with AES-256-GCM chunked authenticated encryption
 *   (`HHMENC1`) using a hardware-backed AndroidKeyStore master key (`hhm_vault_master`).
 *   Each 64 KB chunk uses a unique 96-bit nonce and AAD bound to the chunk index.
 */
object Vault {
    class Entry(val file: File, val name: String, val orig: String, val time: Long, val folder: String = "")

    private const val KEY_ALIAS = "hhm_vault_master"
    private val MAGIC = "HHMENC1".toByteArray(Charsets.US_ASCII)
    private const val CHUNK_SIZE = 64 * 1024
    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_BITS = 128
    private const val PBKDF2_ITERS = 120_000
    private const val PBKDF2_PREFIX = "v2:"

    private val lock = Any()
    @Volatile var unlocked = false
    @Volatile var lastLeave = 0L

    fun dir(c: Context) = File(c.filesDir, "vault").apply { mkdirs() }
    private fun idx(c: Context) = File(c.filesDir, "vault_index.tsv")
    fun viewCacheDir(c: Context) = File(c.cacheDir, "vault_view").apply { mkdirs() }

    /** Removes all temporarily decrypted preview files from cache. */
    fun clearViewCache(c: Context) {
        runCatching {
            val d = File(c.cacheDir, "vault_view")
            if (d.exists()) d.deleteRecursively()
        }
    }

    /** Locks the vault immediately and wipes decrypted preview cache. */
    fun lockNow(c: Context) {
        unlocked = false
        clearViewCache(c)
    }

    // ----- Keystore AES-256-GCM master key -----
    private fun masterKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun deriveNonce(baseIv: ByteArray, chunkIndex: Long): ByteArray {
        val iv = baseIv.copyOf()
        for (i in 0 until 8) {
            iv[iv.size - 1 - i] = (iv[iv.size - 1 - i].toInt() xor ((chunkIndex ushr (i * 8)) and 0xFFL).toInt()).toByte()
        }
        return iv
    }

    private fun chunkAad(chunkIndex: Long): ByteArray = "HHMENC1|$chunkIndex".toByteArray(Charsets.US_ASCII)

    /** True if the file begins with the `HHMENC1` AES-256-GCM vault header. */
    fun isEncrypted(file: File): Boolean = runCatching {
        if (!file.isFile || file.length() < MAGIC.size + GCM_IV_LEN) return@runCatching false
        val head = ByteArray(MAGIC.size)
        FileInputStream(file).use { it.read(head) == MAGIC.size && head.contentEquals(MAGIC) }
    }.getOrDefault(false)

    /** Encrypts [src] into [dst] using chunked AES-256-GCM (AndroidKeyStore key). */
    fun encryptFileTo(src: File, dst: File, cb: Cb): Boolean {
        val key = masterKey()
        val baseIv = ByteArray(GCM_IV_LEN).also { SecureRandom().nextBytes(it) }
        val buf = ByteArray(CHUNK_SIZE)
        var ok = true
        try {
            BufferedInputStream(FileInputStream(src), CHUNK_SIZE).use { inp ->
                DataOutputStream(BufferedOutputStream(FileOutputStream(dst), CHUNK_SIZE + 64)).use { out ->
                    out.write(MAGIC)
                    out.write(baseIv)
                    var chunkIdx = 0L
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, deriveNonce(baseIv, chunkIdx)))
                        cipher.updateAAD(chunkAad(chunkIdx))
                        val enc = cipher.doFinal(buf, 0, n)
                        out.writeInt(enc.size)
                        out.write(enc)
                        chunkIdx++
                        if (!cb.onBytes(n.toLong())) { ok = false; break }
                    }
                    if (ok) out.writeInt(0) // authenticated EOF sentinel
                }
            }
        } catch (_: Exception) {
            ok = false
        }
        if (!ok) dst.delete()
        return ok
    }

    /** Decrypts [src] into [dst]. If [src] is a legacy unencrypted vault file, copies it directly. */
    fun decryptFileTo(src: File, dst: File, cb: Cb): Boolean {
        if (!isEncrypted(src)) return NativeBridge.copyFile(src.path, dst.path, cb)
        val key = masterKey()
        var ok = true
        try {
            DataInputStream(BufferedInputStream(FileInputStream(src), CHUNK_SIZE + 64)).use { inp ->
                BufferedOutputStream(FileOutputStream(dst), CHUNK_SIZE).use { out ->
                    val magic = ByteArray(MAGIC.size)
                    inp.readFully(magic)
                    if (!magic.contentEquals(MAGIC)) return false
                    val baseIv = ByteArray(GCM_IV_LEN)
                    inp.readFully(baseIv)
                    var chunkIdx = 0L
                    while (true) {
                        val len = inp.readInt()
                        if (len == 0) break
                        if (len < 0 || len > CHUNK_SIZE + 64) { ok = false; break }
                        val enc = ByteArray(len)
                        inp.readFully(enc)
                        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, deriveNonce(baseIv, chunkIdx)))
                        cipher.updateAAD(chunkAad(chunkIdx))
                        val plain = cipher.doFinal(enc)
                        out.write(plain)
                        chunkIdx++
                        if (!cb.onBytes(plain.size.toLong())) { ok = false; break }
                    }
                }
            }
        } catch (_: Exception) {
            ok = false
        }
        if (!ok) dst.delete()
        return ok
    }

    /**
     * Returns a readable file for viewing/playing a vault item. Encrypted files are decrypted
     * into `cacheDir/vault_view` and automatically cleared on [lockNow] / Vault lock.
     */
    fun openTempDecrypted(c: Context, vaultFile: File, displayName: String): File? {
        if (!isEncrypted(vaultFile)) return vaultFile
        val ext = displayName.substringAfterLast('.', "")
        val cacheName = vaultFile.nameWithoutExtension + if (ext.isEmpty()) "" else ".$ext"
        val out = File(viewCacheDir(c), cacheName)
        if (out.exists() && out.length() > 0 && out.lastModified() >= vaultFile.lastModified()) return out
        val noop = object : Cb { override fun onBytes(n: Long) = true }
        return if (decryptFileTo(vaultFile, out, noop)) out else null
    }

    // ----- lock credential hashing (PBKDF2WithHmacSHA256) -----
    private fun migrate(c: Context) {
        val p = U.prefs(c)
        if (p.contains("vault_hash")) {
            val t = p.getString("vault_type", "pin") ?: "pin"
            p.edit()
                .putString("vault_h_$t", p.getString("vault_hash", ""))
                .putString("vault_s_$t", p.getString("vault_salt", ""))
                .remove("vault_hash").remove("vault_salt").apply()
        }
    }

    fun has(c: Context, type: String): Boolean {
        migrate(c)
        return U.prefs(c).contains("vault_h_$type")
    }

    fun isSetUp(c: Context) = has(c, "pin") || has(c, "pattern")

    /** The lock shown first on the unlock screen. */
    fun type(c: Context): String {
        val t = U.prefs(c).getString("vault_type", "pin") ?: "pin"
        return if (has(c, t)) t else if (has(c, "pin")) "pin" else "pattern"
    }

    fun setPrimary(c: Context, type: String) {
        if (has(c, type)) U.prefs(c).edit().putString("vault_type", type).apply()
    }

    internal fun hashPbkdf2(saltHex: String, type: String, code: String): String {
        val salt = ("$saltHex|$type").toByteArray(Charsets.UTF_8)
        val spec = PBEKeySpec(code.toCharArray(), salt, PBKDF2_ITERS, 256)
        val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return PBKDF2_PREFIX + bytes.joinToString("") { "%02x".format(it) }
    }

    private fun hashLegacySha256(salt: String, type: String, code: String): String =
        MessageDigest.getInstance("SHA-256").digest((salt + type + code).toByteArray()).joinToString("") { "%02x".format(it) }

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    private fun randomSaltHex(): String =
        ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    /** Sets (or replaces) the PIN or the pattern using PBKDF2-HMAC-SHA256. */
    fun setLock(c: Context, type: String, code: String) {
        migrate(c)
        val salt = randomSaltHex()
        U.prefs(c).edit()
            .putString("vault_s_$type", salt)
            .putString("vault_h_$type", hashPbkdf2(salt, type, code))
            .putString("vault_type", type)
            .putInt("vault_fails", 0)
            .putLong("vault_lock_until", 0)
            .apply()
    }

    /** Removes one lock, only if the other one exists so the vault is never left unprotected. */
    fun removeLock(c: Context, type: String): Boolean {
        val other = if (type == "pin") "pattern" else "pin"
        if (!has(c, other)) return false
        U.prefs(c).edit().remove("vault_h_$type").remove("vault_s_$type").putString("vault_type", other).apply()
        return true
    }

    /** Forgot-lock path after the recovery code was accepted: drops both locks, keeps the files. */
    fun clearLocks(c: Context) {
        U.prefs(c).edit()
            .remove("vault_h_pin").remove("vault_s_pin")
            .remove("vault_h_pattern").remove("vault_s_pattern")
            .remove("vault_hash").remove("vault_salt").remove("vault_type")
            .putInt("vault_fails", 0).putLong("vault_lock_until", 0).apply()
        lockNow(c)
    }

    fun check(c: Context, code: String, kind: String = type(c)): Boolean {
        val p = U.prefs(c)
        if (!has(c, kind)) return false
        val salt = p.getString("vault_s_$kind", "") ?: ""
        val stored = p.getString("vault_h_$kind", "") ?: ""
        return if (stored.startsWith(PBKDF2_PREFIX)) {
            constantTimeEquals(hashPbkdf2(salt, kind, code), stored)
        } else {
            val ok = constantTimeEquals(hashLegacySha256(salt, kind, code), stored)
            if (ok) {
                // Transparently upgrade legacy SHA-256 lock to PBKDF2WithHmacSHA256
                val newSalt = randomSaltHex()
                p.edit().putString("vault_s_$kind", newSalt).putString("vault_h_$kind", hashPbkdf2(newSalt, kind, code)).apply()
            }
            ok
        }
    }

    fun lockedFor(c: Context): Long = (U.prefs(c).getLong("vault_lock_until", 0) - System.currentTimeMillis()).coerceAtLeast(0)

    fun fail(c: Context) {
        val p = U.prefs(c)
        val n = p.getInt("vault_fails", 0) + 1
        val ed = p.edit().putInt("vault_fails", n)
        if (n % 5 == 0) ed.putLong("vault_lock_until", System.currentTimeMillis() + 30_000L * (n / 5))
        ed.apply()
    }

    fun ok(c: Context) {
        U.prefs(c).edit().putInt("vault_fails", 0).putLong("vault_lock_until", 0).apply()
    }

    // ----- recovery code + fingerprint -----
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    fun hasRecovery(c: Context) = U.prefs(c).contains("vault_rhash")

    fun newRecoveryCode(c: Context): String {
        val r = SecureRandom()
        val raw = (1..16).map { ALPHABET[r.nextInt(ALPHABET.length)] }.joinToString("")
        val salt = randomSaltHex()
        U.prefs(c).edit().putString("vault_rsalt", salt).putString("vault_rhash", hashPbkdf2(salt, "recovery", raw)).apply()
        return raw.chunked(4).joinToString("-")
    }

    fun checkRecovery(c: Context, input: String): Boolean {
        val p = U.prefs(c)
        val norm = input.uppercase().filter { ALPHABET.indexOf(it) >= 0 }
        if (norm.length != 16) return false
        val salt = p.getString("vault_rsalt", "") ?: ""
        val stored = p.getString("vault_rhash", "") ?: ""
        return if (stored.startsWith(PBKDF2_PREFIX)) {
            constantTimeEquals(hashPbkdf2(salt, "recovery", norm), stored)
        } else {
            constantTimeEquals(hashLegacySha256(salt, "recovery", norm), stored)
        }
    }

    fun bioOn(c: Context) = U.prefs(c).getBoolean("vault_bio", false)
    fun setBio(c: Context, on: Boolean) { U.prefs(c).edit().putBoolean("vault_bio", on).apply() }

    /** Last resort when both the PIN/pattern and the recovery code are lost: wipes the vault and its lock. */
    fun resetAll(c: Context) {
        synchronized(lock) { dir(c).deleteRecursively(); idx(c).delete(); clearViewCache(c) }
        clearLocks(c)
        U.prefs(c).edit().remove("vault_rhash").remove("vault_rsalt").remove("vault_bio").apply()
    }

    // ----- files -----
    fun entries(c: Context): List<Entry> = synchronized(lock) {
        val f = idx(c)
        if (!f.exists()) emptyList()
        else f.readLines().mapNotNull { l ->
            val p = l.split('\t')
            val file = if (p.size >= 4) File(dir(c), p[0]) else null
            if (file != null && file.exists()) Entry(file, p[1], p[2], p[3].toLongOrNull() ?: 0L, p.getOrElse(4) { "" }) else null
        }.sortedByDescending { it.time }
    }

    fun nameOf(c: Context, path: String): String = entries(c).firstOrNull { it.file.path == path }?.name ?: File(path).name

    private fun add(c: Context, src: File, cb: Cb, folder: String = ""): Boolean {
        val id = UUID.randomUUID().toString().replace("-", "").take(16) + ".hvlt"
        val dst = File(dir(c), id)
        val ok = encryptFileTo(src, dst, cb)
        if (ok) {
            src.delete()
            synchronized(lock) {
                idx(c).appendText("$id\t${src.name.replace('\t', ' ')}\t${src.parent}\t${System.currentTimeMillis()}\t${folder.replace('\t', ' ')}\n")
            }
        } else {
            dst.delete()
        }
        return ok
    }

    /** Moves and AES-256-GCM encrypts files (and folders) into the vault. Returns how many were secured. */
    fun addAll(c: Context, srcs: List<File>, cb: Cb): Int {
        val files = srcs.flatMap { s ->
            if (s.isDirectory) s.walkTopDown().filter { f -> f.isFile }.map { f ->
                val rel = f.parentFile?.relativeTo(s)?.path?.replace('\\', '/') ?: ""
                f to (if (rel.isEmpty() || rel == ".") s.name else s.name + "/" + rel)
            }.toList() else listOf(s to "")
        }
        val moved = mutableListOf<String>()
        var n = 0
        for ((f, folder) in files) {
            if (add(c, f, cb, folder)) { n++; moved.add(f.path) } else break
        }
        srcs.filter { it.isDirectory }.forEach { d -> if (d.walkTopDown().none { it.isFile }) d.deleteRecursively() }
        if (moved.isNotEmpty()) { MediaScannerConnection.scanFile(c, moved.toTypedArray(), null, null); Scan.invalidate() }
        return n
    }

    private fun drop(c: Context, id: String) = synchronized(lock) {
        val f = idx(c)
        if (f.exists()) f.writeText(f.readLines().filter { !it.startsWith("$id\t") }.joinToString("") { it + "\n" })
    }

    fun restore(c: Context, e: Entry, cb: Cb): Boolean {
        val outDir = File(e.orig).apply { mkdirs() }
        val dst = FileOps.unique(outDir, e.name)
        if (!decryptFileTo(e.file, dst, cb)) { dst.delete(); return false }
        e.file.delete()
        drop(c, e.file.name)
        clearViewCache(c)
        MediaScannerConnection.scanFile(c, arrayOf(dst.path), null, null)
        Scan.invalidate()
        return true
    }

    /** Opens MWC SHARE with decrypted temporary copies so hidden files transfer with their real names. */
    fun share(act: android.app.Activity, list: List<Entry>) {
        if (list.isEmpty()) return
        lastLeave = System.currentTimeMillis()
        Thread {
            val ready = list.mapNotNull { e ->
                openTempDecrypted(act, e.file, e.name)?.let { it.path to e.name }
            }
            act.runOnUiThread {
                if (ready.isEmpty()) {
                    android.widget.Toast.makeText(act, "Could not decrypt selected vault files", android.widget.Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                act.startActivity(
                    android.content.Intent(act, ShareActivity::class.java)
                        .putExtra("paths", ready.map { it.first }.toTypedArray())
                        .putExtra("names", ready.map { it.second }.toTypedArray())
                )
            }
        }.start()
    }

    fun delete(c: Context, path: String) {
        val f = File(path)
        f.delete()
        drop(c, f.name)
        clearViewCache(c)
    }
}
