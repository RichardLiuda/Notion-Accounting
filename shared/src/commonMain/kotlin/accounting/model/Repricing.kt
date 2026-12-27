package accounting.model

import kotlinx.datetime.LocalDate

data class Repricing(val before: Totals, val after: Totals, val book: Book)

/**
 * Rebuild historical reporting prices from original minor units, never from rounded reports. Only
 * rates on the actual posting date can be used to cross to a new base.
 */
fun Book.reprice(newBase: String): Repricing {
    val oldBase = settings.base
    require(newBase in Money.currencies && newBase != oldBase) { "请选择另一种本位币" }
    require(conflictCount == 0) { "请先核对同步冲突" }
    val rateIndex =
        items.filterIsInstance<Rate>().associateBy { Triple(it.currency, it.base, it.quote.date) }
    fun price(code: String, date: LocalDate, existing: Quote? = null): Quote? {
        if (code == newBase) return null
        rateIndex[Triple(code, newBase, date)]?.let {
            return it.quote
        }
        val target = rateIndex[Triple(newBase, oldBase, date)]?.quote ?: return null
        val source =
            if (code == oldBase) Money.ONE
            else
                existing?.rate ?: rateIndex[Triple(code, oldBase, date)]?.quote?.rate ?: return null
        return Money.cross(target.rate, source)?.let { Quote(it, date, "交叉折算") }
    }
    fun update(e: Entry): Entry {
        val code = account(e.account).currency
        return if (e.transfer)
            e.copy(
                sentQuote = price(code, e.date, e.sentQuote),
                receivedQuote = price(account(e.destination!!).currency, e.date, e.receivedQuote),
                feeQuote = e.feeAccount?.let { price(account(it).currency, e.date, e.feeQuote) },
            )
        else e.copy(quote = price(code, e.date, e.quote))
    }
    val updated = documents.toMutableMap()
    fun record(item: Item) {
        val d = updated[item.id]
        if (d?.current?.item == item) return
        val v =
            Version(
                item,
                removed = d?.current?.removed ?: false,
                superseded = d?.current?.superseded.orEmpty(),
            )
        updated[item.id] = d?.copy(current = v) ?: Document(v)
    }
    for (d in documents.values) (d.current.item as? Entry)?.let { record(update(it)) }
    for (date in quotes.map { it.quote.date }.distinct()) {
        for (code in (accounts.map { it.currency } + oldBase).distinct()) {
            val q = price(code, date) ?: continue
            record(Rate(code, newBase, q))
        }
    }
    // A different reporting base is a separate book. Never publish a half-repriced ledger
    // to the source's data source while a second device is still using the old prices.
    record(settings.copy(base = newBase, bookId = newId()))
    val result = Book(updated.mapValues { Document(it.value.current) }).validated()
    return Repricing(totals(entries), result.totals(result.entries), result)
}
