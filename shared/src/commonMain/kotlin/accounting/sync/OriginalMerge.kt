package accounting.sync

import accounting.model.*
import kotlinx.serialization.Serializable

/** The credential is always read from the existing "legacy" OS slot. */
@Serializable
data class OriginalOptions(
    val account: String,
    val summaries: Map<String, String> = emptyMap(),
    val watermarks: Map<String, Long> = emptyMap(),
    val lastFull: Long = 0,
    val lastSync: Long = 0,
    val otherSources: List<LegacySource> = emptyList(),
    val unreadable: Set<String> = emptySet(),
    val checkedIncomeSigns: Boolean = false,
)

internal data class OriginalRemote(
    val raw: Legacy,
    val sourceDirection: Direction,
    val key: String = "",
    val removed: Boolean = false,
) {
    val value = raw.originalValue(sourceDirection, removed)
}

internal fun Entry.originalKey() = "na:$id"

internal fun LegacyLink.routes(): Map<Direction, LegacySource> {
    val routes = sources.associateBy {
        require(it.suggested == Direction.EXPENSE || it.suggested == Direction.INCOME) {
            "请先为明细库选择收支方向"
        }
        requireNotNull(it.suggested)
    }
    require(
        routes.size == sources.size && sources.map { it.source }.distinct().size == sources.size
    ) {
        "请为收入和支出各选一个不同的明细库"
    }
    return routes
}

data class OriginalQueue(
    val create: List<Document>,
    val revise: List<Document>,
    val trash: List<Document>,
    val conflicts: List<Document>,
    val uncertain: List<Document>,
    val relations: List<Document>,
    val localOnly: Int,
    val unreadable: Int,
    val corrections: Int,
) {
    val pending
        get() = create.size + revise.size + trash.size

    internal val syncIssues
        get() = conflicts.size + uncertain.size + relations.size + unreadable

    val attention
        get() = syncIssues + corrections
}

fun Book.originalQueue(link: LegacyLink): OriginalQueue {
    val routes = link.routes()
    val unreadable = link.original?.unreadable.orEmpty()
    val create = mutableListOf<Document>()
    val revise = mutableListOf<Document>()
    val trash = mutableListOf<Document>()
    val conflicts = mutableListOf<Document>()
    val uncertain = mutableListOf<Document>()
    val relations = mutableListOf<Document>()
    var localOnly = 0
    var corrections = 0
    val contested = receiptConflicts.values.flatten().mapTo(mutableSetOf()) { it.id }
    for (doc in documents.values) {
        val entry = doc.current.item as? Entry ?: continue
        val state = doc.original
        // Once an expense has been matched to a negative income page, keep its
        // parent for edits, trash, restore and relations. New entries use their own route.
        val route = state?.sourceDirection ?: entry.direction
        val target = routes[route]?.source
        val matchedDebit =
            route == Direction.INCOME && entry.direction == Direction.EXPENSE && state?.page != null
        when {
            (state?.page ?: entry.legacyPage) in unreadable -> continue
            target == null ||
                (route != entry.direction && !matchedDebit) ||
                doc.remote != null ||
                doc.id in contested ||
                !entry.isPostedCny(this) ||
                (state != null && state.source != target) ||
                (state == null && entry.legacyPage != null) -> if (!doc.current.removed) localOnly++
            doc.isIncomeCorrection() -> corrections++
            state?.conflict != null -> conflicts.add(doc)
            state?.uncertain == true -> uncertain.add(doc)
            state?.page == null -> if (!doc.current.removed) create.add(doc)
            state.base != doc.originalValue() || state.sent != null ->
                if (doc.current.removed) trash.add(doc) else revise.add(doc)
            state.linksDue && !doc.current.removed -> relations.add(doc)
        }
    }
    return OriginalQueue(
        create,
        revise,
        trash,
        conflicts,
        uncertain,
        relations,
        localOnly,
        unreadable.size,
        corrections,
    )
}

data class OriginalMerge(
    val book: Book,
    val matched: Int,
    val newEntries: Int,
    val changed: Int,
    val deleted: Int,
)

private fun Book.canAccept(doc: Document, value: OriginalValue, refunded: Long): Boolean {
    val old = doc.current.item as Entry
    if (value.removed) return refunded == 0L
    if (!value.valid || requireNotNull(value.minor) < refunded) return false
    val next = old.withOriginal(value, doc.original?.sourceDirection)
    if (refunded > 0 && next.direction != Direction.EXPENSE) return false
    return runCatching { validateEntry(next) }.isSuccess
}

private fun Entry.withOriginal(value: OriginalValue, sourceDirection: Direction?): Entry =
    if (value.removed) this
    else
        copy(
            direction = if (value.negative) Direction.EXPENSE else sourceDirection ?: direction,
            date = requireNotNull(value.date),
            minor = requireNotNull(value.minor),
            note = value.note,
            category = value.category,
            appliedMinor = if (occurrence == null) appliedMinor else requireNotNull(value.minor),
        )

private fun Document.accept(value: OriginalValue, state: OriginalState): Document {
    val row = (current.item as Entry).withOriginal(value, state.sourceDirection)
    return copy(
        current = Version(row, removed = value.removed, superseded = current.superseded),
        original =
            state.copy(
                base =
                    if (value.removed) originalValue(state.sourceDirection).copy(removed = true)
                    else value,
                conflict = null,
                sent = null,
                linksDue = !value.removed && (state.linksDue || state.base?.date != value.date),
                summaryPending =
                    state.summaryPending.takeIf {
                        !value.removed && state.base?.date == value.date
                    },
            ),
    )
}

/** Index both the page ID from the first import and the pre-POST ID from a device. */
internal class OriginalIndex(book: Book) {
    val pages = mutableMapOf<String, Document>()
    val keys = mutableMapOf<String, Document>()

    init {
        for (doc in book.documents.values) {
            val row = doc.current.item as? Entry ?: continue
            val state = doc.original
            (state?.page ?: row.legacyPage)?.let {
                require(pages.put(it, doc) == null) { "本机有多笔流水指向同一原页，已暂停同步" }
            }
            val key = state?.key ?: if (row.legacyPage == null) row.originalKey() else ""
            if (key.isNotEmpty()) require(keys.put(key, doc) == null) { "本机有重复原库流水标识" }
        }
    }
}

/**
 * Three-way merge only the v1 projection. No account, FX, plan or template state crosses the wire.
 */
internal fun Book.mergeOriginal(
    link: LegacyLink,
    rows: List<OriginalRemote>,
    initial: Boolean = false,
): OriginalMerge {
    val options = requireNotNull(link.original)
    val bySource = link.routes().values.associateBy { it.source }
    val next = documents.toMutableMap()
    val index = OriginalIndex(this)
    val seen = mutableSetOf<String>()
    val seenKeys = mutableSetOf<String>()
    val refunded =
        entries
            .filter { it.refundOf != null }
            .groupBy { it.refundOf!! }
            .mapValues { (_, refunds) -> refunds.sumOf { it.minor } }
    val contested = receiptConflicts.values.flatten().mapTo(mutableSetOf()) { it.id }
    var matches = 0
    var added = 0
    var changed = 0
    var deleted = 0
    for (incoming in rows) {
        val raw = incoming.raw
        val value = incoming.value
        val sourceDirection = requireNotNull(bySource[raw.source]?.suggested) { "返回的页面不属于所选原库" }
        require(incoming.sourceDirection == sourceDirection) { "明细库方向已变更，请重新检查" }
        val direction = raw.postingDirection(sourceDirection)
        require(seen.add(raw.page) && (incoming.key.isEmpty() || seenKeys.add(incoming.key))) {
            "原库中存在重复页面或流水标识，请先在 Notion 核对"
        }
        val keyed = index.keys[incoming.key]
        val doc = index.pages[raw.page] ?: keyed
        if (doc == null) {
            if (incoming.removed) {
                val old = next[raw.id]
                if (old?.effective is Legacy && (old.current.item as Legacy).source == raw.source)
                    next[raw.id] = old.copy(current = Version(old.current.item, removed = true))
                continue
            }
            if (!value.valid) {
                val prior = next[raw.id]
                require(prior == null || prior.current.item is Legacy) { "原始记录标识冲突" }
                if (prior?.effective != raw) next[raw.id] = Document(Version(raw))
                continue
            }
            val account = activeAccounts.find { it.id == options.account && it.currency == "CNY" }
            requireNotNull(account) { "接收账户已停用，请重新选择人民币账户" }
            val date = requireNotNull(value.date)
            val entry =
                Entry(
                    "import:${raw.page}",
                    direction,
                    date,
                    account.id,
                    requireNotNull(value.minor),
                    value.category,
                    value.note,
                    quote = quote("CNY", date)?.takeIf { it.date == date },
                    legacyPage = raw.page,
                    legacyRevision = raw.edited,
                )
            require(entry.id !in next) { "原库导入标识已占用，请核对本机记录" }
            next[entry.id] =
                Document(
                    Version(entry),
                    original =
                        OriginalState(
                            raw.source,
                            raw.page,
                            incoming.key,
                            value,
                            linksDue = !initial && bySource.getValue(raw.source).hasSummaries(),
                            sourceDirection = sourceDirection,
                        ),
                )
            added++
            continue
        }
        val row = doc.current.item as Entry
        val old = doc.original
        val knownPage = old?.page ?: row.legacyPage
        require(
            (keyed == null || keyed == doc) &&
                (knownPage == null || knownPage == raw.page) &&
                (old == null || old.source == raw.source) &&
                (old?.sourceDirection == null || old.sourceDirection == sourceDirection) &&
                (old?.key.isNullOrBlank() || old.key == incoming.key)
        ) {
            "原库页面或流水标识发生变化，已停止写入，请核对重复页和移动的页面"
        }
        val imported =
            (documents[raw.id]?.effective as? Legacy)?.takeIf {
                row.legacyPage == raw.page &&
                    it.edited == row.legacyRevision &&
                    (it.source.isBlank() || it.source == raw.source)
            }
        // An original debit may be in the income database. Never link a
        // misrouted expense solely because the local amount happens to match.
        val incomeDebit =
            sourceDirection == Direction.INCOME &&
                row.direction == Direction.EXPENSE &&
                (old?.sourceDirection == Direction.INCOME ||
                    imported?.negative == true ||
                    (imported == null && knownPage == raw.page && value.negative))
        if (
            (row.direction != sourceDirection && !incomeDebit) ||
                !row.isPostedCny(this) ||
                doc.remote != null ||
                row.id in contested
        ) {
            require(knownPage != null) { "原库标识与本机流水不匹配，请核对方向和币种" }
            continue
        }
        matches++
        val local = doc.originalValue(sourceDirection)
        // Earlier imports kept the raw row but posted its absolute value as income.
        // Compare against that old projection so a sign-only change requires approval.
        val base =
            old?.base
                ?: imported?.originalValue(sourceDirection)?.let {
                    if (row.direction == Direction.INCOME) it.unsigned() else it
                }
        val state =
            (old ?: OriginalState(raw.source, base = base)).copy(
                page = raw.page,
                key = incoming.key,
                sourceDirection = sourceDirection,
            )
        val canLink = bySource.getValue(raw.source).hasSummaries()
        val ack = value == state.sent
        val updated =
            when {
                value == local || ack || value.removed && local.removed -> {
                    val linkDate =
                        canLink &&
                            !value.removed &&
                            (state.linksDue || ack && base?.date != value.date)
                    doc.copy(
                        original =
                            state.copy(
                                base = if (value.removed) local.copy(removed = true) else value,
                                sent = null,
                                conflict = null,
                                linksDue = linkDate,
                                summaryPending = state.summaryPending.takeIf { linkDate },
                            )
                    )
                }
                doc.isIncomeCorrection() && value == base ->
                    doc.copy(original = state.copy(conflict = null, sent = null))
                state.conflict != null ->
                    doc.copy(original = state.copy(conflict = value, sent = null))
                value == base -> doc.copy(original = state.copy(sent = null))
                !value.removed && direction != row.direction ->
                    doc.copy(original = state.copy(conflict = value, sent = null))
                local == base && canAccept(doc, value, refunded[doc.id] ?: 0L) -> {
                    if (value.removed) deleted++ else changed++
                    val accepted = doc.accept(value, state)
                    if (canLink) accepted
                    else accepted.copy(original = accepted.original?.copy(linksDue = false))
                }
                else -> doc.copy(original = state.copy(conflict = value, sent = null))
            }
        next[doc.id] = updated
    }
    val result = if (next == documents) this else Book(next).validated()
    return OriginalMerge(result, matches, added, changed, deleted)
}

fun Book.chooseOriginal(expected: Document, keepLocal: Boolean): Book {
    require(documents[expected.id] == expected) { "记录已变更，请重新核对" }
    require(expected.remote == null) { "请先核对新版模板的冲突" }
    require(!expected.isIncomeCorrection()) { "请在 Notion 同步中确认负数收入的支出方向" }
    val state = requireNotNull(expected.original)
    val other = requireNotNull(state.conflict)
    if (keepLocal && expected.hasImportedDebit()) return replace(expected.asExpense())
    if (keepLocal)
        return replace(
            expected.copy(original = state.copy(base = other, conflict = null, sent = null))
        )
    require(
        canAccept(expected, other, entries.filter { it.refundOf == expected.id }.sumOf { it.minor })
    ) {
        "原库内容无效，或与本机退款冲突，请先在原库更正或处理关联退款"
    }
    return replace(expected.accept(other, state))
}

fun Book.retryOriginal(expected: Document): Book {
    require(documents[expected.id] == expected) { "记录已变更，请重新核对" }
    val state = requireNotNull(expected.original)
    require(state.uncertain || state.summaryPending != null)
    return replace(expected.copy(original = state.copy(sent = null, summaryPending = null)))
}
