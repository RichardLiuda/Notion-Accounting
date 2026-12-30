package accounting.ui

import accounting.model.*
import accounting.sync.isIncomeCorrection
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import kotlinx.datetime.*

private fun Long.visible(s: LedgerSession, currency: String) =
    if (s.mask) "•••••• $currency" else "${Money.text(this,currency)} $currency"

@Composable
fun AccountsPage() {
    val s = app
    val b = s.current
    val (total, missing) = remember(b, s.day) { b.valuation(s.day) }
    val base = b.settings.base
    val codes = b.accounts.map { it.currency }.distinct()
    val balances = remember(b) { b.accounts.associate { it.id to b.balance(it.id) } }
    ScreenList(true) {
        item {
            BalanceCard(
                if (missing == 0) "总资产估值" else "已折算资产",
                base,
                Money.text(total, base),
                "余额账户" to "${b.activeAccounts.size} 个",
                "持有币种" to "${codes.size} 种",
                true,
            )
            if (missing > 0) Hint("$missing 个外币账户尚无报价，暂未计入估值。", palette.orange)
            Section("我的账户", "添加账户") { s.host.open("newAccount", "添加账户", true) }
        }
        groupedRows(b.accounts, key = { it.id }) { a ->
            val amount = balances.getValue(a.id)
            val quote = b.quote(a.currency, s.day)
            val estimate = Money.convert(amount, a.currency, base, quote?.rate)
            val detail =
                when {
                    a.currency == base -> "本位币"
                    estimate == null -> "待折算"
                    else -> "≈ ${estimate.visible(s,base)} · ${quote?.date?.chineseDay()}"
                }
            Line(
                a.name + if (a.hidden) "（已停用）" else "",
                amount.visible(s, a.currency),
                detail,
                if (a.name == "现金") Symbol.Wallet else Symbol.Card,
                if (a.currency == base) palette.blue else palette.violet,
                valueColor = palette.text,
            ) {
                s.host.open("pocket/${a.id}", "账户详情", false)
            }
        }
        item {
            Gap(24)
            Panel {
                Line(
                    "汇率",
                    if (missing > 0) "$missing 个缺报价" else "${b.quotes.size} 条",
                    icon = Symbol.Swap,
                ) {
                    s.host.open("rates", "汇率", false)
                }
                Rule(60)
                Line("转账与换汇", icon = Symbol.Repeat, accent = palette.green) {
                    if (b.activeAccounts.size >= 2)
                        s.host.open("transfer/${b.activeAccounts.first().id}", "转账", true)
                    else s.host.open("newAccount", "添加转入账户", true)
                }
            }
            Hint("每个余额账户独立记账。同一张卡持有多种货币时，可按相同名称分别添加。")
        }
    }
}

@Composable
fun AccountSheet(id: String) {
    val s = app
    val b = s.current
    val old = remember(id) { b.accounts.find { it.id == id } }
    val locked = old != null && b.currencyLocked(old.id)
    val f =
        form("account/$id") {
            mapOf(
                "name" to old?.name.orEmpty(),
                "currency" to (old?.currency ?: b.settings.base),
                "opening" to old?.opening?.amount(old.currency).orEmpty(),
                "since" to old?.since?.toString().orEmpty(),
                "hidden" to (old?.hidden == true).toString(),
            )
        }
    val currency = f["currency"]
    Editor(
        if (old == null) "添加账户" else "编辑账户",
        f,
        action = if (!LocalAndroid.current) "保存" else if (old == null) "创建账户" else "保存账户",
        commit = {
            val opening =
                if (f["opening"].startsWith("-"))
                    -requireNotNull(Money.parse(f["opening"].drop(1), currency)) { "请检查期初余额" }
                else f.amount("opening", currency, true)
            val a =
                Account(
                    old?.id ?: newId(),
                    f["name"].trim(),
                    currency,
                    opening,
                    f["since"].takeIf { it.isNotEmpty() }?.let { LocalDate.parse(it) },
                    f.flag("hidden"),
                )
            s.save(after = { f.discard() }) { book ->
                require(
                    book.accounts.none {
                        it.name == a.name && it.currency == a.currency && it.id != a.id
                    }
                ) {
                    "同名同币种的账户已存在"
                }
                require(old == null || book.documents[old.id]?.effective == old) {
                    "原账户已有改动，请重新打开核对"
                }
                book.edit(a)
            }
        },
    ) {
        Panel {
            Input("账户名称", f["name"], "例如 工资卡") { f["name"] = it }
            Rule()
            if (locked) Line("币种", currency)
            else Picker("币种", currency, codes) { f["currency"] = it }
            Rule()
            Input("期初余额", f["opening"], "0", true) { f["opening"] = it }
            Rule()
            DateLine("余额起算日", f["since"], "不限") { f["since"] = it }
            if (old != null) {
                Rule()
                SwitchLine("停用账户", f.flag("hidden"), "保留原有余额与流水") { f["hidden"] = it.toString() }
            }
        }
        Hint("期初余额不计收入。起算日前的交易只进入历史收支，账户从起算日当天开始累计。")
        if (locked) Hint("此账户已有流水或计划，币种已锁定。")
    }
}

@Composable
fun PocketPage(id: String) {
    val s = app
    val b = s.current
    val a = b.accounts.firstOrNull { it.id == id } ?: return Missing()
    val rows = b.entries.filter { it.involves(id) }
    val rate = b.quote(a.currency, s.day)
    ScreenList {
        item {
            Panel {
                Column(Modifier.padding(18.dp)) {
                    Label(a.label, 16, palette.secondary, medium)
                    Gap(8)
                    Figure(Money.text(b.balance(id), a.currency), 34)
                    if (a.currency != b.settings.base) {
                        Gap(8)
                        Label(
                            rate?.let {
                                "1 ${a.currency} = ${Money.quote(it.rate)} ${b.settings.base} · ${it.date}"
                            } ?: "暂无参考汇率",
                            14,
                            palette.secondary,
                        )
                    }
                }
                Rule()
                Line(
                    "期初余额",
                    a.opening.visible(s, a.currency),
                    a.since?.let { "从 $it 起算" }.orEmpty(),
                )
                Rule()
                Line("编辑账户", icon = Symbol.Note) { s.host.open("account/$id", "编辑账户", true) }
                if (!a.hidden) {
                    Rule()
                    Line("转账与换汇", icon = Symbol.Swap, accent = palette.green) {
                        if (b.activeAccounts.size > 1) s.host.open("transfer/$id", "转账", true)
                        else s.host.open("newAccount", "添加账户", true)
                    }
                }
            }
            if (rows.isEmpty()) Hint("这个账户暂时还没有交易。")
        }
        transactions(rows, s, b)
    }
}

@Composable
fun RatesPage() {
    val s = app
    val b = s.current
    val base = b.settings.base
    ScreenList {
        item {
            Panel {
                Line("添加手动报价", icon = Symbol.Plus) { s.host.open("rate", "添加报价", true) }
                if (!s.demo) {
                    Rule()
                    Line(
                        "更新 ECB 参考价",
                        detail = "下载欧洲央行公开报价，不上传账户数据",
                        icon = Symbol.Cloud,
                        accent = palette.green,
                    ) {
                        s.fetchRates()
                    }
                }
            }
            Hint("报价方向为每 1 单位外币折合多少 $base。历史已确认金额不随新报价改变，未折算的流水只补同日报价。")
            Section("历史报价")
            if (b.quotes.isEmpty()) Empty(Symbol.Swap, "暂无汇率", "添加外币账户后，可手动录入或下载参考价。")
        }
        groupedRows(b.quotes, key = { it.id }, indent = 16) { rate ->
            Line(
                "1 ${rate.currency}",
                Money.quote(rate.quote.rate) + " $base",
                "${rate.quote.date} · ${rate.quote.source}",
            ) {
                s.host.open("rate/${rate.id}", "编辑报价", true)
            }
        }
    }
}

@Composable
fun RateSheet(id: String) {
    val s = app
    val b = s.current
    val old = b.quotes.find { it.id == id }
    val base = b.settings.base
    val f =
        form("rate/$id") {
            mapOf(
                "rate" to old?.quote?.let { Money.quote(it.rate) }.orEmpty(),
                "code" to
                    (old?.currency
                        ?: b.accounts.firstOrNull { it.currency != base }?.currency
                        ?: Money.currencies.first { it != base }),
                "date" to (old?.quote?.date ?: s.day).toString(),
            )
        }
    Editor(
        "$base 报价",
        f,
        action = if (LocalAndroid.current) "保存汇率" else "保存",
        commit = {
            val rate =
                Quote(
                    requireNotNull(Money.rate(f["rate"])) { "请填写大于零的汇率，最多 8 位小数" },
                    LocalDate.parse(f["date"]),
                )
            s.save(after = { f.discard() }) { it.addPrices(listOf(Rate(f["code"], base, rate))) }
        },
    ) {
        Panel {
            if (old == null) {
                Picker("外币", f["code"], codes.filter { it.first != base }) { f["code"] = it }
                Rule()
                DateLine("报价日", f["date"]) { f["date"] = it }
            } else Line("报价日", f["date"])
            Rule()
            Input("1 ${f["code"]} =", f["rate"], base, true) { f["rate"] = it }
        }
        Hint("填入折合的 $base 数额。修改报价不会重算已有折算快照。")
    }
}

@Composable
fun Missing() {
    val s = app
    ScreenList {
        item { Empty(Symbol.Book, "这条记录已不在当前账本", "返回后可重新查看列表。", "返回") { s.host.close() } }
    }
}

@Composable
fun EntryDetail(id: String) {
    val s = app
    val b = s.current
    val doc = b.documents[id] ?: return Missing()
    val e = doc.effective as? Entry ?: (doc.current.item as? Entry) ?: return Missing()
    val a = b.accounts.find { it.id == e.account } ?: return Missing()
    var confirm by remember { mutableStateOf("") }
    val remaining = e.minor - b.entries.filter { it.refundOf == e.id }.sumOf { it.minor }
    val originalConflict = doc.needsOriginalChoice()
    if (doc.isIncomeCorrection()) {
        ScreenList {
            item {
                Empty(Symbol.Cloud, "负数收入待核对", "原收入页的金额为负，确认前仍按收入统计。", "核对负数收入") {
                    s.host.open("sync", "Notion 同步", false)
                }
            }
        }
        return
    }
    if (doc.remote != null || originalConflict) {
        ScreenList {
            item {
                Empty(Symbol.Cloud, "这笔流水需要核对", "本机和 Notion 有不同修改，选择前不会覆盖。", "核对版本") {
                    if (originalConflict) s.host.open("originalConflict/$id", "选择流水版本", true)
                    else s.host.open("resolve/$id", "处理冲突", true)
                }
            }
        }
        return
    }
    ScreenList {
        item {
            Panel {
                Column(Modifier.padding(18.dp)) {
                    Label(e.direction.label + " · " + e.category, 16, palette.secondary, medium)
                    Gap(7)
                    Figure(
                        (if (e.incoming) "+" else "−") +
                            Money.text(e.minor, a.currency) +
                            " " +
                            a.currency,
                        30,
                        if (e.incoming) palette.green else palette.text,
                    )
                }
                Rule()
                Line("日期", e.date.toString())
                Rule()
                Line(if (e.transfer) "转出账户" else "账户", a.label)
                if (e.destination != null) {
                    val dest = b.account(e.destination)
                    Rule()
                    Line("转入账户", dest.label)
                    Rule()
                    Line("实际到账", e.received.visible(s, dest.currency), valueColor = palette.green)
                    if (a.currency != dest.currency) {
                        val fx = Money.exchange(e.minor, a.currency, e.received, dest.currency)
                        if (fx != null) {
                            Rule()
                            Line("成交汇率", "1 ${a.currency} ≈ ${Money.quote(fx)} ${dest.currency}")
                        }
                    }
                    if (e.fee > 0) {
                        val payer = b.account(e.feeAccount!!)
                        Rule()
                        Line("手续费", e.fee.visible(s, payer.currency), payer.name)
                    }
                }
                if (e.originalCurrency != null) {
                    Rule()
                    Line("原币金额", e.originalMinor.visible(s, e.originalCurrency))
                }
                val q = if (e.transfer) e.feeQuote else e.quote
                if (q != null) {
                    Rule()
                    Line("折算汇率", Money.quote(q.rate), "${q.date} · ${q.source}")
                }
                if (!e.pending && (!e.transfer || e.fee > 0)) {
                    Rule()
                    Line(
                        if (e.transfer) "折算费用" else "报表金额",
                        b.reported(e)?.visible(s, b.settings.base) ?: "待折算",
                    )
                }
                if (e.note.isNotBlank()) {
                    Rule()
                    Line("备注", detail = e.note)
                }
                if (e.occurrence != null) {
                    Rule()
                    Line("计划所属期", e.occurrence.substringAfterLast('@'))
                }
                Rule()
                Line(
                    "状态",
                    when {
                        doc.current.removed -> "已删除"
                        e.pending -> "待到账"
                        else -> "已入账"
                    },
                    s.entrySyncStatus(doc),
                )
            }
            Gap()
            if (doc.current.removed) {
                Action("恢复流水", icon = Symbol.Return) {
                    s.save(close = false, success = "已恢复") { it.restore(id) }
                }
            } else {
                if (e.pending) {
                    Action("确认到账") { s.host.open("post/$id", "确认到账", true) }
                    Gap()
                }
                Panel {
                    Line("编辑流水", icon = Symbol.Note) { s.host.open("edit/$id", "编辑流水", true) }
                    if (e.direction == Direction.EXPENSE && remaining > 0) {
                        Rule()
                        Line("记录退款", icon = Symbol.Return, accent = palette.green) {
                            s.host.open("refund/$id", "记录退款", true)
                        }
                    }
                    if (e.occurrence != null) {
                        Rule()
                        Line("解除计划关联", detail = "保留收入，只撤回本期抵扣", icon = Symbol.Link) {
                            confirm = "unlink"
                        }
                    }
                    Rule()
                    Line(
                        "删除流水",
                        destructive = true,
                        icon = Symbol.Trash,
                        accent = palette.red,
                        arrow = false,
                    ) {
                        confirm = "delete"
                    }
                }
            }
        }
    }
    if (confirm.isNotEmpty()) {
        val delete = confirm == "delete"
        Confirm(
            if (delete) "删除这笔流水？" else "解除关联？",
            if (delete) "金额会从余额和统计中撤回，可从「最近删除」恢复。" else "这笔收入保留在账本里，对应期次重新计算待收金额。",
            if (delete) "删除" else "解除",
            delete,
            { confirm = "" },
        ) {
            confirm = ""
            s.save(close = false, success = if (delete) "已撤回，可在此恢复" else "已解除关联") {
                require(it.documents[id]?.effective == e) { "流水信息已有变化，请重新核对" }
                if (delete) it.delete(e) else it.unlink(e)
            }
        }
    }
}
