package accounting.ui

import accounting.model.*
import accounting.sync.*
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString

private fun Exception.userMessage() =
    when (this) {
        is ConnectionError -> message.orEmpty()
        is IllegalArgumentException,
        is IllegalStateException ->
            message?.takeIf { msg -> msg.length < 115 && msg.any { it in '一'..'龥' } }
                ?: "记录格式不匹配，请核对模板和备份"
        else -> "未能完成操作，请检查网络和存储空间"
    }

fun LedgerSession.network(
    title: String,
    silent: Boolean = false,
    notion: Boolean = true,
    action: suspend () -> Unit,
) {
    if (busy || demo) return
    busy = true
    progress = title
    // Exchange rates and local maintenance still report failures, but must not
    // replace a persistent warning about the Notion connection.
    if (notion) lastError = ""
    scope.launch {
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = e.userMessage()
            if (notion) lastError = error
            if (!silent) notifyUser(error)
        } finally {
            busy = false
            progress = ""
        }
    }
}

fun LedgerSession.client(token: String) =
    notionClient?.invoke(token.trim()) ?: Notion(http, token.trim()) { progress = it }

suspend fun LedgerSession.connect(snapshot: Snapshot, token: String, replace: Boolean) {
    require(!originalMode) { "请先暂停原库双向同步" }
    val before = current
    val (b, link) = withContext(Dispatchers.Default) { snapshot.join(before, replace) }
    replaceBook(b, link, expected = before, token = token.trim())
    enqueueSync()
}

fun LedgerSession.disconnect(legacy: Boolean = false) {
    network("正在断开") {
        clearConnection(legacy)
        notifyUser("已断开，保留本机数据")
    }
}

fun LedgerSession.sync(full: Boolean = false) {
    if (connection == null && !originalMode && (!full || legacyLink == null)) return
    network("正在同步", silent = !full) {
        synchronize(full, ::client)
        if (full)
            notifyUser(
                when {
                    originalMode -> originalSummary()
                    connection == null -> "旧库已读取，${current.legacy.size} 笔待核对"
                    current.conflictCount != 0 || current.unsent != 0 -> "已核对远端，仍有待处理的记录"
                    current.legacy.isNotEmpty() -> "已同步，${current.legacy.size} 笔旧账待核对"
                    else -> "已同步"
                }
            )
    }
}

/**
 * New entries never trigger a full scan of a legacy database. A manual refresh checks both
 * connections independently, even if one of their tokens was revoked.
 */
internal suspend fun LedgerSession.synchronize(full: Boolean, open: (String) -> Notion) {
    require(!demo) { "请先退出示例账本" }
    val original = legacyLink
    if (original?.original != null) {
        require(connection == null) { "请先断开新版模板连接" }
        val api = open(originalToken())
        val bookId = current.settings.bookId
        val session = this
        // Decode and reconcile pages off the UI thread. Publish a fully committed book and
        // update platform alerts on the UI thread, even if a window closed during the request.
        val writer =
            object : SyncStorage {
                override suspend fun apply(change: (Book) -> Book) =
                    withContext(Dispatchers.Main.immediate) {
                        session.apply {
                            require(
                                legacyLink == original && it.settings.bookId == bookId && !demo
                            ) {
                                "账本或原库连接已切换，已停止同步"
                            }
                            change(it)
                        }
                    }
            }
        val result =
            withContext(Dispatchers.Default) {
                OriginalSynchronizer(api, writer) { progress = it }.sync(original, full)
            }
        commitOriginal(original, result)
        return
    }
    val problems = mutableListOf<String>()
    suspend fun attempt(name: String, action: suspend () -> Unit) {
        try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problems.add("$name · ${e.userMessage()}")
        }
    }
    connection?.let { active ->
        attempt("新版模板") {
            val token = requireNotNull(host.secret("ledger")) { "请重新连接 Notion" }
            val result = Synchronizer(open(token), this) { progress = it }.sync(active, full)
            require(connection == active) { "连接已变更，请重新同步" }
            store.setOption("connection", format.encodeToString(result))
            connection = result
        }
    }
    if (full)
        legacyLink?.let { link ->
            attempt("旧库") {
                val token = requireNotNull(host.secret("legacy")) { "请重新连接旧库" }
                val data =
                    open(token).inspectLegacySources(link.sources.map { it.choice() }, link.sources)
                refreshLegacy(link, data)
                problems.addAll(data.warnings)
            }
        }
    if (problems.isNotEmpty()) throw ConnectionError(problems.joinToString("。"))
}

fun LedgerSession.fetchRates() {
    network("正在获取欧洲央行参考价", notion = false) {
        val b = current
        val prices = referenceRates(http, b.settings.base, b.accounts.map { it.currency }.toSet())
        val fresh = prices.filter { p ->
            b.documents[p.id]?.effective.let {
                it == null || (it is Rate && it.quote.source == "ECB")
            }
        }
        apply { it.addPrices(fresh) }
        enqueueSync()
        notifyUser("已更新 ${fresh.size} 个参考价，手动报价保持不变")
    }
}
