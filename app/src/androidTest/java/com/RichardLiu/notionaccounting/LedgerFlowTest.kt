package com.RichardLiu.notionaccounting

import accounting.androidStore
import accounting.model.*
import accounting.model.Range
import accounting.ui.LegacyAccess
import accounting.ui.QuickCapture
import accounting.ui.Reminder
import accounting.ui.V1Connection
import accounting.ui.network
import accounting.ui.syncStatus
import android.app.Application
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.FutureTask
import kotlinx.datetime.LocalDate
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The same offline fixture exercises the presenter and both physical window renderers. */
internal fun syntheticReviewRows(): List<Legacy> {
    val day = today()
    return List(1969) { index ->
        val raw =
            when (index) {
                in 0 until 1959 -> "-1.20"
                1960 -> "1.234"
                else -> "0"
            }
        val tag =
            when (index) {
                1959 -> "待核金额"
                1960 -> "待核小数"
                else -> listOf("餐饮", "交通", "日用", "零食")[index % 4]
            }
        Legacy("example-$index", "", raw, tag, day, source = "old")
    }
}

/**
 * Exercise the same frame events as UiUi taps, picker selections and Android IME commits. The
 * actual native surface is covered by the separate on-device rendering checks. No production
 * records, secrets, notifications or network calls are used here.
 */
@RunWith(AndroidJUnit4::class)
class LedgerFlowTest {
    private val app
        get() = ApplicationProvider.getApplicationContext<Application>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val file = "test-${UUID.randomUUID()}.db"
    private val oldToken = "synthetic-${UUID.randomUUID()}"
    private val importedToken = "synthetic-backup-${UUID.randomUUID()}"
    private val importedDatabase = UUID.randomUUID().toString().replace("-", "")
    private var pendingV1: LegacyAccess? = null
    private var secretWrites = 0
    private lateinit var model: MobileModel
    private lateinit var presenter: GlassPresenter
    private var backup: String? = null

    private fun <T> main(action: () -> T): T {
        val task = FutureTask<T> { action() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    @Before
    fun start() {
        main {
            model =
                object : MobileModel(app, androidStore(app, file)) {
                    override fun alerts(values: List<Reminder>, requestPermission: Boolean) = Unit

                    override fun previousDatabase(): String? = null

                    override fun previousSummary(weekly: Boolean) = weekly

                    override fun secret(slot: String) = oldToken.takeIf { slot == "v1" }

                    override fun saveSecret(slot: String, value: String): Boolean {
                        secretWrites++
                        return false
                    }

                    override fun pickV1Backup(form: LegacyAccess) {
                        pendingV1 = form
                    }

                    override fun finishLegacyMigration(token: String) =
                        error("Unexpected migration")

                    override fun chooseBackup() {
                        session.readBackup(requireNotNull(backup))
                    }

                    override fun saveBackup(contents: String) {
                        backup = contents
                    }
                }
            presenter = GlassPresenter(model)
        }
        settled()
        assertEquals("quick", main { presenter.render().route })
    }

    @After
    fun stop() {
        if (::model.isInitialized) main { model.session.close() }
        app.deleteDatabase(file)
    }

    private fun settled(ready: () -> Boolean = { true }) {
        val end = SystemClock.elapsedRealtime() + 12_000
        while (SystemClock.elapsedRealtime() < end) {
            if (
                main {
                    val session = model.session
                    check(!session.failure) { "Test database could not be loaded" }
                    session.book != null && !session.saving && !session.busy && ready()
                }
            )
                return
            // Room dispatches its transactions to a worker thread.
            SystemClock.sleep(15)
        }
        fail("The isolated ledger did not settle")
    }

    private fun event(label: String, kind: String? = null, value: String = "") {
        main {
            val page = presenter.render()
            val target =
                page.rows.firstOrNull { row ->
                    row[2] == label && (kind == null || row[0] == kind) && row[1] in page.events
                }
            check(target != null) { "No active $kind «$label» on ${page.route}" }
            page.events.getValue(target[1])(value)
        }
        settled()
    }

    private fun tap(label: String) = event(label)

    private fun field(label: String, value: String) = event(label, "input", value)

    private fun direction(income: Boolean) = event("", "direction", if (income) "0" else "1")

    private fun tab(index: Int) = main { model.select(index) }

    private fun back() = main {
        val hook = presenter.render().back
        if (hook == null) model.close() else hook()
    }

    private fun snapshot() = main { model.session.current }

    private fun layoutKey() = main {
        presenter.frame(presenter.render()).first()[12].also { assertTrue(it.isNotBlank()) }
    }

    private fun has(label: String) = main { presenter.render().rows.any { it[2] == label } }

    @Test
    fun customPeriodKeepsNavigationSeparateFromDatesAndAppliesOnlyOnConfirmation() {
        fun open() = event("", "segment", Range.CUSTOM.ordinal.toString())
        fun calendar() = main { presenter.render().rows.single { it[0] == "dateRange" } }
        fun choose(command: String) = event(calendar()[2], "dateRange", command)
        fun span() = main { model.session.customSpan }
        tab(1)
        main { model.session.reportDate = LocalDate(2024, 2, 13) }
        open()
        assertEquals("29", calendar()[10])
        choose("toggle")
        choose("month:13")
        choose("year:1899")
        assertEquals("2024-02", calendar()[3])
        choose("month:12")
        choose("year:2023")
        tap("选择日期")
        assertEquals("2023-12", calendar()[3])
        choose("day:2024-02-29") // late event from the previous month
        assertNull(main { presenter.render().back })
        back()
        assertNull(main { model.modal })
        open()
        choose("previous")
        choose("previous")
        choose("day:2023-12-31")
        assertEquals("1", main { presenter.render().rows.first { it[0] == "segment" }[3] })
        choose("day:2023-12-30")
        assertTrue(has("结束日不能早于开始日"))
        assertTrue(
            main {
                val p = presenter.render()
                p.rows.single { it[0] == "sticky" }[1] !in p.events
            }
        )
        choose("next")
        choose("next")
        choose("day:2024-02-29")
        assertFalse(has("结束日不能早于开始日"))
        assertNull(span())
        back()
        tap("保留草稿")
        assertNull(span())
        open()
        assertEquals("2023-12-31", calendar()[12])
        assertEquals("2024-02-29", calendar()[13])
        tap("应用日期范围")
        val applied = Span(LocalDate(2023, 12, 31), LocalDate(2024, 2, 29))
        assertEquals(applied, span())
        assertEquals(Range.CUSTOM, main { model.session.range })
        assertNull(main { model.session.drafts["range"] })
        tap("自选期间")
        val today = main { model.session.day }
        for ((key, length) in
            listOf("yesterday" to 1, "today" to 1, "seven" to 7, "thirty" to 30)) {
            choose(key)
            val end = if (key == "yesterday") today.shift(-1) else today
            assertEquals(end.shift(1 - length).toString(), calendar()[12])
            assertEquals(end.toString(), calendar()[13])
        }
        back()
        val stale = main {
            val prompt = presenter.render()
            val discard = prompt.rows.single { it[2] == "放弃草稿" }
            prompt.events.getValue(discard[1])
        }
        tap("继续编辑")
        main { stale("") }
        assertEquals(today.toString(), calendar()[13])
        back()
        tap("放弃草稿")
        assertEquals(applied, span())
        assertNull(main { model.session.drafts["range"] })
    }

    @Test
    fun tileKeepsMainDraftAndNavigationAndCommitsOnlyOnce() {
        field("金额", "32.10")
        field("备注（可选）", "未保存")
        tab(3)
        val original = snapshot()
        val notices = mutableListOf<String>()
        var cancellations = 0
        val tile = TileEntry(model.session, { cancellations++ }) { notices += it }
        val popup = GlassPresenter(model, tile)
        val mainPage = main { presenter.render().surfaceId }
        main {
            val sheet = popup.render()
            val rows = popup.frame(sheet)
            assertEquals("quickTile", sheet.route)
            assertTrue(rows.first()[7].contains("popup"))
            assertEquals(1, sheet.inputs.size)
            assertEquals("", tile.form.amount)
            val keypad = rows.single { it[0] == "keypad" }
            val tap = sheet.events.getValue(keypad[1])
            tap("-1")
            tap("12")
            assertEquals("", tile.form.amount)
            listOf("1", "8", ".", "8", "6", "7").forEach {
                tap(keypad.drop(9).indexOf(it).toString())
            }
            assertEquals("18.867", tile.form.amount)
            assertFalse(tile.form.ready)
            assertTrue(tile.amountError.isNotBlank())
            tile.submit()
            assertFalse(model.session.saving)
            tap("11")
            tile.form.expense = false
            tile.form.note = "  小窗  "
            tile.submit()
            tile.submit()
        }
        settled { tile.submitted }
        main {
            tile.submit()
            assertEquals(1, notices.size)
            assertEquals(0, cancellations)
            assertEquals(3, model.tab)
            assertEquals(mainPage, presenter.render().surfaceId)
            assertEquals("32.10", model.session.quick.amount)
            assertEquals("未保存", model.session.quick.note)
            assertNull(model.session.editedEntry)
        }
        val saved = snapshot().entries.single()
        assertEquals(Direction.INCOME, saved.direction)
        assertEquals(1886L, saved.minor)
        assertEquals("小窗", saved.note)
        assertEquals(today(original.settings.zone), saved.date)
    }

    @Test
    fun cancellingTileAndItsPickerLeavesTheOpenEditorAndLedgerAlone() {
        val yen = Account(name = "日元", currency = "JPY")
        main { model.session.save(close = false) { it.edit(yen) } }
        settled { yen in model.session.current.activeAccounts }
        val before = snapshot()
        main {
            model.open("add", "详细记账", true)
            val editor = presenter.render()
            var closed = 0
            val tile = TileEntry(model.session, { closed++ }) { fail("Unexpected save") }
            val popup = GlassPresenter(model, tile)
            val sheet = popup.render()
            val row = sheet.rows.single { it[0] == "category" }
            sheet.events.getValue(row[1])("")
            val choice = popup.render()
            assertTrue(choice.overlayVisible)
            requireNotNull(choice.back).invoke()
            assertEquals(0, closed)
            assertFalse(popup.render().overlayVisible)
            tile.form.selectedAccount = before.activeAccounts.first { it.currency == "CNY" }.id
            tile.press(".")
            tile.press("1")
            assertEquals("0.1", tile.form.amount)
            val list = popup.render()
            list.events.getValue(list.rows.single { it[2] == "账户" }[1])("")
            val picker = popup.render()
            picker.events.getValue(picker.rows.single { it[2].startsWith("日元") }[1])("")
            assertEquals(yen.id, tile.form.account.id)
            assertEquals("清空", tile.keys[9])
            assertFalse(tile.form.ready)
            tile.press("清空")
            tile.press("5")
            assertTrue(tile.form.ready)
            requireNotNull(popup.render().back).invoke()
            assertEquals(1, closed)
            assertEquals(editor.surfaceId, presenter.render().surfaceId)
            assertEquals("add", model.modal?.route)
            assertSame(before, model.session.current)
        }
    }

    @Test
    fun confirmationKeepsTheUnderlyingFrameAndRejectsStaleActions() {
        tab(3)
        val before = main { presenter.render().surfaceId }
        tap("体验示例账本")
        main {
            val page = presenter.render()
            val rows = presenter.frame(page)
            assertEquals("settings", rows.first()[1])
            assertEquals("0", rows.first()[10])
            assertTrue(rows.any { it[2] == "液态玻璃" })
            val alert = rows.last()
            assertEquals("alert", alert[0])
            assertEquals("打开示例账本？", alert[2])
            assertEquals("打开", alert[4])
            assertEquals("取消", alert[11])
            page.events.getValue(alert[10])("")
            page.events.getValue(alert[9])("")
            assertFalse(model.session.demo)
            assertEquals(before, presenter.render().surfaceId)
        }
    }

    @Test
    fun routineStatusesStayNeutralAndTheReportHasOneDetailsRoute() {
        for (enabled in listOf(true, false)) {
            for (access in listOf(true, false)) for (notifications in
                listOf(true, false)) for (channel in listOf(true, false)) {
                val status = PaymentStatus(enabled, access, notifications, channel)
                assertEquals(
                    enabled && !(access && notifications && channel),
                    status.needsAttention,
                )
            }
        }
        tab(3)
        main {
            val rows = presenter.render().rows
            for (name in listOf("快捷记账", "付款提醒", "Notion 同步")) {
                val row = rows.single { it[2] == name }
                assertEquals("normal", row[6])
                assertTrue("tap" in row[7])
            }
            for (name in listOf("收入计划", "最近删除")) {
                assertEquals("", rows.single { it[2] == name }[3])
            }
        }
        tab(1)
        for ((range, reset) in
            listOf(
                Range.DAY to "今天",
                Range.WEEK to "本周",
                Range.MONTH to "本月",
                Range.YEAR to "今年",
            )) {
            main {
                model.session.range = range
                val page = presenter.render()
                assertEquals(reset, page.rows.single { it[0] == "period" }[10])
                assertFalse(page.rows.any { it[2] == "期间明细" })
                assertEquals("0 笔", page.rows.single { it[2] == "全部明细" }[3])
            }
        }
        tap("全部明细")
        assertEquals("reportList/all", main { presenter.render().route })
    }

    @Test
    fun localErrorsDoNotCreateOrEraseNotionWarnings() {
        val session = model.session
        main {
            session.network("本地恢复", notion = false) { error("无法恢复副本") }
        }
        settled()
        main {
            assertEquals("无法恢复副本", session.message)
            assertFalse(session.syncStatus().warning)
            session.network("检查连接", silent = true) { error("未授权该账本") }
        }
        settled()
        main {
            assertTrue(session.syncStatus().warning)
            assertEquals("请检查连接", session.syncStatus().text)
            session.network("参考价", notion = false) { error("参考价不可用") }
        }
        settled()
        tab(2)
        main {
            assertEquals("参考价不可用", session.message)
            val rows = presenter.render().rows
            assertEquals("未授权该账本", rows.single { it[2] == "Notion 操作未完成" }[4])
            assertFalse(rows.any { it[2] == "连接 Notion" })
            session.network("重试连接") {}
        }
        settled()
        main {
            assertFalse(session.syncStatus().warning)
            assertEquals(1, presenter.render().rows.count { it[2] == "连接 Notion" })
        }
    }

    @Test
    fun switchingCategoryDirectionInvalidatesTheOldDeactivation() {
        val before = snapshot().settings
        tab(3)
        tap("收支分类")
        tap("吃饭")
        val oldAction = main {
            val sheet = presenter.render()
            assertNull(sheet.alertRow())
            sheet.events.getValue(sheet.rows.single { it[2] == "停用「吃饭」" }[1])
        }
        event("", "segment", "1")
        assertFalse(has("停用「吃饭」"))
        main { oldAction("") }
        settled()
        assertEquals(before, snapshot().settings)
    }

    @Test
    fun glassSettingTracksTheActiveRendererAndPermitsRetry() {
        val initial = snapshot()
        var glassSupported = true
        val modeRequests = mutableListOf<Boolean>()
        main {
            model.rendererChange = {
                modeRequests += model.useGlass
                if (model.useGlass && !glassSupported) model.glassFailed()
            }
        }
        field("金额", "32.10")
        tab(3)

        fun checkSwitch(checked: Boolean, hint: String) = main {
            val page = presenter.render()
            assertEquals("settings", page.route)
            val row = page.rows.single { it[2] == "液态玻璃" }
            assertEquals("toggle", row[0])
            assertTrue(row[1] in page.events)
            assertEquals(if (checked) "1" else "0", row[3])
            assertTrue(row[4].contains(hint))
            assertTrue(page.rows.indexOf(row) < page.rows.indexOfFirst { it[2] == "Notion 同步" })
        }

        checkSwitch(true, "Compose 流畅模式")
        event("液态玻璃", "toggle", "0")
        checkSwitch(false, "UiUi")
        main { glassSupported = false }
        tap("液态玻璃")
        checkSwitch(false, "重试")
        main { glassSupported = true }
        event("液态玻璃", "toggle", "1")
        checkSwitch(true, "Compose 流畅模式")
        assertEquals(listOf(false, true, true), main { modeRequests.toList() })
        tab(0)
        assertTrue(main { "32.10" in presenter.render().inputs.values })
        assertSame(initial, snapshot())
        assertEquals(0, secretWrites)
    }

    @Test
    fun recordCommandsKeepFiltersAndTotalsAndIgnoreDismissedActions() {
        main { model.session.demoMode(true) }
        tab(2)
        val original = snapshot()
        fun commands() = main {
            val page = presenter.render()
            val anchor = page.rows.single { it[2] == "更多操作" }[1]
            page.events.getValue(anchor)("")
            val menu = presenter.render()
            val header = presenter.frame(menu).first()
            assertTrue(menu.commandMenu)
            assertEquals(anchor, header[11])
            assertEquals(menu.surfaceId.toString(), header[4])
            assertEquals(2, menu.rows.count { "option" in it[7] })
            assertTrue(menu.rows.all { "command" in it[7] })
            menu
        }
        fun amounts() = main {
            val balance = presenter.render().rows.single { it[0] == "balance" }
            listOf(balance[3], balance[9], balance[10])
        }
        fun entries() = main {
            presenter.render().rows.filter { it[0] == "line" && it[3].endsWith(" CNY") }
        }
        val total = amounts()
        val before = entries().map { it[2] }
        assertTrue(before.size > 1)
        val cancelled = commands()
        back()
        main {
            val oldKey = cancelled.rows.single { it[2] == "隐藏金额" }[1]
            cancelled.events.getValue(oldKey)("")
            assertFalse(model.session.mask)
        }
        commands()
        tap("最早在前")
        assertEquals(before.reversed(), entries().map { it[2] })
        assertEquals(total, amounts())
        assertEquals("✓", commands().rows.single { it[2] == "最早在前" }[3])
        tap("按日期分组")
        assertTrue(entries().all { it[4].matches(Regex("""\d{4}-\d\d-\d\d · .+""")) })
        assertEquals(total, amounts())
        commands()
        tap("查看全部日期")
        event("", "segment", "2")
        assertTrue(has("工资"))
        assertFalse(has("吃饭"))
        assertEquals(Search(type = "收入", allTime = true), main { model.session.search })
        commands()
        tap("只看所选月份")
        assertEquals(Search(type = "收入"), main { model.session.search })
        event("", "segment", "0")
        commands()
        tap("隐藏金额")
        assertTrue(amounts().all { it == "••••••" })
        assertTrue(entries().all { it[3].startsWith("••••••") })
        commands()
        tap("显示金额")
        assertEquals(total, amounts())
        commands()
        tap("筛选流水")
        assertEquals("filter", main { model.modal?.route })
        back()
        assertTrue(has("更多操作"))
        assertSame(original, snapshot())
        assertEquals(0, secretWrites)
    }

    @Test
    fun recordsSortBeforePaginationAndKeepTheSelectedOrderAcrossMonths() {
        val rows = syntheticReviewRows().take(1959)
        main {
            model.session.save(close = false) { book ->
                val pending = book.edit(*rows.toTypedArray())
                pending.importLegacy(rows, pending.activeAccounts.first(), Direction.EXPENSE)
            }
        }
        settled { model.session.current.entries.size == rows.size }
        val entries = snapshot().entries
        tab(2)
        fun displayed() = main {
            presenter.render().rows.filter { it[3] == "−1.20 CNY" }.map { it[2] }
        }
        assertEquals(entries.take(50).map { it.category }, displayed())
        tap("更多操作")
        tap("最早在前")
        val expected = entries.asReversed().take(50).map { it.category }
        assertEquals(expected, displayed())
        tap("共 1959 条")
        tap("第 2 页")
        assertEquals(entries.asReversed().drop(200).take(50).map { it.category }, displayed())
        event(main { presenter.render().rows.single { it[0] == "period" }[2] }, "period", "0")
        assertTrue(displayed().isEmpty())
        tap("返回本月")
        assertEquals(expected, displayed())
    }

    @Test
    fun quickDraftIsSharedAcrossTabsAndOnlyUntilBookChanges() {
        val original = layoutKey()
        field("金额", "71.60")
        field("备注（可选）", "工作餐")
        tab(1)
        assertTrue(has("收支日历"))
        val reportTargets = main { presenter.render().events.keys.toSet() }
        tab(3)
        val settingsTargets = main { presenter.render().events.keys.toSet() }
        assertTrue(reportTargets.isNotEmpty() && settingsTargets.isNotEmpty())
        assertTrue(reportTargets.intersect(settingsTargets).isEmpty())
        tab(0)
        val draft = main { presenter.render().inputs.values.toList() }
        assertEquals(listOf("71.60", "工作餐"), draft)
        assertEquals(original, layoutKey())
        assertTrue(snapshot().entries.isEmpty())
        tab(3)
        tap("体验示例账本")
        tap("打开")
        val demo = layoutKey()
        assertNotEquals(original, demo)
        assertTrue(main { presenter.render().inputs.values.all { it.isEmpty() } })
        tap("示例账本")
        assertNotEquals(demo, layoutKey())
        assertTrue(main { presenter.render().inputs.values.all { it.isEmpty() } })
    }

    @Test
    fun categorySelectionAndCancellationPreserveTheDraft() {
        field("金额", "31.72")
        direction(true)
        tap("分类")
        main {
            val page = presenter.render()
            val header = presenter.frame(page).first()
            assertTrue("category" in header[7].split(','))
            assertTrue(header[11].isNotEmpty())
            val choices = page.rows.filter { it[0] == "line" }
            assertEquals("工资", choices.single { it[3] == "✓" }[2])
            assertEquals("Wallet", choices.first { it[2] == "工资" }[5])
            assertEquals("Chart", choices.first { it[2] == "投资收益" }[5])
        }
        tap("投资收益")
        tap("分类")
        back()
        val row = main { presenter.render().rows.single { it[0] == "category" } }
        assertEquals("投资收益", row[3])
        assertEquals("Chart", row[5])
        direction(false)
        assertEquals("吃饭", main { model.session.quick.category })
        direction(true)
        assertEquals("投资收益", main { model.session.quick.category })
        assertEquals("31.72", main { model.session.quick.amount })
        assertTrue(snapshot().entries.isEmpty())
    }

    @Test
    fun navigationHistoryJumpsOnceAndDoesNotCrossAModal() {
        tab(3)
        tap("账户")
        tap("汇率")
        main {
            val page = presenter.render()
            assertEquals(listOf("设置", "账户"), presenter.frame(page).first().drop(13))
            assertFalse(page.popHistory("-1"))
            assertFalse(page.popHistory("3"))
            model.open("transfer", "转账", true)
            assertFalse(page.popHistory("2"))
            model.close()
            assertTrue(page.popHistory("2"))
            assertFalse(page.popHistory("2"))
            assertTrue(model.stack.isEmpty())
            assertEquals("设置", presenter.render().title)
        }
    }

    @Test
    fun quickEntryShortcutPreservesAnExistingDraftAndNeverPosts() {
        field("金额", "56.78")
        field("备注（可选）", "测试草稿")
        tab(3)
        main {
            val settings = presenter.render()
            var requests = 0
            model.tileRequest = { requests++ }
            settings.events.getValue(settings.rows.single { it[2] == "快捷记账" }[1])("")
            assertEquals(1, requests)
            model.openQuickEntry(settings)
        }
        settled { model.tab == 0 && model.session.quick.focusAmount }
        main {
            val capture = model.session.quick
            assertEquals("56.78", capture.amount)
            assertEquals("测试草稿", capture.note)
            capture.focusAmount = false
            model.open("add", "详细记账", true)
            model.openQuickEntry(null)
            assertNotNull(model.modal)
            assertFalse(capture.focusAmount)
        }
        assertTrue(snapshot().entries.isEmpty())
    }

    @Test
    fun paymentPrefillRequiresConfirmationAndProtectsExistingDrafts() {
        val original = snapshot()
        tab(3)
        tap("付款提醒")
        assertTrue(has("开启付款提醒"))
        assertFalse(has("通知使用权"))
        val wx = Payment(PaymentApp.WECHAT, 1230)
        val ali = Payment(PaymentApp.ALIPAY, 4050)
        main {
            val form = model.session.quick
            assertTrue(model.prefillPayment(wx))
            assertEquals(0, model.tab)
            assertEquals("12.30", form.amount)
            assertEquals("CNY", form.account.currency)
            assertTrue(form.expense)
            assertFalse(model.prefillPayment(ali))
            assertEquals("12.30", form.amount)
            form.amount = ""
            form.note = "已有草稿"
            assertFalse(model.prefillPayment(ali))
            assertEquals("已有草稿", form.note)
            form.note = ""
            form.expense = false
            assertFalse(model.prefillPayment(ali))
            assertFalse(form.expense)
            form.expense = true
            assertTrue(model.prefillPayment(ali))
        }
        assertSame(original, snapshot())
        tap("记一笔支出")
        val saved = snapshot().entries.single()
        assertEquals(4050L, saved.minor)
        assertEquals(Direction.EXPENSE, saved.direction)
        assertTrue(saved.note.isEmpty())
    }

    @Test
    fun paymentNeverTreatsYuanAsAForeignCurrencyOrOverwritesAfterExpiry() {
        val first = snapshot().activeAccounts.first()
        main {
            model.session.save(close = false) { book ->
                book.edit(*book.activeAccounts.map { it.copy(currency = "USD") }.toTypedArray())
            }
        }
        settled { model.session.current.activeAccounts.all { it.currency == "USD" } }
        val cash = Account(name = "人民币钱包", currency = "CNY")
        val receipt = Payment(PaymentApp.WECHAT, 201)
        main {
            val form = model.session.quick
            form.selectedAccount = first.id
            assertFalse(model.prefillPayment(receipt))
            assertEquals("", form.amount)
            model.session.save(close = false) { it.edit(cash) }
        }
        settled { cash in model.session.current.activeAccounts }
        main {
            assertTrue(model.prefillPayment(receipt))
            assertEquals(cash.id, model.session.quick.selectedAccount)
            assertEquals("2.01", model.session.quick.amount)
            model.openQuickEntry(null, "expired")
        }
        settled { model.session.message.contains("已失效") }
        assertEquals("2.01", main { model.session.quick.amount })
        assertTrue(snapshot().entries.isEmpty())
    }

    @Test
    fun segmentActionsBeforeTheNextFrameUseCurrentState() {
        field("金额", "7.00")
        tap("记一笔支出")
        tab(2)
        main {
            // Use one set of callbacks for both events as happens when two
            // releases reach the main thread before the next display frame.
            val page = presenter.render()
            val options = page.rows.single { it[0] == "segment" }
            val select = page.events.getValue(options[1])
            select(options.drop(9).indexOf("收入").toString())
            assertEquals("收入", model.session.search.type)
            select(options[3])
            assertEquals("", model.session.search.type)
        }
        tab(0)
        field("金额", "3.50")
        tap("详细记账")
        main {
            val page = presenter.render()
            val options = page.rows.single { it[0] == "segment" }
            val select = page.events.getValue(options[1])
            assertEquals("0", options[3])
            select("1")
            select("0")
            val result = presenter.render()
            assertEquals("0", result.rows.single { it[0] == "segment" }[3])
            assertEquals("3.50", result.rows.single { it[2] == "金额" }[3])
            assertEquals(1, model.session.current.entries.size)
        }
    }

    @Test
    fun quickExpenseIncomeRefundAndReport() {
        assertTrue(has("记一笔支出"))
        field("金额", "13.333")
        assertTrue(
            main {
                val page = presenter.render()
                page.rows.single { it[0] == "sticky" }[1] !in page.events
            }
        )
        field("金额", "13.30")
        field("备注（可选）", "早餐")
        tap("记一笔支出")
        assertEquals(1330L, snapshot().entries.single().minor)
        assertTrue(main { presenter.render().inputs.values.all { it.isEmpty() } })

        direction(true)
        field("金额", "8000.50")
        tap("记一笔收入")
        assertTrue(has("记一笔支出"))
        assertEquals(800050L, snapshot().entries.single { it.incoming }.minor)
        tab(2)
        tap("吃饭")
        tap("记录退款")
        field("金额", "3.30")
        tap("保存退款")
        val result = snapshot()
        val totals = result.totals(result.entries)
        assertEquals(1000L, totals.expense)
        assertEquals(799050L, totals.net)
        assertEquals(
            result.entries.single { it.direction == Direction.EXPENSE }.id,
            result.entries.single { it.direction == Direction.REFUND }.refundOf,
        )
        tab(1)
        assertTrue(has("收支日历"))
        main {
            val session = model.session
            val day = session.day
            fun summaryAmounts(): List<String> =
                presenter.render().rows.single { it[0] == "balance" }.slice(listOf(3, 9, 10))
            val original = summaryAmounts()
            assertEquals(listOf("7,990.50", "8,000.50", "10.00"), original)
            assertEquals(original, summaryAmounts())
            session.incomeChart = true
            val income = presenter.render()
            assertTrue(income.rows.any { it[2] == "工资" })
            assertFalse(income.rows.any { it[2] == "吃饭" })
            session.toggleMask()
            assertEquals(List(3) { "••••••" }, summaryAmounts())
            val hidden = presenter.render()
            assertTrue(
                hidden.rows.none { it[0] == "chart" || it.any { cell -> "8,000.50" in cell } }
            )
            assertEquals("", hidden.rows.single { it[2] == "工资" }[4])
            session.incomeChart = false
            session.toggleMask()
            session.range = Range.CUSTOM
            fun count(start: Int, end: Int): String {
                session.customSpan = Span(day.shift(start), day.shift(end))
                return presenter.render().rows.single { it[2] == "全部明细" }[3]
            }
            assertEquals("0 笔", count(-1, -1))
            assertEquals("3 笔", count(-1, 0))
            assertEquals("3 笔", count(0, 1))
            assertEquals("0 笔", count(1, 1))
            session.customSpan = null
            session.range = Range.MONTH
            assertEquals(original, summaryAmounts())
        }
        tap("吃饭")
        assertEquals(2, main { presenter.render().rows.count { it[2].endsWith("吃饭") } })
        tab(2)
        tap("搜索流水")
        field("搜索", "早餐")
        tap("显示 1 笔流水")
        assertTrue(has("吃饭"))
        assertFalse(has("工资"))
    }

    @Test
    fun pendingIncomeCancelPostAndUndo() {
        assertFalse(has("核对到账"))
        direction(true)
        field("金额", "4321.09")
        field("备注（可选）", "十二月工资")
        tap("详细记账")
        tap("已到账")
        tap("保存为待到账")
        val pending = snapshot()
        assertTrue(pending.entries.single().pending)
        assertEquals(0L, pending.totals(pending.entries).net)
        tab(0)
        assertTrue(has("核对到账"))
        tab(2)
        tap("工资待确认")
        back()
        assertTrue(main { model.modal == null })
        assertTrue(has("工资待确认"))
        tap("工资待确认")
        tap("确认到账")
        assertFalse(snapshot().entries.single().pending)
        tab(0)
        assertFalse(has("核对到账"))
        tab(2)
        tap("工资")
        tap("删除流水")
        tap("删除")
        assertTrue(snapshot().entries.isEmpty())
        tap("恢复流水")
        val restored = snapshot().entries.single()
        assertEquals(432109L, restored.minor)
        assertEquals("十二月工资", restored.note)
        assertEquals(432109L, snapshot().balance(restored.account))
    }

    @Test
    fun sampleBookIsIsolated() {
        val original = snapshot().settings.bookId
        repeat(3) { index ->
            tab(3)
            tap("体验示例账本")
            tap("打开")
            assertTrue(main { model.session.demo })
            val example = snapshot()
            assertEquals(1157130L, example.totals(example.entries).net)
            if (index == 0) {
                tap("核对到账")
                tap("每月工资")
                assertTrue(has("实际收款账户"))
                tap("确认到账")
                val received = snapshot()
                assertEquals(2437130L, received.totals(received.entries).net)
                tab(0)
            }
            tap("示例账本")
            assertFalse(main { model.session.demo })
            assertEquals(original, snapshot().settings.bookId)
            assertTrue(snapshot().entries.isEmpty())
        }
    }

    @Test
    fun monthlySalarySupportsPartialPaymentsAndSettlement() {
        tab(3)
        tap("收入计划")
        tap("添加周期收入")
        field("每期预计金额", "7800")
        tap("创建收入计划")
        val plan = snapshot().plans.single()
        assertEquals(Frequency.MONTHLY, plan.frequency)
        assertTrue(snapshot().entries.isEmpty())
        tap("每月工资")
        field("实际到账金额", "5000")
        tap("确认到账")
        val first = snapshot().occurrences(plan.start).single()
        assertFalse(first.completed)
        assertEquals(280000L, first.remaining)
        tap("每月工资")
        field("实际到账金额", "2700")
        tap("本期差额结清")
        tap("确认到账")
        val book = snapshot()
        val settled = book.occurrences(plan.start).single()
        assertTrue(settled.completed)
        assertEquals(2, settled.payments.size)
        assertEquals(770000L, book.balance(plan.account))
        assertEquals(Resolution.SETTLE, settled.decision?.action)
        assertEquals(2, settled.payments.mapNotNull { it.installment }.distinct().size)
    }

    @Test
    fun transferOnlyCountsFeeAsExpense() {
        tab(3)
        tap("账户")
        tap("添加账户")
        field("账户名称", "旅行卡")
        tap("币种")
        tap("USD")
        tap("创建账户")
        tap("转账与换汇")
        val origin = snapshot().accounts.single { it.currency == "CNY" }
        val target = snapshot().accounts.single { it.currency == "USD" }
        tap("转出账户")
        tap(origin.label)
        field("金额", "721")
        field("实际到账 · USD", "100")
        field("手续费", "1")
        tap("金额已含手续费")
        tap("记录转账")
        val result = snapshot()
        val entry = result.entries.single()
        assertTrue(entry.transfer)
        assertEquals(72000L, entry.minor)
        assertEquals(100L, entry.fee)
        assertEquals(-72100L, result.balance(origin.id))
        assertEquals(10000L, result.balance(target.id))
        assertEquals(-100L, result.totals(result.entries).net)
    }

    @Test
    fun glassTraceAllowsOnlyKnownScreenNamesAndOmitsArguments() {
        assertEquals("quick", GlassTrace.screen("quick"))
        assertEquals("entry", GlassTrace.screen("entry/$oldToken"))
        assertEquals("reportTag", GlassTrace.screen("reportTag/secret-tag"))
        assertEquals("connect", GlassTrace.screen("connect/legacy"))
        assertEquals("other", GlassTrace.screen("report\n$oldToken"))
        assertEquals("other", GlassTrace.screen(oldToken))
    }

    @Test
    fun oldReviewSkipsInvalidRowsAndReturnsToTheRemainingIssue() {
        val rows = syntheticReviewRows()
        main { model.session.save(close = false) { it.edit(*rows.toTypedArray()) } }
        settled()
        main { model.open("legacyReview", "旧账核对", true) }
        tap("收支方向")
        tap("支出")
        assertTrue(has("导入 1959 笔支出"))
        assertTrue(has("餐饮"))
        assertFalse(has("未命名"))
        assertEquals(
            "2,350.80 CNY",
            main { presenter.render().rows.first { it[2] == "本次入账合计" }[3] },
        )
        event("", "segment", "1")
        assertTrue(main { presenter.render().rows.single { it[0] == "segment" }[10] == "待处理 10" })
        assertFalse(has("待处理 · 10 笔"))
        assertFalse(has("导入 1959 笔支出"))
        main { presenter.frame(presenter.render()) }
        tap("待核金额")
        main { presenter.frame(presenter.render()) }
        tap("发生日期")
        main {
            val page = presenter.render()
            val frames = presenter.restoreFrames(presenter.frame(page))
            assertEquals(
                listOf("旧账核对", "核对流水", "发生日期"),
                frames.filter { it[0] == "page" }.map { it[2] },
            )
            assertTrue(page.nested && page.overlayVisible)
        }
        back()
        assertTrue(has("核实金额"))
        tap("收支方向")
        tap("收入")
        field("核实金额", "3.25")
        assertTrue(main { presenter.render().nested })
        back()
        event("", "segment", "0")
        tap("导入 1959 笔支出")
        assertEquals(1959, snapshot().entries.size)
        assertEquals(10, snapshot().legacy.size)
        assertTrue(has("待处理 · 10 笔"))
        tap("待核金额")
        assertEquals("", main { presenter.render().rows.first { it[2] == "核实金额" }[3] })
        field("核实金额", "2.345")
        assertTrue(
            main { presenter.render().rows.single { it[0] == "sticky" }[7].contains("disabled") }
        )
        field("核实金额", "2.34")
        tap("确认这笔支出")
        assertTrue(has("待处理 · 9 笔"))
        assertEquals(1960, snapshot().entries.size)
        assertEquals(234L, snapshot().entries.single { it.minor != 120L }.minor)
        assertEquals(9, snapshot().legacy.size)
        assertEquals(0, secretWrites)
    }

    @Test
    fun partialLegacySettingsAreDetectedWithoutLeakingTokenIntoFrames() {
        val previous = main { model.session.previousNotion }
        assertTrue(previous.hasToken && previous.week)
        assertFalse(previous.hasDatabase || previous.month)
        tap("恢复旧版 Notion 配置")
        main {
            val page = presenter.render()
            assertEquals("connect/legacy", page.route)
            assertTrue(presenter.frame(page).none { row -> row.any { oldToken in it } })
            assertTrue(model.session.drafts.isEmpty())
        }
        back()
        assertTrue(main { model.session.legacyLink == null && model.secret("v1") == oldToken })
    }

    private fun previewV1(
        offer: V1Connection? = V1Connection(importedToken, importedDatabase, false, true),
        error: String = "",
    ) {
        tap("从 1.0 备份读取")
        main {
            val pending = requireNotNull(pendingV1)
            pendingV1 = null
            assertTrue(pending.readingBackup)
            val reading = presenter.render()
            assertTrue(reading.inputs.isEmpty())
            assertNotNull(reading.back)
            assertEquals(
                listOf("取消"),
                reading.rows.filter { it[1] in reading.events }.map { it[2] },
            )
            pending.receiveBackup(offer, error)
            assertTrue(reading.events.keys.intersect(presenter.render().events.keys).isEmpty())
        }
        assertV1RemainsLocal()
    }

    private fun assertV1RemainsLocal() = main {
        val page = presenter.render()
        val frame = presenter.frame(page)
        for (value in listOf(importedToken, importedDatabase)) {
            assertTrue(frame.none { row -> row.any { value in it } })
            assertTrue(page.inputs.values.none { value in it })
        }
        assertFalse(model.session.busy)
        assertTrue(model.session.lastError.isBlank())
        assertTrue(model.session.drafts.isEmpty())
        assertNull(model.session.legacyLink)
        assertEquals(0, secretWrites)
    }

    @Test
    fun legacyBackupPreviewIsPrivateAndCancellable() {
        tab(3)
        tap("Notion 同步")
        tap("只读接入旧库")
        val before = main { presenter.render().inputs.toMap() }
        main { presenter.frame(presenter.render()) }
        previewV1()
        main {
            val page = presenter.render()
            assertTrue(page.inputs.isEmpty())
            val frames = presenter.restoreFrames(presenter.frame(page))
            assertEquals(2, frames.count { it[0] == "page" })
            assertTrue(frames.none { row -> row.any { oldToken in it } })
            assertEquals(
                listOf("连接令牌" to "已找到", "交易库" to "已找到", "周度总结" to "未找到", "月度总结" to "已找到"),
                page.rows.filter { it[0] == "line" }.map { it[2] to it[3] },
            )
            assertEquals(
                setOf("确认填入", "取消"),
                page.rows.filter { it[1] in page.events }.map { it[2] }.toSet(),
            )
        }
        tap("取消")
        assertEquals(before, main { presenter.render().inputs.toMap() })
        previewV1()
        back()
        assertTrue(has("从 1.0 备份读取"))
        assertEquals(before, main { presenter.render().inputs.toMap() })
        assertV1RemainsLocal()
    }

    @Test
    fun legacyBackupCanBeAppliedEditedAndUndoneOffline() {
        tap("恢复旧版 Notion 配置")
        field("账本首页或交易库链接", "https://example.org/prior")
        val before = main { presenter.render().inputs.toMap() }
        previewV1()
        val previewEvents = main { presenter.render().events.keys.toSet() }
        tap("确认填入")
        assertTrue(has("来自 1.0 备份"))
        main {
            val page = presenter.render()
            assertTrue(page.inputs.isEmpty())
            assertTrue(previewEvents.intersect(page.events.keys).isEmpty())
            assertTrue(page.rows.any { it[2] == "只读检查" && it[1] in page.events })
        }
        assertV1RemainsLocal()
        tap("改填账本链接")
        val other = "https://example.org/changed"
        field("账本首页或交易库链接", other)
        assertEquals(listOf(other), main { presenter.render().inputs.values.toList() })
        assertV1RemainsLocal()
        tap("撤销填入")
        assertEquals(before, main { presenter.render().inputs.toMap() })
        assertTrue(has("从 1.0 备份读取"))
        assertV1RemainsLocal()
    }

    @Test
    fun legacyBackupReadFailureKeepsManualRecovery() {
        tap("恢复旧版 Notion 配置")
        field("内部连接令牌", "")
        previewV1(null, "无法读取所选备份")
        assertTrue(has("无法读取所选备份"))
        assertTrue(has("打开 Notion 开发者门户"))
        previewV1(V1Connection("", "", true, false))
        assertFalse(has("确认填入"))
        tap("取消")
        previewV1(V1Connection("", importedDatabase, false, false))
        tap("确认填入")
        assertTrue(has("打开 Notion 开发者门户"))
        main {
            val page = presenter.render()
            assertTrue(page.rows.any { it[2] == "只读检查" && it[1] !in page.events })
        }
        field("内部连接令牌", oldToken)
        assertV1RemainsLocal()
        tap("撤销填入")
        assertTrue(has("查找已授权的旧库"))
        assertTrue(main { presenter.render().inputs.values.all { it.isEmpty() } })
    }

    @Test
    fun leapDayPlanSurvivesDraftAndKeepsMonthEndAnchor() {
        tab(3)
        tap("收入计划")
        tap("添加周期收入")
        field("每期预计金额", "300")
        tap("开始日")
        fun choose(input: String) = main {
            val page = presenter.render()
            val calendar = page.rows.single { it[0] == "dateRange" }
            assertTrue(page.overlayVisible && "single" in calendar[7])
            page.events.getValue(calendar[1])(input)
        }
        choose("toggle")
        choose("year:2024")
        choose("month:1")
        tap("选择日期")
        choose("day:2024-01-31")
        back()
        tap("保留草稿")
        assertTrue(snapshot().plans.isEmpty())
        tap("添加周期收入")
        assertEquals("300", main { presenter.render().inputs.values.single { it == "300" } })
        tap("创建收入计划")
        val plan = snapshot().plans.single()
        assertEquals("2024-01-31", plan.dateAt(0).toString())
        assertEquals("2024-02-29", plan.dateAt(1).toString())
        assertEquals("2024-03-31", plan.dateAt(2).toString())
        assertTrue(main { model.session.drafts.isEmpty() })
    }

    @Test
    fun backupDoesNotContainCredentialsAndRestoreCanBeRolledBack() {
        field("金额", "29.91")
        tap("记一笔支出")
        tab(3)
        val unmasked = layoutKey()
        tap("隐藏金额")
        assertNotEquals(unmasked, layoutKey())
        tap("导出账本")
        settled { backup != null }
        assertFalse(main { oldToken in requireNotNull(backup) })
        tab(2)
        assertTrue(
            main {
                val frame = presenter.frame(presenter.render())
                frame.none { row -> row.any { "29.91" in it } }
            }
        )
        tab(0)
        field("金额", "10.23")
        tap("记一笔支出")
        assertEquals(2, snapshot().entries.size)
        tab(3)
        tap("从文件恢复")
        settled { model.modal?.route == "restore" }
        assertEquals(2, snapshot().entries.size)
        tap("用此备份替换本机账本")
        tap("替换本机账本")
        assertEquals(2991L, snapshot().entries.single().minor)
        tap("上次替换前的账本")
        settled { model.modal?.route == "restore" }
        tap("用此备份替换本机账本")
        tap("替换本机账本")
        assertEquals(2, snapshot().entries.size)
        assertEquals(4014L, snapshot().entries.sumOf { it.minor })
    }

    @Test
    fun interruptedTileDraftIsLocalSingleUseAndScopedToTheOriginalAccount() {
        val slot = "tile-test-${UUID.randomUUID()}"
        val drafts = TileDraftStore(app, slot)
        val sealed = CredentialStore.forTile(app)
        val before = snapshot()
        try {
            main {
                val session = model.session
                session.quick.amount = "32.10"
                val original = TileEntry(session, {}) { fail("Unexpected write") }
                original.form.apply {
                    expense = false
                    category = tags.last()
                    amount = "12.30"
                    note = "temporary test memo"
                }
                original.interrupt(drafts)
                assertNull(CredentialStore(app).get(slot))
                val saved = requireNotNull(sealed.get(slot))
                val restored =
                    TileEntry(session, {}, TileDraftStore(app, slot)) {
                        fail("Restoring must not post a transaction")
                    }
                assertTrue(restored.title.contains("已恢复"))
                assertFalse(restored.form.expense)
                assertEquals(original.form.category, restored.form.category)
                assertEquals(original.form.account.id, restored.form.account.id)
                assertEquals("12.30", restored.form.amount)
                assertEquals("temporary test memo", restored.form.note)
                assertNull(sealed.get(slot))
                assertFalse(drafts.restore(session, QuickCapture(session)))
                restored.interrupt(drafts)
                assertTrue(drafts.restore(session, QuickCapture(session)))
                for (field in listOf("book", "currency", "account", "category")) {
                    assertTrue(
                        sealed.save(slot, JSONObject(saved).put(field, "missing").toString())
                    )
                    val blank = QuickCapture(session)
                    assertFalse(drafts.restore(session, blank))
                    assertEquals("", blank.amount)
                    assertNull(sealed.get(slot))
                }
                assertTrue(drafts.save(session, restored.form, 0L))
                assertFalse(drafts.restore(session, QuickCapture(session), 30 * 60_000L))
                assertNull(sealed.get(slot))
                assertEquals("32.10", session.quick.amount)
                assertSame(before, session.current)
            }
        } finally {
            drafts.clear()
        }
    }

    @Test
    fun keyStoreRoundTripUsesAnIsolatedTestSlot() {
        val slot = "test-${UUID.randomUUID()}"
        val example = UUID.randomUUID().toString()
        val store = CredentialStore(app)
        try {
            assertTrue(store.save(slot, example))
            assertEquals(example, CredentialStore(app).get(slot))
        } finally {
            assertTrue(store.save(slot, ""))
        }
        assertNull(CredentialStore(app).get(slot))
    }
}
