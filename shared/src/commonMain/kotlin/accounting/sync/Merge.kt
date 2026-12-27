package accounting.sync

import accounting.model.*
import kotlinx.serialization.Serializable

@Serializable
data class Connection(
    val database: String,
    val source: String,
    val book: String,
    val lastSync: Long = 0,
    val lastFull: Long = 0,
    val cursor: String? = null,
    val fields: Map<String, String> = emptyMap(),
)

data class Remote(
    val page: String,
    val book: String,
    val version: Version,
    val edited: String = "",
) {
    val id
        get() = version.item.id
}

fun Version.matches(other: Version?) =
    other != null && item == other.item && removed == other.removed

private fun Remote.asDocument() = Document(version, page, version)

/** Pull all pages for each stable id before constructing one validated view of the ledger. */
fun mergeRecords(existing: Book?, rows: List<Remote>, expected: String): Book {
    val next = existing?.documents.orEmpty().toMutableMap()
    require(existing == null || existing.settings.bookId == expected) { "本地账本与连接不匹配" }
    require(rows.all { it.book == expected }) { "目标库含另一个账本的数据，已停止同步" }
    for ((id, group) in rows.groupBy { it.id }) {
        val old = next[id]
        val superseded =
            group.flatMap { it.version.superseded }.toSet() + old?.current?.superseded.orEmpty()
        val versions =
            group
                .filter { it.version.operation !in superseded }
                .sortedWith(
                    compareByDescending<Remote> { it.version.superseded.size }.thenBy { it.page }
                )
        if (versions.isEmpty()) {
            require(old != null) { "记录的修订链不完整" }
            continue
        }
        val first = versions.first()
        val v = first.version
        val other = versions.drop(1).firstOrNull { !it.version.matches(v) }
        require(old == null || old.current.item::class == v.item::class) { "记录标识对应了不同的数据类型" }
        next[id] =
            when {
                other != null -> {
                    val previous =
                        old?.synced?.takeUnless {
                            it.matches(v) && old.remote == null && old.page == null
                        }
                    val mine = if (old != null && old.dirty) old.current else v
                    val theirs = if (mine.matches(v)) other else first
                    Document(mine, first.page, previous, theirs.version, theirs.page)
                }
                old == null -> first.asDocument()
                old.remote != null && !old.current.matches(v) ->
                    old.copy(remote = v, remotePage = first.page)
                old.current.matches(v) -> first.asDocument()
                v.matches(old.synced) ->
                    old.copy(page = first.page, synced = v, uncertainCreate = false)
                !old.dirty -> first.asDocument()
                else -> old.copy(remote = v, remotePage = first.page, uncertainCreate = false)
            }
    }
    val result = Book(next).validated()
    require(result.settings.bookId == expected) { "目标账本的标识已变更" }
    return result
}

fun Book.resolveConflict(id: String, keepLocal: Boolean): Book {
    val doc = requireNotNull(documents[id])
    val other = requireNotNull(doc.remote) { "这条记录已处理" }
    val chosen = if (keepLocal) doc.current else other
    val version =
        Version(
            chosen.item,
            chosen.removed,
            superseded =
                other.superseded + doc.current.superseded + other.operation + doc.current.operation,
        )
    val page = doc.remotePage ?: doc.page
    return Book(documents + (id to Document(version, page, other))).validated()
}

fun Book.replace(doc: Document) = Book(documents + (doc.id to doc)).validated()

/** Binding never silently replaces an existing nonempty book, even after a restore. */
fun Book.detached(): Book =
    Book(
            documents.mapValues { (_, doc) ->
                require(doc.remote == null) { "先处理同步冲突，再迁移到新账本" }
                Document(doc.current)
            }
        )
        .validated()

data class Snapshot(
    val rows: List<Remote>,
    val database: String,
    val source: String,
    val fields: Map<String, String>,
) {
    val bookId
        get() = rows.firstOrNull()?.book

    val remote by lazy { bookId?.let { mergeRecords(null, rows, it) } }

    fun join(local: Book, allowReplace: Boolean): Pair<Book, Connection> {
        val result =
            when {
                rows.isEmpty() -> local.detached()
                bookId == local.settings.bookId -> mergeRecords(local, rows, local.settings.bookId)
                allowReplace -> requireNotNull(remote)
                else -> error("请先导出本机备份并确认加入另一账本")
            }
        return result to Connection(database, source, result.settings.bookId, fields = fields)
    }
}
