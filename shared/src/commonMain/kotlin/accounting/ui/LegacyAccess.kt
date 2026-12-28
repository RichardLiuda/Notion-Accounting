package accounting.ui

import accounting.sync.*
import androidx.compose.runtime.*

/** Detection is local and read-only. This value contains neither the old nor the new token. */
class PreviousNotion
internal constructor(
    internal val database: String = "",
    internal val slot: String? = null,
    val week: Boolean = false,
    val month: Boolean = false,
    internal val saved: LegacyLink? = null,
) {
    val hasToken
        get() = slot != null

    val hasDatabase
        get() = database.isNotBlank() || saved != null

    val found
        get() = hasToken || hasDatabase || week || month

    val sealed
        get() = slot == "legacy"

    internal companion object {
        fun detect(host: MobileHost, known: LegacyLink?): PreviousNotion {
            val secured = !host.secret("legacy").isNullOrBlank()
            val original = !host.secret("v1").isNullOrBlank()
            return PreviousNotion(
                database = host.previousDatabase()?.trim().orEmpty(),
                slot =
                    when {
                        secured && (known != null || !original) -> "legacy"
                        original -> "v1"
                        else -> null
                    },
                week = host.previousSummary(true),
                month = host.previousSummary(false),
                saved = known,
            )
        }
    }
}

internal fun LegacySource.choice() = Source(source, title.ifBlank { "旧交易库" }, suggested)

/** Group the pending rows before the user chooses a direction. Never batch two sources together. */
val LedgerSession.legacySources: List<LegacySource>
    get() {
        val metadata =
            (legacyLink ?: previousNotion.saved)?.sources.orEmpty().associateBy { it.source }
        return current.legacy
            .map { it.source }
            .distinct()
            .mapIndexed { index, id ->
                val item = metadata[id] ?: LegacySource(id, emptyMap())
                item.copy(title = item.title.ifBlank { "旧交易库 ${index + 1}" })
            }
    }

/** One in-memory form per sheet. Never persist it to saved state, drafts, backups or logs. */
@Stable
class LegacyAccess(private val session: LedgerSession) {
    private val original = session.legacyLink
    private val previous = session.previousNotion
    private val known = previous.saved?.sources.orEmpty()
    private val book = session.current.settings.bookId
    private var generation = 0

    private fun state(found: Boolean) = if (found) "已找到" else "未找到"

    val status =
        listOf(
            "连接令牌" to if (previous.sealed) "已加密保存" else state(previous.hasToken),
            "交易库" to state(previous.hasDatabase),
            "周度总结" to state(previous.week),
            "月度总结" to state(previous.month),
        )

    val setupHint: String
        get() =
            when {
                previous.hasToken -> "已填入本机可用配置。确认接入后才会加密保存，周、月总结无需填写。"
                previous.found -> "请在 Notion 开发者门户查看原内部连接令牌，仅在本机填写。周、月总结无需填写。"
                else -> "若 1.0 在编译时写入了连接，更新后可能读不到旧安装包里的配置。请保留本机数据，在下方填写原内部连接令牌，再查找已授权的明细库。"
            }

    private var secret by
        mutableStateOf(
            if (session.demo) ""
            else previous.slot?.let { session.host.secret(it) }?.trim().orEmpty()
        )
    private var target by
        mutableStateOf(
            if (known.isEmpty()) previous.database else known.singleOrNull()?.source.orEmpty()
        )

    var token: String
        get() = secret
        set(value) {
            if (secret == value) return
            secret = value
            invalidate()
        }

    var link: String
        get() = target
        set(value) {
            if (target == value) return
            target = value
            invalidate()
        }

    var sources by mutableStateOf(known.map { it.choice() })
        private set

    var selected by mutableStateOf(sources.map { it.id }.toSet())
        private set

    var preview by mutableStateOf<LegacyPreview?>(null)
        private set

    fun reset() {
        generation++
        preview = null
        session.lastError = ""
    }

    private fun invalidate() {
        reset()
        sources = emptyList()
        selected = emptySet()
    }

    fun toggle(id: String) {
        if (session.busy || sources.none { it.id == id }) return
        reset()
        selected = if (id in selected) selected - id else selected + id
    }

    fun search() {
        if (session.busy) return
        target = ""
        invalidate()
        inspect()
    }

    fun inspect() {
        if (session.busy) return
        reset()
        val checked = generation
        val discovery = sources.isEmpty()
        session.network(if (discovery) "正在查找旧交易库" else "正在只读检查") {
            val api = session.client(token)
            if (discovery) {
                val matches = api.discoverLegacy(link, known)
                if (checked != generation) return@network
                sources = matches
                selected = matches.map { it.id }.toSet()
                // For a workspace search or multiple sources let the user choose before
                // querying any transaction rows.
                if (matches.size > 1 || link.isBlank()) return@network
            }
            val result = api.inspectLegacySources(sources.filter { it.id in selected }, known)
            if (checked == generation) preview = result
        }
    }

    fun enable() {
        val data = preview ?: return
        session.network("正在保存旧库连接") {
            require(session.current.settings.bookId == book) { "本机账本已变更，请重新检查" }
            session.includeLegacy(data, token.trim(), original)
            secret = ""
            preview = null
            session.notifyUser("已只读接入，旧账待核对")
            session.host.close()
        }
    }
}
