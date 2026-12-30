package accounting.ui

import accounting.model.*
import accounting.sync.LegacySource
import accounting.sync.LegacyTrash
import androidx.compose.runtime.*
import kotlinx.datetime.LocalDate

/** One shared selection for the native Android sheet and Compose. No persisted form or secrets. */
@Stable
class LegacyReviewForm(private val session: LedgerSession) {
    private val book
        get() = session.current

    val sources by derivedStateOf { session.legacySources }
    private var chosen by mutableStateOf(sources.firstOrNull()?.source)
    val source: LegacySource?
        get() = sources.find { it.source == chosen } ?: sources.firstOrNull()

    val syncingSource
        get() =
            session.originalMode &&
                session.legacyLink?.sources?.any { it.source == source?.source } == true

    val accounts
        get() = book.activeAccounts.filter { !syncingSource || it.currency == "CNY" }

    private var accountId by
        mutableStateOf(session.legacyLink?.original?.account ?: book.activeAccounts.first().id)
    val account
        get() = accounts.find { it.id == accountId } ?: accounts.first()

    private var customDirection by mutableStateOf<Direction?>(null)
    // A single exceptional income must never change the direction of the remaining batch.
    private var singleDirection by mutableStateOf<Direction?>(null)
    val direction
        get() =
            if (syncingSource) source?.suggested
            else singleDirection?.takeIf { single != null } ?: customDirection ?: source?.suggested

    val postingDirection
        get() = direction?.let { single?.postingDirection(it) ?: it }

    val fixedDirection
        get() = syncingSource || single?.negative == true && direction != null

    val directionTitle
        get() =
            if (single == null && direction == Direction.INCOME && batch.negativeCount > 0) "明细库方向"
            else "收支方向"

    var tag by mutableStateOf("")
        private set

    var month by mutableStateOf("")
        private set

    private var issuesOnly by mutableStateOf(false)
    private var detail by mutableStateOf<Legacy?>(null)
    var amount by mutableStateOf("")
    var date by mutableStateOf("")

    private val pending by derivedStateOf {
        val key = source?.source
        book.legacy.filter { it.source == key }
    }
    val tags by derivedStateOf { pending.map { it.tag }.filter { it.isNotEmpty() }.distinct() }
    val months by derivedStateOf {
        pending.mapNotNull { it.day?.toString()?.take(7) }.distinct().sortedDescending()
    }
    val batch by derivedStateOf {
        val category = tag
        val period = month
        LegacyReviewBatch(
            pending.filter {
                (category.isEmpty() || it.tag == category) &&
                    (period.isEmpty() || it.day?.toString()?.take(7) == period)
            },
            account.currency,
        )
    }
    val showingIssues
        get() = batch.ready.isEmpty() || (issuesOnly && batch.issues.isNotEmpty())

    val visible
        get() = if (showingIssues) batch.issues else batch.ready

    val single
        get() = detail?.takeIf { it in visible }

    val selectionChanged
        get() = detail != null && single == null

    val correctingAmount
        get() = single?.amountProblem(account.currency) != null

    val counts
        get() = listOf("可导入 ${batch.ready.size}", "待处理 ${batch.issues.size}")

    val reasonSummary by derivedStateOf {
        batch.issues
            .groupingBy { it.problems(account.currency) }
            .eachCount()
            .entries
            .joinToString("，") { "${it.value} 笔${it.key}" }
    }
    val priceHint
        get() = "${account.currency} · 最多 ${Money.digits(account.currency)} 位小数"

    val correctionHint
        get() =
            when {
                correctingAmount && amount.isNotBlank() && (editedMinor ?: 0L) <= 0L ->
                    "请输入大于零的金额，$priceHint"
                single?.negative == true && direction == Direction.INCOME ->
                    if (syncingSource) "这笔负数记为支出，仍在原收入页保留负号。" else "这笔负数记为支出，原收入页保持不变。"
                syncingSource -> "确认后将按人民币已入账收支更新原页。未确认的异常记录不受影响。"
                correctingAmount -> "请按实际金额填写。核实结果只记入新账本。"
                else -> "按原金额的绝对值记入新账本，旧库保持原样。"
            }

    val displayedDate
        get() = date.ifBlank { single?.day?.toString().orEmpty() }

    fun price(row: Legacy) = if (session.mask) "••••" else row.amount.ifBlank { "无金额" }

    fun subtitle(row: Legacy): String =
        listOfNotNull(
                if (direction == Direction.INCOME && row.negative) "支出" else null,
                row.day?.toString(),
                row.tag.takeIf { it.isNotBlank() && it != row.caption },
                row.problems(account.currency).ifBlank { null },
            )
            .joinToString(" · ")

    fun selectSource(id: String) {
        if (id == source?.source) return
        chosen = id
        customDirection = null
        tag = ""
        month = ""
        showIssues(false)
    }

    fun selectAccount(id: String) {
        if (id == account.id) return
        accountId = id
        showIssues(false)
    }

    fun selectDirection(label: String) {
        val value = listOf(Direction.INCOME, Direction.EXPENSE).first { it.label == label }
        if (single == null) customDirection = value else singleDirection = value
    }

    fun selectTag(value: String) {
        tag = value
        showIssues(false)
    }

    fun selectMonth(value: String) {
        month = value
        showIssues(false)
    }

    fun showIssues(value: Boolean) {
        issuesOnly = value
        select(null)
    }

    fun select(row: Legacy?) {
        detail = row
        singleDirection = null
        date = ""
        amount = ""
    }

    private val editedDay
        get() = date.takeIf { it.isNotBlank() }?.let { LocalDate.parse(it) }

    private val editedMinor
        get() = if (correctingAmount) Money.parse(amount, account.currency) else null

    val total: Long?
        get() =
            when {
                single != null ->
                    if (correctingAmount) editedMinor
                    else
                        Money.parse(
                            requireNotNull(single).amount.removePrefix("-"),
                            account.currency,
                        )
                showingIssues -> null
                else -> batch.total
            }

    val totalText: String
        get() =
            when {
                session.mask -> "••••"
                total != null ->
                    "${Money.text(requireNotNull(total), account.currency)} ${account.currency}"
                single != null -> "请核对金额"
                else -> "请缩小核对范围"
            }

    private fun display(value: Long): String =
        if (session.mask) "••••" else "${Money.text(value, account.currency)} ${account.currency}"

    val summary: List<Pair<String, String>>
        get() {
            val ready = batch.ready.size
            val expenses = batch.negativeCount
            val debits = batch.negativeTotal
            val all = batch.total
            if (direction != Direction.INCOME || expenses == 0 || debits == null || all == null)
                return listOf("本次入账合计" to totalText)
            return buildList {
                if (ready > expenses) add("收入 · ${ready - expenses} 笔" to display(all - debits))
                add("支出 · $expenses 笔" to display(debits))
            }
        }

    val summaryHint: String
        get() =
            if (direction == Direction.INCOME && batch.negativeCount > 0) "收入库中的负数按支出入账。"
            else "请核对收支方向和账户币种。"

    val selection by derivedStateOf {
        val currency = account.currency
        val dir = direction ?: return@derivedStateOf null
        val row = single
        if (row != null) {
            val adjusted =
                row.copy(
                    day = editedDay ?: row.day,
                    amount = if (correctingAmount) amount else row.amount,
                )
            if (
                adjusted.problems(currency).isNotEmpty() ||
                    (correctingAmount && (editedMinor ?: 0L) <= 0L)
            )
                return@derivedStateOf null
            LegacyImport(book, listOf(row), account, dir, editedDay, editedMinor)
        } else {
            if (showingIssues || batch.total == null || selectionChanged) return@derivedStateOf null
            LegacyImport(book, batch.ready, account, dir)
        }
    }

    val canCommit
        get() = !session.saving && !session.busy && selection != null

    val trashRequest by derivedStateOf {
        val row = single ?: return@derivedStateOf null
        if (!syncingSource) return@derivedStateOf null
        val table =
            session.legacyLink?.sources?.singleOrNull { it.source == row.source }
                ?: return@derivedStateOf null
        LegacyTrash(row, table, book.settings.bookId)
    }

    val canDelete
        get() = !session.saving && !session.busy && trashRequest != null

    fun delete(request: LegacyTrash) {
        // A background read can advance the connection watermark without
        // changing this row. The writer rechecks the book and source binding.
        if (!canDelete || request.row != single) {
            session.notifyUser("核对状态已变化，请重新选择记录")
            return
        }
        session.trashReview(request) { finishReview(request.row.source) }
    }

    val button
        get() =
            when {
                session.busy && session.saving -> "正在处理…"
                session.saving -> "正在入账…"
                direction == null -> "请选择收支方向"
                single != null -> "确认这笔${postingDirection?.label}"
                else ->
                    "导入 ${batch.ready.size} 笔${direction?.importLabel(batch.ready.size, batch.negativeCount)}"
            }

    fun commit(request: LegacyImport) {
        if (session.busy || session.saving) return
        val count = request.rows.size
        session.save(
            close = false,
            success = "已导入 $count 笔${request.label}",
            after = { finishReview(request.rows.first().source) },
            change = request::apply,
        )
    }

    private fun finishReview(oldSource: String) {
        val remaining = book.legacy
        if (remaining.isEmpty()) {
            session.host.close()
            return
        }
        val sameSource = remaining.any { it.source == oldSource }
        if (!sameSource) {
            chosen = sources.firstOrNull()?.source
            customDirection = null
        }
        if (!sameSource || batch.issues.isEmpty() && batch.ready.isEmpty()) {
            tag = ""
            month = ""
        }
        showIssues(sameSource && batch.issues.isNotEmpty())
    }
}
