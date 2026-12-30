package accounting.sync

import accounting.model.*
import io.ktor.client.*
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlin.random.Random
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

internal expect fun networkClient(): HttpClient

internal fun HttpClientConfig<*>.ledgerDefaults() {
    expectSuccess = false
    followRedirects = false
    install(HttpTimeout) {
        requestTimeoutMillis = 30_000
        connectTimeoutMillis = 12_000
    }
}

fun notionId(link: String): String {
    val tail =
        link.trim().substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/')
    val compact = tail.replace("-", "").takeLast(32)
    require(compact.matches(Regex("[0-9a-fA-F]{32}"))) { "请检查 Notion 页面链接或 32 位 ID" }
    return listOf(
            compact.take(8),
            compact.substring(8, 12),
            compact.substring(12, 16),
            compact.substring(16, 20),
            compact.drop(20),
        )
        .joinToString("-")
        .lowercase()
}

class ConnectionError(message: String, val definite: Boolean = false, val code: Int = 0) :
    Exception(message)

data class Source(val id: String, val title: String, val suggested: Direction? = null)

@Serializable
data class LegacySource(
    val source: String,
    val fields: Map<String, String>,
    val title: String = "",
    val suggested: Direction? = null,
)

/** Keep the original two keys so a saved single-source link needs no database migration. */
@Serializable
data class LegacyLink(
    val source: String,
    val fields: Map<String, String>,
    val title: String = "",
    val suggested: Direction? = null,
    val additional: List<LegacySource> = emptyList(),
    val original: OriginalOptions? = null,
) {
    val sources: List<LegacySource>
        get() = listOf(LegacySource(source, fields, title, suggested)) + additional
}

data class LegacyPreview(
    val link: LegacyLink,
    val rows: List<Legacy>,
    val relations: Map<String, String>,
    val warnings: List<String> = emptyList(),
)

internal fun timeFilter(column: String, operator: String, value: String) =
    obj("timestamp" to column, column to obj(operator to value))

internal fun and(vararg filters: JsonObject?): JsonObject? {
    val valid = filters.filterNotNull()
    return when (valid.size) {
        0 -> null
        1 -> valid.first()
        else -> obj("and" to JsonArray(valid))
    }
}

class Notion(
    private val client: HttpClient,
    private val token: String,
    private val progress: (String) -> Unit = {},
) {
    init {
        require(token.isNotBlank() && token.none { it.isWhitespace() }) { "请输入个人连接令牌" }
    }

    internal suspend fun request(
        path: String,
        method: HttpMethod = HttpMethod.Get,
        body: JsonObject? = null,
        names: Collection<String> = emptyList(),
        safe: Boolean = method == HttpMethod.Get,
        cursor: String? = null,
        retryRateLimit: Boolean = true,
    ): JsonObject {
        require(!path.startsWith("/") && ".." !in path && path.none { it in "?#" })
        for (attempt in 0..3) {
            val (status, raw, seconds) =
                try {
                    val response =
                        client.request("https://api.notion.com/v1/$path") {
                            this.method = method
                            header("Notion-Version", "2026-12-01")
                            bearerAuth(token)
                            names.forEach { parameter("filter_properties", it) }
                            if (cursor != null) parameter("start_cursor", cursor)
                            if (body != null) {
                                contentType(ContentType.Application.Json)
                                setBody(body.toString())
                            }
                        }
                    Triple(
                        response.status.value,
                        response.bodyAsText(),
                        response.headers[HttpHeaders.RetryAfter]?.toLongOrNull(),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    throw ConnectionError("无法连接 Notion，请检查网络后重试")
                }
            val data = runCatching { format.parseToJsonElement(raw).jsonObject }.getOrNull()
            if (status in 200..299) return data ?: throw ConnectionError("Notion 返回了无法识别的内容")
            if (
                data?.str("rate_limit_reason") == "public_api_request_blocked" ||
                    data?.child("additional_data")?.str("rate_limit_reason") ==
                        "public_api_request_blocked"
            )
                throw ConnectionError("此连接已被 Notion 限制，请检查连接状态", true, status)
            if (
                attempt < 3 &&
                    (retryRateLimit && status == 429 ||
                        safe && status in listOf(500, 502, 503, 504, 529))
            ) {
                val wait = maxOf(seconds ?: 1L, 1L shl attempt)
                if (wait > 90)
                    throw ConnectionError("Notion 繁忙，请在 $wait 秒后重试", status == 429, status)
                progress("Notion 繁忙，$wait 秒后重试")
                delay(wait * 1000 + Random.nextLong(200))
                continue
            }
            throw ConnectionError(
                when (status) {
                    400 -> "Notion 未接受字段或筛选条件，请重新检查模板"
                    401 -> "令牌无效，请重新连接"
                    403,
                    404 -> "无法访问该页面，请检查链接与连接权限"
                    409 -> "页面刚被修改，请重新同步"
                    429,
                    529 -> "Notion 繁忙，请稍后同步"
                    else -> "Notion 服务暂不可用（$status）"
                },
                status in 400..499,
                status,
            )
        }
        error("请求失败")
    }

    suspend fun discover(link: String): List<Source> {
        val id = notionId(link)
        val db =
            try {
                request("databases/$id")
            } catch (e: ConnectionError) {
                if (e.code != 404) throw e
                val ds = request("data_sources/$id")
                return listOf(Source(ds.required("id"), ds.rich("title").ifBlank { "当前数据源" }))
            }
        return db.array("data_sources")
            .map { Source(it.jsonObject.required("id"), it.jsonObject.str("name").orEmpty()) }
            .also { require(it.isNotEmpty()) { "此库没有可读取的数据源" } }
    }

    suspend fun create(parent: String): Pair<String, String> {
        val response =
            request(
                "databases",
                HttpMethod.Post,
                obj(
                    "parent" to obj("type" to "page_id", "page_id" to notionId(parent)),
                    "title" to rich("Notion 记账"),
                    "initial_data_source" to obj("properties" to template()),
                ),
            )
        val id = response.required("id")
        val source =
            response.array("data_sources").firstOrNull()?.jsonObject?.str("id")
                ?: discover(id).single().id
        return id to source
    }

    suspend fun createViews(database: String, source: String) {
        fun selected(label: String) = obj("property" to "类型", "select" to obj("equals" to label))
        val active = obj("property" to "已删除", "checkbox" to obj("equals" to false))
        val views =
            linkedMapOf(
                "本月流水" to
                    obj("property" to "本月", "formula" to obj("checkbox" to obj("equals" to true))),
                "收入" to selected("收入"),
                "支出" to selected("支出"),
                "转账" to selected("转账"),
                "待到账" to obj("property" to "待到账", "checkbox" to obj("equals" to true)),
            )
        for ((title, condition) in views) {
            progress("创建视图 · $title")
            val tx =
                if (title == "本月流水")
                    obj("or" to JsonArray(Direction.entries.map { selected(it.label) }))
                else null
            request(
                "views",
                HttpMethod.Post,
                obj(
                    "name" to title,
                    "type" to "table",
                    "database_id" to database,
                    "data_source_id" to source,
                    "filter" to and(active, condition, tx),
                    "sorts" to
                        JsonArray(listOf(obj("property" to "日期", "direction" to "descending"))),
                ),
            )
        }
    }

    internal suspend fun fields(source: String, saved: Map<String, String>) =
        Fields.read(request("data_sources/${notionId(source)}"), false, saved)

    /** Cursor pagination with disjoint UTC intervals for the API's per-query 10,000 row limit. */
    internal suspend fun pages(
        source: String,
        fields: Fields,
        filter: JsonObject? = null,
    ): List<JsonObject> {
        val result = linkedMapOf<String, JsonObject>()
        suspend fun window(lower: Long?, upper: Long?, depth: Int) {
            require(depth < 55) { "同一时刻记录过多，已停止同步，未写入不完整数据" }
            val bounds =
                and(
                    filter,
                    lower?.let {
                        timeFilter(
                            "created_time",
                            "on_or_after",
                            Instant.fromEpochMilliseconds(it).toString(),
                        )
                    },
                    upper?.let {
                        timeFilter(
                            "created_time",
                            "before",
                            Instant.fromEpochMilliseconds(it).toString(),
                        )
                    },
                )
            var cursor: String? = null
            val seen = mutableSetOf<String>()
            val batch = mutableListOf<JsonObject>()
            do {
                val response =
                    request(
                        "data_sources/${notionId(source)}/query",
                        HttpMethod.Post,
                        obj(
                            "page_size" to 100,
                            "start_cursor" to cursor,
                            "filter" to bounds,
                            "sorts" to
                                JsonArray(
                                    listOf(
                                        obj(
                                            "timestamp" to "created_time",
                                            "direction" to "ascending",
                                        )
                                    )
                                ),
                        ),
                        fields.names.values,
                        safe = true,
                    )
                require(response["results"] is JsonArray) { "Notion 未返回完整列表" }
                batch.addAll(response.array("results").map { it.jsonObject })
                progress("已读取 ${result.size + batch.size} 条")
                if (response.child("request_status").str("type") == "incomplete") {
                    val times = batch.mapNotNull {
                        it.str("created_time")?.let { time ->
                            Instant.parse(time).toEpochMilliseconds()
                        }
                    }
                    val lo = lower ?: times.minOrNull() ?: 0
                    val hi = upper ?: maxOf(now() + 86_400_000L, (times.maxOrNull() ?: 0) + 1)
                    require(hi > lo + 1) { "该时刻超过 Notion 查询上限，已保留本机原数据" }
                    val pivot =
                        times.getOrNull(times.size / 2)?.takeIf { it > lo && it < hi }
                            ?: (lo + (hi - lo) / 2)
                    window(lower, pivot, depth + 1)
                    window(pivot, upper, depth + 1)
                    return
                }
                cursor =
                    if (response.required("has_more").toBooleanStrict())
                        response.required("next_cursor")
                    else null
                require(cursor == null || seen.add(cursor)) { "Notion 分页游标重复，已停止读取" }
                require(batch.size <= 10_000) { "Notion 分页数量异常" }
            } while (cursor != null)
            for (page in batch) result[page.required("id")] = page
            require(result.size <= 80_000) { "账本超出本机的记录数限制" }
        }
        window(null, null, 0)
        return result.values.toList()
    }

    suspend fun inspect(database: String, source: String): Snapshot {
        val ds = request("data_sources/${notionId(source)}")
        val mapping = Fields.read(ds, false)
        val rows = pages(source, mapping).map { readPage(it, mapping) }
        return Snapshot(
            rows,
            ds.child("parent").str("database_id") ?: notionId(database),
            source,
            mapping.ids,
        )
    }

    suspend fun inspectLegacy(
        source: String,
        saved: Map<String, String> = emptyMap(),
        title: String = "",
        suggested: Direction? = null,
    ): LegacyPreview {
        val ds = request("data_sources/${notionId(source)}")
        val fields = Fields.read(ds, true, saved)
        val candidate = legacyCandidate(ds, title, source, fields)
        // Summary relations are metadata only. Do not fetch summary page identifiers,
        // Month/Week formulas or rollups when reading the transaction rows.
        val columns = setOf("Reminder", "Amount", "Description", "Tags", "Real date", "Date")
        val details = fields.copy(names = fields.names.filterKeys { it in columns })
        val relations =
            fields.names
                .mapNotNull { (label, name) ->
                    val target = ds.child("properties").child(name).child("relation")
                    (target.str("data_source_id") ?: target.str("database_id"))?.let { label to it }
                }
                .toMap()
        // A read-only refresh after pausing must not forget a renamed sync column.
        // Its ID is revalidated against the schema before allowing writes again.
        val ids = fields.ids + saved.filterKeys { it == ORIGINAL_KEY }
        return LegacyPreview(
            LegacyLink(source, ids, candidate.title, candidate.suggested ?: suggested),
            pages(source, details).map { legacyPage(it, source, details) },
            relations,
        )
    }
}
