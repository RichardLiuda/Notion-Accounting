package com.RichardLiu.notionaccounting

import accounting.model.*
import accounting.model.Range
import accounting.ui.categorySymbol
import accounting.ui.span
import kotlin.math.abs
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.number

internal fun GlassPage.reportScreen() {
    val b = s.current
    val span = s.span()
    val range = s.range
    val base = b.settings.base
    val entries = b.entries.filter { it.date in span }
    val pending = entries.filter { it.pending }
    val missing = entries.filter { !it.pending && b.reported(it) == null }
    val transfers = entries.filter { it.transfer }
    fun custom() = s.host.open("range", "自选期间", true)
    top("期间明细", "Bars") { s.host.open("reportList/all", "期间明细", false) }
    segment(Range.entries.map { it.label }, range.ordinal) { index ->
        val selected = Range.entries[index]
        if (selected == Range.CUSTOM) custom() else s.range = selected
    }
    if (range == Range.CUSTOM) line("自选期间", "修改", span.label, "Calendar", "blue") { custom() }
    else {
        val steps =
            if (range == Range.DAY) listOf("前一天", "今天", "后一天")
            else listOf("上${range.label}", "今天", "下${range.label}")
        segment(steps, -1) { index ->
            val candidate = if (index == 1) s.day else s.reportDate.step(range, index - 1)
            if (candidate.year in 1900..2200) s.reportDate = candidate
        }
    }
    summary(b.totals(entries), if (range == Range.CUSTOM) "期间结余" else "${span.label} · 结余")
    group {
        if (pending.isNotEmpty()) {
            line("待到账", "${pending.size} 笔", b.unreported(pending, s.mask), "Clock", "orange") {
                s.host.open("reportList/pending", "待到账", false)
            }
        }
        if (missing.isNotEmpty()) {
            line("待折算", "${missing.size} 笔", b.unreported(missing, s.mask), "Swap", "orange") {
                s.host.open("reportList/missing", "待折算", false)
            }
        }
        line("全部明细", "${entries.size} 笔", icon = "Book") {
            s.host.open("reportList/all", "期间明细", false)
        }
    }
    section("收支概览")
    val income = s.incomeChart
    segment(listOf("支出", "收入"), if (income) 1 else 0) { s.incomeChart = it == 1 }
    val tags = b.breakdown(entries, income)
    if (tags.isEmpty()) {
        hint(if (income) "这个期间还没有已折算收入。" else "这个期间还没有已折算支出。")
    } else {
        trend(span, entries, income)
        section("分类排行")
        val total = tags.sumOf { it.second }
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
        val occupied =
            b.entries
                .asSequence()
                .map { it.date }
                .filter { it.month == month.month && it.year == month.year }
                .toSet()
        group {
            dayGrid(
                month,
                if (range == Range.DAY) month else s.day.takeIf { it in span },
                occupied,
            ) {
                s.host.open("reportDay/$it", it.chineseDay(), false)
            }
        }
        hint("带圆点的日期有流水，轻点日期可查看明细。")
    }
    if (transfers.isNotEmpty() || b.accounts.any { it.currency != base }) {
        section("转账与换汇")
        val spreads = transfers.mapNotNull { b.spread(it) }
        val change = b.revaluation(span)
        group {
            line("转账", "${transfers.size} 笔", "仅手续费计入支出", "Swap") {
                s.host.open("reportList/moves", "转账明细", false)
            }
            line(
                "成交价差",
                s.display(spreads.sum(), base),
                if (spreads.size < transfers.size) "${transfers.size - spreads.size} 笔缺少估值报价"
                else "按转账时的报表报价估值",
            )
            line("重估变动", change?.let { s.display(it, base) } ?: "缺少报价", "外币估值变化不计入收支")
        }
    }
}

private fun Book.unreported(entries: List<Entry>, hidden: Boolean): String {
    if (hidden) return "金额已隐藏"
    return entries
        .groupBy { account(if (it.transfer) it.feeAccount ?: it.account else it.account).currency }
        .entries
        .joinToString(" · ") { (code, rows) ->
            "${Money.text(rows.sumOf { if (it.transfer) -it.fee else it.signed }, code)} $code"
        }
}

private fun GlassPage.trend(span: Span, rows: List<Entry>, income: Boolean) {
    val b = s.current
    val base = b.settings.base
    val monthly = span.start.daysUntil(span.end) > 61
    val size =
        if (monthly) {
            (span.end.year - span.start.year) * 12 + span.end.month.number -
                span.start.month.number + 1
        } else span.start.daysUntil(span.end) + 1
    val grouped = rows.groupBy { if (monthly) it.date.monthStart() else it.date }
    val series =
        (0 until size).map { offset ->
            val date =
                if (monthly) span.start.monthStart().monthShift(offset)
                else span.start.shift(offset)
            val totals = b.totals(grouped[date].orEmpty())
            date to if (income) totals.income else totals.expense
        }
    if (series.isEmpty()) return
    fun label(date: LocalDate): String =
        if (monthly) "${date.year}年${date.month.number}月" else date.chineseDay()
    fun details(day: LocalDate) {
        s.host.open(
            (if (monthly) "reportMonth/" else "reportDay/") + day.toString(),
            label(day),
            false,
        )
    }
    val key = "${span.start}/${span.end}/$income"
    val selected =
        series.indexOfFirst { it.first.toString() == state["selected:$key"] }.takeIf { it >= 0 }
            ?: series.indices.maxBy { abs(series[it].second) }
    val focus = series[selected]
    val tone = if (income) "green" else "blue"
    if (!s.mask && size > 1) {
        val visible = series.chunked(31)[selected / 31]
        val title = if (income) "收入趋势" else "支出趋势"
        chart(
            title,
            visible.map { (day, _) -> if (monthly) "${day.month.number}月" else "${day.day}日" },
            visible.map { it.second.toFloat() },
            tone,
        )
        if (size > visible.size)
            hint("${label(visible.first().first)} 至 ${label(visible.last().first)}，切换日期可查看其他时段。")
    }
    if (size > 1) {
        group {
            picker(
                if (monthly) "查看月份" else "查看日期",
                focus.first.toString(),
                series.map { (date, _) -> date.toString() to label(date) },
            ) {
                state["selected:$key"] = it
            }
            line(label(focus.first), s.display(focus.second, base), "查看明细", "Chart", tone) {
                details(focus.first)
            }
        }
    }
}

internal fun GlassPage.reportDetailScreen() {
    val b = s.current
    val arg = route.substringAfter('/')
    val span = s.span()
    val period = b.entries.filter { it.date in span }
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
    group {
        dateLine("开始日", f["start"]) { f["start"] = it }
        dateLine("结束日", f["end"]) { f["end"] = it }
    }
    commitButton("应用") {
        val start = LocalDate.parse(f["start"])
        val end = LocalDate.parse(f["end"])
        require(end >= start) { "结束日不能早于开始日" }
        s.customSpan = Span(start, end)
        s.range = Range.CUSTOM
        f.discard()
        s.host.close()
    }
}
