package com.hallan.hotmanager

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.core.content.ContextCompat
import java.io.File

/** BABY BOX: a PIN / pattern protected private box for photos, videos and files. */
class VaultActivity : BaseActivity() {
    private val PINK = 0xFFFF8FC0.toInt()
    private val VIOLET = 0xFF8E7CFF.toInt()

    private lateinit var root: FrameLayout
    private val items = mutableListOf<FileItem>()
    private val selected = linkedSetOf<String>()
    private var filter = 0
    private var cur = ""   // folder currently open inside BABY BOX ("" = top)
    private var selBar: LinearLayout? = null
    private var fab: View? = null
    private var bioBusy = false
    private var bioAutoTried = false
    private var unlockMode: String? = null
    private var backAction: (() -> Unit)? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)   // no screenshots / recents preview
        root = FrameLayout(this); root.setBackgroundColor(Th.cur.bg); setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        when {
            !Vault.isSetUp(this) -> showChoose(false)
            Vault.unlocked && System.currentTimeMillis() - Vault.lastLeave < 30_000 -> showVault()
            else -> { Vault.lockNow(this); showUnlock() }
        }
    }

    override fun onPause() { Vault.lastLeave = System.currentTimeMillis(); super.onPause() }

    override fun onStop() { bioAutoTried = false; super.onStop() }

    // ---------- shared pieces ----------
    private fun gradient() = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(PINK, VIOLET))

    private fun logo(sizeDp: Int): View = FrameLayout(this).apply {
        background = gradient().apply { shape = GradientDrawable.OVAL }
        elevation = U.dp(context, 6).toFloat()
        addView(Icons.IconView(context, "baby", Color.WHITE), FrameLayout.LayoutParams(U.dp(context, sizeDp * 58 / 100), U.dp(context, sizeDp * 58 / 100), Gravity.CENTER))
    }

    /** Full-screen page without a top bar (setup and lock screens). */
    private fun lockPage(content: View) {
        selBar = null; fab = null
        val sv = ScrollView(this).apply { isFillViewport = true; setBackgroundColor(Th.cur.bg); addView(content, FrameLayout.LayoutParams(-1, -1)) }
        root.removeAllViews(); root.addView(sv, FrameLayout.LayoutParams(-1, -1))
    }

    /** A page with the standard top bar. */
    private fun screen(title: String, body: View, actions: List<Pair<String, () -> Unit>> = emptyList()) {
        val page = newRoot(title, actions)
        page.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        root.removeAllViews(); root.addView(page, FrameLayout.LayoutParams(-1, -1))
    }

    private fun centered(vararg v: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(U.dp(context, 24), U.dp(context, 24), U.dp(context, 24), U.dp(context, 24))
        v.forEach { addView(it) }
    }

    private fun heading(title: String, sub: String, withLogo: Boolean = true): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(0, 0, 0, U.dp(context, 18))
        if (withLogo) addView(logo(72), LinearLayout.LayoutParams(U.dp(context, 72), U.dp(context, 72)).apply { bottomMargin = U.dp(context, 14) })
        addView(U.text(context, title, 22f).apply { gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD) })
        addView(U.text(context, sub, 13f, Th.cur.sub).apply { gravity = Gravity.CENTER; setPadding(0, U.dp(context, 4), 0, 0) })
    }

    private fun link(label: String, icon: String? = null, fn: () -> Unit): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER; setPadding(U.dp(context, 16), U.dp(context, 12), U.dp(context, 16), U.dp(context, 4))
        if (icon != null) addView(Icons.IconView(context, icon, Th.cur.accent), LinearLayout.LayoutParams(U.dp(context, 18), U.dp(context, 18)).apply { rightMargin = U.dp(context, 6) })
        addView(U.text(context, label, 14f, Th.cur.accent))
        setOnClickListener { fn() }
    }

    private fun shake(v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        v.animate().translationX(18f).setDuration(60).withEndAction {
            v.animate().translationX(-18f).setDuration(80).withEndAction { v.animate().translationX(0f).setDuration(60).start() }.start()
        }.start()
    }

    // ---------- setup ----------
    private fun optionCard(icon: String, title: String, sub: String, color: Int, fn: () -> Unit): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(U.dp(context, 14), U.dp(context, 14), U.dp(context, 14), U.dp(context, 14))
        background = U.ripple(context, U.round(context, Th.cur.surface, 16), 0x33000000)
        addView(U.iconTile(context, icon, color, 46, 14), LinearLayout.LayoutParams(U.dp(context, 46), U.dp(context, 46)))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 14), 0, 0, 0)
            addView(U.text(context, title, 16f).apply { setTypeface(typeface, Typeface.BOLD) })
            addView(U.text(context, sub, 12f, Th.cur.sub))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(Icons.IconView(context, "back", Th.cur.sub).apply { rotation = 180f }, LinearLayout.LayoutParams(U.dp(context, 18), U.dp(context, 18)))
        setOnClickListener { fn() }
        Anim.press(this)
    }

    /** [sub] true when opened from the lock settings of an already open box (back returns to it). */
    private fun showChoose(sub: Boolean) {
        backAction = if (sub) { { showVault() } } else null
        val col = centered(
            heading("BABY BOX \ud83d\udc76", if (sub) "Choose which lock to set or change" else "A private box for your photos, videos and files.\nChoose how you want to lock it."))
        val w = U.dp(this, 320)
        col.addView(optionCard("keypad", if (Vault.has(this, "pin")) "Change PIN" else "Use a PIN", "4 to 8 digits", PINK) { setupLock("pin", sub) }, LinearLayout.LayoutParams(w, -2).apply { topMargin = U.dp(this@VaultActivity, 8) })
        col.addView(optionCard("pattern", if (Vault.has(this, "pattern")) "Change pattern" else "Use a pattern", "Connect at least 4 dots", VIOLET) { setupLock("pattern", sub) }, LinearLayout.LayoutParams(w, -2).apply { topMargin = U.dp(this@VaultActivity, 10) })
        col.addView(U.text(this, if (sub) "You can keep both a PIN and a pattern and pick either one to open the box."
            else "You get a recovery code to keep in case you forget the lock.\nFiles are hidden and locked inside this app (not encrypted). Uninstalling the app deletes them.", 12f, Th.cur.sub).apply {
            gravity = Gravity.CENTER; setPadding(0, U.dp(context, 22), 0, 0)
        }, LinearLayout.LayoutParams(w, -2))
        if (sub) col.addView(link("Cancel") { showVault() })
        lockPage(col)
    }

    private fun setupLock(type: String, sub: Boolean) {
        val what = if (type == "pin") "PIN" else "pattern"
        backAction = { showChoose(sub) }
        fun step1() {
            val first: (String) -> Unit = { a ->
                val second: (String) -> Unit = { b ->
                    if (a == b) finishSetup(type, a) else { toast("${what.replaceFirstChar { it.uppercase() }}s didn't match"); step1() }
                }
                if (type == "pin") lockPage(pinPage("Confirm PIN", "Enter it again") { c, _ -> second(c) })
                else lockPage(patternPage("Confirm pattern", "Draw it again", 4) { c, _ -> second(c) })
            }
            if (type == "pin") lockPage(pinPage("Create a PIN", "4 to 8 digits") { c, _ -> first(c) })
            else lockPage(patternPage("Draw a pattern", "Connect at least 4 dots", 4) { c, _ -> first(c) })
        }
        step1()
    }

    private fun finishSetup(type: String, code: String) {
        val firstTime = !Vault.hasRecovery(this)
        Vault.setLock(this, type, code); Vault.unlocked = true; Vault.lastLeave = System.currentTimeMillis(); backAction = null
        toast(if (type == "pin") "PIN saved \ud83d\udd12" else "Pattern saved \ud83d\udd12")
        showVault()
        if (firstTime) showRecoveryCode(Vault.newRecoveryCode(this))
    }

    private fun showRecoveryCode(code: String) {
        AlertDialog.Builder(this).setTitle("\ud83d\udd11 Your recovery code")
            .setMessage("If you ever forget your PIN or pattern, this code is the only way back into BABY BOX. Write it down and keep it somewhere safe, not on this phone.\n\nIt is shown only once, and any older code stops working.\n\n$code")
            .setCancelable(false).setPositiveButton("I've written it down", null).show()
    }

    // ---------- unlock ----------
    private fun unlockedNow() { Vault.ok(this); Vault.unlocked = true; Vault.lastLeave = System.currentTimeMillis(); unlockMode = null; showVault() }

    private fun showUnlock() {
        backAction = null
        val mode = unlockMode?.takeIf { Vault.has(this, it) } ?: Vault.type(this)
        val what = if (mode == "pin") "PIN" else "pattern"
        val tooMany = { val w = Vault.lockedFor(this); if (w > 0) toast("Too many attempts. Try again in ${w / 1000 + 1}s"); w > 0 }
        val body = (if (mode == "pin")
            pinPage("BABY BOX", "Enter your PIN to open") { code, bad ->
                if (tooMany()) bad() else if (Vault.check(this, code, "pin")) unlockedNow() else { Vault.fail(this); bad() }
            }
        else
            patternPage("BABY BOX", "Draw your pattern to open", 1) { code, bad ->
                if (tooMany()) bad() else if (Vault.check(this, code, "pattern")) unlockedNow() else { Vault.fail(this); bad() }
            }) as LinearLayout
        val bio = Vault.bioOn(this) && bioAvailable()
        body.apply {
            if (bio) addView(link("Use fingerprint", "fingerprint") { promptBio { unlockedNow() } })
            if (Vault.has(this@VaultActivity, "pin") && Vault.has(this@VaultActivity, "pattern"))
                addView(link(if (mode == "pin") "Use pattern instead" else "Use PIN instead") { unlockMode = if (mode == "pin") "pattern" else "pin"; showUnlock() })
            addView(link("Forgot $what?") { forgot(what) })
        }
        lockPage(body)
        if (bio && !bioAutoTried) { bioAutoTried = true; promptBio { unlockedNow() } }
    }

    // ---------- fingerprint ----------
    private fun bioAvailable(): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT) && !packageManager.hasSystemFeature(PackageManager.FEATURE_FACE)) return false
        val bm = getSystemService(Context.BIOMETRIC_SERVICE) as? android.hardware.biometrics.BiometricManager ?: return false
        return bm.canAuthenticate() == android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS
    }

    /** Shows the system fingerprint / face prompt. [onOk] runs on the main thread after a successful scan. */
    private fun promptBio(onOk: () -> Unit) {
        if (Build.VERSION.SDK_INT < 28 || bioBusy) return
        bioBusy = true
        val ex = ContextCompat.getMainExecutor(this)
        val prompt = android.hardware.biometrics.BiometricPrompt.Builder(this)
            .setTitle("Open BABY BOX").setSubtitle("Use your fingerprint or face")
            .setNegativeButton("Use ${if (Vault.type(this) == "pin") "PIN" else "pattern"}", ex) { _, _ -> bioBusy = false }
            .build()
        prompt.authenticate(CancellationSignal(), ex, object : android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: android.hardware.biometrics.BiometricPrompt.AuthenticationResult?) { bioBusy = false; onOk() }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) { bioBusy = false }
        })
    }

    private fun toggleBio() {
        if (Vault.bioOn(this)) { Vault.setBio(this, false); toast("Fingerprint unlock off") }
        else promptBio { Vault.setBio(this, true); toast("Fingerprint unlock on") }
    }

    // ---------- forgot PIN / pattern ----------
    private fun forgot(what: String) {
        if (!Vault.hasRecovery(this)) { noRecovery(what); return }
        val et = EditText(this).apply {
            hint = "XXXX-XXXX-XXXX-XXXX"; typeface = Typeface.MONOSPACE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        AlertDialog.Builder(this).setTitle("Reset lock").setMessage("Enter the recovery code you saved when you set up BABY BOX. Your files stay inside.").setView(et)
            .setPositiveButton("Continue") { _, _ ->
                val w = Vault.lockedFor(this)
                if (w > 0) return@setPositiveButton toast("Too many attempts. Try again in ${w / 1000 + 1}s")
                if (Vault.checkRecovery(this, et.text.toString())) { Vault.ok(this); Vault.clearLocks(this); unlockMode = null; toast("Code accepted. Choose a new lock."); showChoose(false) }
                else { Vault.fail(this); toast("That code is not correct") }
            }
            .setNeutralButton("Lost the code?") { _, _ -> confirmReset() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun noRecovery(what: String) = AlertDialog.Builder(this).setTitle("No recovery code")
        .setMessage("This box was created before recovery codes existed, so the $what can't be reset. The only option is to reset BABY BOX, which permanently deletes everything inside it.")
        .setPositiveButton("Reset BABY BOX\u2026") { _, _ -> confirmReset() }.setNegativeButton("Cancel", null).show()

    private fun confirmReset() {
        val et = EditText(this).apply { hint = "Type DELETE" }
        AlertDialog.Builder(this).setTitle("Delete everything in BABY BOX?")
            .setMessage("All photos, videos and files inside will be permanently deleted and the lock removed. This cannot be undone.").setView(et)
            .setPositiveButton("Delete everything") { _, _ ->
                if (et.text.toString().trim() != "DELETE") return@setPositiveButton toast("Cancelled")
                Thread { Vault.resetAll(this); runOnUiThread { toast("BABY BOX reset"); unlockMode = null; showChoose(false) } }.start()
            }.setNegativeButton("Cancel", null).show()
    }

    // ---------- PIN / pattern pages ----------
    /** [onSubmit] gets the digits and a function that shakes the page for a wrong entry. */
    private fun pinPage(title: String, sub: String, onSubmit: (String, () -> Unit) -> Unit): View {
        val t = Th.cur; val sb = StringBuilder()
        val dots = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, U.dp(context, 20)) }
        fun refresh() {
            dots.removeAllViews()
            val n = maxOf(4, sb.length)
            for (i in 0 until n) {
                val on = i < sb.length
                dots.addView(View(this).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        if (on) setColor(t.accent) else { setColor(Color.TRANSPARENT); setStroke(U.dp(context, 2), t.sub) }
                    }
                }, LinearLayout.LayoutParams(U.dp(this, 14), U.dp(this, 14)).apply { setMargins(U.dp(this@VaultActivity, 7), 0, U.dp(this@VaultActivity, 7), 0) })
            }
        }
        refresh()
        val col = centered(heading(title, sub), dots)
        val pad = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val keys = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("\u232b", "0", "\u2713"))
        keys.forEach { r ->
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
            r.forEach { k ->
                val size = U.dp(this, 74)
                val cell: View = if (k == "\u2713" || k == "\u232b") FrameLayout(this).apply {
                    background = U.ripple(context, U.round(context, if (k == "\u2713") t.accent else Color.TRANSPARENT, 37), 0x33000000)
                    addView(Icons.IconView(context, if (k == "\u2713") "check" else "back", if (k == "\u2713") Color.WHITE else t.text),
                        FrameLayout.LayoutParams(U.dp(context, 26), U.dp(context, 26), Gravity.CENTER))
                } else U.text(this, k, 26f).apply {
                    gravity = Gravity.CENTER; background = U.ripple(context, U.round(context, t.surface, 37), 0x33000000)
                }
                cell.setOnClickListener {
                    when (k) {
                        "\u232b" -> if (sb.isNotEmpty()) sb.deleteCharAt(sb.length - 1)
                        "\u2713" -> if (sb.length >= 4) {
                            val c = sb.toString(); sb.clear(); refresh()
                            onSubmit(c) { shake(dots) }
                        } else { toast("At least 4 digits"); shake(dots) }
                        else -> if (sb.length < 8) sb.append(k)
                    }
                    cell.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    refresh()
                }
                row.addView(cell, LinearLayout.LayoutParams(size, size).apply { setMargins(U.dp(this@VaultActivity, 8), U.dp(this@VaultActivity, 6), U.dp(this@VaultActivity, 8), U.dp(this@VaultActivity, 6)) })
            }
            pad.addView(row)
        }
        col.addView(pad)
        return col
    }

    /** [onDone] gets the pattern and a function that flashes the pattern red for a wrong entry. */
    private fun patternPage(title: String, sub: String, minDots: Int, onDone: (String, () -> Unit) -> Unit): View {
        val pv = PatternView(this)
        pv.onDone = { code ->
            if (code.split("-").size < minDots) { toast("Connect at least $minDots dots"); pv.flashError() }
            else onDone(code) { pv.flashError() }
        }
        val col = centered(heading(title, sub))
        col.addView(pv, LinearLayout.LayoutParams(U.dp(this, 300), U.dp(this, 300)))
        return col
    }

    // ---------- the box ----------
    private fun lockNow() { Vault.lockNow(this); selected.clear(); bioAutoTried = true; unlockMode = null; showUnlock() }

    private fun showVault() {
        val t = Th.cur
        backAction = null
        val all = Vault.entries(this)
        fun kind(n: String) = U.ext(n).let { if (it in U.IMAGE) 1 else if (it in U.VIDEO) 2 else 3 }
        val scope = all.filter { it.folder == cur }
        val prefix = if (cur.isEmpty()) "" else "$cur/"
        val folders = all.filter { it.folder.isNotEmpty() && it.folder.startsWith(prefix) && it.folder != cur }
            .groupBy { prefix + it.folder.removePrefix(prefix).substringBefore('/') }
        val shown = scope.filter { filter == 0 || kind(it.name) == filter }
        items.clear(); items.addAll(shown.map { FileItem(it.name, it.file.path, false, it.file.length(), it.time) })
        selected.retainAll(items.map { it.path }.toSet())

        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (all.isNotEmpty()) body.addView(summary(all))
        if (cur.isNotEmpty()) body.addView(crumb())
        if (folders.isNotEmpty()) body.addView(folderStrip(folders))
        val chips = LinearLayout(this).apply { setPadding(U.dp(context, 10), U.dp(context, 8), U.dp(context, 10), U.dp(context, 4)) }
        if (scope.isNotEmpty()) {
            listOf("All" to 0, "Photos" to 1, "Videos" to 2, "Other" to 3).forEach { (n, k) ->
                val c = scope.count { k == 0 || kind(it.name) == k }
                chips.addView(U.text(this, "$n  $c", 13f, if (filter == k) Color.WHITE else t.text).apply {
                    setPadding(U.dp(context, 14), U.dp(context, 7), U.dp(context, 14), U.dp(context, 7))
                    background = if (filter == k) gradient().apply { cornerRadius = U.dp(context, 20).toFloat() } else U.round(context, t.surface, 20)
                    setOnClickListener { filter = k; selected.clear(); showVault() }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(this@VaultActivity, 6) })
            }
            body.addView(chips)
        }

        val adapter = FileAdapter(this, items, selected).apply { grid = true }
        val content = FrameLayout(this)
        if (items.isEmpty()) { if (folders.isEmpty()) content.addView(emptyState(all.isEmpty()), FrameLayout.LayoutParams(-1, -1)) }
        else content.addView(GridView(this).apply {
            numColumns = GridView.AUTO_FIT; columnWidth = U.fDp(context, 100, 62); stretchMode = GridView.STRETCH_COLUMN_WIDTH
            clipToPadding = false; setPadding(0, 0, 0, U.dp(context, 92))
            this.adapter = adapter
            setOnItemClickListener { _, _, i, _ -> click(items[i], adapter) }
            setOnItemLongClickListener { _, _, i, _ -> toggle(items[i], adapter); true }
        }, FrameLayout.LayoutParams(-1, -1))
        val pill = LinearLayout(this).apply {
            gravity = Gravity.CENTER; elevation = U.dp(context, 8).toFloat()
            setPadding(U.dp(context, 20), U.dp(context, 14), U.dp(context, 22), U.dp(context, 14))
            background = gradient().apply { cornerRadius = U.dp(context, 28).toFloat() }
            addView(Icons.IconView(context, "plus", Color.WHITE), LinearLayout.LayoutParams(U.dp(context, 20), U.dp(context, 20)).apply { rightMargin = U.dp(context, 8) })
            addView(U.text(context, "Add files", 15f, Color.WHITE).apply { setTypeface(typeface, Typeface.BOLD) })
            setOnClickListener { addSheet() }
            Anim.press(this)
        }
        fab = pill
        content.addView(pill, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, U.dp(this@VaultActivity, 18), U.dp(this@VaultActivity, 18)) })
        body.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))

        val bar = LinearLayout(this).apply { background = gradient(); visibility = View.GONE }
        selBar = bar; body.addView(bar)
        screen("\ud83d\udc76 BABY BOX", body, listOf("\u2699" to { lockOptions() }, "\ud83d\udd13" to { lockNow() }))
        if (cur.isNotEmpty()) backAction = { cur = cur.substringBeforeLast('/', ""); selected.clear(); showVault() }
        updateBar(adapter)
        Anim.pop(pill, 150)
    }

    private fun crumb(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(U.dp(context, 14), U.dp(context, 10), U.dp(context, 14), U.dp(context, 2))
        addView(Icons.IconView(context, "folder", Th.cur.accent), LinearLayout.LayoutParams(U.dp(context, 20), U.dp(context, 20)))
        addView(U.text(context, cur.replace("/", "  \u203a  "), 14f).apply { setTypeface(typeface, Typeface.BOLD); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.START; setPadding(U.dp(context, 8), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(U.text(context, "Back", 13f, Th.cur.accent).apply { setPadding(U.dp(context, 10), U.dp(context, 6), U.dp(context, 4), U.dp(context, 6)) })
        setOnClickListener { cur = cur.substringBeforeLast('/', ""); selected.clear(); showVault() }
    }

    /** Folders hidden in BABY BOX, as a strip of cards. Tap to open, long-press for more. */
    private fun folderStrip(folders: Map<String, List<Vault.Entry>>): View = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        val row = LinearLayout(context).apply { setPadding(U.dp(context, 10), U.dp(context, 10), U.dp(context, 10), U.dp(context, 2)) }
        folders.entries.sortedBy { it.key.lowercase() }.forEach { (full, list) ->
            row.addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                background = U.ripple(context, U.round(context, Th.cur.surface, U.fRaw(16, 10)), 0x33000000)
                setPadding(U.fDp(context, 8, 5), U.fDp(context, 12, 6), U.fDp(context, 8, 5), U.fDp(context, 10, 5))
                val vTileDp = U.fRaw(46, 28)
                addView(U.iconTile(context, "folder", 0xFFFFA726.toInt(), vTileDp, U.fRaw(14, 8)), LinearLayout.LayoutParams(U.dp(context, vTileDp), U.dp(context, vTileDp)))
                addView(U.text(context, full.substringAfterLast('/'), 12f).apply { maxLines = 1; gravity = Gravity.CENTER; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, U.fDp(context, 6, 3), 0, 0) }, LinearLayout.LayoutParams(-1, -2))
                addView(U.text(context, "${list.size} item${if (list.size == 1) "" else "s"}", 10f, Th.cur.sub).apply { gravity = Gravity.CENTER })
                setOnClickListener { cur = full; selected.clear(); showVault() }
                setOnLongClickListener { folderSheet(full); true }
                Anim.press(this, 0.95f)
            }, LinearLayout.LayoutParams(U.fDp(context, 96, 62), -2).apply { rightMargin = U.fDp(context, 8, 5) })
        }
        addView(row)
    }

    private fun under(full: String) = Vault.entries(this).filter { it.folder == full || it.folder.startsWith("$full/") }

    private fun folderSheet(full: String) = sheet("\ud83d\udcc1 " + full.substringAfterLast('/'), listOf(
        row("wifi", "Send with MWC SHARE") { Vault.share(this, under(full)) },
        row("rotate", "Restore folder") { selected.clear(); selected.addAll(under(full).map { it.file.path }); restore() },
        row("trash", "Delete folder") { selected.clear(); selected.addAll(under(full).map { it.file.path }); deleteSel() }))

    private fun summary(all: List<Vault.Entry>): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = gradient().apply { cornerRadius = U.dp(context, 18).toFloat() }
        setPadding(U.dp(context, 16), U.dp(context, 14), U.dp(context, 16), U.dp(context, 14))
        addView(logo(44).also { it.alpha = 0.95f }, LinearLayout.LayoutParams(U.dp(context, 44), U.dp(context, 44)))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 14), 0, 0, 0)
            addView(U.text(context, "${all.size} item${if (all.size == 1) "" else "s"} hidden", 17f, Color.WHITE).apply { setTypeface(typeface, Typeface.BOLD) })
            val locks = listOfNotNull(if (Vault.has(context, "pin")) "PIN" else null, if (Vault.has(context, "pattern")) "Pattern" else null,
                if (Vault.bioOn(context) && bioAvailable()) "Fingerprint" else null).joinToString(" \u00b7 ")
            addView(U.text(context, "${U.size(all.sumOf { it.file.length() })} \u00b7 locked with $locks", 12f, 0xDDFFFFFF.toInt()))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(U.dp(context, 12), U.dp(context, 10), U.dp(context, 12), U.dp(context, 2)) }
    }

    private fun emptyState(boxEmpty: Boolean): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(U.dp(context, 32), 0, U.dp(context, 32), U.dp(context, 60))
        if (boxEmpty) {
            addView(logo(96), LinearLayout.LayoutParams(U.dp(context, 96), U.dp(context, 96)).apply { bottomMargin = U.dp(context, 18) })
            addView(U.text(context, "BABY BOX is empty", 20f).apply { gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD) })
            addView(U.text(context, "Tap \u201cAdd files\u201d to hide photos, videos, music and documents. Only you can open them with your PIN or pattern.", 13f, Th.cur.sub)
                .apply { gravity = Gravity.CENTER; setPadding(0, U.dp(context, 8), 0, U.dp(context, 20)) })
            addView(U.button(context, "Add files") { addSheet() }, LinearLayout.LayoutParams(U.dp(context, 200), -2))
        } else addView(U.text(context, "Nothing here yet in this filter.", 14f, Th.cur.sub).apply { gravity = Gravity.CENTER })
    }

    private fun toggle(f: FileItem, ad: FileAdapter) { if (!selected.add(f.path)) selected.remove(f.path); ad.notifyDataSetChanged(); updateBar(ad) }

    private fun updateBar(ad: FileAdapter) {
        val bar = selBar ?: return
        bar.removeAllViews()
        if (selected.isEmpty()) { bar.visibility = View.GONE; fab?.visibility = View.VISIBLE; return }
        bar.visibility = View.VISIBLE; fab?.visibility = View.GONE
        fun b(icon: String, label: String, fn: () -> Unit) = bar.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(0, U.dp(context, 8), 0, U.dp(context, 8))
            background = U.ripple(context, null, 0x44FFFFFF)
            addView(Icons.IconView(context, icon, Color.WHITE), LinearLayout.LayoutParams(U.dp(context, 22), U.dp(context, 22)))
            addView(U.text(context, label, 11f, Color.WHITE).apply { gravity = Gravity.CENTER })
            setOnClickListener { fn() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(U.text(this, "${selected.size} selected", 13f, Color.WHITE).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, -1, 1.2f))
        b("rotate", "Restore") { restore() }
        b("trash", "Delete") { deleteSel() }
        b("more", "More") {
            sheet("More", listOf(row("wifi", "Send with MWC SHARE") { Vault.share(this, Vault.entries(this).filter { it.file.path in selected }) }))
        }
        b("check", "All") { selected.addAll(items.map { it.path }); ad.notifyDataSetChanged(); updateBar(ad) }
        b("close", "Cancel") { selected.clear(); ad.notifyDataSetChanged(); updateBar(ad) }
    }

    override fun onBackPressed() {
        val ba = backAction
        when {
            ba != null -> ba()
            selected.isNotEmpty() -> { selected.clear(); showVault() }
            else -> super.onBackPressed()
        }
    }

    private fun click(f: FileItem, ad: FileAdapter) {
        if (selected.isNotEmpty()) return toggle(f, ad)
        val ext = U.ext(f.name)
        val realFile = File(f.path)
        Thread {
            val viewFile = Vault.openTempDecrypted(this, realFile, f.name)
            if (viewFile == null) {
                runOnUiThread { toast("Could not decrypt file") }
                return@Thread
            }
            val imgPairs = if (ext in U.IMAGE) {
                items.filter { U.ext(it.name) in U.IMAGE }.mapNotNull { it2 ->
                    Vault.openTempDecrypted(this, File(it2.path), it2.name)?.path?.let { p -> it2.path to p }
                }
            } else emptyList()
            runOnUiThread {
                Vault.lastLeave = System.currentTimeMillis()
                when {
                    ext in U.IMAGE -> {
                        val imgs = imgPairs.map { it.second }
                        val idx = imgPairs.indexOfFirst { it.first == f.path }.coerceAtLeast(0)
                        if (imgs.isEmpty()) toast("Could not decrypt image")
                        else startActivity(Intent(this, ImageViewerActivity::class.java)
                            .putStringArrayListExtra("list", ArrayList(imgs))
                            .putExtra("index", idx).putExtra("vault", true))
                    }
                    ext in U.VIDEO -> startActivity(Intent(this, VideoActivity::class.java).putExtra("path", viewFile.path).putExtra("vault", true))
                    ext in U.AUDIO -> startActivity(Intent(this, MusicActivity::class.java).putExtra("path", viewFile.path))
                    ext == "pdf" -> startActivity(Intent(this, PdfViewerActivity::class.java).putExtra("path", viewFile.path).putExtra("title", f.name))
                    U.isTextFile(File(f.name)) -> startActivity(Intent(this, TextEditorActivity::class.java).putExtra("path", viewFile.path))
                    else -> toast("Long-press \u2192 Restore to open this file")
                }
            }
        }.start()
    }

    // ---------- bottom sheets ----------
    private fun row(icon: String, label: String, fn: () -> Unit) = Triple(icon, label, fn)

    private fun sheet(title: String, rows: List<Triple<String, String, () -> Unit>>, colors: List<Int> = emptyList()) {
        val t = Th.cur
        val d = Dialog(this)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 16), U.dp(context, 16), U.dp(context, 16), U.dp(context, 10))
            background = U.round(context, t.bg, 24)
        }
        col.addView(U.text(this, title, 18f).apply { setTypeface(typeface, Typeface.BOLD); setPadding(U.dp(context, 4), 0, 0, U.dp(context, 8)) })
        rows.forEachIndexed { i, (icon, label, fn) ->
            col.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(U.dp(context, 8), U.dp(context, 10), U.dp(context, 8), U.dp(context, 10))
                background = U.ripple(context, null, 0x22000000)
                addView(U.iconTile(context, icon, colors.getOrElse(i) { if (i % 2 == 0) PINK else VIOLET }, 40, 12), LinearLayout.LayoutParams(U.dp(context, 40), U.dp(context, 40)))
                addView(U.text(context, label, 15f).apply { setPadding(U.dp(context, 14), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
                setOnClickListener { d.dismiss(); fn() }
            })
        }
        d.setContentView(col)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout((resources.displayMetrics.widthPixels * 0.92f).toInt(), WindowManager.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
        }
        d.show()
    }

    private fun addSheet() = sheet("Add to BABY BOX \ud83d\udc76", listOf(
        row("image", "Photos") { pick(1, "Photos") },
        row("film", "Videos") { pick(3, "Videos") },
        row("music", "Music") { pick(2, "Music") },
        row("doc", "Documents") { pick(4, "Documents") },
        row("folder", "Any file or folder") { pick(0, "All files") }))

    private fun pick(cat: Int, title: String) {
        PickState.sel.clear()
        Vault.lastLeave = System.currentTimeMillis()
        startActivityForResult(Intent(this, FileListActivity::class.java).putExtra("pick", true).putExtra("cat", cat).putExtra("title", title), 61)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req != 61) return
        Vault.lastLeave = System.currentTimeMillis()
        val paths = data?.getStringArrayExtra("paths")
        PickState.sel.clear()
        if (res == RESULT_OK && paths != null && paths.isNotEmpty()) moveIn(paths.map { File(it) })
    }

    private fun moveIn(files: List<File>) {
        Thread {
            val total = files.sumOf { FileOps.sizeOf(it) }
            runOnUiThread {
                val t = Transfer(this, "Moving to BABY BOX\u2026", total); t.show()
                Thread {
                    val n = Vault.addAll(this, files, t)
                    val msg = t.finish()
                    runOnUiThread { toast("$n file(s) hidden in BABY BOX \u00b7 $msg"); Vault.lastLeave = System.currentTimeMillis(); showVault() }
                }.start()
            }
        }.start()
    }

    private fun lockOptions() {
        val rows = mutableListOf<Triple<String, String, () -> Unit>>()
        val pin = Vault.has(this, "pin"); val pat = Vault.has(this, "pattern")
        rows.add(row("keypad", if (pin) "Change PIN" else "Add a PIN") { setupLock("pin", true) })
        rows.add(row("pattern", if (pat) "Change pattern" else "Add a pattern") { setupLock("pattern", true) })
        if (pin && pat) {
            rows.add(row("lock", "Open with ${if (Vault.type(this) == "pin") "pattern" else "PIN"} first") { Vault.setPrimary(this, if (Vault.type(this) == "pin") "pattern" else "pin"); toast("Done") })
            rows.add(row("trash", "Remove PIN") { removeLock("pin") })
            rows.add(row("trash", "Remove pattern") { removeLock("pattern") })
        }
        rows.add(row("info", "New recovery code") { showRecoveryCode(Vault.newRecoveryCode(this)) })
        if (bioAvailable()) rows.add(row("fingerprint", if (Vault.bioOn(this)) "Turn fingerprint OFF" else "Turn fingerprint ON") { toggleBio() })
        sheet("BABY BOX lock", rows)
    }

    private fun removeLock(type: String) {
        AlertDialog.Builder(this).setMessage("Remove your ${if (type == "pin") "PIN" else "pattern"}? You can still open BABY BOX with the other lock.")
            .setPositiveButton("Remove") { _, _ -> if (Vault.removeLock(this, type)) { toast("Removed"); showVault() } else toast("Keep at least one lock") }
            .setNegativeButton("Cancel", null).show()
    }

    private fun restore() {
        val list = Vault.entries(this).filter { it.file.path in selected }
        selected.clear()
        Thread {
            val total = list.sumOf { it.file.length() }
            runOnUiThread {
                val t = Transfer(this, "Restoring\u2026", total); t.show()
                Thread {
                    var ok = 0
                    for (e in list) { if (t.cancelled) break; if (Vault.restore(this, e, t)) ok++ }
                    val msg = t.finish()
                    runOnUiThread { toast("Restored $ok file(s) \u00b7 $msg"); showVault() }
                }.start()
            }
        }.start()
    }

    private fun deleteSel() {
        val paths = selected.toList()
        AlertDialog.Builder(this).setMessage("Permanently delete ${paths.size} item(s) from BABY BOX? This cannot be undone.")
            .setPositiveButton("Delete") { _, _ ->
                selected.clear()
                Thread { paths.forEach { Vault.delete(this, it) }; runOnUiThread { showVault() } }.start()
            }.setNegativeButton("Cancel", null).show()
    }
}
