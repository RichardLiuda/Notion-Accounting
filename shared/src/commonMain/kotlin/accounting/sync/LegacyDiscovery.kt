package accounting.sync

import accounting.model.Direction
import io.ktor.http.HttpMethod
import kotlinx.serialization.json.*

/** A suggestion only. Neither source names nor v1 Amount signs determine an entry's direction. */
internal fun legacyCandidate(
    data: JsonObject,
    fallback: String,
    id: String,
    fields: Fields,
): Source {
    val title = data.rich("title").ifBlank { fallback }.ifBlank { "旧交易库" }
    val names = fields.names.keys
    val hint = "$title $fallback"
    val income = "月度收入" in names || "周度收入" in names || "收入" in hint
    val expense = "月度总结" in names || "周度总结" in names || "支出" in hint
    val suggested =
        when {
            income && !expense -> Direction.INCOME
            expense && !income -> Direction.EXPENSE
            else -> null
        }
    return Source(id, title, suggested)
}

// Linked views, child pages and the original database have independent visibility.
// A missing grant for one child must not hide an accessible sibling.
private suspend fun visible(action: suspend () -> JsonObject): JsonObject? =
    try {
        action()
    } catch (e: ConnectionError) {
        if (e.code !in listOf(400, 403, 404)) throw e
        null
    }

private fun JsonObject.next(seen: MutableSet<String>): String? {
    if (!required("has_more").toBooleanStrict()) return null
    val cursor = required("next_cursor")
    require(cursor.isNotBlank() && seen.add(cursor)) { "Notion 分页游标重复，请重试" }
    return cursor
}

/**
 * A supplied URL scopes discovery to its database, source or page subtree. Workspace search runs
 * only when the user deliberately leaves the URL blank or taps Search. Discovery inspects schema
 * metadata only. Actual ledger rows use inspectLegacy.
 */
suspend fun Notion.discoverLegacy(
    link: String,
    saved: List<LegacySource> = emptyList(),
): List<Source> {
    val found = linkedMapOf<String, Source>()
    val visited = mutableSetOf<String>()
    val previous = saved.associateBy { it.source }
    suspend fun add(id: String, title: String, known: JsonObject? = null) {
        val source = notionId(id)
        if (!visited.add(source)) return
        val data =
            known?.takeIf { it.child("properties").isNotEmpty() }
                ?: visible { request("data_sources/$source") }
                ?: return
        if (data.str("in_trash") == "true" || data.str("archived") == "true") return
        val fields =
            try {
                Fields.read(data, true, previous[source]?.fields.orEmpty())
            } catch (_: IllegalArgumentException) {
                // Summary tables and v2 templates intentionally do not match the v1 schema.
                return
            }
        found[source] = legacyCandidate(data, title, source, fields)
    }
    suspend fun database(db: JsonObject, fallback: String) {
        val name = db.rich("title").ifBlank { fallback }
        db.array("data_sources").forEach { element ->
            val ds = element.jsonObject
            add(ds.required("id"), ds.str("name").orEmpty().ifBlank { name })
        }
    }
    if (link.isBlank()) {
        val seen = mutableSetOf<String>()
        var cursor: String? = null
        do {
            val response =
                request(
                    "search",
                    HttpMethod.Post,
                    obj(
                        "filter" to obj("property" to "object", "value" to "data_source"),
                        "page_size" to 100,
                        "start_cursor" to cursor,
                    ),
                    safe = true,
                )
            require(response["results"] is JsonArray) { "Notion 没有返回可用的数据源列表" }
            response.array("results").forEach {
                val data = it.jsonObject
                if (data.str("object") == "data_source") add(data.required("id"), "", data)
            }
            cursor = response.next(seen)
        } while (cursor != null)
    } else {
        val id = notionId(link)
        val db = visible { request("databases/$id") }
        val source = if (db == null) visible { request("data_sources/$id") } else null
        when {
            db != null -> database(db, "")
            source != null -> add(id, "", source)
            else -> {
                val inspected = mutableSetOf<String>()
                val queue = ArrayDeque<Pair<String, Int>>()
                queue.add(id to 0)
                while (queue.isNotEmpty()) {
                    val (page, depth) = queue.removeFirst()
                    if (!inspected.add(page)) continue
                    require(depth <= 8 && inspected.size <= 100) {
                        "页面层级过多，请粘贴交易库链接或直接查找已授权的旧库"
                    }
                    var cursor: String? = null
                    val seen = mutableSetOf<String>()
                    do {
                        val response =
                            visible { request("blocks/$page/children", cursor = cursor) } ?: break
                        require(response["results"] is JsonArray) { "Notion 未返回页面内容" }
                        for (element in response.array("results")) {
                            val block = element.jsonObject
                            val type = block.str("type") ?: continue
                            if (block.str("in_trash") == "true" || block.str("archived") == "true")
                                continue
                            val child =
                                when (type) {
                                    "child_database" -> block.str("id")
                                    "link_to_page" -> block.child(type).str("database_id")
                                    else -> null
                                }
                            if (child != null) {
                                val childDB =
                                    visible { request("databases/${notionId(child)}") } ?: continue
                                database(childDB, block.child(type).str("title").orEmpty())
                            } else if (
                                type == "child_page" || block.str("has_children") == "true"
                            ) {
                                queue.add(notionId(block.required("id")) to depth + 1)
                            }
                        }
                        cursor = response.next(seen)
                    } while (cursor != null)
                }
            }
        }
    }
    require(found.isNotEmpty()) {
        "未发现可读取的旧交易库。请把连接添加到原始明细库，检查 Reminder 标题和 Amount 数字字段，或粘贴原库链接。"
    }
    val duplicate = found.values.groupingBy { it.title }.eachCount()
    return found.values.map {
        if (duplicate[it.title] == 1) it else it.copy(title = "${it.title} · ${it.id.takeLast(6)}")
    }
}

/** Only successfully read sources are offered in the local import preview. */
suspend fun Notion.inspectLegacySources(
    selected: List<Source>,
    saved: List<LegacySource> = emptyList(),
): LegacyPreview {
    require(selected.isNotEmpty()) { "请先选择明细库" }
    val links = mutableListOf<LegacySource>()
    val rows = linkedMapOf<String, accounting.model.Legacy>()
    val relations = linkedMapOf<String, String>()
    val warnings = mutableListOf<String>()
    val previous = saved.associateBy { it.source }
    for (item in selected.distinctBy { it.id }) {
        val checked =
            try {
                inspectLegacy(
                    item.id,
                    previous[item.id]?.fields.orEmpty(),
                    item.title,
                    item.suggested,
                )
            } catch (e: ConnectionError) {
                if (e.code !in listOf(403, 404)) throw e
                warnings.add("${item.title} 无读取权限，本次已跳过")
                continue
            }
        for (row in checked.rows) {
            require(rows.put(row.page, row) == null) { "两个来源返回了同一条账目，请分别核对" }
        }
        require(rows.size <= 80_000) { "旧账超出本机的记录数限制" }
        val verified = checked.link.sources.first()
        // Keep the display suffix chosen during discovery for identically named sources.
        val label = item.title.takeIf { it.startsWith(verified.title + " · ") } ?: verified.title
        links.add(verified.copy(title = label))
        relations.putAll(checked.relations)
    }
    val first = requireNotNull(links.firstOrNull()) { "所选明细库无法读取，请检查原始库的连接权限" }
    return LegacyPreview(
        LegacyLink(first.source, first.fields, first.title, first.suggested, links.drop(1)),
        rows.values.toList(),
        relations,
        warnings,
    )
}
