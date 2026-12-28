package com.RichardLiu.notionaccounting

import accounting.model.*
import accounting.sync.*
import accounting.ui.*
import kotlinx.datetime.LocalDate

/** Never batch records from separate legacy sources, even with matching category labels. */
internal fun GlassPage.reviewScreen() {
    val book = s.current
    val sources = s.legacySources
    val source = sources.find { it.source == state["source"] } ?: sources.firstOrNull()
    if (source == null) {
        hint("旧账已全部核对")
        action("完成") { s.host.close() }
        return
    }
    val pending = book.legacy.filter { it.source == source.source }
    val tag = state["tag"].orEmpty()
    val month = state["month"].orEmpty()
    val id = state["single"].orEmpty()
    val filtered = pending.filter {
        (tag.isBlank() || tag == it.tag) &&
            (month.isBlank() || it.day?.toString()?.take(7) == month)
    }
    val selected = filtered.filter { id.isEmpty() || it.id == id }
    val account =
        book.activeAccounts.find { it.id == state["account"] } ?: book.activeAccounts.first()
    val direction = state["direction"]?.let { Direction.valueOf(it) } ?: source.suggested
    val amount = selected.map { Money.parse(it.amount.removePrefix("-"), account.currency) }
    val date =
        state["day"]?.takeIf { selected.size == 1 && it.isNotBlank() }?.let { LocalDate.parse(it) }
    val invalid =
        selected.indices.count { i ->
            selected[i].day == null && date == null || (amount[i] ?: 0L) <= 0L
        }
    val changed = selected.count { "import:${it.page}" in book.documents }
    fun clear(key: String, value: String) {
        state.remove("day")
        state.remove("single")
        state.remove("openDate")
        state[key] = value
    }
    fun caption(row: Legacy): String = row.description.ifBlank { row.title }.ifBlank { "未命名" }
    fun price(row: Legacy): String = if (s.mask) "••••" else row.amount
    group {
        if (sources.size > 1) {
            picker("明细库", source.source, sources.map { it.source to it.title }) {
                state.clear()
                state["source"] = it
            }
        } else line("明细库", source.title)
        picker(
            "按分类",
            tag,
            listOf("" to "全部") +
                pending.map { it.tag }.filter { it.isNotEmpty() }.distinct().options(),
        ) {
            clear("tag", it)
        }
        picker(
            "按月份",
            month,
            listOf("" to "全部") +
                pending
                    .mapNotNull { it.day?.toString()?.take(7) }
                    .distinct()
                    .sortedDescending()
                    .options(),
        ) {
            clear("month", it)
        }
        picker(
            "逐条核对",
            id,
            listOf("" to "所选范围全部") +
                filtered.map {
                    it.id to "${it.day ?: "缺日期"} · ${caption(it)} · ${price(it)}"
                },
        ) {
            clear("single", it)
        }
        picker("账户与币种", account.id, book.activeAccounts.choices()) { state["account"] = it }
        picker(
            "收支方向",
            direction?.name.orEmpty(),
            listOf(Direction.EXPENSE, Direction.INCOME).map { it.name to it.label },
        ) {
            state["direction"] = it
        }
        if (selected.size == 1) {
            dateLine("发生日期", date?.toString() ?: selected.first().day?.toString().orEmpty()) {
                state["day"] = it
            }
        }
    }
    section("核对范围 · ${selected.size} 笔")
    val total = runCatching {
        amount.filterNotNull().fold(0L) { acc, value -> Math.addExact(acc, value) }
    }
        .getOrNull()
    line("绝对金额合计", total?.let { s.display(it, account.currency) } ?: "请缩小核对范围")
    if (invalid > 0) hint("$invalid 笔缺少有效金额或日期，可逐条补充日期，或在旧库修正后重新读取。", "orange")
    if (changed > 0) hint("其中 $changed 笔在原库有更新，确认后才会替换本机对应记录。", "orange")
    hint("请核对当前明细库的方向和账户币种。按金额绝对值记账，其他明细库不受影响。")
    paged(selected, "preview:${source.source}:$month:$tag:$id") { slice ->
        group {
            slice.forEach { row ->
                line(caption(row), price(row), "${row.day ?: "缺日期"} · ${row.tag}", plain = true) {
                    clear("single", row.id)
                }
            }
        }
    }
    sticky(
        "确认 ${selected.size} 笔${direction?.label.orEmpty()}",
        enabled =
            total != null &&
                !s.saving &&
                selected.isNotEmpty() &&
                invalid == 0 &&
                direction != null,
    ) {
        val type = requireNotNull(direction)
        confirm(
            "确认入账？",
            "把${source.title}的 ${selected.size} 笔记录计入${account.label}的${type.label}。",
            "入账",
        ) {
            s.save(success = "已核对 ${selected.size} 笔") { latest ->
                require(account in latest.activeAccounts) { "账户已更新，请重新核对" }
                latest.importLegacy(selected, account, type, date)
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
        confirm("确认处理方式？", if (keep == null) "每笔收入都将计入余额。" else "其余记录移至最近删除，可恢复。") {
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
