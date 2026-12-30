package accounting.sync

import accounting.model.*
import kotlinx.serialization.json.*

/** The page is durable before any summary work. Interrupted steps can resume independently. */
internal class OriginalRelations(
    private val api: Notion,
    private val storage: SyncStorage,
    private val link: LegacyLink,
) {
    private val fields = mutableMapOf<String, Fields>()
    private val summaries = mutableMapOf<String, String>()

    private suspend fun resolve(doc: Document, id: String, label: String): Pair<String, Document> {
        val key = "$id|$label"
        val state = requireNotNull(doc.original)
        val title = fields.getOrPut(id) { api.summaryFields(id) }
        val existing = summaries[key] ?: api.findSummary(id, title, label)
        if (existing != null) {
            summaries[key] = existing
            if (state.summaryPending != key) return existing to doc
            val clear = state.copy(summaryPending = null)
            require(storage.markOriginal(doc, clear)) { "流水已更新，稍后重新关联" }
            return existing to doc.copy(original = clear)
        }
        require(storage.apply { it }.documents.values.none { it.original?.summaryPending == key }) {
            "上次创建总结的结果未确认，请先在原库核对"
        }
        require(state.summaryPending == null) { "请先核对上次创建的周月总结" }
        val marked = state.copy(summaryPending = key)
        require(storage.markOriginal(doc, marked)) { "流水已更新，稍后重新关联" }
        val created =
            try {
                api.addOriginalPage(id, title.wire(obj("title" to obj("title" to rich(label)))))
            } catch (e: ConnectionError) {
                if (e.definite && e.code != 409) storage.transitionOriginal(doc.id, marked, state)
                throw e
            }
        storage.transitionOriginal(doc.id, marked, state)
        summaries[key] = created
        return created to doc
    }

    private fun JsonObject.linkedPage(): String? {
        require(
            this["relation"] is JsonArray &&
                str("has_more") != "true" &&
                array("relation").size <= 1
        ) {
            "原页已有多条周月关联，已保留，需在 Notion 核对"
        }
        return array("relation").singleOrNull()?.jsonObject?.required("id")?.let(::notionId)
    }

    suspend fun attach(table: OriginalTable, expected: Document) {
        val state = requireNotNull(expected.original)
        val page = notionId(requireNotNull(state.page))
        if (storage.apply { it }.documents[expected.id] != expected) return
        val names = table.fields.names
        suspend fun read(): JsonObject? {
            val json = api.readOriginalPage(page, names.values)
            val remote = table.read(json, page)
            if (remote.value != state.base || remote.key != state.key || remote.removed) {
                storage.apply { it.mergeOriginal(link, listOf(remote)).book }
                return null
            }
            return table.fields.normalize(json.child("properties"))
        }
        if (table.targets.isNotEmpty()) {
            val props = read() ?: return
            // Let the user's own formulas determine period boundaries (including year rollover).
            val labels =
                table.targets.keys.associateWith { name ->
                    props.child(name).linkedPage()
                    val label =
                        props.child(periods.getValue(name)).child("formula").str("string").orEmpty()
                    require(label.isNotBlank() && label.length <= 100) { "原页周月公式尚未就绪，请稍后同步" }
                    label
                }
            val wanted = mutableMapOf<String, String>()
            var current = expected
            for ((name, id) in table.targets) {
                val (target, updated) = resolve(current, id, labels.getValue(name))
                wanted[name] = target
                current = updated
            }
            if (storage.apply { it }.documents[expected.id] != current) return
            val fresh = read() ?: return
            val changes = buildJsonObject {
                for ((name, target) in wanted) {
                    val latest = fresh.child(name).linkedPage()
                    require(
                        fresh.child(periods.getValue(name)).child("formula").str("string") ==
                            labels[name] &&
                            (latest == target || latest == props.child(name).linkedPage())
                    ) {
                        "周月关联刚刚变更，已保留原页，请重新同步"
                    }
                    if (latest != target)
                        put(name, obj("relation" to JsonArray(listOf(obj("id" to target)))))
                }
            }
            if (changes.isNotEmpty()) {
                api.updateOriginalPage(table.source, page, table.fields.wire(changes))
                val actual = read() ?: return
                require(
                    wanted.all { (name, target) -> actual.child(name).linkedPage() == target }
                ) {
                    "周月关联尚未写全，请稍后同步"
                }
            }
        }
        storage.apply { book ->
            val doc = book.documents.getValue(expected.id)
            val actual = doc.original
            if (actual == null || actual.base != state.base || actual.conflict != null) book
            else
                book.replace(
                    doc.copy(original = actual.copy(linksDue = false, summaryPending = null))
                )
        }
    }
}
