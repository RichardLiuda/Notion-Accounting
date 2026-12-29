package com.RichardLiu.notionaccounting

import android.app.Activity
import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.StringRes
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat

class QuickEntryTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            // An action stays tappable without showing a persistent "on" state.
            state = Tile.STATE_INACTIVE
            contentDescription = getString(R.string.quick_entry_tile_label)
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun { openQuickEntry() } else openQuickEntry()
    }

    private fun openQuickEntry() {
        val intent = quickEntryIntent(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val action =
            PendingIntentActivityWrapper(this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT, false)
        TileServiceCompat.startActivityAndCollapse(this, action)
    }
}

/** Call from the foreground settings action. Only the system can add the tile. */
internal fun requestQuickEntryTile(activity: Activity, result: (String) -> Unit) {
    fun report(@StringRes message: Int) {
        if (!activity.isFinishing && !activity.isDestroyed) result(activity.getString(message))
    }

    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU)
        return report(R.string.quick_entry_tile_manual)

    try {
        val manager =
            activity.getSystemService(StatusBarManager::class.java)
                ?: return report(R.string.quick_entry_tile_manual)
        manager.requestAddTileService(
            ComponentName(activity, QuickEntryTileService::class.java),
            activity.getString(R.string.quick_entry_tile_label),
            Icon.createWithResource(activity, R.drawable.ic_quick_entry),
            activity.mainExecutor,
        ) { status ->
            report(
                when (status) {
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ->
                        R.string.quick_entry_tile_added
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                        R.string.quick_entry_tile_already_added
                    StatusBarManager.TILE_ADD_REQUEST_ERROR_REQUEST_IN_PROGRESS ->
                        R.string.quick_entry_tile_pending
                    else -> R.string.quick_entry_tile_manual
                }
            )
        }
    } catch (_: RuntimeException) {
        // Some system UIs reject the request before they can deliver a result.
        report(R.string.quick_entry_tile_manual)
    }
}
