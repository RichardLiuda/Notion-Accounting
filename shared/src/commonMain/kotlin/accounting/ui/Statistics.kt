package accounting.ui

import accounting.model.*
import accounting.model.Range
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlin.math.*
import kotlinx.datetime.*

fun LedgerSession.span() = period(reportDate, range, current.settings.weekStartsMonday, customSpan)

val Range.currentPeriodLabel: String
    get() =
        when (this) {
            Range.DAY -> "今天"
            Range.WEEK -> "本周"
            Range.MONTH -> "本月"
            Range.YEAR -> "今年"
            Range.CUSTOM -> "自选期间"
        }

fun Totals.emptyBreakdown(income: Boolean): String {
    val direction = if (income) "收入" else "支出"
    return if (missing > 0 || (income && pending > 0)) "本期暂无已计入的$direction" else "本期暂无$direction"
}

@Composable
fun StatisticsPage() {
    val s = app
    val android = LocalAndroid.current
    val b = s.current
    val span = s.span()
    val type = s.range
    val base = b.settings.base
    val rows = remember(b, span) { b.entries.filter { it.date in span } }
    val totals = remember(b, span) { b.totals(rows) }
    val stats = remember(b, span, s.incomeChart) { b.breakdown(rows, s.incomeChart) }
    val pending = rows.filter { it.pending }
    val missing = rows.filter { !it.pending && b.reported(it) == null }
    val transfers = rows.filter { it.transfer }
    val spreads = transfers.mapNotNull { b.spread(it) }
    ScreenList(true) {
        item {
            Segment(Range.entries.map { it.label }, type.ordinal) { index ->
                if (Range.entries[index] == Range.CUSTOM) s.host.open("range", "自选期间", true)
                else s.range = Range.entries[index]
            }
            Gap(12)
            if (type == Range.CUSTOM) {
                Panel {
                    Line(span.label, "修改", valueColor = palette.blue) {
                        s.host.open("range", "自选期间", true)
                    }
                }
                Gap()
            } else
                WindowHeader(
                    span.label,
                    previous = { s.reportDate = s.reportDate.step(type, -1) },
                    next = { s.reportDate = s.reportDate.step(type, 1) },
                    reset = { s.reportDate = s.day },
                ) {
                    TextAction(if (android) type.currentPeriodLabel else "今天") {
                        s.reportDate = s.day
                    }
                }
            TotalsCard(totals, "期间结余", showExclusions = !android)
            if (android || pending.isNotEmpty() || missing.isNotEmpty()) {
                Gap()
                Panel {
                    if (pending.isNotEmpty())
                        Line(
                            "待到账",
                            "${pending.size} 笔",
                            detail = b.unreported(pending, s.mask),
                            icon = Symbol.Clock,
                            accent = palette.orange,
                        ) {
                            s.host.open("reportList/pending", "待到账", false)
                        }
                    if (android && pending.isNotEmpty()) Rule(58)
                    if (missing.isNotEmpty())
                        Line(
                            "待折算",
                            "${missing.size} 笔",
                            detail = b.unreported(missing, s.mask),
                            icon = Symbol.Swap,
                            accent = palette.orange,
                        ) {
                            s.host.open("reportList/missing", "待折算", false)
                        }
                    if (android) {
                        if (missing.isNotEmpty()) Rule(58)
                        Line(
                            "全部明细",
                            "${rows.size} 笔",
                            icon = Symbol.Book,
                            accent = palette.violet,
                        ) {
                            s.host.open("reportList/all", "期间明细", false)
                        }
                    }
                }
            }
            if (android) {
                Gap(14)
                Segment(listOf("支出", "收入"), if (s.incomeChart) 1 else 0) {
                    s.incomeChart = it == 1
                }
                Gap(14)
            } else Section("收支概览", "全部明细") { s.host.open("reportList/all", "期间明细", false) }
            if (android && stats.isEmpty()) {
                Hint(totals.emptyBreakdown(s.incomeChart))
                return@item
            }
            Panel {
                Column(Modifier.fillMaxWidth().padding(15.dp)) {
                    if (!android) {
                        Segment(listOf("收入", "支出"), if (s.incomeChart) 0 else 1) {
                            s.incomeChart = it == 0
                        }
                        Gap(16)
                    }
                    if (stats.isEmpty()) {
                        Hint(if (s.incomeChart) "这个期间还没有已折算收入。" else "这个期间还没有已折算支出。")
                    } else {
                        Trend(span, rows, s.incomeChart)
                        Gap(10)
                        val max = stats.maxOf { abs(it.second) }.coerceAtLeast(1)
                        stats.forEach { (label, value) ->
                            val color = if (s.incomeChart) palette.green else palette.blue
                            Row(
                                Modifier.fillMaxWidth()
                                    .heightIn(min = 62.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(role = Role.Button) {
                                        s.host.open("reportTag/$label", label, false)
                                    }
                                    .padding(vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (android) EntryIcon(categorySymbol(label))
                                else Badge(categorySymbol(label), color, 36)
                                Space()
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Label(
                                            label,
                                            15,
                                            weight = medium,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Label(
                                            if (s.mask) "••••••" else Money.text(value, base),
                                            16,
                                            weight = semi,
                                            numeric = true,
                                        )
                                    }
                                    Gap(7)
                                    Box(
                                        Modifier.fillMaxWidth()
                                            .height(6.dp)
                                            .clip(CircleShape)
                                            .background(palette.inset)
                                    ) {
                                        Box(
                                            Modifier.fillMaxWidth(abs(value).toFloat() / max)
                                                .fillMaxHeight()
                                                .background(color, CircleShape)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (type == Range.MONTH || type == Range.DAY)
            item {
                Section("收支日历")
                Panel {
                    Column(Modifier.padding(12.dp)) {
                        CalendarGrid(
                            s.reportDate,
                            if (type == Range.DAY) s.reportDate else null,
                            b.entries.groupBy { it.date },
                        ) {
                            s.host.open("reportDay/$it", it.chineseDay(), false)
                        }
                    }
                }
            }
        if (transfers.isNotEmpty() || b.accounts.any { it.currency != base })
            item {
                val revaluation = remember(span, b) { b.revaluation(span) }
                Section("转账与换汇")
                Panel {
                    Line("转账", "${transfers.size} 笔", "仅手续费计入支出") {
                        s.host.open("reportList/moves", "转账明细", false)
                    }
                    Rule()
                    Line(
                        "成交价差",
                        if (s.mask) "••••••" else "${Money.text(spreads.sum(),base)} $base",
                        if (spreads.size < transfers.size) "${transfers.size-spreads.size} 笔缺少估值报价"
                        else "按转账时的报表报价估值",
                    )
                    Rule()
                    Line(
                        "重估变动",
                        if (s.mask) "••••••"
                        else revaluation?.let { "${Money.text(it,base)} $base" } ?: "缺少报价",
                        "外币余额因报价变化产生的差额，不计入收支",
                    )
                }
            }
        if (rows.isEmpty() && !android)
            item {
                Gap()
                Hint("试试其他期间，或轻点右上角的加号记一笔。")
            }
    }
}

private fun Book.unreported(rows: List<Entry>, mask: Boolean): String {
    if (mask) return "金额已隐藏"
    return rows
        .groupBy { account(if (it.transfer) it.feeAccount!! else it.account).currency }
        .entries
        .joinToString(" · ") { (currency, list) ->
            val amount = list.sumOf { if (it.transfer) -it.fee else it.signed }
            "${Money.text(amount,currency)} $currency"
        }
}

@Composable
private fun Trend(span: Span, rows: List<Entry>, income: Boolean) {
    val s = app
    val b = s.current
    val color = if (income) palette.green else palette.blue
    val monthly = span.start.daysUntil(span.end) > 61
    val steps =
        if (monthly)
            (span.end.year - span.start.year) * 12 + span.end.month.number -
                span.start.month.number + 1
        else span.start.daysUntil(span.end) + 1
    val series =
        remember(rows, span, monthly, income) {
            val grouped = rows.groupBy { if (monthly) it.date.monthStart() else it.date }
            (0 until steps).map { i ->
                val date =
                    if (monthly) span.start.monthStart().monthShift(i) else span.start.shift(i)
                val totals = b.totals(grouped[date].orEmpty())
                date to if (income) totals.income else totals.expense
            }
        }
    val max = series.maxOf { it.second.absoluteValue }.coerceAtLeast(1)
    var highlight by
        remember(span, income) { mutableStateOf(series.maxBy { it.second.absoluteValue }) }
    val label =
        if (monthly) "${highlight.first.year}年${highlight.first.month.number}月"
        else highlight.first.chineseDay()
    fun details(date: LocalDate) {
        val t = if (monthly) "${date.year}年${date.month.number}月" else date.chineseDay()
        s.host.open((if (monthly) "reportMonth/" else "reportDay/") + date.toString(), t, false)
    }
    val android = LocalAndroid.current
    val detailLabel = if (android && monthly) "查看选中月份的明细" else "查看选中日期的明细"
    Row(
        Modifier.fillMaxWidth()
            .then(
                if (android)
                    Modifier.heightIn(min = 48.dp).clickable(
                        role = Role.Button,
                        onClickLabel = detailLabel,
                    ) {
                        details(highlight.first)
                    }
                else Modifier
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Label(label, 15, palette.secondary, modifier = Modifier.weight(1f))
        Label(
            if (s.mask) "••••••" else Money.text(highlight.second, b.settings.base),
            17,
            color,
            semi,
            numeric = true,
        )
        if (android) {
            Space(8)
            IconLine(Symbol.Right, palette.secondary, 16, 2f)
        } else Round(Symbol.Right, detailLabel, size = 17) { details(highlight.first) }
    }
    if (steps > 1 && !s.mask) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val width = (maxWidth.value / steps).coerceIn(7f, 52f)
            val scroll = rememberScrollState()
            Row(
                Modifier.fillMaxWidth().horizontalScroll(scroll).height(105.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.Bottom,
            ) {
                series.forEach { pair ->
                    val date = pair.first
                    val amount = pair.second
                    val fraction = abs(amount).toFloat() / max
                    Box(
                        Modifier.width(width.dp)
                            .fillMaxHeight()
                            .clickable(role = Role.Button) {
                                if (highlight == pair) details(date) else highlight = pair
                            }
                            .semantics {
                                contentDescription =
                                    "$date，${Money.text(amount,b.settings.base)} ${b.settings.base}"
                            },
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        Box(
                            Modifier.width(min(21f, width * .59f).dp)
                                .height((fraction * 99 + 3).dp)
                                .background(
                                    when {
                                        amount == 0L -> palette.inset
                                        pair == highlight -> color
                                        else -> color.copy(.42f)
                                    },
                                    CircleShape,
                                )
                        )
                    }
                }
            }
        }
        Gap(6)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Label(span.start.chineseDay(), 12, palette.secondary)
            Label(if (monthly) "按月" else "按日", 12, palette.secondary)
            Label(span.end.chineseDay(), 12, palette.secondary)
        }
    }
}

@Composable
fun ReportDetails(route: String) {
    val s = app
    val b = s.current
    val token = route.substringAfter('/')
    val range = s.span()
    val period = b.entries.filter { it.date in range }
    val rows =
        when (route.substringBefore('/')) {
            "reportDay" -> b.entries.filter { it.date.toString() == token }
            "reportMonth" -> period.filter { it.date.monthStart().toString() == token }
            "reportTag" ->
                period.filter { e ->
                    !e.pending &&
                        (e.direction == Direction.INCOME) == s.incomeChart &&
                        (if (e.transfer) "手续费" else e.category) == token &&
                        b.reported(e)?.let { it != 0L } == true
                }
            else ->
                when (token) {
                    "moves" -> period.filter { it.transfer }
                    "pending" -> period.filter { it.pending }
                    "missing" -> period.filter { !it.pending && b.reported(it) == null }
                    else -> period
                }
        }
    ScreenList {
        item { TotalsCard(b.totals(rows), "结余") }
        if (rows.isEmpty())
            item {
                Gap()
                Empty(Symbol.Calendar, "没有流水", "该日期没有记账记录。")
            }
        transactions(rows, s, b)
    }
}

@Composable
fun RangeSheet() {
    val s = app
    val f =
        form("range") {
            mapOf("start" to s.span().start.toString(), "end" to s.span().end.toString())
        }
    Editor(
        "自选期间",
        f,
        if (LocalAndroid.current) "应用日期范围" else "应用",
        commit = {
            val a = LocalDate.parse(f["start"])
            val b = LocalDate.parse(f["end"])
            require(b >= a) { "结束日不能早于开始日" }
            s.customSpan = Span(a, b)
            s.range = Range.CUSTOM
            f.discard()
            s.host.close()
        },
    ) {
        Panel {
            DateLine("开始日", f["start"]) { f["start"] = it }
            Rule()
            DateLine("结束日", f["end"]) { f["end"] = it }
        }
    }
}
