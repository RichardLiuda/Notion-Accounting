package accounting.sync

import accounting.model.*

/**
 * A single confirmed review row. Never enqueue a deferred delete or turn an invalid amount into an
 * entry.
 */
class LegacyTrash
internal constructor(
    internal val row: Legacy,
    private val source: LegacySource,
    private val bookId: String,
) {
    val title = "删除这笔旧账？"
    val message = "将「${row.caption.take(46)}」的原页移入 Notion 回收站，并从本机核对列表移除。可在 Notion 中恢复。"
    val action = "移入回收站"

    private fun verify(book: Book, key: String = "") {
        require(
            book.settings.bookId == bookId &&
                row.id == "legacy:${row.page}" &&
                row in book.legacy &&
                book.documents[row.id]?.remote == null
        ) {
            "待核对记录已变更，请重新选择"
        }
        val index = OriginalIndex(book)
        require(row.page !in index.pages && key !in index.keys) {
            "该原页已关联本机流水，请在记录页核对"
        }
    }

    internal suspend fun run(api: Notion, storage: SyncStorage, active: LegacyLink) {
        val options = requireNotNull(active.original) { "请先开启原库双向同步" }
        require(source.source == row.source && active.routes()[source.suggested] == source) {
            "明细库连接已变化，请重新核对"
        }
        require(row.edited.isNotBlank() && notionId(row.page) == row.page) {
            "缺少原页版本，请先完整同步"
        }
        require(row.page !in options.unreadable) { "原页暂不可读，请检查授权后完整同步" }
        verify(storage.apply { it })
        try {
            val table = api.originalTable(source)
            require(
                ORIGINAL_KEY in source.fields &&
                    table.fields.ids == source.fields &&
                    table.targets.all { (name, id) -> options.summaries[name] == id }
            ) {
                "原库字段已变化，请重新核对"
            }
            val remote = api.readOriginal(table, row.page)
            if (!remote.removed) {
                require(remote.raw == row) { "原页已变更，未删除。请先同步再核对" }
                verify(storage.apply { it }, remote.key)
                // A delayed retry must re-read the page and require a new confirmation.
                try {
                    api.updateOriginalPage(
                        table.source,
                        row.page,
                        trash = true,
                        retryRateLimit = false,
                    )
                    require(api.readOriginal(table, row.page).removed) {
                        "尚未确认原页已移入回收站，请完整同步后核对"
                    }
                } catch (error: ConnectionError) {
                    if (error.definite) throw error
                    throw ConnectionError("原页状态未确认，本机仍保留这笔。请先完整同步再核对")
                }
            }
            storage.apply {
                verify(it, remote.key)
                it.edit(remove = setOf(row.id))
            }
        } catch (_: UnreadableOriginalPage) {
            throw IllegalArgumentException("无法核实原页状态，已保留核对记录。请检查授权后同步")
        }
    }
}
