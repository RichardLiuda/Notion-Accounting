package com.RichardLiu.notionaccounting

import accounting.model.*
import accounting.ui.categorySymbol
import accounting.ui.choices
import accounting.ui.entrySyncStatus
import accounting.ui.needsOriginalChoice
import accounting.ui.options
import accounting.ui.originalSummary
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.lang.ref.WeakReference
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number

/** Each screen keeps one result per key, never an old ledger or the calculation closure. */
private class BookValue<T : Any> {
    var source: WeakReference<Book>? = null
    var date: LocalDate? = null
    var endDate: LocalDate? = null
    var value: T? = null
}

internal fun <T : Any> GlassPage.rememberBookValue(
    key: String,
    book: Book,
    date: LocalDate? = null,
    endDate: LocalDate? = null,
    calculate: () -> T,
): T {
    val cached = remember("bookValue:$key") { BookValue<T>() }
    if (cached.source?.get() === book && cached.date == date && cached.endDate == endDate)
        return requireNotNull(cached.value)
    val result = calculate()
    cached.source = WeakReference(book)
    cached.date = date
    cached.endDate = endDate
    cached.value = result
    return result
}

// Like the scroll position, these preferences belong to this book's records tab.
// Clearing the search or moving to a different month only resets pagination.
private class RecordDisplay {
    var oldestFirst by mutableStateOf(false)
    var grouped by mutableStateOf(true)
}

private val recordTypes = listOf("全部") + Direction.entries.map { it.label }

private fun GlassPage.recordTools(display: RecordDisplay) {
    more {
        val filter = s.search
        val month = s.month
        fun order(oldestFirst: Boolean) =
            MenuCommand(
                if (oldestFirst) "最早在前" else "最新在前",
                "",
                selected = display.oldestFirst == oldestFirst,
            ) {
                if (display.oldestFirst != oldestFirst) {
                    display.oldestFirst = oldestFirst
                    state.clear()
                }
            }
        listOf(
            MenuCommand("筛选流水", "Filter") { s.host.open("filter", "筛选流水", true) },
            MenuCommand(
                "排序方式",
                "Sort",
                if (display.oldestFirst) "最早在前" else "最新在前",
                divider = true,
                options = listOf(order(false), order(true)),
            ),
            MenuCommand("按日期分组", "Bars", selected = display.grouped) {
                display.grouped = !display.grouped
            },
            MenuCommand(
                if (filter.allTime) "只看所选月份" else "查看全部日期",
                "Calendar",
                if (filter.allTime) "${month.year}年${month.month.number}月" else "",
                divider = true,
            ) {
                s.search = s.search.copy(allTime = !filter.allTime)
                state.clear()
            },
            MenuCommand(
                if (s.mask) "显示金额" else "隐藏金额",
                if (s.mask) "Eye" else "Hide",
            ) {
                s.toggleMask()
            },
        )
    }
    top("搜索流水", "Search") { s.host.open("search", "搜索流水", true) }
}

internal fun GlassPage.ledgerScreen() {
    val b = s.current
    val display = remember("recordDisplay") { RecordDisplay() }
    val month = s.month
    val filter = s.search
    val day = s.day
    val current = month == day.monthStart()
    val monthDates = if (filter.allTime) null else month..month.monthEnd()
    val rows =
        b.entries.filter { e ->
            (monthDates == null || e.date in monthDates) && (!filter.active || filter.matches(b, e))
        }
    fun shiftPeriod(offset: Int) {
        val target = if (offset == 0) s.day.monthStart() else month.monthShift(offset)
        if (target.year in 1900..2200) {
            s.month = target
            s.search = filter.copy(allTime = false)
            state.clear()
        }
    }
    recordTools(display)
    val label =
        when {
            filter.active -> "筛选结余"
            current -> "本月结余"
            else -> "结余"
        }
    val date = if (filter.allTime) "全部日期" else "${month.year}年${month.month.number}月"
    period(date, listOf("上月", "本月", "下月")) { shiftPeriod(it - 1) }
    summary(b.totals(rows), label)
    if (b.entries.isNotEmpty() || filter.type.isNotEmpty()) {
        segment(recordTypes, recordTypes.indexOf(filter.type).coerceAtLeast(0)) { index ->
            val type = if (index == 0) "" else recordTypes[index]
            if (type != s.search.type) {
                s.search = s.search.copy(type = type)
                state.clear()
            }
        }
    }
    if (filter.copy(type = "").active) {
        line("已筛选 · ${rows.size} 笔", "清除", filter.text, "Filter", "blue", plain = true) {
            s.search = Search()
            state.clear()
        }
    }
    if (s.demo) {
        line("示例账本", "退出体验", icon = "Star", tone = "orange") { s.demoMode(false) }
    } else {
        val issues =
            b.conflictCount +
                b.documents.values.count { it.uncertainCreate } +
                (s.originalQueue?.attention ?: 0)
        if (issues > 0 || s.lastError.isNotBlank()) {
            line(
                if (issues > 0) "$issues 条同步记录待核对" else "同步暂停",
                detail = s.lastError,
                icon = "Cloud",
                tone = "orange",
            ) {
                s.host.open("sync", "Notion 同步", false)
            }
        }
        if (b.legacy.isNotEmpty()) {
            line("${b.legacy.size} 条旧账待核对", detail = "未计入收支", icon = "Folder", tone = "orange") {
                s.host.open("legacyReview", "旧账核对", true)
            }
        }
    }
    if (current && !filter.active) {
        val due =
            if (b.plans.isEmpty()) emptyList()
            else b.occurrences(day).filter { !it.completed && it.due <= day }
        val pending = b.entries.filter { it.pending && it.date <= day }
        val count = due.size + pending.size
        if (count > 0) {
            val next = due.firstOrNull()
            val name =
                if (count == 1) "${next?.plan?.title ?: pending.first().category}待确认"
                else "$count 笔收入待确认"
            val detail =
                if (next != null && next.due < s.day) "原定 ${next.expected.chineseDay()}" else ""
            line(name, "核对到账", detail, "Clock", "orange") {
                when {
                    count > 1 -> s.host.open("plans", "计划", false)
                    next != null -> s.host.open("receive/${next.key}", "确认到账", true)
                    else -> s.host.open("post/${pending.first().id}", "确认到账", true)
                }
            }
        }
    }
    s.editedEntry
        ?.takeIf { id -> rows.none { it.id == id } }
        ?.let { id ->
            b.entries
                .find { it.id == id }
                ?.let { edited ->
                    line("已保存至 ${edited.date}", "查看", icon = "Calendar", tone = "blue") {
                        s.month = edited.date.monthStart()
                        s.search = Search()
                        s.editedEntry = null
                        state.clear()
                    }
                }
        }
    if (rows.isEmpty()) {
        when {
            filter.active -> {
                hint("没有匹配的流水。试试搜索全部日期，或放宽筛选条件。")
                action("清除筛选", "secondary") {
                    s.search = Search()
                    state.clear()
                }
            }
            !current -> {
                hint("这个月还没有流水。")
                action("返回本月", "secondary") { shiftPeriod(0) }
            }
            else -> {
                hint("这个月还没有流水。离线也能记账。")
                action("记一笔", icon = "Plus") { s.host.select(0) }
                if (!s.demo && s.connection == null && !s.originalMode)
                    line("连接 Notion", icon = "Cloud") {
                        s.host.open("sync", "Notion 同步", false)
                    }
            }
        }
    } else {
        // Book.entries is already newest-first. Reverse the entire result before slicing
        // it, including same-day ties, without copying or re-sorting a long ledger.
        transactionList(
            if (display.oldestFirst) rows.asReversed() else rows,
            "book:$month:${filter.hashCode()}",
            display.grouped,
        )
    }
    if (s.originalMode) {
        hint(if (s.busy) s.progress else s.originalSummary())
    } else if (!s.demo && s.connection != null) {
        val unsent = if (s.busy) 0 else b.unsent
        hint(
            when {
                s.busy -> s.progress
                unsent > 0 -> "本机已保存 · $unsent 条等待同步"
                else -> "已同步到 Notion"
            }
        )
    }
}

internal fun GlassPage.transactionList(
    rows: List<Entry>,
    key: String = "entries",
    grouped: Boolean = true,
) {
    val b = s.current
    val today = s.day
    val yesterday = today.shift(-1)
    paged(rows, key) { page ->
        val sections = if (grouped) page.groupBy { it.date } else mapOf(null to page)
        sections.forEach { (date, dayRows) ->
            if (date != null) {
                val weekday =
                    when (date) {
                        today -> "今天"
                        yesterday -> "昨天"
                        else -> "周" + "一二三四五六日"[date.dayOfWeek.ordinal]
                    }
                val year = if (date.year == today.year) "" else "${date.year}年"
                section("$weekday  $year${date.chineseDay()}")
            }
            group {
                for (entry in dayRows) {
                    val from = b.account(entry.account)
                    val to = entry.destination?.let(b::account)
                    val tone =
                        when {
                            entry.pending -> "orange"
                            entry.transfer -> "blue"
                            entry.incoming -> "green"
                            else -> "normal"
                        }
                    val sign =
                        when {
                            entry.pending -> ""
                            entry.incoming -> "+"
                            else -> "−"
                        }
                    val refund = entry.direction == Direction.REFUND
                    val name = if (refund) "退款 · ${entry.category}" else entry.category
                    val detail = buildList {
                        if (!grouped) add(entry.date.toString())
                        if (entry.pending) add("待到账") else if (b.reported(entry) == null) add("待折算")
                        if (to != null) {
                            add("${from.name} → ${to.name}")
                            add(s.display(entry.received, to.currency, "+"))
                        } else add(from.name)
                        if (entry.note.isNotBlank()) add(entry.note)
                    }
                    line(
                        name,
                        s.display(entry.minor, from.currency, sign),
                        detail.joinToString(" · "),
                        if (refund) "Return" else categorySymbol(entry.category).name,
                        tone,
                    ) {
                        s.host.open("entry/${entry.id}", "流水详情", false)
                    }
                }
            }
        }
    }
}

internal fun GlassPage.filterScreen(searching: Boolean) {
    val b = s.current
    val original =
        remember("search") { s.search.let { if (searching) it.copy(allTime = true) else it } }
    val defaults = if (state["reset"] == "true") Search() else original
    val filter =
        Search(
            text = state["text"] ?: defaults.text,
            account = state["account"] ?: defaults.account,
            type = state["type"] ?: defaults.type,
            category = state["category"] ?: defaults.category,
            currency = state["currency"] ?: defaults.currency,
            status = state["status"] ?: defaults.status,
            allTime = state["allTime"]?.toBoolean() ?: defaults.allTime,
        )
    val any = listOf("" to "全部")
    val month = s.month
    val count =
        if (filter == Search(allTime = true)) b.entries.size
        else
            b.entries.count {
                (filter.allTime ||
                    (month.day == 1 &&
                        it.date.year == month.year &&
                        it.date.month == month.month)) && filter.matches(b, it)
            }
    group {
        input("搜索", filter.text, "备注、分类、账户或日期") { state["text"] = it }
        toggle("搜索全部日期", filter.allTime) { state["allTime"] = it.toString() }
    }
    section("筛选条件")
    group {
        picker("类型", filter.type, any + Direction.entries.map { it.label }.options()) {
            state["type"] = it
        }
        val categories =
            rememberBookValue("categories", b) {
                b.entries.mapTo(linkedSetOf()) { it.category }.filter { it.isNotBlank() }
            }
        val tags =
            if (filter.category.isNotBlank() && filter.category !in categories)
                categories + filter.category
            else categories
        picker("分类", filter.category, any + tags.options()) { state["category"] = it }
        picker("账户", filter.account, any + b.accounts.choices()) { state["account"] = it }
        val currencies = b.accounts.map { it.currency }.distinct()
        picker("币种", filter.currency, any + currencies.options()) { state["currency"] = it }
        picker("状态", filter.status, any + listOf("已入账", "待到账", "待折算").options()) {
            state["status"] = it
        }
    }
    action("重置", "secondary") {
        state.clear()
        state["reset"] = "true"
    }
    sticky("显示 $count 笔流水") {
        s.search = filter
        s.host.close()
    }
}

internal fun GlassPage.entryScreen(id: String) {
    val b = s.current
    val doc = b.documents[id] ?: return unavailable()
    val entry = (doc.effective ?: doc.current.item) as? Entry ?: return unavailable()
    val from = b.accounts.find { it.id == entry.account } ?: return unavailable()
    if (doc.needsOriginalChoice()) {
        hint("本机和 Notion 对这笔流水有不同修改，选择前不会覆盖。", "orange")
        action("核对版本") { s.host.open("originalConflict/$id", "选择流水版本", true) }
        return
    }
    if (doc.remote != null) {
        hint("两台设备对这笔流水有不同修改，请先核对版本。", "orange")
        action("核对版本") { s.host.open("resolve/$id", "处理冲突", true) }
        return
    }
    val sign = if (entry.pending) "" else if (entry.incoming) "+" else "−"
    val status =
        when {
            doc.current.removed -> "已删除"
            entry.pending -> "待到账"
            else -> "已入账"
        }
    val saved = s.entrySyncStatus(doc)
    val heading = if (entry.transfer) "转账" else "${entry.direction.label} · ${entry.category}"
    hero(
        heading,
        s.display(entry.minor, from.currency, sign),
        "$status · $saved",
        if (entry.pending) "orange" else if (entry.incoming) "green" else "normal",
    )
    group {
        line("日期", entry.date.toString())
        line(if (entry.transfer) "转出账户" else "账户", from.label)
        entry.destination?.let { target ->
            val to = b.account(target)
            line("转入账户", to.label)
            line("实际到账", s.display(entry.received, to.currency), tone = "green")
            if (from.currency != to.currency) {
                Money.exchange(entry.minor, from.currency, entry.received, to.currency)?.let { rate
                    ->
                    line("成交汇率", "1 ${from.currency} ≈ ${Money.quote(rate)} ${to.currency}")
                }
            }
            entry.feeAccount?.let { payer ->
                val pocket = b.account(payer)
                line("手续费", s.display(entry.fee, pocket.currency), pocket.name)
            }
        }
        entry.originalCurrency?.let { line("原币金额", s.display(entry.originalMinor, it)) }
        (if (entry.transfer) entry.feeQuote else entry.quote)?.let {
            line("折算汇率", Money.quote(it.rate), "${it.date} · ${it.source}")
        }
        if (!entry.pending && (!entry.transfer || entry.fee > 0)) {
            line(
                if (entry.transfer) "折算费用" else "报表金额",
                b.reported(entry)?.let { s.display(it, b.settings.base) } ?: "待折算",
            )
        }
        entry.occurrence?.let { line("计划所属期", it.substringAfterLast('@')) }
        entry.refundOf?.let { source ->
            line("原支出", icon = "Link") { s.host.open("entry/$source", "原支出", false) }
        }
    }
    if (entry.note.isNotBlank()) {
        section("备注")
        hint(entry.note)
    }
    if (doc.current.removed) {
        sticky("恢复流水", icon = "Return") {
            s.save(close = false, success = "已恢复") { it.restore(id) }
        }
        return
    }
    if (entry.pending) sticky("确认到账") { s.host.open("post/$id", "确认到账", true) }
    val refunds = b.entries.filter { it.refundOf == id }
    val left = entry.minor - refunds.sumOf { it.minor }
    if (refunds.isNotEmpty()) {
        section("已退款")
        group {
            for (refund in refunds) {
                line(
                    refund.date.toString(),
                    s.display(refund.minor, from.currency),
                    icon = "Return",
                    tone = "green",
                ) {
                    s.host.open("entry/${refund.id}", "退款详情", false)
                }
            }
        }
    }
    fun modify(delete: Boolean) {
        confirm(
            if (delete) "删除这笔流水？" else "解除计划关联？",
            if (delete) "这笔流水会从余额和统计撤回，可从最近删除中恢复。" else "收入会保留，对应期次会重新计算待收金额。",
            if (delete) "删除" else "解除",
            danger = delete,
        ) {
            s.save(close = false, success = if (delete) "已撤回，可在此恢复" else "已解除关联") {
                require(it.documents[id]?.effective == entry) { "流水已有变化，请重新核对" }
                if (delete) it.delete(entry) else it.unlink(entry)
            }
        }
    }
    section("操作")
    group {
        line("编辑流水", icon = "Note") { s.host.open("edit/$id", "编辑流水", true) }
        if (entry.direction == Direction.EXPENSE && left > 0) {
            line(
                "记录退款",
                if (refunds.isEmpty()) "" else "可退 ${s.display(left, from.currency)}",
                icon = "Return",
                tone = "green",
            ) {
                s.host.open("refund/$id", "记录退款", true)
            }
        }
        if (entry.occurrence != null) {
            line("解除计划关联", detail = "保留收入，撤回本期抵扣", icon = "Link") { modify(false) }
        }
        line("删除流水", icon = "Trash", tone = "danger", plain = true) {
            if (refunds.isEmpty()) modify(true) else s.notifyUser("请先删除这笔支出关联的退款")
        }
    }
}
