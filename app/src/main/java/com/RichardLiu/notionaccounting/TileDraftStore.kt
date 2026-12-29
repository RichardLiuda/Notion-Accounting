package com.RichardLiu.notionaccounting

import accounting.ui.LedgerSession
import accounting.ui.QuickCapture
import android.content.Context
import org.json.JSONObject

/** A single, local handoff when SystemUI takes back the quick settings window. */
internal class TileDraftStore(context: Context, private val slot: String = "interrupted") {
    private val storage = CredentialStore.forTile(context)

    fun clear() = storage.save(slot, "")

    // Commit before the service returns from onDestroy. Android may immediately freeze
    // or kill the process. Never keep a reference to the window, book or credentials.
    fun save(
        session: LedgerSession,
        form: QuickCapture,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        val book = session.book ?: return false
        if (session.saving || session.demo) return false
        val account = form.account
        if (
            form.amount.isEmpty() &&
                form.note.isEmpty() &&
                form.expense &&
                form.category == form.tags.first() &&
                account.id == session.quick.account.id
        )
            return false
        val data =
            JSONObject()
                .put("time", now)
                .put("book", book.settings.bookId)
                .put("account", account.id)
                .put("currency", account.currency)
                .put("expense", form.expense)
                .put("category", form.category)
                .put("amount", form.amount)
                .put("note", form.note)
        return storage.save(slot, data.toString())
    }

    fun restore(
        session: LedgerSession,
        form: QuickCapture,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        val book = session.book ?: return false
        val raw = storage.get(slot) ?: return false
        // Consume before presenting it: cancelling, saving or reopening cannot replay it.
        if (!clear() || session.demo) return false
        return runCatching {
                val data = JSONObject(raw)
                val created = data.getLong("time")
                if (created > now || now - created !in 0L until 30 * 60_000L) return false
                if (data.getString("book") != book.settings.bookId) return false
                val account =
                    book.activeAccounts.firstOrNull { it.id == data.getString("account") }
                        ?: return false
                if (account.currency != data.getString("currency")) return false
                val expense = data.getBoolean("expense")
                val category = data.getString("category")
                val tags = if (expense) book.settings.expenseTags else book.settings.incomeTags
                if (category !in tags) return false
                val amount = data.getString("amount")
                val note = data.getString("note")
                form.selectedAccount = account.id
                form.expense = expense
                form.category = category
                form.amount = amount
                form.note = note
                true
            }
            .getOrDefault(false)
    }
}
