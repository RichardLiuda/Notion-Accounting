package com.RichardLiu.notionaccounting

import accounting.model.*
import accounting.ui.choices
import accounting.ui.codes
import accounting.ui.entryAction
import accounting.ui.occurrence
import accounting.ui.options
import accounting.ui.pickPrice
import kotlinx.datetime.LocalDate

internal fun GlassPage.rateInput(
    form: LedgerDraft,
    key: String,
    currency: String,
    day: LocalDate,
    original: Quote? = null,
    label: String = "折算汇率",
) {
    val b = s.current
    val base = b.settings.base
    if (currency == base) return
    val latest = b.quote(currency, day)
    val today = latest?.takeIf { it.date == day }?.rate
    val rate = if (form[key].isBlank()) today else Money.rate(form[key])
    group {
        input("$label · $currency", form[key], today?.let(Money::quote) ?: "选填", "decimal") {
            form[key] = it
        }
        if (latest != null && latest.date != day && form[key].isBlank()) {
            line("采用 ${latest.date} 的报价", Money.quote(latest.rate), tone = "blue", plain = true) {
                form[key] = Money.quote(latest.rate)
            }
        }
    }
    val detail =
        when {
            rate == null && form[key].isNotBlank() -> "请输入有效的汇率，最多 8 位小数。"
            rate == null -> "可以先按原币记账，补充当天汇率后计入 $base 汇总。"
            original != null && original.rate != rate ->
                "原汇率 ${Money.quote(original.rate)}，此笔流水将按新汇率重新计算。"
            else -> {
                val source =
                    (original ?: latest)
                        ?.takeIf { it.rate == rate }
                        ?.let { " · ${it.source} ${it.date}" }
                "1 $currency = ${Money.quote(rate)} $base" + source.orEmpty()
            }
        }
    hint(detail)
}

private val entryTypes = listOf(Direction.EXPENSE, Direction.INCOME, Direction.TRANSFER)

private fun Book.recentEntry(dir: Direction) = entries.firstOrNull {
    it.direction == dir && !account(it.account).hidden
}

private fun Book.tags(dir: Direction) =
    if (dir == Direction.INCOME) settings.incomeTags else settings.expenseTags

private fun Book.initialEntry(
    kind: String,
    source: Entry?,
    accountId: String,
    day: LocalDate,
): Map<String, String> {
    val refund = kind == "refund"
    val posting = kind == "post"
    val old = source?.takeUnless { refund }
    val direction =
        when {
            refund -> Direction.REFUND
            kind == "transfer" -> Direction.TRANSFER
            else -> old?.direction ?: Direction.EXPENSE
        }
    val recent = recentEntry(direction)
    val primary =
        if (kind == "transfer") account(accountId)
        else account(source?.account ?: recent?.account ?: activeAccounts.first().id)
    val target = old?.destination ?: activeAccounts.firstOrNull { it != primary }?.id
    val amount =
        if (refund && source != null) {
            source.minor - entries.filter { it.refundOf == source.id }.sumOf { it.minor }
        } else old?.minor
    val tags = tags(direction)
    return mapOf(
        "id" to (old?.id ?: newId()),
        "type" to direction.name,
        "account" to primary.id,
        "amount" to amount?.amount(primary.currency).orEmpty(),
        "date" to (if (posting || refund) day else old?.date ?: day).toString(),
        "tag" to (source?.category ?: recent?.category?.takeIf { it in tags } ?: tags.first()),
        "note" to old?.note.orEmpty(),
        "pending" to (!posting && old?.pending == true).toString(),
        "to" to target.orEmpty(),
        "received" to old?.destination?.let { old.received.amount(account(it).currency) }.orEmpty(),
        "feeAccount" to (old?.feeAccount ?: primary.id),
        "fee" to old?.feeAccount?.let { old.fee.amount(account(it).currency) }.orEmpty(),
        "rate" to old?.quote?.takeUnless { posting }?.let { Money.quote(it.rate) }.orEmpty(),
        "feeRate" to old?.feeQuote?.let { Money.quote(it.rate) }.orEmpty(),
        "original" to old?.originalCurrency.orEmpty(),
        "originalAmount" to old?.originalCurrency?.let { old.originalMinor.amount(it) }.orEmpty(),
    )
}

/** A derived rate may be previewed, but never inferred as the final settlement amount. */
private class Transfer(
    val source: Account,
    val target: Account,
    val payer: Account,
    form: LedgerDraft,
    book: Book,
    date: LocalDate,
) {
    val cross = source.currency != target.currency
    val fee = Money.parse(form["fee"], payer.currency) ?: 0L
    val included = form.flag("included") && source == payer && fee > 0
    val sent = (Money.parse(form["amount"], source.currency) ?: 0L) - if (included) fee else 0L
    private val quoted: Long? =
        if (cross && form["exchange"].isBlank()) {
            val from = book.quote(source.currency, date)?.rate
            val to = book.quote(target.currency, date)?.rate
            if (from != null && to != null) Money.cross(to, from) else null
        } else Money.rate(form["exchange"])
    private val exact = if (cross) Money.parse(form["received"], target.currency) else sent
    val estimate = exact == null && form["exchange"].isBlank()
    val received: Long? = exact ?: Money.convert(sent, source.currency, target.currency, quoted)
    val rate: Long? =
        if (cross && received != null)
            Money.exchange(sent, source.currency, received, target.currency)
        else null

    fun validate(form: LedgerDraft) {
        form.amount("fee", payer.currency, zero = true)
        require(sent > 0) { "手续费须小于扣款金额" }
        require(
            !cross ||
                exact != null ||
                form["received"].isBlank() && Money.rate(form["exchange"]) != null
        ) {
            "请填写银行实际到账金额，或输入成交汇率"
        }
        require(received != null && received > 0) { "请核对实际到账" }
    }
}

private fun GlassPage.transferFields(
    f: LedgerDraft,
    transfer: Transfer,
    choices: List<Account>,
    day: LocalDate,
    old: Entry?,
) {
    val from = transfer.source
    val target = transfer.target
    val payer = transfer.payer
    val received = transfer.received
    if (transfer.cross) {
        group {
            input(
                "实际到账 · ${target.currency}",
                f["received"],
                received?.amount(target.currency) ?: "请填写",
                "decimal",
            ) {
                f.patch("received" to it, "exchange" to "")
            }
            input("成交汇率", f["exchange"], transfer.rate?.let(Money::quote) ?: "或直接输入", "decimal") {
                f.patch("exchange" to it, "received" to "")
            }
        }
        transfer.rate?.let { rate ->
            val note = if (transfer.estimate) " · 参考估算，请核对实收" else ""
            hint("1 ${from.currency} ≈ ${Money.quote(rate)} ${target.currency}$note")
        }
    }
    section("手续费")
    group {
        input("手续费", f["fee"], "选填 · ${payer.currency}", "decimal") { f["fee"] = it }
        if (f["fee"].isNotBlank()) {
            picker("费用账户", payer.id, choices.choices()) {
                f.patch("feeAccount" to it, "feeRate" to "", "included" to "false")
            }
            if (payer == from) {
                toggle("金额已含手续费", f.flag("included")) { f["included"] = it.toString() }
            }
        }
    }
    if (transfer.fee > 0) {
        rateInput(
            f,
            "feeRate",
            payer.currency,
            day,
            old?.feeQuote?.takeIf { old.feeAccount == payer.id },
            "手续费汇率",
        )
    }
    if (transfer.sent > 0 && received != null && received > 0) {
        section("余额变化")
        group {
            val debit = transfer.sent + if (payer == from) transfer.fee else 0L
            val credit = received - if (payer == target) transfer.fee else 0L
            line(from.name, s.display(debit, from.currency, "−"))
            line(
                target.name,
                s.display(credit, target.currency, if (credit > 0) "+" else ""),
                tone = if (credit > 0) "green" else "normal",
            )
            if (transfer.fee > 0 && payer != from && payer != target) {
                line("${payer.name} 手续费", s.display(transfer.fee, payer.currency, "−"))
            }
        }
        hint("转账本金不计收支，手续费只扣一次。")
    }
}

internal fun GlassPage.entryEditorScreen() {
    val b = s.current
    val kind = route.substringBefore('/')
    val key = route.substringAfter('/', "")
    val refund = kind == "refund"
    val posting = kind == "post"
    val reference =
        if (kind in setOf("refund", "post", "edit")) {
            val found = b.entries.find { it.id == key } ?: return unavailable()
            remember("entry") { found }
        } else null
    if (posting && reference?.pending != true) return unavailable("这笔收入已经处理。")
    if (kind == "transfer" && b.activeAccounts.none { it.id == key }) return unavailable("转出账户已停用。")
    val old = reference?.takeUnless { refund }
    val matched = old != null && b.documents[old.id]?.original != null
    val locked =
        posting ||
            refund ||
            old?.occurrence != null ||
            matched ||
            old?.legacyPage != null ||
            old?.direction == Direction.REFUND
    val f = newDraft { b.initialEntry(kind, reference, key, s.day) }
    val direction = Direction.valueOf(f["type"])
    val transfer = direction == Direction.TRANSFER
    val incoming = direction == Direction.INCOME
    val day = LocalDate.parse(f["date"])
    val choices =
        b.accounts.filter {
            (!matched || it.currency == "CNY") && (!it.hidden || reference?.involves(it.id) == true)
        }
    val from = choices.find { it.id == f["account"] } ?: return unavailable("所选账户已停用，请放弃草稿后重新选择。")
    val targets = choices.filterNot { it.id == from.id }
    val target = targets.find { it.id == f["to"] } ?: targets.firstOrNull()
    val payer = choices.find { it.id == f["feeAccount"] } ?: from
    val movement =
        if (transfer && target != null) Transfer(from, target, payer, f, b, day) else null

    if (!locked) {
        segment(entryTypes.map { it.label }, entryTypes.indexOf(direction)) { index ->
            val next = entryTypes[index]
            if (next.name != f["type"]) {
                val tags = b.tags(next)
                val recent = b.recentEntry(next)
                val account =
                    if (old == null && kind != "transfer") recent?.account ?: from.id else from.id
                f.patch(
                    "type" to next.name,
                    "tag" to (recent?.category?.takeIf { it in tags } ?: tags.first()),
                    "account" to account,
                    "feeAccount" to account,
                    "rate" to "",
                    "pending" to "false",
                    "original" to "",
                    "originalAmount" to "",
                    "feeRate" to "",
                    "exchange" to "",
                    "received" to "",
                    "fee" to "",
                    "included" to "false",
                )
            }
        }
    }
    if (transfer) hint(if (movement?.included == true) "实际扣款，已含手续费" else "转出本金，不含手续费")
    group {
        input("金额", f["amount"], "0 · ${from.currency}", "decimal") { f["amount"] = it }
        if (refund || old?.refundOf != null || old?.occurrence != null) line("账户", from.label)
        else
            picker(if (transfer) "转出账户" else "账户", from.id, choices.choices()) { next ->
                if (next != from.id) {
                    f.patch(
                        "account" to next,
                        "feeAccount" to next,
                        "rate" to "",
                        "received" to "",
                        "exchange" to "",
                        "feeRate" to "",
                        "original" to "",
                        "originalAmount" to "",
                    )
                }
            }
        if (transfer && target != null) {
            picker("转入账户", target.id, targets.choices()) { next ->
                if (next != target.id) f.patch("to" to next, "received" to "", "exchange" to "")
            }
        }
        if (!transfer && direction != Direction.REFUND) {
            picker("分类", f["tag"], (b.tags(direction) + f["tag"]).distinct().options()) {
                f["tag"] = it
            }
        }
        dateLine(if (incoming && f.flag("pending")) "预计到账日" else "日期", f["date"]) { f["date"] = it }
        if (incoming && old?.occurrence == null && !posting && !matched) {
            toggle("已到账", !f.flag("pending"), if (f.flag("pending")) "确认后计入余额和收支" else "") {
                f["pending"] = (!it).toString()
            }
        }
    }
    when {
        movement != null -> transferFields(f, movement, choices, day, old)
        transfer -> hint("转账需要两个账户，请先在「账户」中添加转入账户。", "orange")
        else -> {
            if (direction == Direction.REFUND) hint("退款退回原账户，冲减「${f["tag"]}」支出。")
            rateInput(f, "rate", from.currency, day, old?.quote?.takeIf { old.account == from.id })
        }
    }
    group {
        input("备注", f["note"], "选填", "note") { f["note"] = it }
        if (!transfer && old?.occurrence == null && !matched) {
            val currencies = listOf("" to "与账户相同") + codes.filter { it.first != from.currency }
            picker("交易原币", f["original"], currencies) {
                if (it != f["original"]) f.patch("original" to it, "originalAmount" to "")
            }
            if (f["original"].isNotBlank()) {
                input("原币金额", f["originalAmount"], f["original"], "decimal") {
                    f["originalAmount"] = it
                }
            }
        }
    }
    commitButton(
        direction.entryAction(kind, f.flag("pending")),
        enabled = !transfer || movement != null,
    ) {
        val amount = f.amount("amount", from.currency)
        // Read the final IME text again if a tap precedes the next display frame.
        val settled = movement?.let { Transfer(from, it.target, payer, f, b, day) }
        settled?.validate(f)
        val sent = settled?.sent ?: amount
        val fee = settled?.fee ?: 0L
        val original = f["original"].takeIf { it.isNotEmpty() && !transfer }
        val originalAmount = original?.let { f.amount("originalAmount", it) } ?: 0L
        val quote =
            if (!transfer)
                b.pickPrice(
                    from.currency,
                    day,
                    f["rate"],
                    old?.quote?.takeIf { old.account == from.id },
                )
            else null
        val feeQuote =
            if (fee > 0)
                b.pickPrice(
                    payer.currency,
                    day,
                    f["feeRate"],
                    old?.feeQuote?.takeIf { old.feeAccount == payer.id },
                )
            else null
        val applied =
            old?.occurrence?.let { key ->
                val plan = requireNotNull(b.occurrence(key)) { "期次已变动，请重新核对" }.plan
                if (plan.currency == from.currency) sent
                else if (original == plan.currency) originalAmount else old.appliedMinor
            } ?: 0L
        val entry =
            Entry(
                id = f["id"],
                direction = direction,
                date = day,
                account = from.id,
                minor = sent,
                category = if (transfer) "转账" else f["tag"],
                note = f["note"].trim(),
                quote = quote,
                pending = incoming && f.flag("pending") && old?.occurrence == null,
                destination = settled?.target?.id,
                received = settled?.received ?: 0L,
                fee = fee,
                feeAccount = if (fee > 0) payer.id else null,
                feeQuote = feeQuote,
                originalCurrency = original,
                originalMinor = originalAmount,
                refundOf = if (refund) key else old?.refundOf,
                occurrence = old?.occurrence,
                appliedMinor = applied,
                installment = old?.installment,
                legacyPage = old?.legacyPage,
                legacyRevision = old?.legacyRevision,
                sentQuote =
                    if (transfer) {
                        old?.sentQuote?.takeIf { old.account == from.id && old.date == day }
                            ?: feeQuote?.takeIf { payer == from }
                            ?: b.quote(from.currency, day)
                    } else null,
                receivedQuote =
                    settled?.let { transferInfo ->
                        old?.receivedQuote?.takeIf {
                            old.destination == transferInfo.target.id && old.date == day
                        } ?: b.quote(transferInfo.target.currency, day)
                    },
            )
        val rates =
            listOfNotNull(
                quote?.let { from.currency to it },
                feeQuote?.let { payer.currency to it },
            )
        val success = if (s.demo) "已记录到示例账本" else if (entry.pending) "已保存为待到账" else "已保存在本机"
        s.save(
            success = success,
            after = {
                f.discard()
                if (old == null) {
                    s.month = entry.date.monthStart()
                    s.search = Search()
                }
                s.editedEntry = entry.id
            },
        ) { book ->
            require(book.settings.base == b.settings.base) { "本位币已变，请重新核对" }
            require(reference == null || book.documents[reference.id]?.effective == reference) {
                "原流水已改变，请重新打开核对"
            }
            require(old != null || book.documents[entry.id] == null) { "这笔流水已保存" }
            for (account in listOfNotNull(from, settled?.target, payer.takeIf { fee > 0 })) {
                require(book.account(account.id).currency == account.currency) { "账户币种已改变" }
            }
            val manual =
                rates
                    .filter { (code, q) ->
                        q.source == "手动" && book.quote(code, q.date)?.date != q.date
                    }
                    .map { (code, q) -> Rate(code, book.settings.base, q) }
            book.edit(entry, *manual.toTypedArray())
        }
    }
}
