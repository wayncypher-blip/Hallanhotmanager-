package com.hallan.hotmanager

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.InputMethodManager
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Central state, cryptographic credential store (PIN / Password / Pattern),
 * system permission checks, Device Admin, and Root/Device-Owner app hiding engine
 * for Hallan APPLock.
 */
object AppLockStore {
    private const val PREF = "hhm_applock_v1"
    private const val K_ENABLED = "enabled"
    private const val K_TYPE = "lock_type"
    private const val K_HASH = "secret_hash"
    private const val K_SALT = "secret_salt"
    private const val K_BIO = "bio_on"
    private const val K_RELOCK = "relock_mode"
    private const val K_PROTECT_ADMIN = "protect_uninstall"
    private const val K_LOCKED = "locked_pkgs"
    private const val K_HIDDEN = "hidden_pkgs"
    private const val K_FAILS = "fails"
    private const val K_LOCKOUT_UNTIL = "lockout_until"
    private const val K_LOCK_NEW = "lock_new_apps"
    private const val K_INTRUDER = "intruder_selfie"

    const val TYPE_NONE = "none"
    const val TYPE_PIN = "pin"
    const val TYPE_PASSWORD = "password"
    const val TYPE_PATTERN = "pattern"

    const val RELOCK_IMMEDIATE = "immediate"
    const val RELOCK_SCREEN_OFF = "screen_off"
    const val RELOCK_DELAY_30S = "delay_30s"

    const val REQ_DEVICE_ADMIN = 7401

    private val unlockedAt = ConcurrentHashMap<String, Long>()
    private val lastUnlockAt = ConcurrentHashMap<String, Long>()
    private val leftAppAt = ConcurrentHashMap<String, Long>()
    @Volatile var lastForegroundPkg: String = ""
    @Volatile var isGuardVisible: Boolean = false
    @Volatile var guardTargetPkg: String = ""

    @Volatile private var cachedImePkgs: Set<String> = emptySet()
    @Volatile private var cachedImeAt: Long = 0L

    private val transientSystemPkgs = setOf(
        "android",
        "com.android.systemui",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.intentresolver",
        "com.android.vpndialogs",
        "com.android.captiveportallogin",
        "com.google.android.gms",
        "com.google.android.ext.services",
        "com.android.providers.media",
        "com.google.android.providers.media.module",
        "com.android.documentsui",
        "com.google.android.documentsui",
        "com.google.android.as",
        "com.google.android.inputmethod.latin",
        "com.samsung.android.honeyboard",
        "com.android.inputmethod.latin",
        "com.touchtype.swiftkey",
        "com.transsion.smartpanel",
        "com.miui.freeform"
    )

    private fun p(c: Context) = c.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun isEnabled(c: Context): Boolean = p(c).getBoolean(K_ENABLED, false)
    fun setEnabled(c: Context, on: Boolean) {
        p(c).edit().putBoolean(K_ENABLED, on).apply()
        if (on && hasSecret(c)) AppLockService.sync(c)
        else if (!on) AppLockService.stop(c)
    }

    fun lockType(c: Context): String = p(c).getString(K_TYPE, TYPE_NONE) ?: TYPE_NONE
    fun hasSecret(c: Context): Boolean = lockType(c) != TYPE_NONE && !p(c).getString(K_HASH, null).isNullOrBlank()

    fun lockTypeLabel(c: Context): String = when (lockType(c)) {
        TYPE_PIN -> "PIN"
        TYPE_PASSWORD -> "Password"
        TYPE_PATTERN -> "Pattern"
        else -> "Not set"
    }

    fun setSecret(c: Context, type: String, rawSecret: String) {
        val saltBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val saltHex = saltBytes.joinToString("") { "%02x".format(it) }
        val hash = hashSecret(saltHex, type, rawSecret)
        p(c).edit()
            .putString(K_TYPE, type)
            .putString(K_SALT, saltHex)
            .putString(K_HASH, hash)
            .putInt(K_FAILS, 0)
            .putLong(K_LOCKOUT_UNTIL, 0L)
            .putBoolean(K_ENABLED, true)
            .apply()
        AppLockService.sync(c)
    }

    fun verifySecret(c: Context, rawSecret: String): Boolean {
        val sp = p(c)
        val type = lockType(c)
        val salt = sp.getString(K_SALT, null) ?: return false
        val expected = sp.getString(K_HASH, null) ?: return false
        val actual = hashSecret(salt, type, rawSecret)
        val ok = MessageDigest.isEqual(expected.toByteArray(), actual.toByteArray())
        if (ok) {
            sp.edit().putInt(K_FAILS, 0).putLong(K_LOCKOUT_UNTIL, 0L).apply()
        } else {
            val fails = sp.getInt(K_FAILS, 0) + 1
            if (fails == 3 && intruderSelfieEnabled(c)) {
                AppLockIntruderHelper.captureAsync(c)
            }
            val until = if (fails >= 5) System.currentTimeMillis() + 30_000L else 0L
            sp.edit().putInt(K_FAILS, if (fails >= 5) 0 else fails).putLong(K_LOCKOUT_UNTIL, until).apply()
        }
        return ok
    }

    fun currentFailCount(c: Context): Int = p(c).getInt(K_FAILS, 0)
    fun lockNewAppsEnabled(c: Context): Boolean = p(c).getBoolean(K_LOCK_NEW, false)
    fun setLockNewApps(c: Context, on: Boolean) { p(c).edit().putBoolean(K_LOCK_NEW, on).apply() }
    fun intruderSelfieEnabled(c: Context): Boolean = p(c).getBoolean(K_INTRUDER, false)
    fun setIntruderSelfie(c: Context, on: Boolean) { p(c).edit().putBoolean(K_INTRUDER, on).apply() }

    fun lockoutRemainingMs(c: Context): Long {
        val rem = p(c).getLong(K_LOCKOUT_UNTIL, 0L) - System.currentTimeMillis()
        return if (rem > 0L) rem else 0L
    }

    private fun hashSecret(salt: String, type: String, secret: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val bytes = md.digest("$salt:$type:$secret".toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun bioEnabled(c: Context): Boolean = p(c).getBoolean(K_BIO, false)
    fun setBioEnabled(c: Context, on: Boolean) { p(c).edit().putBoolean(K_BIO, on).apply() }

    fun relockMode(c: Context): String = p(c).getString(K_RELOCK, RELOCK_IMMEDIATE) ?: RELOCK_IMMEDIATE
    fun setRelockMode(c: Context, m: String) { p(c).edit().putString(K_RELOCK, m).apply() }

    fun protectUninstall(c: Context): Boolean = p(c).getBoolean(K_PROTECT_ADMIN, false)
    fun setProtectUninstall(c: Context, on: Boolean) {
        p(c).edit().putBoolean(K_PROTECT_ADMIN, on).apply()
        AppLockService.sync(c)
    }

    fun lockedPackages(c: Context): Set<String> =
        HashSet(p(c).getStringSet(K_LOCKED, emptySet()) ?: emptySet())

    fun isAppLocked(c: Context, pkg: String): Boolean {
        if (pkg == c.packageName) return false
        if (lockedPackages(c).contains(pkg)) return true
        if (hiddenPackages(c).contains(pkg)) return true
        if (protectUninstall(c) && (pkg == "com.android.settings" || pkg == "com.android.packageinstaller" || pkg == "com.google.android.packageinstaller")) {
            return true
        }
        return false
    }

    fun setAppLocked(c: Context, pkg: String, locked: Boolean) {
        if (pkg == c.packageName) return
        val cur = HashSet(p(c).getStringSet(K_LOCKED, emptySet()) ?: emptySet())
        if (locked) cur.add(pkg) else {
            cur.remove(pkg)
            unlockedAt.remove(pkg)
        }
        p(c).edit().putStringSet(K_LOCKED, cur).apply()
        AppLockService.sync(c)
    }

    fun hiddenPackages(c: Context): Set<String> =
        HashSet(p(c).getStringSet(K_HIDDEN, emptySet()) ?: emptySet())

    fun onGuardShown(pkg: String) {
        isGuardVisible = true
        guardTargetPkg = pkg
    }

    fun onGuardHidden(pkg: String) {
        if (guardTargetPkg == pkg || pkg.isBlank()) {
            isGuardVisible = false
            guardTargetPkg = ""
        }
    }

    fun markUnlocked(pkg: String) {
        val now = System.currentTimeMillis()
        unlockedAt[pkg] = now
        lastUnlockAt[pkg] = now
        leftAppAt.remove(pkg)
        lastForegroundPkg = pkg
        if (guardTargetPkg == pkg) {
            isGuardVisible = false
            guardTargetPkg = ""
        }
    }

    fun clearUnlockedSession(pkg: String? = null) {
        if (pkg == null) {
            unlockedAt.clear()
            lastUnlockAt.clear()
            leftAppAt.clear()
        } else {
            unlockedAt.remove(pkg)
            lastUnlockAt.remove(pkg)
            leftAppAt.remove(pkg)
        }
    }

    fun isTransientSystemOrImePackage(c: Context, pkg: String): Boolean {
        if (pkg.isBlank() || pkg == c.packageName) return true
        // Never treat a user-locked or anti-uninstall-locked package (like Settings) as transient.
        if (isAppLocked(c, pkg)) return false
        if (pkg in transientSystemPkgs) return true
        val now = System.currentTimeMillis()
        if (now - cachedImeAt > 15_000L) {
            val imm = c.applicationContext.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            cachedImePkgs = runCatching {
                imm?.enabledInputMethodList?.map { it.packageName }?.toSet() ?: emptySet()
            }.getOrDefault(emptySet())
            cachedImeAt = now
        }
        return pkg in cachedImePkgs
    }

    fun isCurrentlyUnlocked(c: Context, pkg: String): Boolean {
        val ts = unlockedAt[pkg] ?: return false
        val now = System.currentTimeMillis()
        return when (relockMode(c)) {
            RELOCK_SCREEN_OFF -> true
            RELOCK_DELAY_30S -> {
                if (lastForegroundPkg == pkg) {
                    leftAppAt.remove(pkg)
                    true
                } else {
                    val left = leftAppAt[pkg] ?: ts
                    if (now - left < 30_000L) true
                    else {
                        unlockedAt.remove(pkg)
                        leftAppAt.remove(pkg)
                        false
                    }
                }
            }
            else -> lastForegroundPkg == pkg || (now - ts) < 4_000L
        }
    }

    fun onForegroundChanged(c: Context, newPkg: String) {
        if (newPkg.isBlank()) return
        if (isTransientSystemOrImePackage(c, newPkg)) return
        val now = System.currentTimeMillis()
        val prev = lastForegroundPkg
        if (prev.isNotEmpty() && prev != newPkg) {
            when (relockMode(c)) {
                RELOCK_IMMEDIATE -> {
                    val unlockTs = lastUnlockAt[prev] ?: 0L
                    if (prev != c.packageName && (now - unlockTs) > 2_500L) {
                        unlockedAt.remove(prev)
                    }
                }
                RELOCK_DELAY_30S -> {
                    if (prev != c.packageName && unlockedAt.containsKey(prev) && !leftAppAt.containsKey(prev)) {
                        leftAppAt[prev] = now
                    }
                }
            }
        }
        if (unlockedAt.containsKey(newPkg)) {
            leftAppAt.remove(newPkg)
        }
        lastForegroundPkg = newPkg
    }

    fun adminComponent(c: Context): ComponentName =
        ComponentName(c.applicationContext, MwcDeviceAdminReceiver::class.java)

    fun isDeviceAdminActive(c: Context): Boolean {
        val dpm = c.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager ?: return false
        return dpm.isAdminActive(adminComponent(c))
    }

    fun isDeviceOwner(c: Context): Boolean {
        val dpm = c.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager ?: return false
        return dpm.isDeviceOwnerApp(c.packageName)
    }

    fun requestDeviceAdmin(act: Activity) {
        markUnlocked("com.android.settings")
        val i = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
            putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent(act))
            putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                "Protects Hallan APPLock from unauthorized uninstall and enables Device Admin policy protection."
            )
        }
        runCatching { act.startActivityForResult(i, REQ_DEVICE_ADMIN) }
    }

    fun removeDeviceAdmin(c: Context) {
        val dpm = c.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager ?: return
        runCatching { dpm.removeActiveAdmin(adminComponent(c)) }
    }

    fun hasUsageAccess(c: Context): Boolean = runCatching {
        val ops = c.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
        }
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    fun canDrawOverlays(c: Context): Boolean =
        Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(c)

    fun isAccessibilityEnabled(c: Context): Boolean {
        val am = c.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager ?: return false
        val target = ComponentName(c, MwcAppLockAccessibilityService::class.java).flattenToString()
        val list = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        return list.any {
            val id = it.id ?: ""
            id == target || id.endsWith("/.${MwcAppLockAccessibilityService::class.java.simpleName}") ||
                id.contains(MwcAppLockAccessibilityService::class.java.name)
        }
    }

    fun isIgnoringBatteryOptimizations(c: Context): Boolean {
        if (Build.VERSION.SDK_INT < 23) return true
        val pm = c.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(c.packageName)
    }

    fun openUsageAccessSettings(act: Activity) {
        markUnlocked("com.android.settings")
        runCatching {
            act.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            runCatching { act.startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }
    }

    fun openOverlaySettings(act: Activity) {
        markUnlocked("com.android.settings")
        if (Build.VERSION.SDK_INT >= 23) {
            val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${act.packageName}"))
            runCatching { act.startActivity(i) }.onFailure {
                runCatching { act.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
            }
        }
    }

    fun openAccessibilitySettings(act: Activity) {
        markUnlocked("com.android.settings")
        runCatching { act.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    }

    fun requestBatteryExemption(act: Activity) {
        markUnlocked("com.android.settings")
        if (Build.VERSION.SDK_INT >= 23) {
            val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${act.packageName}"))
            runCatching { act.startActivity(i) }.onFailure {
                runCatching { act.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }
        }
    }

    fun missingCorePermissionCount(c: Context): Int {
        var m = 0
        if (!hasUsageAccess(c)) m++
        if (!canDrawOverlays(c)) m++
        if (!isDeviceAdminActive(c)) m++
        return m
    }

    fun hideApp(c: Context, pkg: String): Pair<Boolean, String> {
        if (pkg == c.packageName) return false to "Cannot hide Hallan Hot Manager itself"
        val cur = HashSet(p(c).getStringSet(K_HIDDEN, emptySet()) ?: emptySet())
        cur.add(pkg)
        p(c).edit().putStringSet(K_HIDDEN, cur).apply()

        val dpm = c.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        if (dpm != null && dpm.isDeviceOwnerApp(c.packageName)) {
            val ok = runCatching { dpm.setApplicationHidden(adminComponent(c), pkg, true) }.getOrDefault(false)
            if (ok) return true to "Hidden system-wide via Device Owner"
        }
        val cleanPkg = pkg.replace(Regex("[^a-zA-Z0-9._]"), "")
        if (MwcApnManager.hasRootBinary() && MwcApnManager.testRootAccess()) {
            val ok = runRootPm("pm disable-user --user 0 $cleanPkg") || runRootPm("pm hide $cleanPkg")
            if (ok) return true to "Hidden system-wide from phone launcher via Root (su)"
        }
        AppLockService.sync(c)
        return true to "Added to Hidden Vault & Locked device-wide (system icon removal needs Root or Device Owner)"
    }

    fun unhideApp(c: Context, pkg: String): Pair<Boolean, String> {
        val cur = HashSet(p(c).getStringSet(K_HIDDEN, emptySet()) ?: emptySet())
        cur.remove(pkg)
        p(c).edit().putStringSet(K_HIDDEN, cur).apply()

        val dpm = c.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        if (dpm != null && dpm.isDeviceOwnerApp(c.packageName)) {
            runCatching { dpm.setApplicationHidden(adminComponent(c), pkg, false) }
        }
        val cleanPkg = pkg.replace(Regex("[^a-zA-Z0-9._]"), "")
        if (MwcApnManager.hasRootBinary() && MwcApnManager.testRootAccess()) {
            runRootPm("pm enable $cleanPkg")
            runRootPm("pm unhide $cleanPkg")
        }
        return true to "App restored & unhidden"
    }

    fun launchHiddenApp(c: Context, pkg: String): Boolean {
        val pm = c.packageManager
        val dpm = c.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager
        if (dpm != null && dpm.isDeviceOwnerApp(c.packageName)) {
            runCatching { dpm.setApplicationHidden(adminComponent(c), pkg, false) }
        }
        val ai = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
        if (ai != null && !ai.enabled && MwcApnManager.hasRootBinary() && MwcApnManager.testRootAccess()) {
            val cleanPkg = pkg.replace(Regex("[^a-zA-Z0-9._]"), "")
            runRootPm("pm enable $cleanPkg")
            runRootPm("pm unhide $cleanPkg")
        }
        val launch = pm.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return false
        markUnlocked(pkg)
        c.startActivity(launch)
        return true
    }

    private fun runRootPm(cmd: String): Boolean = try {
        val proc = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        proc.inputStream.bufferedReader().readText()
        proc.waitFor() == 0
    } catch (_: Exception) {
        false
    }
}
