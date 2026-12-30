package com.RichardLiu.notionaccounting

import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import java.util.concurrent.atomic.AtomicLong

/**
 * Logcat only. No files, network, free-form titles, row keys, route arguments or pointer geometry.
 * The main thread publishes a fixed transition record with each scene update. Only the UiUi looper
 * owns the running frame counters, including while another tab is already being prepared.
 */
internal class GlassTrace {
    companion object {
        const val TAG = "NAGlass"
        private val sequence = AtomicLong()
        private val screens =
            setOf(
                "quick",
                "quickTile",
                "book",
                "report",
                "settings",
                "paymentAlerts",
                "accounts",
                "plans",
                "config",
                "restore",
                "categories",
                "deleted",
                "entry",
                "add",
                "edit",
                "post",
                "refund",
                "transfer",
                "search",
                "filter",
                "newAccount",
                "account",
                "pocket",
                "rate",
                "rates",
                "newPlan",
                "plan",
                "receive",
                "range",
                "reportDay",
                "reportMonth",
                "reportTag",
                "reportList",
                "sync",
                "connect",
                "legacyReview",
                "resolve",
                "originalConflict",
                "claim",
            )

        fun screen(route: String): String =
            route.substringBefore('/').takeIf { it in screens } ?: "other"

        fun renderer(glass: Boolean, failed: Boolean) {
            Log.i(
                TAG,
                "stage=renderer sdk=${Build.VERSION.SDK_INT} mode=${if (glass) "uiui" else "compose"} fallback=$failed",
            )
        }

        private fun us(start: Long, end: Long) = (end - start) / 1000L
    }

    class Visit(
        val id: Long,
        val screen: String,
        val layer: String,
        val start: Long,
        @Volatile var budgetUs: Long,
    ) {
        val prefix = "nav=$id page=$screen"
    }

    private class Input(
        val id: Long,
        val kind: String,
        val start: Long,
        val posted: Long,
        val received: Long,
        val end: Long,
    )

    private var lastFeedback = 0L
    private var lastUp = 0L
    private var input: Input? = null
    private var surface = -1L
    private var submitted: Visit? = null

    fun touch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_CANCEL -> lastUp = 0L
            MotionEvent.ACTION_UP -> {
                // MotionEvent uses uptime in ms. Only the interval is useful.
                val lagMs = (SystemClock.uptimeMillis() - event.eventTime).coerceAtLeast(0)
                lastUp = System.nanoTime() - lagMs * 1_000_000L
                if (Log.isLoggable(TAG, Log.VERBOSE))
                    Log.v(TAG, "nav=${submitted?.id ?: 0} stage=touchUp systemDelayMs=$lagMs")
            }
        }
    }

    fun action(
        kind: String,
        posted: Long,
        received: Long,
        accepted: Boolean,
        targetTab: Int? = null,
    ) {
        val end = System.nanoTime()
        val id = sequence.incrementAndGet()
        val start = lastUp.takeIf { it != 0L && posted - it in 0L..2_000_000_000L } ?: posted
        lastUp = 0
        val prior = input
        if (accepted && prior != null && prior.kind == "tab")
            Log.i(TAG, "nav=${submitted?.id ?: 0} stage=coalesced event=${prior.id} nextEvent=$id")
        if (accepted) input = Input(id, kind, start, posted, received, end)
        if (!accepted || kind == "tab" || kind == "back" || Log.isLoggable(TAG, Log.DEBUG)) {
            Log.i(
                TAG,
                "nav=${submitted?.id ?: 0} stage=input event=$id kind=$kind targetTab=${targetTab ?: -1} accepted=$accepted " +
                    "toEventUs=${us(start, posted)} mainQueueUs=${us(posted, received)} dispatchUs=${us(received, end)}",
            )
        }
    }

    fun prepare(
        page: GlassPage,
        layer: String,
        depth: Int,
        tab: Int,
        rows: Int,
        refresh: Float,
        scheduled: Long,
        begin: Long,
        modeled: Long,
        encoded: Long,
        reduced: Boolean,
        same: Boolean,
    ): Visit {
        val now = System.nanoTime()
        val previous = submitted
        val changed = previous == null || surface != page.surfaceId
        val trigger = input?.takeIf { begin - it.end in 0L..2_000_000_000L }
        input = null
        val hz = refresh.takeIf { it in 24f..360f } ?: 60f
        val budget = (1_000_000f / hz).toLong()
        val visit =
            if (changed || previous == null) {
                Visit(
                    sequence.incrementAndGet(),
                    screen(page.route),
                    layer,
                    trigger?.start ?: begin,
                    budget,
                )
            } else previous.also { it.budgetUs = budget }
        submitted = visit
        surface = page.surfaceId
        if (changed) {
            Log.i(
                TAG,
                "${visit.prefix} stage=begin from=${previous?.screen ?: "start"} fromLayer=${previous?.layer ?: "none"} layer=$layer depth=$depth " +
                    "tab=$tab hz=$hz event=${trigger?.id ?: 0} kind=${trigger?.kind ?: "state"} budgetUs=${visit.budgetUs} " +
                    "reduced=$reduced inputUs=${trigger?.let { us(it.start, it.posted) } ?: 0} " +
                    "mainQueueUs=${trigger?.let { us(it.posted, it.received) } ?: 0} " +
                    "dispatchUs=${trigger?.let { us(it.received, it.end) } ?: 0} " +
                    "afterInputUs=${trigger?.let { us(it.end, begin) } ?: 0}",
            )
        }
        val cost = us(begin, now)
        if (changed || cost > visit.budgetUs || Log.isLoggable(TAG, Log.DEBUG)) {
            Log.i(
                TAG,
                "${visit.prefix} stage=model rows=$rows same=$same " +
                    "scheduleUs=${if (scheduled == 0L) 0 else us(scheduled, begin)} " +
                    "presenterUs=${us(begin, modeled)} encodeUs=${us(modeled, encoded)} " +
                    "windowDiffUs=${us(encoded, now)} totalUs=$cost",
            )
        }
        return visit
    }

    fun surface(operation: String, queued: Long, start: Long) {
        val end = System.nanoTime()
        Log.i(
            TAG,
            "nav=$renderingId stage=surface op=$operation renderQueueUs=${us(queued,start)} durationUs=${us(start,end)}",
        )
    }

    fun pointer(phase: Int, queued: Long, started: Long) {
        val end = System.nanoTime()
        val queueUs = us(queued, started)
        if (queueUs > (active?.budgetUs ?: 16_666L) || Log.isLoggable(TAG, Log.VERBOSE)) {
            Log.i(
                TAG,
                "nav=$renderingId stage=pointer phase=$phase renderQueueUs=$queueUs handleUs=${us(started,end)}",
            )
        }
    }

    // Everything below except feedback() runs on Notion.UiUi. Native indices correspond
    // to AndroidBridge.cpp::tick. Reuse the primitive buffer, including during long scrolls.
    val nativeFrame = LongArray(29)
    private var active: Visit? = null
    private var tracing = false
    private var frames = 0
    private var slow = 0
    private var peak = 0L
    private var first = -1L
    private var response = -1L
    private var lastSlow = 0L
    private var lastTick = 0L
    var sequenceInWindow = 0L
        private set

    val renderingId
        get() = active?.id ?: 0L

    fun applied(visit: Visit, queued: Long, started: Long) {
        val now = System.nanoTime()
        val changed = active !== visit
        if (changed) {
            finish("superseded", started)
            active = visit
            tracing = true
            frames = 0
            slow = 0
            peak = 0
            first = -1
            response = -1
        }
        if (changed || us(queued, now) > visit.budgetUs || Log.isLoggable(TAG, Log.DEBUG)) {
            Log.i(
                TAG,
                "${visit.prefix} stage=update renderQueueUs=${us(queued, started)} " +
                    "jniUs=${us(started,now)} elapsedUs=${us(visit.start,now)}",
            )
        }
    }

    fun frame(
        queued: Long,
        start: Long,
        ticked: Long,
        geometry: Long,
        targets: Int,
        vsync: Double,
        ongoing: Boolean,
    ) {
        val visit = active ?: return
        val now = System.nanoTime()
        val total = us(queued, now)
        val work = us(start, now)
        val stamp = (vsync * 1_000_000_000).toLong()
        val gap = if (lastTick != 0L) us(lastTick, stamp) else 0
        lastTick = if (ongoing) stamp else 0L
        val n = ++sequenceInWindow
        val m = nativeFrame
        val late = total > visit.budgetUs || gap > visit.budgetUs * 3 / 2
        val applied = tracing && first == -1L && m[2] == 0L
        val responding = tracing && response == -1L && m[16] > 0L
        if (tracing) {
            frames++
            if (late) slow++
            peak = maxOf(peak, total)
            if (applied) first = us(visit.start, now)
            if (responding) response = us(visit.start, now)
        }
        val verbose = Log.isLoggable(TAG, Log.VERBOSE)
        val warning = late && (verbose || now - lastSlow > 350_000_000L)
        if (warning) lastSlow = now
        if (verbose || warning || applied || responding || tracing && frames <= 3) {
            val level =
                when {
                    warning -> Log.WARN
                    applied || responding || tracing && frames <= 3 -> Log.INFO
                    else -> Log.VERBOSE
                }
            Log.println(
                level,
                TAG,
                "${visit.prefix} stage=frame seq=$n first=$applied late=$late " +
                    "elapsedUs=${us(visit.start, now)} gapUs=$gap vsyncAgeUs=${us(stamp,start)} " +
                    "queueUs=${us(queued,start)} workUs=$work totalUs=$total sceneUs=${m[0]} hostUs=${m[1]} " +
                    "pending=${m[2]} reconcileAgain=${m[3]} layoutUs=${m[4]} planUs=${m[5]} layouts=${m[6]} " +
                    "measured=${m[7]} reused=${m[8]} mount=${m[9]} unmount=${m[10]} cachedGroups=${m[11]} " +
                    "backdrop=${m[12]} bindUs=${m[13]} mountUs=${m[14]} unmountUs=${m[15]} " +
                    "geometryUs=${us(ticked,geometry)} nodesUs=${us(geometry,now)} " +
                    "nodes=$targets ongoing=$ongoing responding=$responding " +
                    renderStats(m),
            )
        }
        if (tracing && (!ongoing || now - visit.start > 2_000_000_000L))
            finish(if (ongoing) "windowLimit" else "idle", now)
    }

    private fun renderStats(m: LongArray): String {
        if (m[16] == 0L) return "submitted=0"
        val timing = "submitted=${m[16]} acquireUs=${m[17]} submitUs=${m[18]} presentUs=${m[19]}"
        if (m[20] == 0L) return timing
        return "$timing iprSeq=${m[20]} analysisUs=${m[21]} resourceUs=${m[22]} atlasUs=${m[23]} " +
            "compositeUs=${m[24]} finalEncodeUs=${m[25]} rasters=${m[26]} rasterPixels=${m[27]} poolAlloc=${m[28]}"
    }

    fun finish(reason: String, now: Long = System.nanoTime()) {
        val visit = active ?: return
        if (!tracing) return
        tracing = false
        Log.i(
            TAG,
            "${visit.prefix} stage=end reason=$reason frames=$frames slow=$slow " +
                "peakUs=$peak firstUs=$first responseUs=$response elapsedUs=${us(visit.start,now)}",
        )
    }

    fun feedback(nav: Long, seq: Long, posted: Long, samples: Int, dirty: Boolean) {
        val now = System.nanoTime()
        val wait = us(posted, now)
        val verbose = Log.isLoggable(TAG, Log.VERBOSE)
        if (verbose || ((wait > 16_000L || samples > 1) && now - lastFeedback > 350_000_000L)) {
            lastFeedback = now
            Log.println(
                if (verbose) Log.VERBOSE else Log.INFO,
                TAG,
                "nav=$nav stage=feedback seq=$seq mainQueueUs=$wait vsyncsWhileBusy=$samples dirty=$dirty",
            )
        }
    }
}
