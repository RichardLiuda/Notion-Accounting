package com.RichardLiu.notionaccounting

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Choreographer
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
    // The display clock stays on the UI thread. If a draw spans multiple refreshes,
    // keep the newest timestamp, never a backlog of frames or touch latency.
    private val clock = Choreographer.getInstance()
    private var ticking = false
    private var dirty = false
    private var latest = 0.0
    private var samples = 0
    private val sample =
        object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!ticking || closed || surface == null) return
                samples++
                latest = frameTimeNanos * 1e-9
                clock.postFrameCallback(this)
            }
        }
    private var attached = false

    fun start(create: () -> Long) {
        val queued = System.nanoTime()
        queue.post {
            if (closed) return@post
            val began = System.nanoTime()
            native = create()
            scene.trace.surface(if (native == 0L) "createFailed" else "create", queued, began)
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
        clock.removeFrameCallback(sample)
        queue.post {
            scene.trace.finish("closed")
            if (native != 0L) {
                if (attached) scene.onDetachSurface(native)
                destroy(native)
            }
            native = 0
        }
    }

    override fun onAttachSurface(handle: Long, value: Surface, w: Int, h: Int) {
        surface = value
        val queued = System.nanoTime()
        submit {
            if (surface === value && value.isValid) {
                val began = System.nanoTime()
                scene.onAttachSurface(it, value, w, h)
                scene.trace.surface("attach", queued, began)
                attached = true
            }
        }
    }

    override fun onResizeSurface(handle: Long, w: Int, h: Int) {
        submit { if (attached && surface?.isValid == true) scene.onResizeSurface(it, w, h) }
    }

    override fun onDetachSurface(handle: Long) {
        surface = null
        clock.removeFrameCallback(sample)
        dirty = false
        latest = 0.0
        if (closed) return
        // A surface can disappear without first losing focus. Drop any uncommitted gesture
        // before native detachment so a late completion cannot become a second navigation.
        scene.invalidateBack()
        // SurfaceHolder requires us to finish using the window before the callback returns.
        // Any queued draws will now skip this surface.
        val stopped = CountDownLatch(1)
        val queued = System.nanoTime()
        queue.post {
            val began = System.nanoTime()
            try {
                scene.trace.finish("detached")
                if (attached && native != 0L) scene.onDetachSurface(native)
                attached = false
            } finally {
                stopped.countDown()
                scene.trace.surface("detach", queued, began)
            }
        }
        stopped.await()
    }

    override fun onTick(handle: Long, seconds: Double): Boolean {
        if (closed || surface == null) return false
        if (ticking) {
            dirty = true
            latest = seconds
        } else {
            draw(seconds)
        }
        return false
    }

    private fun draw(seconds: Double) {
        ticking = true
        dirty = false
        latest = seconds
        samples = 0
        clock.postFrameCallback(sample)
        val queued = System.nanoTime()
        queue.post {
            val further =
                !closed &&
                    native != 0L &&
                    attached &&
                    surface?.isValid == true &&
                    scene.drawFrame(native, seconds, queued)
            val nav = scene.trace.renderingId
            val seq = scene.trace.sequenceInWindow
            val posted = System.nanoTime()
            ui.post {
                clock.removeFrameCallback(sample)
                scene.trace.feedback(nav, seq, posted, samples, dirty)
                ticking = false
                if (!closed && surface != null && (dirty || further)) {
                    // A refresh already elapsed while the GPU was busy. Draw immediately
                    // with that timestamp instead of waiting another full interval.
                    if (latest > seconds) draw(latest) else requestFrame()
                }
            }
        }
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

    // UiUi expands one MotionEvent into a sequence of historical and current contacts.
    // Post that entire sequence as one unit so the renderer cannot draw halfway through it.
    private var touches: MutableList<(Long) -> Unit>? = null

    fun batchTouches(dispatch: () -> Boolean): Boolean {
        val batch = mutableListOf<(Long) -> Unit>()
        touches = batch
        return try {
            dispatch()
        } finally {
            touches = null
            if (batch.isNotEmpty()) submit { handle -> batch.forEach { it(handle) } }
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
        // Never log coordinates or flood the queue with historical drag samples.
        val queued = if (phase == 1) 0L else System.nanoTime()
        val send: (Long) -> Unit = {
            val began = if (queued != 0L) System.nanoTime() else 0L
            scene.onPointerEvent(it, phase, id, kind, x, y, pressure, buttons, modifiers, time)
            if (queued != 0L) scene.trace.pointer(phase, queued, began)
        }
        touches?.add(send) ?: submit(send)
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
