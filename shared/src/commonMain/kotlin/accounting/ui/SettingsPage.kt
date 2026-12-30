package accounting.ui

import accounting.model.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import kotlinx.datetime.*

@Composable
fun SettingsPage(header: (@Composable () -> Unit)? = null) {
    val s = app
    val b = s.current
    var enableDemo by remember { mutableStateOf(false) }
    ScreenList {
        item {
            header?.invoke()
            if (s.demo) {
                Panel {
                    Line("退出示例账本", detail = "示例中的修改将丢弃。", icon = Symbol.Star) {
                        s.host.close()
                        s.demoMode(false)
                    }
                }
            } else {
                Panel {
                    Line(
                        "Notion 同步",
                        when {
                            s.originalMode -> "原库双向"
                            s.connection != null -> "已连接"
                            s.legacyLink != null -> "旧库只读"
                            s.previousNotion.found -> "发现旧版配置"
                            else -> "本机记账"
                        },
                        icon = Symbol.Cloud,
                    ) {
                        s.host.open("sync", "Notion 同步", false)
                    }
                }
            }
            Gap(24)
            Panel {
                Line(
                    "账户",
                    "${b.activeAccounts.size} 个",
                    icon = Symbol.Wallet,
                    accent = palette.green,
                ) {
                    s.host.open(Pages.ACCOUNTS, "账户", false)
                }
                Rule(58)
                Line("计划", "${b.plans.size} 个", icon = Symbol.Calendar) {
                    s.host.open(Pages.PLANS, "计划", false)
                }
                Rule(58)
                Line("账本设置", b.settings.base, icon = Symbol.Book, accent = palette.violet) {
                    s.host.open("config", "账本设置", true)
                }
                Rule(58)
                Line("收支分类", icon = Symbol.Bag, accent = palette.orange) {
                    s.host.open("categories", "收支分类", true)
                }
                Rule(58)
                Line("最近删除", "${b.deleted.size} 笔", icon = Symbol.Trash, accent = palette.red) {
                    s.host.open("deleted", "最近删除", false)
                }
            }
            Gap(24)
            Panel {
                Picker("外观", s.appearance.name, Appearance.entries.map { it.name to it.label }) {
                    s.chooseTheme(Appearance.valueOf(it))
                }
                Rule()
                SwitchLine("隐藏金额", s.mask, "编辑时仍显示金额") { s.toggleMask() }
                if (!s.demo) {
                    Rule()
                    SwitchLine("到期提醒", s.reminders, "通知中不显示金额") { s.setAlerts(it) }
                }
            }
            if (!s.demo) {
                Section("本地备份")
                Panel {
                    Line("导出账本", "JSON", icon = Symbol.Folder) {
                        s.exportBackup()
                    }
                    Rule(58)
                    Line(
                        "从文件恢复",
                        detail = "替换前可预览账本和笔数",
                        icon = Symbol.Return,
                        accent = palette.green,
                    ) {
                        s.host.chooseBackup()
                    }
                    if (s.rollbackAvailable) {
                        Rule(58)
                        Line("上次替换前的账本", icon = Symbol.Clock) { s.previous() }
                    }
                }
                Hint("备份包含账目和计划，不含连接令牌。文件未加密，请妥善保管。")
                Gap(6)
                Panel {
                    Line(
                        "体验示例账本",
                        detail = "独立练习，不上传也不影响当前流水",
                        icon = Symbol.Star,
                        accent = palette.orange,
                    ) {
                        enableDemo = true
                    }
                }
            }
            Gap(16)
            Hint("Notion Accounting")
        }
    }
    if (enableDemo)
        Confirm("打开示例账本？", "将暂时切换到示例，未保存的表单草稿会清空。", "打开", cancel = { enableDemo = false }) {
            enableDemo = false
            s.host.close()
            s.demoMode(true)
        }
}

@Composable
fun BookSheet() {
    val s = app
    val b = s.current
    val original = remember { b.settings }
    val f =
        form("config") {
            mapOf(
                "base" to original.base,
                "zone" to original.zone,
                "monday" to original.weekStartsMonday.toString(),
            )
        }
    var calculation by remember { mutableStateOf<Pair<Book, Repricing>?>(null) }
    val zones = remember {
        (listOf(TimeZone.currentSystemDefault().id, "Asia/Shanghai", "Asia/Hong_Kong", "UTC") +
                TimeZone.availableZoneIds.sorted())
            .distinct()
            .options()
    }
    val converting = b.hasEntryHistory && f["base"] != original.base
    Editor(
        "账本设置",
        f,
        action = if (converting) "预览" else "保存",
        commit = {
            val next =
                original.copy(
                    base = f["base"],
                    zone = f["zone"],
                    weekStartsMonday = f.flag("monday"),
                )
            if (converting) {
                calculation = b to b.reprice(next.base)
            } else
                s.save(after = { f.discard() }) { book ->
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
        },
    ) {
        Panel {
            Picker("本位币", f["base"], codes) { f["base"] = it }
            Rule()
            Picker("时区", f["zone"], zones) { f["zone"] = it }
            Rule()
            SwitchLine("每周从周一开始", f.flag("monday"), "关闭后每周从周日开始") { f["monday"] = it.toString() }
        }
        Hint(
            if (s.demo) "示例账本的调整仅在本次体验期间生效。"
            else if (!b.hasEntryHistory) "设置首笔交易前使用的汇总币种。"
            else "更换本位币会先预览，再按原币金额与历史汇率另存一份独立账本，原账本保留在本机回退副本中。"
        )
        if (converting && !s.demo) Hint("新账本需重新绑定空模板，不会把新旧币种混写到原 Notion 库。")
    }
    calculation?.let { (before, price) ->
        fun Totals.label(code: String) =
            if (s.mask) "金额已隐藏 · 待折算 $missing 笔"
            else "收入 ${Money.text(income,code)}，支出 ${Money.text(expense,code)}，待折算 $missing 笔"
        Confirm(
            "切换到 ${price.book.settings.base} 新账本？",
            "原账 ${original.base} · ${price.before.label(original.base)}\n新账 ${price.book.settings.base} · ${price.after.label(price.book.settings.base)}\n原币和账户余额不变。" +
                if (s.demo) "退出示例后自动还原。" else "将断开现有连接，并替换上一次回退副本。",
            "创建并切换",
            cancel = { calculation = null },
        ) {
            calculation = null
            val adjusted =
                price.book.edit(
                    price.book.settings.copy(zone = f["zone"], weekStartsMonday = f.flag("monday"))
                )
            if (s.demo) s.save(after = { f.discard() }) { adjusted }
            else
                s.network("正在另存账本") {
                    s.replaceBook(adjusted, expected = before)
                    f.discard()
                    s.host.close()
                    s.notifyUser("已切换本位币，可在设置中恢复原账本")
                }
        }
    }
}

@Composable
fun CategorySheet() {
    val s = app
    var index by remember { mutableIntStateOf(1) }
    var text by remember { mutableStateOf("") }
    val settings = s.current.settings
    val tags = if (index == 0) settings.incomeTags else settings.expenseTags
    fun save(values: List<String>) {
        val next =
            if (index == 0) settings.copy(incomeTags = values)
            else settings.copy(expenseTags = values)
        s.save(close = false, after = { text = "" }) {
            require(it.settings == settings) { "分类已有变化" }
            it.edit(next)
        }
    }
    Editor("收支分类") {
        Segment(listOf("收入", "支出"), index) { index = it }
        Gap()
        Panel {
            Row(
                Modifier.padding(start = 16.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Field(text, "输入新分类", Modifier.weight(1f), limit = 30) { text = it }
                TextAction("添加", enabled = text.isNotBlank() && text.trim() !in tags) {
                    save(tags + text.trim())
                }
            }
        }
        Hint("停用后保留历史分类名称，输入同名分类可以重新启用。")
        Panel {
            tags.forEachIndexed { i, tag ->
                if (i > 0) Rule(56)
                Line(
                    tag,
                    "停用",
                    icon = categorySymbol(tag),
                    valueColor = palette.red,
                    arrow = false,
                ) {
                    save(tags - tag)
                }
            }
        }
    }
}

@Composable
fun DeletedPage() {
    val s = app
    val b = s.current
    ScreenList {
        if (b.deleted.isEmpty()) item { Empty(Symbol.Trash, "没有已删除的流水", "删除标记保留在本地账本中，方便跨设备撤销。") }
        items(b.deleted, key = { it.id }) { doc ->
            val e = doc.current.item as Entry
            val a = b.accounts.find { it.id == e.account }
            Panel {
                Line(
                    e.category,
                    if (s.mask || a == null) "已删除"
                    else Money.text(e.minor, a.currency) + " " + a.currency,
                    "${e.date} · ${e.direction.label}",
                    Symbol.Return,
                ) {
                    s.host.open("entry/${e.id}", "恢复流水", false)
                }
            }
            Gap()
        }
    }
}

@Composable
fun PreviewPanel(b: Book) {
    Panel {
        Line("本位币", b.settings.base)
        Rule()
        Line("流水", "${b.entries.size} 笔")
        Rule()
        Line("账户", "${b.accounts.size} 个")
        Rule()
        Line("周期计划", "${b.plans.size} 个")
        Rule()
        Line("账本编号", b.settings.bookId.take(8))
    }
}

@Composable
fun RestoreSheet() {
    val s = app
    val b = s.preview ?: return
    var confirm by remember { mutableStateOf(false) }
    Editor("恢复预览") {
        PreviewPanel(b)
        Hint("确认将替换本机的 ${s.current.entries.size} 笔流水，并断开原连接。上一个账本会保留一份本地副本。")
        Gap()
        Action("用此备份替换本机账本", danger = true, enabled = !s.busy) { confirm = true }
    }
    if (confirm)
        Confirm("确认替换本机账本？", "不会更改 Notion 中已有的数据。", "替换", true, { confirm = false }) {
            confirm = false
            s.restore()
        }
}
