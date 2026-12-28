package com.RichardLiu.notionaccounting

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Surface
import java.util.concurrent.CountDownLatch
import me.ktiays.uiui.UiUiHostView

/**
 * The Android Window, Choreographer, keystore, IME and accessibility provider stay on the main
 * thread. A single render Looper owns the entire UiUi scene, including Typeset objects, surface
 * configuration and Vulkan pipeline compilation. No input event ever waits for a GPU fence.
 */
internal class RenderLoop(
    private val scene: GlassBridge,
    private val requestFrame: () -> Unit,
) : UiUiHostView.HostDelegate {
    private companion object {
        // Activity recreation can overlap destruction of the previous Vulkan device. Keep
        // teardown and the next surface attachment on one FIFO, without retaining an Activity.
        val queue = Handler(HandlerThread("Notion.UiUi").apply { start() }.looper)
    }

    private val ui = Handler(Looper.getMainLooper())
    private var native = 0L
    @Volatile private var closed = false
    @Volatile private var surface: Surface? = null
    // A long frame cannot accumulate a queue of old display timestamps.
    private var ticking = false
    private var dirty = false
    private var attached = false

    fun start(create: () -> Long) {
        queue.post {
            if (closed) return@post
            native = create()
            if (native == 0L) scene.onSurfaceFailure()
        }
    }

    fun submit(work: (Long) -> Unit) {
        if (!closed) queue.post { if (!closed && native != 0L) work(native) }
    }

    fun close(destroy: (Long) -> Unit) {
        if (closed) return
        closed = true
        surface = null
        queue.post {
            if (native != 0L) {
                if (attached) scene.onDetachSurface(native)
                destroy(native)
            }
            native = 0
        }
    }

    override fun onAttachSurface(handle: Long, value: Surface, w: Int, h: Int) {
        surface = value
        submit {
            if (surface === value && value.isValid) {
                scene.onAttachSurface(it, value, w, h)
                attached = true
            }
        }
    }

    override fun onResizeSurface(handle: Long, w: Int, h: Int) {
        submit { if (attached && surface?.isValid == true) scene.onResizeSurface(it, w, h) }
    }

    override fun onDetachSurface(handle: Long) {
        surface = null
        if (closed) return
        // SurfaceHolder requires us to finish using the window before the callback returns.
        // Any queued draws will now skip this surface.
        val stopped = CountDownLatch(1)
        queue.post {
            try {
                if (attached && native != 0L) scene.onDetachSurface(native)
                attached = false
            } finally {
                stopped.countDown()
            }
        }
        stopped.await()
    }

    override fun onTick(handle: Long, seconds: Double): Boolean {
        if (closed || surface == null) return false
        if (ticking) {
            dirty = true
            return false
        }
        ticking = true
        queue.post {
            val further =
                !closed &&
                    native != 0L &&
                    attached &&
                    surface?.isValid == true &&
                    scene.onTick(native, seconds)
            ui.post {
                ticking = false
                if (!closed && (dirty || further)) {
                    dirty = false
                    requestFrame()
                }
            }
        }
        return false
    }

    override fun onUpdateEnvironment(
        handle: Long,
        density: Double,
        dark: Boolean,
        rtl: Boolean,
        top: Double,
        left: Double,
        bottom: Double,
        right: Double,
        radius: Double,
    ) {
        val inset = maxOf(bottom, scene.keyboardInset() / density)
        submit {
            scene.onUpdateEnvironment(it, density, dark, rtl, top, left, inset, right, radius)
        }
    }

    override fun onPointerEvent(
        handle: Long,
        phase: Int,
        id: Int,
        kind: Int,
        x: Double,
        y: Double,
        pressure: Double,
        buttons: Int,
        modifiers: Int,
        time: Double,
    ) {
        submit {
            scene.onPointerEvent(it, phase, id, kind, x, y, pressure, buttons, modifiers, time)
        }
    }

    override fun onHoverEvent(
        handle: Long,
        x: Double,
        y: Double,
        exited: Boolean,
        modifiers: Int,
        time: Double,
    ) {
        submit { scene.onHoverEvent(it, x, y, exited, modifiers, time) }
    }

    override fun onScrollWheelEvent(
        handle: Long,
        x: Double,
        y: Double,
        dx: Double,
        dy: Double,
        modifiers: Int,
        time: Double,
    ) {
        submit { scene.onScrollWheelEvent(it, x, y, dx, dy, modifiers, time) }
    }

    override fun onStatusBarStyleChanged(style: Int) {
        ui.post { if (!closed) scene.onStatusBarStyleChanged(style) }
    }

    override fun onHomeIndicatorAutoHiddenChanged(hidden: Boolean) {
        ui.post { if (!closed) scene.onHomeIndicatorAutoHiddenChanged(hidden) }
    }
}
