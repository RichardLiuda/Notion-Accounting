package accounting.sync

import accounting.model.*
import io.ktor.http.*
import kotlin.time.Instant
import kotlinx.serialization.json.*

/**
 * Database transactions can interleave with network requests. Re-read the book inside each commit.
 */
interface SyncStorage {
    suspend fun apply(change: (Book) -> Book): Book
}

private fun Item.order(): Int =
    when (this) {
        is Settings -> 0
        is Account -> 1
        is Rate -> 2
        is Plan -> 3
        is Entry -> if (refundOf == null) 4 else 5
        is Decision -> 6
        is Legacy -> 7
    }

class Synchronizer(
    private val api: Notion,
    private val storage: SyncStorage,
    private val progress: (String) -> Unit = {},
) {
    suspend fun sync(connection: Connection, forceFull: Boolean = false): Connection {
        val source = notionId(connection.source)
        val start = now()
        val full =
            forceFull || connection.cursor == null || start - connection.lastFull > 24 * 3600000L
        val fields = api.fields(source, connection.fields)
        suspend fun page(id: String): Remote {
            val raw = api.request("pages/${notionId(id)}", names = fields.names.values)
            require(
                raw.child("parent").str("data_source_id")?.let { notionId(it) == source } == true
            ) {
                "记录已移到其他数据源，已停止写入"
            }
            return readPage(raw, fields).also {
                require(it.book == connection.book) { "请检查账本绑定" }
            }
        }
        val since =
            if (full) null
            else
                Instant.fromEpochMilliseconds(
                        Instant.parse(connection.cursor!!).toEpochMilliseconds() - 120_000L
                    )
                    .toString()
        val filter = since?.let { timeFilter("last_edited_time", "on_or_after", it) }
        progress("正在核对 Notion 记录")
        val rows = api.pages(source, fields, filter).map { readPage(it, fields) }.toMutableList()
        val local = storage.apply { it }
        require(local.settings.bookId == connection.book) { "账本已切换，请重新连接" }
        if (full) {
            val known = rows.mapTo(mutableSetOf()) { it.page }
            for (d in local.documents.values) {
                val id = d.page ?: continue
                if (id !in known)
                    rows.add(page(id)) // A missing query result is never proof of deletion.
            }
        }
        var book = storage.apply { mergeRecords(it, rows, connection.book) }
        val queue =
            book.documents.values
                .filter {
                    (it.dirty || it.uncertainCreate) &&
                        it.remote == null &&
                        it.current.item !is Legacy
                }
                .sortedBy { it.current.item.order() }
                .map { it.id }
        for ((index, id) in queue.withIndex()) {
            progress("正在同步 ${index+1} / ${queue.size}")
            book = storage.apply { it }
            var doc = book.documents[id] ?: continue
            if (doc.remote != null || !doc.dirty && !doc.uncertainCreate) continue
            if (doc.page == null) {
                // Reconcile slow responses across restarts and concurrent device creates.
                if (!full || doc.uncertainCreate || id.startsWith("receipt:") || id == "settings") {
                    val lookup =
                        obj(
                            "property" to fields.names.getValue("记录ID"),
                            "rich_text" to obj("equals" to id),
                        )
                    val matches = api.pages(source, fields, lookup).map { readPage(it, fields) }
                    if (matches.isNotEmpty()) {
                        book = storage.apply { mergeRecords(it, matches, connection.book) }
                        doc = book.documents.getValue(id)
                        if (!doc.dirty || doc.remote != null) continue
                    }
                }
                if (doc.uncertainCreate) continue
            }
            val target = doc.page
            var restore = false
            if (target != null) {
                val latest = page(target)
                require(latest.id == id) { "远端记录 ID 已改变" }
                if (!latest.version.matches(doc.synced)) {
                    storage.apply { mergeRecords(it, listOf(latest), connection.book) }
                    continue
                }
                restore = latest.version.removed && !doc.current.removed
            }
            val body = fields.wire(properties(book, doc.current))
            val submitted = doc.current
            val responseId =
                if (target == null) {
                    // Persist intent BEFORE POST. If the process dies, only a lookup may run
                    // automatically.
                    storage.apply { current ->
                        val latest = current.documents.getValue(id)
                        require(latest.current == submitted && !latest.uncertainCreate) {
                            "本机刚有修改，请重新同步"
                        }
                        current.replace(latest.copy(uncertainCreate = true))
                    }
                    try {
                        api.request(
                                "pages",
                                HttpMethod.Post,
                                obj(
                                    "parent" to
                                        obj(
                                            "type" to "data_source_id",
                                            "data_source_id" to source,
                                        ),
                                    "properties" to body,
                                ),
                            )
                            .required("id")
                    } catch (e: ConnectionError) {
                        if (e.definite)
                            storage.apply { current ->
                                current.replace(
                                    current.documents.getValue(id).copy(uncertainCreate = false)
                                )
                            }
                        throw e
                    }
                } else {
                    api.request(
                        "pages/${notionId(target)}",
                        HttpMethod.Patch,
                        obj("properties" to body, "in_trash" to if (restore) false else null),
                    )
                    target
                }
            val confirmed = page(responseId)
            require(confirmed.id == id) { "未能核对写入结果，请稍后重试" }
            storage.apply { current ->
                val latest = current.documents.getValue(id)
                if (submitted.matches(confirmed.version)) {
                    val currentVersion =
                        if (latest.current == submitted) confirmed.version else latest.current
                    current.replace(
                        latest.copy(
                            current = currentVersion,
                            page = responseId,
                            synced = confirmed.version,
                            uncertainCreate = false,
                        )
                    )
                } else mergeRecords(current, listOf(confirmed), connection.book)
            }
        }
        val stamp =
            (rows.map { it.edited }.filter { it.isNotEmpty() } + listOfNotNull(connection.cursor))
                .maxByOrNull { Instant.parse(it) }
        return connection.copy(
            lastSync = now(),
            lastFull = if (full) start else connection.lastFull,
            cursor = stamp,
        )
    }
}
