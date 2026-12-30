package com.RichardLiu.notionaccounting

import accounting.androidStore
import accounting.model.*
import accounting.sync.Notion
import android.content.Context
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.HttpMethod
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*

/** Synthetic v1 connection, app-private SQLite and an in-process Ktor engine. */
internal class OriginalDeviceFixture(private val context: Context) : AutoCloseable {
    private val database = "window-notion-${newId()}.db"
    private val store = androidStore(context, database)
    private val expense = newId()
    private val income = newId()
    private val helper = mutableSetOf<String>()
    @Volatile private var created: JSONObject? = null
    @Volatile var schemaChanges = 0
    @Volatile var uploads = 0

    fun changeRemoteAmount() {
        val copy = JSONObject(requireNotNull(created).toString())
        copy.getJSONObject("properties").getJSONObject("Amount").put("number", 25.00)
        created = copy.put("last_edited_time", "2026-01-11T00:00:00Z")
    }

    private fun source(id: String) =
        JSONObject().apply {
            put("source", id)
            put("title", if (id == income) "收入明细" else "支出明细")
            put("fields", JSONObject())
            put("suggested", if (id == income) "INCOME" else "EXPENSE")
        }

    private fun schema(id: String) =
        JSONObject().apply {
            put("id", id)
            put(
                "properties",
                JSONObject().apply {
                    for ((name, kind) in
                        mapOf(
                            "Reminder" to "title",
                            "Amount" to "number",
                            "Tags" to "select",
                            "Date" to "date",
                            "NA 流水ID" to "rich_text",
                        )) {
                        if (kind == "rich_text" && id !in helper) continue
                        put(name, JSONObject().put("id", "f_$name").put("type", kind))
                    }
                },
            )
        }

    private val client =
        HttpClient(
            MockEngine { req ->
                assertEquals("Bearer fixture", req.headers["Authorization"])
                val path = req.url.encodedPath.removePrefix("/v1/")
                val id = path.substringAfterLast('/')
                val body =
                    if (req.method == HttpMethod.Get) JSONObject()
                    else JSONObject(req.body.toByteArray().decodeToString())
                val result =
                    when {
                        path.endsWith("/query") ->
                            JSONObject().apply {
                                val list = JSONArray()
                                if (path == "data_sources/$expense/query") created?.let(list::put)
                                put("results", list)
                                put("has_more", false)
                            }
                        path.startsWith("data_sources/") -> {
                            assertTrue(id == income || id == expense)
                            if (req.method == HttpMethod.Patch) {
                                assertTrue(
                                    body
                                        .getJSONObject("properties")
                                        .getJSONObject("NA 流水ID")
                                        .has("rich_text")
                                )
                                assertTrue(helper.add(id))
                                schemaChanges++
                            }
                            schema(id)
                        }
                        path == "pages" -> {
                            assertEquals(
                                expense,
                                body.getJSONObject("parent").getString("data_source_id"),
                            )
                            assertEquals(
                                12.34,
                                body
                                    .getJSONObject("properties")
                                    .getJSONObject("Amount")
                                    .getDouble("number"),
                                0.0,
                            )
                            assertNull(created)
                            body
                                .put("last_edited_time", "2026-01-10T00:00:00Z")
                                .put("id", newId())
                                .put("in_trash", false)
                                .also {
                                    created = it
                                    uploads++
                                }
                        }
                        path.startsWith("pages/") && req.method == HttpMethod.Get ->
                            requireNotNull(created)
                        else -> error("Unexpected mock operation")
                    }
                respond(result.toString())
            }
        )

    init {
        val book = Book.new()
        val row =
            Entry(
                direction = Direction.EXPENSE,
                date = today(),
                account = book.accounts.first().id,
                minor = 1234L,
                category = "日用",
            )
        val waiting = row.copy(id = newId(), direction = Direction.INCOME, pending = true)
        val link = source(expense).put("additional", JSONArray().put(source(income)))
        runBlocking {
            store.write(null, book.edit(row, waiting))
            store.setOption("legacy", link.toString())
        }
        WindowTestActivity.fixture = store to { token: String -> Notion(client, token) }
    }

    override fun close() {
        WindowTestActivity.fixture = null
        client.close()
        context.deleteDatabase(database)
    }
}
