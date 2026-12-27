package com.hallan.hotmanager

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import androidx.core.content.ContextCompat
import java.io.File

data class Vol(val name: String, val path: String, val removable: Boolean, val mounted: Boolean, val uuid: String? = null)

object Volumes {
    fun list(c: Context): List<Vol> {
        if (Build.VERSION.SDK_INT >= 24) {
            val sm = c.getSystemService(Context.STORAGE_SERVICE) as StorageManager
            return sm.storageVolumes.mapNotNull { v ->
                val p = if (Build.VERSION.SDK_INT >= 30) v.directory?.path
                else runCatching { v.javaClass.getMethod("getPath").invoke(v) as String }.getOrNull()
                if (p == null) null
                else Vol(if (v.isPrimary) "Internal Storage" else (v.getDescription(c) ?: "External drive"),
                    p, v.isRemovable, v.state == Environment.MEDIA_MOUNTED, v.uuid)
            }
        }
        // Android 6.0 (API 23) fallback: derive internal + removable SD/OTG mount roots from getExternalFilesDirs
        val out = mutableListOf<Vol>()
        val primary = Environment.getExternalStorageDirectory()
        out.add(Vol("Internal Storage", primary.path, false, Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED, null))
        val seen = hashSetOf(primary.path)
        ContextCompat.getExternalFilesDirs(c, null).forEachIndexed { idx, f ->
            if (f != null && idx > 0) {
                val root = f.path.substringBefore("/Android/data/").ifBlank { f.path }
                if (seen.add(root)) {
                    val mounted = runCatching { Environment.getExternalStorageState(File(root)) == Environment.MEDIA_MOUNTED }.getOrDefault(File(root).exists())
                    out.add(Vol("External Drive $idx", root, true, mounted, null))
                }
            }
        }
        return out
    }

    /** True when we can list the volume as plain files (needs all-files access). Otherwise it must go through the folder picker. */
    fun readable(v: Vol): Boolean = runCatching { java.io.File(v.path).let { it.canRead() && it.list() != null } }.getOrDefault(false)
}
