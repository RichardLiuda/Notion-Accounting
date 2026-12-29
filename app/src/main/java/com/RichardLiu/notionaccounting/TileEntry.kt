package com.RichardLiu.notionaccounting

import accounting.model.Money
import accounting.ui.LedgerSession
import accounting.ui.QuickCapture
import accounting.ui.choices
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** A single independent draft. Nothing here navigates the app or writes on dismissal. */
internal class TileEntry(
    private val session: LedgerSession,
    val dismiss: () -> Unit,
    private var interrupted: TileDraftStore? = null,
    private val saved: (String) -> Unit,
) {
    private var source: QuickCapture? = null
    private lateinit var draft: QuickCapture
    private var restored = false
    var submitted by mutableStateOf(false)
        private set

    var error by mutableStateOf("")
        private set

    // Session.quick is replaced when loading, restoring or switching ledgers.
    val form: QuickCapture
        get() {
            if (source !== session.quick) {
                source = session.quick
                draft =
                    QuickCapture(session).apply { selectedAccount = session.quick.selectedAccount }
                restored = interrupted?.restore(session, draft) == true
                if (session.book != null) interrupted = null
            }
            return draft
        }

    val title
        get(): String {
            if (session.demo) return "快捷记账 · 示例"
            if (session.book != null && source !== session.quick) form
            return if (restored) "快捷记账 · 已恢复" else "快捷记账"
        }

    fun interrupt(store: TileDraftStore) {
        if (!submitted && session.book != null && source === session.quick)
            store.save(session, draft)
    }

    val amountError: String
        get() {
            val f = form
            val code = f.account.currency
            if (f.amount.isBlank() || Money.parse(f.amount, code) != null) return ""
            val digits = Money.digits(code)
            if (f.amount.substringAfter('.', "").length > digits)
                return if (digits == 0) "$code 仅支持整数" else "$code 最多支持 $digits 位小数"
            return "金额超出范围，请核对"
        }

    val keys: List<String>
        get() =
            listOf(
                "1",
                "2",
                "3",
                "4",
                "5",
                "6",
                "7",
                "8",
                "9",
                if (Money.digits(form.account.currency) == 0) "清空" else ".",
                "0",
                "退格",
            )

    fun press(key: String) {
        if (session.saving || submitted || session.book == null) return
        val f = form
        val old = f.amount
        val next =
            when (key) {
                "退格" -> old.dropLast(1)
                "清空" -> ""
                "." ->
                    if ('.' in old || Money.digits(f.account.currency) == 0) return
                    else old.ifEmpty { "0" } + "."
                else -> {
                    if (key.length != 1 || key[0] !in '0'..'9') return
                    (if (old == "0") "" else old) + key
                }
            }
        // Keep an invalid digit visible and inhibit submission instead of silently booking
        // a different amount. All valid minor-unit values fit in at most 15 characters.
        if (next.length <= 16) f.amount = next
    }

    fun submit() {
        if (session.saving || submitted || session.book == null || !form.ready) return
        error = ""
        form.submitInPlace(onError = { error = it }) {
            submitted = true
            saved(it)
        }
    }
}

internal fun GlassPage.tileScreen(entry: TileEntry) {
    val form = entry.form
    val accounts = s.current.activeAccounts
    val currency = form.account.currency
    direction(form.expense) { if (!s.saving) form.expense = it }
    tileAmount(form.amount, if (accounts.size == 1) form.account.name else "金额", currency)
    if (entry.amountError.isNotBlank()) hint(entry.amountError, "red")
    if (entry.error.isNotBlank()) hint(entry.error, "red")
    group {
        category(form.category, form.tags) { if (!s.saving) form.category = it }
        if (accounts.size > 1)
            picker("账户", form.account.id, accounts.choices()) {
                if (!s.saving) form.selectedAccount = it
            }
        input("备注（可选）", form.note, "选填", "note,trailing", !s.saving) { form.note = it }
    }
    keypad(entry.keys, !s.saving, entry::press)
    sticky(if (s.saving) "保存中" else form.label, if (form.expense) "blue" else "green", form.ready) {
        entry.submit()
    }
}
