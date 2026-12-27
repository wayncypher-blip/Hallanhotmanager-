package com.hallan.hotmanager

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** One file offered for download. [open] returns a fresh stream each time it is called. */
class ShareItem(val name: String, val size: Long, val open: () -> InputStream)

/** The other phone in an MWC SHARE session: where to reach its own server. */
class Peer(val ip: String, val port: Int, val token: String, val name: String, val avatar: Int = 0) {
    val base: String get() = "http://$ip:$port/$token"
}

/**
 * Local Wi-Fi HTTP server powering MWC SHARE phone-to-phone transfers and Web/PC Connect mode.
 */
class ShareServer(
    private val items: CopyOnWriteArrayList<ShareItem>,
    private val recvDir: File,
    private val log: (String) -> Unit,
    private val onReceived: (File) -> Unit,
) {
    @Volatile var allowReceive = true
    @Volatile var deviceName = "Phone"
    @Volatile var avatarIndex = 0
    @Volatile var onHello: ((Peer) -> Unit)? = null
    @Volatile var onProgress: ((String, String, Long, Long, Boolean, Boolean) -> Unit)? = null

    val token: String = run {
        val r = SecureRandom(); val a = "abcdefghjkmnpqrstuvwxyz23456789"
        (1..6).map { a[r.nextInt(a.length)] }.joinToString("")
    }

    private var ss: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    private val fails = ConcurrentHashMap<String, Int>()

    private class Req(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>)

    private fun open(port: Int) = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(port)) }

    fun start(): Int {
        val s = try { open(8080) } catch (e: IOException) { open(0) }
        ss = s
        Thread {
            while (!s.isClosed) {
                try { val c = s.accept(); pool.execute { handle(c) } } catch (e: IOException) { break }
            }
        }.apply { isDaemon = true; start() }
        return s.localPort
    }

    fun stop() { runCatching { ss?.close() }; pool.shutdownNow() }

    private fun handle(sock: Socket) {
        sock.use {
            try {
                val ip = it.inetAddress?.hostAddress ?: ""
                if ((fails[ip] ?: 0) >= 20) return
                it.soTimeout = 60_000; it.tcpNoDelay = true
                val inp = BufferedInputStream(it.getInputStream(), 32 * 1024)
                val out = BufferedOutputStream(it.getOutputStream(), 128 * 1024)
                val req = readRequest(inp) ?: return
                route(req, inp, out, ip)
                out.flush()
            } catch (_: Exception) { }
        }
    }

    private fun readRequest(inp: InputStream): Req? {
        val sb = ByteArrayOutputStream(); var last4 = 0
        while (sb.size() < 16 * 1024) {
            val b = inp.read(); if (b < 0) return null
            sb.write(b); last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) break
        }
        if (last4 != 0x0D0A0D0A) return null
        val lines = sb.toString("ISO-8859-1").split("\r\n")
        val parts = lines[0].split(" ")
        if (parts.size < 2) return null
        val target = parts[1]; val q = target.indexOf('?')
        val rawPath = if (q >= 0) target.substring(0, q) else target
        val query = HashMap<String, String>()
        if (q >= 0) target.substring(q + 1).split("&").forEach { kv ->
            val e = kv.indexOf('=')
            if (e > 0) query[URLDecoder.decode(kv.substring(0, e), "UTF-8")] = URLDecoder.decode(kv.substring(e + 1), "UTF-8")
        }
        val headers = HashMap<String, String>()
        for (i in 1 until lines.size) {
            val c = lines[i].indexOf(':')
            if (c > 0) headers[lines[i].substring(0, c).trim().lowercase()] = lines[i].substring(c + 1).trim()
        }
        return Req(parts[0].uppercase(), URLDecoder.decode(rawPath.replace("+", "%2B"), "UTF-8"), query, headers)
    }

    private fun route(req: Req, inp: InputStream, out: OutputStream, ip: String) {
        val segs = req.path.split('/').filter { it.isNotEmpty() }
        if (segs.isEmpty() || segs[0] != token) {
            if (req.path != "/favicon.ico") fails[ip] = (fails[ip] ?: 0) + 1
            send(out, 404, "text/plain; charset=utf-8", "Not found".toByteArray()); return
        }
        fails.remove(ip)
        when {
            req.method == "GET" && segs.size == 1 -> send(out, 200, "text/html; charset=utf-8", page())
            req.method == "GET" && segs.size == 2 && segs[1] == "items" -> send(out, 200, "application/json; charset=utf-8", itemsJson())
            req.method == "GET" && segs.size == 3 && segs[1] == "f" -> download(segs[2].toIntOrNull(), out, ip)
            req.method == "GET" && segs.size == 2 && segs[1] == "zip" -> zip(out, ip)
            req.method == "POST" && segs.size == 2 && segs[1] == "up" -> upload(req, inp, out, ip)
            req.method == "GET" && segs.size == 2 && segs[1] == "have" -> have(req, out)
            req.method == "POST" && segs.size == 2 && segs[1] == "hello" -> hello(req, out, ip)
            else -> send(out, 404, "text/plain; charset=utf-8", "Not found".toByteArray())
        }
    }

    private fun hello(req: Req, out: OutputStream, ip: String) {
        val port = req.query["port"]?.toIntOrNull(); val tok = req.query["token"]
        if (port == null || tok.isNullOrEmpty() || tok.length > 32) { send(out, 404, "text/plain; charset=utf-8", "Bad hello".toByteArray()); return }
        val name = (req.query["name"] ?: "Phone").replace(Regex("[\\u0000-\\u001F]"), "").take(40)
        val peerAv = req.query["avatar"]?.toIntOrNull() ?: 0
        send(out, 200, "text/plain; charset=utf-8", "$deviceName\t$avatarIndex".toByteArray())
        onHello?.invoke(Peer(ip, port, tok, name, peerAv))
        log("$name connected")
    }

    private fun send(out: OutputStream, code: Int, type: String, body: ByteArray) {
        val reason = when (code) { 200 -> "OK"; 403 -> "Forbidden"; 409 -> "Conflict"; 404 -> "Not Found"; 411 -> "Length Required"; else -> "Error" }
        out.write("HTTP/1.1 $code $reason\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nX-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n".toByteArray())
        out.write(body)
    }

    private fun copy(i: InputStream, o: OutputStream, limit: Long = Long.MAX_VALUE): Long {
        val buf = ByteArray(128 * 1024); var total = 0L
        while (total < limit) {
            val n = i.read(buf, 0, minOf(buf.size.toLong(), limit - total).toInt())
            if (n < 0) break
            o.write(buf, 0, n); total += n
        }
        return total
    }

    private fun baseName(n: String) = n.substringAfterLast('/').substringAfterLast('\\')

    private fun download(idx: Int?, out: OutputStream, ip: String) {
        val item = idx?.let { items.getOrNull(it) }
        if (item == null) { send(out, 404, "text/plain; charset=utf-8", "Not found".toByteArray()); return }
        val base = baseName(item.name)
        val ascii = base.replace(Regex("[^\\x20-\\x7E]"), "_").replace("\"", "_")
        val star = URLEncoder.encode(base, "UTF-8").replace("+", "%20")
        val len = if (item.size >= 0) "Content-Length: ${item.size}\r\n" else ""
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n$len" +
            "Content-Disposition: attachment; filename=\"$ascii\"; filename*=UTF-8''$star\r\nConnection: close\r\n\r\n").toByteArray())
        item.open().use { copy(it, out) }
        out.flush()
        log("Sent $base to $ip")
    }

    private fun zip(out: OutputStream, ip: String) {
        val list = items.toList()
        out.write("HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\nContent-Disposition: attachment; filename=\"MWC-SHARE.zip\"\r\nConnection: close\r\n\r\n".toByteArray())
        val zos = ZipOutputStream(out)
        zos.setLevel(Deflater.BEST_SPEED)
        val used = HashSet<String>()
        list.forEachIndexed { i, item ->
            var n = item.name.replace('\\', '/').trimStart('/')
            if (!used.add(n)) { n = "${i + 1}_$n"; used.add(n) }
            zos.putNextEntry(ZipEntry(n))
            item.open().use { copy(it, zos) }
            zos.closeEntry()
        }
        zos.finish(); zos.flush()
        log("Sent ${list.size} files (ZIP) to $ip")
    }

    private fun clean(name: String): String {
        var n = baseName(name).replace(Regex("[\\u0000-\\u001F<>:\"|?*]"), "_").trim().trimStart('.')
        if (n.length > 120) n = n.take(120)
        return n.ifEmpty { "file" }
    }

    private fun unique(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val stem = name.substringBeforeLast('.', name); val ext = name.substringAfterLast('.', "")
        var i = 1
        while (f.exists()) { f = File(dir, if (ext.isEmpty()) "$stem ($i)" else "$stem ($i).$ext"); i++ }
        return f
    }

    private val cancelled = ConcurrentHashMap.newKeySet<String>()

    fun cancel(id: String) { cancelled.add(id) }

    private fun partFile(name: String, key: String) = File(recvDir, clean(name) + "." + key.filter { it.isLetterOrDigit() }.take(16) + ".part")

    private fun have(req: Req, out: OutputStream) {
        val key = req.query["key"]
        val n = if (key.isNullOrEmpty()) 0L else partFile(req.query["name"] ?: "file", key).let { if (it.isFile) it.length() else 0L }
        send(out, 200, "text/plain; charset=utf-8", n.toString().toByteArray())
    }

    private fun upload(req: Req, inp: InputStream, out: OutputStream, ip: String) {
        if (!allowReceive) { send(out, 403, "text/plain; charset=utf-8", "Receiving is turned off on this phone".toByteArray()); return }
        val len = req.headers["content-length"]?.toLongOrNull()
        if (len == null || len < 0) { send(out, 411, "text/plain; charset=utf-8", "Length required".toByteArray()); return }
        recvDir.mkdirs()
        val key = req.query["key"]?.takeIf { it.isNotEmpty() }
        val off = req.query["offset"]?.toLongOrNull() ?: 0L
        val fullSize = (req.query["total"]?.toLongOrNull() ?: (off + len)).coerceAtLeast(off + len)
        val shown = clean(req.query["name"] ?: "file")
        val dest0 = if (key == null) unique(recvDir, shown) else null
        val part = if (key != null) partFile(shown, key) else File(recvDir, dest0!!.name + ".part")
        val id = req.query["id"] ?: System.nanoTime().toString()
        cancelled.remove(id)
        if (off > 0 && (!part.isFile || part.length() != off)) { send(out, 409, "text/plain; charset=utf-8", "Offset mismatch".toByteArray()); return }
        var lastTick = 0L
        onProgress?.invoke(id, shown, off, fullSize, false, true)
        var total = off; var stopped = false
        FileOutputStream(part, off > 0).use { o ->
            val buf = ByteArray(128 * 1024); var rest = len
            while (rest > 0) {
                if (cancelled.contains(id)) { stopped = true; break }
                val n = inp.read(buf, 0, minOf(buf.size.toLong(), rest).toInt())
                if (n < 0) break
                o.write(buf, 0, n); total += n; rest -= n
                val now = System.currentTimeMillis()
                if (now - lastTick > 220) { lastTick = now; onProgress?.invoke(id, shown, total, fullSize, false, true) }
            }
        }
        if (total != off + len || stopped) {
            if (key == null) part.delete()
            cancelled.remove(id)
            onProgress?.invoke(id, shown, total, fullSize, true, false); return
        }
        val dest = dest0 ?: unique(recvDir, shown)
        if (!part.renameTo(dest)) { onProgress?.invoke(id, shown, total, fullSize, true, false); send(out, 403, "text/plain; charset=utf-8", "Could not save".toByteArray()); return }
        onProgress?.invoke(id, dest.name, fullSize, fullSize, true, true)
        send(out, 200, "text/plain; charset=utf-8", "ok".toByteArray())
        onReceived(dest)
        log("Received ${dest.name} (${U.size(dest.length())}) from $ip")
    }

    private fun jsonEsc(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "")

    private fun itemsJson(): ByteArray {
        val sb = StringBuilder("[")
        items.forEachIndexed { idx, it ->
            if (idx > 0) sb.append(',')
            val sizeText = if (it.size >= 0) U.size(it.size) else ""
            sb.append("{\"idx\":").append(idx)
                .append(",\"name\":\"").append(jsonEsc(it.name)).append('"')
                .append(",\"size\":\"").append(jsonEsc(sizeText)).append("\"}")
        }
        sb.append(']')
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun page(): ByteArray {
        return PAGE
            .replace("%%DEVICE%%", esc(deviceName))
            .replace("%%TOKEN%%", token)
            .replace("%%ALLOW_UP%%", if (allowReceive) "1" else "0")
            .toByteArray(Charsets.UTF_8)
    }

    companion object {
        fun hotspotAddress(): String? = try {
            val cands = mutableListOf<Pair<Int, String>>()
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                val n = ni.name.lowercase()
                for (a in ni.inetAddresses) {
                    if (a !is Inet4Address || !a.isSiteLocalAddress) continue
                    val ip = a.hostAddress ?: continue
                    val rank = when {
                        n.startsWith("ap") || n.startsWith("swlan") || n.startsWith("softap") -> 0
                        n.startsWith("wlan") && ip.endsWith(".1") -> 1
                        else -> 9
                    }
                    if (rank < 9) cands.add(rank to ip)
                }
            }
            cands.minByOrNull { it.first }?.second ?: localAddress()
        } catch (_: Exception) { localAddress() }

        fun localAddress(): String? = try {
            val cands = mutableListOf<Pair<Int, String>>()
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                val n = ni.name.lowercase()
                for (a in ni.inetAddresses) {
                    if (a !is Inet4Address || !a.isSiteLocalAddress) continue
                    val ip = a.hostAddress ?: continue
                    val rank = when {
                        n.startsWith("wlan") || n.startsWith("swlan") || n.startsWith("ap") || n.startsWith("wigig") -> 0
                        n.startsWith("eth") -> 1
                        n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("v4-") -> 9
                        else -> 5
                    }
                    if (rank < 9) cands.add(rank to ip)
                }
            }
            cands.minByOrNull { it.first }?.second
        } catch (_: Exception) { null }

        private const val PAGE = """<!doctype html><html><head><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1">
<title>MWC SHARE Web Connect</title><style>
:root{--bg:#0b1120;--card:#131c31;--line:#1e293b;--acc:#6366f1;--ok:#10b981;--txt:#f1f5f9;--sub:#94a3b8}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--txt);font:15px system-ui,-apple-system,sans-serif}
.wrap{max-width:740px;margin:0 auto;padding:20px 16px 48px}
.head{display:flex;align-items:center;justify-content:space-between;background:linear-gradient(135deg,#1e293b,#111827);border:1px solid var(--line);padding:16px 18px;border-radius:18px;margin-bottom:18px}
.title{font-size:20px;font-weight:700;letter-spacing:-0.02em}
.sub{font-size:12px;color:var(--ok);margin-top:3px}
.sec{font-size:11px;font-weight:700;letter-spacing:.08em;text-transform:uppercase;color:var(--sub);margin:20px 2px 10px}
.drop{display:block;text-align:center;background:var(--card);border:2px dashed #334155;border-radius:18px;padding:28px 16px;cursor:pointer;transition:.15s}
.drop.over,.drop:hover{border-color:var(--acc);background:#17223b}
.drop b{display:block;font-size:15px;margin-bottom:4px}.drop span{font-size:12px;color:var(--sub)}
input[type=file]{display:none}
.card{display:flex;align-items:center;justify-content:space-between;gap:12px;background:var(--card);border:1px solid var(--line);padding:12px 14px;border-radius:14px;margin-bottom:8px;text-decoration:none;color:var(--txt)}
.card:hover{border-color:#334155}
.name{font-size:14px;font-weight:600;word-break:break-all}.meta{font-size:12px;color:var(--sub);margin-top:2px}
.dl{background:var(--acc);color:#fff;padding:7px 12px;border-radius:10px;font-size:12px;font-weight:600;white-space:nowrap}
.zip{display:block;text-align:center;background:var(--acc);color:#fff;text-decoration:none;padding:13px;border-radius:14px;margin-top:10px;font-weight:700}
.barwrap{height:6px;background:#1e293b;border-radius:4px;overflow:hidden;margin-top:6px}.bar{height:100%;background:var(--ok);width:0%}
.empty{background:var(--card);border:1px solid var(--line);padding:20px;border-radius:14px;color:var(--sub);font-size:13px;text-align:center}
</style></head><body><div class=wrap>
<div class=head><div><div class=title>MWC SHARE Web Connect</div><div class=sub>Connected to %%DEVICE%%</div></div><div id=cnt style="font-size:12px;color:#94a3b8"></div></div>
<div id=upbox></div>
<div class=sec>Shared From Phone</div>
<div id=list><div class=empty>Loading shared files...</div></div>
</div>
<script>
function escHtml(s){return String(s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;').replace(/'/g,'&#39;');}var tok='%%TOKEN%%',allow='%%ALLOW_UP%%'==='1';
if(allow){
 document.getElementById('upbox').innerHTML='<div class=sec>Send Files To Phone</div><label id=drop class=drop><input id=pick type=file multiple><b>Drop files here or tap to choose</b><span>High-speed direct Wi-Fi upload into Downloads/MWC SHARE</span></label><div id=up></div>';
 var pick=document.getElementById('pick'),drop=document.getElementById('drop'),up=document.getElementById('up');
 function sendFiles(files){
  Array.prototype.forEach.call(files,function(f){
   var row=document.createElement('div');row.className='card';row.style.display='block';
   var nm=document.createElement('div');nm.className='name';nm.textContent=f.name;var mt=document.createElement('div');mt.className='meta';mt.textContent='Waiting...';var bw=document.createElement('div');bw.className='barwrap';var br=document.createElement('div');br.className='bar';bw.appendChild(br);row.appendChild(nm);row.appendChild(mt);row.appendChild(bw);
   up.prepend(row);
   var meta=row.querySelector('.meta'),bar=row.querySelector('.bar'),t0=Date.now();
   var x=new XMLHttpRequest();
   x.open('POST','/'+tok+'/up?name='+encodeURIComponent(f.name));
   x.upload.onprogress=function(e){if(e.lengthComputable){var p=Math.round(e.loaded*100/e.total),dt=(Date.now()-t0)/1000,sp=dt>0.3?(e.loaded/1048576/dt).toFixed(1)+' MB/s':'';meta.textContent=p+'% '+sp;bar.style.width=p+'%';}};
   x.onload=function(){meta.textContent=x.status===200?'Sent to phone':'Failed ('+x.status+')';bar.style.width=x.status===200?'100%':'0%';};
   x.onerror=function(){meta.textContent='Transfer failed';};
   x.send(f);
  });
 }
 pick.onchange=function(){sendFiles(pick.files);pick.value='';};
 drop.ondragover=function(e){e.preventDefault();drop.classList.add('over');};
 drop.ondragleave=function(){drop.classList.remove('over');};
 drop.ondrop=function(e){e.preventDefault();drop.classList.remove('over');sendFiles(e.dataTransfer.files);};
}
function load(){
 fetch('/'+tok+'/items').then(function(r){return r.json();}).then(function(arr){
  document.getElementById('cnt').textContent=arr.length+' file(s)';
  var box=document.getElementById('list');
  if(!arr.length){box.innerHTML='<div class=empty>Select files on the phone to share them with this browser.</div>';return;}
  var html=arr.map(function(it){
   return '<a class=card href="/'+tok+'/f/'+it.idx+'"><div><div class=name>'+escHtml(it.name)+'</div><div class=meta>'+it.size+'</div></div><span class=dl>Download</span></a>';
  }).join('');
  if(arr.length>1)html+='<a class=zip href="/'+tok+'/zip">Download All ('+arr.length+' files) as ZIP</a>';
  box.innerHTML=html;
 }).catch(function(){});
}
load();setInterval(load,2500);
</script></body></html>"""
    }
}
