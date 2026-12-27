package com.hallan.hotmanager

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import java.io.File
import java.io.InputStream
import java.io.OutputStream

class SafItem(val uri: Uri, val docId: String, val name: String, val dir: Boolean, val size: Long, val mtime: Long, val mime: String)

/**
 * Storage Access Framework helpers: used for USB / SD volumes that Android does not let us read as plain files.
 * The user grants one folder (the drive root) once, and the permission is remembered.
 */
object Saf {
    private fun key(id: String) = "saf_$id"

    fun grantedTree(c: Context, id: String): Uri? {
        val s = U.prefs(c).getString(key(id), null) ?: return null
        val u = Uri.parse(s)
        val ok = c.contentResolver.persistedUriPermissions.any { it.uri == u && it.isReadPermission && it.isWritePermission }
        return if (ok) u else null
    }

    fun saveTree(c: Context, id: String, tree: Uri) {
        runCatching {
            c.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        U.prefs(c).edit().putString(key(id), tree.toString()).apply()
    }

    fun requestIntent(c: Context, uuid: String?): Intent {
        var i: Intent? = null
        if (Build.VERSION.SDK_INT >= 29 && uuid != null) {
            val sm = c.getSystemService(Context.STORAGE_SERVICE) as StorageManager
            i = sm.storageVolumes.firstOrNull { it.uuid == uuid }?.createOpenDocumentTreeIntent()
        }
        return (i ?: Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
    }

    fun rootDocId(tree: Uri): String = DocumentsContract.getTreeDocumentId(tree)
    fun docUri(tree: Uri, docId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)

    fun children(c: Context, tree: Uri, parentDocId: String): List<SafItem> {
        val out = ArrayList<SafItem>()
        val childUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocId)
        val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        c.contentResolver.query(childUri, cols, null, null, null)?.use { cur ->
            while (cur.moveToNext()) {
                val id = cur.getString(0) ?: continue
                val mime = cur.getString(2) ?: ""
                out.add(SafItem(docUri(tree, id), id, cur.getString(1) ?: "?", mime == Document.MIME_TYPE_DIR,
                    if (cur.isNull(3)) 0L else cur.getLong(3), if (cur.isNull(4)) 0L else cur.getLong(4), mime))
            }
        }
        return out
    }

    fun sizeOf(c: Context, tree: Uri, item: SafItem): Long =
        if (!item.dir) item.size else children(c, tree, item.docId).sumOf { sizeOf(c, tree, it) }

    private fun clean(n: String) = n.replace('/', '_').ifEmpty { "file" }

    private fun pump(i: InputStream, o: OutputStream, cb: Cb): Boolean {
        val buf = ByteArray(1 shl 20)
        while (true) {
            val n = i.read(buf); if (n < 0) return true
            o.write(buf, 0, n)
            if (!cb.onBytes(n.toLong())) return false
        }
    }

    /** USB -> phone. Returns false on failure or cancel (partial file is removed). */
    fun copyOut(c: Context, tree: Uri, item: SafItem, dest: File, cb: Cb): Boolean {
        if (item.dir) {
            if (!dest.mkdirs() && !dest.isDirectory) return false
            for (ch in children(c, tree, item.docId)) if (!copyOut(c, tree, ch, File(dest, clean(ch.name)), cb)) return false
            return true
        }
        val ok = runCatching {
            val i = c.contentResolver.openInputStream(item.uri) ?: return@runCatching false
            i.use { src -> dest.outputStream().use { o -> pump(src, o, cb) } }
        }.getOrDefault(false)
        if (!ok) dest.delete()
        return ok
    }

    /** Phone -> USB. Returns false on failure or cancel (partial file is removed). */
    fun copyIn(c: Context, tree: Uri, parentDocId: String, src: File, cb: Cb): Boolean {
        val parent = docUri(tree, parentDocId)
        val cr = c.contentResolver
        if (src.isDirectory) {
            val d = runCatching { DocumentsContract.createDocument(cr, parent, Document.MIME_TYPE_DIR, src.name) }.getOrNull() ?: return false
            val id = DocumentsContract.getDocumentId(d)
            for (ch in src.listFiles() ?: emptyArray()) if (!copyIn(c, tree, id, ch, cb)) return false
            return true
        }
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(U.ext(src.name)) ?: "application/octet-stream"
        val doc = runCatching { DocumentsContract.createDocument(cr, parent, mime, src.name) }.getOrNull() ?: return false
        val ok = runCatching {
            val o = cr.openOutputStream(doc, "w") ?: return@runCatching false
            o.use { out -> src.inputStream().use { i -> pump(i, out, cb) } }
        }.getOrDefault(false)
        if (!ok) runCatching { DocumentsContract.deleteDocument(cr, doc) }
        return ok
    }

    fun newFile(c: Context, tree: Uri, parentDocId: String, name: String, data: ByteArray = ByteArray(0)): Boolean {
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(U.ext(name)) ?: "text/plain"
        val doc = runCatching { DocumentsContract.createDocument(c.contentResolver, docUri(tree, parentDocId), mime, name) }.getOrNull() ?: return false
        if (data.isNotEmpty()) {
            runCatching { c.contentResolver.openOutputStream(doc, "w")?.use { it.write(data) } }
        }
        return true
    }

    fun newFolder(c: Context, tree: Uri, parentDocId: String, name: String): Boolean =
        runCatching { DocumentsContract.createDocument(c.contentResolver, docUri(tree, parentDocId), Document.MIME_TYPE_DIR, name) != null }.getOrDefault(false)

    fun delete(c: Context, item: SafItem): Boolean =
        runCatching { DocumentsContract.deleteDocument(c.contentResolver, item.uri) }.getOrDefault(false)

    fun rename(c: Context, item: SafItem, name: String): Boolean =
        runCatching { DocumentsContract.renameDocument(c.contentResolver, item.uri, name) != null }.getOrDefault(false)
}
