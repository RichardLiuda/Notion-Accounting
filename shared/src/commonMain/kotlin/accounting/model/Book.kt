package accounting.model

import kotlinx.datetime.*
import kotlinx.serialization.Serializable

@Serializable data class Archive(val version: Int = 2, val documents: List<Document>)

data class Totals(
    val income: Long = 0,
    val expense: Long = 0,
    val missing: Int = 0,
    val pending: Int = 0,
    val posted: Int = 0,
) {
    val net
        get() = income - expense
}

data class Occurrence(
    val plan: Plan,
    val expected: LocalDate,
    val payments: List<Entry>,
    val decision: Decision?,
) {
    val key
        get() = key(plan, expected)

    val due
        get() = decision?.until ?: expected

    val paid = payments.sumOf { it.appliedMinor }
    val remaining = (plan.minor - paid).coerceAtLeast(0)
    val completed
        get() = remaining == 0L || decision?.action in listOf(Resolution.SKIP, Resolution.SETTLE)

    companion object {
        fun key(plan: Plan, date: LocalDate) = "${plan.id}@$date"
    }
}

/** Each date is derived from the anchor, never from a truncated February date. */
fun Plan.dateAt(index: Int): LocalDate =
    when (frequency) {
        Frequency.WEEKLY -> start.shift(index * 7)
        Frequency.FORTNIGHT -> start.shift(index * 14)
        Frequency.MONTHLY -> start.monthShift(index)
        Frequency.LAST_DAY -> start.monthShift(index).monthEnd()
        Frequency.YEARLY -> start.monthShift(index * 12)
    }

fun Plan.dates(through: LocalDate): Sequence<LocalDate> =
    generateSequence(0) { it + 1 }
        .map { dateAt(it) }
        .takeWhile { it <= through && (end == null || it <= end) }

fun LocalDate.weekStart(monday: Boolean): LocalDate =
    shift(-((dayOfWeek.ordinal + if (monday) 0 else 1) % 7))

/** Immutable, validated accounting projection shared by both clients. */
class Book(val documents: Map<String, Document>) {
    val items = documents.values.mapNotNull { it.effective }
    val settings = requireNotNull(items.filterIsInstance<Settings>().singleOrNull()) { "账本设置缺失或重复" }
    val accounts =
        items
            .filterIsInstance<Account>()
            .sortedWith(compareBy({ it.hidden }, { it.name }, { it.currency }))
    val activeAccounts
        get() = accounts.filterNot { it.hidden }

    private val pockets = accounts.associateBy { it.id }
    private val allEntries = items.filterIsInstance<Entry>()
    // A hand-linked payment and an automatically created one may have different ids
    // but claim the same installment. Quarantine both until explicitly resolved.
    val receiptConflicts =
        allEntries
            .filter { it.occurrence != null && it.installment != null }
            .groupBy { "${it.occurrence}/${it.installment}" }
            .filterValues { it.size > 1 }
    private val contested = receiptConflicts.values.flatten().mapTo(mutableSetOf()) { it.id }
    val entries =
        allEntries
            .filterNot { it.id in contested }
            .sortedWith(
                compareByDescending<Entry> { it.date }
                    .thenByDescending { documents[it.id]?.current?.changed }
                    .thenBy { it.id }
            )
    // Trashed transactions can still be restored. Their amounts and quotes must keep
    // the same meaning while they're in the trash or awaiting conflict resolution.
    val hasEntryHistory = documents.values.any { it.current.item is Entry }
    val plans = items.filterIsInstance<Plan>().sortedBy { it.start }
    val quotes =
        items
            .filterIsInstance<Rate>()
            .filter { it.base == settings.base }
            .sortedByDescending { it.quote.date }
    val decisions = items.filterIsInstance<Decision>().associateBy { it.occurrence }
    val conflicts = documents.values.filter { it.remote != null }
    val conflictCount
        get() = conflicts.size + receiptConflicts.size

    val unsent
        get() =
            documents.values.count { it.dirty && it.remote == null && it.current.item !is Legacy }

    private val originalPages = documents.values.mapNotNullTo(mutableSetOf()) { it.original?.page }
    val legacy =
        items
            .filterIsInstance<Legacy>()
            .filterNot { raw ->
                raw.page in originalPages ||
                    documents["import:${raw.page}"]?.let {
                        it.current.removed ||
                            (it.current.item as? Entry)?.legacyRevision == raw.edited
                    } == true
            }
            .sortedByDescending { it.day }
    val deleted =
        documents.values
            .filter { it.current.removed && it.current.item is Entry && it.remote == null }
            .sortedByDescending { it.current.changed }

    fun currencyLocked(id: String) =
        documents.values.any { doc ->
            when (val item = doc.current.item) {
                is Entry -> item.involves(id)
                is Plan -> item.account == id
                else -> false
            }
        }

    fun account(id: String) = requireNotNull(pockets[id]) { "找不到关联账户，请检查同步状态" }

    fun quote(currency: String, date: LocalDate) =
        if (currency == settings.base) Quote(Money.ONE, date, "本位币")
        else quotes.firstOrNull { it.currency == currency && it.quote.date <= date }?.quote

    fun balance(id: String, through: LocalDate? = null): Long {
        val pocket = account(id)
        if (through != null && pocket.since != null && pocket.since > through) return 0L
        return pocket.opening +
            entries.sumOf { e ->
                if (
                    e.pending ||
                        through != null && e.date > through ||
                        (pocket.since != null && e.date < pocket.since)
                )
                    0L
                else
                    (if (e.account == id) e.signed else 0L) +
                        (if (e.destination == id) e.received else 0L) -
                        (if (e.feeAccount == id) e.fee else 0L)
            }
    }

    /** Only a transfer's explicit fee is an expense. A refund offsets its spending category. */
    fun reported(e: Entry): Long? {
        if (e.transfer) {
            if (e.fee == 0L) return 0L
            return Money.convert(
                e.fee,
                account(e.feeAccount!!).currency,
                settings.base,
                e.feeQuote?.rate,
            )
        }
        val sign = if (e.direction == Direction.REFUND) -1 else 1
        return Money.convert(
            e.minor * sign,
            account(e.account).currency,
            settings.base,
            e.quote?.rate,
        )
    }

    fun totals(input: List<Entry>): Totals {
        var income = 0L
        var expense = 0L
        var missing = 0
        var pending = 0
        input.forEach { e ->
            if (e.pending) pending++
            else {
                val reported = reported(e)
                if (reported == null) missing++
                else if (e.direction == Direction.INCOME) income += reported
                else expense += reported
            }
        }
        return Totals(income, expense, missing, pending, input.size - pending)
    }

    fun occurrences(through: LocalDate, includePaused: Boolean = false): List<Occurrence> {
        val payments =
            entries.filter { !it.pending && it.occurrence != null }.groupBy { it.occurrence }
        return plans
            .asSequence()
            .filter { includePaused || !it.paused }
            .flatMap { plan ->
                plan.dates(through).map { day ->
                    val key = Occurrence.key(plan, day)
                    Occurrence(plan, day, payments[key].orEmpty(), decisions[key])
                }
            }
            .sortedBy { it.due }
            .toList()
    }

    fun isBlank() =
        !hasEntryHistory && plans.isEmpty() && legacy.isEmpty() && accounts.all { it.opening == 0L }

    fun archive() = Archive(documents = documents.values.toList())

    fun edit(vararg changed: Item, remove: Set<String> = emptySet()): Book {
        if (changed.isEmpty() && remove.isEmpty()) return this
        val next = documents.toMutableMap()
        for (item in changed) {
            val old = next[item.id]
            require(old?.remote == null) { "这条记录有同步冲突，请先核对" }
            if (item is Entry && old?.original != null) {
                require(old.original.conflict == null) { "请先在 Notion 同步中处理这笔冲突" }
                require(
                    item.isPostedCny(this) &&
                        item.direction == (old.current.item as Entry).direction
                ) {
                    "已匹配原库的流水需保留收支方向和人民币已入账状态"
                }
            }
            require(old == null || old.current.item::class == item::class) { "记录标识重复" }
            if (old?.effective == item) continue
            // Linking an old summary can update last_edited_time without changing a single
            // accounting field. Keep the reviewed revision and any local corrections intact.
            if (item is Legacy) {
                val prior = old?.effective as? Legacy
                if (
                    prior != null &&
                        prior.copy(edited = item.edited) == item &&
                        (next["import:${item.page}"]?.effective as? Entry)?.legacyRevision ==
                            prior.edited
                )
                    continue
            }
            if (
                item is Account &&
                    old?.effective is Account &&
                    (old.effective as Account).currency != item.currency
            ) {
                require(!currencyLocked(item.id)) { "含历史流水或计划的账户不能更改币种" }
            }
            if (item is Settings && item.base != settings.base) {
                require(!hasEntryHistory) { "已有交易，请保留原本位币以保护历史汇率" }
            }
            val version = Version(item, superseded = old?.current?.superseded.orEmpty())
            next[item.id] = old?.copy(current = version) ?: Document(version)
        }
        for (id in remove) {
            val d = next[id] ?: continue
            require(d.remote == null) { "请先处理同步冲突" }
            require(d.original?.conflict == null) { "请先在 Notion 同步中处理这笔冲突" }
            if (!d.current.removed)
                next[id] =
                    d.copy(
                        current =
                            Version(
                                d.current.item,
                                removed = true,
                                superseded = d.current.superseded,
                            )
                    )
        }
        return Book(next).validated()
    }

    fun restore(id: String): Book {
        val doc = requireNotNull(documents[id])
        require(doc.current.removed)
        return edit(doc.current.item)
    }

    fun validateEntry(entry: Entry) =
        with(entry) {
            val src = account(account)
            require(date.year in 1900..2200) { "请使用 1900 至 2200 年的日期" }
            require(minor in 1..Money.MAX) { "金额必须大于零且在支持范围内" }
            require(category.isNotBlank() && category.length <= 80 && note.length <= 800) {
                "请检查分类或备注长度"
            }
            require(!pending || direction == Direction.INCOME) { "仅收入可以待到账" }
            if (transfer) {
                val target = account(requireNotNull(destination) { "请选择转入账户" })
                require(src.id != target.id) { "转出和转入账户不能相同" }
                require(received in 1..Money.MAX && fee in 0..Money.MAX) { "请填写实际到账金额与手续费" }
                require(src.currency != target.currency || minor == received) {
                    "同币种转账本金必须一致，请将手续费单列"
                }
                require(
                    if (fee > 0) feeAccount != null && feeAccount in pockets else feeAccount == null
                ) {
                    "请检查手续费账户"
                }
            } else {
                require(destination == null && received == 0L && fee == 0L && feeAccount == null) {
                    "收支记录不能有转入账户或转账费用"
                }
            }
            if (originalCurrency != null)
                require(originalCurrency in Money.currencies && originalMinor in 1..Money.MAX) {
                    "原币金额无效"
                }
            if (refundOf != null) {
                val original = documents[refundOf]?.effective as? Entry
                require(
                    direction == Direction.REFUND &&
                        original?.direction == Direction.EXPENSE &&
                        account == original.account
                ) {
                    "关联退款必须退回原支出账户，请检查原交易"
                }
            }
            require(listOfNotNull(sentQuote, receivedQuote).all { it.rate in 1..Money.MAX }) {
                "估值报价超出支持范围"
            }
            if (quote != null || feeQuote != null) {
                require(
                    listOfNotNull(quote, feeQuote).all { it.rate in 1..Money.MAX } &&
                        reported(this) != null
                ) {
                    "汇率或折算金额超出范围"
                }
            }
            require(installment == null || occurrence != null && installment >= 0) { "收入分笔编号无效" }
            if (occurrence != null) {
                require(direction == Direction.INCOME && !pending && appliedMinor in 1..Money.MAX) {
                    "只有实收收入能关联计划"
                }
                val plan = documents[occurrence.substringBeforeLast('@')]?.effective as? Plan
                requireNotNull(plan) { "找不到对应的周期计划" }
                val due = LocalDate.parse(occurrence.substringAfterLast('@'))
                require(due.year in 1900..2200 && due in plan.dates(due)) { "计划日期与实收流水不符" }
                require(plan.currency != src.currency || appliedMinor == minor) { "实收与抵扣金额不符" }
            }
        }

    fun validated(): Book {
        require(
            settings.base in Money.currencies &&
                settings.id == "settings" &&
                settings.bookId.isNotBlank()
        ) {
            "账本配置无效"
        }
        TimeZone.of(settings.zone)
        require(settings.expenseTags.isNotEmpty() && settings.incomeTags.isNotEmpty()) {
            "每种类型至少保留一个分类"
        }
        require(activeAccounts.isNotEmpty()) { "至少保留一个可用账户" }
        require(documents.size <= 80_000) { "账本已超出本机支持的记录数" }
        require(originalPages.size == documents.values.count { it.original?.page != null }) {
            "多笔流水指向同一原库页面，请核对备份"
        }
        documents.forEach { (id, doc) ->
            doc.original?.let { state ->
                require(
                    doc.current.item is Entry &&
                        state.source.isNotBlank() &&
                        (state.page != null || state.key.isNotBlank())
                ) {
                    "原库页面关联无效"
                }
            }
            require(
                id.isNotBlank() &&
                    id == doc.id &&
                    (doc.synced?.item?.id ?: id) == id &&
                    (doc.remote?.item?.id ?: id) == id
            ) {
                "记录标识不匹配"
            }
        }
        for (a in accounts) {
            require(a.name.isNotBlank() && a.name.length <= 64 && a.currency in Money.currencies) {
                "账户名称或币种无效"
            }
            require(a.opening in -Money.MAX..Money.MAX) { "期初余额超出范围" }
        }
        plans.forEach { p ->
            require(
                p.title.isNotBlank() &&
                    p.minor in 1..Money.MAX &&
                    p.currency in Money.currencies &&
                    p.reminderHour in 0..23
            ) {
                "计划信息无效"
            }
            require(p.start.year in 1900..2200 && (p.end == null || p.end >= p.start)) {
                "结束日不能早于开始日"
            }
            account(p.account)
        }
        items.filterIsInstance<Rate>().forEach {
            require(
                it.currency in Money.currencies &&
                    it.base in Money.currencies &&
                    it.quote.rate in 1..Money.MAX
            ) {
                "报价无效"
            }
        }
        allEntries.forEach { validateEntry(it) }
        val byId = entries.associateBy { it.id }
        entries
            .filter { it.refundOf != null }
            .groupBy { it.refundOf!! }
            .forEach { (id, refunds) ->
                require(refunds.sumOf { it.minor } <= byId.getValue(id).minor) { "累计退款不能超过原支出" }
            }
        decisions.values.forEach { if (it.action == Resolution.DEFER) requireNotNull(it.until) }
        return this
    }

    companion object {
        fun from(archive: Archive): Book {
            require(archive.version == 2) { "不支持的备份版本" }
            val map = archive.documents.associateBy { it.id }
            require(map.size == archive.documents.size) { "备份包含重复记录" }
            return Book(map).validated()
        }

        fun new(
            settings: Settings = Settings(),
            initial: Account = Account(name = "现金", currency = settings.base),
        ) =
            Book(listOf<Item>(settings, initial).associate { it.id to Document(Version(it)) })
                .validated()
    }
}

fun Entry.involves(id: String) = account == id || destination == id || feeAccount == id
