package com.RichardLiu.notionaccounting

import accounting.ui.LedgerTheme
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Outline
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentDialog
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * A system-scoped Quick Settings window. No Activity, task, overlay permission or foreground
 * service.
 */
internal class QuickEntryDialog(private val app: Application) :
    ComponentDialog(app, R.style.Theme_NotionAccounting_QuickEntry), ViewModelStoreOwner {

    override val viewModelStore = ViewModelStore()
    private val drafts = TileDraftStore(app)
    private val model by lazy {
        val factory = ViewModelProvider.AndroidViewModelFactory.getInstance(app)
        ViewModelProvider(this, factory)[LedgerWindow::class.java].model
    }
    private val entry by lazy {
        TileEntry(model.session, ::cancel, drafts) { message ->
            if (isShowing) {
                Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
                dismiss()
            }
        }
    }
    private var glass: GlassBridge? = null
    private var sizing: Job? = null
    private var released = false
    private var listening = false
    private val windowEvents =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_CONFIGURATION_CHANGED -> resize()
                    Intent.ACTION_SCREEN_OFF -> interruptEntry()
                    Intent.ACTION_CLOSE_SYSTEM_DIALOGS ->
                        if (intent.getStringExtra("reason") in listOf("homekey", "recentapps"))
                            interruptEntry()
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setCanceledOnTouchOutside(true)
        val popup = requireNotNull(window)
        popup.setTitle("NotionAccountingQuickEntry")
        popup.setGravity(Gravity.CENTER)
        popup.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        )
        popup.decorView.apply {
            setViewTreeViewModelStoreOwner(this@QuickEntryDialog)
            outlineProvider =
                object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(
                            0,
                            0,
                            view.width,
                            view.height,
                            32f * resources.displayMetrics.density,
                        )
                    }
                }
            clipToOutline = true
        }
        if (model.useGlass) {
            val bridge =
                GlassBridge(popup, this, model, GlassPresenter(model, entry), ::showCompose)
            glass = bridge
            setContentView(bridge.container)
            bridge.start()
        } else showCompose()
        sizing = lifecycleScope.launch {
            snapshotFlow { model.session.book?.activeAccounts?.size }.collect { resize() }
        }
    }

    private fun showCompose() {
        if (released) return
        // A surface failure on this particular window must not change the user's preference.
        glass?.close()
        glass = null
        setContentView(
            ComposeView(context).apply {
                setContent {
                    LedgerTheme(model.session, android = true) { ComposeTile(model.session, entry) }
                }
            }
        )
    }

    override fun onStart() {
        super.onStart()
        resize()
        ContextCompat.registerReceiver(
            app,
            windowEvents,
            IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS)
                addAction(Intent.ACTION_CONFIGURATION_CHANGED)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        listening = true
    }

    private fun resize() {
        if (released) return
        val config = context.resources.configuration
        val density = context.resources.displayMetrics.density
        val accounts = model.session.book?.activeAccounts?.size ?: 1
        val width = minOf(380, config.screenWidthDp - 28)
        val height = minOf(600 + (if (accounts > 1) 54 else 0), config.screenHeightDp - 48)
        window?.setLayout(
            (width.coerceAtLeast(1) * density).roundToInt(),
            (height.coerceAtLeast(1) * density).roundToInt(),
        )
    }

    override fun cancel() {
        if (!released && !model.session.saving) super.cancel()
    }

    fun interruptEntry() {
        if (released || !isShowing) return
        entry.interrupt(drafts)
        dismiss()
    }

    override fun onStop() {
        release()
        super.onStop()
    }

    fun release() {
        if (released) return
        released = true
        // A rejected system window token can bypass the normal onStop callback.
        sizing?.cancel()
        sizing = null
        if (listening) app.unregisterReceiver(windowEvents)
        glass?.close()
        glass = null
        viewModelStore.clear()
    }
}
