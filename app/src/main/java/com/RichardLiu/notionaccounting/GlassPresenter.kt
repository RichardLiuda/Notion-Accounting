package com.RichardLiu.notionaccounting

import accounting.model.Appearance
import accounting.ui.Pages
import java.util.IdentityHashMap

internal class GlassPresenter(val model: MobileModel, private val tile: TileEntry? = null) {
    val floating
        get() = tile != null

    private val tileRoot = Destination("quickTile", "快捷记账")
    private val roots =
        listOf(
            Destination("quick", "添加交易"),
            Destination(Pages.REPORT, "统计"),
            Destination(Pages.BOOK, "记录"),
            Destination("settings", "设置"),
        )
    private val memory = IdentityHashMap<Destination, GlassMemory>()
    private var bookKey = ""
    private var layoutGeneration = 0L

    fun render(): GlassPage = renderContent(true)

    private fun renderContent(includeOverlay: Boolean): GlassPage {
        val session = model.session
        val key = session.book?.settings?.bookId.orEmpty() + "/" + session.demo
        if (key != bookKey) {
            memory.clear()
            layoutGeneration++
            bookKey = key
        }
        // Drop dismissed editors immediately, in particular any in-memory login forms.
        memory.keys.removeAll { page ->
            page !== tileRoot &&
                page !== model.modal &&
                roots.none { it === page } &&
                model.stacks.none { stack -> stack.any { it === page } }
        }
        val destination =
            if (floating) tileRoot else model.modal ?: model.stack.lastOrNull() ?: roots[model.tab]
        val store = memory.getOrPut(destination) { GlassMemory() }
        val overlay = if (includeOverlay) store.overlay else null
        return GlassPage(model, destination.route, destination.title, store, overlay).apply {
            if (tile != null) {
                title = tile.title
                onBack { if (!session.saving) tile.dismiss() }
            }
            when {
                session.failure -> {
                    title = "无法打开账本"
                    hint("原文件已保留，请检查可用空间。")
                    action("重试") { session.load() }
                }
                session.book == null -> {
                    title = "Notion Accounting"
                    hint("正在打开本地账本")
                }
                overlay != null -> overlay(overlay)
                tile != null -> tileScreen(tile)
                route == "quick" -> quickScreen()
                notionScreen(route) -> Unit
                !otherScreen(route) -> unavailable()
            }
            rendered()
        }
    }

    fun flags(page: GlassPage): String =
        when {
            floating -> "root,quick,popup"
            model.modal != null -> "modal"
            model.stack.isNotEmpty() -> "push"
            page.route == "quick" -> "root,quick"
            else -> "root"
        }

    fun frame(page: GlassPage): Array<Array<String>> {
        // Keep the actual editor or list underneath the alert, even when Android
        // recreates the window while the confirmation is open.
        page.alertRow()?.let {
            return frame(renderContent(false)) + it
        }
        if (floating)
            return page.finish(flags(page), 0, page.overlayVisible, layoutGeneration, emptyList())
        // Recreating a window on a nested page must also restore the labels for
        // long-press Back. Only send the titles, never routes or editor data.
        val parents =
            if (model.stack.isEmpty() || model.modal != null || page.overlayVisible) emptyList()
            else
                buildList {
                    add(roots[model.tab].title)
                    for (i in 0 until model.stack.lastIndex) add(model.stack[i].title)
                }
        val result =
            page.finish(
                flags(page),
                model.stack.size + if (model.modal == null) 0 else 1,
                page.overlayVisible,
                layoutGeneration,
                parents,
            )
        val saved = model.modal?.let { memory[it] }?.visibleLevels
        if (saved != null && !page.overlayVisible && !model.session.busy && !model.session.saving) {
            val depth = if (page.nested) 1 else 0
            while (saved.size > depth) saved.removeAt(saved.lastIndex)
            if (saved.size == depth)
                saved.add(
                    if (result.last()[0] == "toast") result.copyOfRange(0, result.lastIndex)
                    else result
                )
        }
        return result
    }

    // On window recreation only, restore the covered views before presenting the top screen.
    // A secure field is already masked by GlassPage.row. Never retain a GlassPage or its inputs.
    fun restoreFrames(rows: Array<Array<String>>): Array<Array<String>> {
        val modal = model.modal ?: return rows
        val header = rows.first()
        val depth = (if ("nested" in header[7]) 1 else 0) + (if (header[10] == "1") 1 else 0)
        if (floating || depth == 0) return rows
        val saved = memory[modal]?.visibleLevels ?: return rows
        if (saved.size < depth) return rows
        return buildList {
            repeat(depth) { addAll(saved[it]) }
            addAll(rows)
        }
            .toTypedArray()
    }

    fun dark(systemDark: Boolean) =
        when (model.session.appearance) {
            Appearance.DARK -> true
            Appearance.LIGHT -> false
            else -> systemDark
        }
}
