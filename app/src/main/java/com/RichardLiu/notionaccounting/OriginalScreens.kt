package com.RichardLiu.notionaccounting

import accounting.model.*
import accounting.sync.*
import accounting.ui.*
import kotlin.time.Instant
import kotlinx.datetime.*

internal fun GlassPage.originalSetupScreen() {
    val form = remember("original") { OriginalSetup(s) }
    val preview = form.preview
    if (preview != null) step("原库同步预览", form::reset)
    progress()
    if (preview == null) {
        section("使用已保存的 Notion 连接")
        group {
            picker("支出", form.expense, form.choices(Direction.EXPENSE)) { form.expense = it }
            picker("收入", form.income, form.choices(Direction.INCOME)) { form.income = it }
            line("查找已授权的明细库", icon = "Search", tone = "blue", enabled = !s.busy) {
                form.search()
            }
        }
        hint(originalScope)
        if (form.accounts.isEmpty()) {
            hint("请先添加或启用一个人民币账户。", "orange")
        } else {
            section("接收原库新增的流水")
            picker("人民币账户", form.account, form.accounts.choices()) { form.account = it }
            hint("已匹配的流水保留原账户。新下载的流水记入这里。")
        }
        hint("这一步只读取明细并统计差异。确认前不会修改本机账目或 Notion。")
        sticky(if (s.busy) "正在核对" else "预览同步", enabled = form.ready && !s.busy) { form.inspect() }
        return
    }
    section("同步范围")
    group {
        preview.link.sources.forEach { line(requireNotNull(it.suggested).label, it.title) }
        line("接收账户", preview.account.name)
    }
    section("首次同步")
    group {
        preview.counts().forEach { (name, count) -> line(name, count) }
    }
    hint(originalScope)
    if (preview.missingKeys > 0)
        hint("会在 ${preview.missingKeys} 个明细库中各添加一个文本列「NA 流水ID」防止重复上传。已有列、视图和公式保持不变。")
    hint(
        originalWarning,
        if (preview.queue.trash.isNotEmpty() || preview.merge.deleted > 0) "orange" else "normal",
    )
    sticky(preview.confirmTitle, enabled = !s.busy) {
        if (preview.queue.trash.isEmpty() && preview.merge.deleted == 0) form.confirm()
        else
            confirm(
                "确认同步删除？",
                "Notion 的 ${preview.queue.trash.size} 页和本机的 ${preview.merge.deleted} 笔将移入各自回收站。",
                "启用并同步",
                true,
                action = form::confirm,
            )
    }
}

internal fun GlassPage.originalStatus(history: LegacyLink) {
    val config = requireNotNull(history.original)
    val queue = requireNotNull(s.originalQueue)
    val book = s.current
    val last =
        config.lastSync
            .takeIf { it > 0 }
            ?.let {
                Instant.fromEpochMilliseconds(it).toLocalDateTime(TimeZone.of(book.settings.zone))
            }
    section("原库双向同步")
    group {
        line(
            "已启用",
            detail = last?.let { "上次同步 ${it.date} ${it.time.toString().take(5)}" } ?: "等待首次同步",
            icon = "Cloud",
        )
        for (type in listOf(Direction.EXPENSE, Direction.INCOME)) {
            line(type.label, history.sources.find { it.suggested == type }?.title ?: "仅本机")
        }
        line("接收账户", book.account(config.account).name)
        line(
            "待同步",
            "${queue.pending} 笔",
            if (queue.pending > 0)
                "新增 ${queue.create.size} · 修改 ${queue.revise.size} · 删除 ${queue.trash.size}"
            else "",
        )
        if (queue.relations.isNotEmpty())
            line("待补周月关联", "${queue.relations.size} 笔", tone = "orange")
        if (book.legacy.isNotEmpty())
            line("待核对", "${book.legacy.size} 笔", icon = "Clock", tone = "orange") {
                s.host.open("legacyReview", "旧账核对", true)
            }
    }
    hint(originalScope)
    if (queue.unreadable > 0) hint("${queue.unreadable} 个原页暂不可读，已保留本机记录。请检查页面权限后再完整同步。", "orange")
    if (queue.conflicts.isNotEmpty()) {
        section("冲突 · 等你选择")
        paged(queue.conflicts, "originalConflicts") { rows ->
            for (doc in rows) line(
                doc.current.item.label(),
                "核对",
                describe(doc.current, book, s.mask),
                enabled = !s.busy,
            ) {
                s.host.open("originalConflict/${doc.id}", "选择流水版本", true)
            }
        }
    }
    val check = queue.uncertain + queue.relations.filter { it.original?.summaryPending != null }
    if (check.isNotEmpty()) {
        section("创建结果待核对")
        hint(originalRetryHint, "orange")
        paged(check, "originalRetry") { rows ->
            for (doc in rows) {
                val message = if (doc.original?.uncertain == true) "流水" else "周月总结"
                line(
                    "核对$message",
                    "允许重试",
                    history.retryDescription(doc, book, s.mask),
                    enabled = !s.busy,
                ) {
                    confirm("确认原库没有这项$message？", originalRetryHint, "允许重试", true) {
                        s.save(close = false) { it.retryOriginal(doc) }
                    }
                }
            }
        }
    }
    line("暂停双向同步", tone = "danger", plain = true, enabled = !s.busy) {
        confirm("暂停原库同步？", "恢复为只读，保留连接与页面匹配。未同步的更改继续留在本机。", "暂停", false) {
            s.pauseOriginal()
        }
    }
}

internal fun GlassPage.originalConflictScreen(id: String) {
    val doc = s.current.documents[id]
    val remote = doc?.original?.conflict
    if (doc == null || remote == null || !doc.needsOriginalChoice()) {
        hint("冲突已处理，请返回同步页。")
        return
    }
    val local = doc.originalValue()
    fun choose(keepLocal: Boolean) {
        val selected = if (keepLocal) local else remote
        fun submit() = s.save(success = "已保留所选版本") { it.chooseOriginal(doc, keepLocal) }
        if (selected.removed)
            confirm("确认保留删除？", "移入最近删除后，这笔流水将不再计入收支。", "保留删除", true, action = ::submit)
        else submit()
    }
    group {
        line(doc.choiceLabel(true), detail = local.description(s.mask))
        line(doc.choiceLabel(false), detail = remote.description(s.mask))
    }
    hint(s.originalChoiceHint(doc))
    if (!remote.valid && !remote.removed) hint("原库金额、日期或字段格式无效，可在 Notion 修正后重新同步。", "orange")
    action(doc.localChoiceTitle(), enabled = !s.saving && !s.busy) { choose(true) }
    action(
        doc.remoteChoiceTitle(),
        "secondary",
        !s.saving && !s.busy && (remote.valid || remote.removed),
    ) {
        choose(false)
    }
}
