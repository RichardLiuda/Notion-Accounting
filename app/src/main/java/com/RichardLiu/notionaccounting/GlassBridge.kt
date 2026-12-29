package com.RichardLiu.notionaccounting

import accounting.ui.Symbol
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.*
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import androidx.core.view.*
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import me.ktiays.uiui.UiUiHostView

/**
 * One UiUi WindowScene per Android window. Android views live on the main thread and UiUi on the
 * renderer.
 */
internal class GlassBridge(
    private val activity: MainActivity,
    private val model: MobileModel,
) : UiUiHostView.HostDelegate {
    companion object {
        private val available by lazy {
            try {
                System.loadLibrary("notion_ui")
                true
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        }
    }

    val container = FrameLayout(activity)
    val trace = GlassTrace()
    private val loop = RenderLoop(this, ::redraw)
    private val wakePosted = AtomicBoolean()
    // Render looper only. Save once when the first animation is idle.
    private var pendingCache: File? = null

    private fun redraw() {
        if (!closed) host.scheduleFrame()
    }

    private val host =
        object : UiUiHostView(activity, loop) {
            override fun scheduleFrame() {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    if (!closed) super.scheduleFrame()
                } else if (!closed && wakePosted.compareAndSet(false, true)) {
                    main.post {
                        wakePosted.set(false)
                        redraw()
                    }
                }
            }

            // Keep event handling and accessibility in UiUi. Batch only the dispatch boundary.
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                trace.touch(event)
                if (event.historySize == 0 && event.pointerCount == 1)
                    return super.dispatchTouchEvent(event)
                return loop.batchTouches { super.dispatchTouchEvent(event) }
            }

            override fun setDrawsPointer(draws: Boolean) {
                main.post { if (!closed) super.setDrawsPointer(draws) }
            }

            override fun performUiUiHaptic(kind: Int, intensity: Double) {
                main.post { if (!closed) super.performUiUiHaptic(kind, intensity) }
            }

            override fun dispatchHoverEvent(event: MotionEvent) =
                accessibility.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

            override fun dispatchKeyEvent(event: KeyEvent) =
                accessibility.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)

            override fun onFocusChanged(gain: Boolean, direction: Int, previous: Rect?) {
                super.onFocusChanged(gain, direction, previous)
                if (started) accessibility.onFocusChanged(gain, direction, previous)
            }

            override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
                super.onWindowFocusChanged(hasWindowFocus)
                if (hasWindowFocus && started && pendingAmountKey != null) scheduleFrame()
            }
        }

    private val accessibility: GlassAccessibility = GlassAccessibility(host, this)
    private val editor = GlassInput(container, this)
    private val main = Handler(Looper.getMainLooper())
    private val scheduled = AtomicBoolean()
    private var started = false
    @Volatile private var closed = false
    @Volatile private var focusedKey = ""
    @Volatile private var pendingAmountKey: String? = null
    private var visibleNodes: Array<Array<String>> = emptyArray()
    private var fieldBounds: Pair<String, Rect>? = null
    private var lastRead = 0.0
    // Only the render thread mutates this id. It travels with each hit-test snapshot.
    private var renderSurface = 0L
    private val appAccessibility = activity.getSystemService(AccessibilityManager::class.java)

    fun keyboardInset() = imeBottom

    private var imeBottom = 0
    private var darkMode = false
    private var barStyle = 0
    private var appliedBarLight: Boolean? = null
    private var sent: SceneFrame? = null

    // Actions are rebound on each model update. Only the visible rows and appearance cross JNI.
    private class SceneFrame(
        val surfaceId: Long,
        val rows: Array<Array<String>>,
        val dark: Boolean,
        val fontScale: Float,
        val reduced: Boolean,
        val contrast: Boolean,
    ) {
        fun matches(other: SceneFrame?) =
            other != null &&
                surfaceId == other.surfaceId &&
                dark == other.dark &&
                fontScale == other.fontScale &&
                reduced == other.reduced &&
                contrast == other.contrast &&
                rows.contentDeepEquals(other.rows)
    }

    private var rendering = false
    @Volatile
    var page: GlassPage? = null
        private set

    private val back =
        object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                val now = System.nanoTime()
                navigateBack()
                trace.action("back", now, now, true)
            }
        }
    private val observer = SnapshotStateObserver { action ->
        main.post { if (!closed) action() }
    }
    private val apply = Runnable {
        scheduled.set(false)
        Snapshot.sendApplyNotifications()
    }
    private val writes = Snapshot.registerGlobalWriteObserver {
        if (!closed && scheduled.compareAndSet(false, true)) main.post(apply)
    }
    private var drawPending = false
    private var scheduledAt = 0L
    private val changed: (Any) -> Unit = {
        if (!drawPending && !closed) {
            drawPending = true
            scheduledAt = System.nanoTime()
            host.postOnAnimation {
                drawPending = false
                if (!closed) render()
            }
        }
    }

    fun start() {
        if (!available) {
            onSurfaceFailure()
            return
        }
        loop.start {
            val handle = create(host)
            if (handle != 0L) {
                val start = System.nanoTime()
                val file = File(activity.codeCacheDir, "uiui-vulkan-v1.bin")
                val seed = GlassPipelineCache.read(file)
                val loaded = seed != null && restorePipelines(handle, seed)
                if (!loaded) pendingCache = file
                Log.i(GlassTrace.TAG, "stage=pipelines loaded=$loaded durationUs=${(System.nanoTime() - start) / 1000}")
            }
            handle
        }
        started = true
        activity.onBackPressedDispatcher.addCallback(activity, back)
        ViewCompat.setAccessibilityDelegate(host, accessibility)
        // Avoid the platform applying a 12% focus tint to the entire surface after IME dismissal.
        host.defaultFocusHighlightEnabled = false
        host.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        ViewCompat.setOnApplyWindowInsetsListener(container) { _, insets ->
            val bottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            if (bottom != imeBottom) {
                val showing = imeBottom > 0
                imeBottom = bottom
                if (bottom == 0 && showing) editor.end(false)
                host.pushEnvironment()
                host.scheduleFrame()
            }
            insets
        }
        // The delegate owns the actual native pointer on its own thread.
        host.nativeHandle = 1L
        observer.start()
        render()
        container.addView(host, 0, FrameLayout.LayoutParams(-1, -1))
    }

    fun resume() {
        if (!started) return
        host.pushEnvironment()
        host.requestApplyInsets()
        appliedBarLight = null
        render()
    }

    fun close() {
        closed = true
        started = false
        writes.dispose()
        observer.stop()
        observer.clear()
        main.removeCallbacksAndMessages(null)
        editor.end(false)
        back.remove()
        host.nativeHandle = 0
        loop.close(::destroy)
        visibleNodes = emptyArray()
        sent = null
        page = null
    }

    fun trimMemory() {
        loop.submit(::trim)
    }

    private fun render() {
        if (closed || !started || rendering) return
        rendering = true
        val begin = System.nanoTime()
        val queuedAt = scheduledAt
        scheduledAt = 0L
        try {
            observer.observeReads(this, changed) {
                val presenter = model.presenter
                val current = presenter.render()
                val modeled = System.nanoTime()
                val rows = presenter.frame(current)
                val encoded = System.nanoTime()
                val systemDark =
                    (activity.resources.configuration.uiMode and
                        Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
                darkMode = presenter.dark(systemDark)
                val fontScale = activity.resources.configuration.fontScale
                val reduced =
                    Settings.Global.getFloat(
                        activity.contentResolver,
                        Settings.Global.ANIMATOR_DURATION_SCALE,
                        1f,
                    ) == 0f
                val contrast =
                    Settings.Secure.getInt(
                        activity.contentResolver,
                        "high_text_contrast_enabled",
                        0,
                    ) > 0
                if (
                    current.route != page?.route ||
                        editor.key?.let { it !in current.inputs } == true
                )
                    editor.end()
                val surfaceId = current.surfaceId
                if (surfaceId != page?.surfaceId) visibleNodes = emptyArray()
                page = current
                pendingAmountKey =
                    if (current.route == "quick" && !current.overlayVisible && model.session.quick.focusAmount)
                        current.rows.firstOrNull {
                            it[0] == "input" && "amount" in it[7] && it[1] in current.inputs
                        }?.get(1)
                    else null
                if (pendingAmountKey != null) host.scheduleFrame()
                updateBack()
                val secure =
                    current.route.startsWith("connect/") ||
                        current.rows.any { it[0] == "input" && "secure" in it[7] }
                val flag = WindowManager.LayoutParams.FLAG_SECURE
                if (secure != (activity.window.attributes.flags and flag != 0))
                    activity.window.setFlags(if (secure) flag else 0, flag)
                systemBars()
                val next = SceneFrame(surfaceId, rows, darkMode, fontScale, reduced, contrast)
                val same = next.matches(sent)
                val visit =
                    trace.prepare(
                        current,
                        if (current.overlayVisible) "overlay"
                        else presenter.flags(current).substringBefore(','),
                        model.stack.size,
                        model.tab,
                        rows.size - 1,
                        host.display?.refreshRate ?: 60f,
                        queuedAt,
                        begin,
                        modeled,
                        encoded,
                        reduced,
                        same,
                    )
                if (same) return@observeReads
                if (Build.VERSION.SDK_INT >= 35 && sent?.reduced != reduced) {
                    host.requestedFrameRate =
                        if (reduced) View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
                        else View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
                }
                sent = next
                val queued = System.nanoTime()
                loop.submit {
                    val startedAt = System.nanoTime()
                    update(it, rows, next.dark, fontScale, reduced, contrast)
                    renderSurface = surfaceId
                    trace.applied(visit, queued, startedAt)
                }
                host.scheduleFrame()
                accessibility.changed()
            }
            // The first write to a state object created during a render is observable only after
            // this boundary. This host has no Compose Recomposer to publish it on our behalf.
            Snapshot.notifyObjectsInitialized()
        } finally {
            rendering = false
        }
    }

    private fun updateBack() {
        back.isEnabled =
            editor.key != null ||
                model.modal != null ||
                model.stack.isNotEmpty() ||
                page?.back != null ||
                model.tab != 0
    }

    private fun navigateBack() {
        if (
            model.session.saving ||
                model.session.busy && page?.route?.startsWith("connect/") == true
        )
            return
        if (editor.key != null) {
            editor.end()
            return
        }
        val intercept = page?.back
        when {
            intercept != null -> intercept()
            model.modal != null || model.stack.isNotEmpty() -> model.close()
            model.tab != 0 -> model.select(0)
        }
    }

    fun onEvent(key: String, value: String, x: Float, y: Float, w: Float, h: Float) {
        val original = page ?: return
        val posted = System.nanoTime()
        main.post {
            if (
                !started ||
                    closed ||
                    original.surfaceId != page?.surfaceId ||
                    original.title != page?.title
            ) {
                trace.action("stale", posted, System.nanoTime(), false)
                return@post
            }
            if (key == "back") editor.end()
            dispatch(
                key,
                value,
                Rect(x.toInt(), y.toInt(), (x + w).toInt(), (y + h).toInt()),
                posted,
            )
        }
    }

    fun dispatch(
        key: String,
        value: String,
        bounds: Rect,
        posted: Long = System.nanoTime(),
    ): Boolean {
        val begin = System.nanoTime()
        val kind =
            when (key) {
                "tab" -> "tab"
                "back" -> "back"
                else -> if (page?.inputs?.containsKey(key) == true) "focus" else "action"
            }
        val accepted = handleEvent(key, value, bounds)
        val targetTab = if (key == "tab") value.toIntOrNull()?.takeIf { it in 0..3 } else null
        trace.action(kind, posted, begin, accepted, targetTab)
        return accepted
    }

    private fun handleEvent(key: String, value: String, bounds: Rect): Boolean {
        if (closed || !started) return false
        val current = page ?: return false
        when (key) {
            "back" -> {
                if (value.isEmpty()) navigateBack()
                else if (!current.popHistory(value)) return false
            }
            "tab" -> {
                editor.end()
                if (model.modal == null) model.select(value.toIntOrNull() ?: return false)
            }
            in current.inputs -> {
                val row = current.rows.firstOrNull { it[1] == key } ?: return false
                editor.show(row, current.inputs.getValue(key), darkMode, bounds)
                // Focus and IME geometry go directly to UiUi, without rebuilding the page.
                return true
            }
            else -> {
                val action = current.events[key] ?: return false
                editor.end()
                guarded { action(value) }
            }
        }
        changed(this)
        return true
    }

    private inline fun guarded(action: () -> Unit) {
        try {
            action()
        } catch (e: IllegalArgumentException) {
            val message =
                e.message?.takeIf { msg ->
                    msg.length < 120 && msg.any { it in '一'..'龥' }
                } ?: "请检查填写的内容"
            model.session.notifyUser(message)
        }
    }

    fun change(key: String, value: String) {
        val action = page?.events?.get(key) ?: return
        guarded { action(value) }
        changed(this)
    }

    fun editFocus(key: String) {
        if (!started || closed) return
        focusedKey = key
        fieldBounds = null
        loop.submit { focus(it, key) }
        updateBack()
        host.scheduleFrame()
        accessibility.changed()
    }

    fun inputBounds(key: String): Rect? {
        return fieldBounds?.takeIf { it.first == key }?.second
    }

    fun inspection() = visibleNodes

    fun editing(key: String) = key == editor.key

    fun scrollByPage(forward: Boolean): Boolean {
        if (!started) return false
        loop.submit { scroll(it, forward) }
        host.scheduleFrame()
        return true
    }

    fun glyph(name: String): String =
        Symbol.entries.find { it.name.equals(name, true) }?.path.orEmpty()

    fun onSurfaceFailure() {
        main.post { if (!closed) activity.rendererFailed() }
    }

    override fun onTick(nativeHandle: Long, frameTimeSeconds: Double): Boolean =
        drawFrame(nativeHandle, frameTimeSeconds, System.nanoTime())

    fun drawFrame(nativeHandle: Long, frameTimeSeconds: Double, queued: Long): Boolean {
        val surfaceId = renderSurface
        val startedAt = System.nanoTime()
        val ongoing = tick(nativeHandle, frameTimeSeconds, trace.nativeFrame)
        val ticked = System.nanoTime()
        val request = pendingAmountKey
        val id = request ?: focusedKey
        val geometry = if (id.isNotEmpty()) textRect(nativeHandle, id) else null
        val geometryAt = System.nanoTime()
        val updateNodes =
            !ongoing || frameTimeSeconds - lastRead >= .2 && appAccessibility.isEnabled
        val targets = if (updateNodes) nodes(nativeHandle) else null
        trace.frame(
            queued,
            startedAt,
            ticked,
            geometryAt,
            targets?.size ?: -1,
            frameTimeSeconds,
            ongoing,
        )
        if (updateNodes) lastRead = frameTimeSeconds
        if (!ongoing && !closed) {
            pendingCache?.let { file ->
                pendingCache = null
                snapshotPipelines(nativeHandle)?.let { GlassPipelineCache.save(file, it) }
            }
        }
        if (geometry != null || targets != null)
            main.post {
                if (closed || page?.surfaceId != surfaceId) return@post
                // The tile can arrive before the window has focus or the first
                // page has been laid out. Never guess the text field's pixels.
                if (
                    request != null && request == pendingAmountKey &&
                        geometry != null && geometry.size >= 4 && geometry[2] > 0 && geometry[3] > 0 &&
                        container.hasWindowFocus() && model.session.quick.focusAmount
                ) {
                    val p = page
                    val row = p?.rows?.firstOrNull { it[1] == request }
                    val text = p?.inputs?.get(request)
                    if (row != null && text != null) {
                        pendingAmountKey = null
                        model.session.quick.focusAmount = false
                        val (x, y, width, height) = geometry
                        editor.show(row, text, darkMode, Rect(x, y, x + width, y + height))
                    }
                }
                if (geometry != null && id == focusedKey) {
                    val r = geometry
                    fieldBounds =
                        if (r.size < 4 || r[2] <= 0 || r[3] <= 0) null
                        else id to Rect(r[0], r[1], r[0] + r[2], r[1] + r[3])
                    editor.reposition()
                }
                if (targets != null) {
                    visibleNodes = targets
                    accessibility.changed()
                }
            }
        return ongoing
    }

    override fun onUpdateEnvironment(
        nativeHandle: Long,
        density: Double,
        dark: Boolean,
        rtl: Boolean,
        top: Double,
        left: Double,
        bottom: Double,
        right: Double,
        radius: Double,
    ) {
        environment(nativeHandle, density, dark, rtl, top, left, bottom, right, radius)
    }

    override fun onStatusBarStyleChanged(style: Int) {
        barStyle = style
        systemBars()
    }

    private fun systemBars() {
        val light =
            when (barStyle) {
                1 -> false
                2 -> true
                else -> !darkMode
            }
        if (appliedBarLight == light) return
        appliedBarLight = light
        WindowCompat.getInsetsController(activity.window, container).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }

    override fun onHomeIndicatorAutoHiddenChanged(hidden: Boolean) {
        val controller = WindowCompat.getInsetsController(activity.window, container)
        if (hidden) controller.hide(WindowInsetsCompat.Type.navigationBars())
        else controller.show(WindowInsetsCompat.Type.navigationBars())
    }

    private external fun create(view: UiUiHostView): Long

    private external fun restorePipelines(handle: Long, seed: ByteArray): Boolean

    private external fun snapshotPipelines(handle: Long): ByteArray?

    private external fun destroy(handle: Long)

    private external fun trim(handle: Long)

    private external fun update(
        handle: Long,
        rows: Array<Array<String>>,
        dark: Boolean,
        fontScale: Float,
        reduce: Boolean,
        contrast: Boolean,
    )

    private external fun nodes(handle: Long): Array<Array<String>>

    private external fun scroll(handle: Long, forward: Boolean): Boolean

    private external fun focus(handle: Long, key: String)

    private external fun textRect(handle: Long, key: String): IntArray

    private external fun tick(handle: Long, seconds: Double, metrics: LongArray?): Boolean

    private external fun environment(
        handle: Long,
        density: Double,
        dark: Boolean,
        rtl: Boolean,
        top: Double,
        left: Double,
        bottom: Double,
        right: Double,
        radius: Double,
    )

    external override fun onAttachSurface(nativeHandle: Long, surface: Surface, w: Int, h: Int)

    external override fun onResizeSurface(nativeHandle: Long, w: Int, h: Int)

    external override fun onDetachSurface(nativeHandle: Long)

    external override fun onPointerEvent(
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
    )

    external override fun onHoverEvent(
        handle: Long,
        x: Double,
        y: Double,
        exited: Boolean,
        modifiers: Int,
        time: Double,
    )

    external override fun onScrollWheelEvent(
        handle: Long,
        x: Double,
        y: Double,
        dx: Double,
        dy: Double,
        modifiers: Int,
        time: Double,
    )
}
