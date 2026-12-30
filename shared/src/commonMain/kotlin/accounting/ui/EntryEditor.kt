package accounting.ui

import accounting.model.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.datetime.*

fun Book.pickPrice(
    code: String,
    date: LocalDate,
    value: String,
    previous: Quote? = null,
): Quote? {
    if (code == settings.base) return null
    val known = quote(code, date)
    if (value.isBlank()) return known?.takeIf { it.date == date }
    val rate = requireNotNull(Money.rate(value)) { "请填写大于零的汇率，最多 8 位小数" }
    return previous?.takeIf { it.rate == rate }
        ?: known?.takeIf { it.rate == rate }
        ?: Quote(rate, date)
}

@Composable
internal fun RateInput(
    f: Form,
    key: String,
    currency: String,
    day: LocalDate,
    old: Quote? = null,
    title: String = "折算汇率",
) {
    val b = app.current
    if (currency == b.settings.base) return
    val last = b.quote(currency, day)
    val quote = if (f[key].isBlank()) last?.takeIf { it.date == day }?.rate else Money.rate(f[key])
    Gap()
    Panel {
        Input(
            "$title · $currency",
            f[key],
            if (last != null && last.date == day) Money.quote(last.rate) else "选填",
            true,
        ) {
            f[key] = it
        }
        if (last != null && last.date != day && f[key].isBlank()) {
            Rule()
            Line(
                "采用 ${last.date} 的报价",
                Money.quote(last.rate),
                valueColor = palette.blue,
                arrow = false,
            ) {
                f[key] = Money.quote(last.rate)
            }
        }
    }
    Hint(
        when {
            quote == null -> "没有汇率也能保存，原币照常入账。折算后再计入 ${b.settings.base} 汇总。"
            old != null && old.rate != quote -> "原汇率 ${Money.quote(old.rate)}，将按新汇率重新计算这笔流水。"
            else ->
                "1 $currency = ${Money.quote(quote)} ${b.settings.base}" +
                    (last?.takeIf { it.rate == quote }?.let { " · ${it.source} ${it.date}" } ?: "")
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Categories(values: List<String>, selected: String, select: (String) -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        values.distinct().forEach { tag ->
            val active = tag == selected
            val ink = if (active) white else palette.secondary
            Row(
                Modifier.heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(15.dp))
                    .background(if (active) actionBlue else palette.canvas)
                    .clickable(role = Role.RadioButton) { select(tag) }
                    .padding(horizontal = 11.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconLine(categorySymbol(tag), ink, 17)
                Space(6)
                Label(tag, 15, if (active) white else palette.text, medium)
            }
        }
    }
}

fun Direction.entryAction(kind: String, pending: Boolean): String =
    when {
        kind == "post" -> "确认到账"
        kind == "edit" -> "保存修改"
        this == Direction.TRANSFER -> "记录转账"
        this == Direction.REFUND -> "保存退款"
        this == Direction.INCOME && pending -> "保存为待到账"
        else -> "记录$label"
    }

@Composable
fun EntryEditor(route: String) {
    val s = app
    val b = s.current
    val kind = route.substringBefore('/')
    val key = route.substringAfter('/', "")
    val reference = remember(route) { b.entries.find { it.id == key } }
    val refund = kind == "refund"
    val posting = kind == "post"
    val old = reference?.takeUnless { refund }
    val matched = old != null && b.documents[old.id]?.original != null
    val totalRefunded =
        if (refund) b.entries.filter { it.refundOf == key }.sumOf { it.minor } else 0L
    val choices =
        b.accounts.filter {
            (!matched || it.currency == "CNY") && (!it.hidden || reference?.involves(it.id) == true)
        }
    val dirs = listOf(Direction.INCOME, Direction.EXPENSE, Direction.TRANSFER)
    val fixed =
        posting ||
            refund ||
            old?.occurrence != null ||
            matched ||
            old?.legacyPage != null ||
            old?.direction == Direction.REFUND
    fun preferred(dir: Direction): Entry? =
        b.entries.firstOrNull { it.direction == dir && !b.account(it.account).hidden }
    val f =
        form(route) {
            val direction =
                when {
                    refund -> Direction.REFUND
                    kind == "transfer" -> Direction.TRANSFER
                    else -> old?.direction ?: Direction.EXPENSE
                }
            val account =
                if (kind == "transfer") b.account(key)
                else
                    b.account(
                        reference?.account
                            ?: preferred(direction)?.account
                            ?: b.activeAccounts.first().id
                    )
            val dest = choices.firstOrNull { it.id != account.id }
            val amount =
                if (refund && reference != null) reference.minor - totalRefunded else old?.minor
            val defaultTags =
                if (direction == Direction.INCOME) b.settings.incomeTags else b.settings.expenseTags
            mapOf(
                "id" to (old?.id ?: newId()),
                "type" to direction.name,
                "account" to account.id,
                "amount" to amount?.amount(account.currency).orEmpty(),
                "date" to (if (posting || refund) s.day else old?.date ?: s.day).toString(),
                "tag" to
                    (reference?.category
                        ?: preferred(direction)?.category?.takeIf { it in defaultTags }
                        ?: defaultTags.first()),
                "note" to old?.note.orEmpty(),
                "pending" to (!posting && old?.pending == true).toString(),
                "to" to (old?.destination ?: dest?.id.orEmpty()),
                "received" to
                    old?.destination?.let { old.received.amount(b.account(it).currency) }.orEmpty(),
                "feeAccount" to (old?.feeAccount ?: account.id),
                "fee" to old?.feeAccount?.let { old.fee.amount(b.account(it).currency) }.orEmpty(),
                "rate" to
                    old?.quote?.takeUnless { posting }?.let { Money.quote(it.rate) }.orEmpty(),
                "feeRate" to old?.feeQuote?.let { Money.quote(it.rate) }.orEmpty(),
                "original" to old?.originalCurrency.orEmpty(),
                "originalAmount" to
                    old?.originalCurrency?.let { old.originalMinor.amount(it) }.orEmpty(),
            )
        }
    val dir = Direction.valueOf(f["type"])
    val transfer = dir == Direction.TRANSFER
    val incoming = dir == Direction.INCOME
    val src = choices.firstOrNull { it.id == f["account"] } ?: b.activeAccounts.first()
    val targets = choices.filter { it.id != src.id }
    val dst = targets.firstOrNull { it.id == f["to"] } ?: targets.firstOrNull()
    val accountFee = choices.firstOrNull { it.id == f["feeAccount"] } ?: src
    val cross = dst != null && dst.currency != src.currency
    val date = LocalDate.parse(f["date"])
    val tags = if (incoming) b.settings.incomeTags else b.settings.expenseTags
    val fee = if (transfer) Money.parse(f["fee"], accountFee.currency) ?: 0L else 0L
    val included = transfer && f.flag("included") && accountFee == src && fee > 0
    val sent = (Money.parse(f["amount"], src.currency) ?: 0L) - (if (included) fee else 0)
    val estimatedRate =
        if (cross) {
            val one = b.quote(src.currency, date)?.rate
            val two = b.quote(dst!!.currency, date)?.rate
            if (one != null && two != null) Money.cross(two, one) else null
        } else null
    val proposedRate = if (f["exchange"].isBlank()) estimatedRate else Money.rate(f["exchange"])
    val exact = if (cross && dst != null) Money.parse(f["received"], dst.currency) else sent
    val received =
        exact ?: dst?.let { Money.convert(sent, src.currency, it.currency, proposedRate) }
    val price =
        if (cross && dst != null && received != null)
            Money.exchange(sent, src.currency, received, dst.currency)
        else null
    val title =
        when {
            kind == "transfer" -> "转账与换汇"
            refund -> "记录退款"
            posting -> "确认到账"
            old != null -> "编辑流水"
            else -> "记一笔"
        }
    fun save() {
        f.amount("amount", src.currency)
        if (transfer) {
            require(dst != null) { "请先在账户页添加转入账户" }
            f.amount("fee", accountFee.currency, true)
            require(sent > 0) { "手续费不能超过总扣款" }
            require(
                !cross ||
                    exact != null ||
                    f["received"].isBlank() && Money.rate(f["exchange"]) != null
            ) {
                "请按银行账单填写实际到账，或输入成交汇率"
            }
            require(received != null && received > 0) { "请核对实际到账" }
        }
        val original = f["original"].takeIf { it.isNotEmpty() && !transfer }
        val quote = if (!transfer) b.pickPrice(src.currency, date, f["rate"], old?.quote) else null
        val feeQuote =
            if (fee > 0) b.pickPrice(accountFee.currency, date, f["feeRate"], old?.feeQuote)
            else null
        val linked = old?.occurrence
        val applied =
            if (linked != null) {
                val plan = requireNotNull(b.occurrence(linked)).plan
                if (plan.currency == src.currency) sent
                else original?.let { f.amount("originalAmount", it) } ?: old.appliedMinor
            } else 0L
        val e =
            Entry(
                id = f["id"],
                direction = dir,
                date = date,
                account = src.id,
                minor = sent,
                category = if (transfer) "转账" else f["tag"],
                note = f["note"].trim(),
                quote = quote,
                pending = incoming && f.flag("pending") && linked == null,
                destination = if (transfer) dst?.id else null,
                received = if (transfer) received ?: 0L else 0L,
                fee = fee,
                feeAccount = if (fee > 0) accountFee.id else null,
                feeQuote = feeQuote,
                originalCurrency = original,
                originalMinor = original?.let { f.amount("originalAmount", it) } ?: 0,
                refundOf = if (refund) key else old?.refundOf,
                occurrence = linked,
                appliedMinor = applied,
                installment = old?.installment,
                legacyPage = old?.legacyPage,
                legacyRevision = old?.legacyRevision,
                sentQuote =
                    if (transfer)
                        old?.sentQuote
                            ?: (feeQuote?.takeIf { accountFee == src }
                                ?: b.quote(src.currency, date))
                    else null,
                receivedQuote =
                    if (transfer && dst != null) old?.receivedQuote ?: b.quote(dst.currency, date)
                    else null,
            )
        val keepRate =
            listOfNotNull(
                    quote?.let { src.currency to it },
                    feeQuote?.let { accountFee.currency to it },
                )
                .filter { (code, q) -> q.source == "手动" && b.quote(code, q.date)?.date != q.date }
                .map { (code, q) -> Rate(code, b.settings.base, q) }
        s.save(
            success = if (s.demo) "已记录到示例账本" else if (e.pending) "已保存为待到账" else "已保存在本机",
            after = {
                f.discard()
                if (old == null) {
                    s.month = e.date.monthStart()
                    s.search = Search()
                }
                s.editedEntry = e.id
            },
        ) { latest ->
            require(old == null || latest.documents[old.id]?.effective == old) { "原流水已改变，请重新打开后核对" }
            require(latest.account(src.id).currency == src.currency) { "账户币种已改变" }
            latest.edit(e, *keepRate.toTypedArray())
        }
    }
    val action =
        if (LocalAndroid.current) dir.entryAction(kind, f.flag("pending"))
        else if (posting) "确认到账" else "保存"
    Editor(title, f, action, !transfer || dst != null, ::save) {
        if (!fixed) {
            Segment(dirs.map { it.label }, dirs.indexOf(dir)) { index ->
                val choice = dirs[index]
                if (choice != dir) {
                    f["type"] = choice.name
                    val list =
                        if (choice == Direction.INCOME) b.settings.incomeTags
                        else b.settings.expenseTags
                    val previous = preferred(choice)
                    f["tag"] = previous?.category?.takeIf { it in list } ?: list.first()
                    if (old == null && previous != null && kind != "transfer") {
                        f["account"] = previous.account
                        f["feeAccount"] = previous.account
                    }
                    f["rate"] = ""
                    f["pending"] = "false"
                    f["original"] = ""
                }
            }
            Gap(14)
        }
        if (transfer) Hint(if (included) "实际扣款，已含手续费" else "转出本金，不含手续费")
        AmountInput(f, src.currency, auto = old == null && !refund)
        Gap()
        Panel {
            if (refund || old?.refundOf != null || old?.occurrence != null) Line("账户", src.label)
            else
                Picker(if (transfer) "转出账户" else "账户", src.id, choices.choices()) {
                    f["account"] = it
                    f["feeAccount"] = it
                    f["rate"] = ""
                    f["received"] = ""
                    f["exchange"] = ""
                    f["feeRate"] = ""
                }
            if (transfer) {
                Rule()
                if (dst != null)
                    Picker("转入账户", dst.id, targets.choices()) {
                        f["to"] = it
                        f["received"] = ""
                        f["exchange"] = ""
                    }
                else Hint("转账需要两个账户。请先到「账户」添加一个余额账户。", palette.orange)
                if (cross && dst != null) {
                    Rule()
                    Input(
                        "实际到账 · ${dst.currency}",
                        f["received"],
                        received?.amount(dst.currency) ?: "请填写",
                        true,
                    ) {
                        f["received"] = it
                    }
                    Rule()
                    Input("成交汇率", f["exchange"], price?.let(Money::quote) ?: "或直接输入", true) {
                        f["exchange"] = it
                        f["received"] = ""
                    }
                }
            }
            Rule()
            DateLine(if (incoming && f.flag("pending")) "预计到账日" else "日期", f["date"]) {
                f["date"] = it
            }
            if (incoming && old?.occurrence == null && !posting && !matched) {
                Rule()
                SwitchLine("已到账", !f.flag("pending"), if (f.flag("pending")) "确认后计入余额和收支" else "") {
                    f["pending"] = (!it).toString()
                }
            }
        }
        if (transfer && dst != null) {
            if (cross && price != null)
                Hint(
                    "1 ${src.currency} ≈ ${Money.quote(price)} ${dst.currency}" +
                        if (exact == null && f["exchange"].isBlank()) " · 参考估算，请核对实收" else ""
                )
            Gap()
            Panel {
                Input("手续费", f["fee"], "选填", true) { f["fee"] = it }
                if (f["fee"].isNotBlank()) {
                    Rule()
                    Picker("费用账户", accountFee.id, choices.choices()) {
                        f["feeAccount"] = it
                        f["feeRate"] = ""
                    }
                    if (accountFee == src) {
                        Rule()
                        SwitchLine("金额已含手续费", included) { f["included"] = it.toString() }
                    }
                }
            }
            if (fee > 0) RateInput(f, "feeRate", accountFee.currency, date, old?.feeQuote, "手续费汇率")
            if (sent > 0 && received != null) {
                Section("余额变化")
                Panel {
                    Line(
                        src.label,
                        "−" + Money.text(sent + if (accountFee == src) fee else 0, src.currency),
                    )
                    Rule()
                    Line(
                        dst.label,
                        "+" + Money.text(received, dst.currency),
                        valueColor = palette.green,
                    )
                    if (fee > 0 && accountFee != src) {
                        Rule()
                        Line(accountFee.label + " 手续费", "−" + Money.text(fee, accountFee.currency))
                    }
                }
                Hint("转账本金不计收支，手续费只扣一次。")
            }
        } else if (!transfer) {
            if (dir != Direction.REFUND) {
                Section("分类")
                Panel { Categories((tags + f["tag"]).distinct(), f["tag"]) { f["tag"] = it } }
            } else Hint("退款退回原账户，冲减「${f["tag"]}」支出。")
            RateInput(f, "rate", src.currency, date, old?.quote)
        }
        Gap()
        Panel {
            Input("备注", f["note"], "选填") { f["note"] = it }
            if (!transfer && old?.occurrence == null && !matched) {
                Rule()
                Picker("交易原币", f["original"], codes.filter { it.first != src.currency }, "与账户相同") {
                    f["original"] = it
                    f["originalAmount"] = ""
                }
                if (f["original"].isNotEmpty()) {
                    Rule()
                    Input("原币金额", f["originalAmount"], f["original"], true) {
                        f["originalAmount"] = it
                    }
                }
            }
        }
    }
}
