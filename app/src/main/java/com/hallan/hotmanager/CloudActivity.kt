package com.hallan.hotmanager

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.Gravity
import android.widget.*

/**
 * Cloud drives (Google Drive, OneDrive, Dropbox...) through Android's own document picker. No sign-in code or API keys:
 * the cloud app's account is used, and several accounts can be added side by side. Each location opens in [SafBrowserActivity].
 */
class CloudActivity : BaseActivity() {
    private companion object { const val REQ = 71; const val LIST = "cloud_list" }

    private class Loc(val key: String, val label: String, val uri: String, val provider: String)

    private lateinit var col: LinearLayout

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = newRoot("Cloud", listOf("\uff0b" to { add() }))
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(col) }, LinearLayout.LayoutParams(-1, 0, 1f))
        addMini(root)
        setContentView(root)
    }

    override fun onResume() { super.onResume(); refresh() }

    private fun load(): MutableList<Loc> = (U.prefs(this).getString(LIST, "") ?: "").lines().mapNotNull {
        val p = it.split("\t"); if (p.size >= 4) Loc(p[0], p[1], p[2], p[3]) else null
    }.toMutableList()

    private fun save(l: List<Loc>) = U.prefs(this).edit().putString(LIST, l.joinToString("\n") { "${it.key}\t${it.label.replace('\t', ' ')}\t${it.uri}\t${it.provider}" }).apply()

    private fun providerOf(u: Uri): String {
        val a = (u.authority ?: "").lowercase()
        return when {
            "docs" in a || "google" in a -> "Google Drive"
            "skydrive" in a || "microsoft" in a || "onedrive" in a -> "OneDrive"
            "dropbox" in a -> "Dropbox"
            "mega" in a -> "MEGA"
            "box" in a -> "Box"
            "nextcloud" in a -> "Nextcloud"
            else -> "Cloud"
        }
    }

    private fun colorOf(p: String) = when (p) {
        "Google Drive" -> 0xFF4285F4.toInt(); "OneDrive" -> 0xFF0078D4.toInt(); "Dropbox" -> 0xFF0061FF.toInt()
        "MEGA" -> 0xFFD9272E.toInt(); "Box" -> 0xFF0061D5.toInt(); else -> 0xFF26A69A.toInt()
    }

    private fun refresh() {
        val t = Th.cur
        col.removeAllViews()
        val list = load()
        list.forEach { l ->
            col.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(U.dp(context, 16), U.dp(context, 12), U.dp(context, 16), U.dp(context, 12))
                background = U.ripple(context, null, 0x22000000)
                addView(U.iconTile(context, "cloud", colorOf(l.provider), 44, 14), LinearLayout.LayoutParams(U.dp(context, 44), U.dp(context, 44)))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 14), 0, 0, 0)
                    addView(U.text(context, l.label, 16f))
                    addView(U.text(context, l.provider, 12f, t.sub))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                setOnClickListener {
                    startActivity(Intent(this@CloudActivity, SafBrowserActivity::class.java).putExtra("name", l.label).putExtra("key", l.key))
                }
                setOnLongClickListener { menu(l); true }
            })
        }
        val servers = Remotes.load(this)
        servers.forEach { p ->
            col.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(U.dp(context, 16), U.dp(context, 12), U.dp(context, 16), U.dp(context, 12))
                background = U.ripple(context, null, 0x22000000)
                addView(U.iconTile(context, if (p.type == "gdrive") "cloud" else "globe", if (p.type == "gdrive") 0xFF4285F4.toInt() else 0xFF7E57C2.toInt(), 44, 14), LinearLayout.LayoutParams(U.dp(context, 44), U.dp(context, 44)))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 14), 0, 0, 0)
                    addView(U.text(context, p.label, 16f))
                    addView(U.text(context, if (p.type == "gdrive") "Google Drive \u00b7 signed in inside the app" else p.kindName + " \u00b7 " + p.user.ifEmpty { "anonymous" } + "@" + p.host, 12f, t.sub))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                setOnClickListener { startActivity(Intent(this@CloudActivity, RemoteActivity::class.java).putExtra("key", p.key)) }
                setOnLongClickListener { serverMenu(p); true }
            })
        }
        col.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER; setPadding(U.dp(context, 16), U.dp(context, 18), U.dp(context, 16), U.dp(context, 18))
            background = U.ripple(context, null, 0x22000000)
            addView(Icons.IconView(context, "plus", t.accent), LinearLayout.LayoutParams(U.dp(context, 20), U.dp(context, 20)).apply { rightMargin = U.dp(context, 8) })
            addView(U.text(context, "Add a cloud or server", 16f, t.accent))
            setOnClickListener { add() }
        })
        col.addView(U.text(this, if (list.isEmpty() && servers.isEmpty())
            "Browse Google Drive, OneDrive, Dropbox, SMB Windows shares, WebDAV, or FTP/SFTP like normal folders: create files & folders, copy, move, rename, delete, and sync with your phone."
        else "Tap to open. Long-press to rename or remove. Removing only forgets the shortcut; nothing is deleted from the cloud.", 12f, t.sub)
            .apply { setPadding(U.dp(context, 20), U.dp(context, 12), U.dp(context, 20), U.dp(context, 20)) })
    }

    private fun add() {
        AlertDialog.Builder(this).setTitle("Add").setItems(arrayOf("Cloud app (Google Drive, OneDrive, Dropbox\u2026)", "FTP, SFTP, WebDAV or SMB LAN share", "Google Drive (sign in inside the app)")) { _, w ->
            when (w) { 0 -> addApp(); 1 -> addServer(); else -> addDrive() }
        }.show()
    }

    private fun addDrive() {
        val et = EditText(this).apply { setText("Google Drive"); setSelection(text.length) }
        AlertDialog.Builder(this).setTitle("Google Drive").setMessage("Name it (for example with your email) so you can tell accounts apart. Google will ask you to allow access when you open it.").setView(et)
            .setPositiveButton("Add") { _, _ ->
                val l = Remotes.load(this) + Profile("net_" + System.currentTimeMillis(), et.text.toString().trim().ifEmpty { "Google Drive" }, "gdrive", "", 0, "", "", "root")
                Remotes.save(this, l); refresh()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun addServer() {
        val pad = U.dp(this, 20)
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, U.dp(this@CloudActivity, 8), pad, 0) }
        fun field(hint: String, pw: Boolean = false, num: Boolean = false) = EditText(this).apply {
            this.hint = hint; setSingleLine(true)
            inputType = if (pw) android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                else if (num) android.text.InputType.TYPE_CLASS_NUMBER else android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        }.also { form.addView(it) }
        val kinds = listOf("FTP" to 21, "FTPS (secure FTP)" to 21, "SFTP (over SSH)" to 22, "WebDAV (Nextcloud / NAS)" to 443, "SMB (Windows / LAN share)" to 445)
        val sp = Spinner(this).apply { adapter = ArrayAdapter(this@CloudActivity, android.R.layout.simple_spinner_dropdown_item, kinds.map { it.first }) }
        form.addView(sp)
        val name = field("Name (for example My server)")
        val host = field("Address (e.g. 192.168.1.5 or cloud.example.com)")
        val port = field("Port (leave empty for default)", num = true)
        val user = field("User name (empty = anonymous)")
        val pass = field("Password or SSH key passphrase", pw = true)
        val path = field("Start folder / SMB ShareName (e.g. SharedDocs)")
        val keyPath = field("SSH private key path (optional, SFTP only)")
        val allowHttp = CheckBox(this).apply { text = "WebDAV: allow HTTP (local LAN only)" }
        form.addView(allowHttp)
        AlertDialog.Builder(this).setTitle("FTP / SFTP / WebDAV / SMB").setView(ScrollView(this).apply { addView(form) })
            .setPositiveButton("Save") { _, _ ->
                val h = host.text.toString().trim().removePrefix("https://").removePrefix("http://").trimEnd('/')
                if (h.isEmpty()) { toast("Enter the server address"); return@setPositiveButton }
                val type = listOf("ftp", "ftps", "sftp", "webdav", "smb")[sp.selectedItemPosition]
                val pt = port.text.toString().toIntOrNull() ?: if (type == "webdav" && allowHttp.isChecked) 80 else kinds[sp.selectedItemPosition].second
                val l = Remotes.load(this) + Profile(
                    "net_" + System.currentTimeMillis(),
                    name.text.toString().trim().ifEmpty { h },
                    type, h, pt,
                    user.text.toString().trim(),
                    pass.text.toString(),
                    path.text.toString().trim().ifEmpty { when (type) { "sftp" -> "."; "smb" -> "SharedDocs"; else -> "/" } },
                    keyPath.text.toString().trim(),
                    allowHttp.isChecked
                )
                Remotes.save(this, l); refresh()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun serverMenu(p: Profile) {
        val opts = if (p.type == "sftp") arrayOf("Rename", "Reset trusted SSH host key", "Remove") else arrayOf("Rename", "Remove")
        AlertDialog.Builder(this).setTitle(p.label).setItems(opts) { _, w ->
            val list = Remotes.load(this)
            when {
                w == 0 -> {
                    val et = EditText(this).apply { setText(p.label); setSelection(text.length) }
                    AlertDialog.Builder(this).setTitle("Rename").setView(et).setPositiveButton("OK") { _, _ ->
                        val n = et.text.toString().trim(); if (n.isEmpty()) return@setPositiveButton
                        Remotes.save(this, list.map { if (it.key == p.key) Profile(it.key, n, it.type, it.host, it.port, it.user, it.pass, it.path, it.keyPath, it.useHttp) else it }); refresh()
                    }.setNegativeButton("Cancel", null).show()
                }
                p.type == "sftp" && w == 1 -> {
                    SftpHostKeyStore.clearHost(this, p.host, p.port)
                    toast("Cleared pinned SSH host key for ${p.host}")
                }
                else -> { Remotes.save(this, list.filter { it.key != p.key }); refresh() }
            }
        }.show()
    }

    private fun addApp() {
        AlertDialog.Builder(this).setTitle("Add a cloud location")
            .setMessage("On the next screen:\n1. Open the \u2630 menu and choose Google Drive (or another cloud app). To use a different account, pick that account there.\n2. Open the folder you want (My Drive for everything).\n3. Tap \u201cUse this folder\u201d, then \u201cAllow\u201d.")
            .setPositiveButton("Continue") { _, _ -> startActivityForResult(Saf.requestIntent(this, null), REQ) }
            .setNegativeButton("Cancel", null).show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req != REQ) return
        val uri = data?.data
        if (res != RESULT_OK || uri == null) { toast("Nothing added"); return }
        val list = load()
        if (list.any { it.uri == uri.toString() }) { toast("That location is already added"); return }
        val key = "cloud_" + System.currentTimeMillis()
        Saf.saveTree(this, key, uri)
        val prov = providerOf(uri)
        val root = runCatching {
            contentResolver.query(DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri)),
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
        val et = EditText(this).apply { setText(prov); hint = "e.g. Google Drive \u00b7 mail@gmail.com"; setSelection(text.length) }
        AlertDialog.Builder(this).setTitle("Name this location")
            .setMessage(if (!root.isNullOrBlank()) "Folder: $root\nTip: add the account email so you can tell accounts apart." else "Tip: add the account email so you can tell accounts apart.")
            .setView(et).setCancelable(false)
            .setPositiveButton("Save") { _, _ ->
                val n = et.text.toString().trim().ifEmpty { prov }
                list.add(Loc(key, n, uri.toString(), prov)); save(list); refresh()
            }.show()
    }

    private fun menu(l: Loc) {
        AlertDialog.Builder(this).setTitle(l.label).setItems(arrayOf("Rename", "Remove")) { _, w ->
            val list = load()
            if (w == 0) {
                val et = EditText(this).apply { setText(l.label); setSelection(text.length) }
                AlertDialog.Builder(this).setTitle("Rename").setView(et).setPositiveButton("OK") { _, _ ->
                    val n = et.text.toString().trim(); if (n.isEmpty()) return@setPositiveButton
                    save(list.map { if (it.key == l.key) Loc(it.key, n, it.uri, it.provider) else it }); refresh()
                }.setNegativeButton("Cancel", null).show()
            } else {
                runCatching { contentResolver.releasePersistableUriPermission(Uri.parse(l.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
                U.prefs(this).edit().remove("saf_${l.key}").apply()
                save(list.filter { it.key != l.key }); refresh()
            }
        }.show()
    }
}
