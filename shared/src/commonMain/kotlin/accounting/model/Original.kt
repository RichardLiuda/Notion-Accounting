package accounting.model

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

/** The four editable fields in a v1 detail page. Keep invalid wire amounts for review. */
@Serializable
data class OriginalValue(
    val date: LocalDate?,
    val amount: String,
    val category: String,
    val note: String,
    val removed: Boolean = false,
) {
    val minor
        get() = Money.parse(amount, "CNY")?.takeIf { it > 0 }

    val valid
        get() =
            date != null &&
                date.year in 1900..2200 &&
                minor != null &&
                category.isNotBlank() &&
                category.length <= 80 &&
                note.length <= 800
}

/**
 * Device-side transport state, separate from the template's Version and page. "sent" is committed
 * before the request. A lost create response never arms a second POST.
 */
@Serializable
data class OriginalState(
    val source: String,
    val page: String? = null,
    val key: String = "",
    val base: OriginalValue? = null,
    val conflict: OriginalValue? = null,
    val sent: OriginalValue? = null,
    val linksDue: Boolean = false,
    val summaryPending: String? = null,
) {
    val uncertain
        get() = page == null && sent != null
}

fun Document.originalValue(): OriginalValue {
    val row = current.item as Entry
    return OriginalValue(
        row.date,
        Money.text(row.minor, "CNY", false),
        row.category,
        row.note,
        current.removed,
    )
}

internal fun Legacy.originalValue(removed: Boolean = false): OriginalValue {
    val unsigned = amount.removePrefix("-")
    return OriginalValue(
        day,
        Money.parse(unsigned, "CNY")?.let { Money.text(it, "CNY", false) } ?: unsigned,
        tag.ifBlank { "其他" },
        description.ifBlank { title },
        removed,
    )
}

internal fun Entry.isPostedCny(book: Book): Boolean =
    (direction == Direction.INCOME || direction == Direction.EXPENSE) &&
        !pending &&
        (originalCurrency == null || originalCurrency == "CNY") &&
        book.account(account).currency == "CNY"
