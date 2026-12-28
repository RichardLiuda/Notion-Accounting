package accounting

import accounting.model.*
import kotlin.test.*
import kotlinx.datetime.LocalDate

class SearchFilteringTest {
    @Test
    fun filtersPreserveTextMatchingAndIndependentAccountRoles() {
        val day = LocalDate(2026, 12, 31)
        val cash = Account(name = "现金", currency = "CNY")
        val bank = Account(name = "Bank", currency = "USD")
        val card = Account(name = "Tokyo", currency = "JPY")
        val meal =
            Entry(
                direction = Direction.EXPENSE,
                date = day,
                account = cash.id,
                minor = 1200,
                category = "吃饭",
                note = "Coffee",
            )
        val refund =
            meal.copy(
                id = newId(),
                direction = Direction.REFUND,
                minor = 200,
                refundOf = meal.id,
                note = "",
            )
        val salary =
            Entry(
                direction = Direction.INCOME,
                date = day,
                account = bank.id,
                minor = 100000,
                category = "工资",
            )
        val pending = salary.copy(id = newId(), pending = true, date = day.shift(1))
        val transfer =
            Entry(
                direction = Direction.TRANSFER,
                date = day,
                account = cash.id,
                destination = bank.id,
                minor = 7200,
                received = 1000,
                category = "转账",
                fee = 10,
                feeAccount = card.id,
            )
        val book =
            Book.new(Settings(zone = "Asia/Shanghai"), cash)
                .edit(bank, card, meal, refund, salary, pending, transfer)

        fun expect(search: Search, vararg entries: Entry) {
            assertEquals(search != Search(), search.active)
            assertEquals(entries.toSet(), book.entries.filter { search.matches(book, it) }.toSet())
        }

        expect(Search(), *book.entries.toTypedArray())
        expect(Search(allTime = true), *book.entries.toTypedArray())
        expect(Search(text = " \t "), *book.entries.toTypedArray())
        expect(Search(text = "  cOFfEe  "), meal)
        expect(Search(text = "12-31"), meal, refund, salary, transfer)
        expect(Search(text = "退款"), refund)
        expect(Search(category = "吃饭"), meal, refund)
        expect(Search(text = "bank · usd"), salary, pending, transfer)
        expect(Search(type = "收入", status = "已入账"), salary)
        expect(Search(status = "待到账"), pending)
        expect(Search(status = "待折算"), salary, transfer)
        expect(Search(account = bank.id, currency = "JPY", text = "现金"), transfer)
        expect(Search(account = card.id, currency = "CNY", text = "tokyo"), transfer)
        expect(Search(account = card.id, type = "收入"))
        expect(Search(status = "待到账", category = "吃饭"))
    }
}
