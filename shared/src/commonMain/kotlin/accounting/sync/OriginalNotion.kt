package accounting.sync

import accounting.model.*
import io.ktor.http.HttpMethod
import kotlinx.serialization.json.*

internal const val ORIGINAL_KEY = "NA 流水ID"
internal val periods =
    mapOf(
        "月度总结" to "Month",
        "周度总结" to "Week",
        "月度收入" to "Month",
        "周度收入" to "Week",
    )
private val accountingFields =
    setOf("Reminder", "Amount", "Description", "Date", "Real date", "Tags", ORIGINAL_KEY)
private val requiredFields = setOf("Reminder", "Amount", "Date", "Tags")

internal fun LegacySource.hasSummaries() = fields.keys.any { it in periods }

internal fun JsonObject.requireLiveSource(id: String) {
    require(
        notionId(required("id")) == id && str("in_trash") != "true" && str("is_archived") != "true"
    ) {
        "明细库或总结库已移动或在回收站中，请检查连接"
    }
}

internal fun JsonObject.checkParent(source: String, expectedPage: String? = null): String {
    val id = notionId(required("id"))
    require(
        (expectedPage == null || id == expectedPage) &&
            child("parent").str("data_source_id")?.let(::notionId) == source
    ) {
        "页面已移出所选明细库，已停止写入"
    }
    return id
}

internal data class OriginalTable(
    val info: LegacySource,
    val fields: Fields,
    val targets: Map<String, String>,
) {
    val source = info.source
    val details = fields.copy(names = fields.names.filterKeys { it in accountingFields })

    fun read(page: JsonObject, expected: String? = null): OriginalRemote {
        val id = page.checkParent(source, expected)
        val props = details.normalize(page.child("properties"))
        val key = props.child(ORIGINAL_KEY).rich()
        require(key.isEmpty() || key.startsWith("na:") && key.length in 4..200) {
            "原库的 NA 流水ID 列已有其他用途，请先核对字段"
        }
        val raw = legacyPage(page, source, details).copy(page = id, id = "legacy:$id")
        return OriginalRemote(
            raw,
            requireNotNull(info.suggested),
            key,
            page.str("in_trash") == "true",
        )
    }

    /**
     * Patch only changed properties. Preserve the time, original title formatting and select option
     * metadata when an unrelated field changes. Never submit formula/rollup properties.
     */
    fun properties(
        desired: OriginalValue,
        previous: OriginalRemote? = null,
        createKey: String? = null,
    ): JsonObject {
        require(desired.valid && !desired.removed) { "请先核对金额、日期和分类" }
        val before = previous?.value
        return fields.wire(
            buildJsonObject {
                if (createKey != null) put(ORIGINAL_KEY, obj("rich_text" to rich(createKey)))
                if (desired.note != before?.note) {
                    if (previous?.raw?.description?.isNotBlank() == true) {
                        require(desired.note.isNotBlank() || previous.raw.title.isBlank()) {
                            "原页同时存在标题和描述，请在 Notion 中核对后清空备注"
                        }
                        put("Description", obj("rich_text" to rich(desired.note)))
                    } else put("Reminder", obj("title" to rich(desired.note)))
                }
                if (desired.amount != before?.amount) {
                    require(!desired.negative || info.suggested == Direction.INCOME) {
                        "请核对原页所属的明细库"
                    }
                    val magnitude = requireNotNull(desired.minor)
                    val decimal =
                        Money.text(if (desired.negative) -magnitude else magnitude, "CNY", false)
                    put("Amount", obj("number" to format.parseToJsonElement(decimal)))
                }
                if (desired.date != before?.date)
                    put("Date", obj("date" to obj("start" to desired.date.toString())))
                if (desired.category != before?.category)
                    put("Tags", obj("select" to obj("name" to desired.category)))
            }
        )
    }
}

/** Resolve by stable property ID on every run. Only the confirmed activation may add a column. */
internal suspend fun Notion.originalTable(
    selected: LegacySource,
    addKey: Boolean = false,
): OriginalTable {
    val id = notionId(selected.source)
    val ds = request("data_sources/$id")
    ds.requireLiveSource(id)
    val props = ds.child("properties")
    val fields = Fields.read(ds, true, selected.fields)
    val hint = legacyCandidate(ds, selected.title, id, fields)
    val direction = requireNotNull(selected.suggested ?: hint.suggested) { "请确认明细库的收支方向" }
    require(hint.suggested == null || hint.suggested == direction) { "明细库方向与原连接不一致，请重新核对" }
    require(
        fields.names.keys.containsAll(requiredFields) &&
            (selected.fields.keys - ORIGINAL_KEY).all { it in fields.ids }
    ) {
        "原库缺少原有字段或可写的 Reminder、Amount、Tags、Date，请检查列类型和权限"
    }
    val savedKey = selected.fields[ORIGINAL_KEY]
    val helper =
        if (savedKey != null)
            props.entries.firstOrNull { it.value.jsonObject.str("id") == savedKey }?.key
        else ORIGINAL_KEY.takeIf { it in props }
    require(savedKey == null || helper != null) { "原库流水标识列已移除，已停止写入" }
    require(helper == null || props.child(helper).str("type") == "rich_text") {
        "NA 流水ID 列已存在且不是文本列，未修改原列"
    }
    val targets = buildMap {
        for ((label, formula) in periods) {
            val name = fields.names[label] ?: continue
            require(
                (direction == Direction.INCOME) == label.endsWith("收入") && formula in fields.names
            ) {
                "周月关联与明细库方向或公式不匹配，请检查原库"
            }
            val relation = props.child(name).child("relation")
            val target =
                relation.str("data_source_id")
                    ?: relation.str("database_id")?.let {
                        discover(it).singleOrNull()?.id
                    }
            put(label, notionId(requireNotNull(target) { "无法确定${label}的目标库，请检查连接权限" }))
        }
    }
    if (helper == null && addKey) {
        request(
            "data_sources/$id",
            HttpMethod.Patch,
            obj("properties" to obj(ORIGINAL_KEY to obj("rich_text" to obj()))),
        )
        return originalTable(selected).also {
            require(ORIGINAL_KEY in it.fields.ids) { "未能验证原库流水标识列，请检查权限后重试" }
        }
    }
    val mapping =
        if (helper == null) fields
        else
            Fields(
                fields.ids + (ORIGINAL_KEY to props.child(helper).required("id")),
                fields.names + (ORIGINAL_KEY to helper),
            )
    return OriginalTable(LegacySource(id, mapping.ids, hint.title, direction), mapping, targets)
}

internal fun List<OriginalTable>.legacyLink(options: OriginalOptions): LegacyLink {
    val first = first().info
    return LegacyLink(
            first.source,
            first.fields,
            first.title,
            first.suggested,
            drop(1).map { it.info },
            options,
        )
        .also { it.routes() }
}

/**
 * A single page can disappear between the incremental query and the pre-write check. Only a failed
 * detail GET may be skipped. Never hide a write or schema failure here.
 */
internal class UnreadableOriginalPage(val page: String) : Exception("原页暂不可读")

internal suspend fun Notion.readOriginalPage(page: String, names: Collection<String>): JsonObject {
    val id = notionId(page)
    return try {
        request("pages/$id", names = names)
    } catch (e: ConnectionError) {
        if (e.code == 403 || e.code == 404) throw UnreadableOriginalPage(id)
        throw e
    }
}

internal suspend fun Notion.readOriginal(table: OriginalTable, page: String): OriginalRemote {
    val id = notionId(page)
    return table.read(readOriginalPage(id, table.details.names.values), id)
}

internal suspend fun Notion.lookupOriginal(table: OriginalTable, key: String): OriginalRemote? {
    require(key.startsWith("na:") && key.length in 4..200) { "流水标识无效" }
    val rows =
        pages(
            table.source,
            table.details,
            obj(
                "property" to table.fields.names.getValue(ORIGINAL_KEY),
                "rich_text" to obj("equals" to key),
            ),
        )
    require(rows.size <= 1) { "原库有多条相同流水标识，已停止写入，请先核对" }
    return rows
        .singleOrNull()
        ?.let { table.read(it) }
        ?.also {
            require(it.key == key) { "未能验证原库流水标识" }
        }
}

internal suspend fun Notion.addOriginalPage(source: String, properties: JsonObject): String =
    request(
            "pages",
            HttpMethod.Post,
            obj(
                "parent" to obj("type" to "data_source_id", "data_source_id" to source),
                "properties" to properties,
            ),
        )
        .checkParent(source)

internal suspend fun Notion.updateOriginalPage(
    source: String,
    id: String,
    properties: JsonObject? = null,
    trash: Boolean? = null,
    retryRateLimit: Boolean = true,
) {
    val page = notionId(id)
    require((properties == null) != (trash == null))
    request(
            "pages/$page",
            HttpMethod.Patch,
            obj("properties" to properties, "in_trash" to trash),
            retryRateLimit = retryRateLimit,
        )
        .checkParent(source, page)
}

/** Only title values from the target's own title property are eligible for relation writes. */
internal suspend fun Notion.summaryFields(id: String): Fields {
    val ds = request("data_sources/${notionId(id)}")
    ds.requireLiveSource(id)
    val title =
        requireNotNull(
            ds.child("properties").entries.singleOrNull {
                it.value.jsonObject.str("type") == "title"
            }
        ) {
            "无法识别周月总结的标题字段"
        }
    return Fields(
        mapOf("title" to title.value.jsonObject.required("id")),
        mapOf("title" to title.key),
    )
}

internal suspend fun Notion.findSummary(id: String, fields: Fields, name: String): String? {
    val rows =
        pages(
            id,
            fields,
            obj("property" to fields.names.getValue("title"), "title" to obj("equals" to name)),
        )
    require(rows.size <= 1) { "有多条同名周月总结，请在原库合并后重试" }
    return rows.singleOrNull()?.let {
        require(
            fields.normalize(it.child("properties")).child("title").rich("title") == name &&
                it.str("in_trash") != "true"
        ) {
            "周月总结标题不一致，未修改关联"
        }
        it.checkParent(id)
    }
}
