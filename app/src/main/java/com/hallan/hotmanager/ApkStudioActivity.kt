package com.hallan.hotmanager

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.content.FileProvider
import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Date
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.security.auth.x500.X500Principal

/**
 * APK Studio (Apktool-style APK Analyzer, AXML Decoder, DEX Explorer & Developer Workspace Repacker).
 * Intended for app inspection, manifest/resource decoding, asset/config editing, and test-key repackaging.
 */
class ApkStudioActivity : BaseActivity() {
    private companion object {
        const val REQ_PICK_APK = 91
        const val REQ_PICK_KS = 92
        const val REQ_PICK_COMPARE = 93
        const val REQ_PICK_ADD_FILE = 94
        const val REQ_PICK_ICON = 95
        const val REQ_PICK_TOOL = 96
        const val DEV_ALIAS = "hhm_apkstudio_dev_v1"
        const val WORK_DIR_NAME = "APKStudio"
    }

    private class EntryRow(val name: String, val size: Long, val compSize: Long, val stored: Boolean, val dir: Boolean)
    private class DexClass(val name: String, val superName: String, val flags: Int, val typeIdx: Int, val dexName: String)

    private class ParsedApk(
        val file: File,
        val label: String,
        val entries: List<EntryRow>,
        val abis: List<String>,
        val dexNames: List<String>,
        val xmlNames: List<String>,
        val manifestXml: String,
        val pkgName: String,
        val verName: String,
        val verCode: String,
        val minSdk: Int,
        val targetSdk: Int,
        val permissions: List<String>,
        val components: List<String>,
        val verifyReport: String,
        val dexSummary: String
    )

    private var currentApk: File? = null
    private var currentLabel: String? = null
    private var currentWorkspace: File? = null
    private var parsed: ParsedApk? = null
    private var activeTab = 0 // 0 Overview, 1 XML & Files, 2 DEX, 3 Workspace

    private var customKsFile: File? = null
    private var customKsPass: String = ""
    private var customKsAlias: String = ""
    private var customKsKeyPass: String = ""

    private lateinit var root: LinearLayout
    private lateinit var tabBar: LinearLayout
    private lateinit var body: FrameLayout
    private val tabBtns = mutableListOf<TextView>()

    private var dexLoadedFor: String? = null
    private var dexClasses = listOf<DexClass>()
    private var dexStrings = listOf<String>()
    private var dexParserCache: DexReader? = null
    private var dexShowStrings = false
    private var dexFilter = ""
    private var filesFilter = ""
    private var arscLoadedFor: String? = null
    private var arscSummary = ""
    private var arscStrings = listOf<String>()
    private var arscFilter = ""
    private var addFileTargetWs: File? = null
    private var pendingIconTargetWs: File? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        root = newRoot("APK Studio", listOf("folder" to { pickApkFile() }, "box" to { pickInstalledApp() }))
        val t = Th.cur

        tabBar = LinearLayout(this).apply {
            setBackgroundColor(t.surface)
            setPadding(U.dp(context, 8), U.dp(context, 6), U.dp(context, 8), U.dp(context, 6))
            visibility = View.GONE
        }
        val tabLabels = listOf("Overview", "Files", "DEX", "ARSC", "Apktool")
        tabLabels.forEachIndexed { idx, label ->
            val btn = TextView(this).apply {
                text = label; textSize = 11f; gravity = Gravity.CENTER; maxLines = 1
                typeface = Fonts.face(Typeface.BOLD)
                setPadding(U.dp(context, 4), U.dp(context, 8), U.dp(context, 4), U.dp(context, 8))
                setOnClickListener { activeTab = idx; styleTabs(); renderTab() }
            }
            tabBtns.add(btn)
            tabBar.addView(btn, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (idx < tabLabels.lastIndex) rightMargin = U.dp(this@ApkStudioActivity, 4)
            })
        }
        root.addView(tabBar)

        body = FrameLayout(this)
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        addMini(root)
        setContentView(root)

        val initApk = intent.getStringExtra("apk_path")?.let { File(it) }?.takeIf { it.exists() && it.isFile }
        val initLabel = intent.getStringExtra("app_label")
        val initWs = intent.getStringExtra("workspace_dir")?.let { File(it) }?.takeIf { it.exists() && it.isDirectory }

        when {
            initWs != null -> {
                currentWorkspace = initWs
                activeTab = 4
                val srcApk = runCatching { JSONObject(File(initWs, ".hallan_apk_meta.json").readText()).optString("sourceApk") }.getOrNull()?.let { File(it) }?.takeIf { it.exists() }
                if (srcApk != null) loadApk(srcApk, initWs.name) else {
                    tabBar.visibility = View.VISIBLE; styleTabs(); renderTab()
                }
            }
            initApk != null -> loadApk(initApk, initLabel)
            else -> showLauncher()
        }
    }

    private fun workspaceBaseDir(): File {
        val ext = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val dir = File(ext, WORK_DIR_NAME)
        return if (runCatching { dir.mkdirs(); dir.canWrite() }.getOrDefault(false)) dir else File(filesDir, WORK_DIR_NAME).apply { mkdirs() }
    }

    private fun styleTabs() {
        val t = Th.cur
        tabBtns.forEachIndexed { idx, tv ->
            val on = idx == activeTab
            tv.background = U.round(this, if (on) t.accent else t.bg, 9)
            tv.setTextColor(if (on) Color.WHITE else t.text)
        }
    }

    // ---------- Launcher screen ----------

    private fun showLauncher() {
        tabBar.visibility = View.GONE
        barTitle?.text = "APK Studio"
        val t = Th.cur
        body.removeAllViews()

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(context, 16), U.dp(context, 16), U.dp(context, 16), U.dp(context, 20))
        }
        col.addView(U.eyebrow(this, "REVERSE ENGINEERING & INSPECTOR", t.accent))
        col.addView(U.text(this, "APK Studio", 22f).apply { typeface = Fonts.face(Typeface.BOLD); setPadding(0, U.dp(context, 4), 0, U.dp(context, 4)) })
        col.addView(U.text(this, "Decode binary AndroidManifest.xml & res/*.xml, inspect DEX classes/methods/strings, unpack editable workspaces, and repack with v1/v2/v3 signing.", 13f, t.sub))

        fun cardBtn(icon: String, title: String, sub: String, color: Int, fn: () -> Unit) {
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = U.ripple(context, U.cardBg(context, t.surface, 14), 0x33FFFFFF)
                setPadding(U.dp(context, 14), U.dp(context, 12), U.dp(context, 14), U.dp(context, 12))
                addView(U.iconTile(context, icon, color, 40, 12), LinearLayout.LayoutParams(U.dp(context, 40), U.dp(context, 40)).apply { rightMargin = U.dp(this@ApkStudioActivity, 12) })
                val c = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(U.text(context, title, 15f).apply { typeface = Fonts.face(Typeface.BOLD) })
                    addView(U.text(context, sub, 12f, t.sub))
                }
                addView(c, LinearLayout.LayoutParams(0, -2, 1f))
                setOnClickListener { fn() }
            }
            col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@ApkStudioActivity, 10) })
        }

        cardBtn("folder", "Open APK File", "Select any .apk from device storage or Downloads", 0xFFEF5350.toInt()) { pickApkFile() }
        cardBtn("box", "Inspect Installed App", "Pick any installed user or system app APK", 0xFF42A5F5.toInt()) { pickInstalledApp() }

        val wsDir = workspaceBaseDir()
        val workspaces = (wsDir.listFiles() ?: emptyArray()).filter { it.isDirectory && File(it, ".hallan_apk_meta.json").exists() }
            .sortedByDescending { it.lastModified() }
        if (workspaces.isNotEmpty()) {
            col.addView(U.eyebrow(this, "UNPACKED WORKSPACES", t.sub).apply { setPadding(0, U.dp(context, 18), 0, U.dp(context, 6)) })
            workspaces.forEach { ws ->
                cardBtn("wand", ws.name, ws.path, 0xFF7C4DFF.toInt()) {
                    currentWorkspace = ws
                    activeTab = 3
                    val src = runCatching { JSONObject(File(ws, ".hallan_apk_meta.json").readText()).optString("sourceApk") }.getOrNull()?.let { File(it) }?.takeIf { it.exists() }
                    if (src != null) loadApk(src, ws.name) else { tabBar.visibility = View.VISIBLE; styleTabs(); renderTab() }
                }
            }
        }

        body.addView(ScrollView(this).apply { addView(col) }, FrameLayout.LayoutParams(-1, -1))
    }

    private fun pickApkFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        startActivityForResult(i, REQ_PICK_APK)
    }

    private fun pickInstalledApp() {
        toast("Loading installed apps\u2026")
        Thread {
            val pm = packageManager
            val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
                .mapNotNull { ai ->
                    val src = ai.sourceDir ?: return@mapNotNull null
                    if (!File(src).exists()) return@mapNotNull null
                    val lbl = runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault(ai.packageName)
                    Triple(lbl, ai.packageName, src)
                }.sortedBy { it.first.lowercase() }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val labels = apps.map { "${it.first}\n${it.second}" }.toTypedArray()
                AlertDialog.Builder(this).setTitle("Inspect Installed App (${apps.size})")
                    .setItems(labels) { _, w -> loadApk(File(apps[w].third), apps[w].first) }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (res != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        if (req == REQ_PICK_APK) {
            Thread {
                val name = queryName(uri) ?: "selected.apk"
                val tmp = File(cacheDir, "apk_in").apply { mkdirs() }
                val dest = File(tmp, name.replace(Regex("[^A-Za-z0-9._-]+"), "_"))
                val ok = runCatching { contentResolver.openInputStream(uri)?.use { inp -> dest.outputStream().use { out -> inp.copyTo(out) } }; true }.getOrDefault(false)
                runOnUiThread {
                    if (ok && dest.exists()) loadApk(dest, dest.nameWithoutExtension)
                    else toast("Could not read APK file")
                }
            }.start()
        } else if (req == REQ_PICK_KS) {
            Thread {
                val name = queryName(uri) ?: "keystore.p12"
                val dest = File(filesDir, "custom_ks_${System.currentTimeMillis()}_${name.replace(Regex("[^A-Za-z0-9._-]+"), "_")}")
                val ok = runCatching { contentResolver.openInputStream(uri)?.use { inp -> dest.outputStream().use { out -> inp.copyTo(out) } }; true }.getOrDefault(false)
                runOnUiThread {
                    if (ok) promptKeystoreCredentials(dest) else toast("Could not import keystore")
                }
            }.start()
        } else if (req == REQ_PICK_COMPARE) {
            Thread {
                val name = queryName(uri) ?: "compare.apk"
                val tmp = File(cacheDir, "apk_in").apply { mkdirs() }
                val dest = File(tmp, "cmp_" + name.replace(Regex("[^A-Za-z0-9._-]+"), "_"))
                val ok = runCatching { contentResolver.openInputStream(uri)?.use { inp -> dest.outputStream().use { out -> inp.copyTo(out) } }; true }.getOrDefault(false)
                runOnUiThread {
                    if (ok && dest.exists()) compareWithApk(dest, name)
                    else toast("Could not read second APK")
                }
            }.start()
        } else if (req == REQ_PICK_ADD_FILE) {
            val ws = addFileTargetWs ?: return
            Thread {
                val name = (queryName(uri) ?: "custom_file").replace(Regex("[^A-Za-z0-9._-]+"), "_")
                val target = File(File(ws, "raw/assets").apply { mkdirs() }, name)
                val ok = runCatching { contentResolver.openInputStream(uri)?.use { inp -> target.outputStream().use { out -> inp.copyTo(out) } }; true }.getOrDefault(false)
                runOnUiThread {
                    if (ok) toast("Added assets/$name to workspace")
                    else toast("Could not add file")
                }
            }.start()
        } else if (req == REQ_PICK_ICON) {
            val ws = pendingIconTargetWs ?: return
            Thread {
                val cnt = replaceWorkspaceLauncherIcons(ws, uri)
                runOnUiThread {
                    if (cnt > 0) toast("Replaced $cnt launcher icon file(s) in workspace")
                    else toast("Could not decode image or find ic_launcher icons")
                }
            }.start()
        } else if (req == REQ_PICK_TOOL) {
            Thread {
                val name = queryName(uri) ?: "apktool.jar"
                val r = ApkToolchainManager.importFromUri(this, uri, name)
                runOnUiThread {
                    if (r.isSuccess) toast("Imported $name into APK Toolchain")
                    else toast("Import failed: ${r.exceptionOrNull()?.message}")
                }
            }.start()
        }
    }

    private fun queryName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return@use c.getString(idx)
            }
            null
        }
    }.getOrNull()

    // ---------- APK Parsing ----------

    private fun loadApk(file: File, labelHint: String? = null) {
        currentApk = file
        currentLabel = labelHint ?: file.nameWithoutExtension
        dexLoadedFor = null; arscLoadedFor = null; dexClasses = emptyList(); dexStrings = emptyList(); dexParserCache = null
        barTitle?.text = currentLabel

        val t = Th.cur
        body.removeAllViews()
        body.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            addView(ProgressBar(context))
            addView(U.text(context, "Analyzing ${file.name}\u2026", 14f, t.sub).apply { setPadding(0, U.dp(context, 12), 0, 0) })
        }, FrameLayout.LayoutParams(-1, -1))

        Thread {
            val res = runCatching { parseApk(file, labelHint ?: file.nameWithoutExtension) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val p = res.getOrNull()
                if (p == null) {
                    toast("Invalid APK: ${res.exceptionOrNull()?.message ?: "cannot parse"}")
                    showLauncher()
                    return@runOnUiThread
                }
                parsed = p
                tabBar.visibility = View.VISIBLE
                styleTabs()
                renderTab()
            }
        }.start()
    }

    private fun parseApk(file: File, label: String): ParsedApk {
        val entries = ArrayList<EntryRow>()
        val abis = LinkedHashSet<String>()
        val dexNames = ArrayList<String>()
        val xmlNames = ArrayList<String>()
        var manifestXml = ""
        val dexSb = StringBuilder()

        ZipFile(file).use { zf ->
            val en = zf.entries()
            while (en.hasMoreElements()) {
                val e = en.nextElement()
                entries.add(EntryRow(e.name, e.size, e.compressedSize, e.method == ZipEntry.STORED, e.isDirectory))
                if (e.name.startsWith("lib/") && e.name.count { it == '/' } >= 2) {
                    abis.add(e.name.substringAfter("lib/").substringBefore('/'))
                }
                if (e.name.matches(Regex("^classes\\d*\\.dex$"))) dexNames.add(e.name)
                if ((e.name == "AndroidManifest.xml" || (e.name.startsWith("res/") && e.name.endsWith(".xml")))) {
                    xmlNames.add(e.name)
                }
            }
            entries.sortBy { it.name }
            dexNames.sort()
            xmlNames.sort()

            zf.getEntry("AndroidManifest.xml")?.let { me ->
                val raw = zf.getInputStream(me).use { it.readBytes() }
                manifestXml = if (Axml.isBinaryXml(raw)) Axml.decode(raw) else raw.toString(Charsets.UTF_8)
            }

            for (dn in dexNames) {
                zf.getEntry(dn)?.let { de ->
                    val raw = zf.getInputStream(de).use { it.readBytes() }
                    val h = DexReader.readHeaderSummary(raw)
                    dexSb.append(dn).append(" (").append(U.size(raw.size.toLong())).append("): ").append(h).append('\n')
                }
            }
        }

        val pkg = Regex("""<manifest[^>]*\bpackage="([^"]+)"""").find(manifestXml)?.groupValues?.get(1) ?: ""
        val verName = Regex("""android:versionName="([^"]+)"""").find(manifestXml)?.groupValues?.get(1) ?: ""
        val verCode = Regex("""android:versionCode="([^"]+)"""").find(manifestXml)?.groupValues?.get(1) ?: ""
        val minSdk = Regex("""android:minSdkVersion="([^"]+)"""").find(manifestXml)?.groupValues?.get(1)?.toIntOrNull() ?: 24
        val targetSdk = Regex("""android:targetSdkVersion="([^"]+)"""").find(manifestXml)?.groupValues?.get(1)?.toIntOrNull() ?: 34

        val perms = Regex("""<uses-permission[^>]*android:name="([^"]+)"""").findAll(manifestXml).map { it.groupValues[1] }.distinct().toList()
        val comps = Regex("""<(activity|service|receiver|provider)[^>]*android:name="([^"]+)"""").findAll(manifestXml)
            .map { "${it.groupValues[1].uppercase()}: ${it.groupValues[2]}" }.distinct().toList()

        val verify = Signer.verify(file)
        return ParsedApk(file, label, entries, abis.toList().sorted(), dexNames, xmlNames, manifestXml, pkg, verName, verCode, minSdk, targetSdk, perms, comps, verify, dexSb.toString().trim())
    }

    // ---------- Tab Router ----------

    private fun renderTab() {
        when (activeTab) {
            0 -> renderOverviewTab()
            1 -> renderFilesTab()
            2 -> renderDexTab()
            3 -> renderArscTab()
            4 -> renderWorkspaceTab()
        }
    }

    private fun renderOverviewTab() {
        val p = parsed ?: return showLauncher()
        val t = Th.cur
        body.removeAllViews()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(context, 14), U.dp(context, 12), U.dp(context, 14), U.dp(context, 24))
        }

        fun card(title: String, content: String) {
            col.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = U.cardBg(context, t.surface, 12)
                setPadding(U.dp(context, 14), U.dp(context, 12), U.dp(context, 14), U.dp(context, 12))
                addView(U.eyebrow(context, title, t.accent))
                addView(U.text(context, content, 12.5f, t.text).apply { setPadding(0, U.dp(context, 6), 0, 0) })
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@ApkStudioActivity, 10) })
        }

        val info = buildString {
            append("Label: ").append(p.label).append('\n')
            if (p.pkgName.isNotEmpty()) append("Package: ").append(p.pkgName).append('\n')
            if (p.verName.isNotEmpty() || p.verCode.isNotEmpty()) append("Version: ").append(p.verName).append(" (code ").append(p.verCode).append(")\n")
            append("SDK: minSdk ").append(p.minSdk).append("  \u00b7  targetSdk ").append(p.targetSdk).append('\n')
            append("APK Size: ").append(U.size(p.file.length())).append("  \u00b7  Entries: ").append(p.entries.size).append('\n')
            append("ABIs: ").append(if (p.abis.isEmpty()) "Universal / Pure Java/Kotlin" else p.abis.joinToString(", "))
        }
        card("PACKAGE METADATA", info)

        val btnRow = LinearLayout(this)
        fun quickBtn(label: String, bgCol: Int, fn: () -> Unit) = TextView(this).apply {
            text = label; textSize = 12.5f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            typeface = Fonts.face(Typeface.BOLD)
            setPadding(U.dp(context, 10), U.dp(context, 11), U.dp(context, 10), U.dp(context, 11))
            background = U.ripple(context, U.round(context, bgCol, 10), 0x44FFFFFF)
            setOnClickListener { fn() }
        }
        btnRow.addView(quickBtn("Decode Manifest XML", t.accent) { openDecodedEntryInEditor("AndroidManifest.xml") }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@ApkStudioActivity, 8) })
        btnRow.addView(quickBtn("Unpack Workspace", 0xFF7C4DFF.toInt()) { activeTab = 4; styleTabs(); renderTab(); unpackToWorkspace() }, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(btnRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@ApkStudioActivity, 8) })

        val btnRow2 = LinearLayout(this)
        btnRow2.addView(quickBtn("Security & URL Audit", 0xFFD84315.toInt()) { runSecurityAudit(p) }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@ApkStudioActivity, 8) })
        btnRow2.addView(quickBtn("Compare APK", 0xFF00838F.toInt()) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_PICK_COMPARE)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(btnRow2, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@ApkStudioActivity, 10) })

        card("SIGNATURES & CERTIFICATES", p.verifyReport)
        if (p.dexSummary.isNotEmpty()) card("DEX BYTECODE FILES", p.dexSummary)
        card("PERMISSIONS (${p.permissions.size})", if (p.permissions.isEmpty()) "None declared" else p.permissions.joinToString("\n"))
        card("MANIFEST COMPONENTS (${p.components.size})", if (p.components.isEmpty()) "None" else p.components.take(80).joinToString("\n"))

        body.addView(ScrollView(this).apply { addView(col) }, FrameLayout.LayoutParams(-1, -1))
    }

    private fun renderFilesTab() {
        val p = parsed ?: return showLauncher()
        val t = Th.cur
        body.removeAllViews()

        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val search = EditText(this).apply {
            hint = "Filter APK entries (e.g. AndroidManifest, res/layout, assets, .so)\u2026"
            textSize = 13f; setSingleLine(true); setText(filesFilter)
            setTextColor(t.text); setHintTextColor(t.sub)
            background = U.cardBg(context, t.surface, 10)
            setPadding(U.dp(context, 12), U.dp(context, 8), U.dp(context, 12), U.dp(context, 8))
        }
        wrap.addView(search, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(U.dp(this@ApkStudioActivity, 12), U.dp(this@ApkStudioActivity, 8), U.dp(this@ApkStudioActivity, 12), U.dp(this@ApkStudioActivity, 6))
        })

        val shown = mutableListOf<EntryRow>()
        val rows = mutableListOf<Pair<String, String>>()
        val adp = Rows(this, rows)
        fun refilter() {
            shown.clear(); rows.clear()
            val q = filesFilter.trim().lowercase()
            p.entries.filter { !it.dir && (q.isEmpty() || it.name.lowercase().contains(q)) }.take(500).forEach { e ->
                shown.add(e)
                val tag = when {
                    e.name == "AndroidManifest.xml" || (e.name.startsWith("res/") && e.name.endsWith(".xml")) -> "[AXML] "
                    e.name.endsWith(".dex") -> "[DEX] "
                    e.name.endsWith(".so") -> "[JNI] "
                    else -> ""
                }
                rows.add(tag + e.name to "${U.size(e.size)} · ${if (e.stored) "STORED" else "DEFLATE"}")
            }
            adp.notifyDataSetChanged()
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { filesFilter = s?.toString() ?: ""; refilter() }
        })
        refilter()

        wrap.addView(ListView(this).apply {
            divider = null; isFastScrollEnabled = true; adapter = adp
            setOnItemClickListener { _, _, i, _ -> inspectApkEntry(shown[i]) }
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        body.addView(wrap, FrameLayout.LayoutParams(-1, -1))
    }

    private fun inspectApkEntry(e: EntryRow) {
        val isXml = e.name == "AndroidManifest.xml" || (e.name.startsWith("res/") && e.name.endsWith(".xml"))
        when {
            isXml -> openDecodedEntryInEditor(e.name)
            e.name.endsWith(".dex") -> { activeTab = 2; styleTabs(); renderTab(e.name) }
            else -> {
                val p = parsed ?: return
                Thread {
                    val raw = ZipFile(p.file).use { zf -> zf.getEntry(e.name)?.let { ze -> zf.getInputStream(ze).use { it.readBytes() } } }
                    if (raw == null) return@Thread
                    val out = File(File(cacheDir, "apk_entry").apply { mkdirs() }, e.name.replace('/', '_'))
                    out.writeBytes(raw)
                    runOnUiThread {
                        if (U.isTextFile(out) || looksText(raw)) startActivity(Intent(this, TextEditorActivity::class.java).putExtra("path", out.path))
                        else Opener.open(this, out.path)
                    }
                }.start()
            }
        }
    }

    private fun looksText(b: ByteArray): Boolean {
        val n = minOf(b.size, 512)
        if (n == 0) return true
        var bad = 0
        for (i in 0 until n) {
            val v = b[i].toInt() and 0xFF
            if (v == 0) return false
            if (v < 0x09 || (v in 0x0E..0x1F && v != 0x1B)) bad++
        }
        return bad * 10 <= n
    }

    private fun openDecodedEntryInEditor(entryName: String) {
        val p = parsed ?: return
        toast("Decoding ${entryName}\u2026")
        Thread {
            val raw = ZipFile(p.file).use { zf -> zf.getEntry(entryName)?.let { ze -> zf.getInputStream(ze).use { it.readBytes() } } }
            if (raw == null) { runOnUiThread { toast("Entry not found") }; return@Thread }
            val text = if (Axml.isBinaryXml(raw)) Axml.decode(raw) else raw.toString(Charsets.UTF_8)
            val out = File(File(cacheDir, "axml_view").apply { mkdirs() }, entryName.replace('/', '_').let { if (it.endsWith(".xml")) it else "$it.xml" })
            out.writeText(text, Charsets.UTF_8)
            runOnUiThread { startActivity(Intent(this, TextEditorActivity::class.java).putExtra("path", out.path)) }
        }.start()
    }

    // ---------- DEX Explorer Tab ----------

    private fun renderDexTab() = renderTab("classes.dex")

    private fun renderTab(preferredDex: String) {
        val p = parsed ?: return showLauncher()
        val t = Th.cur
        body.removeAllViews()
        if (p.dexNames.isEmpty()) {
            body.addView(U.text(this, "No classes*.dex found in this APK.", 14f, t.sub).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
            return
        }

        val targetDex = if (preferredDex in p.dexNames) preferredDex else (dexLoadedFor ?: p.dexNames.first())
        if (dexLoadedFor != targetDex || dexParserCache == null) {
            body.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                addView(ProgressBar(context))
                addView(U.text(context, "Parsing $targetDex\u2026", 14f, t.sub).apply { setPadding(0, U.dp(context, 10), 0, 0) })
            }, FrameLayout.LayoutParams(-1, -1))
            Thread {
                val res = runCatching {
                    val raw = ZipFile(p.file).use { zf -> zf.getInputStream(zf.getEntry(targetDex)).use { it.readBytes() } }
                    val reader = DexReader(raw)
                    val cls = reader.readClasses(targetDex)
                    val strs = reader.readStringsSample(6000)
                    Triple(reader, cls, strs)
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val r = res.getOrNull()
                    if (r == null) { toast("DEX parse failed"); return@runOnUiThread }
                    dexLoadedFor = targetDex; dexParserCache = r.first; dexClasses = r.second; dexStrings = r.third
                    renderDexUi(p, targetDex)
                }
            }.start()
        } else {
            renderDexUi(p, targetDex)
        }
    }

    private fun renderDexUi(p: ParsedApk, currentDex: String) {
        val t = Th.cur
        body.removeAllViews()
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val topCtrl = LinearLayout(this).apply {
            setPadding(U.dp(context, 12), U.dp(context, 8), U.dp(context, 12), U.dp(context, 4))
            gravity = Gravity.CENTER_VERTICAL
        }
        fun chip(label: String, on: Boolean, fn: () -> Unit) = TextView(this).apply {
            text = label; textSize = 11.5f; typeface = Fonts.face(Typeface.BOLD); gravity = Gravity.CENTER
            setTextColor(if (on) Color.WHITE else t.text)
            background = U.round(context, if (on) t.accent else t.surface, 8)
            setPadding(U.dp(context, 10), U.dp(context, 7), U.dp(context, 10), U.dp(context, 7))
            setOnClickListener { fn() }
        }
        topCtrl.addView(chip("Classes (${dexClasses.size})", !dexShowStrings) { dexShowStrings = false; renderDexUi(p, currentDex) },
            LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@ApkStudioActivity, 6) })
        topCtrl.addView(chip("Strings (${dexParserCache?.stringCount ?: 0})", dexShowStrings) { dexShowStrings = true; renderDexUi(p, currentDex) },
            LinearLayout.LayoutParams(0, -2, 1f).apply { if (p.dexNames.size > 1) rightMargin = U.dp(this@ApkStudioActivity, 6) })
        if (p.dexNames.size > 1) {
            topCtrl.addView(chip(currentDex, false) {
                AlertDialog.Builder(this).setTitle("Select DEX").setItems(p.dexNames.toTypedArray()) { _, w ->
                    dexLoadedFor = null; renderTab(p.dexNames[w])
                }.show()
            }, LinearLayout.LayoutParams(-2, -2))
        }
        wrap.addView(topCtrl)

        val search = EditText(this).apply {
            hint = if (dexShowStrings) "Search DEX strings\u2026" else "Search classes or packages\u2026"
            textSize = 13f; setSingleLine(true); setText(dexFilter)
            setTextColor(t.text); setHintTextColor(t.sub); background = U.cardBg(context, t.surface, 10)
            setPadding(U.dp(context, 12), U.dp(context, 8), U.dp(context, 12), U.dp(context, 8))
        }
        wrap.addView(search, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(U.dp(this@ApkStudioActivity, 12), U.dp(this@ApkStudioActivity, 4), U.dp(this@ApkStudioActivity, 12), U.dp(this@ApkStudioActivity, 6))
        })

        val rows = mutableListOf<Pair<String, String>>()
        val shownCls = mutableListOf<DexClass>()
        val adp = Rows(this, rows)
        fun refilter() {
            rows.clear(); shownCls.clear()
            val q = dexFilter.trim().lowercase()
            if (dexShowStrings) {
                val src = if (q.isEmpty()) dexStrings else (dexParserCache?.searchStrings(q, 500) ?: emptyList())
                src.take(500).forEach { s -> rows.add(s to currentDex) }
            } else {
                dexClasses.filter { q.isEmpty() || it.name.lowercase().contains(q) }.take(600).forEach { c ->
                    shownCls.add(c)
                    rows.add(c.name to "extends ${c.superName}")
                }
            }
            adp.notifyDataSetChanged()
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { dexFilter = s?.toString() ?: ""; refilter() }
        })
        refilter()

        wrap.addView(ListView(this).apply {
            divider = null; isFastScrollEnabled = true; adapter = adp
            setOnItemClickListener { _, _, i, _ ->
                if (dexShowStrings) {
                    AlertDialog.Builder(this@ApkStudioActivity).setTitle("DEX String").setMessage(rows[i].first).setPositiveButton("Close", null).show()
                } else {
                    showClassMethods(shownCls[i])
                }
            }
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        body.addView(wrap, FrameLayout.LayoutParams(-1, -1))
    }

    private fun showClassMethods(c: DexClass) {
        val reader = dexParserCache ?: return
        val fields = reader.fieldsForClass(c.typeIdx)
        val methods = reader.methodsForClass(c.typeIdx)
        val mods = DexReader.flagsToString(c.flags)
        val javaDump = buildString {
            append("// ").append(c.dexName).append(" (structural outline)\n")
            if (mods.isNotEmpty()) append(mods).append(' ')
            append("class ").append(c.name).append(" extends ").append(c.superName).append(" {\n")
            if (fields.isNotEmpty()) {
                append("    // Fields (").append(fields.size).append(")\n")
                fields.forEach { append("    ").append(it).append("\n") }
                append('\n')
            }
            append("    // Methods (").append(methods.size).append(")\n")
            methods.forEach { append("    ").append(it).append("\n") }
            append("}\n")
        }
        val smaliDump = buildString {
            append("# Structural smali outline from ").append(c.dexName).append("\n")
            append("# Note: Dalvik instruction opcodes require external baksmali.\n\n")
            append(".class ").append(mods.ifEmpty { "public" }).append(" L").append(c.name.replace('.', '/')).append(";\n")
            append(".super L").append(c.superName.replace('.', '/')).append(";\n\n")
            fields.forEach { append(".field ").append(it).append("\n") }
            if (fields.isNotEmpty()) append('\n')
            methods.forEach {
                append(".method ").append(it.removeSuffix(";")).append("\n")
                append("    # method signature from DEX method_ids table\n")
                append(".end method\n\n")
            }
        }
        AlertDialog.Builder(this).setTitle(c.name.substringAfterLast('.'))
            .setMessage(if (javaDump.length > 2500) javaDump.take(2500) + "\n\u2026" else javaDump)
            .setPositiveButton("Open .smali") { _, _ ->
                val out = File(File(cacheDir, "dex_dump").apply { mkdirs() }, c.name.substringAfterLast('.') + ".smali")
                out.writeText(smaliDump, Charsets.UTF_8)
                startActivity(Intent(this, TextEditorActivity::class.java).putExtra("path", out.path))
            }
            .setNeutralButton("Open .java") { _, _ ->
                val out = File(File(cacheDir, "dex_dump").apply { mkdirs() }, c.name.substringAfterLast('.') + ".java")
                out.writeText(javaDump, Charsets.UTF_8)
                startActivity(Intent(this, TextEditorActivity::class.java).putExtra("path", out.path))
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // ---------- ARSC Resource Table Tab ----------

    private fun renderArscTab() {
        val p = parsed ?: return showLauncher()
        val t = Th.cur
        body.removeAllViews()
        if (arscLoadedFor != p.file.path) {
            body.addView(U.text(this, "Parsing resources.arsc string pool & resource table\u2026", 13.5f, t.sub).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
            Thread {
                val res = runCatching {
                    ZipFile(p.file).use { zf ->
                        val e = zf.getEntry("resources.arsc") ?: return@use ("No resources.arsc found in this APK." to emptyList())
                        val raw = zf.getInputStream(e).use { it.readBytes() }
                        ArscReader.parse(raw)
                    }
                }.getOrElse { ("Could not parse resources.arsc: ${it.message}" to emptyList()) }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    arscLoadedFor = p.file.path
                    arscSummary = res.first
                    arscStrings = res.second
                    if (activeTab == 3) renderArscUi(p)
                }
            }.start()
            return
        }
        renderArscUi(p)
    }

    private fun renderArscUi(p: ParsedApk) {
        val t = Th.cur
        body.removeAllViews()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val topCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = U.cardBg(context, t.surface, 12)
            setPadding(U.dp(context, 12), U.dp(context, 10), U.dp(context, 12), U.dp(context, 10))
            addView(U.eyebrow(context, "RESOURCES.ARSC TABLE", t.accent))
            addView(U.text(context, arscSummary, 12f, t.text).apply { setPadding(0, U.dp(context, 4), 0, U.dp(context, 8)) })
            addView(U.button(context, "Dump All Strings to Text Editor") {
                val out = File(File(cacheDir, "arsc_dump").apply { mkdirs() }, "${p.label.replace(Regex("[^A-Za-z0-9._-]+"), "_")}_strings.txt")
                out.writeText(arscStrings.joinToString("\n"), Charsets.UTF_8)
                startActivity(Intent(this@ApkStudioActivity, TextEditorActivity::class.java).putExtra("path", out.path))
            })
        }
        col.addView(topCard, LinearLayout.LayoutParams(-1, -2).apply { setMargins(U.dp(this@ApkStudioActivity, 10), U.dp(this@ApkStudioActivity, 8), U.dp(this@ApkStudioActivity, 10), U.dp(this@ApkStudioActivity, 6)) })

        val search = EditText(this).apply {
            hint = "Search ${arscStrings.size} resource strings\u2026"
            setText(arscFilter); setSingleLine(true)
            setTextColor(t.text); setHintTextColor(t.sub); textSize = 13f
            setPadding(U.dp(context, 12), U.dp(context, 9), U.dp(context, 12), U.dp(context, 9))
            background = U.cardBg(context, t.surface, 10)
        }
        col.addView(search, LinearLayout.LayoutParams(-1, -2).apply { setMargins(U.dp(this@ApkStudioActivity, 10), 0, U.dp(this@ApkStudioActivity, 10), U.dp(this@ApkStudioActivity, 6)) })

        val lv = ListView(this).apply { divider = null }
        val shown = mutableListOf<String>()
        val adp = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, shown) {
            override fun getView(pos: Int, cv: View?, parent: ViewGroup): View {
                val tv = (cv as? TextView) ?: TextView(context).apply {
                    textSize = 12f; typeface = Typeface.MONOSPACE; setTextColor(t.text)
                    setPadding(U.dp(context, 14), U.dp(context, 8), U.dp(context, 14), U.dp(context, 8))
                }
                tv.text = getItem(pos)
                return tv
            }
        }
        lv.adapter = adp
        fun refilter() {
            shown.clear()
            val q = arscFilter.trim().lowercase()
            val list = if (q.isEmpty()) arscStrings.take(500) else arscStrings.filter { it.lowercase().contains(q) }.take(500)
            shown.addAll(list)
            adp.notifyDataSetChanged()
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { arscFilter = s?.toString() ?: ""; refilter() }
        })
        lv.setOnItemClickListener { _, _, pos, _ ->
            val v = shown.getOrNull(pos) ?: return@setOnItemClickListener
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("arsc_string", v))
            toast("Copied string")
        }
        refilter()
        col.addView(lv, LinearLayout.LayoutParams(-1, 0, 1f))
        body.addView(col, FrameLayout.LayoutParams(-1, -1))
    }

    // ---------- Security Audit, URL/Secret Scanner & APK Diff ----------

    private fun runSecurityAudit(p: ParsedApk) {
        toast("Scanning manifest & DEX bytecode\u2026")
        Thread {
            val report = buildSecurityReport(p)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                AlertDialog.Builder(this).setTitle("Security & Privacy Audit")
                    .setMessage(if (report.length > 3000) report.take(3000) + "\n\u2026 (open full report)" else report)
                    .setPositiveButton("Open Full Report") { _, _ ->
                        val out = File(File(cacheDir, "audit").apply { mkdirs() }, "${p.label.replace(Regex("[^A-Za-z0-9._-]+"), "_")}_audit.txt")
                        out.writeText(report, Charsets.UTF_8)
                        startActivity(Intent(this, TextEditorActivity::class.java).putExtra("path", out.path))
                    }
                    .setNegativeButton("Close", null)
                    .show()
            }
        }.start()
    }

    private fun buildSecurityReport(p: ParsedApk): String {
        val m = p.manifestXml
        val sb = StringBuilder()
        sb.append("APK Security & Privacy Audit\n")
        sb.append("Package: ").append(p.pkgName).append(" (v").append(p.verName).append(" / ").append(p.verCode).append(")\n")
        sb.append("SDK: min=").append(p.minSdk).append(" target=").append(p.targetSdk).append("\n\n")

        sb.append("=== MANIFEST FLAGS ===\n")
        fun flag(name: String, riskWhenTrue: String) {
            val on = Regex("android:$name=\"true\"").containsMatchIn(m)
            sb.append(if (on) "[WARN] " else "[OK]   ").append(name).append(" = ").append(on)
            if (on) {
                sb.append("  — ").append(riskWhenTrue)
                sb.append("\n       AI Note: ").append(OfflineAi.explainSecurityFlag(name))
            }
            sb.append('\n')
        }
        flag("debuggable", "App is debuggable — attackers can attach debugger")
        flag("allowBackup", "Data may be extracted via adb/cloud backup")
        flag("usesCleartextTraffic", "Allows unencrypted HTTP traffic")
        flag("testOnly", "Marked as test-only build")
        sb.append(if (m.contains("networkSecurityConfig")) "[INFO] Custom networkSecurityConfig present\n" else "[INFO] Default network security policy\n")

        val dangerous = setOf(
            "READ_SMS", "RECEIVE_SMS", "SEND_SMS", "READ_CALL_LOG", "WRITE_CALL_LOG",
            "READ_CONTACTS", "ACCESS_FINE_LOCATION", "ACCESS_BACKGROUND_LOCATION",
            "CAMERA", "RECORD_AUDIO", "SYSTEM_ALERT_WINDOW", "REQUEST_INSTALL_PACKAGES",
            "MANAGE_EXTERNAL_STORAGE", "READ_PHONE_STATE", "PACKAGE_USAGE_STATS"
        )
        val foundDanger = p.permissions.filter { perm -> dangerous.any { perm.endsWith(it) } }
        sb.append("\n=== SENSITIVE PERMISSIONS (").append(foundDanger.size).append(") ===\n")
        if (foundDanger.isEmpty()) sb.append("None detected\n")
        else foundDanger.forEach { sb.append("• ").append(it).append("\n    AI Note: ").append(OfflineAi.explainSecurityFlag(it)).append('\n') }

        val compRx = Regex("<(activity|service|receiver|provider)[^>]*android:exported=\"true\"[^>]*>")
        val nameRx = Regex("android:name=\"([^\"]+)\"")
        val exportedOpen = compRx.findAll(m)
            .filter { !it.value.contains("android:permission=") }
            .mapNotNull { nameRx.find(it.value)?.groupValues?.get(1) }
            .toList()
        sb.append("\n=== EXPORTED COMPONENTS WITHOUT PERMISSION (").append(exportedOpen.size).append(") ===\n")
        if (exportedOpen.isEmpty()) sb.append("None detected\n")
        else exportedOpen.take(40).forEach { sb.append("• ").append(it).append('\n') }

        val schemeRx = Regex("android:scheme=\"([^\"]+)\"")
        val schemes = schemeRx.findAll(m).map { it.groupValues[1] }.distinct().toList()
        if (schemes.isNotEmpty()) {
            sb.append("\n=== DEEP-LINK SCHEMES ===\n").append(schemes.joinToString(", ")).append('\n')
        }

        val urls = LinkedHashSet<String>()
        val ips = LinkedHashSet<String>()
        val keys = LinkedHashSet<String>()
        val trackers = LinkedHashSet<String>()
        val ipRx = Regex("^\\d{1,3}(?:\\.\\d{1,3}){3}(?::\\d+)?$")
        val trackerHints = mapOf(
            "com.google.firebase" to "Firebase",
            "com.google.android.gms.ads" to "Google AdMob",
            "com.facebook.ads" to "Meta Audience Network",
            "com.facebook.FacebookSdk" to "Facebook SDK",
            "com.appsflyer" to "AppsFlyer",
            "io.sentry" to "Sentry",
            "com.crashlytics" to "Crashlytics",
            "com.unity3d.ads" to "Unity Ads",
            "com.applovin" to "AppLovin",
            "okhttp3" to "OkHttp"
        )
        runCatching {
            ZipFile(p.file).use { zf ->
                for (dn in p.dexNames.take(6)) {
                    val de = zf.getEntry(dn) ?: continue
                    val raw = zf.getInputStream(de).use { it.readBytes() }
                    val dr = DexReader(raw)
                    val lim = minOf(dr.stringCount, 25000)
                    for (i in 0 until lim) {
                        val s = dr.readString(i)
                        if (s.length < 6 || s.length > 260) continue
                        if (s.startsWith("https://") || s.startsWith("http://") || s.startsWith("wss://")) {
                            if (urls.size < 60) urls.add(s)
                        } else if (ipRx.matches(s)) {
                            if (ips.size < 25) ips.add(s)
                        } else if (s.startsWith("AIzaSy") || s.startsWith("AKIA") || s.startsWith("sk_live_")) {
                            if (keys.size < 20) keys.add(s.take(16) + "\u2026")
                        }
                        if (trackers.size < 20) {
                            for ((needle, label) in trackerHints) if (s.contains(needle)) trackers.add(label)
                        }
                    }
                }
            }
        }
        sb.append("\n=== DETECTED SDKS / TRACKERS ===\n")
        sb.append(if (trackers.isEmpty()) "None detected\n" else trackers.joinToString(", ") + "\n")
        sb.append("\n=== HARDCODED URLS / ENDPOINTS (").append(urls.size).append(") ===\n")
        urls.forEach { sb.append("• ").append(it).append('\n') }
        if (ips.isNotEmpty()) {
            sb.append("\n=== HARDCODED IPV4 (").append(ips.size).append(") ===\n")
            ips.forEach { sb.append("• ").append(it).append('\n') }
        }
        if (keys.isNotEmpty()) {
            sb.append("\n=== POTENTIAL HARDCODED KEYS (").append(keys.size).append(") ===\n")
            keys.forEach { sb.append("• ").append(it).append('\n') }
        }
        return sb.toString()
    }

    private fun compareWithApk(otherFile: File, otherLabel: String) {
        val base = parsed ?: return
        toast("Comparing APKs\u2026")
        Thread {
            val other = parseApk(otherFile, otherLabel)
            val sb = StringBuilder()
            sb.append("APK DIFF REPORT\n")
            sb.append("A (Base):  ").append(base.label).append(" — ").append(base.verName).append(" (").append(base.verCode).append(") · ").append(U.size(base.file.length())).append('\n')
            sb.append("B (Other): ").append(other.label).append(" — ").append(other.verName).append(" (").append(other.verCode).append(") · ").append(U.size(other.file.length())).append('\n')
            val delta = other.file.length() - base.file.length()
            sb.append("Size Delta: ").append(if (delta >= 0) "+" else "-").append(U.size(kotlin.math.abs(delta))).append("\n")
            sb.append("DEX Count: ").append(base.dexNames.size).append(" -> ").append(other.dexNames.size).append('\n')
            sb.append("Entries:   ").append(base.entries.size).append(" -> ").append(other.entries.size).append("\n\n")

            val pA = base.permissions.toSet(); val pB = other.permissions.toSet()
            val addedP = (pB - pA).sorted(); val remP = (pA - pB).sorted()
            sb.append("=== PERMISSIONS ADDED (+").append(addedP.size).append(") ===\n")
            if (addedP.isEmpty()) sb.append("None\n") else addedP.forEach { sb.append("+ ").append(it).append('\n') }
            sb.append("=== PERMISSIONS REMOVED (-").append(remP.size).append(") ===\n")
            if (remP.isEmpty()) sb.append("None\n") else remP.forEach { sb.append("- ").append(it).append('\n') }

            val eA = base.entries.associateBy { it.name }
            val eB = other.entries.associateBy { it.name }
            val addedE = (eB.keys - eA.keys).sorted()
            val remE = (eA.keys - eB.keys).sorted()
            val modE = (eA.keys intersect eB.keys).filter { eA[it]!!.size != eB[it]!!.size }.sorted()
            sb.append("\n=== FILES SUMMARY ===\n")
            sb.append("Added: ").append(addedE.size).append(" · Removed: ").append(remE.size).append(" · Changed size: ").append(modE.size).append("\n\n")
            addedE.take(40).forEach { sb.append("+ ").append(it).append('\n') }
            remE.take(40).forEach { sb.append("- ").append(it).append('\n') }
            modE.take(40).forEach { sb.append("~ ").append(it).append(" (").append(eA[it]!!.size).append(" -> ").append(eB[it]!!.size).append(" B)\n") }

            val report = sb.toString()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                AlertDialog.Builder(this).setTitle("APK Diff: ${addedE.size}+ / ${remE.size}- / ${modE.size}~")
                    .setMessage(if (report.length > 2500) report.take(2500) + "\n\u2026" else report)
                    .setPositiveButton("Open Full Diff") { _, _ ->
                        val out = File(File(cacheDir, "diff").apply { mkdirs() }, "apk_diff.txt")
                        out.writeText(report, Charsets.UTF_8)
                        startActivity(Intent(this, TextEditorActivity::class.java).putExtra("path", out.path))
                    }
                    .setNegativeButton("Close", null)
                    .show()
            }
        }.start()
    }

    private fun extractApkArtifacts(p: ParsedApk) {
        val opts = arrayOf(
            "Extract Native Libs (.so)",
            "Extract All DEX Files (classes*.dex)",
            "Extract Decoded AndroidManifest.xml",
            "Extract App Certificates (META-INF)",
            "Extract resources.arsc"
        )
        AlertDialog.Builder(this).setTitle("Extract APK Artifacts")
            .setItems(opts) { _, which ->
                Thread {
                    val outDir = FileOps.unique(File(workspaceBaseDir(), "exports").apply { mkdirs() }, p.label.replace(Regex("[^A-Za-z0-9._-]+"), "_"))
                    outDir.mkdirs()
                    var cnt = 0
                    val dexRx = Regex("^classes\\d*\\.dex$")
                    ZipFile(p.file).use { zf ->
                        val en = zf.entries()
                        while (en.hasMoreElements()) {
                            val e = en.nextElement()
                            if (e.isDirectory || e.name.contains("..")) continue
                            val keep = when (which) {
                                0 -> e.name.startsWith("lib/") && e.name.endsWith(".so")
                                1 -> dexRx.matches(e.name)
                                2 -> e.name == "AndroidManifest.xml"
                                3 -> e.name.startsWith("META-INF/")
                                4 -> e.name == "resources.arsc"
                                else -> false
                            }
                            if (!keep) continue
                            val dest = File(outDir, e.name)
                            dest.parentFile?.mkdirs()
                            val raw = zf.getInputStream(e).use { it.readBytes() }
                            if (which == 2 && Axml.isBinaryXml(raw)) {
                                File(outDir, "AndroidManifest_decoded.xml").writeText(Axml.decode(raw), Charsets.UTF_8)
                            }
                            dest.writeBytes(raw)
                            cnt++
                        }
                    }
                    runOnUiThread {
                        if (cnt > 0) toast("Extracted $cnt file(s) to Download/$WORK_DIR_NAME/exports/${outDir.name}")
                        else toast("No matching files found in APK")
                    }
                }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openManifestFlagPatcher(ws: File) {
        val mf = File(ws, "raw/AndroidManifest.xml")
        if (!mf.exists()) return toast("AndroidManifest.xml not found in workspace")
        val flags = arrayOf(
            "debuggable" to "Enable / disable android:debuggable",
            "allowBackup" to "Enable / disable android:allowBackup",
            "usesCleartextTraffic" to "Enable / disable HTTP cleartext traffic",
            "extractNativeLibs" to "Enable / disable extractNativeLibs"
        )
        AlertDialog.Builder(this).setTitle("Patch Manifest Flag (AXML)")
            .setItems(flags.map { "${it.first}\n${it.second}" }.toTypedArray()) { _, i ->
                val attrName = flags[i].first
                AlertDialog.Builder(this).setTitle("Set android:$attrName")
                    .setItems(arrayOf("true", "false")) { _, vIdx ->
                        val enable = vIdx == 0
                        val raw = mf.readBytes()
                        val patched = Axml.patchManifestBoolAttr(raw, attrName, enable)
                        if (patched == null) {
                            toast("Attribute android:$attrName is not present in this manifest")
                        } else {
                            mf.writeBytes(patched)
                            runCatching { File(ws, "decoded/AndroidManifest.xml").writeText(Axml.decode(patched), Charsets.UTF_8) }
                            toast("Patched android:$attrName = $enable")
                        }
                    }.show()
            }.setNegativeButton("Cancel", null).show()
    }

    // ---------- Workspace / Mod / Repack / Sign Tab ----------

    private fun renderWorkspaceTab() {
        val t = Th.cur
        body.removeAllViews()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(context, 14), U.dp(context, 12), U.dp(context, 14), U.dp(context, 24))
        }

        val p = parsed
        val defaultWs = p?.let {
            val safe = it.label.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').ifEmpty { "app" }
            File(workspaceBaseDir(), "${safe}_mod")
        }
        val ws = currentWorkspace ?: defaultWs?.takeIf { File(it, ".hallan_apk_meta.json").exists() }
        currentWorkspace = ws

        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = U.cardBg(context, t.surface, 12)
            setPadding(U.dp(context, 14), U.dp(context, 12), U.dp(context, 14), U.dp(context, 12))
            addView(U.eyebrow(context, "APKTOOL-STYLE WORKSPACE", t.accent))
            val msg = if (ws != null && File(ws, "raw").exists()) {
                "Active Workspace: ${ws.name}\nPath: ${ws.path}\n\nEdit decoded XMLs, strings, assets, res/raw, or native libs, then Repack & Sign into an installable APK."
            } else {
                "Unpack this APK into an editable folder under Download/$WORK_DIR_NAME/ to decode binary XMLs, browse assets, patch manifest/XML strings, and rebuild a v1/v2/v3 signed APK."
            }
            addView(U.text(context, msg, 12.5f, t.text).apply { setPadding(0, U.dp(context, 6), 0, 0) })
        }
        col.addView(statusCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@ApkStudioActivity, 10) })

        fun wsBtn(title: String, sub: String, bgCol: Int, fn: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = U.ripple(context, U.round(context, bgCol, 12), 0x44FFFFFF)
                setPadding(U.dp(context, 14), U.dp(context, 12), U.dp(context, 14), U.dp(context, 12))
                addView(U.text(context, title, 14.5f, Color.WHITE).apply { typeface = Fonts.face(Typeface.BOLD) })
                addView(U.text(context, sub, 11.5f, 0xDDFFFFFF.toInt()).apply { setPadding(0, U.dp(context, 2), 0, 0) })
                setOnClickListener { fn() }
            }
            col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@ApkStudioActivity, 8) })
        }

        val depCount = ApkToolchainManager.installedCount(this)
        val javaOk = ApkToolchainManager.findJavaBinary() != null
        wsBtn("Download Dependencies & Toolchain ($depCount/${ApkToolchainManager.DEPS.size})",
            "Download apktool.jar, baksmali, smali, uber-apk-signer · Java runtime: ${if (javaOk) "Ready" else "Not found (Termux optional)"}",
            0xFF455A64.toInt()) { openToolchainManagerDialog() }

        if (p != null) {
            wsBtn("One-Tap Mod Wizard (Simplified)", "Rename app, edit version, toggle flags, swap icon & build signed APK in one flow", 0xFF6A1B9A.toInt()) {
                if (ws != null && File(ws, "raw").exists()) openModWizard(ws)
                else { toast("Unpacking workspace first…"); unpackToWorkspace() }
            }
            wsBtn("1. Decode & Unpack APK to Workspace", "Extract APK tree + decode AndroidManifest.xml & res/*.xml to Download/$WORK_DIR_NAME/", t.accent) { unpackToWorkspace() }
        }
        if (ws != null && File(ws, "raw").exists()) {
            wsBtn("2. Open Workspace in File Manager", "Edit assets, configs, decoded XMLs, images & res/ files", 0xFF00ACC1.toInt()) {
                startActivity(Intent(this, FileListActivity::class.java).putExtra("path", ws.path).putExtra("title", ws.name))
            }
            wsBtn("3. Edit Binary Manifest & XML Strings (AXML)", "Safely patch app name, versionName, versionCode, or res/*.xml strings in-place", 0xFF7C4DFF.toInt()) {
                openAxmlStringEditor(ws)
            }
            wsBtn("4. Patch Manifest Flags (debuggable / backup / HTTP)", "Toggle boolean flags inside binary AndroidManifest.xml directly", 0xFFD84315.toInt()) {
                openManifestFlagPatcher(ws)
            }
            wsBtn("5. Add File to Workspace assets/", "Import any custom config, font, audio, or JSON into raw/assets/", 0xFF00838F.toInt()) {
                addFileTargetWs = ws
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_PICK_ADD_FILE)
            }
            wsBtn("Edit resources.arsc Strings (Binary Patch)", "Safely rename app_name or UI strings directly inside compiled resources.arsc", 0xFF00796B.toInt()) {
                openArscStringPatcher(ws)
            }
            wsBtn("Swap Launcher Icon (All Densities)", "Replace ic_launcher / ic_launcher_round PNGs inside workspace automatically", 0xFFAD1457.toInt()) {
                pendingIconTargetWs = ws
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), REQ_PICK_ICON)
            }
            wsBtn("6. Compile & Sign Modded APK", "Choose Built-in Pure-Kotlin Compiler (instant) or external apktool.jar CLI build", 0xFF2E7D32.toInt()) {
                openCompileChooser(ws)
            }
        }

        if (p != null) {
            wsBtn("Extract Artifacts (.so / DEX / Manifest / Certs)", "Dump native libraries, bytecode, decoded XML, or META-INF to Download/$WORK_DIR_NAME/exports/", 0xFF3949AB.toInt()) {
                extractApkArtifacts(p)
            }
            wsBtn("Compare With Another APK", "Diff permissions, size delta, DEX count, and changed files side-by-side", 0xFF546E7A.toInt()) {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_PICK_COMPARE)
            }
        }

        val signModeDesc = if (customKsFile != null) "Using custom keystore: ${customKsFile!!.name}" else "Default: On-device Developer Test Key (AndroidKeyStore RSA-2048)"
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = U.cardBg(context, t.surface, 12)
            setPadding(U.dp(context, 14), U.dp(context, 12), U.dp(context, 14), U.dp(context, 12))
            addView(U.eyebrow(context, "SIGNING KEYSTORE", t.sub))
            addView(U.text(context, signModeDesc, 12f, t.text).apply { setPadding(0, U.dp(context, 4), 0, U.dp(context, 8)) })
            addView(U.button(context, if (customKsFile == null) "Load Custom .p12 / .pfx / .bks Keystore" else "Switch Back to Developer Test Key") {
                if (customKsFile == null) startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_PICK_KS)
                else { customKsFile = null; toast("Reset to Developer Test Key"); renderWorkspaceTab() }
            })
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@ApkStudioActivity, 6) })

        body.addView(ScrollView(this).apply { addView(col) }, FrameLayout.LayoutParams(-1, -1))
    }

    private fun unpackToWorkspace() {
        val p = parsed ?: return
        val safe = p.label.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').ifEmpty { "apk" }
        val ws = FileOps.unique(workspaceBaseDir(), "${safe}_mod").apply { mkdirs() }
        val rawDir = File(ws, "raw").apply { mkdirs() }
        val decDir = File(ws, "decoded").apply { mkdirs() }

        toast("Unpacking & decoding APK\u2026")
        Thread {
            val storedList = JSONArray()
            var count = 0
            ZipFile(p.file).use { zf ->
                val en = zf.entries()
                while (en.hasMoreElements()) {
                    val e = en.nextElement()
                    if (e.isDirectory || e.name.contains("..")) continue
                    if (e.method == ZipEntry.STORED) storedList.put(e.name)
                    val out = File(rawDir, e.name)
                    out.parentFile?.mkdirs()
                    zf.getInputStream(e).use { inp -> FileOutputStream(out).use { it.write(inp.readBytes()) } }
                    count++

                    if (e.name == "AndroidManifest.xml" || (e.name.startsWith("res/") && e.name.endsWith(".xml"))) {
                        val bytes = out.readBytes()
                        if (Axml.isBinaryXml(bytes)) {
                            val decOut = File(decDir, e.name)
                            decOut.parentFile?.mkdirs()
                            decOut.writeText(Axml.decode(bytes), Charsets.UTF_8)
                        }
                    }
                }
            }
            val meta = JSONObject()
                .put("sourceApk", p.file.path)
                .put("label", p.label)
                .put("package", p.pkgName)
                .put("minSdk", p.minSdk)
                .put("targetSdk", p.targetSdk)
                .put("storedEntries", storedList)
            File(ws, ".hallan_apk_meta.json").writeText(meta.toString(2), Charsets.UTF_8)
            val yml = buildString {
                append("apkFileName: ").append(p.file.name).append('\n')
                append("packageInfo:\n")
                append("  forcedPackageId: '127'\n")
                append("  renameManifestPackage: ").append(p.pkgName).append('\n')
                append("sdkInfo:\n")
                append("  minSdkVersion: '").append(p.minSdk).append("'\n")
                append("  targetSdkVersion: '").append(p.targetSdk).append("'\n")
                append("versionInfo:\n")
                append("  versionCode: '").append(p.verCode).append("'\n")
                append("  versionName: ").append(p.verName).append('\n')
            }
            File(ws, "apktool.yml").writeText(yml, Charsets.UTF_8)
            runCatching { File(ws, "security_audit.txt").writeText(buildSecurityReport(p), Charsets.UTF_8) }
            runCatching {
                val arscFile = File(rawDir, "resources.arsc")
                if (arscFile.exists()) {
                    val (sum, strs) = ArscReader.parse(arscFile.readBytes())
                    File(ws, "arsc_summary.txt").writeText(sum, Charsets.UTF_8)
                    File(ws, "arsc_strings.txt").writeText(strs.joinToString("\n"), Charsets.UTF_8)
                }
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                currentWorkspace = ws
                toast("Unpacked $count files to ${ws.name}")
                renderWorkspaceTab()
            }
        }.start()
    }

    private fun openAxmlStringEditor(ws: File) {
        val rawDir = File(ws, "raw")
        val xmlFiles = rawDir.walkTopDown().filter { it.isFile && (it.name == "AndroidManifest.xml" || it.extension == "xml") }
            .map { it.relativeTo(rawDir).path }.sorted().toList()
        if (xmlFiles.isEmpty()) return toast("No XML files in workspace")

        AlertDialog.Builder(this).setTitle("Pick Binary XML to Patch")
            .setItems(xmlFiles.toTypedArray()) { _, w ->
                val target = File(rawDir, xmlFiles[w])
                val bytes = target.readBytes()
                if (!Axml.isBinaryXml(bytes)) {
                    startActivity(Intent(this, TextEditorActivity::class.java).putExtra("path", target.path))
                    return@setItems
                }
                val strings = Axml.readStringPool(bytes)
                if (strings.isEmpty()) return@setItems toast("StringPool is empty")
                val shownIdx = strings.indices.filter { strings[it].isNotBlank() }
                val itemsText = shownIdx.map { "[$it] ${strings[it]}" }.toTypedArray()
                AlertDialog.Builder(this).setTitle(target.name + " Strings (${shownIdx.size})")
                    .setItems(itemsText) { _, pos ->
                        val strIdx = shownIdx[pos]
                        val curVal = strings[strIdx]
                        val et = EditText(this).apply { setText(curVal); setSelection(text.length) }
                        AlertDialog.Builder(this).setTitle("Edit String #$strIdx")
                            .setMessage("Warning: Changing package or critical component names may require updating references.")
                            .setView(et)
                            .setPositiveButton("Apply") { _, _ ->
                                val nextVal = et.text.toString()
                                val patched = runCatching { Axml.patchStringPool(bytes, mapOf(strIdx to nextVal)) }
                                    .onFailure { toast("Cannot rewrite this XML: ${it.message}") }.getOrNull() ?: return@setPositiveButton
                                target.writeBytes(patched)
                                val decCopy = File(File(ws, "decoded"), xmlFiles[w])
                                decCopy.parentFile?.mkdirs()
                                decCopy.writeText(Axml.decode(patched), Charsets.UTF_8)
                                toast("Patched ${target.name} string #$strIdx")
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                    .setNeutralButton("Edit versionCode") { _, _ ->
                        if (target.name != "AndroidManifest.xml") return@setNeutralButton toast("Only applies to AndroidManifest.xml")
                        val et = EditText(this).apply { hint = "New integer versionCode"; inputType = InputType.TYPE_CLASS_NUMBER }
                        AlertDialog.Builder(this).setTitle("Patch versionCode").setView(et).setPositiveButton("Apply") { _, _ ->
                            val vc = et.text.toString().trim().toIntOrNull() ?: return@setPositiveButton
                            val patched = Axml.patchManifestVersionCode(bytes, vc)
                            target.writeBytes(patched)
                            val decManifest = File(File(ws, "decoded"), "AndroidManifest.xml")
                            decManifest.parentFile?.mkdirs()
                            decManifest.writeText(Axml.decode(patched), Charsets.UTF_8)
                            toast("Updated versionCode to $vc")
                        }.setNegativeButton("Cancel", null).show()
                    }
                    .setNegativeButton("Close", null)
                    .show()
            }.show()
    }

    private fun promptKeystoreCredentials(ksFile: File) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(context, 20), U.dp(context, 10), U.dp(context, 20), 0)
        }
        val spEt = EditText(this).apply { hint = "Keystore password"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val alEt = EditText(this).apply { hint = "Key alias (optional for single-key .p12)" }
        val kpEt = EditText(this).apply { hint = "Key password (leave empty if same)"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        box.addView(spEt); box.addView(alEt); box.addView(kpEt)
        AlertDialog.Builder(this).setTitle("Keystore Details").setView(box).setPositiveButton("Use Keystore") { _, _ ->
            customKsFile = ksFile; customKsPass = spEt.text.toString(); customKsAlias = alEt.text.toString().trim(); customKsKeyPass = kpEt.text.toString()
            toast("Keystore loaded: ${ksFile.name}")
            renderWorkspaceTab()
        }.setNegativeButton("Cancel", null).show()
    }

    private fun openToolchainManagerDialog() {
        val deps = ApkToolchainManager.DEPS
        val rows = deps.map { d ->
            val ok = ApkToolchainManager.isInstalled(this, d)
            val sz = if (ok) " (${U.size(ApkToolchainManager.fileFor(this, d).length())})" else ""
            val status = if (ok) "[INSTALLED]$sz" else "[Tap to download]"
            "${d.title} $status\n${d.description}"
        }.toMutableList()
        val javaPath = ApkToolchainManager.findJavaBinary() ?: "Not installed"
        val aaptPath = ApkToolchainManager.findAapt2Binary(this) ?: "Not installed"
        rows.add("Import Local Tool (.jar / aapt2)\nPick a downloaded file from device storage")
        rows.add("Runtime Status\nJava: $javaPath · aapt2: $aaptPath")

        AlertDialog.Builder(this).setTitle("APK Studio Dependencies")
            .setItems(rows.toTypedArray()) { _, idx ->
                when {
                    idx in deps.indices -> {
                        val dep = deps[idx]
                        if (ApkToolchainManager.isInstalled(this, dep)) {
                            val f = ApkToolchainManager.fileFor(this, dep)
                            AlertDialog.Builder(this).setTitle(dep.title)
                                .setMessage("Installed: ${U.size(f.length())}\nSHA-256:\n${ApkToolchainManager.sha256(f).take(32)}…")
                                .setPositiveButton("Re-download") { _, _ -> startDepDownload(dep) }
                                .setNeutralButton("Delete") { _, _ -> f.delete(); toast("Removed ${dep.fileName}"); renderWorkspaceTab() }
                                .setNegativeButton("Close", null).show()
                        } else {
                            startDepDownload(dep)
                        }
                    }
                    idx == deps.size -> startActivityForResult(
                        Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                        REQ_PICK_TOOL
                    )
                    else -> AlertDialog.Builder(this).setTitle("On-Device Compile Runtimes")
                        .setMessage("Java: $javaPath\naapt2: $aaptPath\n\n• Built-in Pure-Kotlin Compiler + apksig Signer ALWAYS works offline without Java.\n• For full apktool.jar CLI compilation of decoded XML/Smali, install Termux and run:\n  pkg install openjdk-17 aapt2")
                        .setPositiveButton("OK", null).show()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun startDepDownload(dep: ApkToolchainManager.ToolDep) {
        val cancel = java.util.concurrent.atomic.AtomicBoolean(false)
        val msgTv = TextView(this).apply {
            text = "Connecting to ${dep.title}…"
            setPadding(U.dp(context, 20), U.dp(context, 14), U.dp(context, 20), U.dp(context, 10))
            textSize = 13f
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("Downloading ${dep.fileName}")
            .setView(msgTv)
            .setCancelable(false)
            .setNegativeButton("Cancel") { _, _ -> cancel.set(true) }
            .show()

        ApkToolchainManager.download(
            this, dep, cancel,
            onProgress = { got, total ->
                runOnUiThread {
                    val pct = if (total > 0) ((got * 100) / total).toInt().coerceIn(0, 100) else -1
                    msgTv.text = if (pct >= 0) "${U.size(got)} / ${U.size(total)}  ($pct%)" else U.size(got)
                }
            },
            onDone = { res ->
                runOnUiThread {
                    runCatching { dlg.dismiss() }
                    if (res.isSuccess) {
                        toast("Downloaded ${dep.fileName} (${U.size(res.getOrThrow().length())})")
                        renderWorkspaceTab()
                    } else {
                        AlertDialog.Builder(this).setTitle("Download Failed")
                            .setMessage(res.exceptionOrNull()?.message ?: "Network error")
                            .setPositiveButton("OK", null).show()
                    }
                }
            }
        )
    }

    private fun openCompileChooser(ws: File) {
        val apktoolReady = ApkToolchainManager.isInstalled(this, ApkToolchainManager.DEPS[0])
        val javaReady = ApkToolchainManager.findJavaBinary() != null
        val opts = arrayOf(
            "Built-in Pure-Kotlin Compiler + Sign (Recommended · Works Offline)\nRepacks raw/, aligns resources.arsc & .so, applies v1+v2+v3 signature",
            "Compile with apktool.jar CLI (${if (apktoolReady && javaReady) "Ready" else "Needs apktool + Java"})\nFull decoded XML/resource rebuild + v1+v2+v3 signature"
        )
        AlertDialog.Builder(this).setTitle("Compile & Sign APK")
            .setItems(opts) { _, which ->
                if (which == 0) repackWorkspaceDialog(ws)
                else runApktoolCompileDialog(ws)
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun runApktoolCompileDialog(ws: File) {
        if (!ApkToolchainManager.isInstalled(this, ApkToolchainManager.DEPS[0]) || ApkToolchainManager.findJavaBinary() == null) {
            AlertDialog.Builder(this).setTitle("Toolchain Needed")
                .setMessage("Full apktool.jar compilation needs:\n1. apktool.jar (download in Dependencies Manager)\n2. Java runtime (e.g., Termux: pkg install openjdk-17 aapt2)\n\nYou can also use the Built-in Pure-Kotlin Compiler right now for assets, icons, AXML strings, ARSC strings, and manifest flags.")
                .setPositiveButton("Open Dependencies") { _, _ -> openToolchainManagerDialog() }
                .setNeutralButton("Use Built-in Compiler") { _, _ -> repackWorkspaceDialog(ws) }
                .setNegativeButton("Cancel", null).show()
            return
        }
        val outUnsigned = File(cacheDir, "apktool_out_${System.currentTimeMillis()}.apk")
        val outSigned = FileOps.unique(workspaceBaseDir(), ws.name.removeSuffix("_mod") + "_apktool_signed.apk")
        val logSb = StringBuilder()
        val logTv = TextView(this).apply {
            typeface = Typeface.MONOSPACE; textSize = 11f
            setPadding(U.dp(context, 14), U.dp(context, 10), U.dp(context, 14), U.dp(context, 10))
            text = "Starting apktool build…\n"
        }
        val scroll = ScrollView(this).apply { addView(logTv) }
        val dlg = AlertDialog.Builder(this).setTitle("Apktool Compile Console")
            .setView(scroll).setCancelable(false).setPositiveButton("Close", null).show()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false

        ApkToolchainManager.runApktoolBuild(
            this, File(ws, "raw"), outUnsigned,
            onLine = { line ->
                runOnUiThread {
                    logSb.append(line).append('\n')
                    logTv.text = logSb.toString()
                    scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                }
            },
            onDone = { ok, msg ->
                runOnUiThread {
                    logSb.append("\n").append(msg).append('\n')
                    if (ok && outUnsigned.exists()) {
                        logSb.append("Signing with apksig (v1+v2+v3)…\n")
                        logTv.text = logSb.toString()
                        Thread {
                            val signRes = runCatching {
                                val meta = runCatching { JSONObject(File(ws, ".hallan_apk_meta.json").readText()) }.getOrDefault(JSONObject())
                                val minSdk = meta.optInt("minSdk", 24)
                                val pair = if (customKsFile != null) Signer.loadCustomKeystore(customKsFile!!, customKsPass, customKsAlias, customKsKeyPass) else Signer.getOrCreateDevKey()
                                Signer.signApk(outUnsigned, outSigned, minSdk, pair.first, pair.second)
                                outUnsigned.delete()
                            }
                            runOnUiThread {
                                dlg.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                                if (signRes.isSuccess) {
                                    logSb.append("SIGNED: ${outSigned.path}\n")
                                    logTv.text = logSb.toString()
                                    toast("Built & signed ${outSigned.name}")
                                } else {
                                    logSb.append("SIGN ERROR: ${signRes.exceptionOrNull()?.message}\n")
                                    logTv.text = logSb.toString()
                                }
                            }
                        }.start()
                    } else {
                        logTv.text = logSb.toString()
                        dlg.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
                    }
                }
            }
        )
    }

    private fun openModWizard(ws: File) {
        val t = Th.cur
        val p = parsed
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(context, 18), U.dp(context, 12), U.dp(context, 18), U.dp(context, 6))
        }
        val oldNameEt = EditText(this).apply { hint = "Exact existing app name to replace (optional)"; setSingleLine(true) }
        val newNameEt = EditText(this).apply { hint = "New app name (optional)"; setSingleLine(true) }
        val verNameEt = EditText(this).apply { hint = "New versionName (current: ${p?.verName ?: ""})"; setSingleLine(true) }
        val verCodeEt = EditText(this).apply { hint = "New versionCode (current: ${p?.verCode ?: ""})"; inputType = InputType.TYPE_CLASS_NUMBER; setSingleLine(true) }
        val chkDebug = CheckBox(this).apply { text = "Force android:debuggable = false" }
        val chkBackup = CheckBox(this).apply { text = "Force android:allowBackup = false" }
        val chkClear = CheckBox(this).apply { text = "Force usesCleartextTraffic = false" }
        wrap.addView(U.text(this, "Apply quick mods to Manifest + resources.arsc, then compile & sign automatically.", 12f, t.sub))
        listOf(oldNameEt, newNameEt, verNameEt, verCodeEt, chkDebug, chkBackup, chkClear).forEach { wrap.addView(it) }

        AlertDialog.Builder(this).setTitle("One-Tap Mod Wizard")
            .setView(ScrollView(this).apply { addView(wrap) })
            .setPositiveButton("Apply & Compile") { _, _ ->
                val oldN = oldNameEt.text.toString().trim()
                val newN = newNameEt.text.toString().trim()
                val vName = verNameEt.text.toString().trim()
                val vCode = verCodeEt.text.toString().trim().toIntOrNull()
                val mf = File(ws, "raw/AndroidManifest.xml")
                val arsc = File(ws, "raw/resources.arsc")
                val logs = mutableListOf<String>()

                if (mf.exists()) {
                    var bytes = mf.readBytes()
                    if (vCode != null) {
                        bytes = Axml.patchManifestVersionCode(bytes, vCode)
                        logs.add("versionCode → $vCode")
                    }
                    if (vName.isNotEmpty() && !p?.verName.isNullOrEmpty()) {
                        val pool = Axml.readStringPool(bytes)
                        val edits = HashMap<Int, String>()
                        pool.forEachIndexed { idx, s -> if (s == p!!.verName) edits[idx] = vName }
                        if (edits.isNotEmpty()) { bytes = Axml.patchStringPool(bytes, edits); logs.add("versionName → $vName") }
                    }
                    if (oldN.isNotEmpty() && newN.isNotEmpty()) {
                        val pool = Axml.readStringPool(bytes)
                        val edits = HashMap<Int, String>()
                        pool.forEachIndexed { idx, s -> if (s == oldN) edits[idx] = newN }
                        if (edits.isNotEmpty()) { bytes = Axml.patchStringPool(bytes, edits); logs.add("Manifest name → $newN") }
                    }
                    if (chkDebug.isChecked) Axml.patchManifestBoolAttr(bytes, "debuggable", false)?.let { bytes = it; logs.add("debuggable → false") }
                    if (chkBackup.isChecked) Axml.patchManifestBoolAttr(bytes, "allowBackup", false)?.let { bytes = it; logs.add("allowBackup → false") }
                    if (chkClear.isChecked) Axml.patchManifestBoolAttr(bytes, "usesCleartextTraffic", false)?.let { bytes = it; logs.add("usesCleartextTraffic → false") }
                    mf.writeBytes(bytes)
                    runCatching { File(ws, "decoded/AndroidManifest.xml").writeText(Axml.decode(bytes), Charsets.UTF_8) }
                }
                if (oldN.isNotEmpty() && newN.isNotEmpty() && arsc.exists()) {
                    val patchedArsc = ArscReader.patchGlobalString(arsc.readBytes(), oldN, newN)
                    if (patchedArsc != null) { arsc.writeBytes(patchedArsc); logs.add("resources.arsc '$oldN' → '$newN'") }
                }
                if (logs.isNotEmpty()) toast("Applied: ${logs.joinToString(", ")}")
                val outApk = FileOps.unique(workspaceBaseDir(), ws.name.removeSuffix("_mod") + "_mod_signed.apk")
                buildAndSignWorkspace(ws, outApk)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openArscStringPatcher(ws: File) {
        val arsc = File(ws, "raw/resources.arsc")
        if (!arsc.exists()) return toast("resources.arsc not found in workspace")
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(context, 18), U.dp(context, 12), U.dp(context, 18), U.dp(context, 6))
        }
        val findEt = EditText(this).apply { hint = "Exact string to find (e.g. Old App Name)"; setSingleLine(true) }
        val repEt = EditText(this).apply { hint = "Replacement string (e.g. New App Name)"; setSingleLine(true) }
        wrap.addView(findEt); wrap.addView(repEt)
        AlertDialog.Builder(this).setTitle("Patch resources.arsc String Pool")
            .setView(wrap)
            .setPositiveButton("Patch") { _, _ ->
                val f = findEt.text.toString()
                val r = repEt.text.toString()
                if (f.isEmpty()) return@setPositiveButton toast("Enter text to find")
                val patched = ArscReader.patchGlobalString(arsc.readBytes(), f, r)
                if (patched == null) toast("String '$f' not found in resources.arsc global pool")
                else {
                    arsc.writeBytes(patched)
                    arscLoadedFor = null
                    toast("Patched resources.arsc! Tap Compile & Sign to rebuild APK.")
                }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun replaceWorkspaceLauncherIcons(ws: File, imgUri: Uri): Int {
        val src = runCatching {
            contentResolver.openInputStream(imgUri)?.use { android.graphics.BitmapFactory.decodeStream(it) }
        }.getOrNull() ?: return 0
        val rawDir = File(ws, "raw")
        val iconFiles = rawDir.walkTopDown().filter {
            it.isFile && (it.name == "ic_launcher.png" || it.name == "ic_launcher_round.png" || it.name == "ic_launcher.webp")
        }.toList()
        var count = 0
        for (f in iconFiles) {
            runCatching {
                val orig = android.graphics.BitmapFactory.decodeFile(f.path)
                val tw = orig?.width ?: 192
                val th = orig?.height ?: 192
                val scaled = android.graphics.Bitmap.createScaledBitmap(src, tw, th, true)
                val fmt = if (f.extension.equals("webp", true)) android.graphics.Bitmap.CompressFormat.WEBP else android.graphics.Bitmap.CompressFormat.PNG
                FileOutputStream(f).use { scaled.compress(fmt, 95, it) }
                count++
            }
        }
        return count
    }

    private fun repackWorkspaceDialog(ws: File) {
        val et = EditText(this).apply {
            setText(ws.name.removeSuffix("_mod") + "_signed.apk")
            setSelection(text.length)
        }
        AlertDialog.Builder(this).setTitle("Build & Sign APK").setView(et).setPositiveButton("Build") { _, _ ->
            var outName = et.text.toString().trim().ifEmpty { "mod_signed.apk" }
            if (!outName.lowercase().endsWith(".apk")) outName += ".apk"
            val outApk = FileOps.unique(workspaceBaseDir(), outName.replace('/', '_'))
            buildAndSignWorkspace(ws, outApk)
        }.setNegativeButton("Cancel", null).show()
    }

    private fun buildAndSignWorkspace(ws: File, outSignedApk: File) {
        val t = Th.cur
        val dlg = AlertDialog.Builder(this).setTitle("Building APK\u2026").setMessage("Repackaging resources & signing (v1/v2/v3)\u2026").setCancelable(false).show()
        Thread {
            val res = runCatching {
                val meta = runCatching { JSONObject(File(ws, ".hallan_apk_meta.json").readText()) }.getOrDefault(JSONObject())
                val minSdk = meta.optInt("minSdk", 24)
                val stored = HashSet<String>()
                meta.optJSONArray("storedEntries")?.let { arr -> for (i in 0 until arr.length()) stored.add(arr.optString(i)) }

                val rawDir = File(ws, "raw")
                val unsignedApk = File(cacheDir, "unsigned_${System.currentTimeMillis()}.apk")
                val pair = if (customKsFile != null) {
                    Signer.loadCustomKeystore(customKsFile!!, customKsPass, customKsAlias, customKsKeyPass)
                } else {
                    Signer.getOrCreateDevKey()
                }
                Signer.packRawDir(rawDir, unsignedApk, stored)
                Signer.signApk(unsignedApk, outSignedApk, minSdk, pair.first, pair.second)
                unsignedApk.delete()
                outSignedApk
            }
            runOnUiThread {
                dlg.dismiss()
                if (isFinishing || isDestroyed) return@runOnUiThread
                val f = res.getOrNull()
                if (f == null || !f.exists()) {
                    AlertDialog.Builder(this).setTitle("Build Failed").setMessage(res.exceptionOrNull()?.message ?: "Unknown error").setPositiveButton("OK", null).show()
                    return@runOnUiThread
                }
                AlertDialog.Builder(this).setTitle("APK Built & Signed")
                    .setMessage("Saved to:\n${f.path}\nSize: ${U.size(f.length())}\n\nSchemes: APK v1 + v2 + v3")
                    .setPositiveButton("Install APK") { _, _ -> Opener.installApk(this, f) }
                    .setNeutralButton("Inspect") { _, _ -> loadApk(f, f.nameWithoutExtension) }
                    .setNegativeButton("Share") { _, _ ->
                        runCatching {
                            val uri = FileProvider.getUriForFile(this, "$packageName.provider", f)
                            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/vnd.android.package-archive").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share APK"))
                        }.onFailure { toast("Cannot share APK") }
                    }.show()
            }
        }.start()
    }

    // ---------- Pure-Kotlin Binary XML (AXML) Decoder & StringPool Patcher ----------

    private object Axml {
        private const val CHUNK_AXML = 0x00080003
        private const val CHUNK_STRING_POOL = 0x001C0001
        private const val CHUNK_RES_MAP = 0x00080180
        private const val CHUNK_START_NS = 0x00100100
        private const val CHUNK_END_NS = 0x00100101
        private const val CHUNK_START_TAG = 0x00100102
        private const val CHUNK_END_TAG = 0x00100103
        private const val CHUNK_TEXT = 0x00100104

        private val ANDROID_ATTRS = mapOf(
            0x01010000 to "theme", 0x01010001 to "label", 0x01010002 to "icon", 0x01010003 to "name",
            0x0101000f to "debuggable", 0x01010010 to "exported", 0x01010011 to "permission",
            0x01010018 to "authorities", 0x01010020 to "required", 0x01010024 to "value",
            0x010100d0 to "id", 0x010100f4 to "layout_width", 0x010100f5 to "layout_height",
            0x0101014f to "text", 0x0101020c to "minSdkVersion", 0x0101021b to "versionCode",
            0x0101021c to "versionName", 0x01010270 to "targetSdkVersion", 0x01010280 to "allowBackup",
            0x010104e2 to "usesCleartextTraffic", 0x01010527 to "networkSecurityConfig"
        )

        fun isBinaryXml(b: ByteArray) = b.size >= 8 && le16(b, 0) == 0x0003 && le16(b, 2) == 0x0008

        private fun le16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
        private fun le32(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

        private fun putLe16(b: ByteArray, o: Int, v: Int) { b[o] = (v and 0xFF).toByte(); b[o + 1] = ((v ushr 8) and 0xFF).toByte() }
        private fun putLe32(b: ByteArray, o: Int, v: Int) {
            b[o] = (v and 0xFF).toByte(); b[o + 1] = ((v ushr 8) and 0xFF).toByte()
            b[o + 2] = ((v ushr 16) and 0xFF).toByte(); b[o + 3] = ((v ushr 24) and 0xFF).toByte()
        }

        fun readStringPool(b: ByteArray): List<String> {
            if (!isBinaryXml(b) || b.size < 36) return emptyList()
            val pos = 8
            if ((le16(b, pos) and 0xFFFF) != 0x0001) return emptyList()
            val strCount = le32(b, pos + 8)
            val flags = le32(b, pos + 16)
            val strStart = pos + le32(b, pos + 20)
            val isUtf8 = (flags and 0x100) != 0
            val offBase = pos + le16(b, pos + 2)
            val out = ArrayList<String>(strCount)
            for (i in 0 until strCount) {
                val off = strStart + le32(b, offBase + i * 4)
                if (off < 0 || off >= b.size) { out.add(""); continue }
                out.add(readStrAt(b, off, isUtf8))
            }
            return out
        }

        private fun readStrAt(b: ByteArray, off: Int, utf8: Boolean): String {
            var p = off
            return if (utf8) {
                if (p >= b.size) return ""
                val u16len = b[p++].toInt() and 0xFF
                if ((u16len and 0x80) != 0 && p < b.size) p++
                if (p >= b.size) return ""
                var blen = b[p++].toInt() and 0xFF
                if ((blen and 0x80) != 0 && p < b.size) blen = ((blen and 0x7F) shl 8) or (b[p++].toInt() and 0xFF)
                val safe = blen.coerceIn(0, (b.size - p).coerceAtLeast(0))
                String(b, p, safe, Charsets.UTF_8)
            } else {
                if (p + 1 >= b.size) return ""
                var len = le16(b, p); p += 2
                if ((len and 0x8000) != 0 && p + 1 < b.size) {
                    len = ((len and 0x7FFF) shl 16) or le16(b, p); p += 2
                }
                val safeBytes = (len * 2).coerceIn(0, (b.size - p).coerceAtLeast(0))
                String(b, p, safeBytes, Charsets.UTF_16LE)
            }
        }

        fun decode(b: ByteArray): String {
            if (!isBinaryXml(b)) return b.toString(Charsets.UTF_8)
            val sb = StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            var strings = emptyList<String>()
            var resIds = IntArray(0)
            val nsMap = LinkedHashMap<String, String>()
            val pendingNs = ArrayList<Pair<String, String>>()
            var indent = 0
            var pos = 8

            fun s(idx: Int): String = if (idx in strings.indices) strings[idx] else ""
            fun esc(v: String) = v.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

            while (pos + 8 <= b.size) {
                val type = le16(b, pos)
                val hdrSize = le16(b, pos + 2)
                val chunkSize = le32(b, pos + 4)
                if (chunkSize < 8 || pos + chunkSize > b.size) break
                when (type) {
                    0x0001 -> strings = readStringPool(b)
                    0x0180 -> {
                        val cnt = (chunkSize - hdrSize) / 4
                        resIds = IntArray(cnt) { le32(b, pos + hdrSize + it * 4) }
                    }
                    0x0100 -> {
                        val pfx = s(le32(b, pos + 16))
                        val uri = s(le32(b, pos + 20))
                        if (uri.isNotEmpty()) {
                            nsMap[uri] = pfx
                            pendingNs.add(pfx to uri)
                        }
                    }
                    0x0102 -> {
                        val ns = s(le32(b, pos + 16))
                        val name = s(le32(b, pos + 20))
                        val attrStart = le16(b, pos + 24)
                        val attrSize = le16(b, pos + 26).coerceAtLeast(20)
                        val attrCnt = le16(b, pos + 28)
                        val tag = if (ns.isNotEmpty() && !nsMap[ns].isNullOrEmpty()) "${nsMap[ns]}:$name" else name

                        repeat(indent) { sb.append("    ") }
                        sb.append('<').append(tag)
                        if (pendingNs.isNotEmpty()) {
                            pendingNs.forEach { (p, u) -> sb.append(" xmlns:").append(p).append("=\"").append(esc(u)).append('"') }
                            pendingNs.clear()
                        }
                        for (i in 0 until attrCnt) {
                            val ao = pos + hdrSize + (attrStart - 20).coerceAtLeast(0) + 20 + i * attrSize
                            if (ao + 20 > pos + chunkSize) break
                            val aNs = s(le32(b, ao))
                            val aNameIdx = le32(b, ao + 4)
                            var aName = s(aNameIdx)
                            if (aName.isEmpty() && aNameIdx in resIds.indices) {
                                aName = ANDROID_ATTRS[resIds[aNameIdx]] ?: "attr_${aNameIdx}"
                            }
                            val aRawIdx = le32(b, ao + 8)
                            val vType = b[ao + 15].toInt() and 0xFF
                            val vData = le32(b, ao + 16)
                            val valStr = formatAttrValue(vType, vData, aRawIdx, ::s)
                            val pfx = nsMap[aNs]
                            sb.append(if (attrCnt > 2) "\n" + "    ".repeat(indent + 1) else " ")
                            if (!pfx.isNullOrEmpty()) sb.append(pfx).append(':')
                            sb.append(aName).append("=\"").append(esc(valStr)).append('"')
                        }
                        sb.append(">\n")
                        indent++
                    }
                    0x0103 -> {
                        indent = (indent - 1).coerceAtLeast(0)
                        val ns = s(le32(b, pos + 16))
                        val name = s(le32(b, pos + 20))
                        val tag = if (ns.isNotEmpty() && !nsMap[ns].isNullOrEmpty()) "${nsMap[ns]}:$name" else name
                        repeat(indent) { sb.append("    ") }
                        sb.append("</").append(tag).append(">\n")
                    }
                    0x0104 -> {
                        val txt = s(le32(b, pos + 16))
                        if (txt.isNotBlank()) { repeat(indent) { sb.append("    ") }; sb.append(esc(txt)).append('\n') }
                    }
                }
                pos += chunkSize
            }
            return sb.toString()
        }

        private fun formatAttrValue(t: Int, d: Int, rawIdx: Int, s: (Int) -> String): String = when (t) {
            0x03 -> s(d).ifEmpty { if (rawIdx >= 0) s(rawIdx) else "" }
            0x01 -> String.format("@0x%08x", d)
            0x02 -> String.format("?0x%08x", d)
            0x04 -> java.lang.Float.intBitsToFloat(d).toString()
            0x05 -> complexFloat(d).toString() + (arrayOf("px", "dp", "sp", "pt", "in", "mm").getOrElse(d and 0xF) { "px" })
            0x06 -> String.format("%.1f%%", complexFloat(d) * 100f)
            0x10 -> d.toString()
            0x11 -> String.format("0x%X", d)
            0x12 -> if (d != 0) "true" else "false"
            in 0x1C..0x1F -> String.format("#%08X", d)
            else -> if (rawIdx >= 0) s(rawIdx) else String.format("0x%X", d)
        }

        private fun complexFloat(d: Int): Float {
            val mantissa = (d and 0xFFFFFF00.toInt())
            val radix = (d ushr 4) and 0x3
            val shifts = floatArrayOf(1f / 256f, 1f / (1 shl 15), 1f / (1 shl 23), 1f / (1 shl 31))
            return mantissa * shifts[radix]
        }

        fun patchStringPool(b: ByteArray, edits: Map<Int, String>): ByteArray {
            if (!isBinaryXml(b)) error("Not binary XML")
            val spPos = 8
            if ((le16(b, spPos) and 0xFFFF) != 0x0001) error("Missing StringPool")
            val hdrSize = le16(b, spPos + 2)
            val oldChunkSize = le32(b, spPos + 4)
            val strCount = le32(b, spPos + 8)
            val styleCount = le32(b, spPos + 12)
            if (styleCount != 0) error("Styled StringPools cannot be patched in-place")
            val flags = le32(b, spPos + 16) and 0x100.inv() // Write cleanly in UTF-16LE

            val origStrings = readStringPool(b).toMutableList()
            edits.forEach { (idx, value) -> if (idx in origStrings.indices) origStrings[idx] = value }

            val strBytes = ByteArrayOutputStream()
            val offsets = IntArray(strCount)
            for (i in 0 until strCount) {
                offsets[i] = strBytes.size()
                val text = origStrings[i]
                val len = text.length
                if (len >= 0x8000) {
                    val hi = ((len ushr 16) and 0x7FFF) or 0x8000
                    val lo = len and 0xFFFF
                    strBytes.write(hi and 0xFF); strBytes.write((hi ushr 8) and 0xFF)
                    strBytes.write(lo and 0xFF); strBytes.write((lo ushr 8) and 0xFF)
                } else {
                    strBytes.write(len and 0xFF); strBytes.write((len ushr 8) and 0xFF)
                }
                val u16 = text.toByteArray(Charsets.UTF_16LE)
                strBytes.write(u16)
                strBytes.write(0); strBytes.write(0)
            }
            while (strBytes.size() % 4 != 0) strBytes.write(0)

            val newStrStart = hdrSize + strCount * 4
            val newChunkSize = newStrStart + strBytes.size()
            val tail = b.copyOfRange(spPos + oldChunkSize, b.size)
            val totalSize = 8 + newChunkSize + tail.size

            val out = ByteArray(totalSize)
            System.arraycopy(b, 0, out, 0, 8)
            putLe32(out, 4, totalSize)

            // StringPool header
            putLe16(out, spPos, 0x0001); putLe16(out, spPos + 2, hdrSize)
            putLe32(out, spPos + 4, newChunkSize); putLe32(out, spPos + 8, strCount)
            putLe32(out, spPos + 12, 0); putLe32(out, spPos + 16, flags)
            putLe32(out, spPos + 20, newStrStart); putLe32(out, spPos + 24, 0)
            for (i in 0 until strCount) putLe32(out, spPos + hdrSize + i * 4, offsets[i])
            val sData = strBytes.toByteArray()
            System.arraycopy(sData, 0, out, spPos + newStrStart, sData.size)
            System.arraycopy(tail, 0, out, spPos + newChunkSize, tail.size)
            return out
        }

        fun patchManifestVersionCode(b: ByteArray, newVersionCode: Int): ByteArray {
            if (!isBinaryXml(b)) return b
            val out = b.copyOf()
            val strings = readStringPool(out)
            var resIds = IntArray(0)
            var pos = 8
            while (pos + 8 <= out.size) {
                val type = le16(out, pos)
                val hdrSize = le16(out, pos + 2)
                val chunkSize = le32(out, pos + 4)
                if (chunkSize < 8 || pos + chunkSize > out.size) break
                if (type == 0x0180) {
                    resIds = IntArray((chunkSize - hdrSize) / 4) { le32(out, pos + hdrSize + it * 4) }
                } else if (type == 0x0102) {
                    val tagName = strings.getOrNull(le32(out, pos + 20))
                    if (tagName == "manifest") {
                        val attrStart = le16(out, pos + 24)
                        val attrSize = le16(out, pos + 26).coerceAtLeast(20)
                        val attrCnt = le16(out, pos + 28)
                        for (i in 0 until attrCnt) {
                            val ao = pos + hdrSize + (attrStart - 20).coerceAtLeast(0) + 20 + i * attrSize
                            val aNameIdx = le32(out, ao + 4)
                            val isVc = strings.getOrNull(aNameIdx) == "versionCode" || resIds.getOrNull(aNameIdx) == 0x0101021b
                            if (isVc) {
                                out[ao + 15] = 0x10.toByte()
                                putLe32(out, ao + 16, newVersionCode)
                                return out
                            }
                        }
                    }
                }
                pos += chunkSize
            }
            return out
        }

        /** Patches an existing boolean attribute (debuggable, allowBackup, usesCleartextTraffic, extractNativeLibs) inside binary AndroidManifest.xml. */
        fun patchManifestBoolAttr(b: ByteArray, attrName: String, value: Boolean): ByteArray? {
            if (!isBinaryXml(b)) return null
            val out = b.copyOf()
            val strings = readStringPool(out)
            val resIdMap = mapOf(
                "debuggable" to 0x0101000f,
                "allowBackup" to 0x01010280,
                "usesCleartextTraffic" to 0x010104ec,
                "extractNativeLibs" to 0x010104ea
            )
            val targetResId = resIdMap[attrName]
            var resIds = IntArray(0)
            var pos = 8
            while (pos + 8 <= out.size) {
                val type = le16(out, pos)
                val hdrSize = le16(out, pos + 2)
                val chunkSize = le32(out, pos + 4)
                if (chunkSize < 8 || pos + chunkSize > out.size) break
                if (type == 0x0180) {
                    resIds = IntArray((chunkSize - hdrSize) / 4) { le32(out, pos + hdrSize + it * 4) }
                } else if (type == 0x0102) {
                    val attrStart = le16(out, pos + 24)
                    val attrSize = le16(out, pos + 26).coerceAtLeast(20)
                    val attrCnt = le16(out, pos + 28)
                    for (i in 0 until attrCnt) {
                        val ao = pos + hdrSize + (attrStart - 20).coerceAtLeast(0) + 20 + i * attrSize
                        if (ao + 20 > out.size) break
                        val aNameIdx = le32(out, ao + 4)
                        val matchName = strings.getOrNull(aNameIdx) == attrName
                        val matchRes = targetResId != null && resIds.getOrNull(aNameIdx) == targetResId
                        if (matchName || matchRes) {
                            out[ao + 15] = 0x12.toByte() // TYPE_INT_BOOLEAN
                            putLe32(out, ao + 16, if (value) -1 else 0)
                            return out
                        }
                    }
                }
                pos += chunkSize
            }
            return null
        }
    }

    // ---------- Pure-Kotlin ARSC (resources.arsc) Binary Parser ----------

    private object ArscReader {
        private fun le16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
        private fun le32(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

        private fun readPoolAt(b: ByteArray, spPos: Int): List<String> {
            if (spPos + 28 > b.size || le16(b, spPos) != 0x0001) return emptyList()
            val hdrSize = le16(b, spPos + 2)
            val strCount = le32(b, spPos + 8)
            val flags = le32(b, spPos + 16)
            val strStart = le32(b, spPos + 20)
            val utf8 = (flags and 0x100) != 0
            val out = ArrayList<String>(minOf(strCount, 20000))
            for (i in 0 until minOf(strCount, 20000)) {
                val offPos = spPos + hdrSize + i * 4
                if (offPos + 4 > b.size) break
                val sOff = spPos + strStart + le32(b, offPos)
                if (sOff < 0 || sOff >= b.size) { out.add(""); continue }
                val str = runCatching {
                    if (utf8) {
                        var p = sOff
                        var n = b[p++].toInt() and 0xFF
                        if ((n and 0x80) != 0 && p < b.size) p++
                        var bl = b[p++].toInt() and 0xFF
                        if ((bl and 0x80) != 0 && p < b.size) bl = ((bl and 0x7F) shl 8) or (b[p++].toInt() and 0xFF)
                        val end = (p + bl).coerceAtMost(b.size)
                        String(b, p, (end - p).coerceAtLeast(0), Charsets.UTF_8)
                    } else {
                        var p = sOff
                        var len = le16(b, p); p += 2
                        if ((len and 0x8000) != 0 && p + 2 <= b.size) { len = ((len and 0x7FFF) shl 16) or le16(b, p); p += 2 }
                        val end = (p + len * 2).coerceAtMost(b.size)
                        String(b, p, (end - p).coerceAtLeast(0), Charsets.UTF_16LE)
                    }
                }.getOrDefault("")
                out.add(str)
            }
            return out
        }

        fun parse(b: ByteArray): Pair<String, List<String>> {
            if (b.size < 12 || le16(b, 0) != 0x0002) return "Not a valid binary resources.arsc table." to emptyList()
            val hdrSize = le16(b, 2)
            val pkgCount = le32(b, 8)
            var pos = hdrSize
            var globalStrings = emptyList<String>()
            val pkgs = ArrayList<String>()
            val types = LinkedHashSet<String>()
            var keyCountTotal = 0

            while (pos + 8 <= b.size) {
                val type = le16(b, pos)
                val cSize = le32(b, pos + 4)
                if (cSize < 8 || pos + cSize > b.size) break
                if (type == 0x0001 && globalStrings.isEmpty()) {
                    globalStrings = readPoolAt(b, pos)
                } else if (type == 0x0200 && cSize >= 288) {
                    val nameBytes = b.copyOfRange(pos + 12, pos + 12 + 256)
                    val pkgName = String(nameBytes, Charsets.UTF_16LE).substringBefore('\u0000')
                    val typeStrOff = le32(b, pos + 268)
                    val keyStrOff = le32(b, pos + 276)
                    if (pkgName.isNotEmpty()) pkgs.add(pkgName)
                    if (typeStrOff > 0 && pos + typeStrOff < b.size) types.addAll(readPoolAt(b, pos + typeStrOff))
                    if (keyStrOff > 0 && pos + keyStrOff < b.size) keyCountTotal += readPoolAt(b, pos + keyStrOff).size
                }
                pos += cSize
            }
            val summary = buildString {
                append("Table Size: ").append(U.size(b.size.toLong())).append("  ·  Packages: ").append(pkgCount).append('\n')
                if (pkgs.isNotEmpty()) append("Package(s): ").append(pkgs.joinToString(", ")).append('\n')
                append("Global Strings: ").append(globalStrings.size).append("  ·  Resource Keys: ").append(keyCountTotal).append('\n')
                if (types.isNotEmpty()) append("Types: ").append(types.take(18).joinToString(", "))
            }
            val cleanStrings = globalStrings.filter { it.isNotBlank() }.distinct()
            return summary to cleanStrings
        }

        /** Replaces all exact matches of `target` with `replacement` inside the global string pool of resources.arsc. */
        fun patchGlobalString(b: ByteArray, target: String, replacement: String): ByteArray? {
            if (b.size < 12 || le16(b, 0) != 0x0002) return null
            val hdrSize = le16(b, 2)
            val spPos = hdrSize
            if (spPos + 28 > b.size || le16(b, spPos) != 0x0001) return null

            val spHdr = le16(b, spPos + 2)
            val oldChunkSize = le32(b, spPos + 4)
            val strCount = le32(b, spPos + 8)
            val styleCount = le32(b, spPos + 12)
            val flags = le32(b, spPos + 16)
            val utf8 = (flags and 0x100) != 0
            if (styleCount > 0 || spPos + oldChunkSize > b.size) {
                // Fallback: preserve exact chunk layout via raw UTF-8/UTF-16 string swap if same byte length
                val orig = readPoolAt(b, spPos)
                if (orig.none { it == target }) return null
                return patchPoolBytes(b, spPos, spHdr, oldChunkSize, strCount, styleCount, flags, utf8, orig, target, replacement)
            }
            val orig = readPoolAt(b, spPos)
            if (orig.none { it == target }) return null
            return patchPoolBytes(b, spPos, spHdr, oldChunkSize, strCount, 0, flags, utf8, orig, target, replacement)
        }

        private fun patchPoolBytes(
            b: ByteArray, spPos: Int, spHdr: Int, oldChunkSize: Int,
            strCount: Int, styleCount: Int, flags: Int, utf8: Boolean,
            orig: List<String>, target: String, replacement: String
        ): ByteArray {
            fun putLe16(arr: ByteArray, o: Int, v: Int) { arr[o] = (v and 0xFF).toByte(); arr[o + 1] = ((v ushr 8) and 0xFF).toByte() }
            fun putLe32(arr: ByteArray, o: Int, v: Int) {
                arr[o] = (v and 0xFF).toByte(); arr[o + 1] = ((v ushr 8) and 0xFF).toByte()
                arr[o + 2] = ((v ushr 16) and 0xFF).toByte(); arr[o + 3] = ((v ushr 24) and 0xFF).toByte()
            }
            val updated = orig.map { if (it == target) replacement else it }
            val strBytes = ByteArrayOutputStream()
            val offsets = IntArray(strCount)
            for (i in 0 until strCount) {
                offsets[i] = strBytes.size()
                val text = updated.getOrElse(i) { "" }
                if (utf8) {
                    val u8 = text.toByteArray(Charsets.UTF_8)
                    val charLen = text.length
                    if (charLen >= 0x80) { strBytes.write(((charLen ushr 8) and 0x7F) or 0x80); strBytes.write(charLen and 0xFF) } else strBytes.write(charLen)
                    if (u8.size >= 0x80) { strBytes.write(((u8.size ushr 8) and 0x7F) or 0x80); strBytes.write(u8.size and 0xFF) } else strBytes.write(u8.size)
                    strBytes.write(u8)
                    strBytes.write(0)
                } else {
                    val u16 = text.toByteArray(Charsets.UTF_16LE)
                    val len = text.length
                    if (len >= 0x8000) {
                        val hi = ((len ushr 16) and 0x7FFF) or 0x8000
                        val lo = len and 0xFFFF
                        strBytes.write(hi and 0xFF); strBytes.write((hi ushr 8) and 0xFF)
                        strBytes.write(lo and 0xFF); strBytes.write((lo ushr 8) and 0xFF)
                    } else {
                        strBytes.write(len and 0xFF); strBytes.write((len ushr 8) and 0xFF)
                    }
                    strBytes.write(u16)
                    strBytes.write(0); strBytes.write(0)
                }
            }
            while (strBytes.size() % 4 != 0) strBytes.write(0)
            val newStrStart = spHdr + strCount * 4 + styleCount * 4
            val newChunkSize = newStrStart + strBytes.size()
            val tail = b.copyOfRange(spPos + oldChunkSize, b.size)
            val totalSize = spPos + newChunkSize + tail.size
            val out = ByteArray(totalSize)
            System.arraycopy(b, 0, out, 0, spPos)
            putLe32(out, 4, totalSize)
            putLe16(out, spPos, 0x0001); putLe16(out, spPos + 2, spHdr)
            putLe32(out, spPos + 4, newChunkSize); putLe32(out, spPos + 8, strCount)
            putLe32(out, spPos + 12, 0); putLe32(out, spPos + 16, flags)
            putLe32(out, spPos + 20, newStrStart); putLe32(out, spPos + 24, 0)
            for (i in 0 until strCount) putLe32(out, spPos + spHdr + i * 4, offsets[i])
            val sData = strBytes.toByteArray()
            System.arraycopy(sData, 0, out, spPos + newStrStart, sData.size)
            System.arraycopy(tail, 0, out, spPos + newChunkSize, tail.size)
            return out
        }
    }

    // ---------- Pure-Kotlin DEX Binary Parser ----------

    private class DexReader(private val b: ByteArray) {
        companion object {
            fun isDex(b: ByteArray) = b.size >= 112 && b[0] == 'd'.code.toByte() && b[1] == 'e'.code.toByte() && b[2] == 'x'.code.toByte() && b[3] == '\n'.code.toByte()
            private fun le16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
            private fun le32(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

            fun readHeaderSummary(b: ByteArray): String {
                if (!isDex(b)) return "Invalid DEX header"
                val ver = String(b, 4, 3, Charsets.US_ASCII)
                val strings = le32(b, 56); val types = le32(b, 64)
                val methods = le32(b, 88); val classes = le32(b, 96)
                return "DEX v$ver · $classes classes · $methods methods · $types types · $strings strings"
            }

            fun prettyType(desc: String): String = when {
                desc.isEmpty() -> ""
                desc[0] == 'L' && desc.endsWith(";") -> desc.substring(1, desc.length - 1).replace('/', '.')
                desc[0] == '[' -> prettyType(desc.substring(1)) + "[]"
                desc == "V" -> "void"
                desc == "Z" -> "boolean"
                desc == "B" -> "byte"
                desc == "S" -> "short"
                desc == "C" -> "char"
                desc == "I" -> "int"
                desc == "J" -> "long"
                desc == "F" -> "float"
                desc == "D" -> "double"
                else -> desc
            }

            fun flagsToString(flags: Int): String {
                val parts = ArrayList<String>()
                if ((flags and 0x0001) != 0) parts.add("public")
                if ((flags and 0x0002) != 0) parts.add("private")
                if ((flags and 0x0004) != 0) parts.add("protected")
                if ((flags and 0x0008) != 0) parts.add("static")
                if ((flags and 0x0010) != 0) parts.add("final")
                if ((flags and 0x0200) != 0) parts.add("interface")
                if ((flags and 0x0400) != 0) parts.add("abstract")
                if ((flags and 0x4000) != 0) parts.add("enum")
                return parts.joinToString(" ")
            }
        }

        val stringCount = if (isDex(b)) le32(b, 56) else 0
        private val stringIdsOff = if (isDex(b)) le32(b, 60) else 0
        private val typeIdsSize = if (isDex(b)) le32(b, 64) else 0
        private val typeIdsOff = if (isDex(b)) le32(b, 68) else 0
        private val protoIdsSize = if (isDex(b)) le32(b, 72) else 0
        private val protoIdsOff = if (isDex(b)) le32(b, 76) else 0
        private val fieldIdsSize = if (isDex(b)) le32(b, 80) else 0
        private val fieldIdsOff = if (isDex(b)) le32(b, 84) else 0
        private val methodIdsSize = if (isDex(b)) le32(b, 88) else 0
        private val methodIdsOff = if (isDex(b)) le32(b, 92) else 0
        private val classDefsSize = if (isDex(b)) le32(b, 96) else 0
        private val classDefsOff = if (isDex(b)) le32(b, 100) else 0

        fun readString(idx: Int): String {
            if (idx !in 0 until stringCount) return ""
            var p = le32(b, stringIdsOff + idx * 4)
            if (p < 0 || p >= b.size) return ""
            // skip uleb128 utf16_size
            while (p < b.size && (b[p].toInt() and 0x80) != 0) p++
            p++
            val start = p
            while (p < b.size && b[p].toInt() != 0) p++
            return String(b, start, (p - start).coerceAtLeast(0), Charsets.UTF_8)
        }

        fun readTypeDesc(typeIdx: Int): String {
            if (typeIdx !in 0 until typeIdsSize) return ""
            return readString(le32(b, typeIdsOff + typeIdx * 4))
        }

        fun readClasses(dexName: String): List<DexClass> {
            val out = ArrayList<DexClass>(classDefsSize)
            for (i in 0 until classDefsSize) {
                val o = classDefsOff + i * 32
                if (o + 32 > b.size) break
                val clsIdx = le32(b, o)
                val flags = le32(b, o + 4)
                val supIdx = le32(b, o + 8)
                val name = prettyType(readTypeDesc(clsIdx))
                val supName = if (supIdx >= 0) prettyType(readTypeDesc(supIdx)) else "java.lang.Object"
                out.add(DexClass(name, supName, flags, clsIdx, dexName))
            }
            return out.sortedBy { it.name }
        }

        fun readStringsSample(limit: Int): List<String> {
            val n = minOf(stringCount, limit)
            val out = ArrayList<String>(n)
            for (i in 0 until n) out.add(readString(i))
            return out
        }

        fun searchStrings(q: String, limit: Int): List<String> {
            val out = ArrayList<String>()
            for (i in 0 until stringCount) {
                val s = readString(i)
                if (s.contains(q, ignoreCase = true)) {
                    out.add(s)
                    if (out.size >= limit) break
                }
            }
            return out
        }

        fun methodsForClass(targetTypeIdx: Int): List<String> {
            val out = ArrayList<String>()
            for (i in 0 until methodIdsSize) {
                val o = methodIdsOff + i * 8
                if (o + 8 > b.size) break
                val clsIdx = le16(b, o)
                if (clsIdx != targetTypeIdx) continue
                val protoIdx = le16(b, o + 2)
                val name = readString(le32(b, o + 4))
                var ret = "void"
                var params = ""
                if (protoIdx in 0 until protoIdsSize) {
                    val po = protoIdsOff + protoIdx * 12
                    ret = prettyType(readTypeDesc(le32(b, po + 4)))
                    val pOff = le32(b, po + 8)
                    if (pOff > 0 && pOff + 4 <= b.size) {
                        val cnt = le32(b, pOff)
                        val sb = StringBuilder()
                        for (k in 0 until cnt) {
                            if (pOff + 4 + k * 2 + 2 > b.size) break
                            if (k > 0) sb.append(", ")
                            sb.append(prettyType(readTypeDesc(le16(b, pOff + 4 + k * 2))))
                        }
                        params = sb.toString()
                    }
                }
                out.add("$ret $name($params);")
            }
            return out.sorted()
        }

        fun fieldsForClass(targetTypeIdx: Int): List<String> {
            val out = ArrayList<String>()
            for (i in 0 until fieldIdsSize) {
                val o = fieldIdsOff + i * 8
                if (o + 8 > b.size) break
                val clsIdx = le16(b, o)
                if (clsIdx != targetTypeIdx) continue
                val typeName = prettyType(readTypeDesc(le16(b, o + 2)))
                val name = readString(le32(b, o + 4))
                out.add("$typeName $name;")
            }
            return out.sorted()
        }
    }

    // ---------- APK Packager + Official apksig Signer & Verifier ----------

    private object Signer {
        private class CountingOut(private val base: OutputStream) : OutputStream() {
            var count = 0L
            override fun write(b: Int) { base.write(b); count++ }
            override fun write(b: ByteArray, off: Int, len: Int) { base.write(b, off, len); count += len }
            override fun flush() = base.flush()
            override fun close() = base.close()
        }

        fun verify(apk: File): String = runCatching {
            val r = ApkVerifier.Builder(apk).build().verify()
            val sb = StringBuilder()
            sb.append("Verified: ").append(if (r.isVerified) "YES (Valid)" else "NO (Failed / Unsigned)").append('\n')
            sb.append("Schemes: v1=").append(r.isVerifiedUsingV1Scheme)
                .append("  v2=").append(r.isVerifiedUsingV2Scheme)
                .append("  v3=").append(r.isVerifiedUsingV3Scheme)
                .append("  v4=").append(r.isVerifiedUsingV4Scheme).append('\n')
            r.signerCertificates.forEachIndexed { idx, cert ->
                val sha1 = MessageDigest.getInstance("SHA-1").digest(cert.encoded).joinToString(":") { "%02X".format(it) }
                val sha256 = MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }
                sb.append("\nSigner #").append(idx + 1).append(": ").append(cert.subjectDN.name)
                sb.append("\nIssuer: ").append(cert.issuerDN.name)
                sb.append("\nSHA-1: ").append(sha1)
                sb.append("\nSHA-256: ").append(sha256).append('\n')
            }
            if (r.errors.isNotEmpty()) sb.append("\nErrors: ").append(r.errors.joinToString("; ") { it.toString() })
            sb.toString().trim()
        }.getOrElse { "Signature inspection unavailable: ${it.message}" }

        fun getOrCreateDevKey(): Pair<PrivateKey, List<X509Certificate>> {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (!ks.containsAlias(DEV_ALIAS)) {
                val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
                val spec = KeyGenParameterSpec.Builder(DEV_ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setKeySize(2048)
                    .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1, KeyProperties.DIGEST_SHA512)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                    .setCertificateSubject(X500Principal("CN=APK Studio Test Key, O=Hallan Hot Manager"))
                    .setCertificateSerialNumber(BigInteger.ONE)
                    .setCertificateNotBefore(Date(0))
                    .setCertificateNotAfter(Date(System.currentTimeMillis() + 3650L * 86400_000L))
                    .build()
                kpg.initialize(spec)
                kpg.generateKeyPair()
            }
            val pk = ks.getKey(DEV_ALIAS, null) as PrivateKey
            val cert = ks.getCertificate(DEV_ALIAS) as X509Certificate
            return pk to listOf(cert)
        }

        fun loadCustomKeystore(file: File, storePass: String, aliasHint: String, keyPass: String): Pair<PrivateKey, List<X509Certificate>> {
            val types = listOf("PKCS12", "BKS")
            for (tp in types) {
                val ks = runCatching {
                    KeyStore.getInstance(tp).apply { file.inputStream().use { load(it, storePass.toCharArray()) } }
                }.getOrNull() ?: continue
                val alias = aliasHint.ifEmpty { ks.aliases().asSequence().firstOrNull { ks.isKeyEntry(it) } ?: "" }
                if (alias.isEmpty()) continue
                val kp = (keyPass.ifEmpty { storePass }).toCharArray()
                val pk = ks.getKey(alias, kp) as? PrivateKey ?: continue
                val chain = (ks.getCertificateChain(alias) ?: arrayOf(ks.getCertificate(alias))).filterIsInstance<X509Certificate>()
                if (chain.isNotEmpty()) return pk to chain
            }
            error("Could not open PKCS12/BKS keystore or alias/password was wrong")
        }

        fun packRawDir(rawDir: File, outApk: File, origStored: Set<String>) {
            val allFiles = rawDir.walkTopDown().filter { it.isFile }.map { it.relativeTo(rawDir).path.replace('\\', '/') }
                .filterNot { name ->
                    name.startsWith("META-INF/") && (name.endsWith(".SF") || name.endsWith(".RSA") || name.endsWith(".DSA") ||
                        name.endsWith(".EC") || name == "META-INF/MANIFEST.MF" || name.endsWith(".IDSIG"))
                }
                .sortedWith(compareBy({ it != "resources.arsc" }, { it }))
                .toList()

            val co = CountingOut(FileOutputStream(outApk).buffered(1 shl 16))
            ZipOutputStream(co).use { z ->
                for (rel in allFiles) {
                    val f = File(rawDir, rel)
                    val shouldStore = rel == "resources.arsc" || rel.endsWith(".so") || rel in origStored
                    if (shouldStore) {
                        val bytes = f.readBytes()
                        val crc = CRC32().apply { update(bytes) }.value
                        val nameLen = rel.toByteArray(Charsets.UTF_8).size
                        val hdrBytes = 30 + nameLen
                        val pad = ((4 - ((co.count + hdrBytes) % 4)) % 4).toInt()
                        val entry = ZipEntry(rel).apply {
                            method = ZipEntry.STORED
                            size = bytes.size.toLong()
                            compressedSize = bytes.size.toLong()
                            this.crc = crc
                            if (pad > 0) extra = ByteArray(pad)
                        }
                        z.putNextEntry(entry)
                        z.write(bytes)
                        z.closeEntry()
                    } else {
                        val entry = ZipEntry(rel).apply { time = f.lastModified() }
                        z.putNextEntry(entry)
                        f.inputStream().use { it.copyTo(z) }
                        z.closeEntry()
                    }
                }
            }
        }

        fun signApk(unsignedApk: File, outSignedApk: File, minSdk: Int, pk: PrivateKey, certs: List<X509Certificate>) {
            val sc = ApkSigner.SignerConfig.Builder("CERT", pk, certs).build()
            ApkSigner.Builder(listOf(sc))
                .setInputApk(unsignedApk)
                .setOutputApk(outSignedApk)
                .setMinSdkVersion(minSdk.coerceIn(21, 35))
                .setV1SigningEnabled(true)
                .setV2SigningEnabled(true)
                .setV3SigningEnabled(true)
                .build()
                .sign()
        }
    }
}
