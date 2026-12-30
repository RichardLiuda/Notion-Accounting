package com.RichardLiu.notionaccounting

import android.graphics.Rect
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper

/** TalkBack and hardware navigation use the same live UiUi hit regions as taps. */
internal class GlassAccessibility(private val view: View, private val bridge: GlassBridge) :
    ExploreByTouchHelper(view) {
    private val manager = view.context.getSystemService(AccessibilityManager::class.java)
    private val tabs = listOf("添加", "统计", "记录", "设置")
    private val items = linkedMapOf<Int, Item>()

    private data class Item(
        val key: String,
        val value: String,
        val bounds: Rect,
        val text: String,
        val row: Array<String>?,
    )

    private var activeSurface: Long? = null

    private fun rangeLabel(row: Array<String>, target: String): String? {
        // The model can advance one frame before the render thread publishes
        // the new hit regions. Never give February's buttons March's labels.
        val wheels = "wheels" in row[7]
        return when (target) {
            "toggle" -> row[2] + if (wheels) "，显示日历" else "，选择年月"
            "previous" -> "上月"
            "next" -> "下月"
            "year" -> if (wheels) row[3].take(4) + "年" else null
            "month" -> if (wheels) row[3].takeLast(2).trimStart('0') + "月" else null
            "today" -> "今天"
            "yesterday" -> "昨天"
            "seven" -> "近7天"
            "thirty" -> "近30天"
            else -> {
                if (wheels || !target.startsWith("day:${row[3]}-")) return null
                val iso = target.removePrefix("day:")
                val day = iso.takeLast(2).toIntOrNull() ?: return null
                buildList {
                        add(row[2] + day + "日")
                        if (iso == row[4]) add("今天")
                        if (iso == row[12]) add("开始日")
                        if (iso == row[13]) add("结束日")
                        if (iso > row[12] && iso < row[13]) add("期间内")
                    }
                    .joinToString("，")
            }
        }
    }

    private fun Item.wheel(): IntRange? =
        if (row?.first() != "dateRange") null
        else
            when (value) {
                "year" -> 1900..2200
                "month" -> 1..12
                else -> null
            }

    private fun Item.wheelValue(): Int =
        if (value == "year") requireNotNull(row)[3].take(4).toInt()
        else requireNotNull(row)[3].takeLast(2).toInt()

    fun changed() {
        val id = bridge.page?.surfaceId
        if (id != activeSurface) {
            items.clear()
            activeSurface = id
        }
        if (manager.isEnabled) invalidateRoot()
    }

    private fun read() {
        items.clear()
        val page = bridge.page ?: return
        val rows = page.rows.associateBy { it[1] }
        for (geometry in bridge.inspection()) {
            if (geometry.size != 6) continue
            val (key, value) = geometry
            if (bridge.editing(key)) continue
            val x = geometry[2].toIntOrNull() ?: continue
            val y = geometry[3].toIntOrNull() ?: continue
            val w = geometry[4].toIntOrNull() ?: continue
            val h = geometry[5].toIntOrNull() ?: continue
            val rect = Rect(x, y, x + w, y + h)
            if (!rect.intersect(0, 0, view.width, view.height)) continue
            val row = rows[key]
            val index = value.toIntOrNull() ?: -1
            val title =
                when {
                    key == "page" ->
                        if (page.loading) "${page.title}，$LOADING_LEDGER" else page.title
                    key == "back" && value == "submenu" -> "返回更多操作"
                    key == "back" ->
                        if (page.nested || page.model.modal != null && page.overlayVisible) "返回"
                        else if (page.model.modal != null || page.back != null) "关闭" else "返回"
                    key == "tab" -> tabs.getOrNull(index).orEmpty()
                    row == null -> continue
                    row[0] == "balance" ->
                        "${row[2]}，${row[3]}，收入 ${row[9]}，支出 ${row[10]}，${row[4]}"
                    row[0] == "period" -> if (index in 0..2) "${row[2]}，${row[9 + index]}" else ""
                    row[0] == "dateRange" -> rangeLabel(row, value) ?: continue
                    "command" in row[7].split(',') ->
                        listOf(row[2], row[4]).filter { it.isNotBlank() }.joinToString("，")
                    row[0] in listOf("direction", "segment", "calendar", "keypad") ->
                        if (index >= 0) row.getOrNull(9 + index).orEmpty() else ""
                    row[0] == "input" && row[7].contains("secure") -> row[2]
                    row[0] == "readout" ->
                        listOf(row[2], row[3].ifEmpty { row[9] }, row[4]).joinToString("，")
                    row[0] == "input" ->
                        listOf(row[2], row[3]).filter { it.isNotBlank() }.joinToString("，")
                    row[0] == "toggle" ->
                        listOf(row[2], row[4]).filter { it.isNotBlank() }.joinToString("，")
                    row[0] == "chart" ->
                        (listOf(row[2]) + row.drop(9).chunked(2).map { it.joinToString(" ") })
                            .joinToString("，")
                    else -> row.slice(2..4).filter { it.isNotBlank() }.joinToString("，")
                }
            if (title.isBlank()) continue
            val selector =
                if (
                    key == "tab" ||
                        row?.first() in
                            listOf(
                                "segment",
                                "direction",
                                "calendar",
                                "period",
                                "keypad",
                                "dateRange",
                            )
                )
                    value
                else ""
            var id = "${page.surfaceId}/$key/$selector".hashCode() and Int.MAX_VALUE
            while (id in items) id++
            items[id] = Item(key, value, rect, title, row)
        }
    }

    override fun getVirtualViewAt(x: Float, y: Float): Int {
        read()
        return items.entries.lastOrNull { it.value.bounds.contains(x.toInt(), y.toInt()) }?.key
            ?: INVALID_ID
    }

    override fun getVisibleVirtualViews(ids: MutableList<Int>) {
        read()
        ids.addAll(items.keys)
    }

    override fun onPopulateNodeForHost(node: AccessibilityNodeInfoCompat) {
        super.onPopulateNodeForHost(node)
        node.className = "android.widget.ScrollView"
        node.isScrollable = true
        node.contentDescription = bridge.page?.title
        node.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        node.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean =
        when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> bridge.scrollByPage(true)
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> bridge.scrollByPage(false)
            else -> super.performAccessibilityAction(host, action, args)
        }

    @Suppress("DEPRECATION")
    override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
        val item = items[id]
        if (item == null) {
            node.contentDescription = ""
            node.setBoundsInParent(Rect())
            node.isVisibleToUser = false
            return
        }
        val row = item.row
        val kind = row?.get(0)
        val flags = row?.get(7).orEmpty().split(',')
        node.setBoundsInParent(item.bounds)
        node.isEnabled = "disabled" !in flags
        val heading = "submenu" in flags && item.value != "command"
        node.isClickable = !heading && ("tap" in flags || item.key in listOf("back", "tab"))
        node.isFocusable = true
        if (kind == "readout") node.liveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        node.isHeading = heading || kind == "section" || item.key == "page"
        node.className =
            when {
                kind == "input" -> "android.widget.EditText"
                kind == "toggle" -> "android.widget.Switch"
                node.isClickable -> "android.widget.Button"
                else -> "android.widget.TextView"
            }
        if (item.key == "tab") node.isSelected = bridge.page?.model?.tab?.toString() == item.value
        if (row != null && kind in listOf("segment", "direction", "calendar"))
            node.isSelected = row[3] == item.value
        if (kind == "dateRange" && item.value.startsWith("day:")) {
            val date = item.value.substringAfter(':')
            node.isSelected = date == row[12] || date == row[13]
        }
        item.wheel()?.let { bounds ->
            val current = item.wheelValue()
            node.className = "android.widget.NumberPicker"
            node.isClickable = false
            node.isScrollable = true
            if (current > bounds.first) node.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            if (current < bounds.last) node.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        }
        if (row != null && kind == "line" && "plain" in flags && row[3] == "✓")
            node.isSelected = true
        if (kind == "toggle") {
            node.isCheckable = true
            node.isChecked = row[3] == "1"
        }
        if ("checkable" in flags) {
            node.isCheckable = true
            node.isChecked = "selected" in flags
        }
        if (kind == "input") {
            node.isPassword = "secure" in flags
            node.contentDescription = row[2]
            node.text = row[3]
            node.hintText = row[4]
            node.isEditable = node.isEnabled
            if (node.isEnabled) node.addAction(AccessibilityNodeInfo.ACTION_SET_TEXT)
        } else node.text = item.text
        if (node.isClickable && node.isEnabled) node.addAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    override fun onPerformActionForVirtualView(id: Int, action: Int, args: Bundle?): Boolean {
        read()
        val item = items[id] ?: return false
        return when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
                val bounds = item.wheel() ?: return false
                val next =
                    item.wheelValue() +
                        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) 1 else -1
                next in bounds && bridge.dispatch(item.key, "${item.value}:$next", item.bounds)
            }
            AccessibilityNodeInfo.ACTION_CLICK -> bridge.dispatch(item.key, item.value, item.bounds)
            AccessibilityNodeInfo.ACTION_SET_TEXT -> {
                if (item.key !in bridge.page?.inputs.orEmpty()) return false
                val text =
                    args?.getCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE
                    )
                bridge.change(item.key, text?.toString().orEmpty())
                true
            }
            else -> false
        }
    }
}
