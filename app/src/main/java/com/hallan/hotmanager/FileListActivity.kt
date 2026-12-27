package com.hallan.hotmanager

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.content.FileProvider
import java.io.File
import java.text.DateFormat
import java.util.Date

/** Files ticked while choosing what to hide in BABY BOX (kept across the folder levels the picker opens). */
object PickState { val sel = linkedSetOf<String>() }

class FileListActivity : BaseActivity() {
    private val items = mutableListOf<FileItem>()
    // Picker mode: opened from BABY BOX to choose what to hide. The selection is shared by every folder level.
    private val pick: Boolean by lazy { intent.getBooleanExtra("pick", false) }
    private val contentPick: Boolean by lazy { intent.getBooleanExtra("content_pick", false) }
    private val selected: LinkedHashSet<String> by lazy { if (pick) PickState.sel else linkedSetOf() }
    private lateinit var adapter: FileAdapter
    private lateinit var holder: FrameLayout
    private lateinit var selBar: LinearLayout
    private lateinit var topBar: View
    private lateinit var selTop: LinearLayout
    private lateinit var selTitle: TextView
    private var path = ""
    private var cat = 0
    private var grid = false
    private var sort = 0
    private var folder: String? = null
    private var byFolder = true
    private val internal: String get() = Environment.getExternalStorageDirectory().path
    private val showHidden: Boolean get() = U.prefs(this).getBoolean("hidden", false)

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        path = intent.getStringExtra("path") ?: internal
        cat = intent.getIntExtra("cat", 0)
        folder = intent.getStringExtra("folder")
        byFolder = U.prefs(this).getBoolean("cat_folders", true)
        grid = U.prefs(this).let { if (it.contains("grid")) it.getBoolean("grid", false) else (cat == 1 || cat == 3) }
        sort = U.prefs(this).getInt("sort", 0)
        val acts = mutableListOf<Pair<String, () -> Unit>>("\u229e" to { toggleView() }, "\u21c5" to { cycleSort() })
        if (cat == 0 && !pick && !contentPick) {
            acts.add("layers" to { startActivity(Intent(this, DualPaneActivity::class.java).putExtra("left", path)) })
            acts.add("\ud83d\udccb" to { paste() }); acts.add("\uff0b" to { newItem() })
            acts.add("\u2606" to { toggleFavorite() })
        }
        if (cat > 0 && folder == null) acts.add("\ud83d\uddc2" to { toggleFolders() })
        if (cat == 2 && folder == null) acts.add("\u25b6" to { startActivity(Intent(this, MusicActivity::class.java)) })
        val root = newRoot(intent.getStringExtra("title") ?: File(path).name.ifEmpty { "Storage" }, acts)
        topBar = root.getChildAt(0)
        // While files are selected the header turns into "N/total" with select-all and invert (like most file managers).
        selTop = U.bar(this, "", listOf("check" to { selectAll() }, "shuffle" to { invertSel() }, "close" to { clearSel() })).apply { visibility = View.GONE }
        selTitle = selTop.getChildAt(0) as TextView
        root.addView(selTop, 0)
        holder = FrameLayout(this)
        root.addView(holder, LinearLayout.LayoutParams(-1, 0, 1f))
        if (!pick) { addMini(root); addBanner(root) }
        selBar = LinearLayout(this).apply { setBackgroundColor(Th.cur.accent); visibility = View.GONE }
        root.addView(selBar)
        adapter = FileAdapter(this, items, selected)
        buildList()
        setContentView(root)
    }

    override fun onResume() { super.onResume(); load() }

    private var loaded = false
    private var lastSig: Pair<Int, String?>? = null
    private var skelAnim: android.animation.ObjectAnimator? = null

    // Placeholder rows that pulse while the first scan runs.
    private val skeleton: View by lazy {
        val t = Th.cur
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(t.bg); setPadding(U.dp(context, 14), U.dp(context, 10), U.dp(context, 14), 0)
            repeat(9) { n ->
                addView(LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL; setPadding(0, U.fDp(context, 8, 4), 0, U.fDp(context, 8, 4))
                    val skSz = U.fDp(context, 52, 30)
                    addView(View(context).apply { background = U.round(context, t.surface, U.fRaw(12, 7)) }, LinearLayout.LayoutParams(skSz, skSz).apply { rightMargin = U.fDp(context, 14, 9) })
                    val c = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                    c.addView(View(context).apply { background = U.round(context, t.surface, 6) }, LinearLayout.LayoutParams(U.dp(context, 140 + (n * 37) % 90), U.dp(context, 14)))
                    c.addView(View(context).apply { background = U.round(context, t.surface, 6) }, LinearLayout.LayoutParams(U.dp(context, 90), U.dp(context, 10)).apply { topMargin = U.dp(context, 8) })
                    addView(c)
                })
            }
        }
    }

    private val emptyView: View by lazy {
        val t = Th.cur
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(t.bg); visibility = View.GONE
            addView(Icons.view(context, "folder", 72, t.sub), LinearLayout.LayoutParams(U.dp(context, 72), U.dp(context, 72)))
            addView(U.text(context, "Nothing here yet", 18f).apply { gravity = Gravity.CENTER; setPadding(0, U.dp(context, 14), 0, U.dp(context, 4)) })
            addView(U.text(context, "There are no files to show in this place.", 13f, t.sub).apply { gravity = Gravity.CENTER })
        }
    }

    private fun buildList() {
        holder.removeAllViews()
        adapter.grid = grid
        val v: AbsListView = if (grid) GridView(this).apply {
            numColumns = GridView.AUTO_FIT; columnWidth = U.fDp(context, 100, 62); stretchMode = GridView.STRETCH_COLUMN_WIDTH
        } else ListView(this).apply { divider = null }
        v.adapter = adapter
        v.isFastScrollEnabled = true
        v.overScrollMode = View.OVER_SCROLL_NEVER
        adapter.resetReveal()
        v.setOnItemClickListener { _, _, i, _ -> click(items[i]) }
        v.setOnItemLongClickListener { _, _, i, _ -> toggleSel(items[i]); true }
        holder.addView(v, FrameLayout.LayoutParams(-1, -1))
        holder.addView(emptyView, FrameLayout.LayoutParams(-1, -1))
        if (!loaded) {
            holder.addView(skeleton, FrameLayout.LayoutParams(-1, -1))
            if (skelAnim == null) skelAnim = Anim.pulse(skeleton)
        }
    }

    private fun toggleView() { grid = !grid; U.prefs(this).edit().putBoolean("grid", grid).apply(); buildList() }

    private fun cycleSort() {
        sort = (sort + 1) % 3; U.prefs(this).edit().putInt("sort", sort).apply()
        toast(arrayOf("Sort: name", "Sort: newest", "Sort: largest")[sort]); load()
    }

    private fun toggleFolders() {
        byFolder = !byFolder; U.prefs(this).edit().putBoolean("cat_folders", byFolder).apply()
        toast(if (byFolder) "Grouped by folder" else "All files"); load()
    }

    private fun toggleFavorite() {
        if (Favorites.has(this, path)) { Favorites.remove(this, path); toast("Removed from favorites") }
        else { Favorites.add(this, path); toast("Added to favorites \u2b50") }
    }

    private fun load() = Thread {
        val list: List<FileItem> = if (cat > 0) {
            val files = Scan.get(internal, cat)
            val fl = folder
            when {
                fl != null -> files.filter { it.parent == fl && it.exists() }.map { FileItem(it.name, it.path, false, it.length(), it.lastModified()) }
                // One stat per folder instead of two per file keeps big libraries instant.
                byFolder -> files.groupBy { it.parent ?: "" }.map { (dir, fs) ->
                    FileItem(File(dir).name.ifEmpty { "/" }, dir, true, fs.size.toLong(), File(dir).lastModified(), fs.size)
                }
                else -> files.filter { it.exists() }.map { FileItem(it.name, it.path, false, it.length(), it.lastModified()) }
            }
        } else {
            val hid = showHidden
            NativeBridge.listDir(path).mapNotNull {
                val p = it.split('\t'); if (p.size < 4) null else FileItem(p[0], "$path/${p[0]}", p[1] == "1", p[2].toLong(), p[3].toLong())
            }.filter { hid || !it.name.startsWith(".") }
        }
        val mode = if (cat > 0 && sort == 0) 1 else sort
        val sorted = when (mode) {
            1 -> list.sortedWith(compareBy({ !it.dir && cat == 0 }, { -it.mtime }))
            2 -> list.sortedWith(compareBy({ !it.dir && cat == 0 }, { -it.size }))
            else -> list.sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
        }
        runOnUiThread {
            items.clear(); items.addAll(sorted); if (!pick) selected.retainAll(sorted.map { it.path }.toSet())
            val sig = sorted.size to sorted.firstOrNull()?.path
            if (sig != lastSig) { lastSig = sig; adapter.resetReveal() }
            adapter.notifyDataSetChanged(); updateSelBar()
            if (!loaded) {
                loaded = true; skelAnim?.cancel(); skelAnim = null
                skeleton.animate().alpha(0f).setDuration(240).withEndAction { skeleton.visibility = View.GONE }.start()
            }
            if (sorted.isEmpty()) {
                if (emptyView.visibility != View.VISIBLE) { emptyView.visibility = View.VISIBLE; Anim.pop((emptyView as LinearLayout).getChildAt(0)) }
            } else emptyView.visibility = View.GONE
        }
    }.start()

    private fun click(f: FileItem) {
        if (contentPick) {
            if (f.dir) {
                startActivityForResult(
                    Intent(this, FileListActivity::class.java)
                        .putExtra("content_pick", true)
                        .putExtra("path", f.path)
                        .putExtra("title", f.name),
                    63
                )
            } else {
                runCatching {
                    val file = File(f.path)
                    val uri = FileProvider.getUriForFile(this, "$packageName.provider", file)
                    val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(U.ext(file.name)) ?: "*/*"
                    setResult(RESULT_OK, Intent().setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    finish()
                }.onFailure { toast("Cannot return selected file") }
            }
            return
        }
        if (pick) {
            // Folders open (the choice stays), files are ticked.
            if (f.dir) startActivityForResult(Intent(this, FileListActivity::class.java).putExtra("pick", true).putExtra("cat", cat)
                .putExtra("title", f.name).apply { if (cat > 0) putExtra("folder", f.path) else putExtra("path", f.path) }, 62)
            else toggleSel(f)
            return
        }
        if (selected.isNotEmpty()) return toggleSel(f)
        when {
            f.dir && cat > 0 -> startActivity(Intent(this, FileListActivity::class.java).putExtra("cat", cat).putExtra("folder", f.path).putExtra("title", f.name))
            f.dir -> startActivity(Intent(this, FileListActivity::class.java).putExtra("path", f.path).putExtra("title", f.name))
            else -> Opener.open(this, f.path, items.filter { !it.dir }.map { it.path }) { load() }
        }
    }

    // ---------- selection ----------
    private fun toggleSel(f: FileItem) {
        if (!pick && cat > 0 && folder == null && byFolder) return
        if (!selected.add(f.path)) selected.remove(f.path)
        adapter.notifyDataSetChanged(); updateSelBar()
    }
    private fun clearSel() { selected.clear(); adapter.notifyDataSetChanged(); updateSelBar() }

    private fun selectAll() { selected.addAll(items.filter { selectable() }.map { it.path }); adapter.notifyDataSetChanged(); updateSelBar() }
    private fun invertSel() {
        val all = items.map { it.path }
        val now = all.filter { it !in selected }
        selected.clear(); selected.addAll(now); adapter.notifyDataSetChanged(); updateSelBar()
    }
    private fun selectable() = pick || cat == 0 || folder != null || !byFolder

    private fun updateSelBar() {
        selBar.removeAllViews()
        if (pick) { pickBar(); return }
        val inSel = selected.isNotEmpty()
        topBar.visibility = if (inSel) View.GONE else View.VISIBLE
        selTop.visibility = if (inSel) View.VISIBLE else View.GONE
        if (!inSel) { selBar.visibility = View.GONE; return }
        selTitle.text = "${selected.size}/${items.size}"
        val t = Th.cur
        selBar.visibility = View.VISIBLE; selBar.setBackgroundColor(t.surface); selBar.elevation = U.dp(this, 10).toFloat()
        fun cell(icon: String, label: String, tint: Int = t.text, fn: () -> Unit) = selBar.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(0, U.dp(context, 9), 0, U.dp(context, 8))
            background = U.ripple(context, null, 0x22000000)
            addView(Icons.IconView(context, icon, tint), LinearLayout.LayoutParams(U.dp(context, 22), U.dp(context, 22)))
            addView(U.text(context, label, 11f, tint).apply { gravity = Gravity.CENTER; setPadding(0, U.dp(context, 3), 0, 0) })
            setOnClickListener { fn() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        cell("copy", "Copy") { Clip.items = selected.toList(); Clip.move = false; toast("Copied. Open a folder and tap \ud83d\udccb"); clearSel() }
        cell("move", "Move") { Clip.items = selected.toList(); Clip.move = true; toast("Ready to move. Open a folder and tap \ud83d\udccb"); clearSel() }
        cell("trash", "Delete", 0xFFE53935.toInt()) { delete() }
        if (selected.size == 1) cell("edit", "Rename") { rename(items.first { it.path == selected.first() }) } else cell("share", "Share") { share() }
        cell("more", "More") { more() }
    }

    override fun onBackPressed() { if (!pick && selected.isNotEmpty()) clearSel() else super.onBackPressed() }

    // ---------- picker (adding to BABY BOX) ----------
    private fun pickBar() {
        selBar.visibility = View.VISIBLE
        selBar.removeAllViews()
        val white = android.graphics.Color.WHITE
        fun b(label: String, weight: Float, bold: Boolean = false, fn: () -> Unit) = selBar.addView(U.text(this, label, 14f, white).apply {
            gravity = Gravity.CENTER; setPadding(U.dp(context, 8), U.dp(context, 15), U.dp(context, 8), U.dp(context, 15)); setOnClickListener { fn() }
            if (bold) typeface = Fonts.face(android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, -2, weight))
        if (selected.isEmpty()) {
            b("Tap files to select them. Long-press a folder to take everything in it.", 1f) {}
            return
        }
        b("${selected.size} selected", 1f) {}
        b("All", 0.6f) { selected.addAll(items.filter { !it.dir || cat > 0 }.map { it.path }); adapter.notifyDataSetChanged(); updateSelBar() }
        b("Add to BABY BOX", 1.4f, true) { finishPick() }
        b("\u2715", 0.4f) { clearSel() }
    }

    private fun finishPick() {
        Thread {
            val out = LinkedHashSet<String>()
            for (p in selected.toList()) {
                // A folder picked in a Photos/Videos/Music list means that folder's photos/videos/songs only.
                if (cat > 0 && File(p).isDirectory) Scan.get(internal, cat).filter { it.parent == p && it.exists() }.forEach { out.add(it.path) }
                else out.add(p)
            }
            runOnUiThread { setResult(RESULT_OK, Intent().putExtra("paths", out.toTypedArray())); finish() }
        }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if ((req == 62 || req == 63) && res == RESULT_OK) { setResult(RESULT_OK, data); finish() }
    }

    private fun more() {
        val one = selected.size == 1
        val f = if (one) File(selected.first()) else null
        val rows = mutableListOf<Sheet.Row>()
        rows.add(Sheet.Row("share", "Share") { share() })
        if (f != null && f.isFile && U.ext(f.name) in U.IMAGE) {
            rows.add(Sheet.Row("wand", "Edit in MWeditor Photo Studio", 0xFF7C4DFF.toInt()) {
                startActivity(Intent(this, PhotoEditorActivity::class.java).putExtra("path", f.path)); clearSel()
            })
        }
        if (f != null && f.isFile && U.ext(f.name) in U.VIDEO) {
            rows.add(Sheet.Row("wand", "Edit in MWeditor Video Studio", 0xFF7C4DFF.toInt()) {
                startActivity(Intent(this, VideoEditorActivity::class.java).putExtra("path", f.path)); clearSel()
            })
        }
        if (f != null && f.isFile && U.ext(f.name).equals("apk", true)) {
            rows.add(Sheet.Row("wand", "Inspect & Mod in APK Studio", 0xFFEF5350.toInt()) {
                startActivity(Intent(this, ApkStudioActivity::class.java).putExtra("apk_path", f.path)); clearSel()
            })
        }
        if (f != null && f.isDirectory && File(f, ".hallan_apk_meta.json").exists()) {
            rows.add(Sheet.Row("wand", "Repack & Sign APK Workspace", 0xFFEF5350.toInt()) {
                startActivity(Intent(this, ApkStudioActivity::class.java).putExtra("workspace_dir", f.path)); clearSel()
            })
        }
        if (f != null && f.isFile) {
            rows.add(Sheet.Row("doc", "Open in Code / Text Viewer", 0xFF00ACC1.toInt()) {
                startActivity(Intent(this, TextEditorActivity::class.java).putExtra("path", f.path)); clearSel()
            })
            rows.add(Sheet.Row("info", "Inspect in Hex Viewer", 0xFF7C4DFF.toInt()) {
                Opener.openHex(this, f); clearSel()
            })
            val fe = U.ext(f.name)
            if (fe in setOf("db", "sqlite", "sqlite3")) {
                rows.add(Sheet.Row("box", "Open SQLite Database", 0xFF00897B.toInt()) {
                    startActivity(Intent(this, SqliteViewerActivity::class.java).putExtra("path", f.path)); clearSel()
                })
            }
        }
        if (f != null) rows.add(Sheet.Row("edit", "Rename") { rename(items.first { it.path == selected.first() }) })
        else if (selected.size > 1) rows.add(Sheet.Row("edit", "Batch Rename (${selected.size})") { batchRename() })
        if (f != null && f.isFile) rows.add(Sheet.Row("info", "Checksum (MD5 / SHA-256)") { checksum(f) })
        if (f != null) rows.add(Sheet.Row("info", "Properties") { properties(f) })
        rows.add(Sheet.Row("archive", "Compress (ZIP / 7Z / TAR)") { compress() })
        if (f != null && ArchiveExtractor.supported(f.name)) rows.add(Sheet.Row("download", "Extract Here") { Opener.extractDialog(this, f) { load() }; clearSel() })
        if (f != null && f.isDirectory) {
            val fav = Favorites.has(this, f.path)
            rows.add(Sheet.Row("star", if (fav) "Unpin Folder" else "Pin to Home") {
                if (fav) { Favorites.remove(this, f.path); toast("Removed from pinned folders") } else { Favorites.add(this, f.path); toast("Pinned to Home") }; clearSel()
            })
        }
        rows.add(Sheet.Row("wifi", "Send via MWC Share") { startActivity(Intent(this, ShareActivity::class.java).putExtra("paths", selected.toTypedArray())); clearSel() })
        rows.add(Sheet.Row("baby", "Move to Baby Box Vault", 0xFFFF8FC0.toInt()) { toVault() })
        rows.add(Sheet.Row("check", "Select All") { selectAll() })
        rows.add(Sheet.Row("shuffle", "Invert Selection") { invertSel() })
        Sheet.show(this, "${selected.size} Selected", rows)
    }

    // ---------- operations ----------
    private fun paste() {
        if (Clip.items.isEmpty()) return toast("Nothing to paste")
        val move = Clip.move
        FileOps.transfer(this, Clip.items.map { File(it) }, File(path), move) { if (move) Clip.items = emptyList(); load(); Ads.maybeInterstitial(this) }
    }

    private fun delete() {
        val list = selected.toList()
        val permanent = list.any { !it.startsWith(internal) }
        fun run(toBin: Boolean) {
            clearSel()
            Thread {
                list.forEach { p -> val f = File(p); if (toBin && p.startsWith(internal)) RecycleBin.trash(f) else f.deleteRecursively() }
                runOnUiThread { load(); toast(if (toBin) "Moved to Recycle Bin" else "Deleted permanently") }
            }.start()
        }
        val b = AlertDialog.Builder(this).setTitle("Delete ${list.size} item(s)?")
        if (permanent) b.setMessage("Some of these are on a USB drive or SD card, which have no Recycle Bin. They can only be deleted permanently.")
        else b.setMessage("Move to the Recycle Bin (you can restore them later) or delete permanently (cannot be undone)?")
            .setPositiveButton("Recycle Bin") { _, _ -> run(true) }
        b.setNegativeButton("Delete permanently") { _, _ -> run(false) }.setNeutralButton("Cancel", null).show()
    }

    private fun share() {
        val fs = selected.map { File(it) }.filter { it.isFile }
        if (fs.isEmpty()) return toast("Select files (not folders) to share")
        runCatching {
            val uris = ArrayList(fs.map { FileProvider.getUriForFile(this, "$packageName.provider", it) })
            val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
            else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            i.type = if (fs.size == 1) (android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(U.ext(fs[0].name)) ?: "*/*") else "*/*"
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(i, "Share"))
        }.onFailure { toast("Can't share these files") }
    }

    private fun compress() {
        val files = selected.map { File(it) }
        val outDir = files[0].parentFile ?: return
        val formats = arrayOf("ZIP (.zip)", "ZIP Split 50 MB (.zip)", "ZIP Split 100 MB (.zip)", "7-Zip (.7z)", "TAR.GZ (.tar.gz)", "TAR (.tar)")
        val exts = arrayOf(".zip", ".zip", ".zip", ".7z", ".tar.gz", ".tar")
        val stem = if (files.size == 1) files[0].nameWithoutExtension.ifEmpty { files[0].name } else "Archive"
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(context, 20), U.dp(context, 10), U.dp(context, 20), 0)
        }
        val sp = Spinner(this).apply {
            adapter = ArrayAdapter(this@FileListActivity, android.R.layout.simple_spinner_dropdown_item, formats)
        }
        val et = EditText(this).apply { hint = "Archive name"; setText("$stem.zip") }
        val pwd = EditText(this).apply {
            hint = "Optional password (ZIP AES-256 only)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val cur = et.text.toString().substringBeforeLast(".tar.gz").substringBeforeLast(".")
                et.setText((cur.ifEmpty { stem }) + exts[pos])
                pwd.visibility = if (pos <= 2) View.VISIBLE else View.GONE
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        box.addView(sp)
        box.addView(et, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@FileListActivity, 10) })
        box.addView(pwd, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@FileListActivity, 10) })
        AlertDialog.Builder(this).setTitle("Create Archive").setView(box).setPositiveButton("Create") { _, _ ->
            val pos = sp.selectedItemPosition
            val ext = exts[pos]
            var n = et.text.toString().trim().ifEmpty { "$stem$ext" }
            if (!n.lowercase().endsWith(ext)) n += ext
            if (n.contains('/')) return@setPositiveButton toast("Invalid name")
            val pass = if (pos <= 2) pwd.text.toString().takeIf { it.isNotEmpty() } else null
            val splitBytes = when (pos) { 1 -> 50L * 1024 * 1024; 2 -> 100L * 1024 * 1024; else -> 0L }
            val out = FileOps.unique(outDir, n)
            clearSel()
            Thread {
                val total = files.sumOf { FileOps.sizeOf(it) }
                runOnUiThread {
                    val t = Transfer(this, if (pass != null) "Encrypting archive\u2026" else "Compressing\u2026", total); t.show()
                    Thread {
                        val ok = runCatching {
                            when (pos) {
                                0, 1, 2 -> Archiver.zip(files, out, t, pass, splitBytes)
                                3 -> Archiver.sevenZ(files, out, t)
                                4 -> Archiver.tarGz(files, out, t)
                                else -> Archiver.tar(files, out, t)
                            }
                        }.getOrDefault(false)
                        if (!ok) out.delete()
                        val msg = t.finish()
                        runOnUiThread { toast(if (ok) "Created ${out.name} \u00b7 $msg" else "Compress cancelled"); load() }
                    }.start()
                }
            }.start()
        }.setNegativeButton("Cancel", null).show()
    }

    private fun toVault() {
        if (!Vault.isSetUp(this)) {
            AlertDialog.Builder(this).setTitle("Set up BABY BOX first").setMessage("Choose a PIN or pattern, then hide your files in it.")
                .setPositiveButton("Set up") { _, _ -> startActivity(Intent(this, VaultActivity::class.java)) }.setNegativeButton("Cancel", null).show()
            return
        }
        val files = selected.map { File(it) }
        AlertDialog.Builder(this).setTitle("Hide in BABY BOX")
            .setMessage("${files.size} item(s) will be hidden from the gallery and other apps. They are stored inside this app, so restore them before uninstalling.")
            .setPositiveButton("Move") { _, _ ->
                clearSel()
                Thread {
                    val total = files.sumOf { FileOps.sizeOf(it) }
                    runOnUiThread {
                        val t = Transfer(this, "Moving to BABY BOX\u2026", total); t.show()
                        Thread {
                            val n = Vault.addAll(this, files, t)
                            val msg = t.finish()
                            runOnUiThread { toast("$n file(s) hidden in BABY BOX \u00b7 $msg"); load() }
                        }.start()
                    }
                }.start()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun properties(f: File) {
        val fmt = DateFormat.getDateTimeInstance()
        fun text(size: String) = "Path: ${f.parent}\nType: ${if (f.isDirectory) "Folder" else (U.ext(f.name).ifEmpty { "File" }.uppercase())}\n" +
            "Size: $size\nModified: ${fmt.format(Date(f.lastModified()))}\n" +
            "Readable: ${f.canRead()}   Writable: ${f.canWrite()}   Hidden: ${f.name.startsWith(".")}"
        val dlg = AlertDialog.Builder(this).setTitle(f.name).setMessage(text("calculating\u2026")).setPositiveButton("OK", null).show()
        Thread {
            val s: String
            if (f.isDirectory) {
                var n = 0; var b = 0L
                f.walkTopDown().filter { it.isFile }.forEach { n++; b += it.length() }
                s = "${U.size(b)} ($n files)"
            } else s = "${U.size(f.length())} (${f.length()} bytes)"
            runOnUiThread { dlg.setMessage(text(s)) }
        }.start()
    }

    private fun rename(f: FileItem) {
        val et = EditText(this).apply { setText(f.name) }
        AlertDialog.Builder(this).setTitle("Rename").setView(et).setPositiveButton("OK") { _, _ ->
            val n = et.text.toString().trim()
            if (n.isNotEmpty() && !n.contains('/')) {
                if (!File(f.path).renameTo(File(File(f.path).parentFile, n))) toast("Rename failed")
                clearSel(); load()
            }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun batchRename() {
        val list = selected.map { File(it) }.filter { it.exists() }.sortedBy { it.name.lowercase() }
        if (list.isEmpty()) return
        val et = EditText(this).apply { hint = "Prefix (e.g. Vacation_)" }
        AlertDialog.Builder(this)
            .setTitle("Batch Rename (${list.size} items)")
            .setMessage("Files will be named Prefix001.ext, Prefix002.ext\u2026 (folders keep no extension)")
            .setView(et)
            .setPositiveButton("Rename") { _, _ ->
                val prefix = et.text.toString().trim()
                if (prefix.isEmpty() || prefix.contains('/')) return@setPositiveButton toast("Enter a valid prefix")
                var ok = 0
                list.forEachIndexed { idx, f ->
                    val ext = if (f.isDirectory || f.extension.isEmpty()) "" else ".${f.extension}"
                    val dest = FileOps.unique(f.parentFile ?: File(path), String.format("%s%03d%s", prefix, idx + 1, ext))
                    if (f.renameTo(dest)) ok++
                }
                clearSel(); load()
                toast("Renamed $ok of ${list.size} items")
            }.setNegativeButton("Cancel", null).show()
    }

    private fun checksum(f: File) {
        val dlg = AlertDialog.Builder(this).setTitle("File Checksum").setMessage("${f.name}\n\nCalculating MD5 & SHA-256\u2026")
            .setPositiveButton("OK", null).show()
        Thread {
            fun hash(alg: String): String {
                val md = java.security.MessageDigest.getInstance(alg)
                val buf = ByteArray(64 * 1024)
                f.inputStream().use { inp ->
                    while (true) {
                        val n = inp.read(buf); if (n <= 0) break
                        md.update(buf, 0, n)
                    }
                }
                return md.digest().joinToString("") { "%02x".format(it) }
            }
            val msg = try {
                val md5 = hash("MD5")
                val sha = hash("SHA-256")
                "${f.name}\nSize: ${U.size(f.length())}\n\nMD5:\n$md5\n\nSHA-256:\n$sha"
            } catch (e: Exception) { "Could not read file checksum: ${e.message}" }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) dlg.setMessage(msg)
            }
        }.start()
    }

    private fun newItem() = AlertDialog.Builder(this).setTitle("Create New")
        .setItems(arrayOf("Folder", "Blank File")) { _, w -> promptName(w == 0) }.show()

    private fun promptName(isDir: Boolean) {
        val et = EditText(this).apply { hint = if (isDir) "Folder name" else "filename.txt" }
        AlertDialog.Builder(this).setTitle(if (isDir) "New folder" else "New file").setView(et).setPositiveButton("Create") { _, _ ->
            val n = et.text.toString().trim()
            if (n.isEmpty() || n.contains('/')) return@setPositiveButton
            val f = File(path, n)
            if (f.exists()) return@setPositiveButton toast("Already exists")
            val ok = if (isDir) f.mkdirs() else runCatching { f.createNewFile() }.getOrDefault(false)
            if (!ok) toast("Couldn't create it")
            else { load(); if (!isDir && U.ext(n) in U.TEXT) startActivity(Intent(this, TextEditorActivity::class.java).putExtra("path", f.path)) }
        }.setNegativeButton("Cancel", null).show()
    }
}
