package com.hallan.hotmanager

import android.accounts.Account
import android.accounts.AccountManager
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.webkit.MimeTypeMap
import android.widget.*
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.UserRecoverableAuthException
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import java.io.File
import java.security.MessageDigest
import java.text.DateFormat
import java.util.Date

/**
 * Cloud & Remote storage browser (Google Drive, FTP, FTPS, SFTP).
 * Supports full file & folder create, copy, move, rename, delete, search, Phone <-> Cloud transfers,
 * and reliable Google sign-in with fallback & OAuth diagnostics.
 */
class RemoteActivity : BaseActivity() {
    private companion object {
        const val REQ_AUTH = 81
        const val REQ_PICK = 82
        const val REQ_ACCT = 83
        const val REQ_RECOVER = 84
        const val REQ_SAF_FALLBACK = 85
        const val REQ_EDIT = 86
        const val DRIVE_SCOPE = "oauth2:https://www.googleapis.com/auth/drive"
    }

    private lateinit var profile: Profile
    private var fs: RemoteFs? = null
    private var currentToken: String? = null
    private var pendingAccount: Account? = null
    private var authRetries = 0
    private val stack = ArrayList<Pair<String, String>>()     // folder id, display name
    private val items = mutableListOf<RItem>()
    private val rows = mutableListOf<Pair<String, String>>()
    private val selected = LinkedHashSet<String>()
    private var selectMode = false

    private lateinit var adapter: Rows
    private lateinit var holder: FrameLayout
    private lateinit var listView: ListView
    private lateinit var statusBox: LinearLayout
    private lateinit var selBar: LinearLayout
    private val net = java.util.concurrent.Executors.newSingleThreadExecutor()

    private var editItem: RItem? = null
    private var editTempFile: File? = null
    private var editBeforeMtime = 0L

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val key = intent.getStringExtra("key") ?: run { finish(); return }
        profile = Remotes.load(this).firstOrNull { it.key == key } ?: run { finish(); return }

        val root = newRoot(
            profile.label,
            listOf(
                "search" to { searchPrompt() },
                "paste" to { pasteHere() },
                "plus" to { addMenu() },
                "check" to { toggleSelectMode() }
            )
        )
        holder = FrameLayout(this)
        root.addView(holder, LinearLayout.LayoutParams(-1, 0, 1f))
        selBar = LinearLayout(this).apply { visibility = View.GONE }
        root.addView(selBar)
        addMini(root)
        setContentView(root)

        adapter = Rows(this, rows)
        listView = ListView(this).apply {
            divider = null
            adapter = this@RemoteActivity.adapter
            setOnItemClickListener { _, _, i, _ ->
                if (selectMode || selected.isNotEmpty()) toggleSelection(items[i]) else click(items[i])
            }
            setOnItemLongClickListener { _, _, i, _ ->
                if (selectMode) toggleSelection(items[i]) else menu(items[i])
                true
            }
        }
        statusBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(U.dp(context, 24), U.dp(context, 24), U.dp(context, 24), U.dp(context, 24))
        }
        holder.addView(listView, FrameLayout.LayoutParams(-1, -1))
        holder.addView(ScrollView(this).apply { addView(statusBox) }, FrameLayout.LayoutParams(-1, -1))

        connect()
    }

    override fun onDestroy() {
        val f = fs
        if (f != null) Thread { f.close() }.start()
        net.shutdownNow()
        super.onDestroy()
    }

    // ---------- status & authentication ----------

    private fun showConnecting(msg: String) {
        val t = Th.cur
        barTitle?.text = profile.label
        listView.visibility = View.GONE
        (statusBox.parent as View).visibility = View.VISIBLE
        statusBox.removeAllViews()
        statusBox.addView(ProgressBar(this))
        statusBox.addView(U.text(this, msg, 15f).apply {
            gravity = Gravity.CENTER; typeface = Fonts.face(Typeface.BOLD)
            setPadding(0, U.dp(context, 14), 0, U.dp(context, 4))
        })
        statusBox.addView(U.text(this, "Waiting for account authorization or server handshake\u2026", 12.5f, t.sub).apply {
            gravity = Gravity.CENTER
        })
    }

    private fun showAuthHelp(reason: String) {
        val t = Th.cur
        barTitle?.text = profile.label
        listView.visibility = View.GONE
        (statusBox.parent as View).visibility = View.VISIBLE
        statusBox.removeAllViews()

        statusBox.addView(Icons.view(this, "cloud", 48, 0xFF4285F4.toInt()), LinearLayout.LayoutParams(U.dp(this, 48), U.dp(this, 48)))
        statusBox.addView(U.text(this, "Google Drive Sign-In", 19f).apply {
            typeface = Fonts.face(Typeface.BOLD); gravity = Gravity.CENTER
            setPadding(0, U.dp(context, 10), 0, U.dp(context, 4))
        })
        statusBox.addView(U.text(this, reason, 13f, t.sub).apply {
            gravity = Gravity.CENTER; setPadding(0, 0, 0, U.dp(context, 14))
        })

        fun actionBtn(label: String, bgCol: Int, fn: () -> Unit) = TextView(this).apply {
            text = label; textSize = 13.5f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            typeface = Fonts.face(Typeface.BOLD)
            setPadding(U.dp(context, 16), U.dp(context, 12), U.dp(context, 16), U.dp(context, 12))
            background = U.ripple(context, U.round(context, bgCol, 12), 0x44FFFFFF)
            setOnClickListener { fn() }
        }.also {
            statusBox.addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@RemoteActivity, 8) })
        }

        if (profile.type == "gdrive") {
            actionBtn("Sign in with Google Account", t.accent) { pickGoogleAccount() }
            actionBtn("Retry Google Drive Authorization", 0xFF4285F4.toInt()) { authRetries = 0; authorize() }
            actionBtn("Open via Google Drive App (Folder Picker)", 0xFF26A69A.toInt()) { openViaDriveSaf() }
            actionBtn("Paste OAuth2 Access Token", 0xFF5C6BC0.toInt()) { promptTokenDialog() }

            val sha1 = appSha1()
            val diag = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = U.cardBg(context, t.surface, 12)
                setPadding(U.dp(context, 14), U.dp(context, 12), U.dp(context, 14), U.dp(context, 12))
                addView(U.eyebrow(context, "OAuth Setup Info (Google Cloud Console)", t.accent))
                addView(U.text(context, "Package: $packageName\nSHA-1: $sha1", 11.5f, t.sub).apply {
                    setPadding(0, U.dp(context, 6), 0, U.dp(context, 8))
                })
                addView(U.button(context, "Copy SHA-1 Fingerprint") {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("SHA-1", sha1))
                    toast("Copied SHA-1: $sha1")
                })
            }
            statusBox.addView(diag, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@RemoteActivity, 8) })
        } else {
            actionBtn("Retry Connection", t.accent) { connect() }
        }
    }

    private fun showBrowser() {
        (statusBox.parent as View).visibility = View.GONE
        listView.visibility = View.VISIBLE
    }

    private fun appSha1(): String = runCatching {
        val pi = if (Build.VERSION.SDK_INT >= 28) {
            packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
        }
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            pi.signingInfo?.apkContentsSigners ?: pi.signingInfo?.signingCertificateHistory
        } else {
            @Suppress("DEPRECATION")
            pi.signatures
        }
        val raw = sigs?.firstOrNull()?.toByteArray() ?: return@runCatching "unavailable"
        MessageDigest.getInstance("SHA-1").digest(raw).joinToString(":") { "%02X".format(it) }
    }.getOrDefault("unavailable")

    private fun connect() {
        authRetries = 0
        if (profile.type == "gdrive") {
            showConnecting("Signing in to Google Drive\u2026")
            authorize()
        } else {
            showConnecting("Connecting to ${profile.label}\u2026")
            open(null)
        }
    }

    private fun authorize() {
        showConnecting("Requesting Google Drive permission\u2026")
        val req = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive")))
            .build()
        Identity.getAuthorizationClient(this).authorize(req)
            .addOnSuccessListener { r ->
                val pi = r.pendingIntent
                val tok = r.accessToken
                when {
                    r.hasResolution() && pi != null -> {
                        try {
                            startIntentSenderForResult(pi.intentSender, REQ_AUTH, null, 0, 0, 0)
                        } catch (e: Exception) {
                            showAuthHelp("Could not open Google sign-in window: ${e.message ?: "unknown"}")
                        }
                    }
                    !tok.isNullOrBlank() -> open(tok)
                    else -> pickGoogleAccount()
                }
            }
            .addOnFailureListener { e ->
                val codeMsg = if (e is ApiException) " (Code ${e.statusCode})" else ""
                showAuthHelp("""Google authorization failed$codeMsg: ${e.message ?: "check Google Cloud Android OAuth client / SHA-1"}.

Try "Sign in with Google Account" or "Open via Google Drive App" below.""")
            }
    }

    private fun pickGoogleAccount() {
        runCatching {
            val i = AccountManager.newChooseAccountIntent(null, null, arrayOf("com.google"), null, null, null, null)
            startActivityForResult(i, REQ_ACCT)
        }.onFailure {
            showAuthHelp("No Google account picker available: ${it.message ?: "check Google Play Services"}")
        }
    }

    private fun fetchAccountToken(acct: Account) {
        pendingAccount = acct
        showConnecting("Connecting as ${acct.name}\u2026")
        Thread {
            try {
                val tok = GoogleAuthUtil.getToken(applicationContext, acct, DRIVE_SCOPE)
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) open(tok)
                }
            } catch (rec: UserRecoverableAuthException) {
                runOnUiThread {
                    rec.intent?.let { startActivityForResult(it, REQ_RECOVER) }
                        ?: showAuthHelp("Google requested additional consent for ${acct.name}.")
                }
            } catch (e: Exception) {
                runOnUiThread {
                    showAuthHelp("""Could not get Drive token for ${acct.name}: ${e.message ?: "OAuth client not registered for this APK SHA-1"}.

You can use "Open via Google Drive App" below without registering an OAuth client.""")
                }
            }
        }.start()
    }

    private fun promptTokenDialog() {
        val et = EditText(this).apply { hint = "Paste ya29.... OAuth2 Drive token" }
        AlertDialog.Builder(this)
            .setTitle("Access Token")
            .setMessage("Paste a Google Drive OAuth2 access token with drive scope:")
            .setView(et)
            .setPositiveButton("Connect") { _, _ ->
                val tok = et.text.toString().trim()
                if (tok.isNotEmpty()) open(tok) else toast("Token is empty")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openViaDriveSaf() {
        startActivityForResult(Saf.requestIntent(this, null), REQ_SAF_FALLBACK)
    }

    private fun open(token: String?) {
        currentToken = token
        Thread {
            val r = runCatching { Remotes.open(profile, token, this) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val f = r.getOrNull()
                if (f == null) {
                    val msg = r.exceptionOrNull()?.message ?: "connection error"
                    showAuthHelp("Could not connect: $msg")
                    return@runOnUiThread
                }
                fs = f
                showBrowser()
                stack.clear(); stack.add(f.rootId to profile.label)
                load()
            }
        }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        when (req) {
            REQ_AUTH -> {
                if (res != RESULT_OK || data == null) {
                    showAuthHelp("Google sign-in was cancelled. Tap below to sign in or browse via Google Drive app.")
                    return
                }
                val r = runCatching { Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data) }
                val tok = r.getOrNull()?.accessToken
                if (!tok.isNullOrBlank()) {
                    open(tok)
                } else {
                    val err = r.exceptionOrNull()?.message ?: "empty token"
                    showAuthHelp("Sign-in returned no access token ($err). Try Account Sign-In or Drive App Picker below.")
                }
            }
            REQ_ACCT -> {
                val name = data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
                val type = data?.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE) ?: "com.google"
                if (res == RESULT_OK && !name.isNullOrBlank()) {
                    fetchAccountToken(Account(name, type))
                } else {
                    showAuthHelp("Account selection cancelled.")
                }
            }
            REQ_RECOVER -> {
                val acct = pendingAccount
                if (res == RESULT_OK && acct != null) fetchAccountToken(acct)
                else showAuthHelp("Drive consent was not granted.")
            }
            REQ_SAF_FALLBACK -> {
                val uri = data?.data
                if (res == RESULT_OK && uri != null) {
                    val safKey = "cloud_" + System.currentTimeMillis()
                    Saf.saveTree(this, safKey, uri)
                    startActivity(Intent(this, SafBrowserActivity::class.java).putExtra("name", profile.label).putExtra("key", safKey))
                    finish()
                } else {
                    toast("No cloud folder selected")
                }
            }
            REQ_PICK -> {
                if (res == RESULT_OK && data != null) {
                    val uris = mutableListOf<Uri>()
                    data.clipData?.let { cd -> for (i in 0 until cd.itemCount) uris.add(cd.getItemAt(i).uri) }
                    data.data?.let { uris.add(it) }
                    uploadUris(uris)
                }
            }
            REQ_EDIT -> {
                val it = editItem
                val tmp = editTempFile
                if (it != null && tmp != null && tmp.exists() && tmp.lastModified() > editBeforeMtime) {
                    AlertDialog.Builder(this)
                        .setTitle("Save changes to cloud?")
                        .setMessage("Upload edited ${it.name} back to ${profile.label}?")
                        .setPositiveButton("Upload") { _, _ ->
                            val f = fs ?: return@setPositiveButton
                            withProgress("Updating cloud file\u2026", tmp.length(), { tr -> f.updateFile(it, tmp, tr) }) { ok, msg ->
                                tmp.delete()
                                toast(if (ok) "Saved to cloud \u00b7 $msg" else "Cloud update failed")
                                load()
                            }
                        }
                        .setNegativeButton("Discard") { _, _ -> tmp.delete() }
                        .show()
                } else {
                    tmp?.delete()
                }
                editItem = null; editTempFile = null
            }
        }
    }

    // ---------- listing & multi-select ----------

    private fun <T> call(work: (RemoteFs) -> T, done: (T) -> Unit) {
        val f = fs ?: return toast("Not connected")
        net.execute {
            val r = runCatching { work(f) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val e = r.exceptionOrNull()
                when {
                    e is AuthExpired -> {
                        val oldTok = currentToken
                        if (oldTok != null) Thread { runCatching { GoogleAuthUtil.clearToken(applicationContext, oldTok) } }.start()
                        if (authRetries < 1 && profile.type == "gdrive") {
                            authRetries++
                            toast("Session expired \u2014 reconnecting\u2026")
                            val acct = pendingAccount
                            if (acct != null) fetchAccountToken(acct) else authorize()
                        } else {
                            showAuthHelp("Google Drive session expired. Please sign in again.")
                        }
                    }
                    e != null -> toast("Failed: ${e.message ?: "network error"}")
                    else -> done(r.getOrThrow())
                }
            }
        }
    }

    private fun load() {
        val cur = stack.last().first
        barTitle?.text = stack.joinToString(" / ") { it.second }
        call({ it.list(cur) }) { list ->
            authRetries = 0
            renderItems(list)
            if (list.isEmpty()) toast("Empty folder")
        }
    }

    private fun renderItems(list: List<RItem>) {
        val sorted = list.sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
        val fmt = DateFormat.getDateInstance(DateFormat.MEDIUM)
        items.clear(); items.addAll(sorted)
        selected.retainAll(sorted.map { it.id }.toSet())
        rows.clear()
        sorted.forEach {
            val mark = if (selectMode || selected.isNotEmpty()) (if (it.id in selected) "\u2611  " else "\u2610  ") else ""
            val icon = if (it.dir) "\ud83d\udcc1  " else U.icon(it.name, false) + "  "
            val sub = (if (it.dir || it.size < 0) "" else U.size(it.size) + "  \u00b7  ") + (if (it.mtime > 0) fmt.format(Date(it.mtime)) else "")
            rows.add(mark + icon + it.name to sub)
        }
        adapter.notifyDataSetChanged()
        updateSelBar()
    }

    private fun toggleSelectMode() {
        selectMode = !selectMode
        if (!selectMode) selected.clear()
        renderItems(items.toList())
    }

    private fun toggleSelection(it: RItem) {
        if (!selected.add(it.id)) selected.remove(it.id)
        renderItems(items.toList())
    }

    private fun updateSelBar() {
        selBar.removeAllViews()
        val count = selected.size
        if (!selectMode && count == 0) { selBar.visibility = View.GONE; return }
        val t = Th.cur
        selBar.visibility = View.VISIBLE
        selBar.setBackgroundColor(t.surface)
        selBar.elevation = U.dp(this, 8).toFloat()

        fun btn(icon: String, label: String, tint: Int = t.text, fn: () -> Unit) = selBar.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(0, U.dp(context, 8), 0, U.dp(context, 8))
            background = U.ripple(context, null, 0x22000000)
            addView(Icons.IconView(context, icon, tint), LinearLayout.LayoutParams(U.dp(context, 20), U.dp(context, 20)))
            addView(U.text(context, label, 10.5f, tint).apply { gravity = Gravity.CENTER; setPadding(0, U.dp(context, 2), 0, 0) })
            setOnClickListener { fn() }
        }, LinearLayout.LayoutParams(0, -2, 1f))

        btn("check", "All (${items.size})") {
            if (selected.size == items.size) selected.clear() else selected.addAll(items.map { it.id })
            renderItems(items.toList())
        }
        btn("copy", "Copy") {
            val selItems = items.filter { it.id in selected }
            if (selItems.isEmpty()) return@btn toast("Select items first")
            stageCloudClip(selItems, move = false)
        }
        btn("move", "Move") {
            val selItems = items.filter { it.id in selected }
            if (selItems.isEmpty()) return@btn toast("Select items first")
            stageCloudClip(selItems, move = true)
        }
        btn("download", "To Phone") {
            val selItems = items.filter { it.id in selected }
            if (selItems.isEmpty()) return@btn toast("Select items first")
            copyBatchToPhone(selItems, moveFromCloud = false)
        }
        btn("trash", "Delete", 0xFFE53935.toInt()) {
            val selItems = items.filter { it.id in selected }
            if (selItems.isEmpty()) return@btn toast("Select items first")
            deleteBatch(selItems)
        }
    }

    override fun onBackPressed() {
        when {
            selectMode || selected.isNotEmpty() -> { selectMode = false; selected.clear(); renderItems(items.toList()) }
            stack.size > 1 -> { stack.removeAt(stack.size - 1); load() }
            else -> super.onBackPressed()
        }
    }

    // ---------- actions ----------

    private fun searchPrompt() {
        if (fs == null) return toast("Not connected yet")
        val et = EditText(this).apply { hint = "Search file or folder name\u2026" }
        AlertDialog.Builder(this).setTitle("Search ${profile.label}").setView(et)
            .setPositiveButton("Search") { _, _ ->
                val q = et.text.toString().trim()
                if (q.isEmpty()) return@setPositiveButton
                if (profile.type == "gdrive") {
                    barTitle?.text = "Search: $q"
                    call({ it.search(q) }) { res ->
                        renderItems(res)
                        if (res.isEmpty()) toast("No matching files in Google Drive")
                    }
                } else {
                    val filtered = items.filter { it.name.contains(q, ignoreCase = true) }
                    renderItems(filtered)
                    toast("${filtered.size} match(es) in current folder")
                }
            }
            .setNeutralButton("Reset") { _, _ -> load() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun withProgress(title: String, total: Long, work: (Transfer) -> Boolean, done: (Boolean, String) -> Unit) {
        val t = Transfer(this, title, total); t.show()
        Thread {
            val ok = runCatching { work(t) }.getOrDefault(false)
            val msg = t.finish()
            runOnUiThread { if (!isFinishing && !isDestroyed) done(ok && !t.cancelled, msg) }
        }.start()
    }

    private fun click(item: RItem) {
        if (item.dir) { stack.add(item.id to item.name); load(); return }
        val dest = FileOps.unique(File(cacheDir, "remote").apply { mkdirs() }, safe(item.name))
        downloadSingle(item, dest, "Opening\u2026") {
            if (U.isTextFile(dest)) {
                editItem = item
                editTempFile = dest
                editBeforeMtime = dest.lastModified()
                startActivityForResult(Intent(this, TextEditorActivity::class.java).putExtra("path", dest.path), REQ_EDIT)
            } else {
                Opener.open(this, dest.path)
            }
        }
    }

    private fun safe(n: String) = n.replace(Regex("[\\\\/:*?\"<>|]"), "_")

    private fun downloadSingle(it: RItem, dest: File, title: String, then: () -> Unit) {
        val f = fs ?: return
        withProgress(title, maxOf(it.size, 0L), { t -> f.download(it, dest, t) }) { ok, _ ->
            if (ok) then() else { dest.delete(); toast("Download failed or cancelled") }
        }
    }

    private fun downloadTree(f: RemoteFs, item: RItem, destDir: File, cb: Cb): Boolean {
        if (!item.dir) {
            val target = FileOps.unique(destDir, safe(item.name))
            return f.download(item, target, cb)
        }
        val subDir = File(destDir, safe(item.name)).apply { mkdirs() }
        if (!subDir.isDirectory) return false
        for (ch in f.list(item.id)) {
            if (!cb.onBytes(0)) return false
            if (!downloadTree(f, ch, subDir, cb)) return false
        }
        return true
    }

    private fun uploadTree(f: RemoteFs, src: File, destDirId: String, cb: Cb): Boolean {
        if (!src.isDirectory) return f.upload(src, destDirId, cb)
        val subId = f.mkdirAndReturnId(destDirId, src.name) ?: return false
        for (ch in src.listFiles() ?: emptyArray()) {
            if (!uploadTree(f, ch, subId, cb)) return false
        }
        return true
    }

    private fun menu(it: RItem) {
        val opts = arrayOf("Copy (Cloud)", "Move (Cloud)", "Copy to phone", "Move to phone", "Rename", "Delete")
        AlertDialog.Builder(this).setTitle(it.name).setItems(opts) { _, w ->
            when (w) {
                0 -> stageCloudClip(listOf(it), move = false)
                1 -> stageCloudClip(listOf(it), move = true)
                2 -> copyBatchToPhone(listOf(it), moveFromCloud = false)
                3 -> copyBatchToPhone(listOf(it), moveFromCloud = true)
                4 -> rename(it)
                5 -> deleteBatch(listOf(it))
            }
        }.show()
    }

    private fun stageCloudClip(list: List<RItem>, move: Boolean) {
        CloudClip.profileKey = profile.key
        CloudClip.fromDirId = stack.last().first
        CloudClip.items = list
        CloudClip.move = move
        Clip.items = emptyList() // Avoid ambiguity with phone clipboard
        selectMode = false; selected.clear(); renderItems(items.toList())
        toast("${if (move) "Ready to move" else "Copied"} ${list.size} item(s). Open target cloud folder and tap Paste.")
    }

    private fun copyBatchToPhone(list: List<RItem>, moveFromCloud: Boolean) {
        val f = fs ?: return
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), safe(profile.label)).apply { mkdirs() }
        val total = list.sumOf { maxOf(it.size, 0L) }
        val label = if (moveFromCloud) "Moving to phone\u2026" else "Copying to phone\u2026"
        withProgress(label, total, { tr ->
            var all = true
            for (item in list) {
                if (tr.cancelled) { all = false; break }
                if (!downloadTree(f, item, dir, tr)) { all = false; break }
                if (moveFromCloud) f.delete(item)
            }
            all
        }) { ok, msg ->
            selectMode = false; selected.clear()
            android.media.MediaScannerConnection.scanFile(this, arrayOf(dir.path), null, null); Scan.invalidate()
            toast(if (ok) "${if (moveFromCloud) "Moved" else "Copied"} to Download/${dir.name} \u00b7 $msg" else "Transfer failed or cancelled")
            if (moveFromCloud) load() else renderItems(items.toList())
        }
    }

    private fun rename(it: RItem) {
        val et = EditText(this).apply { setText(it.rawName); setSelection(text.length) }
        AlertDialog.Builder(this).setTitle("Rename").setView(et).setPositiveButton("OK") { _, _ ->
            val n = et.text.toString().trim()
            if (n.isEmpty() || n.contains('/')) return@setPositiveButton
            call({ f -> f.rename(it, n) }) { ok -> if (!ok) toast("Rename failed"); load() }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun deleteBatch(list: List<RItem>) {
        val msg = if (profile.type == "gdrive") {
            if (list.size == 1) "Move ${list[0].name} to the Google Drive bin?" else "Move ${list.size} items to the Google Drive bin?"
        } else {
            if (list.size == 1) "Delete ${list[0].name} from the server permanently?" else "Delete ${list.size} items from the server permanently?"
        }
        AlertDialog.Builder(this).setTitle("Delete").setMessage(msg)
            .setPositiveButton("Delete") { _, _ ->
                call({ f ->
                    var all = true
                    for (it in list) if (!f.delete(it)) all = false
                    all
                }) { ok ->
                    selectMode = false; selected.clear()
                    if (!ok) toast("Some items could not be deleted") else toast("Deleted ${list.size} item(s)")
                    load()
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun addMenu() {
        if (fs == null) return toast("Not connected yet")
        val opts = mutableListOf("New folder", "New file", "Upload files from phone")
        val pasteLabel = when {
            CloudClip.items.isNotEmpty() && CloudClip.profileKey == profile.key ->
                "Paste ${CloudClip.items.size} cloud item(s) (${if (CloudClip.move) "Move" else "Copy"})"
            Clip.items.isNotEmpty() ->
                "Paste ${Clip.items.size} phone item(s) (${if (Clip.move) "Move" else "Copy"})"
            else -> "Paste copied items here"
        }
        opts.add(pasteLabel)
        AlertDialog.Builder(this).setTitle("Cloud Actions").setItems(opts.toTypedArray()) { _, w ->
            when (w) {
                0 -> newFolder()
                1 -> newFile()
                2 -> startActivityForResult(
                    Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true),
                    REQ_PICK
                )
                3 -> pasteHere()
            }
        }.show()
    }

    private fun newFolder() {
        val et = EditText(this).apply { hint = "Folder name" }
        AlertDialog.Builder(this).setTitle("New folder").setView(et).setPositiveButton("Create") { _, _ ->
            val n = et.text.toString().trim()
            if (n.isEmpty() || n.contains('/')) return@setPositiveButton
            val cur = stack.last().first
            call({ f -> f.mkdir(cur, n) }) { ok -> if (!ok) toast("Could not create the folder"); load() }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun newFile() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(context, 20), U.dp(context, 10), U.dp(context, 20), 0)
        }
        val nameEt = EditText(this).apply { hint = "File name (e.g. notes.txt, script.py)" }
        val bodyEt = EditText(this).apply { hint = "Initial text (optional)"; minLines = 3 }
        box.addView(nameEt)
        box.addView(bodyEt, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@RemoteActivity, 8) })

        AlertDialog.Builder(this).setTitle("New cloud file").setView(box).setPositiveButton("Create") { _, _ ->
            val n = nameEt.text.toString().trim()
            if (n.isEmpty() || n.contains('/')) return@setPositiveButton toast("Enter a valid filename")
            val cur = stack.last().first
            val data = bodyEt.text.toString().toByteArray(Charsets.UTF_8)
            val ext = n.substringAfterLast('.', "").lowercase()
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "text/plain"
            call({ f -> f.createFile(cur, n, data, mime) }) { ok ->
                if (!ok) toast("Could not create the file") else toast("Created $n")
                load()
            }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun pasteHere() {
        val f = fs ?: return toast("Not connected yet")
        val destDirId = stack.last().first

        if (CloudClip.items.isNotEmpty() && CloudClip.profileKey == profile.key) {
            val clipList = CloudClip.items.toList()
            val fromDir = CloudClip.fromDirId
            val isMove = CloudClip.move
            val verb = if (isMove) "Moving" else "Copying"
            withProgress("$verb inside cloud\u2026", clipList.sumOf { maxOf(it.size, 0L) }, { tr ->
                var all = true
                for (item in clipList) {
                    if (tr.cancelled) { all = false; break }
                    val ok = if (isMove) f.moveWithin(item, fromDir, destDirId) else f.copyWithin(item, destDirId)
                    if (!ok) { all = false; break }
                }
                all
            }) { ok, _ ->
                if (ok) CloudClip.clear()
                toast(if (ok) "${if (isMove) "Moved" else "Copied"} ${clipList.size} item(s)" else "Cloud operation failed")
                load()
            }
            return
        }

        if (Clip.items.isEmpty()) return toast("First copy or move files/folders (from phone or cloud), then tap Paste")
        val files = Clip.items.map { File(it) }.filter { it.exists() }
        if (files.isEmpty()) return toast("Source files no longer exist")
        uploadLocalList(files, temp = false, moveLocal = Clip.move)
    }

    private fun uploadUris(uris: List<Uri>) {
        val tmpDir = File(cacheDir, "upload").apply { deleteRecursively(); mkdirs() }
        Thread {
            val files = uris.mapNotNull { u ->
                var name = "file"
                contentResolver.query(u, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (i >= 0) name = c.getString(i) ?: name
                    }
                }
                val f = File(tmpDir, safe(name))
                runCatching { contentResolver.openInputStream(u)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } }; f }.getOrNull()
            }
            runOnUiThread {
                if (files.isEmpty()) toast("Could not read those files") else uploadLocalList(files, temp = true, moveLocal = false)
            }
        }.start()
    }

    private fun uploadLocalList(files: List<File>, temp: Boolean, moveLocal: Boolean) {
        val f = fs ?: return
        val dir = stack.last().first
        val total = files.sumOf { FileOps.sizeOf(it) }
        val verb = if (moveLocal) "Moving to cloud\u2026" else "Uploading\u2026"
        withProgress(verb, total, { t ->
            var all = true
            for (x in files) {
                if (t.cancelled) { all = false; break }
                if (!uploadTree(f, x, dir, t)) { all = false; break }
            }
            if (temp) files.forEach { it.deleteRecursively() }
            else if (all && moveLocal) files.forEach { it.deleteRecursively() }
            all
        }) { ok, msg ->
            if (ok && moveLocal) Clip.items = emptyList()
            toast(if (ok) "${if (moveLocal) "Moved" else "Uploaded"} \u00b7 $msg" else "Transfer failed or cancelled")
            load()
        }
    }
}
