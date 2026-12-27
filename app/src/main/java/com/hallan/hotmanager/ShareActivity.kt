package com.hallan.hotmanager

import android.Manifest
import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File
import java.io.FileInputStream
import kotlin.math.cos
import kotlin.math.sin

/**
 * MWC SHARE: Xender-style zero-cable Wi-Fi file sharing studio.
 * Supports Nearby Radar auto-discovery, QR pairing, hotspot provisioning,
 * PC/Web Connect portal, Phone Clone media batches, resumable transfers, and direct APK install.
 */
class ShareActivity : BaseActivity() {
    private enum class Mode { HOME, WAIT, RADAR, CONNECTING, CONNECTED }

    private class Cell(
        val key: String,
        val label: String,
        val sub: String,
        val bytes: Long,
        val file: File?,
        val icon: Drawable?,
        val apk: String?,
        val badge: String = "",
        val browse: Boolean = false
    )

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var body: FrameLayout
    private var mode = Mode.HOME
    private var status = ""
    private var tab = 0
    private val tabs = listOf("Transfers", "Apps", "Photos", "Videos", "Music", "Files")
    private val cache = HashMap<Int, List<Cell>>()
    private val sel = LinkedHashMap<String, Cell>()
    private var currentCells: List<Cell> = emptyList()
    private var searchQuery = ""
    private var qrFor: String? = null
    private var qrBmp: Bitmap? = null
    private var list: GridView? = null
    private var adapter: BaseAdapter? = null
    private var sendWrap: LinearLayout? = null
    private var sendBar: TextView? = null
    private var tabRow: LinearLayout? = null
    private var filterBar: LinearLayout? = null
    private var selectAllBtn: TextView? = null
    private var liveSpeedTv: TextView? = null
    private var packetFlow: PacketFlowView? = null
    private var flowMetaTv: TextView? = null
    private var flowStrip: LinearLayout? = null
    private var radarPeersBox: LinearLayout? = null
    private var radarView: RadarView? = null
    private var started = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Mwc.init(this)
        val root = newRoot("MWC SHARE", listOf("wand" to { cloneWizard() }, "info" to { help() }))
        body = FrameLayout(this)
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        intent.getStringArrayExtra("paths")?.let { preselect(it.toList(), intent.getStringArrayExtra("names")?.toList()) }
        mode = when {
            Mwc.peer != null -> Mode.CONNECTED
            ShareHub.running && Mwc.qr != null -> Mode.WAIT
            else -> Mode.HOME
        }
        if (intent.hasExtra("paths") && mode == Mode.HOME) startSend() else render()
    }

    override fun onResume() {
        super.onResume()
        Mwc.onChange = { onSession() }
        Mwc.onRadarChange = { refreshRadarList() }
        if (mode == Mode.RADAR) Mwc.startRadar()
        onSession()
    }

    override fun onPause() {
        Mwc.onChange = null
        Mwc.onRadarChange = null
        super.onPause()
    }

    override fun onDestroy() {
        if (mode == Mode.RADAR) Mwc.stopRadar()
        super.onDestroy()
    }

    private fun onSession() {
        if (Mwc.peer != null && mode != Mode.CONNECTED) {
            Mwc.stopBeacon()
            Mwc.stopRadar()
            mode = Mode.CONNECTED
            render()
            return
        }
        if (Mwc.peer == null && mode == Mode.CONNECTED && !Mwc.webOnlyMode && started) {
            mode = Mode.HOME
            render()
            return
        }
        if (mode == Mode.CONNECTED) {
            updateTransferBanner()
            updateTabLabels()
            if (tab == 0) adapter?.notifyDataSetChanged()
        }
    }

    // ---------- Custom Xender-style Animated Views ----------

    private class RadarView(ctx: Context, private val accent: Int, private val letter: String) : View(ctx) {
        private var angle = 0f
        var peerCount = 0
            set(v) { field = v; invalidate() }

        private val ringP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f }
        private val sweepP = Paint(Paint.ANTI_ALIAS_FLAG)
        private val centerP = Paint(Paint.ANTI_ALIAS_FLAG)
        private val dotP = Paint(Paint.ANTI_ALIAS_FLAG)
        private val textP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textAlign = Paint.Align.CENTER; isFakeBoldText = true
        }

        private val anim = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 2400
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { angle = it.animatedValue as Float; invalidate() }
        }

        override fun onAttachedToWindow() { super.onAttachedToWindow(); if (!anim.isRunning) anim.start() }
        override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val cx = w / 2f; val cy = h / 2f
            val r = minOf(cx, cy) * 0.90f
            if (r <= 10f) return

            // Concentric radar sonar rings
            for (i in 1..4) {
                ringP.color = (accent and 0x00FFFFFF) or (if (i == 4) 0x55000000 else 0x33000000)
                c.drawCircle(cx, cy, r * (i / 4f), ringP)
            }

            // Rotating radar sweep cone
            c.save()
            c.rotate(angle, cx, cy)
            sweepP.shader = SweepGradient(
                cx, cy,
                intArrayOf(0x0010B981, 0x0010B981, (accent and 0x00FFFFFF) or 0x66000000),
                floatArrayOf(0f, 0.72f, 1f)
            )
            c.drawCircle(cx, cy, r, sweepP)
            c.restore()

            // Discovered peer orbit blips
            for (i in 0 until minOf(peerCount, 6)) {
                val a = Math.toRadians((i * 58 + 35).toDouble())
                val pr = r * (0.52f + (i % 2) * 0.22f)
                val px = cx + (cos(a) * pr).toFloat()
                val py = cy + (sin(a) * pr).toFloat()
                dotP.color = 0x4410B981
                c.drawCircle(px, py, r * 0.13f, dotP)
                dotP.color = 0xFF10B981.toInt()
                c.drawCircle(px, py, r * 0.075f, dotP)
            }

            // Center device badge
            centerP.color = (accent and 0x00FFFFFF) or 0x33000000
            c.drawCircle(cx, cy, r * 0.25f, centerP)
            centerP.color = accent
            c.drawCircle(cx, cy, r * 0.19f, centerP)
            textP.textSize = r * 0.17f
            c.drawText(letter, cx, cy + textP.textSize * 0.34f, textP)
        }
    }

    private class PacketFlowView(ctx: Context, private val leftColor: Int, private val rightColor: Int) : View(ctx) {
        private var phase = 0f
        var active = false
            set(v) {
                field = v
                if (v) { if (!anim.isRunning) anim.start() }
                else anim.cancel()
                invalidate()
            }
        var incoming = false

        private val lineP = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 4f; strokeCap = Paint.Cap.ROUND }
        private val dotP = Paint(Paint.ANTI_ALIAS_FLAG)
        private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1100
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { phase = it.animatedValue as Float; invalidate() }
        }

        override fun onAttachedToWindow() { super.onAttachedToWindow(); if (active && !anim.isRunning) anim.start() }
        override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            if (w <= 20f || h <= 10f) return
            val y = h / 2f
            val x0 = h * 0.45f; val x1 = w - h * 0.45f
            lineP.shader = LinearGradient(x0, y, x1, y, (leftColor and 0x00FFFFFF) or 0x55000000, (rightColor and 0x00FFFFFF) or 0x55000000, Shader.TileMode.CLAMP)
            c.drawLine(x0, y, x1, y, lineP)

            if (active) {
                for (i in 0..2) {
                    val f = (phase + i * 0.33f) % 1f
                    val px = if (incoming) x1 - (x1 - x0) * f else x0 + (x1 - x0) * f
                    dotP.color = 0x5538BDF8
                    c.drawCircle(px, y, h * 0.24f, dotP)
                    dotP.color = 0xFF38BDF8.toInt()
                    c.drawCircle(px, y, h * 0.13f, dotP)
                }
            }
            dotP.color = leftColor
            c.drawCircle(x0, y, h * 0.24f, dotP)
            dotP.color = rightColor
            c.drawCircle(x1, y, h * 0.24f, dotP)
        }
    }

    private fun avatarBadge(name: String, colorIdx: Int, sizeDp: Int): View {
        val letter = name.trim().firstOrNull()?.uppercase() ?: "M"
        val bgCol = Mwc.avatarColor(colorIdx)
        return TextView(this).apply {
            text = letter
            textSize = (sizeDp * 0.42f).coerceIn(12f, 24f)
            setTextColor(Color.WHITE)
            typeface = Fonts.face(Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(bgCol, androidx.core.graphics.ColorUtils.blendARGB(bgCol, Color.BLACK, 0.28f))
            ).apply { shape = GradientDrawable.OVAL }
        }
    }

    // ---------- Session Lifecycle ----------

    private fun needPerms(): Array<String> {
        val p = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        return if (checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED) emptyArray() else arrayOf(p)
    }

    private fun startSend() {
        Mwc.webOnlyMode = false
        val need = needPerms()
        if (need.isNotEmpty()) { requestPermissions(need, 52); return }
        mode = Mode.WAIT; status = "Creating instant hotspot\u2026"; Mwc.qr = null; render()
        WifiLink.startHotspot(this, { c ->
            Thread {
                var ip: String? = null
                for (i in 1..10) { ip = ShareServer.hotspotAddress(); if (ip != null && i >= 3) break; Thread.sleep(300) }
                ui.post { beginServer(ip, c, null, webOnly = false) }
            }.start()
        }, { why -> ui.post { beginServer(ShareServer.localAddress(), null, why, webOnly = false) } })
    }

    private fun startWebConnect() {
        Mwc.webOnlyMode = true
        val ip = ShareServer.localAddress() ?: ShareServer.hotspotAddress()
        if (ip == null) {
            AlertDialog.Builder(this)
                .setTitle("Wi-Fi Required for Web Connect")
                .setMessage("Connect your phone and PC/browser device to the same Wi-Fi network (or enable your phone hotspot), then try Connect PC / Web again.")
                .setPositiveButton("Dismiss", null).show()
            Mwc.webOnlyMode = false
            return
        }
        mode = Mode.WAIT
        beginServer(ip, null, null, webOnly = true)
    }

    private fun beginServer(ip: String?, c: WifiLink.Creds?, why: String? = null, webOnly: Boolean = false) {
        if (ip == null) {
            mode = Mode.HOME; render()
            AlertDialog.Builder(this).setTitle("No local connection")
                .setMessage((why ?: "") + "\n\nTurn on Wi-Fi (and turn off Mobile hotspot if it is active), then try again.")
                .setPositiveButton("OK", null).show()
            return
        }
        if (!ShareHub.start(this, ip)) { mode = Mode.HOME; render(); toast("Could not start local server"); return }
        val port = ShareHub.port; val tok = ShareHub.server?.token ?: ""
        val payloadUrl = Mwc.payload(ip, port, tok, c?.ssid, c?.pass, Mwc.deviceName(this), Mwc.avatarIndex(this))
        Mwc.qr = payloadUrl
        Mwc.hotspotName = c?.ssid
        Mwc.hotspotPass = c?.pass
        Mwc.startBeacon(payloadUrl)
        status = when {
            webOnly -> "Open ${ShareHub.url ?: payloadUrl} in any PC, Mac, iPhone, or Android web browser on the same Wi-Fi, or scan this QR."
            c != null -> "Other phone: tap Receive on MWC SHARE and scan this QR code or tap your device name on the Radar."
            else -> "Using shared Wi-Fi (${why ?: "direct LAN"}). Open MWC SHARE > Receive on the other phone to connect via Radar or QR."
        }
        started = true
        render()
    }

    private fun openRadar() {
        Mwc.webOnlyMode = false
        val need = needPerms()
        if (need.isNotEmpty()) { requestPermissions(need, 53); return }
        mode = Mode.RADAR
        Mwc.startRadar()
        render()
    }

    private fun startQrScanner() {
        QrScan.scan(this, { raw ->
            val link = Mwc.parse(raw)
            if (link == null) toast("That QR code is not an MWC SHARE link") else connect(link)
        }, { why ->
            if (why.isNotEmpty()) typeLink(why)
        })
    }

    private fun typeLink(why: String) {
        val et = EditText(this).apply { hint = "http://192.168...\u2026"; inputType = InputType.TYPE_TEXT_VARIATION_URI; setSingleLine(true) }
        AlertDialog.Builder(this).setTitle("Connect by Link")
            .setMessage((if (why.isNotBlank()) "$why\n\n" else "") + "Paste the MWC SHARE link shown under the sender's QR code:")
            .setView(et).setNegativeButton("Cancel", null)
            .setPositiveButton("Connect") { _, _ ->
                val l = Mwc.parse(et.text.toString())
                if (l == null) toast("Invalid MWC SHARE link") else connect(l)
            }.show()
    }

    private fun connect(link: Mwc.Link) {
        Mwc.stopRadar()
        mode = Mode.CONNECTING; render()
        val fail: (String) -> Unit = { why ->
            ui.post { mode = Mode.HOME; WifiLink.leave(this); render(); toast(why) }; Unit
        }
        val proceed = {
            Thread {
                val host = (if (link.ssid != null) WifiLink.gateway(this) else null) ?: link.host
                var ip: String? = null
                for (i in 1..10) { ip = ShareServer.localAddress(); if (ip != null) break; Thread.sleep(500) }
                if (ip == null) { fail("No Wi-Fi address detected on this device"); return@Thread }
                if (!ShareHub.running && !ShareHub.start(this, ip)) { fail("Could not start local service"); return@Thread }
                val srv = ShareHub.server!!
                var ph: ShareClient.PeerHello? = null
                for (i in 1..4) {
                    ph = ShareClient.hello(link.baseWithHost(host), Mwc.deviceName(this), ShareHub.port, srv.token, Mwc.avatarIndex(this))
                    if (ph != null) break
                    Thread.sleep(900)
                }
                if (ph == null) { fail("Could not reach the other phone"); return@Thread }
                started = true
                val finalHello = ph
                ui.post { Mwc.connectPeer(Peer(host, link.port, link.token, finalHello.name.ifBlank { link.name ?: "Phone" }, finalHello.avatar)) }
            }.start()
        }
        if (link.ssid != null) WifiLink.join(this, link.ssid, link.pass ?: "", { proceed() }, fail) else proceed()
    }

    private fun disconnect() {
        Mwc.stopRadar()
        Mwc.stopBeacon()
        ShareHub.stop(this); sel.clear(); cache.clear(); started = false; mode = Mode.HOME; render()
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code == 52 || code == 53) {
            if (res.isNotEmpty() && res[0] == PackageManager.PERMISSION_GRANTED) {
                if (code == 52) startSend() else openRadar()
            } else {
                mode = Mode.HOME; render()
                toast("Nearby Wi-Fi / Location permission is required for direct transfer")
            }
        }
    }

    // ---------- Profile & Phone Clone Wizards ----------

    private fun editProfileDialog() {
        val t = Th.cur
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(context, 18), U.dp(context, 12), U.dp(context, 18), U.dp(context, 8))
        }
        val et = EditText(this).apply {
            setText(Mwc.deviceName(this@ShareActivity))
            hint = "Device display name"
            setSingleLine(true)
        }
        box.addView(U.eyebrow(this, "DEVICE NAME", t.sub))
        box.addView(et, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@ShareActivity, 4); bottomMargin = U.dp(this@ShareActivity, 14) })
        box.addView(U.eyebrow(this, "AVATAR COLOR", t.sub))
        var chosenAv = Mwc.avatarIndex(this)
        val swRow = LinearLayout(this).apply { setPadding(0, U.dp(context, 8), 0, U.dp(context, 4)) }
        val views = ArrayList<View>()
        Mwc.AVATAR_COLORS.forEachIndexed { idx, col ->
            val dot = FrameLayout(this).apply {
                val draw = { selected: Boolean ->
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(col)
                        if (selected) setStroke(U.dp(context, 3), Color.WHITE)
                    }
                }
                draw(idx == chosenAv)
                setOnClickListener {
                    chosenAv = idx
                    views.forEachIndexed { j, v ->
                        v.background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(Mwc.AVATAR_COLORS[j])
                            if (j == chosenAv) setStroke(U.dp(context, 3), Color.WHITE)
                        }
                    }
                }
            }
            views.add(dot)
            swRow.addView(dot, LinearLayout.LayoutParams(U.dp(this, 30), U.dp(this, 30)).apply { rightMargin = U.dp(this@ShareActivity, 8) })
        }
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(swRow) })
        AlertDialog.Builder(this)
            .setTitle("Customize Xender Profile")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                Mwc.setProfile(this, et.text.toString(), chosenAv)
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun cloneWizard() {
        val sd = Environment.getExternalStorageDirectory().path
        val options = arrayOf(
            "Recent Photos (Last 30 shots)",
            "Recent Videos (Last 10 clips)",
            "Music Library (All audio tracks)",
            "Installed User Apps (All APKs)"
        )
        val checked = booleanArrayOf(true, false, false, true)
        AlertDialog.Builder(this)
            .setTitle("Phone Clone Quick Batch")
            .setMultiChoiceItems(options, checked) { _, i, c -> checked[i] = c }
            .setPositiveButton("Stage & Share") { _, _ ->
                toast("Scanning selected categories\u2026")
                Thread {
                    val picked = LinkedHashMap<String, Cell>()
                    if (checked[0]) {
                        Scan.get(sd, 1).filter { it.isFile }.sortedByDescending { it.lastModified() }.take(30).forEach { f ->
                            picked[f.path] = Cell(f.path, f.name, U.size(f.length()), f.length(), f, null, null)
                        }
                    }
                    if (checked[1]) {
                        Scan.get(sd, 3).filter { it.isFile }.sortedByDescending { it.lastModified() }.take(10).forEach { f ->
                            picked[f.path] = Cell(f.path, f.name, U.size(f.length()), f.length(), f, null, null, "VID")
                        }
                    }
                    if (checked[2]) {
                        Scan.get(sd, 2).filter { it.isFile }.take(100).forEach { f ->
                            picked[f.path] = Cell(f.path, f.name, U.size(f.length()), f.length(), f, null, null)
                        }
                    }
                    if (checked[3]) {
                        val pm = packageManager
                        @Suppress("DEPRECATION")
                        pm.getInstalledApplications(0)
                            .filter { (it.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0 && it.packageName != packageName }
                            .take(60)
                            .forEach { ai ->
                                val apkFile = File(ai.sourceDir)
                                if (apkFile.isFile) {
                                    val lbl = pm.getApplicationLabel(ai).toString()
                                    picked["apk:" + ai.packageName] = Cell("apk:" + ai.packageName, lbl, U.size(apkFile.length()), apkFile.length(), null, null, ai.sourceDir, "APK")
                                }
                            }
                    }
                    ui.post {
                        if (picked.isEmpty()) { toast("No matching items found"); return@post }
                        sel.putAll(picked)
                        val bytes = sel.values.sumOf { it.bytes }
                        toast("Staged ${sel.size} items (${U.size(bytes)})")
                        if (mode == Mode.CONNECTED) {
                            updateBar(); adapter?.notifyDataSetChanged()
                        } else {
                            startSend()
                        }
                    }
                }.start()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------- File Selection & Sending ----------

    private fun preselect(paths: List<String>, names: List<String>?) {
        paths.forEachIndexed { i, p ->
            val f = File(p)
            if (f.isFile) sel[f.path] = Cell(f.path, names?.getOrNull(i) ?: f.name, U.size(f.length()), f.length(), f, null, null)
        }
    }

    private fun pickFiles() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), 41)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req != 41 || res != RESULT_OK || data == null) return
        val uris = mutableListOf<Uri>()
        data.clipData?.let { cd -> for (i in 0 until cd.itemCount) uris.add(cd.getItemAt(i).uri) }
        data.data?.let { uris.add(it) }
        Thread {
            val items = mutableListOf<ShareItem>()
            for (u in uris) {
                var name = "file"; var size = -1L
                contentResolver.query(u, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); val si = c.getColumnIndex(OpenableColumns.SIZE)
                        if (ni >= 0) name = c.getString(ni) ?: name
                        if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                    }
                }
                if (size < 0) {
                    val tmp = File(cacheDir, "mwc_" + System.nanoTime())
                    runCatching { contentResolver.openInputStream(u)?.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } } }
                    if (tmp.exists()) items.add(ShareItem(name, tmp.length()) { FileInputStream(tmp) })
                } else {
                    items.add(ShareItem(name, size) { contentResolver.openInputStream(u) ?: throw java.io.IOException("cannot open") })
                }
            }
            ui.post {
                if (items.isNotEmpty()) {
                    Mwc.send(items)
                    tab = 0
                    render()
                    toast(if (Mwc.peer != null) "Sending ${items.size} file(s)\u2026" else "Published ${items.size} file(s) to Web Connect")
                }
            }
        }.start()
    }

    private fun sendSelected() {
        val items = sel.values.mapNotNull { c ->
            val f = c.file ?: c.apk?.let { File(it) } ?: return@mapNotNull null
            if (!f.canRead()) return@mapNotNull null
            ShareItem(if (c.apk != null) c.label + ".apk" else c.label, f.length()) { FileInputStream(f) }
        }
        if (items.isEmpty()) return
        Mwc.send(items); sel.clear(); tab = 0; render()
        if (Mwc.peer == null && Mwc.webOnlyMode) {
            toast("Shared ${items.size} file(s) to Web Connect browsers")
        }
    }

    // ---------- Screen Routing ----------

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = U.cardBg(context, Th.cur.surface, 20)
        setPadding(U.dp(context, 16), U.dp(context, 16), U.dp(context, 16), U.dp(context, 16))
    }

    private fun scroll(inner: LinearLayout): View {
        inner.setPadding(U.dp(this, 14), U.dp(this, 12), U.dp(this, 14), U.dp(this, 28))
        return ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(inner) }
    }

    private fun gap(v: View, parent: LinearLayout) = parent.addView(v, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@ShareActivity, 12) })

    private fun render() {
        body.removeAllViews(); list = null; adapter = null; sendBar = null; sendWrap = null
        filterBar = null; liveSpeedTv = null; packetFlow = null; flowMetaTv = null; flowStrip = null
        radarPeersBox = null; radarView = null
        when (mode) {
            Mode.HOME -> body.addView(homeView())
            Mode.WAIT -> body.addView(waitView())
            Mode.RADAR -> body.addView(radarViewScreen())
            Mode.CONNECTING -> body.addView(connectingView())
            Mode.CONNECTED -> body.addView(connectedView())
        }
        Fonts.apply(body)
    }

    private fun bigHeroButton(icon: String, title: String, sub: String, color: Int, fn: () -> Unit): View {
        val wrap = FrameLayout(this).apply {
            background = U.ripple(context, U.tileBg(context, color, 22), 0x55FFFFFF)
            clipToOutline = true
            isClickable = true; setOnClickListener { fn() }; Anim.press(this, 0.95f)
        }
        wrap.addView(ShimmerSweepView(this), FrameLayout.LayoutParams(-1, -1))
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(U.dp(context, 12), U.dp(context, 24), U.dp(context, 12), U.dp(context, 22))
            val ic = Icons.IconView(context, icon, Color.WHITE)
            Anim.floatY(ic, 2.2f, 2200)
            addView(ic, LinearLayout.LayoutParams(U.dp(context, 42), U.dp(context, 42)))
            addView(U.text(context, title, 18f, Color.WHITE).apply {
                typeface = Fonts.face(Typeface.BOLD); letterSpacing = -0.02f; gravity = Gravity.CENTER; setPadding(0, U.dp(context, 10), 0, 3)
            })
            addView(U.text(context, sub, 11.5f, 0xD8FFFFFF.toInt()).apply { gravity = Gravity.CENTER })
        }
        wrap.addView(inner, FrameLayout.LayoutParams(-1, -2))
        return wrap
    }

    // ---------- HOME (Xender Launcher) ----------

    private fun homeView(): View {
        val t = Th.cur
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Profile & Lifetime Share Telemetry Card
        val profile = card()
        val pTop = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { editProfileDialog() }
            Anim.press(this, 0.98f)
        }
        val myName = Mwc.deviceName(this)
        val myAv = Mwc.avatarIndex(this)
        pTop.addView(avatarBadge(myName, myAv, 46), LinearLayout.LayoutParams(U.dp(this, 46), U.dp(this, 46)).apply { rightMargin = U.dp(this@ShareActivity, 12) })
        val pCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pCol.addView(U.eyebrow(this, "YOUR DEVICE IDENTITY", t.accent).apply { textSize = 10f })
        pCol.addView(U.text(this, myName, 17f).apply { typeface = Fonts.face(Typeface.BOLD); letterSpacing = -0.015f; maxLines = 1 })
        pCol.addView(U.text(this, "Tap to customize name & avatar color", 11.5f, t.sub))
        pTop.addView(pCol, LinearLayout.LayoutParams(0, -2, 1f))
        pTop.addView(Icons.view(this, "edit", 18, t.sub))
        profile.addView(pTop)

        val (sentB, recvB, totalFiles) = Mwc.stats(this)
        val statRow = LinearLayout(this).apply {
            setPadding(U.dp(context, 10), U.dp(context, 10), U.dp(context, 10), U.dp(context, 10))
            background = U.round(context, Color.argb(18, Color.red(t.accent), Color.green(t.accent), Color.blue(t.accent)), 14)
        }
        fun statCell(lbl: String, v: String) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            addView(U.text(context, v, 14f).apply { typeface = Fonts.face(Typeface.BOLD) })
            addView(U.text(context, lbl, 10.5f, t.sub))
        }
        statRow.addView(statCell("Total Sent", U.size(sentB)), LinearLayout.LayoutParams(0, -2, 1f))
        statRow.addView(statCell("Total Received", U.size(recvB)), LinearLayout.LayoutParams(0, -2, 1f))
        statRow.addView(statCell("Files Shared", totalFiles.toString()), LinearLayout.LayoutParams(0, -2, 1f))
        profile.addView(statRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@ShareActivity, 12) })
        gap(profile, c)

        // Dual Send / Receive Hero Row
        val row = LinearLayout(this)
        row.addView(bigHeroButton("send", "SEND", "Host QR & Radar", 0xFF2563EB.toInt()) { startSend() },
            LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@ShareActivity, 6) })
        row.addView(bigHeroButton("download", "RECEIVE", "Radar & Scan QR", 0xFF059669.toInt()) { openRadar() },
            LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = U.dp(this@ShareActivity, 6) })
        gap(row, c)

        // 3-Column Xender Mode Grid: Connect PC / Web, Phone Clone, Received Files
        val quickGrid = GridLayout(this).apply { columnCount = 3 }
        fun quickCell(icon: String, title: String, sub: String, color: Int, fn: () -> Unit): View = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = U.ripple(context, U.cardBg(context, t.surface, 16), (color and 0xFFFFFF) or 0x33000000)
            setPadding(U.dp(context, 8), U.dp(context, 12), U.dp(context, 8), U.dp(context, 12))
            addView(U.iconTile(context, icon, color, 38, 12), LinearLayout.LayoutParams(U.dp(context, 38), U.dp(context, 38)).apply { bottomMargin = U.dp(context, 6) })
            addView(U.text(context, title, 12.5f).apply { typeface = Fonts.face(Typeface.BOLD); gravity = Gravity.CENTER; maxLines = 1 })
            addView(U.text(context, sub, 10.5f, t.sub).apply { gravity = Gravity.CENTER; maxLines = 1 })
            setOnClickListener { fn() }; Anim.press(this, 0.95f)
        }
        val qItems = listOf(
            Triple("globe", "Web Connect", "PC / iPhone") to (0xFF7C3AED.toInt() to { startWebConnect() }),
            Triple("wand", "Phone Clone", "Batch Media") to (0xFFF59E0B.toInt() to { cloneWizard() }),
            Triple("folder", "Received", "Saved Files") to (0xFF0EA5E9.toInt() to {
                val d = ShareHub.recvDir(); d.mkdirs()
                startActivity(Intent(this, FileListActivity::class.java).putExtra("cat", 0).putExtra("title", "MWC SHARE").putExtra("path", d.path))
            })
        )
        qItems.forEachIndexed { idx, (meta, act) ->
            val qCard = quickCell(meta.first, meta.second, meta.third, act.first, act.second)
            quickGrid.addView(qCard, GridLayout.LayoutParams(GridLayout.spec(0), GridLayout.spec(idx, 1f)).apply {
                width = 0
                setMargins(U.dp(this@ShareActivity, 3), 0, U.dp(this@ShareActivity, 3), 0)
            })
            Anim.pop(qCard, 120L + idx * 50L)
        }
        gap(quickGrid, c)

        // Browser Upload Settings Card
        val c2 = card()
        val rr = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(U.text(this, "Browser Receive Mode", 15f).apply { typeface = Fonts.face(Typeface.BOLD) })
        col.addView(U.text(this, "Allow phones or computers without the app to upload files using your Web Connect link", 12f, t.sub))
        rr.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        rr.addView(Switch(this).apply {
            isChecked = U.prefs(context).getBoolean("share_recv", true)
            setOnCheckedChangeListener { _, on -> U.prefs(context).edit().putBoolean("share_recv", on).apply(); ShareHub.server?.allowReceive = on }
        })
        c2.addView(rr)
        gap(c2, c)

        if (sel.isNotEmpty()) {
            val totalB = sel.values.sumOf { it.bytes }
            c.addView(U.text(this, "${sel.size} file(s) staged (${U.size(totalB)}). Tap SEND or Web Connect to start sharing.", 12.5f, t.accent).apply {
                gravity = Gravity.CENTER; typeface = Fonts.face(Typeface.BOLD)
            })
        }

        Anim.rise(profile, 30L)
        Anim.rise(row, 80L)
        return scroll(c)
    }

    // ---------- RADAR (Zero-QR Nearby Discovery + QR Camera Scanner) ----------

    private fun radarViewScreen(): View {
        val t = Th.cur
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val k = card()
        k.addView(U.eyebrow(this, "NEARBY RADAR SCANNER", 0xFF10B981.toInt()).apply { gravity = Gravity.CENTER; textSize = 10.5f })
        k.addView(U.text(this, "Searching for nearby senders\u2026", 18f).apply {
            typeface = Fonts.face(Typeface.BOLD); gravity = Gravity.CENTER; setPadding(0, U.dp(context, 4), 0, U.dp(context, 10))
        })

        val rv = RadarView(this, 0xFF10B981.toInt(), Mwc.deviceName(this).firstOrNull()?.uppercase() ?: "M")
        radarView = rv
        k.addView(rv, LinearLayout.LayoutParams(U.dp(this, 210), U.dp(this, 210)).apply { gravity = Gravity.CENTER_HORIZONTAL })

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, U.dp(context, 12), 0, 0) }
        radarPeersBox = box
        k.addView(box)
        refreshRadarList()

        val qrBtn = U.button(this, "Scan Sender's QR Code") { startQrScanner() }
        k.addView(qrBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@ShareActivity, 14) })

        val btnRow = LinearLayout(this).apply { setPadding(0, U.dp(context, 8), 0, 0) }
        btnRow.addView(TextView(this).apply {
            text = "Enter Link / IP"; textSize = 13f; setTextColor(t.text); gravity = Gravity.CENTER; typeface = Fonts.face(Typeface.BOLD)
            setPadding(U.dp(context, 12), U.dp(context, 11), U.dp(context, 12), U.dp(context, 11))
            background = U.ripple(context, U.cardBg(context, t.surface, 12), (t.accent and 0xFFFFFF) or 0x33000000)
            setOnClickListener { typeLink("") }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@ShareActivity, 6) })
        btnRow.addView(TextView(this).apply {
            text = "Cancel"; textSize = 13f; setTextColor(0xFFEF5350.toInt()); gravity = Gravity.CENTER; typeface = Fonts.face(Typeface.BOLD)
            setPadding(U.dp(context, 12), U.dp(context, 11), U.dp(context, 12), U.dp(context, 11))
            background = U.ripple(context, U.cardBg(context, t.surface, 12), 0x33EF5350)
            setOnClickListener { Mwc.stopRadar(); mode = Mode.HOME; render() }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = U.dp(this@ShareActivity, 6) })
        k.addView(btnRow)
        gap(k, c)
        return scroll(c)
    }

    private fun refreshRadarList() {
        val box = radarPeersBox ?: return
        val peers = Mwc.radarPeers.toList()
        radarView?.peerCount = peers.size
        box.removeAllViews()
        val t = Th.cur
        if (peers.isEmpty()) {
            box.addView(U.text(this, "No Wi-Fi beacons detected yet. Make sure both phones are on the same Wi-Fi, or tap Scan Sender's QR Code below.", 12f, t.sub).apply {
                gravity = Gravity.CENTER; Anim.pulse(this, 0.55f, 1f)
            })
            return
        }
        box.addView(U.eyebrow(this, "TAP A DEVICE TO CONNECT (${peers.size})", 0xFF10B981.toInt()).apply {
            textSize = 10f; setPadding(0, 0, 0, U.dp(context, 6))
        })
        peers.forEach { rp ->
            val pName = rp.link.name ?: rp.link.host
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = U.ripple(context, U.cardBg(context, t.bg, 14), 0x4410B981)
                setPadding(U.dp(context, 12), U.dp(context, 10), U.dp(context, 12), U.dp(context, 10))
                addView(avatarBadge(pName, rp.link.avatar, 38), LinearLayout.LayoutParams(U.dp(context, 38), U.dp(context, 38)).apply { rightMargin = U.dp(context, 10) })
                val tc = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                tc.addView(U.text(context, pName, 14f).apply { typeface = Fonts.face(Typeface.BOLD); maxLines = 1 })
                tc.addView(U.text(context, rp.link.host + " \u00b7 Tap to pair", 11f, 0xFF10B981.toInt()))
                addView(tc, LinearLayout.LayoutParams(0, -2, 1f))
                addView(U.text(context, "Connect", 12f, Color.WHITE).apply {
                    typeface = Fonts.face(Typeface.BOLD)
                    background = U.round(context, 0xFF10B981.toInt(), 12)
                    setPadding(U.dp(context, 12), U.dp(context, 6), U.dp(context, 12), U.dp(context, 6))
                })
                setOnClickListener { connect(rp.link) }; Anim.press(this, 0.97f)
            }
            box.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@ShareActivity, 6) })
            Anim.pop(row, 40L)
        }
    }

    // ---------- WAIT (Host QR + Hotspot + Web/PC Mode) ----------

    private fun qr(text: String): Bitmap {
        val cached = qrBmp
        if (qrFor == text && cached != null) return cached
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 1))
        val w = m.width; val h = m.height
        val px = IntArray(w * h) { if (m.get(it % w, it / w)) Color.BLACK else Color.WHITE }
        val big = Bitmap.createScaledBitmap(Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888), 560, 560, false)
        qrFor = text; qrBmp = big
        return big
    }

    private fun copyText(label: String, value: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, value))
        toast("Copied $label to clipboard")
    }

    private fun waitView(): View {
        val t = Th.cur
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val k = card()
        val code = Mwc.qr
        val heading = when {
            code == null -> "Creating hotspot & QR\u2026"
            Mwc.webOnlyMode -> "Connect PC or Browser"
            else -> "Scan QR or Connect via Radar"
        }
        k.addView(U.eyebrow(this, if (Mwc.webOnlyMode) "WEB CONNECT PORTAL" else "DIRECT HOTSPOT & RADAR", t.accent).apply { gravity = Gravity.CENTER; textSize = 10.5f })
        k.addView(U.text(this, heading, 19f).apply { typeface = Fonts.face(Typeface.BOLD); gravity = Gravity.CENTER; setPadding(0, U.dp(context, 3), 0, 0) })
        k.addView(U.text(this, status, 12.5f, t.sub).apply { gravity = Gravity.CENTER; setPadding(0, U.dp(context, 6), 0, U.dp(context, 12)) })

        if (code != null) {
            val qrTarget = code
            val img = ImageView(this).apply {
                setImageBitmap(qr(qrTarget)); background = U.round(context, Color.WHITE, 18)
                setPadding(U.dp(context, 12), U.dp(context, 12), U.dp(context, 12), U.dp(context, 12))
            }
            k.addView(img, LinearLayout.LayoutParams(U.dp(this, 232), U.dp(this, 232)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            Anim.pop(img)

            Mwc.hotspotName?.let { ssid ->
                val credBox = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                    background = U.round(context, Color.argb(20, Color.red(t.accent), Color.green(t.accent), Color.blue(t.accent)), 12)
                    setPadding(U.dp(context, 12), U.dp(context, 8), U.dp(context, 12), U.dp(context, 8))
                    addView(U.text(context, "Hotspot: $ssid", 12.5f, t.text).apply { typeface = Fonts.face(Typeface.BOLD); gravity = Gravity.CENTER })
                    if (!Mwc.hotspotPass.isNullOrEmpty()) {
                        addView(U.text(context, "Password: ${Mwc.hotspotPass}", 12f, t.accent).apply { typeface = Fonts.face(Typeface.BOLD); gravity = Gravity.CENTER })
                    }
                }
                k.addView(credBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@ShareActivity, 12) })
            }

            val webUrl = ShareHub.url ?: qrTarget
            val linkRow = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = U.round(context, t.bg, 12)
                setPadding(U.dp(context, 12), U.dp(context, 10), U.dp(context, 10), U.dp(context, 10))
                addView(U.text(context, webUrl, 11.5f, t.sub).apply { maxLines = 2; setTextIsSelectable(true) }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(TextView(context).apply {
                    text = "Copy"; textSize = 12f; setTextColor(Color.WHITE); typeface = Fonts.face(Typeface.BOLD)
                    background = U.round(context, t.accent, 10)
                    setPadding(U.dp(context, 12), U.dp(context, 6), U.dp(context, 12), U.dp(context, 6))
                    setOnClickListener { copyText("MWC SHARE link", webUrl) }
                }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = U.dp(context, 8) })
            }
            k.addView(linkRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@ShareActivity, 10) })

            k.addView(U.text(this, if (Mwc.webOnlyMode) "Browsers can upload/download now\u2026" else "Broadcasting QR & Nearby Radar beacon\u2026", 12f, 0xFF10B981.toInt()).apply {
                gravity = Gravity.CENTER; typeface = Fonts.face(Typeface.BOLD); setPadding(0, U.dp(context, 10), 0, 0); Anim.pulse(this)
            })

            if (Mwc.webOnlyMode) {
                k.addView(U.button(this, "Pick & Share Files to Browser") {
                    mode = Mode.CONNECTED; tab = 1; render()
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@ShareActivity, 12) })
            }
        }
        k.addView(TextView(this).apply {
            text = "Stop Hosting"; textSize = 14f; setTextColor(0xFFEF5350.toInt()); gravity = Gravity.CENTER; typeface = Fonts.face(Typeface.BOLD)
            background = U.ripple(context, U.cardBg(context, t.surface, 14), 0x33EF5350)
            setPadding(0, U.dp(context, 12), 0, U.dp(context, 12))
            setOnClickListener { disconnect() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = U.dp(this@ShareActivity, 10) })
        gap(k, c)
        return scroll(c)
    }

    private fun connectingView(): View {
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        c.addView(Icons.IconView(this, "wifi", Th.cur.accent).also { Anim.pulse(it) }, LinearLayout.LayoutParams(U.dp(this, 68), U.dp(this, 68)))
        c.addView(U.text(this, "Joining Peer Network\u2026", 18f).apply { typeface = Fonts.face(Typeface.BOLD); gravity = Gravity.CENTER; setPadding(0, U.dp(context, 16), 0, 6) })
        c.addView(U.text(this, "If Android asks permission to connect to the peer's temporary Wi-Fi, tap Connect.", 13f, Th.cur.sub).apply { gravity = Gravity.CENTER; setPadding(U.dp(context, 28), 0, U.dp(context, 28), 0) })
        c.addView(U.button(this, "Cancel") { WifiLink.leave(this); mode = Mode.HOME; render() }, LinearLayout.LayoutParams(U.dp(this, 160), -2).apply { topMargin = U.dp(this@ShareActivity, 20) })
        return c
    }

    // ---------- CONNECTED (Real Xender Dual-Phone Studio) ----------

    private fun showSessionQrDialog() {
        val qrUrl = Mwc.qr ?: ShareHub.url ?: return
        val url = ShareHub.url ?: qrUrl
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(U.dp(context, 20), U.dp(context, 16), U.dp(context, 20), U.dp(context, 12))
        }
        val iv = ImageView(this).apply {
            setImageBitmap(qr(qrUrl)); background = U.round(context, Color.WHITE, 14)
            setPadding(U.dp(context, 10), U.dp(context, 10), U.dp(context, 10), U.dp(context, 10))
        }
        box.addView(iv, LinearLayout.LayoutParams(U.dp(this, 200), U.dp(this, 200)))
        box.addView(U.text(this, url, 11.5f, Th.cur.sub).apply { gravity = Gravity.CENTER; setPadding(0, U.dp(context, 10), 0, 0); setTextIsSelectable(true) })
        AlertDialog.Builder(this)
            .setTitle("Session Web & QR Link")
            .setView(box)
            .setPositiveButton("Copy URL") { _, _ -> copyText("MWC SHARE link", url) }
            .setNegativeButton("Close", null).show()
    }

    private fun connectedView(): View {
        val t = Th.cur
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Peer Identity + Live Speed Card
        val headCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = U.cardBg(context, t.surface, 18)
            setPadding(U.dp(context, 12), U.dp(context, 10), U.dp(context, 10), U.dp(context, 10))
        }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val pName = Mwc.peer?.name ?: "Web / PC Portal"
        val pAv = Mwc.peer?.avatar ?: 2
        head.addView(avatarBadge(pName, pAv, 38), LinearLayout.LayoutParams(U.dp(this, 38), U.dp(this, 38)))
        val tc = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 10), 0, 0, 0) }
        val spTv = U.text(this, if (Mwc.peer != null) "Connected \u00b7 Ready" else "Web Portal Active", 11.5f, 0xFF10B981.toInt()).apply {
            typeface = Fonts.face(Typeface.BOLD)
        }
        liveSpeedTv = spTv
        tc.addView(spTv)
        tc.addView(U.text(this, pName, 16f).apply { typeface = Fonts.face(Typeface.BOLD); letterSpacing = -0.015f; maxLines = 1 })
        head.addView(tc, LinearLayout.LayoutParams(0, -2, 1f))

        head.addView(U.iconButton(this, "grid", "Show Web / QR Link", t.text, (t.text and 0xFFFFFF) or 0x16000000) { showSessionQrDialog() },
            LinearLayout.LayoutParams(U.dp(this, 34), U.dp(this, 34)).apply { rightMargin = U.dp(this@ShareActivity, 4) })
        head.addView(TextView(this).apply {
            text = "Leave"; textSize = 12.5f; setTextColor(0xFFEF5350.toInt()); typeface = Fonts.face(Typeface.BOLD)
            background = U.round(context, 0x20EF5350, 12)
            setPadding(U.dp(context, 10), U.dp(context, 6), U.dp(context, 10), U.dp(context, 6))
            setOnClickListener { disconnect() }
        })
        headCard.addView(head)

        // Animated Phone-to-Phone PacketFlow Bridge Strip (auto-visible when transfers exist)
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE; setPadding(0, U.dp(context, 8), 0, 2)
        }
        flowStrip = strip
        val pfRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        pfRow.addView(U.text(this, "You", 11f, t.sub).apply { typeface = Fonts.face(Typeface.BOLD) })
        val pf = PacketFlowView(this, Mwc.avatarColor(Mwc.avatarIndex(this)), Mwc.avatarColor(pAv))
        packetFlow = pf
        pfRow.addView(pf, LinearLayout.LayoutParams(0, U.dp(this, 22), 1f).apply { setMargins(U.dp(this@ShareActivity, 6), 0, U.dp(this@ShareActivity, 6), 0) })
        pfRow.addView(U.text(this, pName.take(10), 11f, t.sub).apply { typeface = Fonts.face(Typeface.BOLD) })
        strip.addView(pfRow)

        val fBot = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, U.dp(context, 4), 0, 0) }
        val fMeta = U.text(this, "", 11.5f, t.text).apply { typeface = Fonts.face(Typeface.BOLD) }
        flowMetaTv = fMeta
        fBot.addView(fMeta, LinearLayout.LayoutParams(0, -2, 1f))
        fBot.addView(U.text(this, "Retry", 11.5f, t.accent).apply {
            typeface = Fonts.face(Typeface.BOLD); setPadding(U.dp(context, 8), U.dp(context, 4), U.dp(context, 8), U.dp(context, 4))
            setOnClickListener { Mwc.retryAll(); toast("Retrying stopped/interrupted transfers") }
        })
        fBot.addView(U.text(this, "Clear", 11.5f, t.sub).apply {
            setPadding(U.dp(context, 8), U.dp(context, 4), U.dp(context, 4), U.dp(context, 4))
            setOnClickListener { Mwc.clearFinished() }
        })
        strip.addView(fBot)
        headCard.addView(strip)

        col.addView(headCard, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(U.dp(this@ShareActivity, 12), U.dp(this@ShareActivity, 8), U.dp(this@ShareActivity, 12), U.dp(this@ShareActivity, 4))
        })

        // Category Tabs
        val tr = LinearLayout(this).apply { setPadding(U.dp(context, 10), U.dp(context, 4), U.dp(context, 10), U.dp(context, 4)) }
        tabRow = tr
        tabs.forEachIndexed { i, name ->
            tr.addView(TextView(this).apply {
                text = name; textSize = 13.5f; gravity = Gravity.CENTER; typeface = Fonts.face(Typeface.BOLD)
                setPadding(U.dp(context, 14), U.dp(context, 8), U.dp(context, 14), U.dp(context, 8))
                setOnClickListener { tab = i; searchQuery = ""; styleTabs(); loadTab() }
            }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = U.dp(this@ShareActivity, 6) })
        }
        styleTabs()
        col.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tr) })

        // Filter & Batch Toolbar (visible on Tabs 1..5)
        val fb = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE
            setPadding(U.dp(context, 12), U.dp(context, 4), U.dp(context, 12), U.dp(context, 4))
        }
        filterBar = fb
        val searchEt = EditText(this).apply {
            hint = "Filter by name\u2026"; textSize = 13f; setTextColor(t.text); setHintTextColor(t.sub); setSingleLine(true)
            background = U.cardBg(context, t.surface, 12)
            setPadding(U.dp(context, 12), U.dp(context, 7), U.dp(context, 12), U.dp(context, 7))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                    searchQuery = s?.toString() ?: ""
                    if (tab > 0) applySearchFilter()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        fb.addView(searchEt, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = U.dp(this@ShareActivity, 8) })
        val saBtn = TextView(this).apply {
            text = "Select All"; textSize = 12f; setTextColor(t.accent); typeface = Fonts.face(Typeface.BOLD)
            background = U.cardBg(context, t.surface, 12)
            setPadding(U.dp(context, 12), U.dp(context, 8), U.dp(context, 12), U.dp(context, 8))
            setOnClickListener { toggleSelectAllTab() }
        }
        selectAllBtn = saBtn
        fb.addView(saBtn)
        col.addView(fb)

        // Content Grid + Floating Xender Send Tray
        val frame = FrameLayout(this)
        val g = GridView(this).apply {
            selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT); verticalSpacing = 0; horizontalSpacing = 0
            setPadding(U.dp(context, 6), U.dp(context, 4), U.dp(context, 6), U.dp(context, 86)); clipToPadding = false
            isVerticalScrollBarEnabled = false
        }
        list = g
        frame.addView(g, FrameLayout.LayoutParams(-1, -1))

        val sWrap = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE
            background = U.round(context, Th.cur.surface, 28)
            elevation = U.dp(context, 10).toFloat()
            setPadding(U.dp(context, 8), U.dp(context, 6), U.dp(context, 6), U.dp(context, 6))
        }
        sendWrap = sWrap
        val clearPill = TextView(this).apply {
            text = "Clear"; textSize = 12.5f; setTextColor(0xFFEF5350.toInt()); typeface = Fonts.face(Typeface.BOLD)
            setPadding(U.dp(context, 12), U.dp(context, 10), U.dp(context, 12), U.dp(context, 10))
            setOnClickListener { sel.clear(); adapter?.notifyDataSetChanged(); updateBar() }
        }
        val sb = TextView(this).apply {
            textSize = 14.5f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; typeface = Fonts.face(Typeface.BOLD)
            background = U.ripple(context, U.tileBg(context, t.accent, 22), 0x55FFFFFF)
            setPadding(U.dp(context, 14), U.dp(context, 12), U.dp(context, 14), U.dp(context, 12))
            setOnClickListener { sendSelected() }; Anim.press(this, 0.97f)
        }
        sendBar = sb
        sWrap.addView(clearPill)
        sWrap.addView(sb, LinearLayout.LayoutParams(0, -2, 1f))
        frame.addView(sWrap, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            setMargins(U.dp(this@ShareActivity, 14), 0, U.dp(this@ShareActivity, 14), U.dp(this@ShareActivity, 14))
        })
        col.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))

        updateTransferBanner()
        updateTabLabels()
        loadTab()
        updateBar()
        return col
    }

    private fun updateTransferBanner() {
        val active = Mwc.activeXfers()
        val hasAny = Mwc.xfers.isNotEmpty()
        flowStrip?.visibility = if (hasAny) View.VISIBLE else View.GONE
        if (active.isNotEmpty()) {
            val sp = Mwc.activeSpeed()
            val (doneB, totB) = Mwc.activeTotalProgress()
            val pct = if (totB > 0) (doneB * 100L / totB).toInt().coerceIn(0, 100) else 0
            val eta = active.firstOrNull()?.etaSeconds() ?: 0L
            val speedStr = if (sp > 0) "${U.size(sp)}/s" else "Connecting\u2026"
            liveSpeedTv?.text = "Transferring \u00b7 $speedStr"
            flowMetaTv?.text = "${active.size} active ($pct%) \u00b7 $speedStr" + if (eta > 0) " \u00b7 ~${eta}s left" else ""
            packetFlow?.incoming = active.firstOrNull()?.incoming == true
            packetFlow?.active = true
        } else {
            val doneCnt = Mwc.xfers.count { it.state == 1 }
            liveSpeedTv?.text = if (Mwc.peer != null) "Connected \u00b7 Ready" else "Web Portal Active"
            flowMetaTv?.text = "$doneCnt completed \u00b7 ${Mwc.xfers.count { it.state == 2 || it.state == 3 }} paused/stopped"
            packetFlow?.active = false
        }
    }

    private fun updateTabLabels() {
        val row = tabRow ?: return
        val act = Mwc.activeCount()
        val label0 = if (act > 0) "Transfers ($act)" else if (Mwc.xfers.isNotEmpty()) "Transfers (${Mwc.xfers.size})" else "Transfers"
        (row.getChildAt(0) as? TextView)?.text = label0
    }

    private fun styleTabs() {
        val t = Th.cur
        val row = tabRow ?: return
        for (i in 0 until row.childCount) (row.getChildAt(i) as TextView).apply {
            val on = i == tab
            setTextColor(if (on) Color.WHITE else t.sub)
            background = if (on) U.round(context, t.accent, 20) else U.cardBg(context, t.surface, 20)
        }
    }

    private fun updateBar() {
        val wrap = sendWrap ?: return
        val sb = sendBar ?: return
        if (sel.isEmpty()) {
            wrap.visibility = View.GONE
        } else {
            if (wrap.visibility != View.VISIBLE) {
                wrap.visibility = View.VISIBLE
                Anim.rise(wrap, 0, 28, 240)
            }
            val totalB = sel.values.sumOf { it.bytes }
            val verb = if (Mwc.peer == null && Mwc.webOnlyMode) "SHARE TO WEB" else "SEND"
            sb.text = "$verb ${sel.size}  \u00b7  ${U.size(totalB)}"
        }
        val tabItems = currentCells.filter { !it.browse }
        val allPicked = tabItems.isNotEmpty() && tabItems.all { sel.containsKey(it.key) }
        selectAllBtn?.text = if (allPicked) "Unselect All" else "Select All"
    }

    private fun toggleSelectAllTab() {
        val items = currentCells.filter { !it.browse }
        if (items.isEmpty()) return
        val allPicked = items.all { sel.containsKey(it.key) }
        if (allPicked) {
            items.forEach { sel.remove(it.key) }
        } else {
            items.forEach { sel[it.key] = it }
        }
        adapter?.notifyDataSetChanged()
        updateBar()
    }

    private fun loadTab() {
        val g = list ?: return
        filterBar?.visibility = if (tab == 0) View.GONE else View.VISIBLE
        if (tab == 0) {
            g.numColumns = 1; val a = HistoryAdapter(); adapter = a; g.adapter = a
            g.setOnItemClickListener { _, _, p, _ ->
                val x = Mwc.xfers.getOrNull(p) ?: return@setOnItemClickListener
                val path = x.path
                if (x.incoming && x.state == 1 && path != null && File(path).exists()) Opener.open(this, path)
            }
            g.setOnItemLongClickListener { _, _, _, _ -> false }
            return
        }
        val cached = cache[tab]
        if (cached != null) { currentCells = cached; applySearchFilter(); return }
        currentCells = emptyList()
        showCells(emptyList())
        val my = tab
        Thread {
            val cells = try { buildCells(my) } catch (_: Exception) { emptyList() }
            ui.post {
                cache[my] = cells
                if (tab == my && list === g) {
                    currentCells = cells
                    applySearchFilter()
                }
            }
        }.start()
    }

    private fun applySearchFilter() {
        val q = searchQuery.trim().lowercase()
        val shown = if (q.isEmpty()) currentCells else currentCells.filter { it.browse || it.label.lowercase().contains(q) }
        showCells(shown)
        updateBar()
    }

    private fun showCells(cells: List<Cell>) {
        val g = list ?: return
        val grid = tab == 1 || tab == 2 || tab == 3
        g.numColumns = if (grid) 3 else 1
        val a = CellAdapter(cells, grid); adapter = a; g.adapter = a
        g.setOnItemClickListener { _, _, p, _ ->
            val c = cells.getOrNull(p) ?: return@setOnItemClickListener
            if (c.browse) { pickFiles(); return@setOnItemClickListener }
            if (sel.containsKey(c.key)) sel.remove(c.key) else sel[c.key] = c
            a.notifyDataSetChanged(); updateBar()
        }
        g.setOnItemLongClickListener { _, _, p, _ ->
            val f = cells.getOrNull(p)?.file
            if (f != null) Opener.open(this, f.path)
            f != null
        }
    }

    @Suppress("DEPRECATION")
    private fun buildCells(t: Int): List<Cell> {
        val root = Environment.getExternalStorageDirectory().path
        fun files(cat: Int, badge: String = ""): List<Cell> = Scan.get(root, cat).filter { it.isFile }.sortedByDescending { it.lastModified() }.take(1500)
            .map { Cell(it.path, it.name, U.size(it.length()), it.length(), it, null, null, badge) }
        return when (t) {
            1 -> {
                val pm = packageManager
                pm.getInstalledApplications(0)
                    .filter { (it.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0 && it.packageName != packageName }
                    .map { Triple(pm.getApplicationLabel(it).toString(), it, runCatching { pm.getApplicationIcon(it) }.getOrNull()) }
                    .sortedBy { it.first.lowercase() }
                    .map { (label, ai, icon) ->
                        val sz = File(ai.sourceDir).length()
                        Cell("apk:" + ai.packageName, label, U.size(sz), sz, null, icon, ai.sourceDir, U.size(sz))
                    }
            }
            2 -> files(1)
            3 -> files(3, "VID")
            4 -> files(2)
            else -> listOf(Cell("__browse", "Browse Device Folders\u2026", "Pick any file via System Picker", 0L, null, null, null, browse = true)) + files(4) + files(5)
        }
    }

    private fun tick(on: Boolean, size: Int): View = FrameLayout(this).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (on) setColor(0xFF10B981.toInt()) else { setColor(0x66000000); setStroke(U.dp(context, 2), Color.WHITE) }
        }
        if (on) addView(Icons.IconView(context, "check", Color.WHITE), FrameLayout.LayoutParams(U.dp(context, size * 68 / 100), U.dp(context, size * 68 / 100), Gravity.CENTER))
    }

    private inner class CellAdapter(val cells: List<Cell>, val grid: Boolean) : BaseAdapter() {
        override fun getCount() = cells.size
        override fun getItem(p: Int): Any = cells[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, old: View?, parent: ViewGroup): View {
            val c = cells[p]; val t = Th.cur
            val on = sel.containsKey(c.key)
            return if (grid) {
                val w = (resources.displayMetrics.widthPixels - U.dp(this@ShareActivity, 12)) / 3
                val pad = U.dp(this@ShareActivity, 4)
                LinearLayout(this@ShareActivity).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad)
                    layoutParams = AbsListView.LayoutParams(w, if (tab == 1) w + U.dp(context, 28) else w)
                    val box = FrameLayout(context)
                    val thumb: View = if (c.file != null) Tiles.thumb(context, c.file, 100, 100)
                    else FrameLayout(context).apply {
                        background = U.cardBg(context, t.surface, 14)
                        addView(ImageView(context).apply { setImageDrawable(c.icon) }, FrameLayout.LayoutParams(-1, -1).apply { val m = U.dp(context, 14); setMargins(m, m, m, m) })
                    }
                    box.addView(thumb, FrameLayout.LayoutParams(-1, -1))
                    if (c.badge.isNotEmpty()) {
                        box.addView(TextView(context).apply {
                            text = c.badge; textSize = 9.5f; setTextColor(Color.WHITE); typeface = Fonts.face(Typeface.BOLD)
                            background = U.round(context, 0x99000000.toInt(), 8)
                            setPadding(U.dp(context, 5), U.dp(context, 2), U.dp(context, 5), U.dp(context, 2))
                        }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(U.dp(context, 5), 0, 0, U.dp(context, 5)) })
                    }
                    if (on) {
                        box.addView(View(context).apply {
                            background = GradientDrawable().apply { cornerRadius = U.dp(context, 10).toFloat(); setStroke(U.dp(context, 2), 0xFF10B981.toInt()) }
                        }, FrameLayout.LayoutParams(-1, -1))
                    }
                    box.addView(tick(on, 24), FrameLayout.LayoutParams(U.dp(context, 24), U.dp(context, 24), Gravity.TOP or Gravity.END).apply { setMargins(0, U.dp(context, 6), U.dp(context, 6), 0) })
                    addView(box, LinearLayout.LayoutParams(-1, if (tab == 1) w - 2 * pad else -1, if (tab == 1) 0f else 1f))
                    if (tab == 1) addView(U.text(context, c.label, 11f, t.text).apply { maxLines = 1; gravity = Gravity.CENTER; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, U.dp(context, 4), 0, 0) })
                    Fonts.apply(this)
                }
            } else {
                LinearLayout(this@ShareActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(U.dp(context, 8), U.dp(context, 6), U.dp(context, 8), U.dp(context, 6))
                    layoutParams = AbsListView.LayoutParams(-1, U.dp(context, 64))
                    val th: View = if (c.file != null) Tiles.thumb(context, c.file, 46) else U.iconTile(context, if (c.browse) "folder" else "doc", 0xFF42A5F5.toInt(), 46, 10)
                    addView(th, LinearLayout.LayoutParams(U.dp(context, 46), U.dp(context, 46)))
                    val tc = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 12), 0, U.dp(context, 8), 0) }
                    tc.addView(U.text(context, c.label, 14f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
                    tc.addView(U.text(context, c.sub, 11f, t.sub))
                    addView(tc, LinearLayout.LayoutParams(0, -2, 1f))
                    if (!c.browse) addView(tick(on, 26), LinearLayout.LayoutParams(U.dp(context, 26), U.dp(context, 26)))
                    Fonts.apply(this)
                }
            }
        }
    }

    private inner class HistoryAdapter : BaseAdapter() {
        override fun getCount() = if (Mwc.xfers.isEmpty()) 1 else Mwc.xfers.size
        override fun getItem(p: Int): Any = p
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, old: View?, parent: ViewGroup): View {
            val t = Th.cur
            if (Mwc.xfers.isEmpty()) return TextView(this@ShareActivity).apply {
                text = "No transfers yet.\nSelect Apps, Photos, Videos, Music, or Files above and tap SEND."; textSize = 13.5f; setTextColor(t.sub); gravity = Gravity.CENTER
                setPadding(U.dp(context, 24), U.dp(context, 56), U.dp(context, 24), 0)
                layoutParams = AbsListView.LayoutParams(-1, U.dp(context, 200)); Fonts.apply(this)
            }
            val x = Mwc.xfers[p]
            val f = x.path?.let { File(it) }
            val isApkDone = x.incoming && x.state == 1 && f != null && f.exists() && U.ext(f.name) == "apk"
            return LinearLayout(this@ShareActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = U.cardBg(context, t.surface, 14)
                setPadding(U.dp(context, 10), U.dp(context, 9), U.dp(context, 10), U.dp(context, 9))
                layoutParams = AbsListView.LayoutParams(-1, U.dp(context, 78))
                val th: View = if (f != null && f.exists()) Tiles.thumb(context, f, 46)
                else U.iconTile(context, U.fileIcon(x.name, false), if (x.incoming) 0xFF10B981.toInt() else 0xFF3B82F6.toInt(), 46, 10)
                addView(th, LinearLayout.LayoutParams(U.dp(context, 46), U.dp(context, 46)))
                val tc = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(U.dp(context, 12), 0, U.dp(context, 6), 0) }
                val dirSym = if (x.incoming) "\u2193 " else "\u2191 "
                tc.addView(U.text(context, dirSym + x.name, 13.5f).apply {
                    typeface = Fonts.face(Typeface.BOLD); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                })
                val st = when (x.state) {
                    1 -> (if (x.incoming) "Received" else "Sent") + " \u00b7 " + U.size(x.total)
                    2 -> "Interrupted \u00b7 ${x.percent()}% (${U.size(x.done)} / ${U.size(x.total)})"
                    3 -> "Paused \u00b7 ${x.percent()}% (${U.size(x.done)} / ${U.size(x.total)})"
                    else -> {
                        val sp = x.speed()
                        val eta = x.etaSeconds()
                        "${if (x.incoming) "Receiving" else "Sending"} \u00b7 ${U.size(sp)}/s" + if (eta > 0) " \u00b7 ~${eta}s" else ""
                    }
                }
                tc.addView(U.text(context, st, 11f, if (x.state == 2) 0xFFEF5350.toInt() else if (x.state == 1) 0xFF10B981.toInt() else t.sub))
                if (x.state != 1) {
                    val pc = maxOf(x.percent(), 2)
                    val track = LinearLayout(context).apply { weightSum = 100f; background = U.round(context, t.bg, 4) }
                    track.addView(View(context).apply { background = U.round(context, if (x.state == 0) t.accent else 0xFF9E9E9E.toInt(), 4) }, LinearLayout.LayoutParams(0, -1, pc.toFloat()))
                    track.addView(View(context), LinearLayout.LayoutParams(0, -1, (100 - pc).toFloat()))
                    tc.addView(track, LinearLayout.LayoutParams(-1, U.dp(context, 6)).apply { topMargin = U.dp(context, 5) })
                }
                addView(tc, LinearLayout.LayoutParams(0, -2, 1f))
                if (x.state != 1) {
                    addView(U.text(context, "${x.percent()}%", 13f, t.accent).apply {
                        typeface = Fonts.face(Typeface.BOLD); gravity = Gravity.CENTER; minWidth = U.dp(context, 40)
                    })
                }
                when {
                    x.state == 0 || (!x.incoming && x.state != 1) -> {
                        val label = if (x.state == 0) "Pause" else "Resume"
                        addView(U.text(context, label, 11.5f, Color.WHITE).apply {
                            typeface = Fonts.face(Typeface.BOLD); gravity = Gravity.CENTER
                            background = U.round(context, if (x.state == 0) 0xFFEF5350.toInt() else 0xFF10B981.toInt(), 14)
                            setPadding(U.dp(context, 12), U.dp(context, 7), U.dp(context, 12), U.dp(context, 7))
                            setOnClickListener { if (x.state == 0) Mwc.stop(x) else if (Mwc.peer != null) Mwc.resume(x) else toast("Connect to the other phone first") }
                        }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = U.dp(context, 6) })
                    }
                    isApkDone -> {
                        addView(U.text(context, "Install", 11.5f, Color.WHITE).apply {
                            typeface = Fonts.face(Typeface.BOLD); gravity = Gravity.CENTER
                            background = U.round(context, 0xFF2563EB.toInt(), 14)
                            setPadding(U.dp(context, 12), U.dp(context, 7), U.dp(context, 12), U.dp(context, 7))
                            setOnClickListener { Opener.installApk(this@ShareActivity, f!!) }
                        }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = U.dp(context, 6) })
                    }
                    x.state == 1 -> {
                        addView(Icons.IconView(context, if (x.incoming) "download" else "send", 0xFF10B981.toInt()), LinearLayout.LayoutParams(U.dp(context, 20), U.dp(context, 20)))
                    }
                }
                Fonts.apply(this)
            }
        }
    }

    private fun help() {
        AlertDialog.Builder(this).setTitle("MWC SHARE \u2014 Xender Mode Guide").setMessage(
            "1. SEND / RECEIVE: Tap SEND on one phone to start a fast direct Wi-Fi hotspot & QR code. On the second phone tap RECEIVE to connect in 1 tap from the live Nearby Radar or scan the QR code.\n\n" +
            "2. WEB / PC CONNECT: Share files directly with any Windows PC, Mac, iPhone, or browser via drag-and-drop at the shown http:// address.\n\n" +
            "3. PHONE CLONE & DIRECT APK INSTALL: Use the top wand icon to batch-stage Photos, Videos, Music & Apps, or tap Install directly on received APKs in the Transfers tab. Saved files live in Downloads/MWC SHARE."
        ).setPositiveButton("Got it", null).show()
    }
}
