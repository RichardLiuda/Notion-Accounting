package accounting.ui

import accounting.model.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.datetime.*

/** Avoid a second link to Notion alongside an existing review or error row. */
val LedgerSession.canOfferConnection: Boolean
    get() =
        !demo &&
            connection == null &&
            legacyLink == null &&
            syncIssues == 0 &&
            lastError.isBlank() &&
            current.legacy.isEmpty()

/** Conflicts have their own actionable row. Keep routine connection status in Settings. */
fun LedgerSession.ledgerSyncNotice(): String? =
    when {
        demo || (!originalMode && connection == null) -> null
        busy -> progress.takeIf { it.isNotBlank() }
        pendingSync > 0 -> "本机已保存 · $pendingSync 条等待同步"
        else -> null
    }

@Composable
fun WindowHeader(
    label: String,
    previous: () -> Unit,
    next: () -> Unit,
    reset: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            Modifier.weight(1f, false).clip(CircleShape).background(palette.paper),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Round(Symbol.Left, "上一期", color = palette.text, size = 18, onTap = previous)
            Box(
                Modifier.heightIn(min = 48.dp)
                    .weight(1f, false)
                    .clickable(onClickLabel = "回到当前期间", onClick = reset),
                contentAlignment = Alignment.Center,
            ) {
                Label(label, 16, weight = semi, align = TextAlign.Center)
            }
            Round(Symbol.Right, "下一期", color = palette.text, size = 18, onTap = next)
        }
        Space(8)
        actions()
    }
}

@Composable
private fun EntryLine(e: Entry, book: Book) {
    val session = app
    val android = LocalAndroid.current
    val a = book.account(e.account)
    val target = e.destination?.let { book.account(it) }
    val sign =
        when {
            e.pending -> ""
            e.incoming -> "+"
            e.transfer -> "−"
            else -> "−"
        }
    val price = sign + Money.text(e.minor, a.currency)
    val title =
        if (e.transfer) "转账"
        else if (e.direction == Direction.REFUND) "退款 · ${e.category}" else e.category
    val desc =
        if (target != null) "${a.name} → ${target.name}"
        else if (android && e.note == e.category) a.name
        else listOf(a.name, e.note).filter { it.isNotBlank() }.joinToString(" · ")
    val amountColor =
        when {
            e.pending -> palette.orange
            e.incoming -> palette.green
            e.transfer -> palette.blue
            else -> palette.text
        }
    val status =
        when {
            e.pending -> "待到账"
            book.reported(e) == null -> "待折算"
            else -> ""
        }
    val subtext =
        if (android && target != null && !session.mask)
            listOf(status, "+${Money.text(e.received,target.currency)} ${target.currency}")
                .filter { it.isNotBlank() }
                .joinToString(" · ")
        else if (target != null && !session.mask)
            "+${Money.text(e.received,target.currency)} ${target.currency}"
        else listOf(status, a.currency).filter { it.isNotBlank() }.joinToString(" · ")
    val big = largeText || price.length > 13 || (android && subtext.length > 14)
    val read =
        listOf(
                e.direction.label,
                e.category,
                desc,
                if (session.mask) "金额已隐藏" else "$price ${a.currency}",
                subtext,
            )
            .joinToString("，")
    Row(
        Modifier.fillMaxWidth()
            .clickable(role = Role.Button) { session.host.open("entry/${e.id}", "流水详情", false) }
            .semantics(mergeDescendants = true) { contentDescription = read }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val symbol =
            if (e.direction == Direction.REFUND) Symbol.Return else categorySymbol(e.category)
        if (android) EntryIcon(if (e.transfer) Symbol.Swap else symbol, status.isNotEmpty())
        else {
            val color =
                when {
                    e.pending -> palette.orange
                    e.transfer -> palette.blue
                    e.incoming -> palette.green
                    e.category in listOf("交通", "旅行", "数码") -> palette.blue
                    e.category in listOf("学习", "娱乐", "谷子") -> palette.violet
                    e.category in listOf("吃饭", "零食") -> palette.orange
                    else -> palette.red
                }
            Badge(symbol, color, 42)
        }
        Space(12)
        Column(Modifier.weight(1f)) {
            Label(
                title,
                17,
                weight = if (android) medium else semi,
                lines = if (big || android) 3 else 1,
            )
            Gap(4)
            Label(desc, 13, palette.secondary, lines = if (big) 3 else 1)
            if (big) {
                Gap(6)
                Figure("$price ${a.currency}", 18, amountColor)
                if (target != null || status.isNotEmpty())
                    Label(
                        subtext,
                        13,
                        if (android && status.isNotEmpty()) palette.orange else palette.secondary,
                    )
            }
        }
        if (!big) {
            Space(10)
            Column(horizontalAlignment = Alignment.End) {
                Label(
                    if (session.mask) "••••••" else price,
                    18,
                    amountColor,
                    semi,
                    numeric = true,
                )
                Gap(4)
                Label(
                    subtext,
                    13,
                    if (status.isNotEmpty()) palette.orange else palette.secondary,
                    lines = 2,
                )
            }
        }
    }
}

fun LazyListScope.transactions(rows: List<Entry>, session: LedgerSession, book: Book) {
    rows
        .groupBy { it.date }
        .forEach { (date, group) ->
            item(key = "day-$date") {
                val name =
                    when (date) {
                        session.day -> "今天"
                        session.day.shift(-1) -> "昨天"
                        else -> "周" + "一二三四五六日"[date.dayOfWeek.ordinal]
                    }
                Row(
                    Modifier.fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, top = 21.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Label(name, 17, weight = semi)
                    Space(8)
                    Label(
                        (if (session.day.year != date.year) "${date.year}年" else "") +
                            date.chineseDay(),
                        14,
                        palette.secondary,
                    )
                    Spacer(Modifier.weight(1f))
                    if (!largeText) Label("${group.size} 笔", 14, palette.secondary)
                }
            }
            groupedRows(group, key = { "row-${it.id}" }, indent = 70, androidIndent = 58) { entry ->
                EntryLine(entry, book)
            }
        }
}

@Composable
fun LedgerPage() {
    val s = app
    val android = LocalAndroid.current
    val b = s.current
    val month = s.month
    val filter = s.search
    val rows =
        remember(month, b, filter) {
            b.entries.filter {
                (filter.allTime || it.date in month..month.monthEnd()) &&
                    (!filter.active || filter.matches(b, it))
            }
        }
    val due =
        remember(b, s.day) { b.occurrences(s.day).filter { !it.completed && it.due <= s.day } }
    val pending = b.entries.filter { it.pending && it.date <= s.day }
    val count = due.size + pending.size
    val conflicts = s.syncIssues
    val new = b.entries.isEmpty() && b.plans.isEmpty() && !s.demo
    val current = month == s.day.monthStart()
    val totals = remember(rows, b) { b.totals(rows) }
    ScreenList(root = true) {
        item("when") {
            WindowHeader(
                if (filter.allTime) "全部日期" else "${month.year}年${month.month.number}月",
                previous = {
                    s.month = month.monthShift(-1)
                    s.search = filter.copy(allTime = false)
                },
                next = {
                    s.month = month.monthShift(1)
                    s.search = filter.copy(allTime = false)
                },
                reset = {
                    s.month = s.day.monthStart()
                    s.search = filter.copy(allTime = false)
                },
            ) {
                Row(
                    Modifier.clip(CircleShape).background(palette.paper),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Round(Symbol.Search, "搜索流水", palette.text, size = 21) {
                        s.host.open("search", "搜索流水", true)
                    }
                    Round(
                        Symbol.Filter,
                        "筛选流水",
                        if (filter.active) palette.blue else palette.text,
                        size = 21,
                    ) {
                        s.host.open("filter", "筛选流水", true)
                    }
                }
            }
        }
        item("summary") {
            TotalsCard(
                totals,
                if (filter.active) "筛选结余" else if (current) "本月结余" else "${month.month.number}月结余",
            )
        }
        if (filter.active && (!android || rows.isNotEmpty()))
            item("clear") {
                Gap()
                Panel {
                    Line(
                        "已筛选 · ${rows.size} 笔",
                        if (android) "清除筛选" else "清除",
                        filter.text,
                        valueColor = palette.blue,
                        arrow = false,
                    ) {
                        s.search = Search()
                    }
                }
            }
        if (s.demo)
            item("sandbox") {
                Gap()
                Panel {
                    Line(
                        "示例账本",
                        "退出体验",
                        icon = Symbol.Star,
                        accent = if (android) palette.blue else palette.orange,
                        valueColor = if (android) palette.secondary else palette.blue,
                        arrow = false,
                    ) {
                        s.demoMode(false)
                    }
                }
            }
        if (!s.demo && (conflicts > 0 || b.legacy.isNotEmpty() || s.lastError.isNotBlank()))
            item("issues") {
                Gap()
                Panel {
                    if (conflicts > 0 || s.lastError.isNotBlank())
                        Line(
                            if (conflicts > 0) "$conflicts 条同步记录待核对"
                            else if (android) "Notion 操作未完成" else "同步暂停",
                            detail = s.lastError,
                            icon = Symbol.Cloud,
                            accent = palette.orange,
                        ) {
                            s.host.open("sync", "Notion 同步", false)
                        }
                    if (b.legacy.isNotEmpty())
                        Line("${b.legacy.size} 条旧账待核对", detail = "未计入收支", icon = Symbol.Folder) {
                            s.host.open("legacyReview", "旧账核对", true)
                        }
                }
            }
        if (count > 0 && current && !filter.active)
            item("due") {
                Gap(13)
                Panel {
                    val next = due.firstOrNull()
                    val title =
                        if (count == 1) "${next?.plan?.title ?: pending.first().category}待确认"
                        else "$count 笔收入待确认"
                    Line(
                        title,
                        "核对到账",
                        detail =
                            if (next != null && next.due < s.day) "原定 ${next.expected.chineseDay()}"
                            else "",
                        icon = Symbol.Clock,
                        accent = palette.orange,
                        valueColor = palette.blue,
                    ) {
                        if (count > 1)
                            s.host.open(Pages.PLANS, if (android) "收入计划" else "计划", false)
                        else if (next != null) s.host.open("receive/${next.key}", "确认到账", true)
                        else s.host.open("post/${pending.first().id}", "确认到账", true)
                    }
                }
            }
        if (s.editedEntry != null && rows.none { it.id == s.editedEntry }) {
            val edited = b.entries.find { it.id == s.editedEntry }
            if (edited != null)
                item("moved") {
                    Gap()
                    Panel {
                        Line("已保存至 ${edited.date}", "查看", valueColor = palette.blue) {
                            s.month = edited.date.monthStart()
                            s.search = Search()
                            s.editedEntry = null
                        }
                    }
                }
        }
        if (rows.isEmpty())
            item("empty") {
                Gap(17)
                if (android) {
                    Hint(
                        when {
                            filter.active -> "没有匹配的流水"
                            current -> "本月还没有流水"
                            else -> "这个月还没有流水"
                        }
                    )
                    Gap()
                    when {
                        filter.active ->
                            Panel {
                                Line("清除筛选", arrow = false) { s.search = Search() }
                            }
                        !current ->
                            Panel {
                                Line("返回本月", arrow = false) { s.month = s.day.monthStart() }
                            }
                        else -> {
                            Action("记一笔", icon = Symbol.Plus) { s.host.select(0) }
                            if (s.canOfferConnection) {
                                Gap()
                                Panel {
                                    Line("连接 Notion", icon = Symbol.Cloud) {
                                        s.host.open("sync", "Notion 同步", false)
                                    }
                                }
                            }
                        }
                    }
                } else if (new && !filter.active && current) {
                    Panel {
                        Column(Modifier.fillMaxWidth().padding(20.dp)) {
                            Label("从第一笔开始", 21, weight = bold)
                            Gap(7)
                            Label("离线也能记账，稍后可连接你的 Notion。", 15, palette.secondary)
                            Gap(19)
                            Action("记一笔", icon = Symbol.Plus) { s.host.select(0) }
                            Gap(4)
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                            ) {
                                if (s.connection == null && !s.originalMode)
                                    TextAction("连接 Notion") {
                                        s.host.open("sync", "Notion 同步", false)
                                    }
                                TextAction("体验示例账本") { s.demoMode(true) }
                            }
                        }
                    }
                } else if (filter.active)
                    Empty(Symbol.Search, "没有匹配的流水", "放宽筛选条件，或搜索全部日期。", "清除筛选") {
                        s.search = Search()
                    }
                else
                    Empty(
                        Symbol.Book,
                        "这个月还没有流水",
                        "轻点右上角的加号记录收支。",
                        if (current) "记一笔" else "返回本月",
                    ) {
                        if (current) s.host.select(0) else s.month = s.day.monthStart()
                    }
            }
        transactions(rows, s, b)
        if (android) {
            s.ledgerSyncNotice()?.let { notice -> item("status") { Hint(notice) } }
        } else if ((s.connection != null || s.originalMode) && !s.demo)
            item("status") {
                Gap()
                Hint(
                    when {
                        s.busy -> s.progress
                        s.originalMode -> s.originalSummary()
                        b.unsent > 0 -> "本机已保存 · ${b.unsent} 条等待同步"
                        else -> "已同步到 Notion"
                    }
                )
            }
    }
}

@Composable
fun FilterSheet(searching: Boolean) {
    val s = app
    val b = s.current
    var f by remember {
        mutableStateOf(s.search.let { if (searching) it.copy(allTime = true) else it })
    }
    val android = LocalAndroid.current
    val count =
        remember(b, s.month, f) {
            val month = s.month..s.month.monthEnd()
            b.entries.count { (f.allTime || it.date in month) && f.matches(b, it) }
        }
    fun applyFilter() {
        s.search = f
        s.host.close()
    }
    Editor(
        if (searching) "搜索流水" else "筛选流水",
        action = if (android) "显示 $count 笔流水" else "应用",
        commit = ::applyFilter,
    ) {
        Panel {
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconLine(Symbol.Search, palette.secondary, 20)
                Space()
                Field(f.text, "备注、分类、账户或日期", Modifier.weight(1f), focus = searching) {
                    f = f.copy(text = it)
                }
            }
            Rule()
            SwitchLine("搜索全部日期", f.allTime) { f = f.copy(allTime = it) }
        }
        Gap()
        Panel {
            Picker("类型", f.type, Direction.entries.map { it.label }.options(), "全部") {
                f = f.copy(type = it)
            }
            Rule()
            Picker("分类", f.category, b.entries.map { it.category }.distinct().options(), "全部") {
                f = f.copy(category = it)
            }
            Rule()
            Picker("账户", f.account, b.accounts.choices(), "全部") { f = f.copy(account = it) }
            Rule()
            Picker("币种", f.currency, b.accounts.map { it.currency }.distinct().options(), "全部") {
                f = f.copy(currency = it)
            }
            Rule()
            Picker("状态", f.status, listOf("已入账", "待到账", "待折算").options(), "全部") {
                f = f.copy(status = it)
            }
        }
        Gap()
        if (!android) {
            Action("显示 $count 笔流水", onTap = ::applyFilter)
            Gap()
        }
        Action(if (android) "重置筛选" else "重置", secondary = true) { f = Search() }
    }
}
