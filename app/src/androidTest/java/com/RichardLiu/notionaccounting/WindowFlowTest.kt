package com.RichardLiu.notionaccounting

import accounting.model.Direction
import accounting.model.Entry
import accounting.model.Legacy
import accounting.model.Range
import accounting.model.importLegacy
import accounting.storage.LedgerDatabase
import accounting.storage.Store
import accounting.ui.span
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.datetime.LocalDate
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
        clickable: Boolean = false,
    ): AccessibilityNodeInfo? {
        if (root == null || root.packageName?.toString() != target) return null
        fun matchesLabel(value: CharSequence?): Boolean {
            val text = value?.toString() ?: return false
            return text == label || text.substringBefore("，") == label
        }
        val matches = matchesLabel(root.text) || matchesLabel(root.contentDescription)
        if (
            matches &&
                root.isVisibleToUser &&
                (!enabled || root.isEnabled) &&
                (!clickable || root.isClickable)
        )
            return root
        for (i in 0 until root.childCount) find(root.getChild(i), label, enabled, clickable)?.let {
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

    private fun await(label: String, enabled: Boolean = false, clickable: Boolean = false): Rect {
        var rect = Rect()
        waitFor(label) {
            val node = find(automation.rootInActiveWindow, label, enabled, clickable)
            rect = Rect()
            node?.getBoundsInScreen(rect)
            rect.width() > 0 && rect.height() > 0
        }
        return rect
    }

    private fun tap(label: String) = tap(await(label, true))

    private fun activate(label: String, action: Int = AccessibilityNodeInfo.ACTION_CLICK) {
        val clickable = action == AccessibilityNodeInfo.ACTION_CLICK
        await(label, true, clickable)
        val node = requireNotNull(find(automation.rootInActiveWindow, label, true, clickable))
        assertTrue(node.performAction(action))
    }

    private fun pointer(down: Long, phase: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), phase, x, y, 0)
        event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
        try {
            runner.sendPointerSync(event)
        } finally {
            event.recycle()
        }
    }

    private fun tap(bounds: Rect) {
        val down = SystemClock.uptimeMillis()
        for (phase in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            pointer(down, phase, bounds.exactCenterX(), bounds.exactCenterY())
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

    // SurfaceFlinger can still show a previous MOVE event after the finger stops.
    // Wait for the blue 记录 tab to settle under the held finger, using its own center.
    // Neither of the two icons under test participates in this readiness check.
    private fun heldBackFrame(selected: Rect): Bitmap {
        var frame: Bitmap? = null
        var previousCenter: Int? = null
        waitFor("selected tab to enter the held transition") {
            val image = automation.takeScreenshot() ?: return@waitFor false
            val w = selected.width()
            val x0 = selected.left - w / 2
            val h = selected.height() / 2
            val pixels = IntArray(w * h)
            image.getPixels(pixels, 0, w, x0, selected.top, w, h)
            var blue = 0
            var sum = 0L
            pixels.forEachIndexed { i, color ->
                if ((color and 255) - (color shr 16 and 255) > 95) {
                    blue++
                    sum += i % w
                }
            }
            val center = if (blue > pixels.size / 200) (sum / blue).toInt() else null
            if (center != null && previousCenter?.let { kotlin.math.abs(it - center) <= 1 } == true)
                frame = image
            else image.recycle()
            previousCenter = center
            frame != null
        }
        return requireNotNull(frame)
    }

    // A refresh in didShow can hide a clipped texture from a test that only sees settled
    // pages. Hold the transition open and use the statistics glyph to track the moving bar.
    private fun checkInteractiveBack(boxes: List<Rect>, expected: IntArray) {
        val (first, second, selected) = boxes
        val w = first.width()
        val h = first.height()
        val light = (expected[0] and 255) > 128
        fun ink(color: Int) = if (light) (color and 255) < 85 else (color and 255) > 180
        val down = SystemClock.uptimeMillis()
        val width = runner.targetContext.resources.displayMetrics.widthPixels.toFloat()
        val y = first.top * .52f
        pointer(down, MotionEvent.ACTION_DOWN, width * .04f, y)
        try {
            for (progress in listOf(.15f, .35f, .58f, .77f)) {
                SystemClock.sleep(32)
                pointer(down, MotionEvent.ACTION_MOVE, width * progress, y)
            }
            val image = heldBackFrame(selected)
            try {
                var count = 0
                var sum = 0L
                val search = (second.left - w / 5).coerceAtLeast(0) until second.centerX() + w / 4
                for (row in second.top until second.centerY()) {
                    for (x in search) {
                        if (ink(image.getPixel(x, row))) {
                            sum += x
                            count++
                        }
                    }
                }
                assertTrue(
                    "Statistics icon missing during swipe: count=$count, light=$light, bounds=$first / $second",
                    count > w * h / 100,
                )
                val dx = (sum / count).toInt() - second.centerX()
                assertTrue("Tab bar not moving during swipe: dx=$dx", dx in -w / 2..-2)
                for (rows in listOf(0 until h / 2, h / 2 until h)) {
                    var before = 0
                    var during = 0
                    for (row in rows) for (col in w / 4 until 3 * w / 4) {
                        if (ink(expected[row * w + col])) before++
                        if (ink(image.getPixel(first.left + dx + col, first.top + row))) during++
                    }
                    assertTrue(
                        "添加 lost icon or text during swipe: rows=$rows, ink=$during/$before",
                        before > 0 && during in (before * 55 / 100)..(before * 145 / 100),
                    )
                }
            } finally {
                image.recycle()
            }
        } finally {
            pointer(down, MotionEvent.ACTION_CANCEL, width * .77f, y)
        }
        await("返回", true)
    }

    @Test
    fun coldReadShowsOnlyInertPlaceholdersUntilTheRealBookIsReady() {
        // Gate only this in-memory database. No production delay, network or device data.
        val gate = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        executor.execute { gate.await(30, TimeUnit.SECONDS) }
        val dispatcher = executor.asCoroutineDispatcher()
        val db =
            Room.inMemoryDatabaseBuilder<LedgerDatabase>(runner.targetContext)
                .setDriver(BundledSQLiteDriver())
                .setQueryCoroutineContext(dispatcher)
                .build()
        try {
            WindowTestActivity.fixture = Store(db) to { _: String -> error("Unexpected network") }
            ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
                try {
                    for ((index, title) in listOf("添加交易", "统计", "记录", "设置", "添加交易").withIndex()) {
                        scenario.onActivity { activity ->
                            val vm = activity.model
                            if (index != 0) vm.select(index % 4)
                            val page = vm.presenter.render()
                            assertTrue(page.loading)
                            assertTrue(page.events.isEmpty() && page.inputs.isEmpty())
                            assertTrue(page.rows.all { "skeleton" in it[7] && "tap" !in it[7] })
                            assertEquals(index % 4 == 0, page.rows.any { it[0] == "sticky" })
                        }
                        waitFor("loading state on $title") {
                            val root = automation.rootInActiveWindow
                            find(root, LOADING_LEDGER, false) != null ||
                                find(root, "$title，$LOADING_LEDGER", false) != null
                        }
                        assertNull(find(automation.rootInActiveWindow, "记一笔支出", false))
                        assertNull(find(automation.rootInActiveWindow, "全部明细", true))
                        noCaptureError()
                    }
                } finally {
                    gate.countDown()
                }
                await("记一笔支出")
                assertNull(find(automation.rootInActiveWindow, LOADING_LEDGER, false))
                tap("收入")
                await("记一笔收入")
                scenario.onActivity {
                    assertFalse(it.model.session.quick.expense)
                    assertTrue(it.model.session.current.entries.isEmpty())
                }
            }
        } finally {
            WindowTestActivity.fixture = null
            gate.countDown()
            db.close()
            dispatcher.close()
        }
    }

    @Test
    fun composeDraftBackAndCloseShowOnePromptAboveTheSameEditor() {
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            scenario.onActivity { it.model.setUseGlass(false) }
            waitFor("Compose renderer") {
                var ready = false
                scenario.onActivity { ready = !it.window.decorView.nativeSurface() }
                ready
            }
            scenario.onActivity {
                it.model.session.quick.apply {
                    amount = "17.20"
                    details()
                }
            }
            await("记录支出")
            await("取消", true)
            SystemClock.sleep(450)
            tap("取消")
            await("保留这次输入？")
            tap("继续编辑")
            await("记录支出")
            // The IME, if open on this OS, consumes the first key. Never accept a lost sheet.
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            SystemClock.sleep(450)
            if (find(automation.rootInActiveWindow, "记录支出", true) != null)
                runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await("保留这次输入？")
            scenario.onActivity { assertEquals("add", it.model.modal?.route) }
            tap("保留草稿")
            await("记一笔支出")
            scenario.onActivity {
                assertEquals("17.20", it.model.session.drafts["add"]?.get("amount"))
                assertTrue(it.model.session.current.entries.isEmpty())
                assertNull(it.model.modal)
            }
        }
    }

    @Test
    fun composeFilterAndReceiptHaveOneSubmitAtTheBottom() {
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            scenario.onActivity { it.model.setUseGlass(false) }
            waitFor("Compose renderer") {
                var ready = false
                scenario.onActivity { ready = !it.window.decorView.nativeSurface() }
                ready
            }
            scenario.onActivity {
                it.model.session.demoMode(true)
                it.model.select(2)
            }
            await("每月工资待确认")
            SystemClock.sleep(500)
            val dueRow = await("每月工资待确认")
            fun returnedToUnfilteredLedger() {
                waitFor("return to original ledger") {
                    var ready = false
                    scenario.onActivity {
                        val vm = it.model
                        ready =
                            vm.modal == null &&
                                vm.tab == 2 &&
                                vm.stack.isEmpty() &&
                                !vm.session.search.active
                    }
                    ready
                }
            }
            fun onlySubmit(label: String) {
                await(label, true)
                SystemClock.sleep(500)
                val root = automation.rootInActiveWindow
                assertFalse(root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.isEditable == true)
                // Compose exposes virtual nodes. The platform text search can skip that subtree.
                fun matches(node: AccessibilityNodeInfo?): Int {
                    node ?: return 0
                    if (
                        node.isVisibleToUser &&
                            (node.text?.toString() == label ||
                                node.contentDescription?.toString() == label)
                    )
                        return 1
                    return (0 until node.childCount).sumOf { matches(node.getChild(it)) }
                }
                assertEquals("expected a single $label", 1, matches(root))
                val rect = await(label, true)
                val bounds = Rect()
                root.getBoundsInScreen(bounds)
                assertTrue(rect.centerY() > bounds.bottom - bounds.height() / 4)
            }
            tap("筛选流水")
            onlySubmit("显示 8 笔流水")
            assertNull(find(automation.rootInActiveWindow, "应用筛选", true))
            tap("显示 8 笔流水")
            returnedToUnfilteredLedger()
            // The sheet leaves in its own window. The previous hit area must work again
            // without a second tap, a scroll or a new accessibility tree.
            SystemClock.sleep(600)
            tap(dueRow)
            onlySubmit("确认到账")
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            returnedToUnfilteredLedger()
            scenario.onActivity {
                assertEquals(8, it.model.session.current.entries.size)
                assertNull(it.model.modal)
            }
        }
    }

    @Test
    fun reportDetailsOpenFromTheBlankSpaceInTheRow() {
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            tap("统计")
            await("全部明细")
            SystemClock.sleep(500)
            val row = await("全部明细")
            val x = (runner.targetContext.resources.displayMetrics.widthPixels * .62f).toInt()
            tap(Rect(x - 1, row.centerY() - 1, x + 1, row.centerY() + 1))
            await("期间明细")
            scenario.onActivity { assertEquals("reportList/all", it.model.stack.single().route) }
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await("全部明细")
        }
    }

    @Test
    fun categoryManagementCancelsInPlaceAndNeverDisablesOnFirstTap() {
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            scenario.onActivity { it.model.open("categories", "收支分类", true) }
            await("吃饭")
            SystemClock.sleep(450)
            scenario.onActivity {
                assertFalse(
                    "Browsing categories must not summon the keyboard",
                    ViewCompat.getRootWindowInsets(it.window.decorView)
                        ?.isVisible(WindowInsetsCompat.Type.ime()) == true,
                )
            }
            tap("吃饭")
            await("停用「吃饭」", true)
            scenario.onActivity {
                assertTrue("吃饭" in it.model.session.current.settings.expenseTags)
                assertFalse(it.model.presenter.render().overlayVisible)
            }
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            waitFor("cancel selection without dismissing category sheet") {
                find(automation.rootInActiveWindow, "停用「吃饭」", true) == null &&
                    find(automation.rootInActiveWindow, "吃饭", true) != null
            }
            tap("吃饭")
            tap("停用「吃饭」")
            waitFor("save only after confirmation") {
                var saved = false
                scenario.onActivity {
                    val session = it.model.session
                    saved = !session.saving && "吃饭" !in session.current.settings.expenseTags
                }
                saved
            }
            scenario.onActivity { assertEquals("categories", it.model.modal?.route) }
        }
    }

    @Test
    fun segmentedTitlesSurviveVulkanWeightChanges() {
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            var native = false
            scenario.onActivity { native = it.window.decorView.nativeSurface() }
            org.junit.Assume.assumeTrue("Requires UiUi labels", native)
            val labels = listOf(await("收入", true), await("支出", true))
            val light =
                runner.targetContext.resources.configuration.uiMode and
                    Configuration.UI_MODE_NIGHT_MASK != Configuration.UI_MODE_NIGHT_YES
            // Inspect the centers only. Do not count the lens rim, dividers or system bar.
            for ((index, targetLabel) in labels.withIndex()) {
                tap(targetLabel)
                repeat(7) { frame ->
                    val image = requireNotNull(automation.takeScreenshot())
                    try {
                        for ((position, rect) in labels.withIndex()) {
                            val w = rect.width() / 6
                            val h = rect.height() / 4
                            var ink = 0
                            for (x in rect.centerX() - w until rect.centerX() + w) {
                                for (y in rect.centerY() - h until rect.centerY() + h) {
                                    val green = image.getPixel(x, y) shr 8 and 255
                                    if (if (light) green < 90 else green > 185) ink++
                                }
                            }
                            assertTrue(
                                "Blank title $position in frame $frame switching to $index",
                                ink >= 18,
                            )
                        }
                    } finally {
                        image.recycle()
                    }
                }
                await(if (index == 0) "记一笔收入" else "记一笔支出")
            }
        }
    }

    @Test
    fun cancellingRecordMenuAcceptsTheFirstNewTouch() {
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            var native = false
            scenario.onActivity { native = it.window.decorView.nativeSurface() }
            org.junit.Assume.assumeTrue("Requires UiUi menus", native)
            tap("记录")
            val rounds =
                InstrumentationRegistry.getArguments()
                    .getString("menuRounds")
                    ?.toIntOrNull()
                    ?.coerceIn(2, 10) ?: 2
            repeat(rounds) { index ->
                val search = await("搜索流水", true, true)
                val more = await("更多操作", true, true)
                tap(more)
                await("筛选流水", true)
                if (index % 2 == 0) {
                    val window = Rect()
                    automation.rootInActiveWindow.getBoundsInScreen(window)
                    val down = SystemClock.uptimeMillis()
                    val x = window.width() * .08f
                    pointer(down, MotionEvent.ACTION_DOWN, x, window.height() * .72f)
                    pointer(down, MotionEvent.ACTION_UP, x, window.height() * .72f)
                } else {
                    runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                }
                // No idle/accessibility wait between the two gestures. System Back
                // and an outside tap travel through different dismissal paths.
                SystemClock.sleep(150)
                tap(search)
                await("搜索全部日期", true)
                runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                await("更多操作", true, true)
                scenario.onActivity {
                    assertEquals(2, it.model.tab)
                    assertNull(it.model.modal)
                    assertTrue(it.model.stack.isEmpty())
                }
            }
        }
    }

    @Test
    fun recordMenuSortsAndDismissesOneLayerAtATime() {
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            var native = false
            scenario.onActivity { native = it.window.decorView.nativeSurface() }
            org.junit.Assume.assumeTrue("Requires UiUi menus", native)
            scenario.onActivity { it.model.session.demoMode(true) }
            tap("记录")
            // The accessibility host also announces the open menu as "更多操作".
            // Only the actual toolbar button is clickable after dismissal.
            fun more() = await("更多操作", enabled = true, clickable = true)
            val source = more()
            assertFalse(Rect.intersects(source, await("搜索流水", true)))
            val reduced =
                Settings.Global.getFloat(
                    runner.targetContext.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1f,
                ) == 0f
            tap(source)
            await("筛选流水", true)
            assertNull(find(automation.rootInActiveWindow, "示例账本", true))
            if (!reduced) {
                tap("排序方式")
                await("最早在前", true)
                await("返回更多操作", true)
                runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                await("筛选流水", true)
                activate("排序方式")
            }
            activate("最早在前")
            tap(more())
            if (!reduced) tap("排序方式")
            waitFor("visible selected sort order") {
                find(automation.rootInActiveWindow, "最早在前", true)?.isChecked == true
            }
            if (!reduced) activate("返回更多操作")
            await("筛选流水", true)
            noCaptureError()
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            more()
            scenario.onActivity {
                assertEquals(2, it.model.tab)
                assertTrue(it.model.stack.isEmpty())
                assertNull(it.model.modal)
            }
            tap("收入")
            waitFor("income filter") {
                var selected = false
                scenario.onActivity { selected = it.model.session.search.type == "收入" }
                selected
            }
            await("工资", true)
            tap(more())
            tap("筛选流水")
            await("搜索全部日期", true)
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            more()
            scenario.onActivity {
                assertEquals("收入", it.model.session.search.type)
                assertEquals(2, it.model.tab)
                assertNull(it.model.modal)
            }
        }
    }

    @Test
    fun shortBookTabBarRecoversItsPixelsAfterSyncNavigation() {
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            var native = false
            scenario.onActivity { native = it.window.decorView.nativeSurface() }
            org.junit.Assume.assumeTrue("Requires the UiUi tab bar", native)
            tap("记录")
            await("连接 Notion")
            SystemClock.sleep(800)
            val labels = listOf("添加", "统计", "记录", "设置")
            // The navigation title also reads 记录. Only use buttons in the same tab row.
            val boxes = labels.map { await(it, enabled = true, clickable = true) }
            assertTrue(boxes.all { it.centerY() == boxes.first().centerY() })
            // The four virtual buttons still exist when a clipped glass capture has
            // erased the leading icon and text. Compare the settled pixels as well.
            fun pixels(): List<IntArray> {
                val screen = requireNotNull(automation.takeScreenshot())
                try {
                    return boxes.map { r ->
                        val w = r.width()
                        val h = r.height()
                        IntArray(w * h).also { screen.getPixels(it, 0, w, r.left, r.top, w, h) }
                    }
                } finally {
                    screen.recycle()
                }
            }
            val expected = pixels()
            repeat(3) { round ->
                tap("连接 Notion")
                await("返回", true)
                if (round == 0) checkInteractiveBack(boxes, expected[0])
                if (round == 1) runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK) else tap("返回")
                await("连接 Notion", true)
                SystemClock.sleep(600)
                val actual = pixels()
                boxes.indices.forEach { i ->
                    val original = expected[i]
                    val current = actual[i]
                    val changed =
                        original.indices.count { j ->
                            // The active tab is blue on white, so compare red as well as blue.
                            kotlin.math.abs((original[j] and 255) - (current[j] and 255)) > 42 ||
                                kotlin.math.abs(
                                    (original[j] shr 16 and 255) - (current[j] shr 16 and 255)
                                ) > 42
                        }
                    assertTrue(
                        "round $round: lost ${labels[i]} pixels ($changed of ${original.size})",
                        changed * 50 < original.size,
                    )
                }
            }
            tap("添加")
            await("记一笔支出")
        }
    }

    @Test
    fun uiuiCalendarCanReopenAfterCancellationAndKeepsOnlyConfirmedDates() {
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            var native = false
            scenario.onActivity {
                native = it.window.decorView.nativeSurface()
                it.model.session.reportDate = LocalDate(2024, 2, 10)
            }
            org.junit.Assume.assumeTrue("Requires UiUi calendar controls", native)
            tap("统计")
            tap("自选")
            await("2024年2月29日", true)
            tap("关闭")
            await("月", true)
            tap("自选")
            // The report underneath has three controls starting with the same
            // month. Require the sheet's day grid and the full wheel-toggle label.
            await("2024年2月29日", true)
            tap("2024年2月，选择年月")
            activate("2024年", AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            await("2023年2月，显示日历", true)
            activate("2023年", AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            await("2024年2月，显示日历", true)
            tap("选择日期")
            tap("2024年2月20日")
            await("开始日  2月20日", true)
            tap("2024年2月19日")
            await("结束日不能早于开始日")
            assertNull(find(automation.rootInActiveWindow, "应用日期范围", true))
            tap("下月")
            tap("2024年3月1日")
            await("结束日  3月1日", true)
            await("应用日期范围", true)
            tap("关闭")
            tap("继续编辑")
            await("2024年3月1日", true)
            scenario.onActivity { assertNull(it.model.session.customSpan) }
            noCaptureError()
            tap("应用日期范围")
            await("自选期间", true, clickable = true)
            scenario.onActivity {
                val span = requireNotNull(it.model.session.customSpan)
                assertEquals("2024-02-20", span.start.toString())
                assertEquals("2024-03-01", span.end.toString())
                assertFalse(it.model.session.drafts.containsKey("range"))
            }
            tap("自选")
            await("2024年2月20日", true)
            tap("关闭")
            await("自选期间", true, clickable = true)
            noCaptureError()
        }
    }

    @Test
    fun uiuiAlertKeepsTheEditorAndRestoresItOnCancelAndSystemBack() {
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            var native = false
            scenario.onActivity { native = it.window.decorView.nativeSurface() }
            org.junit.Assume.assumeTrue("Requires UiUi AlertController", native)
            scenario.onActivity {
                it.model.session.quick.apply {
                    amount = "48.20"
                    details()
                }
            }
            val close = await("关闭", true, clickable = true)
            assertNull(find(automation.rootInActiveWindow, "放弃草稿", true))
            tap(close)
            await("保留这次输入？")
            val cancel = await("继续编辑", true)
            val keep = await("保留草稿", true)
            val discard = await("放弃草稿", true)
            assertFalse(Rect.intersects(cancel, keep))
            assertFalse(Rect.intersects(discard, keep))
            assertFalse(Rect.intersects(cancel, discard))
            assertNull(find(automation.rootInActiveWindow, "记录支出", true))
            scenario.onActivity {
                assertEquals("add", it.model.modal?.route)
                assertTrue(it.model.stack.isEmpty())
            }
            noCaptureError()
            tap(cancel)
            await("关闭", true, clickable = true)
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await("保留这次输入？")
            scenario.recreate()
            await("保留草稿", true)
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await("关闭", true, clickable = true)
            scenario.onActivity {
                assertEquals("48.20", it.model.session.drafts["add"]?.get("amount"))
                assertTrue(it.model.session.current.entries.isEmpty())
            }
            tap("关闭")
            tap("保留草稿")
            await("记一笔支出")
            scenario.onActivity {
                assertNull(it.model.modal)
                assertEquals("48.20", it.model.session.drafts["add"]?.get("amount"))
                assertTrue(it.model.session.current.entries.isEmpty())
                it.model.open("add", "详细记账", true)
            }
            tap("关闭")
            tap("放弃草稿")
            await("记一笔支出")
            scenario.onActivity {
                assertNull(it.model.modal)
                assertNull(it.model.session.drafts["add"])
                assertTrue(it.model.session.current.entries.isEmpty())
            }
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

    private fun seedLargeReport(scenario: ActivityScenario<WindowTestActivity>) {
        val rows = syntheticReviewRows()
        scenario.onActivity { activity ->
            activity.model.session.save(close = false) { initial ->
                val pending = initial.edit(*rows.toTypedArray())
                pending.importLegacy(
                    rows.take(1959),
                    pending.activeAccounts.first(),
                    Direction.EXPENSE,
                )
            }
        }
        waitFor("1959 entries and 10 outstanding reviews") {
            var ready = false
            scenario.onActivity { activity ->
                val session = activity.model.session
                ready =
                    !session.saving &&
                        session.current.entries.size == 1959 &&
                        session.current.legacy.size == 10
            }
            ready
        }
    }

    @Test
    fun rapidReportRangesKeepRenderingAndAcceptTheNextTap() {
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            var native = false
            scenario.onActivity { native = it.window.decorView.nativeSurface() }
            org.junit.Assume.assumeTrue("Requires UiUi content transitions", native)
            seedLargeReport(scenario)
            tap("统计")
            await("全部明细", true)
            val ranges = listOf(Range.DAY, Range.WEEK, Range.MONTH, Range.YEAR)
            val periods = ranges.map { await(it.label, true, true) }
            val records = await("记录", true, true)
            val rounds =
                InstrumentationRegistry.getArguments()
                    .getString("rangeRounds")
                    ?.toIntOrNull()
                    ?.coerceIn(1, 10) ?: 3
            // Keep the same coordinates and do not wait for UiUi, accessibility, or
            // another frame between taps. A full settle would hide this failure.
            repeat(rounds) {
                for (index in listOf(0, 1, 2, 3, 2, 1, 0, 3)) tap(periods[index])
            }
            var title = ""
            waitFor("last report range") {
                var ready = false
                scenario.onActivity {
                    val session = it.model.session
                    ready = session.range == Range.YEAR
                    title = session.span().label
                }
                ready
            }
            await(title)
            await("支出趋势")
            noCaptureError()
            // Also exercise the second segment with changing chart height.
            val income = await("收入", true, true)
            val expense = await("支出", true, true)
            repeat(4) {
                tap(income)
                tap(expense)
            }
            tap(income)
            await("本期暂无收入")
            tap(expense)
            await("支出趋势")
            // Leave while the lower blocks are still moving and restore the cached tab.
            tap(periods[0])
            tap(records)
            await("搜索流水", true)
            tap("统计")
            await("全部明细", true)
            var day = ""
            scenario.onActivity {
                assertEquals(Range.DAY, it.model.session.range)
                assertFalse(it.model.session.incomeChart)
                day = it.model.session.span().label
                assertTrue(it.window.decorView.nativeSurface())
                assertTrue(it.model.useGlass)
                assertEquals(1959, it.model.session.current.entries.size)
                assertEquals(10, it.model.session.current.legacy.size)
            }
            await(day)
            noCaptureError()
        }
    }

    @Test
    fun revisitTabsAfterLargeImport() {
        // WindowTestActivity owns a fresh, disposable database. Keep a full month of records
        // in view, including the pending review banner, without opening the user's ledger.
        val rounds =
            InstrumentationRegistry.getArguments()
                .getString("tabRounds")
                ?.toIntOrNull()
                ?.coerceIn(2, 8) ?: 2
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            var native = false
            scenario.onActivity { native = it.window.decorView.nativeSurface() }
            seedLargeReport(scenario)

            fun visit(label: String, destination: String, index: Int) {
                tap(label)
                await(destination)
                scenario.onActivity { assertEquals(index, it.model.tab) }
                // Separate the animations for NAGlass. Timing varies across graphics drivers,
                // so the test checks each destination, not a device-specific millisecond limit.
                SystemClock.sleep(1100)
            }
            repeat(rounds) {
                visit("统计", "全部明细", 1)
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
            var inGlass = false
            scenario.onActivity { inGlass = it.window.decorView.nativeSurface() }
            tap(if (inGlass) "返回" else "返回核对列表")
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
                // Android 8 can keep the activity as the active accessibility window while
                // the IME leaves a separate Compose sheet. Look in the actual visible sheet
                // before dropping the interactive-windows flag.
                waitFor("only one exception is added") {
                    var ok = false
                    scenario.onActivity {
                        val book = it.model.session.current
                        ok = book.legacy.size == 9 && book.totals(book.entries).expense == 235880L
                    }
                    ok
                }
                waitFor("remaining review item after the keyboard closes") {
                    keyboardTop() == null &&
                        automation.windows.any { window ->
                            window.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                                find(window.root, "待核小数", true) != null
                        }
                }
            } finally {
                info.flags = flags
                automation.serviceInfo = info
            }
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
    fun originalConnectionPreviewsBeforeWritingAndCanReturnToReadOnly() {
        fun reveal(label: String) {
            SystemClock.sleep(450)
            repeat(4) {
                val bounds = Rect()
                var visible = false
                // Compose can remove the dialog window before accessibility has
                // reattached to the activity. Never send a swipe during that gap.
                waitFor("active app window while revealing $label") {
                    val root = automation.rootInActiveWindow ?: return@waitFor false
                    if (root.packageName?.toString() != target) return@waitFor false
                    if (find(root, "使用 Notion 版本", false) != null) return@waitFor false
                    root.getBoundsInScreen(bounds)
                    visible = find(root, label, true, true) != null
                    !bounds.isEmpty
                }
                if (visible) return
                val down = SystemClock.uptimeMillis()
                val x = bounds.exactCenterX()
                pointer(down, MotionEvent.ACTION_DOWN, x, bounds.height() * .76f)
                for (i in 1..16) {
                    SystemClock.sleep(14)
                    pointer(down, MotionEvent.ACTION_MOVE, x, bounds.height() * (.76f - i * .027f))
                }
                pointer(down, MotionEvent.ACTION_UP, x, bounds.height() * .33f)
                SystemClock.sleep(570)
            }
        }
        OriginalDeviceFixture(runner.targetContext).use { fixture ->
            ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
                await("记一笔支出")
                tap("设置")
                tap("Notion 同步")
                tap("启用原库双向同步")
                await("查找已授权的明细库")
                reveal("预览同步")
                tap("预览同步")
                await("待上传新流水")
                assertEquals(0, fixture.schemaChanges)
                assertEquals(0, fixture.uploads)
                tap("返回")
                await("查找已授权的明细库")
                assertEquals(0, fixture.schemaChanges)
                reveal("预览同步")
                tap("预览同步")
                await("待上传新流水")
                reveal("启用并补传 1 笔")
                tap("启用并补传 1 笔")
                waitFor("only the posted CNY expense was synchronized") {
                    var done = false
                    scenario.onActivity {
                        val s = it.model.session
                        done = !s.busy && s.originalMode && s.originalQueue?.pending == 0
                    }
                    done
                }
                assertEquals(2, fixture.schemaChanges)
                assertEquals(1, fixture.uploads)
                // Change the same expense on both sides. Open the actual sheet with the
                // conflicting document, and verify that no amount changes before the choice.
                fixture.changeRemoteAmount()
                scenario.onActivity {
                    it.model.session.save(close = false) { book ->
                        val row = book.entries.single { !it.pending }
                        book.edit(row.copy(minor = 1800L))
                    }
                }
                waitFor("both versions retained for review") {
                    var waiting = false
                    scenario.onActivity {
                        val s = it.model.session
                        waiting = !s.busy && s.originalQueue?.conflicts?.size == 1
                    }
                    waiting
                }
                var lastSync = 0L
                scenario.onActivity {
                    val s = it.model.session
                    assertEquals(1800L, s.current.entries.single { !it.pending }.minor)
                    lastSync = requireNotNull(s.legacyLink?.original).lastSync
                    val doc = requireNotNull(s.originalQueue).conflicts.single()
                    it.model.open("originalConflict/${doc.id}", "选择流水版本", true)
                }
                await("保留本机版本")
                // Compose exposes the label before the sheet has finished sliding.
                // Keep the real touch, but don't aim it at a moving button.
                var choice = Rect()
                var stable = 0
                waitFor("Notion action at a stable position") {
                    val bounds = Rect()
                    find(automation.rootInActiveWindow, "使用 Notion 版本", true)
                        ?.getBoundsInScreen(bounds)
                    stable = if (!bounds.isEmpty && bounds == choice) stable + 1 else 0
                    choice = bounds
                    stable >= 2
                }
                tap(choice)
                // Pause is intentionally disabled while the automatic sync is re-checking
                // the choice. Wait for its actual receipt and verify the persisted result.
                waitFor("automatic sync confirmed only the chosen amount") {
                    var resolved = false
                    scenario.onActivity {
                        val s = it.model.session
                        resolved =
                            it.model.modal == null &&
                                !s.saving &&
                                !s.busy &&
                                (s.legacyLink?.original?.lastSync ?: 0L) > lastSync &&
                                s.originalQueue?.pending == 0 &&
                                s.originalQueue?.conflicts?.isEmpty() == true &&
                                s.current.entries.single { !it.pending }.minor == 2500L &&
                                s.current.entries.single { it.pending }.minor == 1234L
                    }
                    resolved
                }
                assertEquals(1, fixture.uploads)
                reveal("暂停双向同步")
                tap("暂停双向同步")
                tap("暂停")
                await("启用原库双向同步")
                scenario.onActivity {
                    assertFalse(it.model.session.originalMode)
                    assertEquals(2, it.model.session.current.entries.size)
                    assertEquals(2, it.model.session.legacyLink?.sources?.size)
                }
            }
        }
    }

    @Test
    fun mixedIncomeReviewPostsTheNegativeRowAsExpense() {
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            val date = LocalDate(2026, 11, 1)
            val salary = Legacy("pay", "工资", "200", "工资", date, source = "sample")
            val fee = Legacy("fee", "手续费", "-3.45", "其他", date, source = "sample")
            scenario.onActivity { activity ->
                activity.model.session.save(
                    close = false,
                    after = { activity.model.open("legacyReview", "旧账核对", true) },
                ) {
                    it.edit(salary, fee)
                }
            }
            choose("收支方向")
            choose("收入")
            await("导入 2 笔收支")
            await("收入 · 1 笔")
            await("支出 · 1 笔")
            noCaptureError()
            choose("导入 2 笔收支")
            waitFor("mixed sign amounts and balance") {
                var posted = false
                scenario.onActivity {
                    val book = it.model.session.current
                    posted =
                        book.legacy.isEmpty() &&
                            book.entries.size == 2 &&
                            book.totals(book.entries).income == 20000L &&
                            book.totals(book.entries).expense == 345L &&
                            book.balance(book.accounts.single().id) == 19655L
                }
                posted
            }
        }
    }

    @Test
    fun negativeIncomeRequiresExplicitConfirmationAndKeepsTheLocalNote() = withInteractiveWindows {
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            val day = LocalDate(2026, 11, 1)
            val raw = Legacy("fee", "手续费", "-3.45", "其他", day, source = "sample", edited = "v1")
            scenario.onActivity { activity ->
                activity.model.session.save(
                    close = false,
                    after = { activity.model.open("sync", "Notion 同步", false) },
                ) { book ->
                    val old =
                        Entry(
                            "import:fee",
                            Direction.INCOME,
                            day,
                            book.accounts.single().id,
                            345,
                            "其他",
                            "本机保留的备注",
                            legacyPage = raw.page,
                            legacyRevision = raw.edited,
                        )
                    book.edit(raw, old)
                }
            }
            await("负数收入待核对")
            choose("改为支出 · 1 笔")
            await("确认改为支出")
            choose("取消")
            await("改为支出 · 1 笔")
            scenario.onActivity {
                val session = it.model.session
                assertEquals(345L, session.incomeCorrections.single().total)
                assertEquals(Direction.INCOME, session.current.entries.single().direction)
            }
            choose("改为支出 · 1 笔")
            choose("确认改为支出")
            waitFor("same imported entry after explicit confirmation") {
                var done = false
                scenario.onActivity {
                    val session = it.model.session
                    val book = session.current
                    val row = book.entries.single()
                    done =
                        !session.saving &&
                            session.incomeCorrections.isEmpty() &&
                            row.direction == Direction.EXPENSE &&
                            row.legacyPage == raw.page &&
                            row.id == "import:fee" &&
                            row.note == "本机保留的备注" &&
                            book.documents[raw.id]?.effective == raw &&
                            book.balance(row.account) == -345L
                }
                done
            }
            waitFor("no repeated correction") {
                val root = automation.rootInActiveWindow ?: return@waitFor false
                root.packageName?.toString() == target &&
                    find(root, "改为支出 · 1 笔", false) == null &&
                    find(root, "确认改为支出", false) == null
            }
        }
    }

    // On API 26 a Compose AlertDialog owns a second accessibility window.
    // Track both windows so the active root follows focus back to the activity on cancel.
    private fun withInteractiveWindows(test: () -> Unit) {
        val info = automation.serviceInfo
        val flags = info.flags
        try {
            info.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automation.serviceInfo = info
            test()
        } finally {
            info.flags = flags
            automation.serviceInfo = info
        }
    }

    private fun choose(label: String) {
        // Compose exposes the sheet before its entrance ends, and can briefly
        // expose the old window while an alert exits. A non-clickable row is
        // also expected while the foreground sync owns the connection.
        var last = Rect()
        var stableSince = 0L
        waitFor("settled, actionable $label") {
            val rect = Rect()
            // Compose can expose the label as a child of the clickable row.
            var node = find(automation.rootInActiveWindow, label, true)
            while (node != null && !node.isClickable) node = node.parent
            if (node?.isEnabled == true) node.getBoundsInScreen(rect)
            if (rect != last) {
                stableSince = SystemClock.uptimeMillis()
                last = rect
            }
            !rect.isEmpty && SystemClock.uptimeMillis() - stableSince >= 250
        }
        tap(last)
    }

    @Test
    fun reviewTrashRequiresConfirmationAndDoesNotPostZero() {
        OriginalDeviceFixture(runner.targetContext, review = true).use { fixture ->
            ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
                await("记一笔支出")
                scenario.onActivity { it.model.open("legacyReview", "旧账核对", true) }
                choose("零元样例")
                await("核实金额")
                choose("删除记录")
                await("移入回收站", true)
                choose("取消")
                await("核实金额")
                assertEquals(0, fixture.trashed)
                scenario.onActivity { assertEquals(1, it.model.session.current.legacy.size) }
                choose("删除记录")
                choose("移入回收站")
                waitFor("dismissed review after confirming one trashed page") {
                    var closed = false
                    scenario.onActivity {
                        closed = it.model.modal == null && !it.model.session.busy
                    }
                    closed && fixture.trashed == 1
                }
                await("记一笔支出")
                scenario.onActivity {
                    assertTrue(it.model.session.current.legacy.isEmpty())
                    assertTrue(it.model.session.current.entries.isEmpty())
                }
                assertEquals(1, fixture.trashed)
                assertEquals(0, fixture.uploads)
                assertEquals(0, fixture.schemaChanges)
            }
        }
    }

    @Test
    fun recreatedDatePickerReturnsThroughTheReviewAndNeverPostsTheException() {
        ActivityScenario.launch(WindowTestActivity::class.java).use { scenario ->
            await("记一笔支出")
            var native = false
            scenario.onActivity { native = it.window.decorView.nativeSurface() }
            org.junit.Assume.assumeTrue("Requires UiUi nested sheets", native)
            val rows = syntheticReviewRows().subList(1959, 1961)
            scenario.onActivity { activity ->
                activity.model.session.save(
                    close = false,
                    after = { activity.model.open("legacyReview", "旧账核对", true) },
                ) {
                    it.edit(*rows.toTypedArray())
                }
            }
            tap("待核金额")
            val before = await("核实金额", true)
            assertNull(find(automation.rootInActiveWindow, "删除记录", false))
            tap("发生日期")
            val today = await("今天", true)
            scenario.recreate()
            assertEquals(today, await("今天", true))
            tap("返回")
            assertEquals(before, await("核实金额", true))
            tap("返回")
            await("待核小数", true)
            tap("关闭")
            await("记一笔支出")
            assertNull(find(automation.rootInActiveWindow, "记一笔支出", true))
            scenario.onActivity {
                assertEquals(2, it.model.session.current.legacy.size)
                assertTrue(it.model.session.current.entries.isEmpty())
            }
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
