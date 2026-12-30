package accounting.ui

import accounting.model.*
import accounting.sync.*
import androidx.compose.runtime.*
import kotlin.time.Instant
import kotlinx.datetime.*

@Composable
internal fun OriginalSetupSheet() {
    val s = app
    val form = remember(s) { OriginalSetup(s) }
    var deleting by remember { mutableStateOf(false) }
    SheetStep(form.preview, form::reset) { plan ->
        Editor(if (plan == null) "原库双向同步" else "原库同步预览") {
            if (s.busy) Hint(s.progress, palette.blue)
            if (s.lastError.isNotBlank()) Hint(s.lastError, palette.red)
            if (plan == null) {
                Section("使用已保存的 Notion 连接")
                Panel {
                    Picker("支出", form.expense, form.choices(Direction.EXPENSE)) {
                        form.expense = it
                    }
                    Rule()
                    Picker("收入", form.income, form.choices(Direction.INCOME)) { form.income = it }
                    Rule()
                    Line("查找已授权的明细库", icon = Symbol.Search) { form.search() }
                }
                Hint(originalScope)
                if (form.accounts.isEmpty()) Hint("请先添加或启用一个人民币账户。", palette.orange)
                else {
                    Section("接收原库新增的流水")
                    Panel {
                        Picker("人民币账户", form.account, form.accounts.choices()) { form.account = it }
                    }
                    Hint("已匹配的流水保留原账户。新下载的流水记入这里。")
                }
                Hint("这里只读取明细并统计差异。确认前不会修改本机账目或 Notion。")
                Action("预览同步", enabled = !s.busy && form.ready, onTap = form::inspect)
            } else {
                Section("同步范围")
                Panel {
                    for (source in plan.link.sources) {
                        Line(requireNotNull(source.suggested).label, source.title)
                        Rule()
                    }
                    Line("接收账户", plan.account.name)
                }
                Section("首次同步")
                Panel {
                    plan.counts().forEachIndexed { index, (name, count) ->
                        if (index > 0) Rule()
                        Line(name, count)
                    }
                }
                Hint(originalScope)
                if (plan.missingKeys > 0)
                    Hint("会在 ${plan.missingKeys} 个明细库中各添加一个文本列「NA 流水ID」防止重复上传。已有列、视图和公式保持不变。")
                Hint(originalWarning)
                Action(plan.confirmTitle, enabled = !s.busy) {
                    if (plan.queue.trash.isEmpty() && plan.merge.deleted == 0) form.confirm()
                    else deleting = true
                }
                if (deleting)
                    Confirm(
                        "确认同步删除？",
                        "Notion 的 ${plan.queue.trash.size} 页和本机的 ${plan.merge.deleted} 笔将移入各自回收站。",
                        "启用并同步",
                        true,
                        { deleting = false },
                    ) {
                        deleting = false
                        form.confirm()
                    }
            }
        }
    }
}

@Composable
internal fun OriginalStatus(history: LegacyLink) {
    val s = app
    val book = s.current
    val config = history.original ?: return
    val queue = s.originalQueue ?: return
    val last =
        config.lastSync
            .takeIf { it > 0 }
            ?.let {
                Instant.fromEpochMilliseconds(it).toLocalDateTime(TimeZone.of(book.settings.zone))
            }
    var pause by remember { mutableStateOf(false) }
    var check by remember { mutableStateOf<Document?>(null) }
    Section("原库双向同步")
    Panel {
        Line(
            "已启用",
            detail = last?.let { "上次同步 ${it.date} ${it.time.toString().take(5)}" } ?: "等待首次同步",
            icon = Symbol.Cloud,
            accent = if (LocalAndroid.current) palette.blue else palette.green,
        )
        for (direction in listOf(Direction.EXPENSE, Direction.INCOME)) {
            Rule()
            Line(
                direction.label,
                history.sources.find { it.suggested == direction }?.title ?: "仅本机",
            )
        }
        Rule()
        Line("接收账户", book.account(config.account).name)
        Rule()
        Line(
            "待同步",
            "${queue.pending} 笔",
            if (LocalAndroid.current && queue.pending == 0) ""
            else "新增 ${queue.create.size} · 修改 ${queue.revise.size} · 删除 ${queue.trash.size}",
        )
        if (queue.relations.isNotEmpty()) {
            if (LocalAndroid.current) Rule()
            Line(
                "待补周月关联",
                "${queue.relations.size} 笔",
                valueColor = if (LocalAndroid.current) palette.orange else palette.secondary,
            )
        }
        if (book.legacy.isNotEmpty()) {
            Rule()
            Line(
                "待核对",
                "${book.legacy.size} 笔",
                icon = Symbol.Clock,
                valueColor = if (LocalAndroid.current) palette.orange else palette.secondary,
            ) {
                s.host.open("legacyReview", "旧账核对", true)
            }
        }
    }
    Hint(originalScope)
    if (queue.unreadable > 0)
        Hint("${queue.unreadable} 个原页暂不可读，已保留本机记录。请检查页面权限后再完整同步。", palette.orange)
    if (queue.conflicts.isNotEmpty()) {
        Section("冲突 · 等你选择")
        ReviewPages(queue.conflicts) { doc ->
            Line(doc.current.item.label(), "核对", describe(doc.current, book, s.mask)) {
                if (!s.busy) s.host.open("originalConflict/${doc.id}", "选择流水版本", true)
            }
        }
    }
    val doubtful = queue.uncertain + queue.relations.filter { it.original?.summaryPending != null }
    if (doubtful.isNotEmpty()) {
        Section("创建结果待核对")
        Hint(originalRetryHint, palette.orange)
        ReviewPages(doubtful) { doc ->
            Line(
                if (doc.original?.uncertain == true) "核对流水" else "核对周月总结",
                "允许重试",
                history.retryDescription(doc, book, s.mask),
            ) {
                if (!s.busy) check = doc
            }
        }
    }
    TextAction("暂停双向同步", enabled = !s.busy) { pause = true }
    if (pause)
        Confirm(
            "暂停原库同步？",
            "恢复为只读，保留连接与页面匹配。未同步的更改继续留在本机。",
            "暂停",
            cancel = { pause = false },
        ) {
            pause = false
            s.pauseOriginal()
        }
    check?.let { doc ->
        Confirm("确认原库没有这项记录？", originalRetryHint, "允许重试", true, { check = null }) {
            check = null
            if (!s.busy) s.save(close = false) { it.retryOriginal(doc) }
        }
    }
    Gap()
}

@Composable
private fun ReviewPages(rows: List<Document>, content: @Composable (Document) -> Unit) {
    val size = 20
    var selected by remember { mutableIntStateOf(0) }
    val last = rows.lastIndex / size
    val page = selected.coerceIn(0, last)
    Panel {
        if (last > 0) {
            Picker(
                "共 ${rows.size} 条",
                page.toString(),
                (0..last).map {
                    it.toString() to "第 ${it+1} 页"
                },
            ) {
                selected = it.toInt()
            }
        }
        for (i in page * size until minOf(rows.size, (page + 1) * size)) {
            if (last > 0 || i > 0) Rule()
            key(rows[i].id) { content(rows[i]) }
        }
    }
}

@Composable
internal fun OriginalConflictSheet(id: String) {
    val s = app
    val doc = s.current.documents[id]
    val other = doc?.original?.conflict
    var deleting by remember { mutableStateOf<Boolean?>(null) }
    Editor("选择流水版本") {
        if (doc == null || other == null || !doc.needsOriginalChoice()) {
            Hint("冲突已处理，请返回同步页。")
            return@Editor
        }
        fun submit(local: Boolean) = s.save(success = "已保留所选版本") { it.chooseOriginal(doc, local) }
        val local = doc.originalValue()
        Panel {
            Line(doc.choiceLabel(true), detail = local.description(s.mask))
            Rule()
            Line(doc.choiceLabel(false), detail = other.description(s.mask))
        }
        Hint(s.originalChoiceHint(doc))
        Action(doc.localChoiceTitle(), enabled = !s.saving && !s.busy) {
            if (local.removed) deleting = true else submit(true)
        }
        Gap()
        if (!other.removed && !other.valid) Hint("原页字段无效，可在 Notion 修正后重新同步。", palette.orange)
        Action(
            doc.remoteChoiceTitle(),
            secondary = true,
            enabled = !s.saving && !s.busy && (other.valid || other.removed),
        ) {
            if (other.removed) deleting = false else submit(false)
        }
        deleting?.let { choice ->
            Confirm("确认保留删除？", "移入最近删除后，这笔流水将不再计入收支。", "保留删除", true, { deleting = null }) {
                deleting = null
                submit(choice)
            }
        }
    }
}
