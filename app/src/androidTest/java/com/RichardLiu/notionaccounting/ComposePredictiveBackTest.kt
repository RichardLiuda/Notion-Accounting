package com.RichardLiu.notionaccounting

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.provider.Settings
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.BackEventCompat
import androidx.compose.ui.platform.ComposeView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the Compose renderer in an isolated window, including on three-button Android 8. */
@RunWith(AndroidJUnit4::class)
class ComposePredictiveBackTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val target = runner.targetContext.packageName

    private fun await(label: String): Rect {
        fun find(node: AccessibilityNodeInfo?): Rect? {
            if (node == null || node.packageName?.toString() != target) return null
            if (
                node.isVisibleToUser &&
                    (node.text?.toString()?.substringBefore("，") == label ||
                        node.contentDescription?.toString()?.substringBefore("，") == label)
            ) {
                val rect = Rect().apply { node.getBoundsInScreen(this) }
                if (!rect.isEmpty) return rect
            }
            for (i in 0 until node.childCount) find(node.getChild(i))?.let {
                return it
            }
            return null
        }
        val until = SystemClock.uptimeMillis() + 15_000
        do {
            find(runner.uiAutomation.rootInActiveWindow)?.let {
                return it
            }
            SystemClock.sleep(80)
        } while (SystemClock.uptimeMillis() < until)
        error("Missing $label")
    }

    private inline fun capture(check: (Bitmap) -> Unit) {
        val ui = runner.uiAutomation
        assertEquals(target, ui.rootInActiveWindow?.packageName?.toString())
        val pixels = requireNotNull(ui.takeScreenshot())
        try {
            check(pixels)
        } finally {
            pixels.recycle()
        }
    }

    @Test
    fun previewCancelAndCommitPreserveTheStackAndTabBar() {
        val scale =
            Settings.Global.getFloat(
                runner.targetContext.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            scenario.onActivity {
                it.model.setUseGlass(false)
                it.model.select(3)
            }
            val setting = await(GLASS_SETTING_TITLE)
            val tabs = listOf(await("统计"), await("记录")).sortedBy { it.left }
            assertTrue(tabs.first().right <= tabs.last().left)
            val progress = .78f
            fun checkStack(depth: Int) = scenario.onActivity {
                assertTrue(
                    it.findViewById<ViewGroup>(android.R.id.content)?.getChildAt(0) is ComposeView
                )
                assertFalse(it.model.useGlass)
                assertEquals(3, it.model.tab)
                assertEquals(depth, it.model.stack.size)
                if (depth > 0) assertEquals("deleted", it.model.stack.last().route)
                assertNull(it.model.modal)
            }
            checkStack(0)
            runner.waitForIdleSync()
            capture { parent ->
                // An accessible tab can exist while its ink is missing. Compare actual heading
                // and tab pixels in the predicted parent, without writing any image to disk.
                val dark = Color.green(parent.getPixel(parent.width / 2, tabs[0].centerY())) < 128
                fun projected(frame: Bitmap, rect: Rect, dx: Int = 0): Float {
                    var count = 0
                    var found = 0
                    for (y in rect.top until rect.bottom) for (x in rect.left until rect.right) {
                        if (x + dx !in 0 until frame.width) continue
                        val old = Color.green(parent.getPixel(x, y))
                        if (if (dark) old < 186 else old > 70) continue
                        count++
                        if ((Color.green(frame.getPixel(x + dx, y)) < 128) != dark) found++
                    }
                    assertTrue("No reference ink in $rect", count > 8)
                    return found.toFloat() / count
                }
                fun checkChild() {
                    await("没有已删除的流水")
                    SystemClock.sleep(120L + (300 * scale).toLong())
                    checkStack(1)
                    capture { child -> tabs.forEach { assertTrue(projected(child, it) < .1f) } }
                }
                scenario.onActivity { it.model.open("deleted", "最近删除", false) }
                checkChild()
                for (side in listOf(BackEventCompat.EDGE_LEFT, BackEventCompat.EDGE_RIGHT)) {
                    scenario.onActivity {
                        it.onBackPressedDispatcher.apply {
                            dispatchOnBackStarted(BackEventCompat(0f, 0f, 0f, side))
                            dispatchOnBackProgressed(BackEventCompat(0f, 0f, progress, side))
                        }
                    }
                    SystemClock.sleep(230)
                    checkStack(1)
                    val left = side == BackEventCompat.EDGE_LEFT
                    capture { held ->
                        val tab = if (left) tabs.first() else tabs.last()
                        if (scale == 0f) assertTrue(projected(held, tab) < .1f)
                        else {
                            val shift = (.22f * (1f - progress) * parent.width).roundToInt()
                            val dx = if (left) -shift else shift
                            val overlap = projected(held, tab, dx)
                            assertTrue(
                                "Missing preview tab on edge $side ($overlap)",
                                overlap > .5f,
                            )
                            assertTrue(
                                "Stationary bar on edge $side",
                                overlap > projected(held, tab),
                            )
                            if (left) {
                                val body = Rect(setting).apply { right = centerX() }
                                assertTrue("Missing parent body", projected(held, body, dx) > .45f)
                            }
                        }
                    }
                    if (left) {
                        scenario.onActivity { it.onBackPressedDispatcher.dispatchOnBackCancelled() }
                        checkChild()
                    } else scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                }
                await("统计")
                await(GLASS_SETTING_TITLE)
                checkStack(0)
                runner.waitForIdleSync()
                capture { restored -> tabs.forEach { assertTrue(projected(restored, it) > .8f) } }
            }
        }
    }
}
