package accounting

import accounting.model.*
import accounting.model.Range
import accounting.ui.reminders
import kotlin.test.*
import kotlinx.datetime.*

class WorkflowTest {
    private val date = LocalDate(2026, 12, 31)
    private val china = Account(name = "现金", currency = "CNY")
    private val yen = Account(name = "交通卡", currency = "JPY", since = date)
    private val settings = Settings(zone = "Asia/Shanghai")
    private val base = Book.new(settings, china).edit(yen)
    private val plan =
        Plan(
            title = "补贴",
            start = date,
            frequency = Frequency.MONTHLY,
            minor = 1000,
            currency = "JPY",
            account = yen.id,
        )

    @Test
    fun openingCutoffAndRefundBreakdown() {
        val travel =
            Entry(
                direction = Direction.EXPENSE,
                date = date.shift(-1),
                account = yen.id,
                minor = 500,
                category = "交通",
                quote = Quote(5000000L, date),
            )
        val refund =
            travel.copy(
                id = newId(),
                direction = Direction.REFUND,
                date = date,
                minor = 200,
                refundOf = travel.id,
            )
        val b = base.edit(travel, refund)
        assertEquals(200L, b.balance(yen.id))
        assertEquals(1500L, b.totals(b.entries).expense)
        assertEquals(listOf("交通" to 1500L), b.breakdown(b.entries, false))
        assertTrue(
            Search(status = "已入账", currency = "JPY", account = yen.id, text = "交通卡")
                .matches(b, travel)
        )
        assertFalse(Search(type = "收入").matches(b, refund))
    }

    @Test
    fun calendarBoundariesAndNotificationTimezone() {
        val jan = date.shift(1)
        assertEquals(Span(jan, LocalDate(2027, 1, 31)), period(jan, Range.MONTH, true))
        assertEquals(
            Span(LocalDate(2026, 12, 28), LocalDate(2027, 1, 3)),
            period(jan, Range.WEEK, true),
        )
        val book = base.edit(plan)
        val due = book.occurrences(date).single()
        val delayed = book.edit(Decision(due.key, Resolution.DEFER, jan))
        val next = delayed.reminders(date, 0).first()
        assertEquals(due.key, next.key)
        assertEquals(
            kotlin.time.Instant.parse("2027-01-01T01:00:00Z").epochSeconds,
            next.epochSeconds,
        )
        assertNotEquals(
            next.key,
            book.edit(Decision(due.key, Resolution.SKIP)).reminders(date, 0).first().key,
        )
        assertTrue(book.edit(plan.copy(paused = true)).reminders(date, 0).isEmpty())
    }

    @Test
    fun valuationChangeDoesNotInflateIncomeOrTransferSpread() {
        val usd = Account(name = "USD", currency = "USD")
        val price = Quote(720000000, date)
        val salary =
            Entry(
                direction = Direction.INCOME,
                account = usd.id,
                minor = 100000,
                date = date,
                category = "工资",
                quote = price,
            )
        val move =
            Entry(
                direction = Direction.TRANSFER,
                date = date,
                account = usd.id,
                destination = china.id,
                minor = 10000,
                received = 71800,
                feeAccount = usd.id,
                fee = 100,
                feeQuote = price,
                sentQuote = price,
                category = "转账",
            )
        val value =
            base.edit(
                usd,
                salary,
                move,
                Rate("USD", "CNY", price),
                Rate("USD", "CNY", Quote(730000000, date.shift(1))),
            )
        assertEquals(-200, value.spread(move))
        assertEquals(0, value.revaluation(Span(date, date)))
        assertEquals(8990, value.revaluation(Span(date, date.shift(1))))
        assertEquals(719280, value.totals(value.entries).net)
        assertEquals(728070, value.valuation(date.shift(1)).first)
    }

    @Test
    fun unlinkDoesNotOverwriteIndependentIncome() {
        val book = base.edit(plan)
        val receipt =
            book.receive(book.occurrences(date).single(), 1000, 1000, yen.id, date, null, false)
        val unlinked = receipt.unlink(receipt.entries.first())
        val newReceipt =
            unlinked.receive(
                unlinked.occurrences(date).single(),
                1000,
                1000,
                yen.id,
                date,
                null,
                false,
            )
        assertEquals(2, newReceipt.entries.size)
        assertEquals(2000, newReceipt.balance(yen.id))
        assertEquals(1000, newReceipt.occurrences(date).single().paid)
    }

    @Test
    fun aDifferentBaseMakesAnIndependentRecoverableBook() {
        val tx =
            Entry(
                direction = Direction.INCOME,
                date = date,
                account = china.id,
                minor = 720000,
                category = "工资",
            )
        val unpaid = tx.copy(id = newId(), date = date.shift(-1), minor = 5000)
        val b = base.edit(tx, unpaid, Rate("USD", "CNY", Quote(720000000, date)))
        val result = b.reprice("USD")
        assertEquals(1, result.after.missing)
        assertEquals(100000, result.after.income)
        assertEquals(b.balance(china.id), result.book.balance(china.id))
        assertNotEquals(b.settings.bookId, result.book.settings.bookId)
        assertEquals("CNY", b.settings.base)
        assertEquals(725000, b.totals(b.entries).income)
        assertTrue(result.book.documents.values.all { it.page == null && it.synced == null })
    }

    @Test
    fun changingScheduleKeepsPriorPayments() {
        val book = base.edit(plan)
        val paid =
            book.receive(book.occurrences(date).single(), 1000, 1000, yen.id, date, null, false)
        val changed = paid.revise(plan, plan.copy(minor = 1700), date.monthShift(1))
        val list = changed.occurrences(date.monthShift(2))
        assertEquals(listOf(0L, 1700L, 1700L), list.map { it.remaining })
        assertEquals(2, changed.plans.size)
        assertEquals(1000, changed.balance(yen.id))
        assertFails { paid.revise(plan, plan.copy(minor = 1700), date) }
    }

    @Test
    fun changingAScheduleDoesNotInvalidateTrashedReceipts() {
        val b = base.edit(plan)
        val paid = b.receive(b.occurrences(date).single(), 1000, 1000, yen.id, date, null, false)
        val original = paid.entries.single()
        val trashed = paid.delete(original)
        assertEquals(date, trashed.lastProcessed(plan))
        val changed = trashed.revise(plan, plan.copy(minor = 1700), date.monthShift(1))
        val restored = changed.restore(original.id)
        assertEquals(1000L, restored.balance(yen.id))
        assertEquals(
            listOf(0L, 1700L),
            restored.occurrences(date.monthShift(1)).map { it.remaining },
        )
    }

    @Test
    fun trashCannotChangeCurrencyOnRestore() {
        val income =
            Entry(
                direction = Direction.INCOME,
                date = date,
                account = china.id,
                minor = 10000,
                category = "工资",
            )
        val trashed = base.edit(income).edit(remove = setOf(income.id))
        assertTrue(trashed.hasEntryHistory)
        assertFails { trashed.edit(china.copy(currency = "JPY")) }
        assertFails { trashed.edit(trashed.settings.copy(base = "USD")) }
        val recovered = trashed.reprice("USD").book.restore(income.id)
        assertEquals(10000L, recovered.balance(china.id))
        assertEquals("CNY", recovered.account(china.id).currency)
        assertEquals(1, recovered.totals(recovered.entries).missing)
    }

    @Test
    fun manualReceiptCanOnlyLinkOnceAndPricesStayFrozen() {
        val entry =
            Entry(
                direction = Direction.INCOME,
                date = date,
                account = yen.id,
                minor = 1000,
                category = "奖金",
            )
        val b = base.edit(entry, plan)
        val target = b.occurrences(date).single()
        val paid = b.receive(target, 1000, 1000, entry.account, date, null, false, entry)
        assertEquals(1, paid.entries.size)
        assertEquals(1000L, paid.balance(yen.id))
        val future = paid.addPrices(listOf(Rate("JPY", "CNY", Quote(4800000, date.shift(1)))))
        assertEquals(1, future.totals(future.entries).missing)
        assertEquals(4800L, future.valuation(date.shift(1)).first)
        assertFails { paid.receive(target, 1000, 1000, entry.account, date, null, false, entry) }
    }
}
