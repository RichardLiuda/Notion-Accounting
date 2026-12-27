package accounting

import accounting.model.*
import kotlin.test.*
import kotlinx.datetime.*
import kotlinx.serialization.encodeToString

class AccountingTest {
    val jan = LocalDate(2028, 1, 31)
    val feb = LocalDate(2028, 2, 29)
    val usd = Account("usd", "美元", "USD")
    val cny = Account("cny", "人民币", "CNY")
    val rate = Quote(720000000L, jan)
    val plan = Plan("monthly", "工资", jan, Frequency.MONTHLY, 100000L, "USD", "usd")
    val book = Book.new(Settings(zone = "Asia/Shanghai"), cny).edit(usd, plan)
    val due
        get() = book.occurrences(jan).single()

    fun receive(b: Book = book, minor: Long = 100000) =
        b.receive(b.occurrences(jan).single(), minor, minor, "usd", feb, rate, false)

    fun transfer() =
        Entry(
            direction = Direction.TRANSFER,
            date = feb,
            account = "usd",
            minor = 10000,
            destination = "cny",
            received = 71800,
            category = "转账",
            fee = 100,
            feeAccount = "usd",
            feeQuote = rate,
        )

    @Test
    fun amountsAreExact() {
        assertEquals(30L, Money.parse("0.10", "CNY")!! + Money.parse("0.2", "CNY")!!)
        assertEquals(100018L, Money.parse("1,000.18", "USD"))
        assertEquals(1L, Money.parse(".001", "KWD"))
        assertEquals(1000L, Money.parse("1000", "JPY"))
        for (s in
            listOf("1.2", ".", "NaN", "1e3", "-10", " ", "3,00", "999999999999999")) assertNull(
            Money.parse(s, "JPY"),
            s,
        )
        assertEquals("1,299.00", Money.text(129900, "USD"))
        assertEquals("7.18", Money.quote(Money.exchange(10000, "USD", 71800, "CNY")!!))
        assertEquals(123L, Money.convert(12300, "USD", "JPY", Money.ONE))
        assertEquals(123000L, Money.convert(123, "JPY", "KWD", Money.ONE))
        assertEquals(1L, Money.convert(1, "USD", "CNY", Money.rate("0.5")))
        assertEquals(-1L, Money.convert(-1, "USD", "CNY", Money.rate("0.5")))
        assertNull(Money.convert(Money.MAX, "USD", "CNY", Money.rate("1000")))
        assertEquals(99999999999998L, Money.convert(99999999999998L, "USD", "CNY", Money.ONE))
    }

    @Test
    fun salaryTransferAndRevaluation() {
        assertEquals(0, book.balance("usd"))
        val paid = receive()
        assertEquals(0, paid.totals(paid.entries.filter { it.date <= jan }).income)
        val move = transfer()
        val exchanged = paid.edit(move)
        assertEquals(89900L, exchanged.balance("usd"))
        assertEquals(71800L, exchanged.balance("cny"))
        val totals = exchanged.totals(exchanged.entries)
        assertEquals(720000L, totals.income)
        assertEquals(720L, totals.expense)
        assertEquals(719280L, totals.net)
        val repriced = exchanged.addPrices(listOf(Rate("USD", "CNY", Quote(730000000, feb))))
        assertEquals(totals, repriced.totals(repriced.entries))
        assertEquals(
            728070L,
            repriced.balance("cny") +
                Money.convert(
                    repriced.balance("usd"),
                    "USD",
                    "CNY",
                    repriced.quote("USD", feb)?.rate,
                )!!,
        )
        val undone = repriced.delete(move)
        assertEquals(100000, undone.balance("usd"))
        assertEquals(0, undone.balance("cny"))
        assertEquals(89900, undone.restore(move.id).balance("usd"))
    }

    @Test
    fun repeatRulesStayAnchored() {
        assertEquals(
            listOf(jan, feb, LocalDate(2028, 3, 31)),
            plan.dates(LocalDate(2028, 3, 31)).toList(),
        )
        assertEquals(
            LocalDate(2029, 2, 28),
            plan.copy(start = feb, frequency = Frequency.YEARLY).dateAt(1),
        )
        assertEquals(jan.shift(14), plan.copy(frequency = Frequency.FORTNIGHT).dateAt(1))
        assertEquals(2, plan.copy(end = feb).dates(jan.monthShift(5)).count())
        assertEquals(
            jan,
            plan.copy(start = jan.monthStart(), frequency = Frequency.LAST_DAY).dateAt(0),
        )
        assertEquals(jan, jan.weekStart(true))
        assertEquals(jan.shift(-1), jan.weekStart(false))
        val deferred = book.edit(Decision(due.key, Resolution.DEFER, feb))
        assertEquals(feb, deferred.occurrences(jan).single().due)
        assertEquals(due.key, deferred.occurrences(jan).single().key)
    }

    @Test
    fun partialReceiptAndManualLink() {
        val partial = receive(minor = 60000)
        val unpaid = partial.occurrences(jan).single()
        assertEquals(40000, unpaid.remaining)
        val manual =
            Entry(
                direction = Direction.INCOME,
                date = feb,
                account = "usd",
                minor = 40000,
                category = "奖金",
            )
        val paid =
            partial.edit(manual).receive(unpaid, 40000, 40000, "usd", feb, null, false, manual)
        assertTrue(paid.occurrences(jan).single().completed)
        assertEquals(100000, paid.balance("usd"))
        val original = paid.unlink(paid.entries.first { it.id == manual.id })
        assertEquals(100000, original.balance("usd"))
        assertEquals(40000, original.occurrences(jan).single().remaining)
        assertFailsWith<IllegalArgumentException> { receive(paid) }
        val converted = book.receive(due, 358000, 50000, "cny", feb, null, false)
        assertEquals(50000, converted.occurrences(jan).single().remaining)
        assertEquals(358000, converted.balance("cny"))
        assertTrue(
            book
                .receive(due, 98000, 98000, "usd", jan, null, true)
                .occurrences(jan)
                .single()
                .completed
        )
    }

    @Test
    fun sameFullPaymentHasStableId() {
        val a = receive()
        val b = receive()
        assertEquals(a.entries.single().id, b.entries.single().id)
        assertFailsWith<IllegalArgumentException> {
            a.receive(due, 100000, 100000, "usd", feb, rate, false)
        }
        val restored = a.delete(a.entries.single())
        assertFalse(restored.occurrences(jan).single().completed)
        assertEquals(100000L, receive(restored).balance("usd"))
    }

    @Test
    fun pendingAndMissingQuoteAreDifferent() {
        val pending =
            Entry(
                direction = Direction.INCOME,
                date = jan,
                account = "usd",
                minor = 500,
                category = "工资",
                pending = true,
            )
        val b = book.edit(pending)
        assertEquals(0, b.balance("usd"))
        assertEquals(1, b.totals(b.entries).pending)
        val posted = b.edit(pending.copy(pending = false))
        assertEquals(500, posted.balance("usd"))
        assertEquals(1, posted.totals(posted.entries).missing)
        val fixed = posted.addPrices(listOf(Rate("USD", "CNY", rate)))
        assertEquals(3600, fixed.totals(fixed.entries).income)
        assertEquals(
            3600,
            fixed
                .addPrices(listOf(Rate("USD", "CNY", rate.copy(rate = Money.ONE))))
                .totals(fixed.entries)
                .income,
        )
    }

    @Test
    fun refundsAndAtomicValidation() {
        val item =
            Entry(
                direction = Direction.EXPENSE,
                date = jan,
                account = "cny",
                minor = 500,
                category = "谷子",
            )
        val refund =
            item.copy(id = "refund", direction = Direction.REFUND, refundOf = item.id, minor = 350)
        val b = book.edit(item, refund)
        assertEquals(150, b.totals(b.entries).expense)
        assertEquals(-150, b.balance("cny"))
        assertFails { b.edit(refund.copy(minor = 501)) }
        assertFails { b.delete(item) }
        assertFails { b.edit(transfer().copy(destination = "usd")) }
        assertFails { b.edit(item.copy(minor = 0L)) }
        assertFails { b.edit(cny.copy(currency = "EUR")) }
        assertFails { b.edit(b.settings.copy(base = "USD")) }
        assertEquals(2, b.entries.size)
    }

    @Test
    fun ambiguousLegacyAndBackup() {
        val raw = Legacy("dummy", "旧账", "35.60", "旧标签", jan, "备注")
        val b = book.edit(raw)
        assertEquals(0, b.totals(b.entries).posted)
        val imported = b.importLegacy(listOf(raw), cny, Direction.INCOME)
        assertEquals(3560, imported.balance("cny"))
        assertEquals("旧标签", imported.entries.single().category)
        assertFails { imported.importLegacy(listOf(raw), cny, Direction.INCOME) }
        val text = format.encodeToString(imported.archive())
        val restored = Book.from(format.decodeFromString<Archive>(text))
        assertEquals(imported.documents, restored.documents)
        assertFails { Book.from(imported.archive().copy(version = 3)) }
    }
}
