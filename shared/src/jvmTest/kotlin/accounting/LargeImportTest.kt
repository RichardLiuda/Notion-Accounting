package accounting

import accounting.model.*
import accounting.sync.*
import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*

/**
 * Exercise actual page boundaries using v1-shaped JSON and the same public import entry as the app.
 */
class LargeImportTest {
    @Test fun onePastTheFirstPage() = runTest { checkImport(101) }

    @Test fun onePastTheNotionQueryCap() = runTest { checkImport(10_001) }

    private suspend fun checkImport(count: Int) {
        val epoch = Instant.parse("2024-01-01T00:00:00Z").toEpochMilliseconds()
        val source = newId()
        val spec =
            mapOf(
                "Reminder" to "title",
                "Amount" to "number",
                "Tags" to "select",
                "Real date" to "formula",
            )
        var requests = 0
        var splits = 0
        fun row(number: Int): JsonObject {
            val created = Instant.fromEpochMilliseconds(epoch + number * 60_000L).toString()
            return obj(
                "id" to "sample-$number",
                "created_time" to created,
                "last_edited_time" to created,
                "properties" to
                    obj(
                        "Reminder" to obj("title" to rich("旧账第 $number 笔")),
                        "Amount" to obj("number" to format.parseToJsonElement("10.01")),
                        "Tags" to obj("select" to obj("name" to "交通")),
                        "Real date" to
                            obj("formula" to obj("date" to obj("start" to created.take(10)))),
                    ),
            )
        }
        val engine = MockEngine { req ->
            when (req.method) {
                HttpMethod.Get -> {
                    assertEquals("/v1/data_sources/$source", req.url.encodedPath)
                    respond(
                        obj(
                                "properties" to
                                    JsonObject(
                                        spec.mapValues { (id, type) ->
                                            obj("id" to "prop_$id", "type" to type)
                                        }
                                    )
                            )
                            .toString()
                    )
                }
                HttpMethod.Post -> {
                    requests++
                    assertEquals("/v1/data_sources/$source/query", req.url.encodedPath)
                    assertEquals(spec.keys, req.url.parameters.getAll("filter_properties")?.toSet())
                    val body =
                        format
                            .parseToJsonElement(req.body.toByteArray().decodeToString())
                            .jsonObject
                    assertEquals(100, body.required("page_size").toInt())
                    val filter = body.child("filter")
                    val bounds =
                        filter.array("and").map { it.jsonObject }.ifEmpty { listOf(filter) }
                    fun offset(key: String, default: Int): Int {
                        val time =
                            bounds.firstNotNullOfOrNull { it.child("created_time").str(key) }
                                ?: return default
                        return ((Instant.parse(time).toEpochMilliseconds() - epoch) / 60_000L)
                            .toInt()
                    }
                    val start = offset("on_or_after", 0)
                    val end = offset("before", count)
                    val cursor = body.str("start_cursor")?.removePrefix("+==:")?.toInt() ?: start
                    val stop = minOf(end, start + 10_000, cursor + 100)
                    val capped = stop < end && stop == start + 10_000
                    val more = stop < end && !capped
                    if (capped) splits++
                    assertTrue(cursor in start until end)
                    respond(
                        obj(
                                "results" to JsonArray((cursor until stop).map(::row)),
                                "has_more" to more,
                                "next_cursor" to if (more) "+==:$stop" else null,
                                "request_status" to
                                    obj("type" to if (capped) "incomplete" else "complete"),
                            )
                            .toString()
                    )
                }
                else -> error("Old data sources are read-only")
            }
        }
        val rows = HttpClient(engine).use { Notion(it, "fixture").inspectLegacy(source).rows }
        assertEquals(if (count > 10_000) 1 else 0, splits)
        assertEquals(if (count > 10_000) 201 else 2, requests)
        assertEquals(count, rows.size)
        assertEquals(count, rows.map { it.page }.toSet().size)
        val initial = Book.new().edit(*rows.toTypedArray())
        assertEquals(0L, initial.balance(initial.accounts.single().id))
        val actual = initial.importLegacy(rows, initial.accounts.single(), Direction.EXPENSE)
        val repeated = actual.edit(*rows.toTypedArray())
        assertTrue(repeated.legacy.isEmpty())
        assertEquals(count, repeated.entries.size)
        assertEquals(count * 1001L, repeated.totals(repeated.entries).expense)
        assertEquals(-count * 1001L, repeated.balance(initial.accounts.single().id))
    }
}
