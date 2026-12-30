package accounting.ui

import accounting.sync.*
import androidx.compose.runtime.*

/** Optional, so installing a file picker does not change the common mobile host contract. */
interface LegacyBackupHost {
    fun pickV1Backup(form: LegacyAccess)

    fun cancelV1Backup(form: LegacyAccess) = Unit
}

/** Short-lived, in-memory result of a local v1 file scan. Renderers see presence only. */
class V1Connection(token: String, database: String, week: Boolean, month: Boolean) {
    private val key = token.trim()
    private val source = database.trim()
    val hasToken = key.isNotEmpty()
    val hasDatabase = source.isNotEmpty()
    val usable = hasToken || hasDatabase
    val found = usable || week || month
    val status =
        listOf(
            "连接令牌" to presence(hasToken),
            "交易库" to presence(hasDatabase),
            "周度总结" to presence(week),
            "月度总结" to presence(month),
        )

    internal fun tokenOr(fallback: String) = key.ifEmpty { fallback }

    internal fun databaseOr(fallback: String) = source.ifEmpty { fallback }

    override fun toString() = "V1Connection"
}

private fun presence(found: Boolean) = if (found) "已找到" else "未找到"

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
        val link = legacyLink ?: previousNotion.saved
        val metadata =
            (link?.sources.orEmpty() + link?.original?.otherSources.orEmpty()).associateBy {
                it.source
            }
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

    val status =
        listOf(
            "连接令牌" to if (previous.sealed) "已加密保存" else presence(previous.hasToken),
            "交易库" to presence(previous.hasDatabase),
            "周度总结" to presence(previous.week),
            "月度总结" to presence(previous.month),
        )

    val setupHint: String
        get() =
            when {
                backupApplied -> "已从 1.0 备份填入本次表单。只读检查后，确认接入才会加密保存。"
                previous.hasToken -> "已填入本机可用配置。确认接入后才会加密保存，周、月总结无需填写。"
                previous.found ->
                    "在 Notion 开发者门户查找原连接。把 1.0 的 API Key 填入下方令牌栏，无需加 Bearer。周、月总结无需填写。"
                canPickBackup ->
                    "1.0 的 API Key 就是内部连接令牌。粘贴原值，无需加 Bearer。链接留空可查找已授权的旧库。自行编译的版本也可从旧工程 ZIP 或 APK 读取。"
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

    // The imported key and ID never enter the editable fields, even after confirmation.
    // A separate snapshot lets undo restore hand-entered fields and a previous source selection.
    private class Applied(
        val offer: V1Connection,
        val priorToken: String,
        val priorLink: String,
        val priorSources: List<Source>,
        val priorSelection: Set<String>,
    ) {
        var useDatabase by mutableStateOf(offer.hasDatabase)
    }

    private var applied by mutableStateOf<Applied?>(null)

    val canPickBackup
        get() = session.host is LegacyBackupHost && !session.demo

    var readingBackup by mutableStateOf(false)
        private set

    var backupOffer by mutableStateOf<V1Connection?>(null)
        private set

    var backupError by mutableStateOf("")
        private set

    val backupApplied
        get() = applied != null

    val backupHasToken
        get() = applied?.offer?.hasToken == true

    val backupHasDatabase
        get() = applied?.useDatabase == true

    val hasToken
        get() = backupHasToken || secret.isNotBlank()

    val hasDatabase
        get() = backupHasDatabase || target.isNotBlank()

    private val activeToken
        get() = applied?.offer?.tokenOr(secret) ?: secret

    private val activeLink
        get() = applied?.takeIf { it.useDatabase }?.offer?.databaseOr(target) ?: target

    private val choosing
        get() = readingBackup || backupOffer != null

    val backupPreviewHint: String
        get() {
            val offer = backupOffer ?: return ""
            if (!offer.usable)
                return if (offer.found) "只找到总结配置。迁入旧账需要连接令牌或交易库，请换用其他备份或手动填写。"
                else "未找到 1.0 连接配置，请换用其他备份或手动填写。"
            return buildString {
                if (hasToken || hasDatabase || sources.isNotEmpty() || previous.found)
                    append("只更改本次填写，可撤销。不会覆盖已保存的配置。")
                if (!offer.hasToken) append(if (hasToken) "继续使用当前令牌。" else "还需手动填写令牌。")
                if (!offer.hasDatabase)
                    append(if (hasDatabase) "保留当前交易库链接。" else "可补填账本链接或查找已授权的旧库。")
                append("确认填入不会联网或保存。点按只读检查或查找旧库后才会访问 Notion。")
            }
        }

    fun chooseBackup() {
        val picker = session.host as? LegacyBackupHost ?: return
        if (!canPickBackup || choosing || backupApplied || session.busy || preview != null) return
        reset()
        backupError = ""
        readingBackup = true
        try {
            picker.pickV1Backup(this)
        } catch (_: Exception) {
            receiveBackup(null, "无法打开文件选择器，请重试或手动填写。")
        }
    }

    /** A host may provide a fixed, user-facing error, never the original exception or file path. */
    fun receiveBackup(offer: V1Connection?, error: String = "") {
        if (!readingBackup) return
        if (!canPickBackup || session.book?.settings?.bookId != book) {
            cancelBackup()
            return
        }
        backupError = error
        backupOffer = offer?.takeIf { error.isBlank() }
        readingBackup = false
    }

    fun confirmBackup() {
        val offer = backupOffer ?: return
        if (
            !offer.usable ||
                !canPickBackup ||
                session.busy ||
                session.book?.settings?.bookId != book
        )
            return
        applied = Applied(offer, secret, target, sources, selected)
        cancelBackup()
        invalidate()
    }

    fun cancelBackup() {
        val reading = readingBackup
        readingBackup = false
        backupOffer = null
        backupError = ""
        if (reading) (session.host as? LegacyBackupHost)?.cancelV1Backup(this)
    }

    fun undoBackup() {
        val originalInput = applied ?: return
        if (session.busy) return
        reset()
        secret = originalInput.priorToken
        target = originalInput.priorLink
        sources = originalInput.priorSources
        selected = originalInput.priorSelection
        applied = null
    }

    fun editBackupLink() {
        if (session.busy || !backupHasDatabase) return
        target = ""
        applied?.useDatabase = false
        invalidate()
    }

    var token: String
        get() = if (backupHasToken) "" else secret
        set(value) {
            if (backupHasToken || choosing || secret == value) return
            secret = value
            invalidate()
        }

    var link: String
        get() = if (backupHasDatabase) "" else target
        set(value) {
            if (backupHasDatabase || choosing || target == value) return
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
        backupError = ""
        session.lastError = ""
    }

    private fun invalidate() {
        reset()
        sources = emptyList()
        selected = emptySet()
    }

    fun toggle(id: String) {
        if (choosing || session.busy || sources.none { it.id == id }) return
        reset()
        selected = if (id in selected) selected - id else selected + id
    }

    fun search() {
        if (choosing || session.busy || !hasToken) return
        target = ""
        applied?.useDatabase = false
        invalidate()
        inspect()
    }

    fun inspect() {
        if (choosing || session.busy || !hasToken) return
        reset()
        val checked = generation
        val discovery = sources.isEmpty()
        session.network(if (discovery) "正在查找旧交易库" else "正在只读检查") {
            val api = session.client(activeToken)
            if (discovery) {
                val sourceLink = activeLink
                val matches = api.discoverLegacy(sourceLink, known)
                if (checked != generation) return@network
                sources = matches
                selected = matches.map { it.id }.toSet()
                // For a workspace search or multiple sources let the user choose before
                // querying any transaction rows.
                if (matches.size > 1 || sourceLink.isBlank()) return@network
            }
            val result = api.inspectLegacySources(sources.filter { it.id in selected }, known)
            if (checked == generation) preview = result
        }
    }

    fun enable() {
        if (choosing || session.busy || !hasToken) return
        val data = preview ?: return
        session.network("正在保存旧库连接") {
            require(session.current.settings.bookId == book) { "本机账本已变更，请重新检查" }
            session.includeLegacy(data, activeToken.trim(), original)
            secret = ""
            target = ""
            applied = null
            preview = null
            session.notifyUser("已只读接入，旧账待核对")
            session.host.close()
        }
    }
}
