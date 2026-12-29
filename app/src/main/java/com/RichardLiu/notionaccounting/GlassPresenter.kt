package com.RichardLiu.notionaccounting

import accounting.model.Appearance
import accounting.ui.Pages
import java.util.IdentityHashMap

internal class GlassPresenter(val model: MobileModel) {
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

    fun render(): GlassPage {
        val session = model.session
        val key = session.book?.settings?.bookId.orEmpty() + "/" + session.demo
        if (key != bookKey) {
            memory.clear()
            layoutGeneration++
            bookKey = key
        }
        // Drop dismissed editors immediately, in particular any in-memory login forms.
        memory.keys.removeAll { page ->
            page !== model.modal &&
                roots.none { it === page } &&
                model.stacks.none { stack -> stack.any { it === page } }
        }
        val destination = model.modal ?: model.stack.lastOrNull() ?: roots[model.tab]
        val store = memory.getOrPut(destination) { GlassMemory() }
        return GlassPage(model, destination.route, destination.title, store).apply {
            val overlay = store.overlay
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
                route == "quick" -> quickScreen()
                notionScreen(route) -> Unit
                !otherScreen(route) -> unavailable()
            }
        }
    }

    fun flags(page: GlassPage): String =
        when {
            model.modal != null -> "modal"
            model.stack.isNotEmpty() -> "push"
            page.route == "quick" -> "root,quick"
            else -> "root"
        }

    fun frame(page: GlassPage): Array<Array<String>> {
        val destination = model.modal ?: model.stack.lastOrNull() ?: roots[model.tab]
        // Recreating a window on a nested page must also restore the labels for
        // long-press Back. Only send the titles, never routes or editor data.
        val parents =
            if (model.stack.isEmpty() || model.modal != null || page.overlayVisible) emptyList()
            else buildList {
                add(roots[model.tab].title)
                for (i in 0 until model.stack.lastIndex) add(model.stack[i].title)
            }
        return page.finish(
            flags(page),
            model.stack.size + if (model.modal == null) 0 else 1,
            memory[destination]?.overlay != null,
            layoutGeneration,
            parents,
        )
    }

    fun dark(systemDark: Boolean) =
        when (model.session.appearance) {
            Appearance.DARK -> true
            Appearance.LIGHT -> false
            else -> systemDark
        }
}
