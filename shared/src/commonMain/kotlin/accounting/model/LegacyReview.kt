package accounting.model

import kotlinx.datetime.LocalDate

/** Always inspect the unmodified Notion row. A correction belongs only to the resulting entry. */
val Legacy.caption: String
    get() = description.ifBlank { title }.ifBlank { tag }.ifBlank { "其他" }

// The database determines the default direction, but some income pages are debits.
// Keep the original sign even when the user supplies a corrected magnitude or date.
internal val Legacy.negative: Boolean
    get() = amount.startsWith('-') && amount.any { it in '1'..'9' }

internal fun Legacy.postingDirection(source: Direction): Direction =
    if (source == Direction.INCOME && negative) Direction.EXPENSE else source

internal fun Direction.importLabel(count: Int, negatives: Int): String =
    when {
        this != Direction.INCOME || negatives == 0 -> label
        negatives == count -> Direction.EXPENSE.label
        else -> "收支"
    }

fun Legacy.amountProblem(currency: String): String? {
    val raw = amount.removePrefix("-")
    val value = Money.parse(raw, currency)
    val digits = Money.digits(currency)
    return when {
        raw.isBlank() -> "缺少金额"
        value == 0L -> "金额为零"
        value != null -> null
        raw.substringAfter('.', "").length > digits && raw.all { it in '0'..'9' || it == '.' } ->
            "金额超过 $digits 位小数"
        else -> "金额无效或超出范围"
    }
}

fun Legacy.problems(currency: String): String =
    listOfNotNull(
            amountProblem(currency),
            when {
                day == null -> "缺少日期"
                day.year !in 1900..2200 -> "日期超出范围"
                else -> null
            },
            if (tag.length > 80) "分类过长" else null,
            if (description.ifBlank { title }.length > 800) "备注过长" else null,
        )
        .joinToString(" · ")

/** Partition once per selection. Only the eligible subset is included in the displayed total. */
class LegacyReviewBatch(rows: List<Legacy>, val currency: String) {
    val ready: List<Legacy>
    val issues: List<Legacy>
    val total: Long?
    val negativeCount: Int
    val negativeTotal: Long?

    init {
        val (valid, invalid) = rows.partition { it.problems(currency).isEmpty() }
        ready = valid
        issues = invalid
        negativeCount = valid.count { it.negative }
        var sum = 0L
        var debits = 0L
        var overflow = false
        for (row in valid) {
            val minor = requireNotNull(Money.parse(row.amount.removePrefix("-"), currency))
            if (Long.MAX_VALUE - sum < minor) {
                overflow = true
                break
            }
            sum += minor
            if (row.negative) debits += minor
        }
        total = if (overflow) null else sum
        negativeTotal = if (overflow) null else debits
    }
}

/** A fixed snapshot for both one-tap imports and explicit replacement confirmations. */
class LegacyImport(
    book: Book,
    val rows: List<Legacy>,
    val account: Account,
    val direction: Direction,
    private val day: LocalDate? = null,
    private val corrected: Long? = null,
) {
    private val bookId = book.settings.bookId
    private val previous = rows.associate { row ->
        val id = "import:${row.page}"
        id to book.documents[id]?.current
    }
    val replacements = previous.values.count { it != null }
    val label = direction.importLabel(rows.size, rows.count { it.negative })

    fun apply(current: Book): Book {
        require(
            current.settings.bookId == bookId &&
                previous.all { (id, version) -> current.documents[id]?.current == version }
        ) {
            "本机流水已更新，请重新核对"
        }
        return current.importLegacy(rows, account, direction, day, corrected)
    }
}
