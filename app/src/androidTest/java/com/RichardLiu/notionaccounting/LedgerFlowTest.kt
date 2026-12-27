package com.RichardLiu.notionaccounting

import accounting.androidStore
import accounting.ui.*
import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import org.junit.*
import org.junit.runner.RunWith

/**
 * Each test uses a disposable database and never schedules real notifications or opens a real
 * connection.
 */
@RunWith(AndroidJUnit4::class)
class LedgerFlowTest {
    @get:Rule val ui = createComposeRule()
    private val file = "test-${UUID.randomUUID()}.db"
    private lateinit var model: MobileModel
    private val application
        get() = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun start() {
        ui.runOnUiThread {
            model =
                object : MobileModel(application, androidStore(application, file)) {
                    override fun alerts(values: List<Reminder>, requestPermission: Boolean) = Unit

                    override fun secret(slot: String): String? = null

                    override fun saveSecret(slot: String, value: String) = false
                }
        }
        ui.setContent { LedgerTheme(model.session, android = true) { AndroidNavigation(model) } }
        await("从第一笔开始")
    }

    @After
    fun stop() {
        if (::model.isInitialized) ui.runOnUiThread { model.session.close() }
        application.deleteDatabase(file)
    }

    private fun await(text: String) {
        ui.waitUntil(timeoutMillis = 12000) {
            ui.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun tap(label: String) {
        await(label)
        ui.waitUntil(8000) {
            ui.onAllNodes(hasText(label) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onAllNodes(hasText(label) and hasClickAction())
            .onLast()
            .performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun field(name: String, text: String) {
        val input = ui.onNode(hasContentDescription(name) and hasSetTextAction())
        input.performTextReplacement(text)
    }

    @Test
    fun pendingIncomeCancelPostAndUndo() {
        ui.onNodeWithContentDescription("记一笔").performClick()
        tap("收入")
        field("金额", "4321.09")
        field("备注", "十二月工资")
        tap("已到账")
        tap("保存")
        await("工资待确认")
        Assert.assertEquals(0L, model.session.current.totals(model.session.current.entries).net)
        tap("核对到账")
        tap("取消")
        ui.waitUntil(8000) { model.modal == null }
        ui.onNodeWithText("保留这次输入？").assertDoesNotExist()
        await("工资待确认")
        tap("核对到账")
        tap("确认到账")
        await("+4,321.09")
        tap("工资")
        tap("删除流水")
        tap("删除")
        await("恢复流水")
        Assert.assertEquals(0L, model.session.current.totals(model.session.current.entries).income)
        tap("恢复流水")
        await("已入账")
        val entry = model.session.current.entries.single()
        Assert.assertEquals(432109L, entry.minor)
        Assert.assertEquals("十二月工资", entry.note)
    }

    @Test
    fun keyStoreRoundTripUsesAnIsolatedTestSlot() {
        val slot = "test-${UUID.randomUUID()}"
        val example = UUID.randomUUID().toString()
        val store = CredentialStore(application)
        try {
            Assert.assertTrue(store.save(slot, example))
            Assert.assertEquals(example, CredentialStore(application).get(slot))
        } finally {
            Assert.assertTrue(store.save(slot, ""))
        }
        Assert.assertNull(CredentialStore(application).get(slot))
    }

    @Test
    fun sampleBookIsIsolated() {
        tap("体验示例账本")
        await("11,571.30")
        tap("核对到账")
        await("实际收款账户")
        tap("确认")
        await("24,371.30")
        tap("退出体验")
        await("从第一笔开始")
        Assert.assertTrue(model.session.current.entries.isEmpty())
        repeat(3) {
            tap("体验示例账本")
            await("11,571.30")
            tap("退出体验")
            await("从第一笔开始")
            Assert.assertTrue(model.session.current.entries.isEmpty())
        }
    }
}
