package com.RichardLiu.notionaccounting

import accounting.model.*
import accounting.sync.*
import accounting.ui.*

internal fun GlassPage.reviewScreen() {
    val form = remember("review") { LegacyReviewForm(s) }
    val source = form.source
    if (source == null) {
        hint("旧账已全部核对")
        action("完成") { s.host.close() }
        return
    }
    if (form.selectionChanged) {
        step("核对流水") { form.select(null) }
        hint("这笔旧账已变化，请重新选择记录。")
        action("返回核对列表") { form.select(null) }
        return
    }
    val single = form.single
    val batch = form.batch
    val selected = form.selection
    val issues = form.showingIssues
    if (single == null) {
        group {
            if (form.sources.size > 1) {
                picker(
                    "明细库",
                    source.source,
                    form.sources.map { it.source to it.title },
                    form::selectSource,
                )
            } else line("明细库", source.title)
            picker("按分类", form.tag, listOf("" to "全部") + form.tags.options(), form::selectTag)
            picker("按月份", form.month, listOf("" to "全部") + form.months.options(), form::selectMonth)
            picker(
                "账户与币种",
                form.account.id,
                form.accounts.choices(),
                form::selectAccount,
            )
            if (form.fixedDirection)
                line(form.directionTitle, form.postingDirection?.label.orEmpty())
            else
                picker(
                    form.directionTitle,
                    form.direction?.label.orEmpty(),
                    listOf("支出", "收入").options(),
                    form::selectDirection,
                )
        }
        if (batch.ready.isNotEmpty() && batch.issues.isNotEmpty())
            segment(form.counts, if (issues) 1 else 0) { form.showIssues(it == 1) }
        if (batch.issues.isNotEmpty()) {
            if (issues) {
                if (batch.ready.isEmpty()) section("待处理 · ${batch.issues.size} 笔")
                hint("${form.reasonSummary}。核对前不计入余额。", "orange")
            } else {
                hint("本次跳过 ${form.reasonSummary}。", "orange")
            }
        }
        if (!issues) {
            group { form.summary.forEach { (label, amount) -> line(label, amount) } }
            hint(form.summaryHint)
        }
        if (form.visible.isEmpty()) hint("当前筛选范围内没有记录")
        paged(form.visible, "review:${source.source}:${form.month}:${form.tag}:$issues") { slice ->
            group {
                slice.forEach { row ->
                    line(row.caption, form.price(row), form.subtitle(row)) {
                        form.select(row)
                    }
                }
            }
        }
    } else {
        step("核对流水") { form.select(null) }
        section("${single.caption} · ${single.day ?: "缺少日期"}")
        group {
            line("原始金额", form.price(single), single.problems(form.account.currency))
            if (form.correctingAmount)
                input("核实金额", form.amount, form.priceHint, "decimal") { form.amount = it }
            dateLine("发生日期", form.displayedDate) { form.date = it }
            line("账户与币种", form.account.label)
            if (form.fixedDirection)
                line(form.directionTitle, form.postingDirection?.label.orEmpty())
            else
                picker(
                    "收支方向",
                    form.direction?.label.orEmpty(),
                    listOf("支出", "收入").options(),
                    form::selectDirection,
                )
        }
        hint(form.correctionHint)
        form.trashRequest?.let { request ->
            group {
                line("删除记录", tone = "red", enabled = form.canDelete, plain = true) {
                    confirm(request.title, request.message, request.action, danger = true) {
                        form.delete(request)
                    }
                }
            }
        }
    }
    if (single != null || !issues) {
        if (selected != null && selected.replacements > 0)
            hint("其中 ${selected.replacements} 笔会更新本机已有记录。", "orange")
        sticky(form.button, enabled = form.canCommit) {
            if (selected == null) return@sticky
            if (selected.replacements == 0) form.commit(selected)
            else
                confirm(
                    "更新已导入的记录？",
                    "本次导入 ${selected.rows.size} 笔，其中 ${selected.replacements} 笔会替换本机对应流水。",
                    "确认更新",
                ) {
                    form.commit(selected)
                }
        }
    }
}

internal fun GlassPage.versionScreen(id: String) {
    val book = s.current
    val document = book.documents[id]
    val remote = document?.remote
    if (remote == null) {
        unavailable("已处理")
        return
    }
    hint("核对前沿用上次同步结果，首次冲突的记录暂不计入统计。")
    for ((title, version) in listOf("本机版本" to document.current, "Notion 版本" to remote)) {
        line(title, detail = describe(version, book, s.mask))
        action("保留$title", "secondary", !s.saving) {
            s.save {
                require(it.documents[id] == document) { "记录已更新，请重新检查" }
                it.resolveConflict(id, version === document.current)
            }
        }
    }
}

internal fun GlassPage.claimsScreen(key: String) {
    val book = s.current
    val rows = book.receiptConflicts[key].orEmpty()
    if (rows.isEmpty()) {
        unavailable("已处理")
        return
    }
    fun resolve(keep: String?) {
        confirm(
            "确认处理方式？",
            if (keep == null) "每笔收入都将计入余额。" else "其余记录移至最近删除，可恢复。",
            if (keep == null) "全部入账" else "仅保留所选收入",
        ) {
            s.save { latest ->
                require(latest.receiptConflicts[key] == rows) { "冲突有变化，请重新核对" }
                latest.resolveInstallments(key, keep)
            }
        }
    }
    hint("这些收入关联了同一期次和分笔。请保留其中一笔，或确认是独立到账。")
    for (entry in rows) {
        val account = book.account(entry.account)
        line(
            entry.category,
            s.display(entry.minor, account.currency),
            "${entry.date} · ${account.label} ${entry.note}",
        )
        action("仅保留这笔", "secondary", !s.saving) { resolve(entry.id) }
    }
    sticky("全部作为不同分笔入账", enabled = !s.saving) { resolve(null) }
}
