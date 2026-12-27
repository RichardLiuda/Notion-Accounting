package accounting.ui

import accounting.model.*
import accounting.storage.Preference
import accounting.sync.*
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString

internal fun LedgerSession.network(title: String, silent: Boolean = false, action: suspend () -> Unit) {
    if (busy || demo) return
    busy = true
    progress = title
    lastError = ""
    scope.launch {
        try { action() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            lastError = when (e) {
                is ConnectionError -> e.message.orEmpty()
                is IllegalArgumentException, is IllegalStateException -> e.message?.takeIf { msg ->
                    msg.length < 115 && msg.any { it in '一'..'龥' }
                } ?: "记录格式不匹配，请核对模板和备份"
                else -> "未能完成操作，请检查网络和存储空间"
            }
            if (!silent) notifyUser(lastError)
        } finally {
            busy = false
            progress = ""
        }
    }
}

internal fun LedgerSession.client(token: String) = Notion(http,token.trim()) { progress = it }

internal suspend fun LedgerSession.includeLegacy(preview: LegacyPreview) {
    val link = preview.link
    store.setOption("legacy",format.encodeToString(link))
    legacyLink = link
    apply { b -> b.edit(*preview.rows.toTypedArray()) }
}

internal suspend fun LedgerSession.connect(snapshot: Snapshot, token: String, replace: Boolean) {
    val (b,link) = snapshot.join(current,replace)
    require(host.saveSecret("ledger",token.trim())) { "系统无法安全保存令牌，本机可继续使用" }
    replaceBook(b,link)
    enqueueSync()
}

fun LedgerSession.disconnect(legacy: Boolean = false) {
    network("正在断开") {
        val key = if (legacy) "legacy" else "ledger"
        require(host.saveSecret(key,"")) { "无法清除系统凭据，请重试" }
        if (legacy) {
            store.setOption("legacy","")
            legacyLink = null
        } else {
            store.setOption("connection","")
            connection = null
        }
        notifyUser("已断开，保留本机数据")
    }
}

fun LedgerSession.sync(full: Boolean = false) {
    network("正在同步",silent = !full) {
        connection?.let { active ->
            val token = requireNotNull(host.secret("ledger")) { "请重新连接 Notion" }
            val result = Synchronizer(client(token), this) { progress = it }.sync(active, full)
            store.setOption("connection",format.encodeToString(result))
            connection = result
        }
        legacyLink?.let { link ->
            val token = requireNotNull(host.secret("legacy")) { "请重新连接旧库" }
            val data = client(token).inspectLegacy(link.source,link.fields)
            apply { b -> b.edit(*data.rows.toTypedArray()) }
        }
        if (full) notifyUser(if (current.conflicts.isEmpty() && current.unsent == 0) "已同步" else "已核对远端，仍有待处理的记录")
    }
}

fun LedgerSession.fetchRates() {
    network("正在获取欧洲央行参考价") {
        val b = current
        val prices = referenceRates(http,b.settings.base,b.accounts.map { it.currency }.toSet())
        val fresh = prices.filter { p -> b.documents[p.id]?.effective.let { it == null || (it is Rate && it.quote.source == "ECB") } }
        apply { it.addPrices(fresh) }
        enqueueSync()
        notifyUser("已更新 ${fresh.size} 个参考价，手动报价保持不变")
    }
}
