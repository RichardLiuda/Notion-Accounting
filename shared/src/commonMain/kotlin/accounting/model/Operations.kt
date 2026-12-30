package accounting.model

import kotlinx.datetime.*

/**
 * A full payment uses an id stable across offline devices. An additional installment gets its own
 * id.
 */
fun Book.receive(
    target: Occurrence,
    amount: Long,
    applied: Long,
    destination: String,
    date: LocalDate,
    quote: Quote?,
    closeRemainder: Boolean,
    link: Entry? = null,
): Book {
    require(
        receiptConflicts.values.none { it.first().occurrence == target.key } &&
            documents.values.none { (it.remote?.item as? Entry)?.occurrence == target.key }
    ) {
        "该期有待核对的收入"
    }
    val current = occurrences(target.expected).firstOrNull { it.key == target.key }
    require(current != null && !current.completed && current == target) { "该期状态已变化，请重新核对" }
    val plan = current.plan
    val currency = account(destination).currency
    val paidInPlanCurrency = if (currency == plan.currency) amount else applied
    require(paidInPlanCurrency > 0 && amount > 0) { "请填写有效的实收与抵扣金额" }
    val settled = paidInPlanCurrency >= current.remaining || closeRemainder
    val original = link?.let {
        require(
            it.direction == Direction.INCOME &&
                it.occurrence == null &&
                !it.pending &&
                it.account == destination &&
                it.minor == amount &&
                documents[it.id]?.effective == it
        ) {
            "该笔收入已被关联或有改动"
        }
        it
    }
    // Two offline devices confirming the same installment must compare their amounts.
    // Never reuse an id belonging to a previously unlinked, still posted income.
    val stem = "receipt:${target.key}"
    val installment =
        generateSequence(0) { it + 1 }
            .map { if (it == 0) stem else "$stem#$it" }
            .first {
                documents[it]?.let { doc -> doc.current.removed && doc.remote == null } != false
            }
    val taken = current.payments.mapNotNullTo(mutableSetOf()) { it.installment }
    val position = generateSequence(0) { it + 1 }.first { it !in taken }
    val payment =
        (original
                ?: Entry(
                    id = installment,
                    direction = Direction.INCOME,
                    date = date,
                    account = destination,
                    minor = amount,
                    category = plan.category,
                    note = plan.title,
                    quote = quote,
                    originalCurrency = plan.currency.takeIf { it != currency },
                    originalMinor = if (currency != plan.currency) paidInPlanCurrency else 0,
                ))
            .copy(
                occurrence = target.key,
                appliedMinor = paidInPlanCurrency,
                installment = position,
            )
    return if (settled && paidInPlanCurrency < current.remaining)
        edit(payment, Decision(target.key, Resolution.SETTLE))
    else edit(payment, remove = setOf("decision:${target.key}"))
}

fun Book.resolveInstallments(key: String, keep: String?): Book {
    val group = requireNotNull(receiptConflicts[key]) { "这组收入已处理，请刷新" }
    if (keep != null) {
        require(group.any { it.id == keep }) { "未找到选中的收入" }
        return edit(remove = group.filterNot { it.id == keep }.mapTo(mutableSetOf()) { it.id })
    }
    val high =
        items
            .filterIsInstance<Entry>()
            .filter { it.occurrence == group.first().occurrence }
            .maxOf { it.installment ?: 0 }
    val separate =
        group
            .sortedBy { it.id }
            .drop(1)
            .mapIndexed { index, e -> e.copy(installment = high + index + 1) }
    return edit(*separate.toTypedArray())
}

fun Book.unlink(payment: Entry): Book {
    require(payment.occurrence != null)
    return edit(
        payment.copy(occurrence = null, appliedMinor = 0, installment = null),
        remove = setOf("decision:${payment.occurrence}"),
    )
}

fun Book.delete(entry: Entry) =
    edit(remove = setOfNotNull(entry.id, entry.occurrence?.let { "decision:$it" }))

/** Trashed receipts still refer to the original dates and currency when restored. */
fun Book.lastProcessed(plan: Plan): LocalDate? {
    val slots =
        documents.values.mapNotNull { (it.current.item as? Entry)?.occurrence } + decisions.keys
    return slots
        .filter { it.substringBeforeLast('@') == plan.id }
        .mapNotNull { runCatching { LocalDate.parse(it.substringAfterLast('@')) }.getOrNull() }
        .maxOrNull()
}

/**
 * When historical installments exist, changing future terms creates a new schedule, preserving
 * previous dates.
 */
fun Book.revise(old: Plan, updated: Plan, from: LocalDate): Book {
    val last = lastProcessed(old) ?: return edit(updated)
    require(from > last && from > old.start) { "请从 $last 之后开始，保留已有到账或处理记录" }
    return edit(old.copy(end = from.shift(-1)), updated.copy(id = newId(), start = from))
}

fun Book.importLegacy(
    rows: List<Legacy>,
    pocket: Account,
    type: Direction,
    dateOverride: LocalDate? = null,
    amountOverride: Long? = null,
): Book {
    require(type == Direction.EXPENSE || type == Direction.INCOME)
    require(pocket in activeAccounts) { "账户已更新，请重新核对" }
    require(rows.isNotEmpty() && rows.all { it.source == rows.first().source }) { "请一次核对一个明细库" }
    require(rows.size == 1 || (dateOverride == null && amountOverride == null)) {
        "请逐条补充金额或日期"
    }
    val pending = legacy.associateBy { it.page }
    require(rows.distinctBy { it.page }.size == rows.size) { "选中的旧账中有重复页面" }
    val changes = rows.map { raw ->
        require(pending[raw.page] == raw) { "记录已更改或已核对，请刷新后重试" }
        val amount = amountOverride ?: Money.parse(raw.amount.removePrefix("-"), pocket.currency)
        require(amount != null && amount in 1..Money.MAX) { "请核对原金额与账户币种" }
        val date = dateOverride ?: requireNotNull(raw.day) { "请选择发生日期" }
        Entry(
            id = "import:${raw.page}",
            direction = raw.postingDirection(type),
            date = date,
            account = pocket.id,
            minor = amount,
            category = raw.tag.ifBlank { "其他" },
            note = raw.description.ifBlank { raw.title },
            legacyPage = raw.page,
            legacyRevision = raw.edited,
            quote = quote(pocket.currency, date)?.takeIf { it.date == date },
        )
    }
    return edit(*changes.toTypedArray())
}

/** Fill only missing prices on the exact day. A confirmed historical quote is never overwritten. */
fun Book.addPrices(prices: List<Rate>): Book {
    val selected = prices.associateBy { it.currency to it.quote.date }
    require(prices.all { it.base == settings.base && it.currency != settings.base })
    val changes = entries.mapNotNull { e ->
        when {
            e.pending -> null
            !e.transfer && e.quote == null ->
                selected[account(e.account).currency to e.date]?.let { e.copy(quote = it.quote) }
            e.transfer -> {
                fun price(id: String?) = id?.let { selected[account(it).currency to e.date]?.quote }
                e.copy(
                        sentQuote = e.sentQuote ?: price(e.account),
                        receivedQuote = e.receivedQuote ?: price(e.destination),
                        feeQuote = e.feeQuote ?: price(e.feeAccount),
                    )
                    .takeIf { it != e }
            }
            else -> null
        }
    }
    return edit(*(prices + changes).toTypedArray())
}

fun exampleBook(day: LocalDate): Book {
    val card = Account(name = "日常用卡", currency = "CNY")
    val dollar = Account(name = "美元账户", currency = "USD")
    val s = Settings(base = "CNY")
    val start = day.monthStart()
    val sample = Book.new(s, card)
    fun past(n: Int) = maxOf(start, day.shift(-n))
    fun entry(n: Int, minor: Long, category: String, note: String) =
        Entry(
            direction = Direction.EXPENSE,
            date = past(n),
            account = card.id,
            minor = minor,
            category = category,
            note = note,
        )
    return sample.edit(
        dollar,
        Entry(
            direction = Direction.INCOME,
            date = start,
            account = card.id,
            minor = 1280000,
            category = "工资",
            note = "月薪",
        ),
        Entry(
            direction = Direction.INCOME,
            date = past(1),
            account = dollar.id,
            minor = 25000,
            category = "兼职",
            note = "设计稿尾款",
            quote = Quote(720000000, past(1)),
        ),
        entry(0, 2850, "吃饭", "街角咖啡"),
        entry(0, 600, "交通", "地铁"),
        entry(1, 16800, "学习", "书店"),
        entry(2, 268000, "住房", "房租"),
        entry(3, 8630, "日用", "超市"),
        entry(4, 5990, "娱乐", "展览门票"),
        Plan(
            title = "每月工资",
            start = day,
            frequency = Frequency.MONTHLY,
            minor = 1280000,
            currency = "CNY",
            account = card.id,
        ),
        Rate("USD", "CNY", Quote(720000000, day, "示例")),
    )
}
