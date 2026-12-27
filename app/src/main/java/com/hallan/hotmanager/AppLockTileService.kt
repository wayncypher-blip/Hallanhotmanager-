package com.hallan.hotmanager

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi

@RequiresApi(Build.VERSION_CODES.N)
class AppLockTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        if (!AppLockStore.hasSecret(this)) {
            val i = Intent(this, AppLockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching {
                if (Build.VERSION.SDK_INT >= 34) {
                    val pi = PendingIntent.getActivity(this, 710, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                    startActivityAndCollapse(pi)
                } else {
                    @Suppress("DEPRECATION")
                    startActivityAndCollapse(i)
                }
            }
            return
        }
        val currentlyOn = AppLockStore.isEnabled(this)
        AppLockStore.setEnabled(this, !currentlyOn)
        syncTile()
    }

    private fun syncTile() {
        val t = qsTile ?: return
        val hasSecret = AppLockStore.hasSecret(this)
        val active = hasSecret && AppLockStore.isEnabled(this)
        t.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = if (active) "APPLock On" else if (hasSecret) "APPLock Off" else "Setup APPLock"
        t.updateTile()
    }
}
