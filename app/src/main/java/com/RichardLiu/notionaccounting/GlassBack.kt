package com.RichardLiu.notionaccounting

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback

/**
 * The platform decides whether a gesture completed. UiUi owns the interactive transition, so only
 * its completion (or an explicit rejection) may change the ledger's navigation stack. All state
 * here belongs to the main thread.
 */
internal class GlassBack(
    private val current: () -> Layer?,
    private val send: (phase: Int, progress: Float, edge: Int) -> Unit,
    private val navigate: () -> Unit,
) : OnBackPressedCallback(false) {
    companion object {
        // Keep in sync with the renderer's predictiveBack JNI method.
        const val START = 0
        const val PROGRESS = 1
        const val CANCEL = 2
        const val COMMIT = 3
    }

    data class Layer(
        val surface: Long,
        val field: String?,
        val preview: Boolean,
        val checkNativeMenu: Boolean,
    )

    private class Gesture(var source: Layer?, val edge: Int) {
        val preview: Boolean
            get() =
                source?.preview == true &&
                    (edge == BackEventCompat.EDGE_LEFT || edge == BackEventCompat.EDGE_RIGHT)
    }

    private var tracking: Gesture? = null
    private var settling: Gesture? = null

    override fun handleOnBackStarted(backEvent: BackEventCompat) {
        handleOnBackCancelled()
        val gesture = Gesture(if (settling == null) current() else null, backEvent.swipeEdge)
        tracking = gesture
        if (gesture.preview) send(START, backEvent.progress, gesture.edge)
    }

    override fun handleOnBackProgressed(backEvent: BackEventCompat) {
        val gesture = tracking ?: return
        if (gesture.preview) send(PROGRESS, backEvent.progress, gesture.edge)
    }

    // Do not reinterpret a late completion as a hardware Back press on a different layer.
    fun invalidate() {
        val gesture = tracking ?: return
        if (gesture.preview) send(CANCEL, 0f, gesture.edge)
        gesture.source = null
    }

    fun refresh(enabled: Boolean) {
        if (tracking != null && tracking?.source != current()) invalidate()
        if (settling != null && settling?.source != current()) settling?.source = null
        isEnabled = enabled
    }

    override fun handleOnBackCancelled() {
        invalidate()
        tracking = null
    }

    override fun handleOnBackPressed() {
        val gesture = tracking
        tracking = null
        if (settling != null) return
        val layer = current()
        if (gesture != null && gesture.source != layer) {
            if (gesture.preview) send(CANCEL, 0f, gesture.edge)
            return
        }
        if (layer == null) return
        // UiUi's history menu and command submenus can consume even a physical Back key.
        if (gesture?.preview == true || layer.checkNativeMenu) {
            settling = gesture ?: Gesture(layer, BackEventCompat.EDGE_LEFT)
            send(COMMIT, 0f, gesture?.edge ?: BackEventCompat.EDGE_LEFT)
        } else navigate()
    }

    /** Dismissing a native menu consumes the gesture without popping a page. */
    fun finished(pop: Boolean) {
        val gesture = settling ?: return
        settling = null
        if (pop && gesture.source != null && gesture.source == current()) navigate()
    }
}
