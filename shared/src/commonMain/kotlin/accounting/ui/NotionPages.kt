package accounting.ui

import accounting.model.*
import accounting.sync.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import kotlin.time.Instant
import kotlinx.datetime.*

fun legacyScope(templateConnected: Boolean) =
    if (templateConnected) "旧库当前只读。启用原库双向同步前，请先断开新版模板。" else "启用双向同步前，新流水只存本机。"

@Composable
fun SyncPage() {
    val s = app
    val android = LocalAndroid.current
    val b = s.current
    val link = s.connection
    val last =
        link
            ?.lastSync
            ?.takeIf { it > 0L }
            ?.let {
                Instant.fromEpochMilliseconds(it).toLocalDateTime(TimeZone.of(b.settings.zone))
            }
    var confirm by remember { mutableStateOf("") }
    var correction by remember { mutableStateOf<IncomeCorrection?>(null) }
    val doubtful = b.documents.values.filter { it.uncertainCreate }
    ScreenList {
        item {
            if (s.busy) Hint(s.progress, if (android) palette.secondary else palette.blue)
            if (s.lastError.isNotBlank()) Hint(s.lastError, palette.red)
            if (s.incomeCorrections.isNotEmpty()) {
                Section("负数收入待核对")
                Panel {
                    s.incomeCorrections.forEachIndexed { index, plan ->
                        if (index > 0) Rule()
                        Line(
                            "改为支出 · ${plan.count} 笔",
                            plan.amountText(s.mask),
                            valueColor = palette.orange,
                            onTap = if (s.saving || s.busy) null else ({ correction = plan }),
                        )
                    }
                }
                Gap()
            }
            val history = s.legacyLink
            if (s.originalMode && history != null) {
                OriginalStatus(history)
            } else {
                Section("旧版账本")
                Panel {
                    val previous = s.previousNotion
                    if (history != null && link == null) {
                        Line("启用原库双向同步", detail = "沿用已保存的连接，先预览待上传笔数", icon = Symbol.Repeat) {
                            s.host.open("connect/original", "原库双向同步", true)
                        }
                        Rule()
                    }
                    Line(
                        if (s.legacyLink == null) "只读接入旧库" else "管理旧库连接",
                        detail =
                            when {
                                s.legacyLink != null -> "已连接 ${s.legacyLink?.sources?.size} 个明细库"
                                android && previous.found -> "已找到本机旧版配置"
                                android -> "粘贴账本链接或用令牌查找"
                                previous.found -> "已检测到本机旧版配置，轻点核对"
                                else -> "可粘贴账本首页链接，或用令牌查找原库"
                            },
                        icon = Symbol.Folder,
                        accent = if (android) palette.blue else palette.orange,
                    ) {
                        s.host.open("connect/legacy", "旧库检查", true)
                    }
                    if (b.legacy.isNotEmpty()) {
                        Rule()
                        Line(
                            "待核对",
                            "${b.legacy.size} 笔",
                            icon = Symbol.Clock,
                            valueColor = if (android) palette.orange else palette.secondary,
                        ) {
                            s.host.open("legacyReview", "旧账核对", true)
                        }
                    }
                    if (s.legacyLink != null || previous.sealed) {
                        Rule()
                        Line(if (s.legacyLink != null) "断开旧库连接" else "忘记旧库令牌", destructive = true) {
                            confirm = "legacy"
                        }
                    }
                }
                Hint(
                    if (android) legacyScope(link != null)
                    else if (link == null) "接入后默认只读。启用原库双向同步前，新记的流水留在本机。"
                    else "现有原库只读。要切换为原库双向同步，请先断开新版模板。"
                )
                Section("新版模板")
                if (link == null) {
                    Panel {
                        Line(
                            "创建新账本模板",
                            detail = if (android) "在已授权的空白页面中创建" else "在已授权的空白页面中创建数据库",
                            icon = Symbol.Plus,
                        ) {
                            s.host.open("connect/new", "创建模板", true)
                        }
                        Rule(58)
                        Line(
                            "连接已有模板",
                            detail = if (android) "接入其他设备的账本或空模板" else "加入另一台设备的账本，或连接空模板",
                            icon = Symbol.Link,
                            accent = if (android) palette.blue else palette.green,
                        ) {
                            s.host.open("connect/join", "连接模板", true)
                        }
                    }
                    if (!android) Hint("可先在本机记账，无需注册。每台手机分别配置自己的 Notion 内部连接。")
                } else {
                    Panel {
                        Line(
                            "已连接",
                            link.book.take(8),
                            last?.let { "上次同步 ${it.date} ${it.time.toString().take(5)}" }
                                ?: "等待首次同步",
                            Symbol.Cloud,
                            palette.green,
                        )
                        Rule()
                        Line("本机流水", "${b.entries.size} 笔")
                        Rule()
                        Line("待上传", "${b.unsent} 条")
                        Rule()
                        Line("断开连接", destructive = true, arrow = false) { confirm = "ledger" }
                    }
                    Hint("可在其他手机粘贴以下数据库 ID 并加入同一账本。")
                    SelectionContainer {
                        Label(
                            link.database,
                            14,
                            palette.blue,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        )
                    }
                    Gap(14)
                }
            }
            if (link != null || s.legacyLink != null)
                Action(if (s.busy) "同步中" else "立即完整同步", icon = Symbol.Repeat, enabled = !s.busy) {
                    s.sync(true)
                }
            if (b.conflictCount > 0 || doubtful.isNotEmpty()) Section("需要核对")
        }
        items(b.conflicts, key = { it.id }) { doc ->
            Panel {
                Line(doc.current.item.label(), "选择版本", describe(doc.current, b, s.mask)) {
                    s.host.open("resolve/${doc.id}", "处理冲突", true)
                }
            }
            Gap()
        }
        items(b.receiptConflicts.keys.toList(), key = { "claim/$it" }) { key ->
            val rows = b.receiptConflicts.getValue(key)
            Panel {
                Line(
                    "同一期次存在多笔确认",
                    "核对",
                    rows.first().occurrence.orEmpty().substringAfterLast('@'),
                ) {
                    s.host.open("claim/$key", "核对到账", true)
                }
            }
            Gap()
        }
        items(doubtful, key = { it.id }) { doc ->
            Panel {
                Line("创建结果未确认", "核对", describe(doc.current, b, s.mask)) {
                    confirm = "retry/${doc.id}"
                }
            }
            Gap()
        }
    }
    correction?.let { plan ->
        Confirm("将负数收入改为支出？", plan.confirmation(s.mask), "确认改为支出", false, { correction = null }) {
            correction = null
            s.correctIncome(plan)
        }
    }
    if (confirm != "") {
        val retry = confirm.startsWith("retry/")
        Confirm(
            if (retry) "已确认 Notion 中没有此记录？"
            else if (confirm == "legacy") "忘记旧库连接？" else "断开 Notion 连接？",
            if (retry) "请先完整同步并检查远端。仅当确认不存在时才允许重新创建，避免出现重复页。"
            else if (confirm == "legacy") "将清除本机加密的旧库令牌并停止读取旧库。保留本机账目和新版模板连接。"
            else "将移除本机凭据，继续保留账目。未同步的记录不会上传。",
            if (retry) "允许重新创建" else "断开",
            true,
            { confirm = "" },
        ) {
            val value = confirm
            confirm = ""
            if (retry)
                s.save(close = false) {
                    val current = it.documents.getValue(value.substringAfter('/'))
                    it.replace(current.copy(uncertainCreate = false))
                }
            else s.disconnect(value == "legacy")
        }
    }
}

fun describe(v: Version, b: Book, hide: Boolean): String {
    val state = if (v.removed) "已删除 · " else ""
    fun Long.price(currency: String) =
        if (hide) "•••••• $currency" else "${Money.text(this,currency)} $currency"
    return state +
        when (val item = v.item) {
            is Entry -> {
                val a = b.accounts.find { it.id == item.account }
                "${item.date}  ${item.category} · ${a?.name.orEmpty()}  ${item.minor.price(a?.currency ?: b.settings.base)} ${item.note}"
            }
            is Plan -> "${item.title} · ${item.frequency.label} ${item.minor.price(item.currency)}"
            is Account -> "${item.label} · 期初 ${item.opening.price(item.currency)}"
            is Decision -> "${item.occurrence} ${item.action.name}"
            is Rate -> "${item.currency} / ${item.base} ${Money.quote(item.quote.rate)}"
            is Settings ->
                "${item.base} · ${item.zone} · ${(item.incomeTags+item.expenseTags).joinToString("、")}"
            is Legacy -> item.title
        }
}

@Composable
fun ResolveSheet(id: String) {
    val s = app
    val b = s.current
    val doc = b.documents[id]
    val other = doc?.remote
    Editor("版本核对") {
        if (other == null) Hint("已处理")
        else {
            Hint("核对前沿用上次同步的结果，首次冲突的记录暂不计入统计。")
            listOf("本机版本" to doc.current, "Notion 版本" to other).forEachIndexed { i, (label, v) ->
                Gap()
                Panel { Line(label, detail = describe(v, b, s.mask)) }
                Gap()
                Action("保留$label", secondary = true) {
                    s.save { live ->
                        require(live.documents[id] == doc) { "记录已更新，请重新核对" }
                        live.resolveConflict(id, i == 0)
                    }
                }
            }
        }
    }
}

@Composable
fun ClaimsSheet(key: String) {
    val s = app
    val b = s.current
    val entries = b.receiptConflicts[key].orEmpty()
    var select by remember { mutableStateOf("") }
    Editor("核对重复确认") {
        Hint("两次操作关联了相同期次和分笔，目前均未计入余额。请选择保留的收入，或确认是独立到账。")
        entries.forEach { e ->
            Panel {
                Line(
                    e.category,
                    if (s.mask) "••••" else Money.text(e.minor, b.account(e.account).currency),
                    "${e.date} · ${b.account(e.account).label} ${e.note}",
                )
                TextAction("仅保留这笔") { select = e.id }
            }
            Gap()
        }
        if (entries.size > 1) Action("全部作为不同分笔入账", secondary = true) { select = "all" }
    }
    if (select.isNotBlank())
        Confirm(
            "确认处理方式？",
            if (select == "all") "每笔收入都将计入余额。" else "其余记录移至最近删除，可恢复。",
            if (!LocalAndroid.current) "确认" else if (select == "all") "全部入账" else "仅保留所选收入",
            cancel = { select = "" },
        ) {
            val keep = select.takeIf { it != "all" }
            select = ""
            s.save { book ->
                require(book.receiptConflicts[key] == entries) { "冲突内容有变化，请重新核对" }
                book.resolveInstallments(key, keep)
            }
        }
}

@Composable
fun ConnectSheet(mode: String) {
    val s = app
    if (mode == "original") {
        OriginalSetupSheet()
        return
    }
    if (mode == "legacy") {
        LegacySheet()
        return
    }
    val create = mode == "new"
    var token by remember { mutableStateOf("") }
    var link by remember { mutableStateOf("") }
    var sources by remember { mutableStateOf<List<Source>>(emptyList()) }
    var source by remember { mutableStateOf("") }
    var snapshot by remember { mutableStateOf<Snapshot?>(null) }
    var issue by remember { mutableStateOf("") }
    var created by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf(false) }
    val target = snapshot
    val remote = target?.remote
    val replaces = remote != null && remote.settings.bookId != s.current.settings.bookId
    fun reset() {
        sources = emptyList()
        source = ""
        snapshot = null
        s.lastError = ""
    }
    fun inspect() {
        s.network("正在检查权限与字段") {
            val api = s.client(token)
            if (create && created.isBlank()) {
                val (db, ds) = api.create(link)
                created = db
                source = ds
                try {
                    api.createViews(db, ds)
                } catch (_: ConnectionError) {
                    issue = "数据库已创建，部分视图未创建，可在 Notion 中补充。"
                }
            }
            if (source.isBlank()) {
                sources = api.discover(created.ifBlank { link })
                if (sources.size == 1) source = sources.first().id else return@network
            }
            val result = api.inspect(created.ifBlank { link }, source)
            result.remote // Validate before displaying or offering to replace the local book.
            snapshot = result
        }
    }
    fun enable() {
        s.network("正在保存连接") {
            s.connect(requireNotNull(target), token, replaces)
            s.notifyUser("已连接，正在同步")
            token = ""
            s.host.close()
        }
    }
    SheetStep(target, ::reset) { visible ->
        Editor(if (visible != null) "连接预览" else if (create) "创建模板" else "连接模板") {
            if (visible == null) {
                Label("授权个人连接", 19, weight = semi, modifier = Modifier.padding(8.dp))
                Hint(
                    "在 Notion 中新建内部连接，将它添加到" +
                        when {
                            create -> "一个空白页面，并允许读取、插入和更新内容。"
                            else -> "新版数据库，并允许读取、插入和更新内容。"
                        }
                )
                if (token.isBlank())
                    TextAction("打开 Notion 开发者门户") { s.host.openNotionConnections() }
                if (s.legacyLink != null && token.isEmpty())
                    TextAction("使用本机已验证的旧库令牌") {
                        token = s.host.secret("legacy").orEmpty()
                        reset()
                    }
                Panel {
                    Input("内部连接令牌", token, "仅存入本机安全凭据库", secure = true) {
                        token = it
                        reset()
                    }
                    if (created.isBlank()) {
                        Rule()
                        Input(
                            if (create) "空白父页面的链接" else "数据库链接或 ID",
                            link,
                            "https://www.notion.so/…",
                        ) {
                            link = it
                            reset()
                        }
                    }
                    if (sources.size > 1) {
                        Rule()
                        Picker("数据源", source, sources.map { it.id to it.title }) { source = it }
                    }
                }
                Gap()
                Action(
                    if (create && created.isEmpty()) "在此页创建模板" else "只读检查",
                    enabled = token.isNotBlank() && link.isNotBlank(),
                ) {
                    if (create && created.isEmpty()) confirmation = true else inspect()
                }
                if (create) Hint("创建一个独立数据库，用于存放账户、收支、计划、报价和修订信息。若网络中断，请先在父页面查找已创建的库。")
            }
            if (s.busy) Hint(s.progress, palette.blue)
            if (s.lastError.isNotBlank()) Hint(s.lastError, palette.red)
            if (created.isNotBlank()) {
                Hint("已创建数据库，以下 ID 可复制到其他设备。")
                SelectionContainer { Label(created, 14, palette.blue) }
            }
            if (issue.isNotBlank()) Hint(issue, palette.orange)
            if (visible != null) {
                val remote = visible.remote
                Section("Notion 账本")
                if (remote != null) PreviewPanel(remote) else Hint("空白模板，连接后将上传本机账本。")
                Section("本机账本")
                PreviewPanel(s.current)
                Gap()
                if (replaces) Hint("这是另一账本。加入将替换本机内容，保留上一份本机副本。可先在设置导出备份。", palette.orange)
                Action(if (replaces) "加入并替换本机账本" else "确认启用同步", enabled = !s.busy) {
                    if (replaces) confirmation = true else enable()
                }
            }
        }
    }
    if (confirmation)
        Confirm(
            if (target == null) "在此页面创建新库？" else "替换本机账本？",
            if (target == null) "只会新建模板，不修改旧库。" else "当前未上传的记录将保留在本机回退副本中。",
            if (LocalAndroid.current) {
                if (target == null) "创建模板" else "替换本机账本"
            } else if (target == null) "创建" else "替换",
            target != null,
            { confirmation = false },
        ) {
            confirmation = false
            if (target == null) inspect() else enable()
        }
}

@Composable
private fun LegacySheet() {
    val s = app
    val form = remember(s) { LegacyAccess(s) }
    val reading = form.readingBackup || form.backupOffer != null
    val snapshot = if (reading || form.preview != null) form.preview to form.backupOffer else null
    SheetStep(snapshot, { if (reading) form.cancelBackup() else form.reset() }) { detail ->
        val history = detail?.first
        val offer = detail?.second
        Editor(
            when {
                history != null -> "检查结果"
                detail != null -> "1.0 备份预览"
                else -> "旧库检查"
            }
        ) {
            if (s.busy) Hint(s.progress, palette.blue)
            if (s.lastError.isNotBlank()) Hint(s.lastError, palette.red)
            if (detail != null && history == null && offer == null) {
                Section("读取 1.0 备份")
                Hint("正在本机检查文件，不会上传。")
                TextAction("取消") { form.cancelBackup() }
                return@Editor
            }
            if (offer != null) {
                Section("1.0 备份预览")
                Panel {
                    offer.status.forEachIndexed { index, (key, value) ->
                        if (index > 0) Rule()
                        Line(key, value)
                    }
                }
                Hint(
                    form.backupPreviewHint,
                    if (offer.usable) palette.secondary else palette.orange,
                )
                if (offer.usable) {
                    Action("确认填入") { form.confirmBackup() }
                    Gap()
                }
                Action("取消", secondary = true) { form.cancelBackup() }
                return@Editor
            }
            if (history == null) {
                if (!form.backupApplied) {
                    Section("本机旧版配置")
                    Panel {
                        form.status.forEachIndexed { index, (key, value) ->
                            if (index > 0) Rule()
                            Line(key, value)
                        }
                    }
                }
                Hint(form.setupHint)
                if (form.canPickBackup) {
                    if (form.backupApplied) {
                        TextAction("撤销填入") { form.undoBackup() }
                    } else {
                        Action("从 1.0 备份读取", secondary = true, icon = Symbol.Folder) {
                            form.chooseBackup()
                        }
                        Hint("选择自己的 1.0 工程 ZIP 或安装包 APK。文件仅在本机读取，不会上传。")
                        if (form.backupError.isNotBlank()) Hint(form.backupError, palette.red)
                    }
                }
                Panel {
                    if (form.backupHasToken) Line("内部连接令牌", "来自 1.0 备份")
                    else
                        Input("内部连接令牌", form.token, "仅存入本机安全凭据库", secure = true) { form.token = it }
                    Rule()
                    if (form.backupHasDatabase) {
                        Line("交易库", "来自 1.0 备份")
                        Rule()
                        Line("改填账本链接") { form.editBackupLink() }
                    } else Input("账本首页或交易库链接", form.link, "可留空，或粘贴链接、ID") { form.link = it }
                }
                Gap()
                if (form.sources.isNotEmpty()) {
                    Section("选择要只读接入的明细库")
                    Panel {
                        form.sources.forEachIndexed { index, source ->
                            if (index > 0) Rule()
                            SwitchLine(
                                source.title,
                                source.id in form.selected,
                                source.suggested?.let { "建议方向 · ${it.label}" }.orEmpty(),
                            ) {
                                form.toggle(source.id)
                            }
                        }
                    }
                    Gap()
                }
                if (!form.hasToken) TextAction("打开 Notion 开发者门户") { s.host.openNotionConnections() }
                val find = form.sources.isEmpty() && !form.hasDatabase
                if (LocalAndroid.current && form.sources.size == 1) Hint("只找到一个明细库，请检查另一张表的连接权限。")
                Action(
                    if (find) "查找已授权的旧库" else "只读检查",
                    enabled =
                        form.hasToken && (form.sources.isEmpty() || form.selected.isNotEmpty()),
                ) {
                    form.inspect()
                }
                if (!find) TextAction("查找已授权的旧库", enabled = form.hasToken) { form.search() }
                Hint("仅显示已授权的明细库。若缺少部分来源，请在 Notion 给原始明细库添加连接。关联视图无需修改。")
            } else {
                Section("只读检查结果")
                Panel {
                    history.link.sources.forEach { item ->
                        Line(
                            item.title,
                            "${history.rows.count { it.source == item.source }} 笔",
                            item.suggested?.let { "建议方向 · ${it.label}" }.orEmpty(),
                        )
                        Rule()
                    }
                    Line("记录总数", "${history.rows.size} 笔")
                    Line("缺少日期", "${history.rows.count { it.day == null }} 笔")
                    Line("缺少金额", "${history.rows.count { it.amount.isBlank() }} 笔")
                    Line("总结关联", history.relations.keys.joinToString("、").ifBlank { "未识别" })
                }
                history.warnings.forEach { Hint(it, palette.orange) }
                Hint("接入后只会读取所选明细库。待你核对日期、账户和收支方向后再入账。")
                Action("接入并等待核对") { form.enable() }
            }
        }
    }
}

@Composable
fun LegacyReview() {
    val s = app
    val form = remember(s) { LegacyReviewForm(s) }
    val source = form.source
    val batch = form.batch
    val single = form.single
    val issues = form.showingIssues
    val selected = form.selection
    var confirmation by remember { mutableStateOf<LegacyImport?>(null) }
    var deletion by remember { mutableStateOf<LegacyTrash?>(null) }
    @Composable
    fun directionPicker() {
        if (form.fixedDirection) {
            Line(form.directionTitle, form.postingDirection?.label.orEmpty())
            return
        }
        Picker(
            form.directionTitle,
            form.direction?.label.orEmpty(),
            listOf("支出", "收入").options(),
            onPick = form::selectDirection,
        )
    }
    @Composable
    fun submit() {
        if (selected != null && selected.replacements > 0)
            Hint("其中 ${selected.replacements} 笔会更新本机已有记录。", palette.orange)
        Action(form.button, enabled = form.canCommit) {
            if (selected == null) return@Action
            if (selected.replacements == 0) form.commit(selected) else confirmation = selected
        }
    }
    SheetStep(single, { form.select(null) }, label = "返回核对列表") { visible ->
        Editor(
            if (visible == null) "旧账核对" else "核对流水",
            footer = {
                if (source != null && !form.selectionChanged && (visible != null || !issues)) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Column(
                            Modifier.widthIn(max = 680.dp)
                                .fillMaxWidth()
                                .padding(horizontal = pageInset, vertical = 10.dp)
                        ) {
                            submit()
                        }
                    }
                }
            },
        ) {
            if (source == null) {
                Hint("旧账已全部核对")
                return@Editor
            }
            if (form.selectionChanged) {
                Hint("这笔旧账已变化，请重新选择记录。")
                Action("返回核对列表") { form.select(null) }
                return@Editor
            }
            if (visible != null) {
                val single = visible
                Panel {
                    Line(single.caption, form.price(single), single.problems(form.account.currency))
                    if (single.amountProblem(form.account.currency) != null) {
                        Rule()
                        Field(
                            form.amount,
                            "核实金额 · ${form.priceHint}",
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            decimal = true,
                            label = "核实金额",
                        ) {
                            form.amount = it
                        }
                    }
                    Rule()
                    DateLine("发生日期", form.date.ifBlank { single.day?.toString().orEmpty() }) {
                        form.date = it
                    }
                    Rule()
                    Line("账户与币种", form.account.label)
                    Rule()
                    directionPicker()
                }
                Hint(form.correctionHint)
                form.trashRequest?.let { request ->
                    Panel {
                        Line(
                            "删除记录",
                            destructive = form.canDelete,
                            arrow = false,
                            onTap = if (form.canDelete) ({ deletion = request }) else null,
                        )
                    }
                }
                return@Editor
            }
            Panel {
                if (form.sources.size > 1)
                    Picker(
                        "明细库",
                        source.source,
                        form.sources.map { it.source to it.title },
                        onPick = form::selectSource,
                    )
                else Line("明细库", source.title)
                Rule()
                Picker("按分类", form.tag, form.tags.options(), "全部", form::selectTag)
                Rule()
                Picker("按月份", form.month, form.months.options(), "全部", form::selectMonth)
                Rule()
                Picker(
                    "账户与币种",
                    form.account.id,
                    form.accounts.choices(),
                    onPick = form::selectAccount,
                )
                Rule()
                directionPicker()
            }
            Gap()
            if (batch.ready.isNotEmpty() && batch.issues.isNotEmpty()) {
                Segment(form.counts, if (issues) 1 else 0) { form.showIssues(it == 1) }
                Gap()
            }
            if (batch.issues.isNotEmpty()) {
                if (issues)
                    Hint(
                        if (LocalAndroid.current && batch.ready.isNotEmpty())
                            "${form.reasonSummary}。核对前不计入余额。"
                        else "待处理 ${batch.issues.size} 笔。${form.reasonSummary}。点一笔核对，暂不计入余额。",
                        palette.orange,
                    )
                else Hint("本次跳过 ${form.reasonSummary}。", palette.orange)
            }
            if (!issues) {
                Panel {
                    form.summary.forEachIndexed { index, (title, amount) ->
                        if (index > 0) Rule()
                        Line(title, amount)
                    }
                }
                Hint(form.summaryHint)
                Gap()
            }
            val rows = form.visible
            if (rows.isEmpty()) Hint("当前筛选范围内没有记录")
            val pages = rows.indices.step(40).toList()
            var offset by remember(rows) { mutableIntStateOf(0) }
            if (pages.size > 1) {
                Panel {
                    Picker(
                        "共 ${rows.size} 条",
                        offset.toString(),
                        pages.mapIndexed { i, start ->
                            start.toString() to "第 ${i + 1} 页"
                        },
                    ) {
                        offset = it.toInt()
                    }
                }
                Gap()
            }
            if (rows.isNotEmpty())
                Panel {
                    rows.subList(offset, minOf(offset + 40, rows.size)).forEachIndexed { i, row ->
                        if (i > 0) Rule()
                        Line(row.caption, form.price(row), form.subtitle(row)) { form.select(row) }
                    }
                }
        }
    }
    deletion?.let { request ->
        Confirm(
            request.title,
            request.message,
            request.action,
            destructive = true,
            cancel = { deletion = null },
        ) {
            deletion = null
            form.delete(request)
        }
    }
    confirmation?.let { request ->
        Confirm(
            "更新已导入的记录？",
            "本次导入 ${request.rows.size} 笔，其中 ${request.replacements} 笔会替换本机对应流水。",
            "确认更新",
            cancel = { confirmation = null },
        ) {
            confirmation = null
            form.commit(request)
        }
    }
}
