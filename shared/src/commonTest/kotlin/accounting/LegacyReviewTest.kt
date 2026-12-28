package accounting

import accounting.model.*
import kotlin.test.*
import kotlinx.datetime.LocalDate

class LegacyReviewTest {
    private val day = LocalDate(2026, 10, 1)

    private fun row(id: String, amount: String = "1", date: LocalDate? = day) =
        Legacy(id, "", amount, "日用", date, source = "expenses", edited = "v1")

    @Test
    fun partitionUsesSelectedCurrencyAndOnlyAddsEligibleAbsoluteAmounts() {
        val negative = row("refund", "-3.45")
        val fractional = row("fraction", "1.234")
        val integer = row("whole", "7")
        val zero = row("zero", "0")
        val missing = row("missing", date = null)
        val rows = listOf(negative, fractional, integer, zero, missing)
        val batch = LegacyReviewBatch(rows, "CNY")
        assertEquals(listOf(negative, integer), batch.ready)
        assertEquals(listOf(fractional, zero, missing), batch.issues)
        assertEquals(1045L, batch.total)
        assertEquals(7L, LegacyReviewBatch(rows, "JPY").total)
        assertEquals(11684L, LegacyReviewBatch(rows, "KWD").total)
        assertEquals("金额为零", zero.problems("CNY"))
        assertEquals("金额超过 2 位小数", fractional.problems("CNY"))
        assertEquals("缺少日期", missing.problems("CNY"))
        assertEquals("日用", negative.caption)
        assertEquals("备注", negative.copy(description = "备注", title = "标题").caption)
        val bad =
            listOf(
                row("empty", ""),
                row("huge", "99999999999999"),
                row("time", date = LocalDate(1800, 1, 1)),
                row("category").copy(tag = "x".repeat(81)),
                row("note").copy(description = "x".repeat(801)),
            )
        assertEquals(bad, LegacyReviewBatch(bad, "CNY").issues)
    }

    @Test
    fun individualCorrectionsPreserveRawValuesAndUseTheVerifiedDateForReports() {
        val a = row("a", "0", null)
        val b = row("b", "2.325")
        val book = Book.new().edit(a, b)
        val account = book.activeAccounts.single()
        val type = Direction.EXPENSE
        assertFails { book.importLegacy(book.legacy, account, type, day, 123) }
        assertFails { book.importLegacy(listOf(a), account, type, day, 0) }
        assertFails { book.importLegacy(listOf(a), account, type, amountOverride = 123) }
        assertFails { book.importLegacy(listOf(b), account, type) }
        val fixed = LegacyImport(book, listOf(a), account, type, day, 123).apply(book)
        val entry = fixed.entries.single()
        assertEquals(123L, entry.minor)
        assertEquals(LocalDate(2026, 9, 28), entry.date.weekStart(true))
        assertEquals(day, entry.date.monthStart())
        assertEquals(a, fixed.documents[a.id]?.effective)
        assertEquals(listOf(b), fixed.legacy)
        assertEquals(-123L, fixed.balance(account.id))
        assertFails { fixed.importLegacy(listOf(a), account, type, day, 123) }
    }

    @Test
    fun metadataOnlyRefreshPreservesLocalCorrectionsAndRealChangesRequireReview() {
        val source = row("a", "0")
        val initial = Book.new().edit(source)
        val account = initial.activeAccounts.single()
        val fixed =
            initial.importLegacy(listOf(source), account, Direction.INCOME, amountOverride = 235)
        val refresh = fixed.edit(source.copy(edited = "summary-linked"))
        assertTrue(refresh.legacy.isEmpty())
        assertEquals(235L, refresh.balance(account.id))
        val changed = source.copy(amount = "3", edited = "v2")
        val update = refresh.edit(changed)
        assertEquals(listOf(changed), update.legacy)
        val request = LegacyImport(update, update.legacy, account, Direction.INCOME)
        assertEquals(1, request.replacements)
        assertFails { request.apply(update.edit(update.entries.single().copy(note = "本地更新"))) }
        val replaced = request.apply(update)
        assertEquals(300L, replaced.entries.single().minor)
        assertTrue(replaced.legacy.isEmpty())
    }

    @Test
    fun sourceAndSelectionStayBoundThroughCommit() {
        val a = row("a")
        val b = row("b").copy(source = "income")
        val origin = Book.new().edit(a, b)
        val account = origin.activeAccounts.single()
        val request = LegacyImport(origin, listOf(a), account, Direction.EXPENSE)
        assertEquals(0, request.replacements)
        assertFails { origin.importLegacy(listOf(a, b), account, Direction.EXPENSE) }
        assertFails { request.apply(Book.new(initial = account).edit(a)) }
        assertFails { request.apply(origin.edit(account.copy(currency = "JPY"))) }
        assertFails { request.apply(origin.edit(a.copy(amount = "5", edited = "v2"))) }
        val imported = request.apply(origin)
        assertEquals(listOf(b), imported.legacy)
        assertFails { request.apply(imported) }
    }
}
