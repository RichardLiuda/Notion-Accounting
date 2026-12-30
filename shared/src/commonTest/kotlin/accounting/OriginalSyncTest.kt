package accounting

import accounting.model.*
import accounting.sync.*
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*

class OriginalSyncTest {
    @Test
    fun readOnlyRefreshPreservesTheIdentityColumnWithoutUsingItForReadOnlyRows() = runTest {
        with(OriginalWorkspace()) {
            val page = addRemote()
            activate(preview())
            val before = writes.size
            val source = active!!.sources.single { it.source == expenses }
            val view = api.inspectLegacy(expenses, source.fields)
            assertNotNull(source.fields[ORIGINAL_KEY])
            assertEquals(source.fields[ORIGINAL_KEY], view.link.fields[ORIGINAL_KEY])
            assertEquals(page, view.rows.single().page)
            assertEquals(before, writes.size)
        }
    }

    @Test
    fun lostAccessAtPreWriteCheckSkipsOnlyThatPageAndCanRecover() = runTest {
        with(OriginalWorkspace()) {
            val first = addRemote()
            val second = addRemote()
            activate(preview())
            val a = book.entries.single { it.legacyPage == first }
            val b = book.entries.single { it.legacyPage == second }
            book = book.edit(a.copy(note = "保留修改"), b.copy(note = "照常更新"))
            hidden = setOf(first)
            denied = first
            sync()
            assertEquals(setOf(first), active?.original?.unreadable)
            assertEquals("示例", props(first).child("Reminder").rich("title"))
            assertEquals("照常更新", props(second).child("Reminder").rich("title"))
            reboot()
            assertEquals("保留修改", book.entries.single { it.legacyPage == first }.note)
            denied = null
            hidden = emptySet()
            sync(true)
            assertTrue(active!!.original!!.unreadable.isEmpty())
            assertEquals("保留修改", props(first).child("Reminder").rich("title"))
            assertEquals(0, detailCreates)
        }
    }

    @Test
    fun ineligibleExpenseStaysLocalAndAnUnreachablePageDoesNotBlockOtherUploads() = runTest {
        with(OriginalWorkspace()) {
            val id = addRemote()
            activate(preview())
            hidden = setOf(id)
            denied = id
            val old = book.entries.single()
            val other = local(direction = Direction.INCOME)
            book = book.edit(old.copy(note = "稍后同步"), other)
            sync(true)
            assertEquals(1, detailCreates)
            assertEquals(setOf(id), active?.original?.unreadable)
            assertEquals("示例", props(id).child("Reminder").rich("title"))
            assertEquals(2, book.entries.size)
            denied = null
            hidden = emptySet()
            sync(true)
            assertTrue(active!!.original!!.unreadable.isEmpty())
            assertEquals("稍后同步", props(id).child("Reminder").rich("title"))
            val usd = Account(name = "外币", currency = "USD")
            book = book.edit(usd, local().copy(account = usd.id))
            sync()
            assertEquals(1, detailCreates)
            assertFails { book.edit(old.copy(account = usd.id)) }
        }
    }

    @Test
    fun correctedOldExceptionLoadsByPageWhenItFallsOutsideTheIncrementalWindow() = runTest {
        with(OriginalWorkspace()) {
            val zero = addRemote(amount = "0")
            val invalid = addRemote(amount = "2.123")
            activate(preview())
            assertEquals(2, book.legacy.size)
            val one = book.legacy.single { it.page == zero }
            book = book.importLegacy(listOf(one), account, Direction.EXPENSE, amountOverride = 442L)
            hidden = setOf(zero, invalid)
            sync()
            assertEquals(0, detailCreates)
            assertEquals("4.42", props(zero).child("Amount").str("number"))
            assertEquals("2.123", props(invalid).child("Amount").str("number"))
            assertEquals(1, book.legacy.size)
            modify(invalid, removed = true)
            sync(true)
            assertEquals(0, book.legacy.size)
            assertEquals(1, book.entries.size)
        }
    }

    @Test
    fun remoteReceiptEditPreservesPlanAndRefundConflictDoesNotCorruptBalances() = runTest {
        with(OriginalWorkspace()) {
            val plan =
                Plan(
                    title = "月薪",
                    start = date,
                    frequency = Frequency.MONTHLY,
                    minor = 60000L,
                    currency = "CNY",
                    account = account.id,
                )
            book = book.edit(plan)
            activate(preview())
            sync()
            assertEquals(0, detailCreates)
            val due = book.occurrences(date).single()
            book = book.receive(due, 60000, 60000, account.id, date, null, false)
            sync()
            val pay = book.entries.single()
            val id = requireNotNull(book.documents.getValue(pay.id).original?.page)
            assertEquals(incomes, source(id))
            modify(id, obj("Amount" to obj("number" to 500)))
            sync()
            assertEquals(10000L, book.occurrences(date).single().remaining)
            assertEquals(due.key, book.entries.single().occurrence)
            val page = addRemote()
            sync()
            val original = book.entries.single { it.direction == Direction.EXPENSE }
            val refund =
                local(direction = Direction.REFUND, amount = 1500L).copy(refundOf = original.id)
            book = book.edit(refund)
            modify(page, removed = true)
            sync(true)
            val conflict = book.originalQueue(active!!).conflicts.single()
            assertFails { book.chooseOriginal(conflict, false) }
            assertEquals(3, book.entries.size)
            assertEquals(1, detailCreates)
            book = book.edit(remove = setOf(refund.id)).chooseOriginal(conflict, false)
            assertEquals(1, book.entries.size)
        }
    }

    @Test
    fun preflightReconcilesOldLocalEditsAndUnchangedPagesAreNeverPatched() = runTest {
        with(OriginalWorkspace()) {
            val raw =
                List(4) {
                    Legacy(addRemote(), "示例", "25", "日用", date, source = expenses, edited = stamp)
                }
            book = book.edit(*raw.toTypedArray()).importLegacy(raw, account, Direction.EXPENSE)
            fun entry(index: Int) = book.entries.single { it.legacyPage == raw[index].page }
            book =
                book.edit(
                    entry(0).copy(minor = 1L),
                    entry(1).copy(note = "手机"),
                    remove = setOf(entry(2).id),
                )
            modify(raw[1].page, obj("Amount" to obj("number" to 10)))
            val plan = preview()
            assertTrue(writes.isEmpty())
            assertEquals(1, plan.queue.revise.size)
            assertEquals(1, plan.queue.trash.size)
            assertEquals(1, plan.queue.conflicts.size)
            assertEquals(0, plan.queue.create.size)
            activate(plan)
            sync()
            assertEquals(0, detailCreates)
            assertTrue(
                writes.none {
                    it.first == "pages/${raw[3].page}" || it.first == "pages/${raw[1].page}"
                }
            )
            assertEquals("true", rows.getValue(raw[2].page).str("in_trash"))
            assertEquals("0.01", props(raw[0].page).child("Amount").str("number"))
            assertEquals(1, book.originalQueue(active!!).conflicts.size)
        }
    }

    @Test
    fun lastMomentChangesAreRecheckedBeforePatchAndDuplicateSummariesNeverGetReplaced() = runTest {
        with(OriginalWorkspace()) {
            val id = addRemote()
            activate(preview())
            val before = writes.size
            book = book.edit(book.entries.single().copy(note = "手机"))
            beforeRead = { page ->
                beforeRead = null
                assertEquals(id, page)
                modify(id, obj("Reminder" to obj("title" to rich("另一台设备"))))
            }
            sync()
            assertEquals(1, book.originalQueue(active!!).conflicts.size)
            assertEquals(before, writes.size)
            val month = targets.getValue("月度总结")
            repeat(2) {
                api.addOriginalPage(month, obj("Month" to obj("title" to rich("2026-01"))))
            }
            book = book.edit(local())
            assertFailsWith<IllegalArgumentException> { sync() }
            assertEquals(1, detailCreates)
            assertEquals(1, book.originalQueue(active!!).relations.size)
            assertFalse(writes.any { "月度总结" in it.second.child("properties") })
        }
    }

    @Test
    fun previewIsReadOnlyAndMatches1959PagesWithoutBackfillingTheTenExceptions() = runTest {
        with(OriginalWorkspace()) {
            val raw =
                List(1969) { i ->
                    val amount =
                        when {
                            i < 1959 -> "2.5"
                            i == 1968 -> "0.001"
                            else -> "0"
                        }
                    Legacy(
                        addRemote(note = "", amount = amount),
                        "",
                        amount,
                        "日用",
                        date,
                        source = expenses,
                        edited = stamp,
                    )
                }
            book =
                book
                    .edit(*raw.toTypedArray())
                    .importLegacy(raw.take(1959), account, Direction.EXPENSE)
            val localExpense = local(amount = 250L, note = "")
            val salary = local(direction = Direction.INCOME)
            val usd = Account(name = "外币", currency = "USD")
            val pending = local(direction = Direction.INCOME).copy(pending = true)
            val excluded =
                listOf(
                    pending,
                    local().copy(account = usd.id),
                    local().copy(originalCurrency = "USD", originalMinor = 111),
                    local()
                        .copy(direction = Direction.TRANSFER, destination = usd.id, received = 333),
                    local().copy(direction = Direction.REFUND),
                )
            book = book.edit(usd, localExpense, salary, *excluded.toTypedArray())
            val before = book
            val plan = preview()
            assertSame(before, book)
            assertTrue(writes.isEmpty())
            assertEquals(1959, plan.merge.matched)
            assertEquals(10, plan.merge.book.legacy.size)
            assertEquals(0, plan.merge.newEntries)
            assertEquals(setOf(localExpense.id, salary.id), plan.queue.create.map { it.id }.toSet())
            assertEquals(5, plan.queue.localOnly)
            assertEquals(0, plan.queue.revise.size)
            assertEquals(0, plan.queue.attention)
            assertEquals(2, plan.missingKeys)
            activate(plan)
            assertEquals(2, writes.size)
            assertEquals(setOf(expenses, incomes), keys)
            sync()
            assertTrue(overlap)
            assertEquals(2, detailCreates)
            assertTrue(raw.none { old -> writes.any { it.first == "pages/${old.page}" } })
            for ((entry, expected) in listOf(localExpense to expenses, salary to incomes)) {
                val state = assertNotNull(book.documents.getValue(entry.id).original)
                val page = assertNotNull(state.page)
                assertEquals(expected, source(page))
                assertEquals(entry.originalKey(), props(page).child(ORIGINAL_KEY).rich())
                assertFalse(props(page).child("Amount").getValue("number").jsonPrimitive.isString)
                assertFalse(state.linksDue)
                for ((name, target) in targets) {
                    val relation = props(page).child(name).array("relation")
                    if (name.endsWith("收入") != (expected == incomes)) assertTrue(relation.isEmpty())
                    else assertEquals(target, source(relation.single().jsonObject.required("id")))
                }
            }
            reboot()
            val after = writes.size
            sync(full = true)
            assertEquals(after, writes.size)
            assertEquals(10, book.legacy.size)
            book = book.edit(pending.copy(pending = false))
            sync()
            assertEquals(3, detailCreates)
        }
    }

    @Test
    fun roundTripInlineChangesAndTrashRestoreWithoutReplacingOtherColumns() = runTest {
        with(OriginalWorkspace()) {
            val p = addRemote()
            activate(preview())
            val first = book.entries.single()
            assertEquals("import:$p", first.id)
            amountLabel = "花费"
            val original = props(p)
            rows[p] =
                JsonObject(
                    rows.getValue(p) +
                        ("properties" to
                            JsonObject(
                                (original - "Amount") + (amountLabel to original.getValue("Amount"))
                            ))
                )
            book = book.edit(first.copy(note = "本机改名", minor = 456L))
            sync()
            assertEquals(
                setOf("Reminder", amountLabel),
                writes.last().second.child("properties").keys,
            )
            assertEquals("本机改名", props(p).child("Reminder").rich("title"))
            assertEquals("4.56", props(p).child(amountLabel).str("number"))
            modify(p, obj("Tags" to obj("select" to obj("name" to "吃饭"))))
            sync()
            assertEquals("吃饭", book.entries.single().category)
            book = book.edit(remove = setOf(first.id))
            sync()
            assertEquals(obj("in_trash" to true), writes.last().second)
            assertEquals("true", rows.getValue(p).str("in_trash"))
            book = book.restore(first.id)
            sync()
            assertEquals("false", rows.getValue(p).str("in_trash"))
            modify(p, removed = true)
            sync(full = true)
            assertTrue(book.entries.isEmpty())
            assertEquals(1, book.deleted.size)
            modify(p, removed = false)
            sync()
            assertEquals(456, book.entries.single().minor)
            assertEquals(0, detailCreates)
            assertEquals("始终保留", props(p).child("用户公式").child("formula").str("string"))
        }
    }

    @Test
    fun twoEditorsCannotOverwriteOneAnotherUntilTheUserChoosesAndThePageIsRechecked() = runTest {
        with(OriginalWorkspace()) {
            val page = addRemote(incomes)
            activate(preview())
            val id = book.entries.single().id
            val prior = writes.size
            book = book.edit(book.entries.single().copy(note = "设备"))
            modify(page, obj("Reminder" to obj("title" to rich("远端"))))
            sync()
            val conflict = book.originalQueue(active!!).conflicts.single()
            assertEquals("远端", conflict.original?.conflict?.note)
            assertEquals("设备", book.entries.single().note)
            assertFails { book.edit(remove = setOf(id)) }
            reboot()
            sync()
            assertEquals(prior, writes.size)
            book = book.chooseOriginal(conflict, true)
            modify(page, obj("Reminder" to obj("title" to rich("第三次"))))
            sync()
            assertEquals(prior, writes.size)
            assertFails { book.chooseOriginal(conflict, true) }
            book = book.chooseOriginal(book.documents.getValue(id), false)
            sync()
            assertEquals("第三次", book.entries.single().note)
            book = book.edit(book.entries.single().copy(minor = 9900L))
            modify(page, removed = true)
            sync(true)
            assertTrue(book.documents.getValue(id).original?.conflict?.removed == true)
            book = book.chooseOriginal(book.documents.getValue(id), true)
            sync()
            assertEquals("false", rows.getValue(page).str("in_trash"))
            assertEquals("99.00", props(page).child("Amount").str("number"))
            book = book.edit(remove = setOf(id))
            modify(page, obj("Reminder" to obj("title" to rich("最后修改"))))
            sync()
            assertTrue(book.entries.isEmpty())
            book = book.chooseOriginal(book.documents.getValue(id), false)
            assertEquals("最后修改", book.entries.single().note)
            assertEquals(0, detailCreates)
        }
    }

    @Test
    fun createMayHaveReachedNotionBeforeTimeoutAndAnEditCanArriveDuringThePost() = runTest {
        with(OriginalWorkspace()) {
            val entry = local()
            book = book.edit(entry)
            activate(preview())
            losePostFor = expenses
            beforeWrite = {
                beforeWrite = null
                book = book.edit(entry.copy(note = "发送中又改"))
            }
            assertFailsWith<ConnectionError> { sync() }
            assertEquals(1, detailCreates)
            assertTrue(book.documents.getValue(entry.id).original!!.uncertain)
            skipAll = true
            reboot()
            sync()
            assertEquals(1, detailCreates)
            assertEquals(1, book.originalQueue(active!!).uncertain.size)
            skipAll = false
            sync()
            val p = assertNotNull(book.documents.getValue(entry.id).original?.page)
            assertEquals("发送中又改", props(p).child("Reminder").rich("title"))
            assertEquals(1, detailCreates)
            assertEquals(0, book.originalQueue(active!!).pending)
            book = book.edit(book.entries.single().copy(minor = 345L))
            losePatch = true
            assertFailsWith<ConnectionError> { sync() }
            val patches = writes.size
            reboot()
            sync()
            assertEquals(patches, writes.size)
            assertEquals(345L, book.entries.single().minor)
        }
    }

    @Test
    fun delayedFormulaAndLostSummaryResponseResumeWithoutPostingTheEntryAgain() = runTest {
        with(OriginalWorkspace()) {
            val entry = local()
            book = book.edit(entry)
            activate(preview())
            missingFormula = true
            assertFailsWith<IllegalArgumentException> { sync() }
            val state = requireNotNull(book.documents.getValue(entry.id).original)
            val page = requireNotNull(state.page)
            assertTrue(state.linksDue)
            missingFormula = false
            modify(page)
            losePostFor = targets.getValue("周度总结")
            assertFailsWith<ConnectionError> { sync() }
            reboot()
            assertNotNull(book.documents.getValue(entry.id).original?.summaryPending)
            sync()
            assertFalse(book.documents.getValue(entry.id).original!!.linksDue)
            assertEquals(1, detailCreates)
            assertEquals(3, rows.size)
            book = book.edit(entry.copy(date = date.monthShift(1)))
            sync()
            assertEquals(5, rows.size)
            val m = props(page).child("月度总结").array("relation").single().jsonObject.required("id")
            assertEquals("2026-02", props(m).child("Month").rich("title"))
            assertEquals(1, detailCreates)
        }
    }

    @Test
    fun missingPermissionsOrSchemaDriftNeverDeleteOrRedirectWrites() = runTest {
        with(OriginalWorkspace()) {
            val p = addRemote()
            activate(preview())
            val count = writes.size
            hidden = setOf(p)
            denied = p
            sync(true)
            assertEquals(setOf(p), active?.original?.unreadable)
            assertEquals(1, book.entries.size)
            denied = null
            val row = rows.getValue(p)
            rows[p] = JsonObject(row + ("parent" to obj("data_source_id" to incomes)))
            assertFailsWith<IllegalArgumentException> { sync(true) }
            rows[p] = row
            hidden = emptySet()
            helperType = "number"
            assertFailsWith<IllegalArgumentException> { sync() }
            helperType = "rich_text"
            val original = targets.getValue("月度总结")
            targets["月度总结"] = newId()
            assertFailsWith<IllegalArgumentException> { sync() }
            targets["月度总结"] = original
            val key = "na:${newId()}"
            addRemote(key = key)
            addRemote(key = key)
            assertFailsWith<IllegalArgumentException> { sync() }
            assertEquals(1, book.entries.size)
            assertEquals(count, writes.size)
        }
    }
}
