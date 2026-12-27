package accounting

import accounting.model.*
import accounting.sync.*
import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/** These distinct fixture IDs and invented rows never come from a personal workspace. */
class LegacyDiscoveryTest {
    private fun id(value: Int) = "cccccccc-aaaa-4444-8888-${value.toString().padStart(12, '0')}"

    private val home = id(1)
    private val expense = id(10)
    private val income = id(11)

    private fun page(vararg rows: JsonObject, next: String? = null) =
        obj(
            "results" to JsonArray(rows.toList()),
            "has_more" to (next != null),
            "next_cursor" to next,
        )

    private fun source(id: String, label: String) =
        obj(
            "object" to "data_source",
            "id" to id,
            "title" to rich(label),
            "properties" to
                buildJsonObject {
                    val keys =
                        when (id) {
                            expense -> listOf("周度总结", "月度总结")
                            income -> listOf("周度收入", "月度收入")
                            else -> emptyList()
                        }
                    for (key in
                        listOf("Reminder", "Amount", "Tags", "Date", "Real date", "Month", "Week") +
                            keys) {
                        put(
                            key,
                            obj(
                                "type" to legacySchema.getValue(key),
                                "id" to "field_$key",
                                "relation" to
                                    (if (key in keys)
                                        obj("data_source_id" to this@LegacyDiscoveryTest.id(77))
                                    else null),
                            ),
                        )
                    }
                },
        )

    private fun bill(inflow: Boolean): JsonObject =
        obj(
            "id" to id(if (inflow) 61 else 60),
            "properties" to
                buildJsonObject {
                    put("Reminder", obj("title" to rich(if (inflow) "薪资" else "早饭")))
                    put("Amount", obj("number" to if (inflow) 800 else 10))
                    put("Tags", obj("select" to obj("name" to if (inflow) "工资" else "吃饭")))
                    put("Date", obj("date" to obj("start" to "2026-12-20")))
                    put(
                        "Real date",
                        obj(
                            "formula" to
                                obj(
                                    "date" to
                                        if (inflow) JsonNull
                                        else obj("start" to "2026-12-15T12:30:00+08:00")
                                )
                        ),
                    )
                },
        )

    @Test
    fun dashboardFindsDistinctExpenseAndIncomeInsidePagesWithoutReadingRowsUntilSelection() =
        runTest {
            val queries = mutableListOf<String>()
            val pages = mutableListOf<String>()
            val engine = MockEngine { req ->
                val path = req.url.encodedPath.removePrefix("/v1/")
                assertEquals("api.notion.com", req.url.host)
                assertEquals("Bearer local-fixture", req.headers[HttpHeaders.Authorization])
                assertEquals(
                    if (path.endsWith("/query")) HttpMethod.Post else HttpMethod.Get,
                    req.method,
                )
                val cursor = req.url.parameters["start_cursor"]
                fun block(key: Int, kind: String) =
                    obj("id" to id(key), "type" to kind, "has_children" to true)
                fun db(source: String) =
                    obj("data_sources" to JsonArray(listOf(obj("id" to source, "name" to ""))))
                val data =
                    when (path) {
                        "databases/$home" ->
                            return@MockEngine respond("{}", HttpStatusCode.BadRequest)
                        "data_sources/$home" ->
                            return@MockEngine respond("{}", HttpStatusCode.NotFound)
                        "blocks/$home/children" ->
                            if (cursor == null)
                                page(
                                    block(2, "child_page"),
                                    block(3, "child_database"),
                                    block(4, "column_list"),
                                    next = "opaque+token/==",
                                )
                            else {
                                assertEquals("opaque+token/==", cursor)
                                page(block(5, "child_page"), block(6, "child_database"))
                            }
                        "blocks/${id(2)}/children" -> page(block(7, "child_database"))
                        "blocks/${id(4)}/children" -> page(block(8, "column"))
                        "blocks/${id(8)}/children" -> page(block(9, "child_database"))
                        "blocks/${id(5)}/children" ->
                            return@MockEngine respond("{}", HttpStatusCode.Forbidden)
                        "databases/${id(3)}",
                        "databases/${id(7)}" -> db(expense)
                        "databases/${id(6)}" -> db(id(12))
                        "databases/${id(9)}" -> db(income)
                        "data_sources/$expense" -> source(expense, "支出明细")
                        "data_sources/$income" -> source(income, "收入明细")
                        "data_sources/${id(12)}" ->
                            obj(
                                "id" to id(12),
                                "properties" to
                                    obj("Week" to obj("type" to "title", "id" to "title")),
                            )
                        "data_sources/$expense/query",
                        "data_sources/$income/query" -> {
                            queries += path
                            val requested = req.url.parameters.getAll("filter_properties").orEmpty()
                            assertTrue("Reminder" in requested && "Amount" in requested)
                            assertEquals(
                                setOf("Reminder", "Amount", "Tags", "Real date", "Date"),
                                requested.toSet(),
                            )
                            page(bill(income in path))
                        }
                        else -> fail("Unexpected URL $path")
                    }
                pages += path
                respond(data.toString(), HttpStatusCode.OK)
            }
            HttpClient(engine).use { http ->
                val api = Notion(http, "local-fixture")
                val found =
                    api.discoverLegacy(
                        "https://app.notion.com/p/Dashboard-${home.replace("-", "")}?source=copy_link"
                    )
                assertEquals(listOf(expense, income), found.map { it.id })
                assertEquals(
                    listOf(Direction.EXPENSE, Direction.INCOME),
                    found.map { it.suggested },
                )
                assertEquals(1, pages.count { it == "data_sources/$expense" })
                assertTrue(queries.isEmpty())
                val checked = api.inspectLegacySources(found)
                assertEquals(2, queries.size)
                assertEquals(listOf(expense, income), checked.link.sources.map { it.source })
                assertEquals(listOf("早饭", "薪资"), checked.rows.map { it.title })
                assertEquals(listOf(expense, income), checked.rows.map { it.source })
                assertTrue(checked.rows.all { it.description.isBlank() })
                assertEquals(
                    listOf(LocalDate(2026, 12, 15), LocalDate(2026, 12, 20)),
                    checked.rows.map { it.day },
                )
                assertEquals(setOf("周度总结", "月度总结", "周度收入", "月度收入"), checked.relations.keys)
                assertEquals(
                    checked.link,
                    format.decodeFromString<LegacyLink>(format.encodeToString(checked.link)),
                )
                val book = Book.new().edit(*checked.rows.toTypedArray())
                assertTrue(book.entries.isEmpty())
                assertEquals(2, book.legacy.size)
                val labeled =
                    book.importLegacy(
                        book.legacy.filter { it.source == income },
                        book.activeAccounts.first(),
                        Direction.INCOME,
                    )
                assertEquals(
                    income,
                    checked.rows.find { it.page == labeled.entries.single().legacyPage }?.source,
                )
                assertEquals(expense, labeled.legacy.single().source)
            }
        }

    @Test
    fun explicitSearchOnlyListsMatchingSourcesAndRevokedSiblingIsNotBound() = runTest {
        var queries = 0
        val engine = MockEngine { req ->
            val path = req.url.encodedPath.removePrefix("/v1/")
            val data =
                when (path) {
                    "search" -> {
                        assertEquals(HttpMethod.Post, req.method)
                        val body =
                            format
                                .parseToJsonElement(req.body.toByteArray().decodeToString())
                                .jsonObject
                        assertEquals(
                            obj("property" to "object", "value" to "data_source"),
                            body["filter"],
                        )
                        if (body.str("start_cursor") == null)
                            page(
                                source(expense, "支出明细"),
                                obj("object" to "page", "id" to id(13)),
                                next = "cursor/Search+",
                            )
                        else {
                            assertEquals("cursor/Search+", body.str("start_cursor"))
                            page(source(income, "收入明细"), source(expense, "支出明细"))
                        }
                    }
                    "data_sources/$income" -> source(income, "收入明细")
                    "data_sources/$expense" ->
                        return@MockEngine respond("{}", HttpStatusCode.Forbidden)
                    "data_sources/$income/query" -> {
                        queries++
                        page(bill(true))
                    }
                    else -> fail("unexpected endpoint $path")
                }
            respond(data.toString(), HttpStatusCode.OK)
        }
        HttpClient(engine).use { http ->
            val api = Notion(http, "local-fixture")
            val results = api.discoverLegacy("")
            assertEquals(2, results.size)
            assertEquals(0, queries)
            val checked = api.inspectLegacySources(results)
            assertEquals(1, queries)
            assertEquals(1, checked.warnings.size)
            assertEquals(income, checked.link.sources.single().source)
            assertEquals("薪资", checked.rows.single().title)
            assertFailsWith<IllegalArgumentException> { api.inspectLegacySources(results.take(1)) }
            assertFailsWith<IllegalArgumentException> { api.inspectLegacySources(emptyList()) }
        }
    }

    @Test
    fun directIdDoesNotBroadenToWorkspaceSearchAndDoesNotGuessAmbiguousDirection() = runTest {
        val id = id(66)
        val engine = MockEngine { req ->
            assertEquals(HttpMethod.Get, req.method)
            when (req.url.encodedPath) {
                "/v1/databases/$id" -> respond("{}", HttpStatusCode.NotFound)
                "/v1/data_sources/$id" -> respond(source(id, "原始记录").toString(), HttpStatusCode.OK)
                else -> fail("unexpected URL")
            }
        }
        HttpClient(engine).use { http ->
            assertEquals(
                Source(id, "原始记录"),
                Notion(http, "local-fixture").discoverLegacy("collection://$id").single(),
            )
        }
        val invalid = MockEngine { respond("{}", HttpStatusCode.Unauthorized) }
        HttpClient(invalid).use { http ->
            val error =
                assertFailsWith<ConnectionError> {
                    Notion(http, "local-fixture").discoverLegacy(id)
                }
            assertEquals(401, error.code)
        }
        assertEquals(1, invalid.requestHistory.size)
    }

    @Test
    fun sameTitleSourcesStayDistinctAndSummaryPermissionsAreNotNeeded() = runTest {
        val engine = MockEngine { req ->
            val response =
                when (req.url.encodedPath) {
                    "/v1/search" -> page(source(expense, "明细"), source(income, "明细"))
                    "/v1/data_sources/$expense" -> source(expense, "明细")
                    "/v1/data_sources/$income" -> source(income, "明细")
                    "/v1/data_sources/$expense/query",
                    "/v1/data_sources/$income/query" -> page(bill(income in req.url.encodedPath))
                    else -> fail("Summary pages never need to be requested")
                }
            respond(response.toString())
        }
        HttpClient(engine).use { http ->
            val api = Notion(http, "local-fixture")
            val found = api.discoverLegacy("")
            assertEquals(2, found.map { it.title }.distinct().size)
            val preview = api.inspectLegacySources(found)
            assertEquals(found.map { it.title }, preview.link.sources.map { it.title })
            assertEquals(
                listOf(Direction.EXPENSE, Direction.INCOME),
                preview.link.sources.map { it.suggested },
            )
            assertEquals(2, preview.rows.size)
        }
    }

    @Test
    fun legacyLinkFromVersionTwoKeepsOriginalFieldIds() {
        val old =
            format.decodeFromString<LegacyLink>(
                """{"source":"$expense","fields":{"Reminder":"title","Amount":"amount"}}"""
            )
        assertEquals(
            mapOf("Reminder" to "title", "Amount" to "amount"),
            old.sources.single().fields,
        )
        assertEquals(expense, old.source)
        assertNull(old.suggested)
    }
}
