package accounting.ui

import accounting.model.*
import androidx.compose.runtime.*

/** The short 1.0 path shares exactly the same local transaction and outbox as the full editor. */
@Stable
class QuickCapture(private val session: LedgerSession) {
    private val book
        get() = session.current

    var expense by mutableStateOf(true)
    var amount by mutableStateOf("")
    var note by mutableStateOf("")
    var selectedAccount by mutableStateOf("")
    // Transient instruction from a user-activated quick-entry shortcut.
    var focusAmount by mutableStateOf(false)
    private var expenseTag by mutableStateOf("")
    private var incomeTag by mutableStateOf("")
    val direction
        get() = if (expense) Direction.EXPENSE else Direction.INCOME

    val tags
        get() = if (expense) book.settings.expenseTags else book.settings.incomeTags

    var category: String
        get() = (if (expense) expenseTag else incomeTag).takeIf { it in tags } ?: tags.first()
        set(value) {
            if (expense) expenseTag = value else incomeTag = value
        }

    val account
        get() =
            book.activeAccounts.firstOrNull { it.id == selectedAccount }
                ?: book.activeAccounts.first()

    val label
        get() = "记一笔${direction.label}"

    private val minor
        get() = Money.parse(amount, account.currency)?.takeIf { it > 0 }

    val ready
        get() = !session.saving && minor != null

    val error: String
        get() {
            if (amount.isBlank() || minor != null) return ""
            val code = account.currency
            return "请输入大于零的 $code 金额，最多 ${Money.digits(code)} 位小数"
        }

    private fun reset() {
        focusAmount = false
        amount = ""
        note = ""
        expenseTag = ""
        incomeTag = ""
        expense = true
    }

    fun submit() = commit(session::notifyUser, null)

    /** An independent quick-entry window must leave the main window's draft and filters alone. */
    fun submitInPlace(onError: (String) -> Unit, onSaved: (String) -> Unit) =
        commit(onError, onSaved)

    private fun commit(onError: (String) -> Unit, onSaved: ((String) -> Unit)?) {
        if (!ready) return
        val account = account
        val day = if (onSaved == null) session.day else today(book.settings.zone)
        val entry =
            Entry(
                direction = direction,
                date = day,
                account = account.id,
                minor = requireNotNull(minor),
                category = category,
                note = note.trim(),
                quote = book.quote(account.currency, day)?.takeIf { it.date == day },
            )
        val id = book.settings.bookId
        val success =
            when {
                session.demo -> "已保存到示例账本"
                account.currency != book.settings.base && entry.quote == null -> "原币已入账，待补汇率"
                else -> "已记录${direction.label}"
            }
        session.save(
            close = false,
            success = if (onSaved == null) success else "",
            onError = onError,
            after = {
                reset()
                if (onSaved != null) onSaved(success)
                else {
                    session.month = day.monthStart()
                    session.search = Search()
                    session.editedEntry = entry.id
                }
            },
        ) { latest ->
            require(id == latest.settings.bookId && account in latest.activeAccounts) {
                "账本或账户已更新，请核对后重试"
            }
            latest.edit(entry)
        }
    }

    /** Open the full editor without overwriting an existing draft. */
    fun details() {
        if (session.saving) return
        if (
            !session.drafts.containsKey("add") &&
                (amount.isNotBlank() ||
                    note.isNotBlank() ||
                    !expense ||
                    selectedAccount.isNotBlank() ||
                    category != tags.first())
        ) {
            session.drafts["add"] =
                mapOf(
                    "id" to newId(),
                    "type" to direction.name,
                    "account" to account.id,
                    "amount" to amount,
                    "tag" to category,
                    "note" to note,
                    "date" to session.day.toString(),
                    "pending" to "false",
                )
            reset()
        }
        session.host.open("add", "详细记账", true)
    }
}
