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
                    key == "page" -> page.title
                    key == "back" && value == "submenu" -> "返回更多操作"
                    key == "back" ->
                        if (page.model.modal != null || page.back != null) "关闭" else "返回"
                    key == "tab" -> tabs.getOrNull(index).orEmpty()
                    row == null -> continue
                    row[0] == "balance" ->
                        "${row[2]}，${row[3]}，收入 ${row[9]}，支出 ${row[10]}，${row[4]}"
                    row[0] == "period" -> if (index in 0..2) "${row[2]}，${row[9 + index]}" else ""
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
                            listOf("segment", "direction", "calendar", "period", "keypad")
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
