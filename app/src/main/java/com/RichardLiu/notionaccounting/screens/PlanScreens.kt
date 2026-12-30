package com.RichardLiu.notionaccounting

import accounting.model.*
import accounting.ui.choices
import accounting.ui.codes
import accounting.ui.occurrence
import accounting.ui.options
import accounting.ui.pickPrice
import kotlinx.datetime.LocalDate

internal fun GlassPage.plansScreen() {
    val b = s.current
    val tab = state["plansTab"]?.toIntOrNull() ?: 0
    val all = b.occurrences(s.day.monthShift(12), includePaused = true)
    segment(listOf("待到账", "计划管理", "历史"), tab) { state["plansTab"] = it.toString() }
    if (tab != 2) {
        action("添加周期收入", icon = "Plus") { s.host.open("newPlan", "周期收入", true) }
    }
    when (tab) {
        0 -> {
            val open = all.filter { !it.completed && !it.plan.paused }
            val pending = b.entries.filter { it.pending }
            if (open.isEmpty() && pending.isEmpty()) {
                hint("可为工资等收入设置到账计划，确认实收后才会记入余额。")
            }
            if (pending.isNotEmpty()) {
                section("单次收入")
                paged(pending, "pending") { rows ->
                    group {
                        for (entry in rows) {
                            val account = b.account(entry.account)
                            line(
                                entry.category,
                                s.display(entry.minor, account.currency),
                                "${entry.date} · ${account.name}",
                                "Clock",
                                "orange",
                            ) {
                                s.host.open("post/${entry.id}", "确认到账", true)
                            }
                        }
                    }
                }
            }
            for ((label, items) in
                listOf(
                    "已逾期" to open.filter { it.due < s.day },
                    "今天" to open.filter { it.due == s.day },
                    "未来一年" to open.filter { it.due > s.day },
                )) {
                if (items.isNotEmpty()) {
                    section(label)
                    scheduleRows(label, items)
                }
            }
        }
        1 -> {
            section("周期收入")
            if (b.plans.isEmpty()) hint("可以为每个收入来源独立设置日期、金额和收款账户。")
            paged(b.plans, "planList") { plans ->
                for (plan in plans) {
                    val ended = plan.end?.let { it < s.day } == true
                    val status =
                        if (plan.paused) "已暂停" else if (ended) "已结束" else plan.frequency.label
                    group {
                        line(
                            plan.title,
                            status,
                            "${plan.start} 起 · ${s.display(plan.minor, plan.currency)}",
                            "Repeat",
                            "violet",
                        ) {
                            s.host.open("plan/${plan.id}", "编辑计划", true)
                        }
                        toggle("启用计划", !plan.paused, enabled = !s.saving) { enabled ->
                            s.save(close = false) {
                                require(it.documents[plan.id]?.effective == plan) { "计划已改变，请重新打开" }
                                it.edit(plan.copy(paused = !enabled))
                            }
                        }
                    }
                }
            }
        }
        2 -> {
            val history =
                all.filter { it.completed || it.paid > 0 }.sortedByDescending { it.expected }
            if (history.isEmpty()) hint("实收、跳过和差额结清的期次都会在这里显示。")
            scheduleRows("history", history)
        }
    }
}

private fun GlassPage.scheduleRows(name: String, items: List<Occurrence>) {
    paged(items, name) { rows ->
        group {
            for (due in rows) {
                val plan = due.plan
                val status =
                    when {
                        due.decision?.action == Resolution.SKIP -> "已跳过"
                        due.completed -> "已结清"
                        due.paid > 0 -> "部分到账"
                        due.due != due.expected -> "已延期"
                        else -> "待确认"
                    }
                val amount = if (due.completed) due.paid else due.remaining
                val tone =
                    if (due.completed) "green" else if (due.due < s.day) "orange" else "normal"
                line(
                    plan.title,
                    s.display(amount, plan.currency),
                    "${due.due} · $status",
                    if (due.completed) "Check" else "Calendar",
                    tone,
                ) {
                    s.host.open("receive/${due.key}", if (due.completed) "本期记录" else "核对到账", true)
                }
            }
        }
    }
}

internal fun GlassPage.planEditorScreen(id: String) {
    val b = s.current
    val old =
        if (id.isEmpty()) null
        else {
            val current = b.plans.find { it.id == id } ?: return unavailable()
            remember("plan") { current }
        }
    val last = old?.let { b.lastProcessed(it) }
    val f = newDraft {
        val start =
            when {
                old == null -> s.day
                last == null -> old.start
                else ->
                    old.dates(s.day.monthShift(36)).firstOrNull { it >= s.day && it > last }
                        ?: maxOf(s.day, last.shift(1))
            }
        mapOf(
            "id" to (old?.id ?: newId()),
            "name" to (old?.title ?: "每月工资"),
            "account" to (old?.account ?: b.activeAccounts.first().id),
            "currency" to (old?.currency ?: b.activeAccounts.first().currency),
            "amount" to old?.let { it.minor.amount(it.currency) }.orEmpty(),
            "frequency" to (old?.frequency ?: Frequency.MONTHLY).name,
            "start" to start.toString(),
            "end" to old?.end?.toString().orEmpty(),
            "tag" to (old?.category ?: b.settings.incomeTags.first()),
            "notify" to (old?.reminder ?: s.reminders).toString(),
            "hour" to (old?.reminderHour ?: 9).toString(),
        )
    }
    val code = f["currency"]
    if (last != null) hint("修改仅对生效日起的新期次有效，原计划保留已处理的期次。")
    group {
        input("每期预计金额", f["amount"], code, "decimal") { f["amount"] = it }
        input("计划名称", f["name"], "例如 每月工资") { f["name"] = it }
        val accounts = b.accounts.filter { !it.hidden || it.id == old?.account }
        picker("收款账户", f["account"], accounts.choices()) {
            if (it != f["account"]) f.patch("account" to it, "currency" to b.account(it).currency)
        }
        picker("计划币种", code, codes) { f["currency"] = it }
        picker("收入分类", f["tag"], (b.settings.incomeTags + f["tag"]).distinct().options()) {
            f["tag"] = it
        }
    }
    section("周期")
    group {
        picker("频率", f["frequency"], Frequency.entries.map { it.name to it.label }) {
            f["frequency"] = it
        }
        dateLine(if (last != null) "生效日" else "开始日", f["start"]) { f["start"] = it }
        dateLine("结束日", f["end"], "长期") { f["end"] = it }
    }
    hint("短月使用月末日，之后按原日期继续。计划时区为 ${b.settings.zone}。")
    group {
        toggle("到期提醒", f.flag("notify"), "通知不显示金额") { f["notify"] = it.toString() }
        if (f.flag("notify")) {
            picker(
                "提醒时间",
                f["hour"],
                (0..23).map { it.toString() to it.toString().padStart(2, '0') + ":00" },
            ) {
                f["hour"] = it
            }
        }
    }
    commitButton(if (old == null) "创建收入计划" else "保存计划") {
        val plan =
            Plan(
                id = f["id"],
                title = f["name"].trim(),
                start = LocalDate.parse(f["start"]),
                frequency = Frequency.valueOf(f["frequency"]),
                minor = f.amount("amount", code),
                currency = code,
                account = f["account"],
                category = f["tag"],
                end = f["end"].takeIf { it.isNotBlank() }?.let { LocalDate.parse(it) },
                paused = old?.paused ?: false,
                reminder = f.flag("notify"),
                reminderHour = f["hour"].toInt(),
            )
        require(plan.title.isNotBlank()) { "请输入计划名称" }
        s.save(
            success = if (plan.paused) "计划已保存，仍处于暂停状态" else "已保存计划，到期后请确认到账",
            after = {
                f.discard()
                if (!s.demo && !plan.paused && plan.reminder && !s.reminders) s.setAlerts(true)
            },
        ) { book ->
            require(book.documents[plan.id]?.effective == old) { "计划已改变，请重新打开" }
            require(!book.account(plan.account).hidden || plan.account == old?.account) {
                "收款账户已被停用"
            }
            if (old == null) book.edit(plan) else book.revise(old, plan, plan.start)
        }
    }
}

private fun GlassPage.receiptOverview(due: Occurrence) {
    val plan = due.plan
    val b = s.current
    hero(
        plan.title,
        s.display(plan.minor, plan.currency),
        "${plan.frequency.label} · 应收 ${due.expected}",
    )
    group {
        line("已收", s.display(due.paid, plan.currency), tone = "green")
        line(if (due.completed) "未收差额" else "余款", s.display(due.remaining, plan.currency))
        for (entry in due.payments) {
            val account = b.account(entry.account)
            line(
                "${entry.date} · ${account.name}",
                s.display(entry.minor, account.currency),
                "在流水详情中可撤销或解除关联",
            )
        }
    }
}

internal fun GlassPage.receiptScreen(key: String) {
    val b = s.current
    val live = b.occurrence(key) ?: return unavailable("当前期次已变化，请重新打开。")
    val due = remember("receipt") { live }
    if (due != live) return unavailable("当前期次已有更新，请重新打开后核对余款。")
    val plan = due.plan
    val currency = plan.currency
    receiptOverview(due)
    val decision = due.decision
    if (due.completed || plan.paused) {
        if (decision != null) {
            action("撤销本期处理", "secondary") {
                s.save {
                    require(it.occurrence(key) == due) { "本期已有变化，请重新核对" }
                    it.edit(remove = setOf(decision.id))
                }
            }
        } else hint(if (plan.paused) "此计划已暂停。" else "本期已结清。")
        return
    }
    val f = newDraft {
        val account = b.account(plan.account)
        mapOf(
            "account" to account.id,
            "date" to s.day.toString(),
            "applied" to due.remaining.amount(currency),
            "amount" to if (account.currency == currency) due.remaining.amount(currency) else "",
            "until" to maxOf(due.due, s.day).shift(1).toString(),
        )
    }
    val candidates =
        b.entries.filter {
            it.direction == Direction.INCOME && it.occurrence == null && !it.pending
        }
    val link = candidates.firstOrNull { it.id == f["link"] }
    val account =
        b.accounts.find { it.id == (link?.account ?: f["account"]) } ?: return unavailable()
    val day = link?.date ?: LocalDate.parse(f["date"])
    val cross = account.currency != currency
    val counted =
        if (cross) Money.parse(f["applied"], currency)
        else link?.minor ?: Money.parse(f["amount"], currency)
    section("实收")
    group {
        if (candidates.isNotEmpty() || f["link"].isNotEmpty()) {
            val options =
                listOf("" to "新建收入") +
                    candidates.map { entry ->
                        val code = b.account(entry.account).currency
                        entry.id to
                            "${entry.date} · ${entry.category} · ${s.display(entry.minor, code)} ${entry.note}"
                    }
            picker("关联已有流水", f["link"], options) { f["link"] = it }
        }
        if (link == null) {
            input("实际到账金额", f["amount"], account.currency, "decimal") { f["amount"] = it }
            val accounts = b.accounts.filter { !it.hidden || it.id == plan.account }
            picker("实际收款账户", account.id, accounts.choices()) {
                if (it != account.id)
                    f.patch(
                        "account" to it,
                        "rate" to "",
                        "amount" to
                            if (b.account(it).currency == currency) due.remaining.amount(currency)
                            else "",
                    )
            }
            dateLine("实际到账日", f["date"]) { f["date"] = it }
        } else line("关联收入", account.label, day.toString())
        if (cross) input("抵扣 $currency", f["applied"], "原约定金额", "decimal") { f["applied"] = it }
        if (counted != null && counted < due.remaining) {
            toggle(
                "本期差额结清",
                f.flag("settle"),
                "余款 ${s.display(due.remaining - counted, currency)}，关闭后可分批确认。",
            ) {
                f["settle"] = it.toString()
            }
        }
    }
    if (link == null && f["link"].isNotEmpty()) {
        hint("原流水已变动，请重新选择关联流水或新建收入。", "orange")
    } else if (link == null) rateInput(f, "rate", account.currency, day)
    else hint("关联只抵扣本期待收，不会重复创建收入。")
    section("其他处理")
    group {
        line("延期提醒", due.due.toString(), icon = "Clock") {
            state["defer"] = (state["defer"] != "true").toString()
        }
        if (state["defer"] == "true") {
            dateLine("延期至", f["until"]) { f["until"] = it }
            line("确认延期", icon = "Check", tone = "blue", plain = true) {
                val date = LocalDate.parse(f["until"])
                require(date > due.due && date >= s.day) { "请选择更晚的日期" }
                s.save(success = "已延期至 $date", after = f::discard) {
                    require(it.occurrence(key) == due) { "本期已有变化，请重新核对" }
                    it.edit(Decision(key, Resolution.DEFER, date))
                }
            }
        }
        line(if (due.paid > 0) "结清剩余差额" else "跳过本期", tone = "danger", plain = true) {
            confirm(
                "结束本期待办？",
                "已有收入会保留，未到账部分不会计入收支。",
                if (due.paid > 0) "结清剩余差额" else "跳过本期",
            ) {
                s.save(after = f::discard) {
                    require(it.occurrence(key) == due) { "本期已有变化，请重新核对" }
                    it.edit(Decision(key, if (due.paid > 0) Resolution.SETTLE else Resolution.SKIP))
                }
            }
        }
    }
    commitButton(
        if (link == null) "确认到账" else "确认关联",
        enabled = link != null || f["link"].isEmpty(),
    ) {
        val amount = link?.minor ?: f.amount("amount", account.currency)
        val applied = if (cross) f.amount("applied", currency) else amount
        val quote = if (link != null) link.quote else b.pickPrice(account.currency, day, f["rate"])
        s.save(success = "到账已确认", after = f::discard) { book ->
            require(book.account(account.id).currency == account.currency) { "收款账户币种已变动" }
            val next =
                book.receive(due, amount, applied, account.id, day, quote, f.flag("settle"), link)
            if (
                link == null &&
                    quote != null &&
                    quote.source == "手动" &&
                    next.quote(account.currency, day)?.date != day
            )
                next.edit(Rate(account.currency, b.settings.base, quote))
            else next
        }
    }
}
