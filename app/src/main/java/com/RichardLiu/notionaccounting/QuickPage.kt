package com.RichardLiu.notionaccounting

import accounting.ui.choices

/** Same controls, default category and bottom action as the original Android release. */
internal fun GlassPage.quickScreen() {
    val form = s.quick
    val book = s.current
    val account = form.account
    val accounts = book.activeAccounts
    val day = s.day
    top("账户与转账", "Wallet") { s.host.open("accounts", "账户", false) }
    top("详细记账", "Note") { form.details() }
    direction(form.expense) { if (!s.saving) form.expense = it }
    quickAmount(form.amount, account.currency, !s.saving) { form.amount = it }
    val error = form.error
    if (error.isNotBlank()) hint(error, "red")
    group {
        category(form.category, form.tags) { if (!s.saving) form.category = it }
        input("备注（可选）", form.note, "可选", "note,trailing", !s.saving) { form.note = it }
        if (accounts.size > 1 || account.currency != book.settings.base) {
            picker("账户", account.id, accounts.choices()) {
                form.selectedAccount = it
            }
        }
    }
    if (s.demo) {
        line("示例账本", "退出体验", icon = "Star", plain = true) { s.demoMode(false) }
    } else if (s.legacyLink == null && s.previousNotion.found && s.connection == null) {
        line("恢复旧版 Notion 配置", icon = "Cloud", tone = "blue") {
            s.host.open("connect/legacy", "旧库检查", true)
        }
    } else if (book.legacy.isNotEmpty()) {
        line("旧账待核对", "${book.legacy.size} 笔", icon = "Folder", tone = "orange") {
            s.host.open("legacyReview", "旧账核对", true)
        }
    }
    val count =
        rememberBookValue("dueCount", book, day) {
            val recurring =
                if (book.plans.isEmpty()) 0
                else book.occurrences(day).count { !it.completed && it.due <= day }
            recurring + book.entries.count { it.pending && it.date <= day }
        }
    if (count > 0)
        line("核对到账", "$count 笔", icon = "Clock", tone = "orange") {
            s.host.open("plans", "收入计划", false)
        }
    sticky(if (s.saving) "保存中" else form.label, if (form.expense) "blue" else "green", form.ready) {
        form.submit()
    }
}
