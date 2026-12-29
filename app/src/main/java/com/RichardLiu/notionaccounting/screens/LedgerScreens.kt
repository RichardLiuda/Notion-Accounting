package com.RichardLiu.notionaccounting

import accounting.model.*
import accounting.ui.LedgerSession
import accounting.ui.Pages
import accounting.ui.occurrence
import kotlinx.datetime.*

/** The same routes are used by navigation, deep links and notification taps. */
internal fun GlassPage.otherScreen(route: String): Boolean {
    val id = route.substringAfter('/', "")
    val savedVersion = s.drafts[route]?.get(DRAFT_SOURCE)
    if (savedVersion != null && savedVersion != s.sourceVersion(route) && !s.saving) {
        hint("草稿对应的记录已有变化，先前填写的内容尚未提交。请重新核对最新记录。", "orange")
        action("丢弃草稿并返回", "danger") {
            confirm("放弃这次输入？", "将保留账本中的最新记录。", "放弃", danger = true) {
                s.drafts.remove(route)
                s.host.close()
            }
        }
        return true
    }
    when (route.substringBefore('/')) {
        Pages.BOOK -> ledgerScreen()
        Pages.REPORT -> reportScreen()
        Pages.ACCOUNTS -> accountsScreen()
        Pages.PLANS -> plansScreen()
        "settings" -> settingsScreen()
        "paymentAlerts" -> paymentAlertsScreen()
        "config" -> configurationScreen()
        "restore" -> restoreScreen()
        "categories" -> categoriesScreen()
        "deleted" -> deletedScreen()
        "entry" -> entryScreen(id)
        "add",
        "edit",
        "post",
        "refund",
        "transfer" -> entryEditorScreen()
        "search",
        "filter" -> filterScreen(route == "search")
        "newAccount",
        "account" -> accountEditorScreen(id)
        "pocket" -> pocketScreen(id)
        "rate" -> quoteEditorScreen(id)
        "rates" -> quotesScreen()
        "newPlan",
        "plan" -> planEditorScreen(id)
        "receive" -> receiptScreen(id)
        "range" -> rangeScreen()
        "reportDay",
        "reportMonth",
        "reportTag",
        "reportList" -> reportDetailScreen()
        else -> return false
    }
    return true
}

internal fun GlassPage.unavailable(message: String = "这条记录已不在当前账本。") {
    hint(message, "orange")
    action("返回", tone = "secondary") { s.host.close() }
}

internal fun LedgerSession.display(minor: Long, currency: String, sign: String = ""): String =
    if (mask) "•••••• $currency" else "$sign${Money.text(minor, currency)} $currency"

internal fun GlassPage.summary(totals: Totals, label: String) {
    val base = s.current.settings.base
    fun value(amount: Long) = if (s.mask) "••••••" else Money.text(amount, base)
    balance(label, base, value(totals.net), value(totals.income), value(totals.expense))
    val excluded = buildList {
        if (totals.pending > 0) add("待到账 ${totals.pending} 笔")
        if (totals.missing > 0) add("待折算 ${totals.missing} 笔")
    }
    if (excluded.isNotEmpty()) hint("${excluded.joinToString(" · ")}，暂未计入收支。", "orange")
}

/**
 * Keep only the active slice in the native view tree. A page always has an upper bound, even after
 * a very large import. The caller's totals still refer to the entire result.
 */
internal fun <T> GlassPage.paged(
    rows: List<T>,
    key: String,
    perPage: Int = 200,
    block: GlassPage.(List<T>) -> Unit,
) {
    if (rows.isEmpty()) return
    val sectionKey = "page:$key"
    val last = rows.lastIndex / perPage
    val index = (state[sectionKey]?.toIntOrNull() ?: 0).coerceIn(0, last)
    val countKey = "visible:$key"
    if (last > 0) {
        val options = (0..last).map { it.toString() to "第 ${it + 1} 页" }
        picker("共 ${rows.size} 条", index.toString(), options) {
            state[sectionKey] = it
            state.remove(countKey)
        }
    }
    val start = index * perPage
    val end = minOf(rows.size, start + perPage)
    val visible = minOf(end, start + (state[countKey]?.toIntOrNull() ?: 50))
    block(rows.subList(start, visible))
    if (visible < end) {
        action("加载更多 · ${visible - start} / ${end - start}", "secondary") {
            state[countKey] = (visible - start + 50).toString()
        }
    }
}

private const val DRAFT_SOURCE = "_sourceVersion"

// A saved editor cannot overwrite a newer sync result after dismissal and reopening.
private fun LedgerSession.sourceVersion(route: String): String? {
    val id = route.substringAfter('/', "")
    fun version(key: String) = current.documents[key]?.current?.operation
    return when (route.substringBefore('/')) {
        "edit",
        "post",
        "refund",
        "plan",
        "account",
        "rate" -> version(id)
        "config" -> version(current.settings.id)
        "receive" ->
            current.occurrence(id)?.let { due ->
                (listOf(due.plan.id, "decision:$id") + due.payments.map { it.id }.sorted())
                    .joinToString("/") { version(it).orEmpty() }
            }
        else -> null
    }
}

/**
 * A draft is kept only in memory, in the session that owns the book. A modal may be re-rendered
 * while syncing. Its original values are fixed at first presentation.
 */
internal class LedgerDraft(
    private val session: LedgerSession,
    private val key: String,
    init: () -> Map<String, String>,
) {
    private val initial = buildMap {
        putAll(init())
        session.sourceVersion(key)?.let { put(DRAFT_SOURCE, it) }
    }
    private val values
        get() = session.drafts[key] ?: initial

    val dirty
        get() = key in session.drafts

    operator fun get(name: String) = values[name] ?: initial[name].orEmpty()

    operator fun set(name: String, value: String) {
        patch(name to value)
    }

    fun patch(vararg changes: Pair<String, String>) {
        val next = initial + values + changes
        if (next.all { (name, v) -> initial[name].orEmpty() == v }) discard()
        else session.drafts[key] = next
    }

    fun flag(name: String) = get(name) == "true"

    fun discard() {
        session.drafts.remove(key)
    }

    fun amount(name: String, code: String, zero: Boolean = false): Long {
        val raw = get(name)
        if (zero && raw.isBlank()) return 0
        val value = Money.parse(raw, code)
        require(value != null && (zero || value > 0)) {
            "请检查 $code 金额，最多 ${Money.digits(code)} 位小数"
        }
        return value
    }
}

internal fun GlassPage.newDraft(init: () -> Map<String, String>): LedgerDraft {
    val form = remember("draft") { LedgerDraft(s, route, init) }
    if (form.dirty) {
        // Leave untouched forms dismissible. Closing a changed form has one
        // prompt, whether the request came from the sheet or Android Back.
        onBack {
            if (!s.saving) {
                if (form.dirty)
                    confirm(
                        "保留这次输入？",
                        "重启应用前，可以随时回来继续填写。",
                        "保留草稿",
                        discardDraft = {
                            if (!s.saving) {
                                form.discard()
                                s.host.close()
                            }
                        },
                    ) {
                        if (!s.saving) s.host.close()
                    }
                else s.host.close()
            }
        }
    }
    return form
}

internal fun GlassPage.commitButton(
    label: String = "保存",
    enabled: Boolean = true,
    commit: () -> Unit,
) {
    sticky(if (s.saving) "保存中" else label, enabled = enabled && !s.saving) {
        if (!s.saving) commit()
    }
}

internal fun GlassPage.dateLine(
    title: String,
    value: String,
    optional: String? = null,
    change: (String) -> Unit,
) {
    val selected = value.takeIf { it.isNotEmpty() }?.let { LocalDate.parse(it) }
    val display = selected?.let { "${it.year}年${it.chineseDay()}" } ?: optional ?: "选择日期"
    val expanded = state["openDate"] == title
    line(title, display, icon = "Calendar", tone = "blue") {
        if (expanded) state.remove("openDate")
        else {
            state["openDate"] = title
            state["dateMonth"] = (selected ?: s.day).monthStart().toString()
        }
    }
    if (!expanded) return
    val month = state["dateMonth"]?.let { LocalDate.parse(it) } ?: s.day.monthStart()
    fun choose(day: LocalDate?) {
        state.remove("openDate")
        change(day?.toString().orEmpty())
    }
    picker("年", month.year.toString(), (1900..2200).map { it.toString() to "${it}年" }) {
        state["dateMonth"] = LocalDate(it.toInt(), month.month, 1).toString()
    }
    picker("月", month.month.number.toString(), (1..12).map { it.toString() to "${it}月" }) {
        state["dateMonth"] = LocalDate(month.year, it.toInt(), 1).toString()
    }
    segment(listOf("上月", "昨天", "今天", "下月"), -1) { index ->
        when (index) {
            0,
            3 -> {
                val next = month.monthShift(if (index == 0) -1 else 1)
                if (next.year in 1900..2200) state["dateMonth"] = next.toString()
            }
            1 -> choose(s.day.shift(-1))
            2 -> choose(s.day)
        }
    }
    dayGrid(month, selected) { choose(it) }
    if (optional != null) line(optional, plain = true) { choose(null) }
}

internal fun GlassPage.dayGrid(
    month: LocalDate,
    selected: LocalDate?,
    occupied: Set<LocalDate> = emptySet(),
    pick: (LocalDate) -> Unit,
) {
    val monday = s.current.settings.weekStartsMonday
    val first = month.monthStart().weekStart(monday)
    val last = month.monthEnd()
    val weekdays = if (monday) "一二三四五六日" else "日一二三四五六"
    for (week in 0..5) {
        val start = first.shift(week * 7)
        if (start > last) break
        val days = (0..6).map { start.shift(it) }
        calendar(
            if (week == 0) weekdays else "",
            days.map { d ->
                if (d.month != month.month) ""
                else d.day.toString() + if (d in occupied) "·" else ""
            },
            days.indexOfFirst { it == selected && it.month == month.month },
        ) { i ->
            days.getOrNull(i)?.takeIf { it.month == month.month }?.let(pick)
        }
    }
}
