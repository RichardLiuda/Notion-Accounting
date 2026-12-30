package accounting.ui

import accounting.model.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import kotlinx.datetime.*

@Composable
fun PlansPage() {
    val s = app
    val b = s.current
    var section by remember { mutableIntStateOf(0) }
    val all = remember(b, s.day) { b.occurrences(s.day.monthShift(12), includePaused = true) }
    val open = all.filter { !it.plan.paused && !it.completed }
    val pending = b.entries.filter { it.pending }
    val history = all.filter { it.completed || it.paid > 0 }.sortedByDescending { it.expected }
    ScreenList(true) {
        item {
            Segment(listOf("待到账", "计划管理", "历史"), section) { section = it }
            Gap(16)
            if (section != 2)
                Action("添加周期收入", icon = Symbol.Plus) { s.host.open("newPlan", "周期收入", true) }
        }
        when (section) {
            0 -> {
                if (open.isEmpty() && pending.isEmpty())
                    item {
                        Gap(18)
                        Empty(Symbol.Calendar, "目前没有待收款项", "设置固定工资或其他周期收入。到期时核对实收金额，确认后再入账。")
                    }
                if (pending.isNotEmpty()) {
                    item { Section("单次收入") }
                    groupedRows(pending, key = { it.id }) { e ->
                        Line(
                            e.category,
                            if (s.mask) "••••••"
                            else Money.text(e.minor, b.account(e.account).currency),
                            "${e.date} · ${b.account(e.account).label}",
                            Symbol.Clock,
                            palette.orange,
                        ) {
                            s.host.open("post/${e.id}", "确认到账", true)
                        }
                    }
                }
                val groups =
                    listOf(
                        "已逾期" to open.filter { it.due < s.day },
                        "今天" to open.filter { it.due == s.day },
                        "未来一年" to open.filter { it.due > s.day },
                    )
                for ((title, rows) in groups) if (rows.isNotEmpty()) {
                    item { Section(title) }
                    groupedRows(rows, key = { it.key }) { ScheduleLine(it) }
                }
            }
            1 -> {
                item { Section("周期收入") }
                if (b.plans.isEmpty()) item { Hint("可以为每个收入来源单独设置时间和收款账户。") }
                items(b.plans, key = { it.id }) { plan ->
                    Panel {
                        Line(
                            plan.title,
                            if (plan.paused) "已暂停"
                            else if (plan.end != null && plan.end < s.day) "已结束"
                            else plan.frequency.label,
                            "${plan.start} 起 · ${if (s.mask) "••••" else Money.text(plan.minor,plan.currency)} ${plan.currency}",
                            Symbol.Repeat,
                            palette.violet,
                        ) {
                            s.host.open("plan/${plan.id}", "编辑计划", true)
                        }
                        Rule()
                        SwitchLine("启用计划", !plan.paused) { enabled ->
                            s.save(close = false) { it.edit(plan.copy(paused = !enabled)) }
                        }
                    }
                    Gap()
                }
            }
            2 -> {
                if (history.isEmpty())
                    item { Empty(Symbol.Clock, "没有处理记录", "实收、跳过和差额结清的期次会显示在这里。") }
                groupedRows(history, key = { it.key }) { ScheduleLine(it) }
            }
        }
    }
}

@Composable
private fun ScheduleLine(due: Occurrence) {
    val s = app
    val plan = due.plan
    val label =
        when {
            due.decision?.action == Resolution.SKIP -> "已跳过"
            due.completed -> "已结清"
            due.paid > 0 -> "部分到账"
            due.due != due.expected -> "已延期"
            else -> "待确认"
        }
    val show = if (due.completed) due.paid else due.remaining
    Line(
        plan.title,
        if (s.mask) "••••••" else Money.text(show, plan.currency) + " " + plan.currency,
        "${due.due} · $label",
        if (due.completed) Symbol.Check else Symbol.Calendar,
        when {
            due.completed -> palette.green
            due.due < s.day -> palette.orange
            else -> palette.blue
        },
        valueColor = palette.text,
    ) {
        s.host.open("receive/${due.key}", "核对到账", true)
    }
}

@Composable
fun PlanEditor(id: String) {
    val s = app
    val b = s.current
    val old = remember(id) { b.plans.find { it.id == id } }
    val settings = b.settings
    val last = old?.let { b.lastProcessed(it) }
    val hasHistory = last != null
    val f =
        form("plan/$id") {
            val start =
                if (old == null) s.day
                else if (!hasHistory) old.start
                else {
                    old.dates(s.day.monthShift(36)).firstOrNull { day ->
                        day >= s.day && day > requireNotNull(last)
                    } ?: maxOf(s.day, requireNotNull(last).shift(1))
                }
            mapOf(
                "name" to (old?.title ?: "每月工资"),
                "account" to (old?.account ?: b.activeAccounts.first().id),
                "code" to (old?.currency ?: b.activeAccounts.first().currency),
                "amount" to old?.minor?.amount(old.currency).orEmpty(),
                "frequency" to (old?.frequency ?: Frequency.MONTHLY).name,
                "start" to start.toString(),
                "end" to old?.end?.toString().orEmpty(),
                "tag" to (old?.category ?: settings.incomeTags.first()),
                "notify" to (old?.reminder ?: s.reminders).toString(),
                "hour" to (old?.reminderHour ?: 9).toString(),
            )
        }
    Editor(
        if (old == null) "周期收入" else "编辑计划",
        f,
        action = if (!LocalAndroid.current) "保存" else if (old == null) "创建收入计划" else "保存计划",
        commit = {
            val plan =
                Plan(
                    id = old?.id ?: newId(),
                    title = f["name"].trim(),
                    start = LocalDate.parse(f["start"]),
                    frequency = Frequency.valueOf(f["frequency"]),
                    minor = f.amount("amount", f["code"]),
                    currency = f["code"],
                    account = f["account"],
                    category = f["tag"],
                    end = f["end"].takeIf { it.isNotBlank() }?.let { LocalDate.parse(it) },
                    reminder = f.flag("notify"),
                    reminderHour = f["hour"].toInt(),
                )
            s.save(
                success = "已保存计划，到期后请确认到账",
                after = {
                    f.discard()
                    if (!s.demo && plan.reminder && !s.reminders) s.setAlerts(true)
                },
            ) { book ->
                require(old == null || book.documents[old.id]?.effective == old) { "计划已改变，请重新打开" }
                if (old == null) book.edit(plan) else book.revise(old, plan, plan.start)
            }
        },
    ) {
        if (hasHistory) Hint("修改从所选开始日生效，已处理期次保留在原计划中。仅调整本期实收，请在待到账中确认。")
        AmountInput(f, f["code"], label = "每期预计金额", auto = old == null)
        Gap()
        Panel {
            Input("计划名称", f["name"], "固定工资") { f["name"] = it }
            Rule()
            Picker("收款账户", f["account"], b.activeAccounts.choices()) {
                f["account"] = it
                f["code"] = b.account(it).currency
            }
            Rule()
            Picker("计划币种", f["code"], codes) { f["code"] = it }
            Rule()
            Picker("收入分类", f["tag"], settings.incomeTags.options()) { f["tag"] = it }
        }
        Gap()
        Panel {
            Picker("频率", f["frequency"], Frequency.entries.map { it.name to it.label }) {
                f["frequency"] = it
            }
            Rule()
            DateLine(if (hasHistory) "生效日" else "开始日", f["start"]) { f["start"] = it }
            Rule()
            DateLine("结束日", f["end"], "长期") { f["end"] = it }
        }
        Hint("短月使用月末日，之后按原日期继续。计划时区为 ${settings.zone}。")
        Panel {
            SwitchLine("到期提醒", f.flag("notify"), "通知不包含金额") { f["notify"] = it.toString() }
            if (f.flag("notify")) {
                Rule()
                Picker(
                    "提醒时间",
                    f["hour"],
                    (0..23).map { it.toString() to it.toString().padStart(2, '0') + ":00" },
                ) {
                    f["hour"] = it
                }
            }
        }
    }
}

@Composable
fun ReceiptSheet(key: String) {
    val s = app
    val b = s.current
    val due = b.occurrence(key) ?: return Editor("到账") { Hint("当前期次已变化，请关闭后重新打开。") }
    val plan = due.plan
    val f =
        form("receive/$key") {
            val a = b.account(plan.account)
            mapOf(
                "account" to a.id,
                "date" to s.day.toString(),
                "applied" to due.remaining.amount(plan.currency),
                "amount" to
                    if (a.currency == plan.currency) due.remaining.amount(a.currency) else "",
                "until" to maxOf(due.due, s.day).shift(1).toString(),
            )
        }
    val candidates =
        b.entries.filter {
            it.direction == Direction.INCOME && it.occurrence == null && !it.pending
        }
    val link = candidates.find { it.id == f["link"] }
    val a = b.account(link?.account ?: f["account"])
    val day = link?.date ?: LocalDate.parse(f["date"])
    val cross = a.currency != plan.currency
    var defer by remember { mutableStateOf(false) }
    var skip by remember { mutableStateOf(false) }
    val complete = due.completed || plan.paused
    val currency = plan.currency
    fun confirm() {
        val amount = link?.minor ?: f.amount("amount", a.currency)
        val applied = if (cross) f.amount("applied", currency) else amount
        val quote = link?.quote ?: b.pickPrice(a.currency, day, f["rate"])
        s.save(success = "到账已确认", after = { f.discard() }) {
            val updated = it.receive(due, amount, applied, a.id, day, quote, f.flag("settle"), link)
            if (
                quote != null && quote.source == "手动" && updated.quote(a.currency, day)?.date != day
            )
                updated.edit(Rate(a.currency, b.settings.base, quote))
            else updated
        }
    }
    val android = LocalAndroid.current
    val action = if (link == null) "确认到账" else "确认关联"
    val finish = if (due.paid > 0) "结清剩余差额" else "跳过本期"
    Editor(
        if (complete) "本期记录" else if (android) "核对到账" else "确认到账",
        f,
        if (android) action else "确认",
        commit = if (complete) null else ::confirm,
    ) {
        Panel {
            Line(plan.title, due.expected.toString(), plan.frequency.label, Symbol.Calendar)
            Rule()
            Line("计划金额", if (s.mask) "••••" else "${Money.text(plan.minor,currency)} $currency")
            Rule()
            Line(
                "已收 / 余款",
                if (s.mask) "••••"
                else "${Money.text(due.paid,currency)} / ${Money.text(due.remaining,currency)}",
            )
            for (e in due.payments) {
                Rule()
                Line(
                    "${e.date} · ${b.account(e.account).name}",
                    if (s.mask) "••••" else Money.text(e.minor, b.account(e.account).currency),
                    "在流水详情中可撤销或解除关联",
                )
            }
        }
        Gap()
        if (complete) {
            val decision = due.decision
            if (decision != null)
                Action("撤销本期处理", secondary = true) {
                    s.save { it.edit(remove = setOf(decision.id)) }
                }
            else Hint(if (plan.paused) "此计划已暂停。" else "本期已结清。")
        } else {
            if (link == null) {
                AmountInput(f, a.currency, label = "实际到账金额", auto = false)
                Gap()
            }
            Panel {
                if (link == null) {
                    Picker("实际收款账户", a.id, b.activeAccounts.choices()) {
                        f["account"] = it
                        f["rate"] = ""
                        f["amount"] =
                            if (b.account(it).currency == currency) due.remaining.amount(currency)
                            else ""
                    }
                    Rule()
                    DateLine("实际到账日", f["date"]) { f["date"] = it }
                } else Line("关联收入", a.label, day.toString())
                if (cross) {
                    Rule()
                    Input("抵扣 $currency", f["applied"], "原约定金额", true) { f["applied"] = it }
                }
                if (candidates.isNotEmpty()) {
                    Rule()
                    Picker(
                        "关联已有流水",
                        f["link"],
                        candidates.map { e ->
                            val code = b.account(e.account).currency
                            e.id to
                                "${e.date} · ${e.category} · ${if (s.mask) "••••" else Money.text(e.minor,code)} $code ${e.note}"
                        },
                        "新建收入",
                    ) {
                        f["link"] = it
                    }
                }
            }
            val counted =
                if (cross) Money.parse(f["applied"], currency)
                else link?.minor ?: Money.parse(f["amount"], currency)
            if (counted != null && counted < due.remaining) {
                Gap()
                Panel {
                    SwitchLine(
                        "本期差额结清",
                        f.flag("settle"),
                        "余款 ${Money.text(due.remaining-counted,currency)} $currency，关闭后可分批确认。",
                    ) {
                        f["settle"] = it.toString()
                    }
                }
            }
            if (link == null) RateInput(f, "rate", a.currency, day) else Hint("关联只抵扣本期待收，不会重复创建收入。")
            if (!android) {
                Gap()
                Action(action) {
                    try {
                        confirm()
                    } catch (e: IllegalArgumentException) {
                        s.notifyUser(e.message ?: "请核对输入")
                    }
                }
            }
            Gap()
            Panel {
                Line("延期提醒", icon = Symbol.Clock) { defer = !defer }
                if (defer) {
                    DateLine("延期至", f["until"]) { f["until"] = it }
                    TextAction("确认延期") {
                        val date = LocalDate.parse(f["until"])
                        s.save(after = { f.discard() }) {
                            require(date > due.due && date >= s.day) { "请选择更晚的日期" }
                            it.edit(Decision(key, Resolution.DEFER, date))
                        }
                    }
                }
                Rule()
                Line(finish, destructive = true, arrow = false) {
                    skip = true
                }
            }
        }
    }
    if (skip)
        Confirm(
            "结束本期待办？",
            "保留已有实收记录，不额外增加收入。",
            if (android) finish else "确认",
            false,
            { skip = false },
        ) {
            skip = false
            s.save(after = { f.discard() }) {
                it.edit(Decision(key, if (due.paid > 0) Resolution.SETTLE else Resolution.SKIP))
            }
        }
}
