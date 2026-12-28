package accounting.model

import kotlinx.datetime.*

enum class Range(val label: String) {
    DAY("日"),
    WEEK("周"),
    MONTH("月"),
    YEAR("年"),
    CUSTOM("自选"),
}

data class Span(val start: LocalDate, val end: LocalDate) {
    operator fun contains(date: LocalDate) = date in start..end

    val label: String
        get() =
            when {
                start == end -> "${start.year}年${start.chineseDay()}"
                start == start.monthStart() && end == start.monthEnd() ->
                    "${start.year}年${start.month.number}月"
                start.month.number == 1 && start.day == 1 && end == LocalDate(start.year, 12, 31) ->
                    "${start.year}年"
                start.year == end.year ->
                    "${start.year}年${start.chineseDay()} – ${end.chineseDay()}"
                else -> "$start – $end"
            }
}

fun period(date: LocalDate, range: Range, monday: Boolean, custom: Span? = null) =
    when (range) {
        Range.DAY -> Span(date, date)
        Range.WEEK -> date.weekStart(monday).let { Span(it, it.shift(6)) }
        Range.MONTH -> Span(date.monthStart(), date.monthEnd())
        Range.YEAR -> Span(LocalDate(date.year, 1, 1), LocalDate(date.year, 12, 31))
        Range.CUSTOM -> custom ?: Span(date.monthStart(), date)
    }

fun LocalDate.step(range: Range, count: Int): LocalDate =
    when (range) {
        Range.DAY -> shift(count)
        Range.WEEK -> shift(7 * count)
        Range.YEAR -> monthShift(12 * count)
        else -> monthShift(count)
    }

data class Search(
    val text: String = "",
    val type: String = "",
    val account: String = "",
    val category: String = "",
    val currency: String = "",
    val status: String = "",
    val allTime: Boolean = false,
) {
    // A whitespace-only search is still an active filter in the UI, but matches every text.
    val active =
        allTime ||
            text.isNotEmpty() ||
            type.isNotEmpty() ||
            account.isNotEmpty() ||
            category.isNotEmpty() ||
            currency.isNotEmpty() ||
            status.isNotEmpty()
    private val query = text.trim()

    private inline fun anyAccount(
        book: Book,
        entry: Entry,
        matches: (Account) -> Boolean,
    ): Boolean =
        matches(book.account(entry.account)) ||
            (entry.destination != null && matches(book.account(entry.destination))) ||
            (entry.feeAccount != null && matches(book.account(entry.feeAccount)))

    fun matches(book: Book, entry: Entry): Boolean {
        if (type.isNotEmpty() && entry.direction.label != type) return false
        if (account.isNotEmpty() && !entry.involves(account)) return false
        if (category.isNotEmpty() && entry.category != category) return false
        when (status) {
            "待到账" -> if (!entry.pending) return false
            "已入账" -> if (entry.pending) return false
            "待折算" -> if (entry.pending || book.reported(entry) != null) return false
        }
        if (currency.isNotEmpty() && !anyAccount(book, entry) { it.currency == currency })
            return false
        return query.isEmpty() ||
            entry.note.contains(query, ignoreCase = true) ||
            entry.category.contains(query, ignoreCase = true) ||
            entry.direction.label.contains(query, ignoreCase = true) ||
            entry.date.toString().contains(query, ignoreCase = true) ||
            anyAccount(book, entry) { it.label.contains(query, ignoreCase = true) }
    }
}

fun Book.valuation(date: LocalDate): Pair<Long, Int> {
    var total = 0L
    var missing = 0
    for (a in accounts) {
        val balance = balance(a.id)
        if (balance == 0L) continue
        val value = Money.convert(balance, a.currency, settings.base, quote(a.currency, date)?.rate)
        if (value == null) missing++ else total += value
    }
    return total to missing
}

fun Book.spread(entry: Entry): Long? {
    if (!entry.transfer) return null
    val from = account(entry.account).currency
    val to = account(entry.destination!!).currency
    if (from == to) return 0
    val paid = Money.convert(entry.minor, from, settings.base, entry.sentQuote?.rate) ?: return null
    val received =
        Money.convert(entry.received, to, settings.base, entry.receivedQuote?.rate) ?: return null
    return received - paid
}

/**
 * Separate change in the reporting value of foreign balances from transfer spread. Missing opening,
 * movement or closing prices make the result incomplete, never zero.
 */
fun Book.revaluation(span: Span): Long? {
    var result = 0L
    for (pocket in accounts.filter { it.currency != settings.base }) {
        val start = span.start.shift(-1)
        val code = pocket.currency
        fun value(minor: Long, q: Quote?): Long? =
            if (minor == 0L) 0L else Money.convert(minor, code, settings.base, q?.rate)
        val opening = value(balance(pocket.id, start), quote(code, start)) ?: return null
        val closing = value(balance(pocket.id, span.end), quote(code, span.end)) ?: return null
        var change = closing - opening
        if (pocket.since != null && pocket.since in span)
            change -= value(pocket.opening, quote(code, pocket.since)) ?: return null
        for (e in entries) {
            if (e.pending || e.date !in span || pocket.since != null && e.date < pocket.since)
                continue
            if (e.account == pocket.id)
                change -= value(e.signed, if (e.transfer) e.sentQuote else e.quote) ?: return null
            if (e.destination == pocket.id)
                change -= value(e.received, e.receivedQuote) ?: return null
            if (e.feeAccount == pocket.id) change += value(e.fee, e.feeQuote) ?: return null
        }
        result += change
    }
    return result
}

fun Book.breakdown(rows: List<Entry>, income: Boolean): List<Pair<String, Long>> =
    rows
        .asSequence()
        .filter { !it.pending && (it.direction == Direction.INCOME) == income }
        .mapNotNull { e ->
            reported(e)?.takeIf { it != 0L }?.let { (if (e.transfer) "手续费" else e.category) to it }
        }
        .groupBy({ it.first }, { it.second })
        .map { it.key to it.value.sum() }
        .sortedByDescending { it.second }
