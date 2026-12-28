package com.RichardLiu.notionaccounting

import accounting.ui.choices

/** Same controls, default category and bottom action as the original Android release. */
internal fun GlassPage.quickScreen() {
    val form = s.quick
    val book = s.current
    top("账户与转账", "Wallet") { s.host.open("accounts", "账户", false) }
    top("详细记账", "Note") { form.details() }
    direction(form.expense) { if (!s.saving) form.expense = it }
    quickAmount(form.amount, form.account.currency, !s.saving) { form.amount = it }
    if (form.error.isNotBlank()) hint(form.error, "red")
    group {
        category(form.category, form.tags) { if (!s.saving) form.category = it }
        input("备注（可选）", form.note, "可选", "note,trailing", !s.saving) { form.note = it }
        if (book.activeAccounts.size > 1 || form.account.currency != book.settings.base) {
            picker("账户", form.account.id, book.activeAccounts.choices()) {
                form.selectedAccount = it
            }
        }
    }
    if (s.demo) {
        line("示例账本", "退出体验", icon = "Star", tone = "orange") { s.demoMode(false) }
    } else if (s.legacyLink == null && s.previousNotion.found && s.connection == null) {
        line("恢复旧版 Notion 配置", icon = "Cloud", tone = "blue") {
            s.host.open("connect/legacy", "旧库检查", true)
        }
    } else if (book.legacy.isNotEmpty()) {
        line("旧账待核对", "${book.legacy.size} 笔", icon = "Folder", tone = "orange") {
            s.host.open("legacyReview", "旧账核对", true)
        }
    }
    if (book.plans.isNotEmpty() || book.entries.any { it.pending }) {
        val count =
            book.occurrences(s.day).count { !it.completed && it.due <= s.day } +
                book.entries.count { it.pending && it.date <= s.day }
        if (count > 0)
            line("核对到账", "$count 笔", icon = "Clock", tone = "green") {
                s.host.open("plans", "计划", false)
            }
    }
    sticky(if (s.saving) "保存中" else form.label, if (form.expense) "blue" else "green", form.ready) {
        form.submit()
    }
}
