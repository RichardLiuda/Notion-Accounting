package accounting.ui

import accounting.model.*
import accounting.sync.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun LedgerSession.originalToken() =
    requireNotNull(host.secret("legacy")?.takeIf { it.isNotBlank() }) { "请重新检查已保存的原库连接" }

internal suspend fun LedgerSession.activateOriginal(preview: OriginalPreview, api: Notion) {
    require(
        !demo &&
            !originalMode &&
            connection == null &&
            legacyLink == preview.expectedLink &&
            current === preview.expected
    ) {
        "账本或连接已变更，请返回重新预览"
    }
    val link = withContext(Dispatchers.Default) { api.activateOriginal(preview) }
    commitOriginal(preview.expectedLink, link, preview)
}

fun LedgerSession.pauseOriginal() {
    network("正在暂停原库同步") {
        val link = requireNotNull(legacyLink)
        val options = requireNotNull(link.original)
        commitOriginal(
            link,
            link.copy(additional = link.additional + options.otherSources, original = null),
        )
        notifyUser("已暂停原库双向同步，保留本机连接和页面匹配")
    }
}

fun LedgerSession.originalSummary(): String {
    val queue = originalQueue ?: return "原库只读"
    return when {
        lastError.isNotBlank() -> "同步未完成，请在 Notion 同步中查看"
        queue.corrections > 0 -> "有 ${queue.corrections} 笔负数收入待核对"
        queue.conflicts.isNotEmpty() -> "原库有 ${queue.conflicts.size} 笔冲突待选择"
        queue.uncertain.isNotEmpty() -> "有 ${queue.uncertain.size} 笔创建结果待核对"
        queue.unreadable > 0 -> "有 ${queue.unreadable} 个原页暂不可读，本机记录已保留"
        queue.pending > 0 -> "本机已保存 · ${queue.pending} 笔等待同步"
        queue.relations.isNotEmpty() -> "有 ${queue.relations.size} 笔周月关联待补齐"
        legacyLink?.original?.lastSync == 0L -> "原库双向同步已启用"
        else -> "已同步原库 · 仅人民币已入账收支"
    }
}

/** The two snapshots remain on the device when sync is paused or a backup is restored. */
fun Document.needsOriginalChoice() = remote == null && original?.conflict != null

fun IncomeCorrection.amountText(mask: Boolean): String =
    if (mask) "•••• $currency" else "${Money.text(total, currency)} $currency"

fun IncomeCorrection.confirmation(mask: Boolean): String =
    "将 $count 笔收入改为支出，合计 ${amountText(mask)}。保留原页、本机备注和金额，余额与统计会重新计算。"

fun LedgerSession.correctIncome(plan: IncomeCorrection) {
    if (busy || saving || plan !in incomeCorrections) {
        notifyUser("账目已变化或正在同步，请重新核对")
        return
    }
    save(close = false, success = "已将 ${plan.count} 笔收入改为支出", change = plan::apply)
}

fun LedgerSession.originalChoiceHint(doc: Document): String =
    when {
        doc.hasImportedDebit() -> "原页金额为负。请选择要保留的金额、日期、分类和备注，两种选择都将这笔流水改为支出。"
        originalQueue?.conflicts?.contains(doc) == true -> "选择前这笔流水不会被覆盖，其他流水照常同步。"
        connection != null -> "这里显示上次读取的原库版本。选择后会按当前模板同步，不会写入原库。"
        else -> "这里显示上次读取的原库版本。选择只更新本机，恢复原库同步时会重新核对。"
    }

fun Document.localChoiceTitle() = if (hasImportedDebit()) "保留本机内容并改为支出" else "保留本机版本"

fun Document.remoteChoiceTitle() = if (hasImportedDebit()) "使用原页支出" else "使用 Notion 版本"

fun Document.choiceLabel(local: Boolean): String {
    val title = if (local) "本机版本" else "Notion 版本"
    if (original?.sourceDirection != Direction.INCOME) return title
    val value = if (local) originalValue() else original.conflict ?: return title
    if (value.removed) return title
    return "$title · ${if (value.negative) "支出" else "收入"}"
}

fun LedgerSession.entrySyncStatus(doc: Document): String {
    if (demo) return "仅示例"
    val queue = originalQueue
    if (queue != null)
        return when {
            (doc.original?.page ?: (doc.current.item as? Entry)?.legacyPage) in
                legacyLink?.original?.unreadable.orEmpty() -> "原页暂不可读"
            doc.isIncomeCorrection() -> "负数收入待核对"
            doc in queue.conflicts -> "原库冲突待核对"
            doc in queue.uncertain -> "创建结果待核对"
            doc in queue.create || doc in queue.revise || doc in queue.trash -> "等待同步原库"
            doc in queue.relations -> "待补周月关联"
            doc.original?.page != null &&
                legacyLink?.sources?.any { it.source == doc.original.source } == true -> "已同步原库"
            else -> "保存在本机"
        }
    return when {
        connection == null -> "保存在本机"
        doc.dirty -> "等待同步"
        else -> "已同步"
    }
}

const val originalScope = "仅同步人民币账户已入账的支出和收入。外币、转账、退款、待到账和计划留在本机。"
const val originalWarning = "修改会双向同步，删除会移入对方回收站。双方都改过的流水等你选择。周月按原公式关联，缺少对应总结时会补建总结页。"
const val originalRetryHint = "请先完整同步并在原库核实。只有确定对应页面没有创建时才允许重试，避免重复。"

val OriginalPreview.confirmTitle: String
    get() =
        when {
            queue.create.isNotEmpty() -> "启用并补传 ${queue.create.size} 笔"
            queue.pending > 0 -> "启用并同步 ${queue.pending} 笔变更"
            else -> "确认启用原库同步"
        }

fun LegacyLink.retryDescription(doc: Document, book: Book, mask: Boolean): String {
    val pending = doc.original?.summaryPending
    val title = pending?.let { key ->
        val match = original?.summaries?.entries?.find { it.value == key.substringBefore('|') }
        "${match?.key.orEmpty()} · ${key.substringAfter('|')}"
    }
    return listOfNotNull(title, describe(doc.current, book, mask)).joinToString(" · ")
}

fun OriginalPreview.counts(): List<Pair<String, String>> = buildList {
    fun count(name: String, n: Int) {
        add(name to "$n 笔")
    }
    count("待上传新流水", queue.create.size)
    count("已匹配原页", merge.matched)
    count("更新原页", queue.revise.size)
    count("原页移入回收站", queue.trash.size)
    count("下载到本机", merge.newEntries)
    count("更新本机", merge.changed)
    count("本机移入回收站", merge.deleted)
    count("冲突待选择", queue.conflicts.size)
    if (queue.corrections > 0) count("负数收入待核对", queue.corrections)
    if (queue.unreadable > 0) count("原页不可读 · 跳过", queue.unreadable)
    if (queue.uncertain.isNotEmpty()) count("创建待核对", queue.uncertain.size)
    count("旧账单独核对", merge.book.legacy.size)
    count("仅保留在本机", queue.localOnly)
}

fun OriginalValue.description(mask: Boolean): String = buildList {
    if (removed) add("已删除")
    add(date?.toString() ?: "缺日期")
    add(category)
    add(if (mask) "••••••" else "${amount.ifBlank { "缺金额" }} CNY")
    if (note.isNotBlank()) add(note)
}
    .joinToString(" · ")

@Stable
class OriginalSetup(private val s: LedgerSession) {
    private val saved = s.legacyLink
    private val bookId = s.current.settings.bookId
    val accounts = s.current.activeAccounts.filter { it.currency == "CNY" }
    var account by mutableStateOf(accounts.firstOrNull()?.id.orEmpty())
    private var choices by mutableStateOf(saved?.sources.orEmpty())

    private fun single(direction: Direction) =
        choices.singleOrNull { it.suggested == direction }?.source.orEmpty()

    var expense by mutableStateOf(single(Direction.EXPENSE))
    var income by mutableStateOf(single(Direction.INCOME))
    var preview by mutableStateOf<OriginalPreview?>(null)
        private set

    val ready
        get() =
            account.isNotBlank() &&
                (expense.isNotBlank() || income.isNotBlank()) &&
                expense != income &&
                saved != null

    fun choices(direction: Direction): List<Pair<String, String>> =
        listOf("" to "仅本机") +
            choices
                .filter { it.suggested == null || it.suggested == direction }
                .map { it.source to it.title.ifBlank { direction.label + "明细" } }

    fun reset() {
        preview = null
    }

    private fun validate(): LegacyLink {
        require(
            saved != null &&
                s.legacyLink == saved &&
                s.current.settings.bookId == bookId &&
                !s.originalMode &&
                s.connection == null &&
                !s.demo
        ) {
            "连接已改变，请返回同步设置重新检查"
        }
        return saved
    }

    fun search() {
        s.network("正在查找已授权的原明细库") {
            val link = validate()
            val others = s.client(s.originalToken()).discoverLegacy("", link.sources)
            validate()
            choices =
                (link.sources +
                        others.map { LegacySource(it.id, emptyMap(), it.title, it.suggested) })
                    .distinctBy { it.source }
            if (expense.isEmpty()) expense = single(Direction.EXPENSE)
            if (income.isEmpty()) income = single(Direction.INCOME)
            s.notifyUser("已找到 ${choices.size} 个明细库，请核对收支方向")
        }
    }

    fun inspect() {
        s.network("正在只读核对原库") {
            val link = validate()
            require(ready) { "请检查人民币账户和收支方向" }
            val before = s.current
            val target = account
            val selected =
                listOf(expense to Direction.EXPENSE, income to Direction.INCOME)
                    .filter { it.first.isNotBlank() }
                    .map { (id, direction) ->
                        choices.single { it.source == id }.copy(suggested = direction)
                    }
            val api = s.client(s.originalToken())
            val plan =
                withContext(Dispatchers.Default) {
                    api.previewOriginal(before, link, target, selected)
                }
            validate()
            require(s.current === before) { "账本已更新，请重新预览" }
            preview = plan
        }
    }

    fun confirm() {
        val plan = preview ?: return
        s.network("正在启用原库同步") {
            validate()
            s.activateOriginal(plan, s.client(s.originalToken()))
            s.host.close()
            s.notifyUser("已启用原库双向同步")
            s.enqueueSync()
        }
    }
}
