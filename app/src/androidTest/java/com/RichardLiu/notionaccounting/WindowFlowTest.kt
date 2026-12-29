package com.RichardLiu.notionaccounting

import accounting.model.Direction
import accounting.model.importLegacy
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.ktiays.uiui.UiUiHostView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Drive the actual Android window. Presenter tests alone cannot catch missed first writes, a stuck
 * Vulkan swapchain, keyboard occlusion or an invalid glass capture in a tab.
 */
@RunWith(AndroidJUnit4::class)
class WindowFlowTest {
    private val runner
        get() = InstrumentationRegistry.getInstrumentation()

    private val automation
        get() = runner.uiAutomation

    private val target
        get() = runner.targetContext.packageName

    private fun find(
        root: AccessibilityNodeInfo?,
        label: String,
        enabled: Boolean,
    ): AccessibilityNodeInfo? {
        if (root == null || root.packageName?.toString() != target) return null
        val matches =
            root.text?.toString()?.substringBefore("，") == label ||
                root.contentDescription?.toString()?.substringBefore("，") == label
        if (matches && root.isVisibleToUser && (!enabled || root.isEnabled)) return root
        for (i in 0 until root.childCount) find(root.getChild(i), label, enabled)?.let {
            return it
        }
        return null
    }

    private fun waitFor(description: String, test: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 20_000
        do {
            if (test()) return
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < end)
        fail("Timed out waiting for $description")
    }

    private fun await(label: String, enabled: Boolean = false): Rect {
        var rect = Rect()
        waitFor(label) {
            val node = find(automation.rootInActiveWindow, label, enabled)
            rect = Rect()
            node?.getBoundsInScreen(rect)
            rect.width() > 0 && rect.height() > 0
        }
        return rect
    }

    private fun tap(label: String) = tap(await(label, true))

    private fun tap(bounds: Rect) {
        val down = SystemClock.uptimeMillis()
        for (phase in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event =
                MotionEvent.obtain(
                    down,
                    SystemClock.uptimeMillis(),
                    phase,
                    bounds.exactCenterX(),
                    bounds.exactCenterY(),
                    0,
                )
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            try {
                runner.sendPointerSync(event)
            } finally {
                event.recycle()
            }
            if (phase == MotionEvent.ACTION_DOWN) SystemClock.sleep(50)
        }
    }

    private fun View.nativeSurface(): Boolean {
        if (this is UiUiHostView) return true
        return this is ViewGroup && (0 until childCount).any { getChildAt(it).nativeSurface() }
    }

    private fun noCaptureError() {
        // IPR's invalid render-graph sentinel is saturated magenta. Use only the disposable
        // test window, and never persist the screenshot or capture a connection editor.
        assertEquals(target, automation.rootInActiveWindow.packageName.toString())
        val image = requireNotNull(automation.takeScreenshot())
        try {
            var magenta = 0
            for (y in 0 until image.height step 12) for (x in 0 until image.width step 12) {
                val color = image.getPixel(x, y)
                if (
                    (color shr 16 and 255) > 225 &&
                        (color shr 8 and 255) < 28 &&
                        (color and 255) > 225
                )
                    magenta++
            }
            assertTrue("Invalid glass capture: $magenta sampled pixels", magenta < 8)
        } finally {
            image.recycle()
        }
    }

    @Test
    fun rendererSwitchPreservesTheDraftAndRecoversIfVulkanIsUnavailable() {
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            lateinit var original: MobileModel
            var native = false
            scenario.onActivity {
                original = it.model
                original.session.quick.amount = "38.50"
                native = it.window.decorView.nativeSurface()
            }

            fun checkRenderer(expected: Boolean) {
                waitFor("renderer change") {
                    var changed = false
                    scenario.onActivity {
                        changed =
                            it.model.useGlass == expected &&
                                it.window.decorView.nativeSurface() == expected
                    }
                    changed
                }
                await("液态玻璃", true)
                scenario.onActivity {
                    assertSame(original, it.model)
                    assertEquals(3, it.model.tab)
                    assertEquals("38.50", it.model.session.quick.amount)
                }
            }

            tap("设置")
            await("液态玻璃", true)
            if (native) tap("液态玻璃")
            checkRenderer(false)
            scenario.recreate()
            checkRenderer(false)
            tap("液态玻璃")
            checkRenderer(native)
            scenario.onActivity { assertEquals(!native, it.model.glassUnavailable) }
            if (native) noCaptureError()
        }
    }

    @Test
    fun revisitTabsAfterLargeImport() {
        // WindowTestActivity owns a fresh, disposable database. Keep a full month of records
        // in view, including the pending review banner, without opening the user's ledger.
        val rounds =
            InstrumentationRegistry.getArguments().getString("tabRounds")?.toIntOrNull()
                ?.coerceIn(2, 8) ?: 2
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            val rows = syntheticReviewRows()
            var native = false
            scenario.onActivity { activity ->
                native = activity.window.decorView.nativeSurface()
                activity.model.session.save(close = false) { initial ->
                    val pending = initial.edit(*rows.toTypedArray())
                    pending.importLegacy(rows.take(1959), pending.activeAccounts.first(), Direction.EXPENSE)
                }
            }
            waitFor("1959 entries and 10 outstanding reviews") {
                var ready = false
                scenario.onActivity { activity ->
                    val session = activity.model.session
                    ready = !session.saving && session.current.entries.size == 1959 &&
                        session.current.legacy.size == 10
                }
                ready
            }

            fun visit(label: String, destination: String, index: Int) {
                tap(label)
                await(destination)
                scenario.onActivity { assertEquals(index, it.model.tab) }
                // Separate the animations for NAGlass. Timing varies across graphics drivers,
                // so the test checks each destination, not a device-specific millisecond limit.
                SystemClock.sleep(1100)
            }
            repeat(rounds) {
                visit("统计", if (native) "期间明细" else "全部明细", 1)
                visit("记录", "搜索流水", 2)
                visit("设置", "液态玻璃", 3)
                visit("添加", "记一笔支出", 0)
            }
            scenario.onActivity {
                assertEquals(native, it.window.decorView.nativeSurface())
                assertEquals(1959, it.model.session.current.entries.size)
                assertEquals(10, it.model.session.current.legacy.size)
            }
        }
    }

    @Test
    fun reviewImportsReadyRowsThenOpensTheExceptionInTheSameSheet() {
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            val rows = syntheticReviewRows()
            scenario.onActivity { activity ->
                activity.model.session.save(
                    close = false,
                    after = {
                        activity.model.open("legacyReview", "旧账核对", true)
                    },
                ) {
                    it.edit(*rows.toTypedArray())
                }
            }
            await("收支方向")
            SystemClock.sleep(600)
            tap("收支方向")
            tap("支出")
            tap("导入 1959 笔支出")
            waitFor("only eligible expenses are posted") {
                var ok = false
                scenario.onActivity { activity ->
                    val book = activity.model.session.current
                    ok = book.legacy.size == 10 && book.totals(book.entries).expense == 235080L
                }
                ok
            }
            tap("待核金额")
            await("核实金额")
            tap("返回核对列表")
            await("待核小数")
            tap("待核金额")
            // The Compose sheet can have a separate window. Measuring the activity's IME
            // insets alone can mistake the old button position for a usable tap target.
            val info = automation.serviceInfo
            val flags = info.flags
            try {
                info.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                automation.serviceInfo = info
                tap("核实金额")
                fun keyboardTop(): Int? {
                    val ime =
                        automation.windows.firstOrNull {
                            it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
                        } ?: return null
                    val bounds = Rect()
                    ime.getBoundsInScreen(bounds)
                    return bounds.top.takeIf { !bounds.isEmpty && it > 0 }
                }
                waitFor("system keyboard for amount correction") { keyboardTop() != null }
                runner.sendKeyDownUpSync(KeyEvent.KEYCODE_8)
                var previous = Rect()
                var previousTop = -1
                waitFor("stable confirmation above the keyboard") {
                    val top = keyboardTop() ?: return@waitFor false
                    val confirm = Rect()
                    find(automation.rootInActiveWindow, "确认这笔支出", true)?.getBoundsInScreen(confirm)
                    val stable =
                        !confirm.isEmpty &&
                            confirm == previous &&
                            top == previousTop &&
                            confirm.bottom <= top
                    previous = confirm
                    previousTop = top
                    stable
                }
                tap(previous)
            } finally {
                info.flags = flags
                automation.serviceInfo = info
            }
            waitFor("only one exception is added") {
                var ok = false
                scenario.onActivity {
                    val book = it.model.session.current
                    ok = book.legacy.size == 9 && book.totals(book.entries).expense == 235880L
                }
                ok
            }
            await("待核小数")
        }
    }

    @Test
    fun recoveryShowsStatusBeforeRequestingInput() {
        val launch =
            Intent(runner.targetContext, WindowTestActivity::class.java)
                .putExtra("test-legacy", true)
        ActivityScenario.launch<WindowTestActivity>(launch).use { scenario ->
            await("恢复旧版 Notion 配置")
            scenario.onActivity {
                val saved = it.model.session.previousNotion
                assertTrue(saved.hasDatabase)
                assertFalse(saved.hasToken || saved.week || saved.month)
            }
            tap("恢复旧版 Notion 配置")
            await("旧库检查")
            // Include the end of the sheet animation and the window's first IME insets pass.
            SystemClock.sleep(1100)
            await("本机旧版配置")
            for (status in listOf("连接令牌", "交易库", "周度总结", "月度总结")) await(status)
            val focused = automation.rootInActiveWindow.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            assertFalse("Opening recovery should not begin editing", focused?.isEditable == true)
        }
    }

    @Test
    fun recreatedSheetKeepsItsHeaderAndReturnsToReadableQuickEntry() {
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            var native = false
            scenario.onActivity { native = it.window.decorView.nativeSurface() }
            org.junit.Assume.assumeTrue("Requires a UiUi surface", native)
            val income = await("收入", true)
            tap("详细记账")
            val close = await("关闭", true)
            val first = await("转账", true)
            repeat(2) {
                scenario.recreate()
                assertEquals(close, await("关闭", true))
                assertEquals(first, await("转账", true))
            }
            tap("关闭")
            await("记一笔支出")
            assertEquals(income, await("收入", true))
            // Accessibility still sees the label when a stale navigation blur covers it.
            // Sample only the center of the label on the disposable quick-entry screen.
            income.inset(income.width() / 4, income.height() / 4)
            waitFor("readable income label after sheet dismissal") {
                if (automation.rootInActiveWindow?.packageName?.toString() != target)
                    return@waitFor false
                val image = automation.takeScreenshot() ?: return@waitFor false
                try {
                    var low = 255
                    var high = 0
                    for (y in income.top until income.bottom) for (x in
                        income.left until income.right) {
                        val level = android.graphics.Color.green(image.getPixel(x, y))
                        low = minOf(low, level)
                        high = maxOf(high, level)
                    }
                    high - low > 80
                } finally {
                    image.recycle()
                }
            }
        }
    }

    @Test
    fun nativeTapImeSaveAndTabs() {
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            var native = false
            scenario.onActivity {
                native = it.window.decorView.nativeSurface()
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, it.requestedOrientation)
                assertEquals(
                    Configuration.ORIENTATION_PORTRAIT,
                    it.resources.configuration.orientation,
                )
            }
            val requireNative = InstrumentationRegistry.getArguments().getString("requireUiUi")
            if (requireNative != null) assertEquals(requireNative.toBoolean(), native)
            if (native) {
                val source = await("分类", true)
                tap("分类")
                val choice = await("交通", true)
                assertTrue(
                    "Short choices should use an anchored menu",
                    choice.width() < source.width(),
                )
                noCaptureError()
                tap("交通")
                await("分类", true)
                scenario.onActivity { assertEquals("交通", it.model.session.quick.category) }
                tap("收入")
                await("记一笔收入")
                tap("分类")
                await("工资", true)
                runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                await("支出", true)
                tap("支出")
                await("记一笔支出")
                scenario.onActivity { assertEquals("交通", it.model.session.quick.category) }
            }
            tap("金额")
            waitFor("system input focus") {
                var editing = false
                scenario.onActivity {
                    editing = it.currentFocus is android.widget.EditText || !native
                }
                editing
            }
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_3)
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_2)
            if (native) {
                waitFor("amount becomes submittable above the keyboard") {
                    var height = 0
                    scenario.onActivity { height = it.window.decorView.height }
                    val node = find(automation.rootInActiveWindow, "记一笔支出", true)
                    val box = Rect()
                    node?.getBoundsInScreen(box)
                    !box.isEmpty && box.bottom < height * 0.85
                }
            } else SystemClock.sleep(700)
            tap("记一笔支出")
            waitFor("durable quick entry") {
                var saved = false
                scenario.onActivity {
                    saved = it.model.session.current.entries.singleOrNull()?.minor == 3200L
                }
                saved
            }
            // Never press Back speculatively. On a delayed frame this can close the activity
            // after the IME has already dismissed but before TalkBack receives the tabs.
            waitFor("keyboard dismissal after saving") {
                var ready = false
                scenario.onActivity {
                    val view = it.window.decorView
                    ready =
                        view.hasWindowFocus() &&
                            ViewCompat.getRootWindowInsets(view)
                                ?.isVisible(WindowInsetsCompat.Type.ime()) == false
                }
                ready
            }
            await("记录", true)
            tap("记录")
            waitFor("ledger page") {
                var shown = false
                scenario.onActivity { shown = it.model.tab == 2 }
                shown
            }
            SystemClock.sleep(1100)
            noCaptureError()
            tap("统计")
            waitFor("statistics page") {
                var shown = false
                scenario.onActivity { shown = it.model.tab == 1 }
                shown
            }
            SystemClock.sleep(1100)
            noCaptureError()
            tap("设置")
            tap("Notion 同步")
            await("只读接入旧库", true)
            SystemClock.sleep(700)
            tap("只读接入旧库")
            await("本机旧版配置")
            await("连接令牌")
            await("交易库")
        }
    }
}
