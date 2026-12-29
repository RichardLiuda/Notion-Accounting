package com.RichardLiu.notionaccounting

import android.app.Activity
import android.app.StatusBarManager
import android.content.ComponentName
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.WindowManager
import android.widget.Toast
import androidx.annotation.StringRes

class QuickEntryTileService : TileService() {
    private var active: QuickEntryDialog? = null
    private var destroyed = false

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
        if (destroyed || isLocked || active?.isShowing == true) return
        val dialog = QuickEntryDialog(application)
        active = dialog
        dialog.setOnDismissListener {
            if (active === dialog) active = null
        }
        try {
            // SystemUI supplies the temporary window token. This leaves the current task
            // resumed and does not require permission to draw over other applications.
            showDialog(dialog)
        } catch (error: RuntimeException) {
            dialog.release()
            active = null
            if (
                error !is WindowManager.BadTokenException &&
                    error !is WindowManager.InvalidDisplayException &&
                    error !is SecurityException
            )
                throw error
            Toast.makeText(applicationContext, "无法显示快捷记账，请重新点按磁贴", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onTileRemoved() {
        active?.dismiss()
        TileDraftStore(application).clear()
        super.onTileRemoved()
    }

    override fun onDestroy() {
        destroyed = true
        // A QS window cannot keep an unbound process interactive. Hand back the
        // window before Android freezes the process. User cancellation never comes here.
        active?.interruptEntry()
        active = null
        super.onDestroy()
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
