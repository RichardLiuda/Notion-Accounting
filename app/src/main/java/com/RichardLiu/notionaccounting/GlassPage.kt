package com.RichardLiu.notionaccounting

import accounting.model.Money
import accounting.model.monthEnd
import accounting.model.weekStart
import accounting.ui.LedgerSession
import accounting.ui.Symbol
import accounting.ui.categorySymbol
import androidx.compose.runtime.*
import java.util.concurrent.atomic.AtomicLong
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.number

// Stay stable across redraws but never reuse a different page’s button coordinates.
private val nextSurfaceId = AtomicLong()

// Use the same mark on the quick-entry row and its moving selection. Distinct
// income symbols keep adjacent salary, bonus and interest options recognizable.
private fun categoryMark(tag: String): Pair<String, String> {
    val icon = when (tag) {
        "工资" -> Symbol.Wallet
        "奖金" -> Symbol.Star
        "投资收益" -> Symbol.Chart
        "谷子" -> Symbol.Star
        "其他" -> Symbol.Folder
        else -> categorySymbol(tag)
    }
    val tone = when (icon) {
        Symbol.Food, Symbol.Coin, Symbol.Star -> "orange"
        Symbol.Wallet, Symbol.Chart, Symbol.Home -> "green"
        Symbol.Gift, Symbol.Medical -> "red"
        Symbol.Music, Symbol.Cup, Symbol.Note -> "violet"
        Symbol.Folder -> "secondary"
        else -> "blue"
    }
    return icon.name to tone
}

/**
 * Presentation state only. The native UiUi window owns the views, layout, gestures, materials and
 * transitions. The app retains action closures in Kotlin so no reference or token crosses JNI.
 */
internal class GlassMemory {
    val surfaceId = nextSurfaceId.incrementAndGet()
    val fields = mutableStateMapOf<String, String>()
    val objects = mutableMapOf<String, Any>()
    var overlay by mutableStateOf<GlassOverlay?>(null)
}

internal class MenuCommand(
    val title: String,
    val icon: String,
    val detail: String = "",
    val divider: Boolean = false,
    val selected: Boolean? = null,
    val options: List<MenuCommand> = emptyList(),
    val perform: (() -> Unit)? = null,
) {
    init {
        require((perform == null) == options.isNotEmpty() && options.all { it.options.isEmpty() })
    }
}

internal sealed class GlassOverlay(val title: String) {
    val surfaceId = nextSurfaceId.incrementAndGet()

    class Commands(
        title: String,
        val anchor: String,
        val items: List<MenuCommand>,
    ) : GlassOverlay(title)

    class Choose(
        title: String,
        val options: List<Pair<String, String>>,
        val selected: String,
        val select: (String) -> Unit,
        val anchor: String,
        val category: Boolean = false,
    ) : GlassOverlay(title) {
        var filter by mutableStateOf("")
        var offset by
            mutableIntStateOf(
                (options.indexOfFirst { it.first == selected } - 4).coerceAtLeast(0).takeIf {
                    options.size > 60
                } ?: 0
            )
        var limit by mutableIntStateOf(60)
    }

    class Confirm(
        title: String,
        val message: String,
        val accept: String,
        val danger: Boolean,
        val discardDraft: (() -> Unit)?,
        val confirm: () -> Unit,
    ) : GlassOverlay(title)
}

/** One main-thread render pass of one route. Field contents never enter a saved-instance bundle. */
internal class GlassPage(
    val model: MobileModel,
    val route: String,
    var title: String,
    private val memory: GlassMemory,
    private val activeOverlay: GlassOverlay? = memory.overlay,
) {
    val overlayVisible = activeOverlay != null
    val commandMenu = activeOverlay is GlassOverlay.Commands
    val surfaceId = activeOverlay?.surfaceId ?: memory.surfaceId
    val s: LedgerSession
        get() = model.session

    val state: MutableMap<String, String>
        get() = memory.fields

    val rows = mutableListOf<Array<String>>()
    val events = mutableMapOf<String, (String) -> Unit>()
    val inputs = mutableMapOf<String, String>()
    var back: (() -> Unit)? = null
        private set

    var groupId = ""
        private set

    private var groups = 0
    private var sourceKey = ""
    private val counts = mutableMapOf<String, Int>()

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> remember(key: String, init: () -> T): T = memory.objects.getOrPut(key, init) as T

    fun onBack(block: () -> Unit) {
        back = block
    }

    // Only the main stack can jump multiple levels. Process one native
    // selection as a single snapshot change, without navigating through
    // intermediate editors or issuing another pop for a dismissed sheet.
    fun popHistory(value: String): Boolean {
        val count = value.toIntOrNull() ?: return false
        val stack = model.stack
        if (
            s.saving || model.modal != null || overlayVisible || back != null ||
                (s.busy && route.startsWith("connect/")) ||
                count !in 2..stack.size || stack.last().route != route
        ) return false
        stack.subList(stack.size - count, stack.size).clear()
        return true
    }

    fun group(block: GlassPage.() -> Unit) {
        val saved = groupId
        groupId = "group-${++groups}"
        try {
            block()
        } finally {
            groupId = saved
        }
    }

    private fun row(
        kind: String,
        title: String,
        value: String = "",
        detail: String = "",
        icon: String = "",
        tone: String = "normal",
        flags: String = "",
        enabled: Boolean = true,
        extra: List<String> = emptyList(),
        action: ((String) -> Unit)? = null,
    ) {
        // The field name survives the addition of a validation hint higher on the page.
        // Do not build IDs from values or labels that may contain private ledger data.
        val prefix = if (kind == "input") "input-${title.hashCode()}" else kind
        val index = counts.getOrDefault(prefix, 0)
        counts[prefix] = index + 1
        val key = "$surfaceId/$prefix-$index"
        val attributes = buildList {
            if (action != null) add("tap")
            if (!enabled) add("disabled")
            if (flags.isNotBlank()) add(flags)
        }
        if (action != null && enabled) {
            events[key] = {
                sourceKey = key
                action(it)
            }
        }
        if (kind == "input" && enabled) inputs[key] = value
        val display = if ("secure" in flags.split(',') && value.isNotEmpty()) "••••••••" else value
        rows +=
            (listOf(
                    kind,
                    key,
                    title,
                    display,
                    detail,
                    icon,
                    tone,
                    attributes.joinToString(","),
                    groupId,
                ) + extra)
                .toTypedArray()
    }

    fun section(title: String) = row("section", title)

    fun hint(title: String, tone: String = "normal") = row("hint", title, tone = tone)

    fun gap(height: Int = 10) = row("gap", "", height.toString())

    fun hero(title: String, value: String, detail: String = "", tone: String = "normal") =
        row("hero", title, value, detail, tone = tone)

    fun balance(title: String, currency: String, net: String, income: String, expense: String) {
        val hide = s.mask
        row(
            "balance",
            "$title · $currency",
            net,
            if (hide) "显示金额" else "隐藏金额",
            if (hide) "Hide" else "Eye",
            extra = listOf(income, expense),
        ) {
            s.toggleMask()
        }
    }

    fun period(title: String, steps: List<String>, select: (Int) -> Unit) =
        row("period", title, extra = steps) { raw ->
            raw.toIntOrNull()?.takeIf { it in 0..2 }?.let(select)
        }

    fun line(
        title: String,
        value: String = "",
        detail: String = "",
        icon: String = "",
        tone: String = "normal",
        enabled: Boolean = true,
        plain: Boolean = false,
        action: (() -> Unit)? = null,
    ) =
        row(
            "line",
            title,
            value,
            detail,
            icon,
            tone,
            if (plain) "plain" else "",
            enabled,
            action = action?.let { click -> { _ -> click() } },
        )

    fun top(title: String, icon: String, action: () -> Unit) =
        row("top", title, icon = icon) { action() }

    fun more(items: () -> List<MenuCommand>) {
        val label = "更多操作"
        top(label, "More") {
            if (memory.overlay == null)
                memory.overlay = GlassOverlay.Commands(label, sourceKey, items())
        }
    }

    fun action(
        title: String,
        tone: String = "blue",
        enabled: Boolean = true,
        icon: String = "",
        action: () -> Unit,
    ) = row("action", title, icon = icon, tone = tone, enabled = enabled) { action() }

    fun sticky(
        title: String,
        tone: String = "blue",
        enabled: Boolean = true,
        icon: String = "",
        action: () -> Unit,
    ) = row("sticky", title, icon = icon, tone = tone, enabled = enabled) { action() }

    fun toggle(
        title: String,
        checked: Boolean,
        detail: String = "",
        enabled: Boolean = true,
        action: (Boolean) -> Unit,
    ) =
        row("toggle", title, if (checked) "1" else "0", detail, enabled = enabled) {
            action(
                when (it) {
                    "1" -> true
                    "0" -> false
                    else -> !checked
                }
            )
        }

    fun input(
        title: String,
        value: String,
        placeholder: String = "",
        type: String = "text",
        enabled: Boolean = true,
        change: (String) -> Unit,
    ) = row("input", title, value, placeholder, flags = type, enabled = enabled, action = change)

    fun segment(items: List<String>, selected: Int, flags: String = "", action: (Int) -> Unit) =
        row("segment", "", selected.toString(), extra = items, flags = flags) {
            it.toIntOrNull()?.takeIf { index -> index in items.indices }?.let(action)
        }

    fun dateRange(
        month: LocalDate,
        today: LocalDate,
        monday: Boolean,
        start: LocalDate,
        end: LocalDate,
        wheels: Boolean,
        change: (String) -> Unit,
    ) =
        row(
            "dateRange",
            "${month.year}年${month.month.number}月",
            month.toString().take(7),
            today.toString(),
            flags = if (wheels) "wheels" else "",
            extra =
                listOf(
                    month.weekStart(monday).daysUntil(month).toString(),
                    month.monthEnd().day.toString(),
                    if (monday) "一二三四五六日" else "日一二三四五六",
                    start.toString(),
                    end.toString(),
                ),
            action = change,
        )

    fun calendar(title: String, days: List<String>, selected: Int, action: (Int) -> Unit) =
        row("calendar", title, selected.toString(), extra = days) {
            it.toIntOrNull()
                ?.takeIf { index -> !days.getOrNull(index).isNullOrBlank() }
                ?.let(action)
        }

    fun chart(title: String, labels: List<String>, values: List<String>, tone: String = "blue") =
        row(
            "chart",
            title,
            tone = tone,
            extra = labels.zip(values).flatMap { listOf(it.first, it.second) },
        )

    fun quickAmount(value: String, currency: String, enabled: Boolean, change: (String) -> Unit) =
        row(
            "input",
            "金额",
            value,
            currency,
            flags = "decimal,amount",
            enabled = enabled,
            extra = listOf(Money.text(0, currency)),
            action = change,
        )

    fun direction(expense: Boolean, choose: (Boolean) -> Unit) =
        row("direction", "", if (expense) "1" else "0", extra = listOf("收入", "支出")) {
            if (it == "0" || it == "1") choose(it == "1")
        }

    fun tileAmount(amount: String, label: String, currency: String) =
        row(
            "readout",
            label,
            amount,
            currency,
            flags = "amount",
            extra = listOf(Money.text(0, currency)),
        )

    fun keypad(keys: List<String>, enabled: Boolean, press: (String) -> Unit) =
        row("keypad", "", enabled = enabled, extra = keys) { raw ->
            raw.toIntOrNull()?.let { keys.getOrNull(it) }?.let(press)
        }

    fun category(selected: String, tags: List<String>, choose: (String) -> Unit) {
        val (icon, tone) = categoryMark(selected)
        row("category", "分类", selected, icon = icon, tone = tone, enabled = !s.saving) {
            memory.overlay =
                GlassOverlay.Choose(
                    "分类",
                    tags.map { tag -> tag to tag },
                    selected,
                    choose,
                    sourceKey,
                    category = true,
                )
        }
    }

    fun picker(
        title: String,
        selected: String,
        options: List<Pair<String, String>>,
        action: (String) -> Unit,
    ) {
        val choice = options.find { it.first == selected }?.second ?: selected.ifBlank { "请选择" }
        line(title, choice, enabled = options.isNotEmpty()) {
            memory.overlay = GlassOverlay.Choose(title, options, selected, action, sourceKey)
        }
    }

    fun confirm(
        title: String,
        message: String,
        accept: String = "确认",
        danger: Boolean = false,
        discardDraft: (() -> Unit)? = null,
        action: () -> Unit,
    ) {
        if (memory.overlay == null)
            memory.overlay = GlassOverlay.Confirm(title, message, accept, danger, discardDraft, action)
    }

    fun overlay(value: GlassOverlay) {
        fun dismiss() {
            if (memory.overlay === value) memory.overlay = null
        }
        title = value.title
        onBack { dismiss() }
        when (value) {
            is GlassOverlay.Commands -> {
                fun command(item: MenuCommand, option: Boolean) {
                    val flags = buildList {
                        add("plain")
                        add("command")
                        if (option) add("option")
                        if (item.options.isNotEmpty()) add("submenu")
                        if (item.divider) add("divider")
                        if (item.selected != null) add("checkable")
                        if (item.selected == true) add("selected")
                    }
                    // A line also works in a scrollable sheet if there is no live
                    // navigation item (for example, after recreating the window).
                    row(
                        "line",
                        item.title,
                        if (item.selected == true) "✓" else "",
                        detail = item.detail,
                        icon = item.icon,
                        flags = flags.joinToString(","),
                    ) {
                        if (memory.overlay === value && item.perform != null) {
                            dismiss()
                            item.perform()
                        }
                    }
                }
                // The native menu owns its child stack. Keep the options addressable
                // by stable keys for TalkBack without remounting the root on each step.
                for (item in value.items) {
                    command(item, false)
                    for (child in item.options) command(child, true)
                }
            }
            is GlassOverlay.Choose -> {
                if (value.options.size > 14) {
                    input("搜索", value.filter, "搜索选项") {
                        value.filter = it
                        value.limit = 60
                        value.offset = 0
                    }
                }
                val query = value.filter.trim()
                val filtered = value.options.filter { it.second.contains(query, ignoreCase = true) }
                if (filtered.isEmpty()) hint("未找到匹配项")
                if (value.offset > 0)
                    action("显示之前的选项", "secondary") {
                        value.offset = (value.offset - 60).coerceAtLeast(0)
                    }
                group {
                    filtered.drop(value.offset).take(value.limit).forEach { (id, name) ->
                        val chosen = id == value.selected
                        val mark = if (value.category) categoryMark(name) else null
                        line(
                            name,
                            if (chosen) "✓" else "",
                            icon = mark?.first.orEmpty(),
                            tone = mark?.second ?: if (chosen) "blue" else "normal",
                            plain = true,
                        ) {
                            dismiss()
                            value.select(id)
                        }
                    }
                }
                if (filtered.size > value.offset + value.limit)
                    action("加载更多", "secondary") { value.limit += 60 }
            }
            is GlassOverlay.Confirm -> {
                fun choose(action: () -> Unit) {
                    if (memory.overlay !== value) return
                    dismiss()
                    action()
                }
                hint(value.message)
                action(value.accept, if (value.danger) "danger" else "blue") {
                    choose(value.confirm)
                }
                action(if (value.discardDraft != null) "继续编辑" else "取消", "secondary") {
                    dismiss()
                }
                value.discardDraft?.let { discard ->
                    action("放弃草稿", "danger") { choose(discard) }
                }
            }
        }
    }

    // The native controller owns its presentation. Only the current prompt's keys can
    // perform these actions, including when TalkBack activates a button directly.
    fun alertRow(): Array<String>? {
        val alert = activeOverlay as? GlassOverlay.Confirm ?: return null
        val message = rows.first { it[0] == "hint" }
        val actions = rows.filter { it[0] == "action" }
        val (accept, cancel) = actions
        return arrayOf(
            "alert",
            message[1],
            alert.title,
            alert.message,
            alert.accept,
            "",
            accept[6],
            "",
            "",
            accept[1],
            cancel[1],
            cancel[2],
        ) + actions.drop(2).flatMap { listOf(it[1], it[2]) }
    }

    fun finish(
        flags: String,
        depth: Int,
        overlay: Boolean,
        layoutGeneration: Long,
        parentTitles: List<String>,
    ): Array<Array<String>> {
        val path = if (overlay) "$route/overlay" else route
        // Only a compact set of choices on a live source can use an anchored menu.
        // Search, nested forms and recovery after recreation retain the full page sheet.
        val choice = activeOverlay as? GlassOverlay.Choose
        val commands = activeOverlay as? GlassOverlay.Commands
        val anchor =
            when {
                !overlay || depth != 0 -> ""
                commands != null -> commands.anchor
                choice != null && choice.options.size in 1..14 -> choice.anchor
                else -> ""
            }
        val navigation =
            flags +
                (if (commands != null) ",commands" else "") +
                (if (anchor.isNotEmpty() && choice?.category == true) ",category" else "") +
                (if (back != null && !overlay) ",guard" else "") +
                (if (s.saving || s.busy && route.startsWith("connect/")) ",saving" else "")
        val header =
            arrayOf(
                "page",
                path,
                title,
                if (route == "quickTile") "0" else model.tab.toString(),
                // A replacement can have the same title and route during a settling pop.
                // Send only the in-process presentation identity, never a ledger identifier.
                surfaceId.toString(),
                "",
                "",
                navigation,
                "",
                depth.toString(),
                if (overlay) "1" else "0",
                anchor,
                // Invalidate root tab measurements without sending a book ID over JNI.
                if (depth == 0 && !overlay) "$layoutGeneration/${s.mask}" else "",
                *parentTitles.toTypedArray(),
            )
        if (commands == null && route != "quickTile" && s.message.isNotEmpty())
            row("toast", s.message)
        return arrayOf(header, *rows.toTypedArray())
    }
}
