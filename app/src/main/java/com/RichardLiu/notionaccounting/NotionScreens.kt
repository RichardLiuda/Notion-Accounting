package com.RichardLiu.notionaccounting

import accounting.model.*
import accounting.sync.*
import accounting.ui.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.time.Instant
import kotlinx.datetime.*

internal fun GlassPage.notionScreen(route: String): Boolean {
    val arg = route.substringAfter('/', "")
    when (route.substringBefore('/')) {
        "sync" -> syncScreen()
        "connect" ->
            when (arg) {
                "legacy" -> recoverScreen()
                "original" -> originalSetupScreen()
                else -> templateScreen(arg == "new")
            }
        "originalConflict" -> originalConflictScreen(arg)
        "legacyReview" -> reviewScreen()
        "resolve" -> versionScreen(arg)
        "claim" -> claimsScreen(arg)
        else -> return false
    }
    return true
}

internal fun GlassPage.progress() {
    if (s.busy) hint(s.progress)
    if (s.lastError.isNotBlank()) hint(s.lastError, "red")
}

private fun GlassPage.syncScreen() {
    val book = s.current
    val ledger = s.connection
    val previous = s.previousNotion
    val history = s.legacyLink
    val uncertain = book.documents.values.filter { it.uncertainCreate }
    fun disconnect(old: Boolean) {
        confirm(
            if (old) "断开旧库连接？" else "断开新版同步？",
            "移除这项连接的本机凭据。已保存的账目会留在本机，Notion 中的内容保持原样。",
            "断开",
            true,
        ) {
            s.disconnect(old)
        }
    }
    progress()
    if (s.incomeCorrections.isNotEmpty()) {
        section("负数收入待核对")
        group {
            for (plan in s.incomeCorrections) {
                line(
                    "改为支出 · ${plan.count} 笔",
                    plan.amountText(s.mask),
                    enabled = !s.saving && !s.busy,
                    tone = "orange",
                ) {
                    confirm("将负数收入改为支出？", plan.confirmation(s.mask), "确认改为支出", false) {
                        s.correctIncome(plan)
                    }
                }
            }
        }
    }
    if (s.originalMode && history != null) {
        originalStatus(history)
    } else {
        section("旧版账本")
        group {
            if (history != null && ledger == null)
                line("启用原库双向同步", detail = "沿用已保存的连接，先预览待上传笔数", icon = "Repeat", tone = "blue") {
                    s.host.open("connect/original", "原库双向同步", true)
                }
            line(
                if (history == null) "只读接入旧库" else "管理旧库连接",
                detail =
                    when {
                        history != null -> "已连接 ${history.sources.size} 个明细库"
                        previous.found -> "已找到本机旧版配置"
                        else -> "粘贴账本链接或用令牌查找"
                    },
                icon = "Folder",
            ) {
                s.host.open("connect/legacy", "旧库检查", true)
            }
            if (book.legacy.isNotEmpty())
                line("待核对", "${book.legacy.size} 笔", icon = "Clock", tone = "orange") {
                    s.host.open("legacyReview", "旧账核对", true)
                }
            if (history != null || previous.sealed)
                line(
                    if (history != null) "断开旧库连接" else "忘记已保存的旧库令牌",
                    tone = "danger",
                    plain = true,
                    enabled = !s.busy,
                ) {
                    disconnect(true)
                }
        }
        hint(legacyScope(ledger != null))
        section("新版模板")
        if (ledger == null) {
            group {
                line("创建新账本模板", detail = "在已授权的空白页面中创建", icon = "Plus", tone = "blue") {
                    s.host.open("connect/new", "创建模板", true)
                }
                line("连接已有模板", detail = "接入其他设备的账本或空模板", icon = "Link") {
                    s.host.open("connect/join", "连接模板", true)
                }
            }
        } else {
            val last =
                ledger.lastSync
                    .takeIf { it > 0 }
                    ?.let {
                        Instant.fromEpochMilliseconds(it)
                            .toLocalDateTime(TimeZone.of(book.settings.zone))
                    }
            group {
                line(
                    "已连接",
                    ledger.book.take(8),
                    last?.let { "上次同步 ${it.date} ${it.time.toString().take(5)}" } ?: "等待首次同步",
                    "Cloud",
                )
                line("本机流水", "${book.entries.size} 笔")
                line("待上传", "${book.unsent} 条")
                copyDatabase(ledger.database)
                line("断开连接", tone = "danger", plain = true, enabled = !s.busy) { disconnect(false) }
            }
        }
    }
    if (history != null || ledger != null) {
        sticky(if (s.busy) "同步中" else "立即完整同步", enabled = !s.busy, icon = "Repeat") { s.sync(true) }
    }
    if (book.conflictCount > 0 || uncertain.isNotEmpty()) section("需要核对")
    paged(book.conflicts, "conflicts") { slice ->
        slice.forEach { doc ->
            line(doc.current.item.label(), "选择版本", describe(doc.current, book, s.mask)) {
                s.host.open("resolve/${doc.id}", "处理冲突", true)
            }
        }
    }
    book.receiptConflicts.forEach { (id, rows) ->
        line("同一期次有多笔确认", "核对", rows.first().occurrence.orEmpty().substringAfterLast('@')) {
            s.host.open("claim/$id", "核对到账", true)
        }
    }
    uncertain.forEach { doc ->
        line("创建结果未确认", "核对", describe(doc.current, book, s.mask)) {
            confirm(
                "已确认远端没有这条记录？",
                "请先完整同步并在 Notion 核对，重复创建会产生重复记录。",
                "允许重新创建",
                true,
            ) {
                s.save(close = false) { latest ->
                    require(latest.documents[doc.id] == doc) { "记录已更新，请重新检查" }
                    latest.replace(doc.copy(uncertainCreate = false))
                }
            }
        }
    }
}

private fun GlassPage.copyDatabase(database: String) {
    line("复制数据库 ID", detail = "可用于在另一台设备上接入此账本", icon = "Link", tone = "blue") {
        model.copyText?.invoke("数据库 ID", database)
    }
}

private fun GlassPage.connectionStatus(items: List<Pair<String, String>>) {
    group {
        items.forEach { (label, value) ->
            line(label, value, tone = if (value == "未找到") "secondary" else "green")
        }
    }
}

private fun GlassPage.backupPreview(form: LegacyAccess) {
    step("1.0 备份预览") { form.cancelBackup() }
    val offer = form.backupOffer
    if (offer == null) {
        title = "读取 1.0 备份"
        hint("正在本机读取 1.0 备份…", "blue")
        line("取消", tone = "blue", plain = true) { form.cancelBackup() }
        return
    }
    title = "1.0 备份预览"
    section("离线检查结果")
    connectionStatus(offer.status)
    hint(form.backupPreviewHint)
    if (offer.usable) action("确认填入") { form.confirmBackup() }
    action("取消", "secondary") { form.cancelBackup() }
}

private fun GlassPage.recoverScreen() {
    val form = remember("old") { LegacyAccess(s) }
    // Keep the offline preview separate from editable fields and all network actions.
    if (form.readingBackup || form.backupOffer != null) return backupPreview(form)
    val history = form.preview
    if (history != null) step("检查结果", form::reset)
    progress()
    if (history == null) {
        if (!form.backupApplied) {
            section("本机旧版配置")
            connectionStatus(form.status)
        }
        if (form.canPickBackup && !form.backupApplied) {
            line(
                "从 1.0 备份读取",
                detail = "选择工程 ZIP 或 app-debug.apk，先在本机离线预览",
                icon = "Folder",
                tone = "blue",
            ) {
                form.chooseBackup()
            }
            if (form.backupError.isNotBlank()) hint(form.backupError, "red")
        }
        hint(form.setupHint)
        if (form.backupApplied) section("来自 1.0 备份")
        group {
            // A secure input still passes its value to the Android editor. Imported credentials
            // stay in LegacyAccess and are represented only by non-editable status labels.
            if (form.backupHasToken) line("内部连接令牌", "已填入", tone = "green")
            else input("内部连接令牌", form.token, "仅保存在本机", "secure") { form.token = it }
            if (form.backupHasDatabase)
                line("改填账本链接", "交易库已填入", icon = "Link", tone = "blue") {
                    form.editBackupLink()
                }
            else input("账本首页或交易库链接", form.link, "可留空，或粘贴链接、ID") { form.link = it }
            if (form.backupApplied)
                line("撤销填入", icon = "Return", tone = "blue", plain = true) { form.undoBackup() }
        }
        if (form.sources.isNotEmpty()) {
            section("选择要只读接入的明细库")
            group {
                form.sources.forEach { source ->
                    toggle(
                        source.title,
                        source.id in form.selected,
                        source.suggested?.let { "建议方向 · ${it.label}" }.orEmpty(),
                    ) {
                        form.toggle(source.id)
                    }
                }
            }
        }
        if (!form.hasToken)
            line("打开 Notion 开发者门户", icon = "Link", tone = "blue") {
                s.host.openNotionConnections()
            }
        val search = form.sources.isEmpty() && !form.hasDatabase
        // Never reuse a preview button's event key for a network request on the next frame.
        if (!search)
            line("查找已授权的旧库", icon = "Search", tone = "blue", enabled = form.hasToken) {
                form.search()
            }
        if (form.sources.size == 1) hint("只找到一个明细库，请检查另一张表的连接权限。")
        sticky(
            if (search) "查找已授权的旧库" else "只读检查",
            enabled = form.hasToken && (form.sources.isEmpty() || form.selected.isNotEmpty()),
        ) {
            form.inspect()
        }
    } else {
        section("只读检查结果")
        val counts = history.rows.groupingBy { it.source }.eachCount()
        group {
            history.link.sources.forEach { item ->
                line(
                    item.title,
                    "${counts[item.source] ?: 0} 笔",
                    item.suggested?.let { "建议方向 · ${it.label}" }.orEmpty(),
                )
            }
            line("合计", "${history.rows.size} 笔")
            line("缺少日期", "${history.rows.count { it.day == null }} 笔")
            line("缺少金额", "${history.rows.count { it.amount.isBlank() }} 笔")
        }
        history.warnings.forEach { hint(it, "orange") }
        hint("只读取原库。每个明细库核对方向、账户和币种后才计入余额。")
        action("重新选择", "secondary") { form.reset() }
        sticky("接入并等待核对") { form.enable() }
    }
}

private class TemplateForm {
    var token by mutableStateOf("")
    var target by mutableStateOf("")
    var sources by mutableStateOf<List<Source>>(emptyList())
    var source by mutableStateOf("")
    var snapshot by mutableStateOf<Snapshot?>(null)
    var created by mutableStateOf("")
    var note by mutableStateOf("")

    fun invalidate() {
        sources = emptyList()
        source = ""
        snapshot = null
    }
}

private fun GlassPage.templateScreen(create: Boolean) {
    val form = remember("template") { TemplateForm() }
    val snapshot = form.snapshot
    val book = s.current
    fun inspect() {
        s.network("正在检查权限与字段") {
            val api = s.client(form.token)
            if (create && form.created.isBlank()) {
                val (db, source) = api.create(form.target)
                form.created = db
                form.source = source
                try {
                    api.createViews(db, source)
                } catch (_: ConnectionError) {
                    form.note = "数据库已创建，部分视图可在 Notion 中补充。"
                }
            }
            val target = form.created.ifBlank { form.target }
            if (form.source.isBlank()) {
                form.sources = api.discover(target)
                form.source = form.sources.singleOrNull()?.id ?: return@network
            }
            val preview = api.inspect(target, form.source)
            preview.remote
            form.snapshot = preview
        }
    }
    if (snapshot != null) step("连接预览", form::invalidate)
    progress()
    if (form.created.isNotEmpty()) copyDatabase(form.created)
    if (form.note.isNotEmpty()) hint(form.note, "orange")
    if (snapshot == null) {
        section("授权个人连接")
        hint(if (create) "在 Notion 中向内部连接共享一个空白页面，并允许读取、插入和更新。" else "向内部连接共享新版账本数据库，并允许读取、插入和更新。")
        if (form.token.isBlank())
            line("打开 Notion 开发者门户", icon = "Link", tone = "blue") { s.host.openNotionConnections() }
        if (form.token.isBlank() && s.legacyLink != null)
            action("使用本机已验证的旧库令牌", "secondary") {
                form.token = s.host.secret("legacy").orEmpty()
                form.invalidate()
            }
        group {
            input("内部连接令牌", form.token, "仅保存在本机", "secure") {
                form.token = it
                form.invalidate()
            }
            if (form.created.isEmpty()) {
                input(
                    if (create) "空白父页面的链接" else "数据库链接或 ID",
                    form.target,
                    "https://app.notion.com/…",
                ) {
                    form.target = it
                    form.invalidate()
                }
            }
            if (form.sources.size > 1) {
                picker("数据源", form.source, form.sources.map { it.id to it.title }) {
                    form.source = it
                }
            }
        }
        val new = create && form.created.isBlank()
        if (new) hint("单独创建数据库，保留原有明细和总结。若创建时网络中断，请先检查父页面，避免重复创建。")
        sticky(
            if (new) "在此页创建模板" else "只读检查",
            enabled =
                form.token.isNotBlank() &&
                    form.target.isNotBlank() &&
                    (form.sources.size < 2 || form.source.isNotBlank()),
        ) {
            if (new) confirm("创建新版账本？", "将在此页面添加一个独立数据库及视图。", "创建模板") { inspect() } else inspect()
        }
    } else {
        val remote = snapshot.remote
        val replace = remote != null && book.settings.bookId != remote.settings.bookId
        fun enable() {
            s.network("正在保存连接") {
                require(s.current === book) { "本机账本已更新，请重新检查" }
                s.connect(snapshot, form.token, replace)
                form.token = ""
                if (model.modal?.route == route) s.host.close()
                s.notifyUser("已连接，正在同步")
            }
        }
        section("Notion 账本")
        if (remote == null) hint("空白模板，启用后会上传本机账本。") else previewLedger(remote)
        section("本机账本")
        previewLedger(book)
        if (replace) hint("加入此账本将替换本机数据。保留一份本机回退副本，建议先导出备份。", "orange")
        action("重新检查", "secondary") { form.invalidate() }
        sticky(if (replace) "加入并替换本机账本" else "确认启用同步") {
            if (replace) confirm("替换本机账本？", "现有本机账本将存入上一次回退副本。", "替换本机账本", true) { enable() }
            else enable()
        }
    }
}

private fun GlassPage.previewLedger(book: Book) = group {
    line("本位币", book.settings.base, book.settings.zone)
    line("流水", "${book.entries.size} 笔")
    line("账户", "${book.accounts.size} 个")
    line("收入计划", "${book.plans.size} 项")
}
