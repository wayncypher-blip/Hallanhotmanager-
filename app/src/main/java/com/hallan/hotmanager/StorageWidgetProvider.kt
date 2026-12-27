package com.hallan.hotmanager

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.os.StatFs
import android.widget.RemoteViews

/** Home-screen widget displaying internal storage usage and quick-launch shortcuts. */
class StorageWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) update(context, manager, id)
    }

    companion object {
        fun update(c: Context, manager: AppWidgetManager, widgetId: Int) {
            val rv = RemoteViews(c.packageName, R.layout.widget_storage)
            runCatching {
                val sf = StatFs(Environment.getExternalStorageDirectory().path)
                val total = sf.totalBytes.coerceAtLeast(1L)
                val free = sf.availableBytes
                val used = (total - free).coerceAtLeast(0L)
                val pct = ((used * 100L) / total).toInt().coerceIn(0, 100)
                rv.setProgressBar(R.id.widget_bar, 100, pct, false)
                rv.setTextViewText(R.id.widget_stats, "${U.size(used)} used · ${U.size(free)} free ($pct%)")
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            rv.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(c, 1, Intent(c, MainActivity::class.java), flags))
            rv.setOnClickPendingIntent(R.id.widget_btn_search, PendingIntent.getActivity(c, 2, Intent(c, SearchActivity::class.java), flags))
            rv.setOnClickPendingIntent(R.id.widget_btn_split, PendingIntent.getActivity(c, 3, Intent(c, DualPaneActivity::class.java), flags))
            rv.setOnClickPendingIntent(R.id.widget_btn_storage, PendingIntent.getActivity(c, 4, Intent(c, StorageActivity::class.java), flags))
            manager.updateAppWidget(widgetId, rv)
        }
    }
}
