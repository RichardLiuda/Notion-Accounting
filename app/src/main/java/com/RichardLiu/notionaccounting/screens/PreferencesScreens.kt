package com.RichardLiu.notionaccounting

import accounting.model.*
import accounting.ui.categorySymbol
import accounting.ui.codes
import accounting.ui.network
import accounting.ui.options
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

internal const val GLASS_SETTING_TITLE = "液态玻璃"

internal val MobileModel.glassSettingDetail: String
    get() =
        when {
            useGlass -> "关闭后使用 Compose 流畅模式"
            glassUnavailable -> "UiUi 暂时不可用，已切换到 Compose 流畅模式。开启可重试"
            else -> "当前为 Compose 流畅模式，开启后使用 UiUi"
        }

internal fun GlassPage.settingsScreen() {
    val b = s.current
    toggle(
        GLASS_SETTING_TITLE,
        model.useGlass,
        model.glassSettingDetail,
        action = model::setUseGlass,
    )
    group {
        line("快捷记账", "添加到控制中心", icon = "Plus", tone = "blue") {
            model.tileRequest?.invoke()
        }
        line("付款提醒", model.paymentStatus.summary, icon = "Bell", tone = "orange") {
            model.open("paymentAlerts", "付款提醒", false)
        }
    }
    if (s.demo) {
        line("退出示例账本", detail = "示例中的修改将丢弃", icon = "Star", tone = "orange") { s.demoMode(false) }
    } else {
        val connection =
            when {
                s.originalMode -> "原库双向"
                s.connection != null -> "已连接"
                s.legacyLink != null -> "旧库只读"
                s.previousNotion.found -> "发现旧版配置"
                else -> "本机记账"
            }
        line("Notion 同步", connection, icon = "Cloud", tone = "blue") {
            s.host.open("sync", "Notion 同步", false)
        }
    }
    section("账本")
    group {
        line("账户", "${b.activeAccounts.size} 个", icon = "Wallet") {
            s.host.open("accounts", "账户", false)
        }
        line("计划", "${b.plans.size} 个", "周期收入与到账确认", icon = "Calendar") {
            s.host.open("plans", "计划", false)
        }
        line("账本设置", b.settings.base, icon = "Book") { s.host.open("config", "账本设置", true) }
        line("收支分类", icon = "Bag") { s.host.open("categories", "收支分类", true) }
        line("最近删除", "${b.deleted.size} 笔", icon = "Trash") {
            s.host.open("deleted", "最近删除", false)
        }
    }
    section("偏好")
    group {
        picker("外观", s.appearance.name, Appearance.entries.map { it.name to it.label }) {
            s.chooseTheme(Appearance.valueOf(it))
        }
        toggle("隐藏金额", s.mask, "浏览时隐藏金额，编辑时仍显示") { if (s.mask != it) s.toggleMask() }
        if (!s.demo) toggle("到期提醒", s.reminders, "使用系统通知，不显示金额") { s.setAlerts(it) }
    }
    if (!s.demo) {
        section("本地备份")
        group {
            line("导出账本", "JSON", icon = "Folder") { s.exportBackup() }
            line("从文件恢复", detail = "先预览账本与笔数", icon = "Return") { s.host.chooseBackup() }
            if (s.rollbackAvailable) line("上次替换前的账本", icon = "Clock") { s.previous() }
        }
        hint("备份含账目和计划，不包含连接令牌。文件未加密，请保存在可信位置。")
        line("体验示例账本", detail = "仅在本机练习，不上传到 Notion", icon = "Star", tone = "orange") {
            confirm("打开示例账本？", "将暂时切换到示例，未保存的表单草稿会清空。", "打开") { s.demoMode(true) }
        }
    }
    hint("Notion Accounting")
}

internal fun GlassPage.configurationScreen() {
    val b = s.current
    val original = remember("settings") { b.settings }
    val f = newDraft {
        mapOf(
            "base" to original.base,
            "zone" to original.zone,
            "monday" to original.weekStartsMonday.toString(),
        )
    }
    val zones =
        remember("zones") {
            (listOf(
                    original.zone,
                    TimeZone.currentSystemDefault().id,
                    "Asia/Shanghai",
                    "Asia/Hong_Kong",
                    "UTC",
                ) + TimeZone.availableZoneIds.sorted())
                .distinct()
                .options()
        }
    val converting = b.hasEntryHistory && f["base"] != original.base
    group {
        picker("本位币", f["base"], codes) { f["base"] = it }
        picker("时区", f["zone"], zones) { f["zone"] = it }
        toggle("每周从周一开始", f.flag("monday"), "关闭后每周从周日开始") { f["monday"] = it.toString() }
    }
    hint(
        when {
            s.demo -> "示例账本的修改仅在本次体验生效。"
            !b.hasEntryHistory -> "设置首笔交易前使用的汇总币种。"
            else -> "更换本位币会先预览，再按原币金额与历史汇率另存独立账本，原账本保留在本机回退副本中。"
        }
    )
    if (converting && !s.demo) hint("新账本需重新绑定空模板，原 Notion 库保持不变。", "orange")
    if (s.busy) hint(s.progress)
    commitButton(if (converting) "预览" else "保存", enabled = !s.busy) {
        val next =
            original.copy(base = f["base"], zone = f["zone"], weekStartsMonday = f.flag("monday"))
        require(b.settings == original) { "账本设置有改动，请重新打开" }
        if (!converting) {
            s.save(after = f::discard) { book ->
                require(book.settings == original) { "账本设置有改动，请重新打开" }
                val seed =
                    book.accounts.singleOrNull()?.takeIf {
                        it.name == "现金" &&
                            it.opening == 0L &&
                            book.isBlank() &&
                            it.currency == original.base
                    }
                if (seed != null && next.base != original.base)
                    book.edit(next, seed.copy(currency = next.base))
                else book.edit(next)
            }
        } else if (s.demo) confirmConversion(b, next, b.reprice(next.base), f)
        else
            s.network("正在计算本位币变更") {
                val calculation = withContext(Dispatchers.Default) { b.reprice(next.base) }
                if (
                    model.modal?.route == "config" &&
                        f["base"] == next.base &&
                        f["zone"] == next.zone &&
                        f.flag("monday") == next.weekStartsMonday
                )
                    confirmConversion(b, next, calculation, f)
            }
    }
}

private fun GlassPage.confirmConversion(
    before: Book,
    next: Settings,
    price: Repricing,
    f: LedgerDraft,
) {
    fun Totals.label(code: String) =
        if (s.mask) "金额已隐藏 · 待折算 $missing 笔"
        else "收入 ${Money.text(income,code)}，支出 ${Money.text(expense,code)}，待折算 $missing 笔"
    val old = before.settings.base
    val message =
        "原账 $old · ${price.before.label(old)}\n新账 ${next.base} · ${price.after.label(next.base)}\n原币和账户余额不变。" +
            if (s.demo) "退出示例后自动还原。" else "将断开现有连接，并替换上一次回退副本。"
    confirm("切换到 ${next.base} 新账本？", message, "创建并切换") {
        fun adjusted() =
            price.book.edit(
                price.book.settings.copy(zone = next.zone, weekStartsMonday = next.weekStartsMonday)
            )
        if (s.demo) s.save(after = f::discard) { adjusted() }
        else
            s.network("正在另存账本") {
                val book = withContext(Dispatchers.Default) { adjusted() }
                s.replaceBook(book, expected = before)
                f.discard()
                s.host.close()
                s.notifyUser("已切换本位币，可在设置中恢复原账本")
            }
    }
}

internal fun GlassPage.categoriesScreen() {
    val income = state["income"] == "true"
    val text = state["tag"].orEmpty()
    val settings = s.current.settings
    val tags = if (income) settings.incomeTags else settings.expenseTags
    fun save(values: List<String>) {
        val next =
            if (income) settings.copy(incomeTags = values) else settings.copy(expenseTags = values)
        s.save(close = false, after = { state.remove("tag") }) {
            require(it.settings == settings) { "分类已有变化" }
            it.edit(next)
        }
    }
    segment(listOf("支出", "收入"), if (income) 1 else 0) { state["income"] = (it == 1).toString() }
    group {
        input("新分类", text, "输入新分类") { state["tag"] = it }
        line(
            "添加",
            icon = "Plus",
            tone = "blue",
            plain = true,
            enabled = !s.saving && text.isNotBlank() && text.trim() !in tags,
        ) {
            val latest = state["tag"].orEmpty().trim()
            require(latest.isNotBlank() && latest !in tags) { "请使用新的分类名称" }
            require(latest.length <= 30) { "分类名称请控制在 30 字内" }
            save(tags + latest)
        }
    }
    hint("停用分类后会保留原流水。添加同名分类即可重新启用。")
    paged(tags, "tags:$income") { rows ->
        group {
            for (tag in rows) {
                line(
                    tag,
                    "停用",
                    icon = categorySymbol(tag).name,
                    plain = true,
                    enabled = !s.saving,
                ) {
                    require(tags.size > 1) { "每种类型至少保留一个分类" }
                    confirm("停用「$tag」？", "原流水仍会保留这个分类。", "停用", danger = true) { save(tags - tag) }
                }
            }
        }
    }
}

internal fun GlassPage.deletedScreen() {
    val b = s.current
    if (b.deleted.isEmpty()) hint("目前没有已删除的流水。")
    paged(b.deleted, "trash") { rows ->
        group {
            for (doc in rows) {
                val e = doc.current.item as Entry
                val amount = s.display(e.minor, b.account(e.account).currency)
                line(e.category, amount, "${e.date} · ${e.direction.label}", icon = "Return") {
                    s.host.open("entry/${e.id}", "恢复流水", false)
                }
            }
        }
    }
}

internal fun GlassPage.restoreScreen() {
    val b = s.preview ?: return unavailable("无法读取此备份。")
    group {
        line("本位币", b.settings.base)
        line("流水", "${b.entries.size} 笔")
        line("账户", "${b.accounts.size} 个")
        line("周期计划", "${b.plans.size} 个")
        line("账本编号", b.settings.bookId.take(8))
    }
    hint("将替换本机的 ${s.current.entries.size} 笔流水并断开原连接。当前账本会保留一份本机回退副本。", "orange")
    sticky("用此备份替换本机账本", tone = "danger", enabled = !s.busy && !s.saving) {
        confirm("确认替换本机账本？", "不会更改 Notion 中已有的数据。", "替换", danger = true) {
            require(s.preview === b) { "备份已变化，请重新选择" }
            s.restore()
        }
    }
}
