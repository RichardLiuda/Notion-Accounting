package accounting

import accounting.model.*
import accounting.sync.*
import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlin.test.*
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

/** A private, disposable Notion-shaped server. No real page IDs, credentials or financial data. */
internal class OriginalWorkspace(var book: Book = Book.new()) : SyncStorage {
    val expenses = newId()
    val incomes = newId()
    val targets = periods.keys.associateWith { newId() }.toMutableMap()
    val saved =
        LegacyLink(
            expenses,
            emptyMap(),
            "支出明细",
            Direction.EXPENSE,
            listOf(LegacySource(incomes, emptyMap(), "收入明细", Direction.INCOME)),
        )
    val stamp = "2026-01-10T00:00:00.000Z"
    val date = LocalDate.parse("2026-01-10")
    val account
        get() = book.accounts.first { it.currency == "CNY" }

    val rows = mutableMapOf<String, JsonObject>()
    val keys = mutableSetOf<String>()
    val writes = mutableListOf<Pair<String, JsonObject>>()
    val detailCreates
        get() = writes.count { (path, body) ->
            path == "pages" &&
                body.child("parent").str("data_source_id") in listOf(expenses, incomes)
        }

    val requests = mutableListOf<String>()
    var losePostFor: String? = null
    var losePatch = false
    var limitPatch = false
    var denied: String? = null
    var hidden = setOf<String>()
    var skipAll = false
    var missingFormula = false
    var helperType = "rich_text"
    var amountLabel = "Amount"
    var beforeWrite: (() -> Unit)? = null
    var beforeRead: ((String) -> Unit)? = null
    var beforeQuery: (() -> Unit)? = null
    var active: LegacyLink? = null
    val incrementalQueries = mutableSetOf<String>()
    val overlap
        get() = incrementalQueries.isNotEmpty()

    override suspend fun apply(change: (Book) -> Book): Book = change(book).also { book = it }

    fun local(
        id: String = newId(),
        direction: Direction = Direction.EXPENSE,
        note: String = "示例",
        amount: Long = 2500L,
    ) =
        Entry(
            id,
            direction,
            date,
            account.id,
            amount,
            if (direction == Direction.INCOME) "工资" else "日用",
            note,
        )

    fun addRemote(
        source: String = expenses,
        note: String = "示例",
        amount: String = "25",
        key: String = "",
        id: String = newId(),
    ): String {
        rows[id] =
            page(
                source,
                id,
                obj(
                    "Reminder" to obj("title" to rich(note)),
                    amountLabel to obj("number" to format.parseToJsonElement(amount)),
                    "Date" to obj("date" to obj("start" to date.toString())),
                    "Tags" to obj("select" to obj("name" to if (source == incomes) "工资" else "日用")),
                    ORIGINAL_KEY to obj("rich_text" to rich(key)),
                ),
            )
        return id
    }

    fun props(id: String) = rows.getValue(id).child("properties")

    fun source(id: String) = rows.getValue(id).child("parent").required("data_source_id")

    fun modify(id: String, properties: JsonObject = obj(), removed: Boolean = false) {
        rows[id] = page(source(id), id, JsonObject(props(id) + properties), removed)
    }

    private fun schema(id: String): JsonObject {
        val income = id == incomes
        if (id !in listOf(expenses, incomes)) {
            val formula = periods.getValue(targets.entries.first { it.value == id }.key)
            return obj(
                "id" to id,
                "properties" to obj(formula to obj("type" to "title", "id" to "title")),
            )
        }
        return obj(
            "id" to id,
            "title" to rich(if (income) "收入明细" else "支出明细"),
            "properties" to
                buildJsonObject {
                    for ((k, t) in legacySchema) {
                        if (k == "Description" || t == "relation" && k.endsWith("收入") != income)
                            continue
                        put(
                            if (k == "Amount") amountLabel else k,
                            obj(
                                "type" to t,
                                "id" to "field_$k",
                                "relation" to targets[k]?.let { obj("data_source_id" to it) },
                            ),
                        )
                    }
                    put("用户公式", obj("type" to "formula", "id" to "untouched"))
                    if (id in keys)
                        put(ORIGINAL_KEY, obj("type" to helperType, "id" to "device_id"))
                },
        )
    }

    private fun page(
        source: String,
        id: String,
        properties: JsonObject,
        removed: Boolean = false,
    ): JsonObject {
        val isDetail = source in listOf(expenses, incomes)
        val day = properties.child("Date").child("date").str("start")
        return obj(
            "object" to "page",
            "id" to id,
            "last_edited_time" to stamp,
            "in_trash" to removed,
            "parent" to obj("data_source_id" to source),
            "properties" to
                buildJsonObject {
                    properties.forEach { (name, value) -> put(name, value) }
                    if (isDetail) {
                        put("Real date", obj("formula" to obj("date" to obj("start" to day))))
                        put(
                            "Month",
                            obj(
                                "formula" to
                                    obj("string" to if (missingFormula) "" else day?.take(7))
                            ),
                        )
                        put(
                            "Week",
                            obj("formula" to obj("string" to if (missingFormula) "" else "周 $day")),
                        )
                        for (name in targets.keys) if (
                            name.endsWith("收入") == (source == incomes) && name !in properties
                        )
                            put(name, obj("relation" to JsonArray(emptyList())))
                        put("用户公式", obj("formula" to obj("string" to "始终保留")))
                        if (source in keys && ORIGINAL_KEY !in properties)
                            put(ORIGINAL_KEY, obj("rich_text" to rich("")))
                    }
                },
        )
    }

    // Never let a missing filter_properties pass because the fixture stores a full page.
    private fun JsonObject.project(names: Set<String>): JsonObject {
        val selected = child("properties").filterKeys { it in names }
        return JsonObject(this + ("properties" to JsonObject(selected)))
    }

    private fun query(source: String, body: JsonObject, names: Set<String>): JsonObject {
        beforeQuery?.invoke()
        val filter = body.child("filter")
        val field = filter.str("property")
        val key = filter.child("rich_text").str("equals")
        val label = filter.child("title").str("equals")
        if (filter.str("timestamp") == "last_edited_time") incrementalQueries += source
        val visible =
            rows.values.filter { row ->
                val value = row.child("properties").child(field.orEmpty())
                !skipAll &&
                    row.str("id") !in hidden &&
                    row.str("in_trash") == "false" &&
                    row.child("parent").str("data_source_id") == source &&
                    (key == null || value.rich() == key) &&
                    (label == null || value.rich("title") == label)
            }
        val offset = body.str("start_cursor")?.toInt() ?: 0
        val size = body.required("page_size").toInt()
        val end = minOf(offset + size, visible.size)
        return obj(
            "results" to JsonArray(visible.subList(offset, end).map { it.project(names) }),
            "has_more" to (end < visible.size),
            "next_cursor" to end.toString().takeIf { end < visible.size },
        )
    }

    private val engine = MockEngine { req ->
        assertEquals("api.notion.com", req.url.host)
        assertEquals("Bearer fixture", req.headers[HttpHeaders.Authorization])
        assertEquals("2026-12-01", req.headers["Notion-Version"])
        val path = req.url.encodedPath.substringAfter("/v1/")
        val names = req.url.parameters.getAll("filter_properties").orEmpty().toSet()
        if (path.endsWith("/query") || path.startsWith("pages/") && req.method == HttpMethod.Get) {
            assertTrue(names.isNotEmpty())
            assertTrue("用户公式" !in names)
        }
        val id = path.substringAfterLast('/')
        requests.add(path)
        val body =
            if (req.method == HttpMethod.Get) obj()
            else format.parseToJsonElement(req.body.toByteArray().decodeToString()).jsonObject
        if (id == denied) return@MockEngine respond("{}", HttpStatusCode.NotFound)
        if (req.method != HttpMethod.Get && !path.endsWith("/query")) {
            beforeWrite?.invoke()
            writes.add(path to body)
        }
        val result =
            when {
                path.endsWith("/query") -> query(path.split('/')[1], body, names)
                path.startsWith("data_sources/") -> {
                    if (req.method == HttpMethod.Patch) {
                        assertEquals(
                            obj("properties" to obj(ORIGINAL_KEY to obj("rich_text" to obj()))),
                            body,
                        )
                        assertTrue(keys.add(id))
                        for (page in rows.keys.toList()) if (source(page) == id)
                            modify(page, removed = rows.getValue(page).str("in_trash") == "true")
                    }
                    schema(id)
                }
                path == "pages" -> {
                    val source = body.child("parent").required("data_source_id")
                    val created = newId()
                    val value = page(source, created, body.child("properties"))
                    rows[created] = value
                    if (source == losePostFor) {
                        losePostFor = null
                        return@MockEngine respond("{}", HttpStatusCode(529, "Uncertain"))
                    }
                    value
                }
                path.startsWith("pages/") -> {
                    if (req.method == HttpMethod.Patch) {
                        if (limitPatch)
                            return@MockEngine respond("{}", HttpStatusCode.TooManyRequests)
                        assertTrue("用户公式" !in body.child("properties"))
                        modify(id, body.child("properties"), body.str("in_trash") == "true")
                        if (losePatch) {
                            losePatch = false
                            return@MockEngine respond("{}", HttpStatusCode.BadGateway)
                        }
                    } else beforeRead?.invoke(id)
                    val row = rows[id] ?: return@MockEngine respond("{}", HttpStatusCode.NotFound)
                    if (req.method == HttpMethod.Get) row.project(names) else row
                }
                else -> error("Unexpected operation $path")
            }
        respond(result.toString())
    }

    val api = Notion(HttpClient(engine), "fixture")

    suspend fun preview() = api.previewOriginal(book, saved, account.id)

    suspend fun activate(plan: OriginalPreview) {
        active = api.activateOriginal(plan)
        book = plan.merge.book
    }

    suspend fun sync(full: Boolean = false) {
        active = OriginalSynchronizer(api, this).sync(requireNotNull(active), full)
    }

    fun reboot() {
        book = Book.from(format.decodeFromString<Archive>(format.encodeToString(book.archive())))
        active = format.decodeFromString<LegacyLink>(format.encodeToString(requireNotNull(active)))
    }
}
