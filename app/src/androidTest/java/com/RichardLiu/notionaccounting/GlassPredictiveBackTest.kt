package com.RichardLiu.notionaccounting

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.FutureTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Dispatch AndroidX's real back event sequence without requiring a particular navigation mode. */
@RunWith(AndroidJUnit4::class)
class GlassPredictiveBackTest {
    private data class Step(val phase: Int, val progress: Float, val edge: Int)

    private class Probe {
        val page = GlassBack.Layer(1L, null, preview = true, checkNativeMenu = true)
        var layer: GlassBack.Layer? = page
        var pops = 0
        var exits = 0
        val steps = mutableListOf<Step>()
        val callback =
            GlassBack(
                { layer },
                { phase, progress, edge -> steps.add(Step(phase, progress, edge)) },
            ) {
                pops++
            }
        val dispatcher = OnBackPressedDispatcher { exits++ }

        init {
            dispatcher.addCallback(callback)
            callback.refresh(true)
        }

        fun begin(edge: Int = BackEventCompat.EDGE_LEFT) {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0f, edge))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(0f, 0f, .63f, edge))
        }
    }

    private fun checkBack(test: Probe.() -> Unit) {
        val task = FutureTask { Probe().test() }
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task)
        task.get()
    }

    @Test
    fun bothEdgesCanReverseOrCommitOnce() = checkBack {
        for (edge in listOf(BackEventCompat.EDGE_LEFT, BackEventCompat.EDGE_RIGHT)) {
            begin(edge)
            dispatcher.dispatchOnBackProgressed(BackEventCompat(0f, 0f, .17f, edge))
            dispatcher.dispatchOnBackCancelled()
            assertEquals(
                listOf(
                    Step(GlassBack.START, 0f, edge),
                    Step(GlassBack.PROGRESS, .63f, edge),
                    Step(GlassBack.PROGRESS, .17f, edge),
                    Step(GlassBack.CANCEL, 0f, edge),
                ),
                steps,
            )
            steps.clear()
        }
        assertEquals(0, pops)
        begin(BackEventCompat.EDGE_RIGHT)
        dispatcher.onBackPressed()
        dispatcher.onBackPressed()
        assertEquals(0, pops)
        assertEquals(1, steps.count { it.phase == GlassBack.COMMIT })
        callback.finished(pop = true)
        callback.finished(pop = true)
        assertEquals(1, pops)
    }

    @Test
    fun changingFieldOrPageAndLateSettlementsNeverPopTheNewLayer() = checkBack {
        begin()
        layer = page.copy(field = "focus", preview = false, checkNativeMenu = false)
        callback.refresh(true)
        layer = page
        callback.refresh(true)
        dispatcher.onBackPressed()
        assertEquals(GlassBack.CANCEL, steps.last().phase)
        begin()
        dispatcher.onBackPressed()
        layer = page.copy(surface = 2)
        callback.refresh(true)
        callback.finished(pop = true)
        assertEquals(0, pops)
        assertEquals(0, exits)
    }

    @Test
    fun guardedLayersStayLocalAndDisabledRootBelongsToAndroid() = checkBack {
        val local = page.copy(preview = false, checkNativeMenu = false)
        layer = local
        begin()
        dispatcher.dispatchOnBackCancelled()
        assertEquals(0, pops)
        begin()
        dispatcher.onBackPressed()
        assertEquals(1, pops)
        layer = null // A write started before the gesture.
        begin()
        layer = local
        dispatcher.onBackPressed()
        assertEquals(1, pops)
        assertTrue(steps.isEmpty())
        callback.refresh(false)
        dispatcher.onBackPressed()
        assertEquals(1, exits)
    }

    @Test
    fun hardwareAndReducedMotionCheckNativeMenusWithoutPreviewing() = checkBack {
        dispatcher.onBackPressed()
        callback.finished(pop = false)
        assertEquals(0, pops)
        layer = page.copy(preview = false)
        begin()
        dispatcher.onBackPressed()
        callback.finished(pop = true)
        assertEquals(1, pops)
        assertEquals(listOf(GlassBack.COMMIT, GlassBack.COMMIT), steps.map { it.phase })
    }
}
