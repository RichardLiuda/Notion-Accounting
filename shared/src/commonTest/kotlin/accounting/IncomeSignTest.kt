package accounting

import accounting.model.*
import accounting.sync.*
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.jsonArray

class IncomeSignTest {
    private val day = LocalDate(2026, 11, 1)

    private fun row(page: String, amount: String) =
        Legacy(page, "示例", amount, "工资", day, source = "income", edited = "v1")

    @Test
    fun mixedImportsKeepTheSignThroughReviewCorrectionsAndTotals() {
        val salary = row("salary", "200")
        val fee = row("fee", "-3.45")
        val fractional = row("fraction", "-1.235")
        val noDate = row("undated", "-5").copy(day = null)
        val zero = row("empty", "-0")
        val rows = listOf(salary, fee, fractional, noDate, zero)
        val book = Book.new().edit(*rows.toTypedArray())
        val pocket = book.accounts.single()
        val batch = LegacyReviewBatch(rows, "CNY")
        assertEquals(1, batch.negativeCount)
        assertEquals(345L, batch.negativeTotal)
        assertEquals(listOf(fractional, noDate, zero), batch.issues)
        val plan = LegacyImport(book, batch.ready, pocket, Direction.INCOME)
        assertEquals("收支", plan.label)
        val mixed = plan.apply(book)
        val updated =
            mixed
                .importLegacy(listOf(fractional), pocket, Direction.INCOME, amountOverride = 124)
                .importLegacy(listOf(noDate), pocket, Direction.INCOME, dateOverride = day)
        assertEquals(listOf(zero), updated.legacy)
        assertEquals(Totals(20000, 969, posted = 4), updated.totals(updated.entries))
        assertEquals(19031L, updated.balance(pocket.id))
        assertTrue(updated.entries.all { it.minor > 0 })
        assertTrue(updated.incomeCorrections().isEmpty())
        assertEquals(fractional, updated.documents[fractional.id]?.effective)
        val expenses = book.importLegacy(batch.ready, pocket, Direction.EXPENSE)
        assertEquals(-20345L, expenses.balance(pocket.id))
    }

    @Test
    fun readOnlyReviewPreservesNotesIdsAndCurrenciesAndRejectsStaleConfirmation() {
        val usd = Account(name = "外币", currency = "USD")
        val raw = listOf(row("one", "-23"), row("two", "-3.50"), row("three", "-4"))
        val empty = Book.new().edit(usd, *raw.toTypedArray())
        val cny = empty.accounts.single { it.currency == "CNY" }
        val prior = raw.mapIndexed { i, page ->
            Entry(
                "import:${page.page}",
                Direction.INCOME,
                day,
                if (i < 2) cny.id else usd.id,
                listOf(2300L, 350L, 400L)[i],
                "奖金",
                "本机备注 $i",
                legacyPage = page.page,
                legacyRevision = page.edited,
            )
        }
        val book = empty.edit(*prior.toTypedArray())
        val (yuan, dollar) = book.incomeCorrections().sortedBy { it.currency }
        assertEquals(2, yuan.count)
        assertEquals(2650L, yuan.total)
        assertEquals(400L, dollar.total)
        assertEquals(2650L, book.balance(cny.id))
        assertFails { yuan.apply(book.edit(prior.first().copy(note = "刚刚修改"))) }
        assertFails { yuan.apply(book.edit(raw.first().copy(edited = "v2", amount = "23"))) }
        val fixed = yuan.apply(book)
        assertEquals(-2650L, fixed.balance(cny.id))
        assertEquals(400L, fixed.balance(usd.id))
        assertEquals(1, fixed.incomeCorrections().size)
        assertFails { yuan.apply(fixed) }
        val done = dollar.apply(fixed)
        assertTrue(done.incomeCorrections().isEmpty())
        assertEquals(book.documents.keys, done.documents.keys)
        for (entry in prior) assertEquals(
            entry.copy(direction = Direction.EXPENSE),
            done.documents[entry.id]?.effective,
        )
        raw.forEach { assertEquals(book.documents[it.id], done.documents[it.id]) }
        val changed = book.edit(raw.first().copy(amount = "-45", edited = "v2"))
        assertEquals(350L, changed.incomeCorrections().single { it.currency == "CNY" }.total)
        assertEquals(
            350L,
            book.delete(prior.first()).incomeCorrections().single { it.currency == "CNY" }.total,
        )
        assertTrue(
            book
                .incomeCorrections(LegacyLink("income", emptyMap(), suggested = Direction.EXPENSE))
                .isEmpty()
        )
    }

    @Test
    fun upgradeReReadsEvenRecentIncomePagesAndOnlyPostsADirectionChangeAfterConfirmation() =
        runTest {
            with(OriginalWorkspace()) {
                val id = addRemote(incomes, amount = "25")
                val untouched = addRemote(incomes, amount = "15")
                addRemote(expenses, amount = "0")
                activate(preview())
                val prior = active!!
                // Simulate the v2.3.5 snapshot: positive projection, no signed raw cache,
                // recent full watermark. The actual Notion pages were always negative.
                active = prior.copy(original = prior.original!!.copy(checkedIncomeSigns = false))
                book =
                    Book(
                            book.documents.mapValues { (_, doc) ->
                                doc.copy(original = doc.original?.copy(sourceDirection = null))
                            }
                        )
                        .validated()
                val entry = book.entries.single { it.legacyPage == id }
                book = book.edit(entry.copy(note = "本机备注"))
                modify(id, obj("Amount" to obj("number" to -25)))
                modify(untouched, obj("Amount" to obj("number" to -15)))
                val writesBefore = writes.size
                assertTrue(book.incomeCorrections(active).isEmpty())
                sync()
                assertEquals(setOf(expenses), incrementalQueries)
                assertTrue(active!!.original!!.checkedIncomeSigns)
                assertEquals(2, book.originalQueue(active!!).corrections)
                assertEquals(0, book.originalQueue(active!!).pending)
                assertTrue(book.originalQueue(active!!).conflicts.isEmpty())
                assertEquals(4000L, book.balance(account.id))
                reboot()
                sync()
                assertEquals(setOf(incomes, expenses), incrementalQueries)
                assertEquals(writesBefore, writes.size)
                val preview = book.incomeCorrections(active).single()
                assertEquals(2, preview.count)
                assertEquals(4000L, preview.total)
                book = preview.apply(book)
                assertEquals(-4000L, book.balance(account.id))
                assertEquals("本机备注", (book.documents.getValue(entry.id).effective as Entry).note)
                assertEquals(1, book.originalQueue(active!!).revise.size)
                reboot()
                sync(true)
                assertTrue(book.incomeCorrections(active).isEmpty())
                assertEquals(0, book.originalQueue(active!!).pending)
                assertEquals("本机备注", props(id).child("Reminder").rich("title"))
                assertEquals("-25", props(id).child("Amount").str("number"))
                assertEquals(writesBefore + 1, writes.size)
                assertEquals(setOf("Reminder"), writes.last().second.child("properties").keys)
                assertEquals(0, detailCreates)
            }
        }

    @Test
    fun firstBindingNeverUploadsAnOldIncomeOverANegativePage() = runTest {
        with(OriginalWorkspace()) {
            val id = addRemote(incomes, amount = "-25")
            val raw = Legacy(id, "示例", "-25", "工资", date, source = incomes, edited = stamp)
            val old =
                local("import:$id", Direction.INCOME).copy(legacyPage = id, legacyRevision = stamp)
            book = book.edit(raw, old)
            val before = preview()
            assertEquals(1, before.queue.corrections)
            assertEquals(0, before.queue.pending)
            assertTrue(writes.isEmpty())
            assertEquals(Direction.INCOME, book.entries.single().direction)
            book = book.incomeCorrections(saved).single().apply(book)
            val reviewed = preview()
            assertEquals(1, reviewed.merge.matched)
            assertEquals(0, reviewed.queue.corrections)
            assertEquals(0, reviewed.queue.pending)
            activate(reviewed)
            val size = writes.size
            sync()
            assertEquals(size, writes.size)
            assertEquals(id, book.documents.getValue(old.id).original?.page)
            assertEquals("-25", props(id).child("Amount").str("number"))
        }
    }

    @Test
    fun realDivergenceAndIncompatibleRefundsRemainExplicitConflicts() = runTest {
        with(OriginalWorkspace()) {
            val id = addRemote(incomes)
            activate(preview())
            val old = book.entries.single()
            book = book.edit(old.copy(note = "本机独立编辑"))
            modify(id, obj("Amount" to obj("number" to -40)))
            sync()
            assertTrue(book.incomeCorrections(active).isEmpty())
            val conflict = book.originalQueue(active!!).conflicts.single()
            assertEquals("-40.00", conflict.original?.conflict?.amount)
            assertEquals("本机独立编辑", book.entries.single().note)
            book = book.chooseOriginal(conflict, keepLocal = false)
            assertEquals(-4000L, book.balance(account.id))
            val debit = book.entries.single()
            book =
                book.edit(
                    local(direction = Direction.REFUND, amount = 500L).copy(refundOf = debit.id)
                )
            modify(id, obj("Amount" to obj("number" to 40)))
            sync()
            val reversed = book.originalQueue(active!!).conflicts.single()
            assertFails { book.chooseOriginal(reversed, keepLocal = false) }
            book = book.chooseOriginal(reversed, keepLocal = true)
            sync()
            assertEquals("-40.00", props(id).child("Amount").str("number"))
            assertTrue(book.originalQueue(active!!).conflicts.isEmpty())
            assertEquals(-3500L, book.balance(account.id))
        }
    }

    @Test
    fun keepingLocalDetailsOnAChangedImportedDebitNeverWritesAPositiveNumber() = runTest {
        with(OriginalWorkspace()) {
            val id = addRemote(incomes)
            activate(preview())
            val old = book.entries.single()
            book = book.edit(old.copy(minor = 1234L, note = "本机备注"))
            modify(id, obj("Amount" to obj("number" to -44)))
            sync()
            val conflict = book.originalQueue(active!!).conflicts.single()
            assertTrue(conflict.hasImportedDebit())
            assertFalse(conflict.isIncomeCorrection())
            book = book.chooseOriginal(conflict, keepLocal = true)
            assertEquals(-1234L, book.balance(account.id))
            sync()
            assertEquals("-12.34", props(id).child("Amount").str("number"))
            assertEquals("本机备注", props(id).child("Reminder").rich("title"))
            assertEquals(0, detailCreates)
        }
    }

    @Test
    fun singleIncomeRouteKeepsNegativeExpensesWritableAndNewExpensesLocal() = runTest {
        with(OriginalWorkspace()) {
            val id = addRemote(incomes, amount = "-15")
            activate(api.previewOriginal(book, saved, account.id, listOf(saved.sources.last())))
            book = book.edit(book.entries.single().copy(minor = 900), local())
            assertEquals(1, book.originalQueue(active!!).localOnly)
            sync()
            assertEquals("-9.00", props(id).child("Amount").str("number"))
            assertEquals(0, detailCreates)
            assertEquals(0, book.originalQueue(active!!).pending)
        }
    }

    @Test
    fun originalEditsAndRetryUseTheSameNegativeIncomePageAndNewExpensesUseTheirOwnTable() =
        runTest {
            with(OriginalWorkspace()) {
                val id = addRemote(incomes, amount = "-32.51")
                val salary = addRemote(incomes, amount = "100")
                val regular = addRemote(expenses, amount = "10")
                activate(preview())
                fun debit() = book.entries.single { it.legacyPage == id }
                assertEquals(Direction.EXPENSE, debit().direction)
                assertEquals(3251L, debit().minor)
                assertEquals(5749L, book.balance(account.id))
                assertTrue(book.originalQueue(active!!).revise.isEmpty())
                reboot()
                book = book.edit(debit().copy(minor = 2105, note = "已核对"))
                losePatch = true
                assertFails { sync() }
                reboot()
                sync()
                assertEquals("-21.05", props(id).child("Amount").str("number"))
                assertEquals(
                    1,
                    writes.count {
                        it.first == "pages/$id" && "Amount" in it.second.child("properties")
                    },
                )
                assertEquals("已核对", props(id).child("Reminder").rich("title"))
                assertEquals(0, detailCreates)
                book = book.edit(debit().copy(note = "仅备注", date = date.shift(1)), local())
                sync()
                assertEquals(incomes, source(id))
                assertEquals("100", props(salary).child("Amount").str("number"))
                assertEquals("10", props(regular).child("Amount").str("number"))
                assertEquals(1, detailCreates)
                assertEquals(2, rows.keys.count { source(it) == expenses })
                assertEquals("-21.05", props(id).child("Amount").str("number"))
                assertEquals(1, props(id).child("月度收入").getValue("relation").jsonArray.size)
                assertEquals(1, props(id).child("周度收入").getValue("relation").jsonArray.size)
                val row = debit()
                book = book.delete(row)
                sync()
                assertEquals("true", rows.getValue(id).str("in_trash"))
                book = book.restore(row.id)
                sync()
                assertEquals("false", rows.getValue(id).str("in_trash"))
                assertEquals("-21.05", props(id).child("Amount").str("number"))
                assertEquals(1, detailCreates)
            }
        }
}
