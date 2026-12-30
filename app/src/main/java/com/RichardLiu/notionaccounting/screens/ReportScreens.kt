package com.RichardLiu.notionaccounting

import accounting.model.*
import accounting.model.Range
import accounting.ui.categorySymbol
import accounting.ui.currentPeriodLabel
import accounting.ui.emptyBreakdown
import accounting.ui.span
import kotlin.math.abs
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.number

// Only derived amounts, counts, labels and dates survive a render. In particular, neither the
// period's subList (which retains every entry) nor a callback may escape into these values.
private class ReportValues(
    val totals: Totals,
    val pending: Map<String, Long>,
    val missing: Map<String, Long>,
    val expenses: List<Pair<String, Long>>,
    val incomes: List<Pair<String, Long>>,
    val trend: List<Pair<LocalDate, Totals>>,
    val occupiedDays: Set<LocalDate>,
    val exchange: ExchangeValues?,
)

private class ExchangeValues(
    val count: Int,
    val spread: Long,
    val missing: Int,
    val change: Long?,
)

// Book.entries is newest first. Search for insertion points on either side of all equal dates
// so a narrow range need not scan an entire imported ledger.
private fun Book.entriesIn(span: Span): List<Entry> {
    val first = entries.binarySearch { if (it.date > span.end) -1 else 1 }.inv()
    val end = entries.binarySearch(fromIndex = first) { if (it.date >= span.start) -1 else 1 }.inv()
    return entries.subList(first, end)
}

private fun Book.reportValues(span: Span): ReportValues {
    val rows = entriesIn(span)
    val monthly = span.start.daysUntil(span.end) > 61
    val buckets = linkedMapOf<LocalDate, MutableList<Entry>>()
    val incomes = mutableListOf<Entry>()
    val expenses = mutableListOf<Entry>()
    val pending = linkedMapOf<String, Long>()
    val missing = linkedMapOf<String, Long>()
    var transfers = 0
    var spreadTotal = 0L
    var unquoted = 0
    for (entry in rows) {
        val date = if (monthly) entry.date.monthStart() else entry.date
        buckets.getOrPut(date) { mutableListOf() }.add(entry)
        when {
            entry.pending -> addUnreported(pending, entry)
            entry.direction == Direction.INCOME -> incomes.add(entry)
            else -> expenses.add(entry)
        }
        if (entry.transfer) {
            transfers++
            val difference = spread(entry)
            if (difference == null) unquoted++ else spreadTotal += difference
        }
    }
    // The same model totals drive the headline and both directions of the trend. Only inspect
    // individual quotes again in buckets for which the model found a missing conversion.
    val byDate = buckets.mapValues { (_, entries) ->
        val totals = totals(entries)
        if (totals.missing > 0) {
            for (entry in entries)
                if (!entry.pending && reported(entry) == null) addUnreported(missing, entry)
        }
        totals
    }
    val totals =
        Totals(
            income = byDate.values.sumOf { it.income },
            expense = byDate.values.sumOf { it.expense },
            pending = byDate.values.sumOf { it.pending },
            missing = byDate.values.sumOf { it.missing },
            posted = byDate.values.sumOf { it.posted },
        )
    val exchange =
        if (transfers > 0 || accounts.any { it.currency != settings.base })
            ExchangeValues(transfers, spreadTotal, unquoted, revaluation(span))
        else null
    val expenseTags = breakdown(expenses, false)
    val incomeTags = breakdown(incomes, true)
    val trend =
        if (span.start == span.end || (expenseTags.isEmpty() && incomeTags.isEmpty())) emptyList()
        else {
            val start = if (monthly) span.start.monthStart() else span.start
            generateSequence(start) { if (monthly) it.monthShift(1) else it.shift(1) }
                .takeWhile { it <= span.end }
                .map { it to (byDate[it] ?: Totals()) }
                .toList()
        }
    val occupiedDays = if (monthly) emptySet() else byDate.keys.toSet()
    return ReportValues(
        totals, pending, missing, expenseTags, incomeTags, trend, occupiedDays, exchange,
    )
}

private fun Book.addUnreported(amounts: MutableMap<String, Long>, entry: Entry) {
    val source = if (entry.transfer) entry.feeAccount ?: entry.account else entry.account
    val code = account(source).currency
    val amount = if (entry.transfer) -entry.fee else entry.signed
    amounts[code] = amounts.getOrDefault(code, 0L) + amount
}

internal fun GlassPage.reportScreen() {
    val b = s.current
    val span = s.span()
    val range = s.range
    val base = b.settings.base
    val report = rememberBookValue("report", b, span.start, span.end) { b.reportValues(span) }
    val totals = report.totals
    fun custom() = s.host.open("range", "自选期间", true)
    segment(Range.entries.map { it.label }, range.ordinal, flags = "reportRange") { index ->
        val selected = Range.entries[index]
        if (selected == Range.CUSTOM) custom() else s.range = selected
    }
    if (range == Range.CUSTOM) line("自选期间", "修改", span.label, "Calendar", "blue") { custom() }
    else {
        val steps =
            if (range == Range.DAY) listOf("前一天", "今天", "后一天")
            else listOf("上${range.label}", range.currentPeriodLabel, "下${range.label}")
        period(span.label, steps) { index ->
            val candidate = if (index == 1) s.day else s.reportDate.step(range, index - 1)
            if (candidate.year in 1900..2200) s.reportDate = candidate
        }
    }
    summary(totals, if (totals.missing > 0) "已折算结余" else "期间结余", showExclusions = false)
    group {
        if (totals.pending > 0) {
            line("待到账", "${totals.pending} 笔", report.pending.unreported(s.mask), "Clock", "orange") {
                s.host.open("reportList/pending", "待到账", false)
            }
        }
        if (totals.missing > 0) {
            line("待折算", "${totals.missing} 笔", report.missing.unreported(s.mask), "Swap", "orange") {
                s.host.open("reportList/missing", "待折算", false)
            }
        }
        line("全部明细", "${totals.posted + totals.pending} 笔", icon = "Book") {
            s.host.open("reportList/all", "期间明细", false)
        }
    }
    val income = s.incomeChart
    segment(listOf("支出", "收入"), if (income) 1 else 0) { s.incomeChart = it == 1 }
    val tags = if (income) report.incomes else report.expenses
    if (tags.isEmpty()) {
        hint(totals.emptyBreakdown(income))
    } else {
        trend(span, report.trend, income)
        section("分类排行")
        val total = if (income) totals.income else totals.expense
        paged(tags, "rank:$income") { rows ->
            group {
                for ((tag, value) in rows) {
                    val share =
                        if (total > 0L && !s.mask)
                            "占比 ${(value.toDouble() / total * 1000).toLong() / 10.0}%"
                        else ""
                    line(
                        tag,
                        s.display(value, base),
                        share,
                        categorySymbol(tag).name,
                        if (income) "green" else "blue",
                        entryIcon = true,
                    ) {
                        s.host.open("reportTag/$tag", tag, false)
                    }
                }
            }
        }
    }
    if (range == Range.MONTH || range == Range.DAY) {
        section("收支日历")
        val month = s.reportDate
        val first = month.monthStart()
        val occupied =
            rememberBookValue("reportCalendar", b, first) {
                // A monthly report already has one bucket per occupied day, including pending
                // entries. A single-day report still needs all the dots for the surrounding month.
                if (range == Range.MONTH) report.occupiedDays
                else b.entriesIn(Span(first, month.monthEnd())).mapTo(mutableSetOf()) { it.date }
            }
        group {
            dayGrid(
                month,
                if (range == Range.DAY) month else s.day.takeIf { it in span },
                occupied,
            ) {
                s.host.open("reportDay/$it", it.chineseDay(), false)
            }
        }
    }
    report.exchange?.let { exchange ->
        section("转账与换汇")
        group {
            line("转账", "${exchange.count} 笔", "仅手续费计入支出", "Swap") {
                s.host.open("reportList/moves", "转账明细", false)
            }
            line(
                "成交价差",
                s.display(exchange.spread, base),
                if (exchange.missing > 0) "${exchange.missing} 笔缺少估值报价"
                else "按转账时的报表报价估值",
            )
            line("重估变动", exchange.change?.let { s.display(it, base) } ?: "缺少报价", "外币估值变化不计入收支")
        }
    }
}

private fun Map<String, Long>.unreported(hidden: Boolean): String {
    if (hidden) return "金额已隐藏"
    return entries.joinToString(" · ") { (code, amount) -> "${Money.text(amount, code)} $code" }
}

private fun GlassPage.trend(span: Span, series: List<Pair<LocalDate, Totals>>, income: Boolean) {
    if (series.size < 2) return
    val base = s.current.settings.base
    val monthly = span.start.daysUntil(span.end) > 61
    fun amount(totals: Totals) = if (income) totals.income else totals.expense
    fun label(date: LocalDate): String =
        if (monthly) "${date.year}年${date.month.number}月" else date.chineseDay()
    fun details(day: LocalDate) {
        s.host.open(
            (if (monthly) "reportMonth/" else "reportDay/") + day.toString(),
            label(day),
            false,
        )
    }
    // Remember the last selection on each side without growing a map of visited periods.
    val key = "reportSelection:$income"
    val period = "${span.start}/${span.end}"
    val selection = state[key]?.takeIf { state["$key:period"] == period }
    val selected =
        selection?.let { day -> series.indexOfFirst { it.first.toString() == day }.takeIf { it >= 0 } }
            ?: series.indices.maxBy { abs(amount(series[it].second)) }
    val focus = series[selected]
    val tone = if (income) "green" else "blue"
    if (!s.mask) {
        val start = selected / 31 * 31
        val visible = series.subList(start, minOf(start + 31, series.size))
        val title = if (income) "收入趋势" else "支出趋势"
        chart(
            title,
            visible.map { (day, _) -> if (monthly) "${day.month.number}月" else "${day.day}日" },
            visible.map { Money.text(amount(it.second), base, grouped = false) },
            tone,
        )
        if (series.size > visible.size)
            hint("${label(visible.first().first)} 至 ${label(visible.last().first)}，切换日期可查看其他时段。")
    }
    group {
        picker(
            if (monthly) "查看月份" else "查看日期",
            focus.first.toString(),
            series.map { (date, _) -> date.toString() to label(date) },
        ) {
            state["$key:period"] = period
            state[key] = it
        }
        val periodLabel = if (monthly) "当月" else "当日"
        val direction = if (income) "收入" else "支出"
        line(
            "$periodLabel$direction",
            s.display(amount(focus.second), base),
            icon = "Chart",
            tone = tone,
            entryIcon = true,
        ) {
            details(focus.first)
        }
    }
}

internal fun GlassPage.reportDetailScreen() {
    val b = s.current
    val arg = route.substringAfter('/')
    val span = s.span()
    val period = b.entriesIn(span)
    val entries =
        when (route.substringBefore('/')) {
            "reportDay" -> b.entries.filter { it.date.toString() == arg }
            "reportMonth" -> period.filter { it.date.monthStart().toString() == arg }
            "reportTag" ->
                period.filter { e ->
                    !e.pending &&
                        (e.direction == Direction.INCOME) == s.incomeChart &&
                        (if (e.transfer) "手续费" else e.category) == arg &&
                        b.reported(e)?.let { it != 0L } == true
                }
            else ->
                when (arg) {
                    "moves" -> period.filter { it.transfer }
                    "pending" -> period.filter { it.pending }
                    "missing" -> period.filter { !it.pending && b.reported(it) == null }
                    else -> period
                }
        }
    summary(b.totals(entries), "结余")
    if (entries.isEmpty()) hint("这个期间没有流水。") else transactionList(entries)
}

internal fun GlassPage.rangeScreen() {
    val f = newDraft {
        val span = s.span()
        mapOf("start" to span.start.toString(), "end" to span.end.toString())
    }
    val start = LocalDate.parse(f["start"])
    val end = LocalDate.parse(f["end"])
    val editingEnd = state["edge"] == "end"
    val active = if (editingEnd) end else start
    val month = state["month"]?.let { LocalDate.parse(it) } ?: active.monthStart()
    val wheels = state["picker"] == "wheels"
    val today = s.day
    val monday = s.current.settings.weekStartsMonday
    fun browse(date: LocalDate) {
        if (date.year in 1900..2200) state["month"] = date.monthStart().toString()
    }
    fun edit(last: Boolean, date: LocalDate) {
        state["edge"] = if (last) "end" else "start"
        state.remove("picker")
        browse(date)
    }
    fun shortDate(date: LocalDate) =
        if (start.year == end.year) date.chineseDay()
        else "${date.year}/${date.month.number}/${date.day}"
    segment(
        listOf("开始日  ${shortDate(start)}", "结束日  ${shortDate(end)}"),
        if (editingEnd) 1 else 0,
        flags = "dates",
    ) { index ->
        edit(index == 1, if (index == 1) end else start)
    }
    dateRange(month, today, monday, start, end, wheels) { command ->
        // A flick can finish while the picker is closing. Only an explicit day or
        // shortcut edits the draft. Paging through months never changes the report.
        when {
            command == "toggle" -> state["picker"] = if (wheels) "calendar" else "wheels"
            command == "previous" -> browse(month.monthShift(-1))
            command == "next" -> browse(month.monthShift(1))
            command.startsWith("year:") && wheels -> {
                val year = command.substringAfter(':').toIntOrNull() ?: return@dateRange
                if (year in 1900..2200) browse(LocalDate(year, month.month, 1))
            }
            command.startsWith("month:") && wheels -> {
                val number = command.substringAfter(':').toIntOrNull() ?: return@dateRange
                if (number in 1..12) browse(LocalDate(month.year, number, 1))
            }
            command.startsWith("day:") && !wheels -> {
                val picked =
                    runCatching { LocalDate.parse(command.substringAfter(':')) }.getOrNull()
                        ?: return@dateRange
                if (picked.monthStart() != month) return@dateRange
                f[if (editingEnd) "end" else "start"] = picked.toString()
                // Stay on the month the user just chose, even when the previous
                // end date belongs to a different month.
                if (!editingEnd) edit(true, picked)
            }
            command in listOf("yesterday", "today", "seven", "thirty") -> {
                val last = if (command == "yesterday") today.shift(-1) else today
                val first =
                    when (command) {
                        "seven" -> last.shift(-6)
                        "thirty" -> last.shift(-29)
                        else -> last
                    }
                f.patch("start" to first.toString(), "end" to last.toString())
                edit(true, last)
            }
        }
    }
    if (wheels) {
        commitButton("选择日期") { state.remove("picker") }
        return
    }
    val valid = end >= start
    if (!valid) hint("结束日不能早于开始日", "orange")
    commitButton("应用日期范围", enabled = valid) {
        require(valid) { "结束日不能早于开始日" }
        s.customSpan = Span(start, end)
        s.range = Range.CUSTOM
        f.discard()
        s.host.close()
    }
}
