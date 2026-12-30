package accounting.sync

import accounting.model.*

/** A negative page previously posted as income, including rows with other conflicting edits. */
fun Document.hasImportedDebit(): Boolean {
    val state = original ?: return false
    val other = state.conflict ?: return false
    val row = effective as? Entry ?: return false
    return remote == null &&
        state.sent == null &&
        state.sourceDirection == Direction.INCOME &&
        state.page != null &&
        row.legacyPage == state.page &&
        row.direction == Direction.INCOME &&
        !row.pending &&
        row.occurrence == null &&
        other.negative &&
        !other.removed
}

/** Only a sign change can be confirmed in bulk. Other fields require an individual choice. */
fun Document.isIncomeCorrection(): Boolean {
    val other = original?.conflict ?: return false
    return hasImportedDebit() && other.valid && other.unsigned() == original.base
}

internal fun Document.asExpense(): Document {
    val row = current.item as Entry
    require(row.direction == Direction.INCOME && !row.pending && row.occurrence == null)
    // A matching signed base makes the direction-only repair a no-op on the next full sync.
    return copy(
        current = Version(row.copy(direction = Direction.EXPENSE), superseded = current.superseded),
        original =
            original?.let { state ->
                require(hasImportedDebit())
                state.copy(base = state.conflict, conflict = null)
            },
    )
}

/** One preview per currency. The amount shown is exactly what will change sides locally. */
class IncomeCorrection
internal constructor(
    private val bookId: String,
    val currency: String,
    private val entries: List<Document>,
    private val evidence: Map<String, Document>,
) {
    val count = entries.size
    val total = entries.sumOf { (it.current.item as Entry).minor }

    fun apply(current: Book): Book {
        require(
            current.settings.bookId == bookId &&
                entries.isNotEmpty() &&
                evidence.all { (id, snapshot) -> current.documents[id] == snapshot } &&
                entries.all {
                    current.documents[it.id] == it &&
                        current.account((it.current.item as Entry).account).currency == currency
                }
        ) {
            "账目已变化，请重新核对负数收入"
        }
        val next = current.documents.toMutableMap()
        for (doc in entries) next[doc.id] = doc.asExpense()
        return Book(next).validated()
    }
}

/** Never infer a minus sign from a title, tag, or the unsigned magnitude in an old backup. */
fun Book.incomeCorrections(link: LegacyLink? = null): List<IncomeCorrection> {
    val sources =
        (link?.sources.orEmpty() + link?.original?.otherSources.orEmpty()).associateBy { it.source }
    val unreadable = link?.original?.unreadable.orEmpty()
    val candidates = mutableMapOf<String, MutableList<Document>>()
    val evidence = mutableMapOf<String, MutableMap<String, Document>>()
    for (doc in documents.values) {
        val row = doc.effective as? Entry ?: continue
        val page = row.legacyPage ?: continue
        if (
            row.direction != Direction.INCOME ||
                row.pending ||
                row.occurrence != null ||
                doc.remote != null ||
                page in unreadable
        )
            continue
        val currency = account(row.account).currency
        if (doc.original != null) {
            if (!doc.isIncomeCorrection()) continue
        } else {
            val proof = documents["legacy:$page"] ?: continue
            val raw = proof.effective as? Legacy ?: continue
            if (
                proof.remote != null ||
                    raw.page != page ||
                    row.id != "import:$page" ||
                    raw.edited != row.legacyRevision ||
                    !raw.negative ||
                    sources[raw.source]?.suggested == Direction.EXPENSE
            )
                continue
            evidence.getOrPut(currency) { mutableMapOf() }[proof.id] = proof
        }
        candidates.getOrPut(currency) { mutableListOf() }.add(doc)
    }
    return candidates.map { (currency, rows) ->
        IncomeCorrection(settings.bookId, currency, rows, evidence[currency].orEmpty())
    }
}
