package com.matrushko.motoscreen

import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat

class MotoQuickTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTileState()
    }

    override fun onClick() {
        super.onClick()
        if (MotoState.isRunning) {
            val stopIntent = Intent(this, MotoKeepAwakeService::class.java).apply {
                action = MotoKeepAwakeService.ACTION_STOP
            }
            startService(stopIntent)
        } else {
            val startIntent = Intent(this, MotoKeepAwakeService::class.java).apply {
                action = MotoKeepAwakeService.ACTION_START
            }
            ContextCompat.startForegroundService(this, startIntent)
        }
        syncTileState()
    }

    private fun syncTileState() {
        val tile = qsTile ?: return
        val active = MotoState.isRunning
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (active) MotoState.currentBrightness.label else "Apagado"
        }
        tile.updateTile()
    }
}
