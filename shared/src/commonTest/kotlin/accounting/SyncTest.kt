package accounting

import accounting.model.*
import accounting.sync.*
import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

private val source = "aaaa0000-1234-4567-8901-123456789012"
private val mapping =
    Fields(schema.keys.associateWith { "id_$it" }, schema.keys.associateWith { it })
private val fieldSpec =
    obj(
        "properties" to
            JsonObject(
                schema.mapValues { (label, type) ->
                    obj("id" to mapping.ids.getValue(label), "type" to type)
                }
            )
    )
private const val stamp = "2026-11-30T00:00:00.000Z"

private fun remotePage(id: String, props: JsonObject) =
    obj(
        "id" to id,
        "parent" to obj("data_source_id" to source),
        "last_edited_time" to stamp,
        "properties" to props,
    )

private fun results(rows: Collection<JsonObject>, next: String? = null, capped: Boolean = false) =
    obj(
        "results" to JsonArray(rows.toList()),
        "has_more" to (next != null),
        "next_cursor" to next,
        "request_status" to obj("type" to if (capped) "incomplete" else "complete"),
    )

private class Memory(var value: Book) : SyncStorage {
    override suspend fun apply(change: (Book) -> Book): Book {
        value = change(value)
        return value
    }
}

private class Workspace {
    val pages = linkedMapOf<String, JsonObject>()
    var loseResponse = false
    var writes = 0
    var edits = 0
    val engine = MockEngine { request ->
        assertEquals("Bearer local-fixture", request.headers[HttpHeaders.Authorization])
        assertEquals("2026-12-01", request.headers["Notion-Version"])
        val path = request.url.encodedPath.removePrefix("/v1/")
        val data =
            if (request.method != HttpMethod.Get) {
                format.parseToJsonElement(request.body.toByteArray().decodeToString()).jsonObject
            } else obj()
        val result =
            when {
                path == "data_sources/$source" -> fieldSpec
                path.endsWith("/query") -> {
                    assertEquals(
                        mapping.names.size,
                        request.url.parameters.getAll("filter_properties")?.size,
                    )
                    val id = data.child("filter").child("rich_text").str("equals")
                    results(
                        pages.values.filter {
                            id == null || it.child("properties").child("记录ID").rich() == id
                        }
                    )
                }
                path == "pages" -> {
                    val id = newId()
                    val page = remotePage(id, data.child("properties"))
                    pages[id] = page
                    writes++
                    if (loseResponse) {
                        loseResponse = false
                        error("response lost")
                    }
                    page
                }
                path.startsWith("pages/") -> {
                    val id = path.substringAfter("/")
                    if (request.method == HttpMethod.Patch) {
                        pages[id] = remotePage(id, data.child("properties"))
                        edits++
                    }
                    pages.getValue(id)
                }
                else -> error(path)
            }
        respond(result.toString(), HttpStatusCode.OK)
    }
    val api = Notion(HttpClient(engine), "local-fixture")
}

class SyncTest {
    val day = LocalDate(2026, 11, 30)
    val pocket = Account(name = "美元", currency = "USD")
    val yuan = Account(name = "工资卡", currency = "CNY")
    val plan =
        Plan(
            title = "工资",
            start = day,
            minor = 100000,
            currency = "USD",
            account = pocket.id,
            frequency = Frequency.MONTHLY,
        )
    val book = Book.new(initial = yuan).edit(pocket, plan)
    val connection = Connection(source, source, book.settings.bookId)
    val price = Quote(720000000, day)

    fun salary(b: Book, n: Long) =
        b.receive(b.occurrences(day).single(), n, n, pocket.id, day, price, false)

    fun transfer() =
        Entry(
            direction = Direction.TRANSFER,
            account = pocket.id,
            destination = yuan.id,
            minor = 10000,
            received = 71800,
            fee = 100,
            feeAccount = pocket.id,
            feeQuote = price,
            category = "转账",
            date = day,
        )

    @Test
    fun twoDevicesRoundTripThenDeleteAndUndo() = runTest {
        val cloud = Workspace()
        val a = Memory(salary(book, 100000).edit(transfer()))
        val push = Synchronizer(cloud.api, a)
        val first = push.sync(connection)
        assertEquals(0, a.value.unsent)
        val snapshot = cloud.api.inspect(source, source)
        assertFails { snapshot.join(Book.new(), false) }
        val b = Memory(snapshot.join(Book.new(), true).first)
        assertEquals(89900, b.value.balance(pocket.id))
        assertEquals(71800, b.value.balance(yuan.id))
        assertEquals(719280, b.value.totals(b.value.entries).net)
        val move = b.value.entries.single { it.transfer }
        b.value = b.value.delete(move)
        val pull = Synchronizer(cloud.api, b)
        val second = pull.sync(connection)
        val next = push.sync(first)
        assertEquals(100000, a.value.balance(pocket.id))
        a.value = a.value.restore(move.id)
        push.sync(next)
        pull.sync(second)
        assertEquals(89900, b.value.balance(pocket.id))
        assertEquals(book.documents.size + 2, cloud.writes)
        assertEquals(2, cloud.edits)
    }

    @Test
    fun createTimeoutRecoversWithoutDuplicatePost() = runTest {
        val cloud = Workspace()
        val disk = Memory(book)
        val sync = Synchronizer(cloud.api, disk)
        cloud.loseResponse = true
        assertFailsWith<ConnectionError> { sync.sync(connection) }
        assertTrue(disk.value.documents.getValue("settings").uncertainCreate)
        disk.value = Book.from(disk.value.archive())
        sync.sync(connection)
        assertEquals(book.documents.size, cloud.writes)
        assertTrue(disk.value.documents.values.none { it.uncertainCreate })
        assertEquals(0, disk.value.unsent)
    }

    @Test
    fun simultaneousOfflineReceiptsAndResolution() = runTest {
        val cloud = Workspace()
        val a = Memory(book)
        val push = Synchronizer(cloud.api, a)
        val c = push.sync(connection)
        val b = Memory(salary(a.value, 98000))
        val other = Synchronizer(cloud.api, b)
        a.value = salary(a.value, 100000)
        push.sync(c)
        other.sync(c)
        val conflict = b.value.conflicts.single()
        assertEquals(0, b.value.balance(pocket.id))
        assertFails { salary(b.value, 100000) }
        b.value = b.value.resolveConflict(conflict.id, true)
        other.sync(c)
        push.sync(c)
        assertEquals(98000, a.value.balance(pocket.id))
        assertEquals(98000, b.value.balance(pocket.id))
        assertEquals(1, a.value.entries.size)
        assertEquals(2000, a.value.occurrences(day).single().remaining)
    }

    @Test
    fun handLinkedAndGeneratedClaimsCannotDoubleCountOneInstallment() = runTest {
        val cloud = Workspace()
        val a = Memory(book)
        val sync = Synchronizer(cloud.api, a)
        val c = sync.sync(connection)
        val manual =
            Entry(
                direction = Direction.INCOME,
                date = day,
                account = pocket.id,
                minor = 100000,
                category = "工资",
                quote = price,
                note = "手工",
            )
        val separate = a.value.edit(manual)
        val b =
            Memory(
                separate.receive(
                    separate.occurrences(day).single(),
                    100000,
                    100000,
                    pocket.id,
                    day,
                    price,
                    false,
                    manual,
                )
            )
        a.value = salary(a.value, 100000)
        sync.sync(c)
        val peer = Synchronizer(cloud.api, b)
        peer.sync(c)
        val key = b.value.receiptConflicts.keys.single()
        assertEquals(0, b.value.balance(pocket.id))
        assertEquals(200000, b.value.resolveInstallments(key, null).balance(pocket.id))
        assertFails { salary(b.value, 100000) }
        b.value = b.value.resolveInstallments(key, manual.id)
        peer.sync(c)
        sync.sync(c)
        assertEquals(0, a.value.conflictCount)
        assertEquals(100000, a.value.balance(pocket.id))
        assertEquals(manual.id, a.value.entries.single().id)
    }

    @Test
    fun duplicateRemotePagesAreCountedOnce() {
        val b = salary(book, 100000)
        val rows = b.documents.values.map { Remote(newId(), connection.book, it.current) }
        val income = rows.first { it.version.item is Entry }
        val copy = income.copy(page = newId(), version = income.version.copy(operation = newId()))
        val clean = mergeRecords(null, rows + copy, connection.book)
        assertEquals(100000, clean.balance(pocket.id))
        val diff =
            copy.copy(
                version = Version(b.entries.single().copy(minor = 94000, appliedMinor = 94000))
            )
        val merged = mergeRecords(null, rows + diff, connection.book)
        assertEquals(1, merged.conflicts.size)
        assertEquals(0, merged.balance(pocket.id))
        val resolved = merged.resolveConflict(income.id, false)
        assertTrue(mergeRecords(resolved, rows + diff, connection.book).conflicts.isEmpty())
        assertFails { mergeRecords(book, listOf(diff.copy(book = newId())), connection.book) }
    }

    @Test
    fun unknownPageOrNullAmountNeverZerosLedger() {
        val b = salary(book, 100000)
        val current = b.documents.getValue(b.entries.single().id).current
        val props = properties(b, current)
        val page = remotePage(newId(), props)
        assertEquals(current, readPage(page, mapping).version)
        val broken = JsonObject(props + ("金额" to obj("number" to JsonNull)))
        assertFails { readPage(remotePage(newId(), broken), mapping) }
        val changed = JsonObject(props + ("备注" to obj("rich_text" to rich("手机核对"))))
        assertEquals(
            "手机核对",
            (readPage(remotePage(newId(), changed), mapping).version.item as Entry).note,
        )
        val renamed =
            JsonObject(
                fieldSpec.child("properties").minus("金额") +
                    ("收入金额" to fieldSpec.child("properties").getValue("金额"))
            )
        assertEquals(
            "收入金额",
            Fields.read(obj("properties" to renamed), false, mapping.ids).names["金额"],
        )
    }

    @Test
    fun pageLimitPartitionsAndCursorIsOpaque() = runTest {
        var step = 0
        val api =
            Notion(
                HttpClient(
                    MockEngine { req ->
                        val data =
                            format
                                .parseToJsonElement(req.body.toByteArray().decodeToString())
                                .jsonObject
                        fun row(id: String) = obj("id" to id, "created_time" to stamp)
                        val result =
                            when (++step) {
                                1 -> results(listOf(row("a")), next = "opaque+==")
                                2 -> {
                                    assertEquals("opaque+==", data.str("start_cursor"))
                                    results(listOf(row("b")), capped = true)
                                }
                                3 -> {
                                    assertTrue("before" in data.toString())
                                    results(listOf(row("a")))
                                }
                                4 -> {
                                    assertTrue("on_or_after" in data.toString())
                                    results(listOf(row("a"), row("b")))
                                }
                                else -> error("unexpected page")
                            }
                        respond(result.toString())
                    }
                ),
                "test",
            )
        assertEquals(listOf("a", "b"), api.pages(source, mapping).map { it.str("id") })
        assertEquals(4, step)
    }

    @Test
    fun respectsBackoffAndPermanentBlock() = runTest {
        var count = 0
        val api =
            Notion(
                HttpClient(
                    MockEngine {
                        count++
                        when (count) {
                            1 ->
                                respond(
                                    "{}",
                                    HttpStatusCode.TooManyRequests,
                                    headersOf("Retry-After", "2"),
                                )
                            2 -> respond("{}", HttpStatusCode(529, "Overload"))
                            else ->
                                respond(
                                    """{"rate_limit_reason":"public_api_request_blocked"}""",
                                    HttpStatusCode.TooManyRequests,
                                )
                        }
                    }
                ),
                "test",
            )
        assertFailsWith<ConnectionError> { api.request("databases/$source") }
        assertEquals(3, count)
    }

    @Test
    fun numericJsonDoesNotRequireFloatingMoney() {
        assertEquals("1300", wireDecimal("1300.00"))
        assertEquals("8.03", wireDecimal("803e-2"))
        assertEquals("0.025", wireDecimal("2.5E-2"))
        assertEquals("-870", wireDecimal("-8.7e+2"))
        assertEquals("0", wireDecimal("0.0"))
        assertNull(wireDecimal("1e999999"))
        assertNull(Money.parse(wireDecimal("12.01")!!, "JPY"))
    }

    @Test
    fun templateDiscoveryAndViewsUseTheSameTarget() = runTest {
        val db = newId()
        val parent = newId()
        val views = mutableListOf<String>()
        var creates = 0
        val api =
            Notion(
                HttpClient(
                    MockEngine { req ->
                        val raw = req.body.toByteArray().decodeToString()
                        val body =
                            if (raw.isEmpty()) obj() else format.parseToJsonElement(raw).jsonObject
                        val result =
                            when (req.url.encodedPath) {
                                "/v1/databases" -> {
                                    assertEquals(parent, body.child("parent").str("page_id"))
                                    assertEquals(HttpMethod.Post, req.method)
                                    val fields =
                                        body.child("initial_data_source").child("properties")
                                    assertTrue(fields.keys.containsAll(schema.keys))
                                    val choices =
                                        fields.child("类型").child("select").array("options").map {
                                            it.jsonObject.required("name")
                                        }
                                    assertTrue(
                                        choices.containsAll(Direction.entries.map { it.label })
                                    )
                                    assertFalse(raw.contains("local-fixture"))
                                    creates++
                                    obj(
                                        "id" to db,
                                        "data_sources" to JsonArray(listOf(obj("id" to source))),
                                    )
                                }
                                "/v1/views" -> {
                                    assertEquals(source, body.str("data_source_id"))
                                    assertEquals(db, body.str("database_id"))
                                    views += body.required("name")
                                    obj("id" to newId())
                                }
                                "/v1/databases/$db" ->
                                    obj(
                                        "id" to db,
                                        "data_sources" to
                                            JsonArray(listOf(obj("id" to source, "name" to "交易"))),
                                    )
                                else -> error("unexpected call")
                            }
                        respond(result.toString())
                    }
                ),
                "local-fixture",
            )
        assertEquals(db to source, api.create(parent))
        api.createViews(db, source)
        assertEquals(1, creates)
        assertEquals(listOf("本月流水", "收入", "支出", "转账", "待到账"), views)
        assertEquals(listOf(Source(source, "交易")), api.discover(db))
    }

    @Test
    fun invalidCredentialsAndBrokenCursorsStopWithoutWriting() = runTest {
        var calls = 0
        val blocked =
            Notion(
                HttpClient(
                    MockEngine {
                        calls++
                        respond(
                            """{"message":"private-response-data"}""",
                            HttpStatusCode.Unauthorized,
                        )
                    }
                ),
                "never-echo",
            )
        val storage = Memory(book)
        val caught =
            assertFailsWith<ConnectionError> { Synchronizer(blocked, storage).sync(connection) }
        assertFalse(caught.message.orEmpty().contains("never-echo"))
        assertFalse(caught.message.orEmpty().contains("private-response-data"))
        assertEquals(1, calls)
        assertSame(book, storage.value)
        val duplicate =
            Notion(
                HttpClient(MockEngine { respond(results(emptyList(), "loop").toString()) }),
                "mock",
            )
        assertFailsWith<IllegalArgumentException> { duplicate.pages(source, mapping) }
        assertSame(book, storage.value)
    }

    @Test
    fun offlineChangesToDifferentBooksStayIsolated() = runTest {
        val cloud = Workspace()
        val local = Memory(book)
        val sender = Synchronizer(cloud.api, local)
        val connected = sender.sync(connection)
        val id = local.value.documents.getValue(pocket.id).page!!
        val record = cloud.pages.remove(id)!!
        assertFails { sender.sync(connected, true) }
        assertEquals(2, local.value.accounts.size)
        cloud.pages[id] = JsonObject(record + ("in_trash" to JsonPrimitive(true)))
        // The plan still depends on this account, so remote trash does not silently orphan it.
        assertFails { sender.sync(connected, true) }
        assertEquals(2, local.value.accounts.size)
        val replacement = Book.new()
        local.value = replacement
        assertFails { sender.sync(connected) }
        assertSame(replacement, local.value)
    }

    @Test
    fun legacyMappingAndPublicRates() {
        val props =
            obj(
                "Reminder" to obj("title" to rich("纸书")),
                "Description" to obj("rich_text" to rich("原备注")),
                "Amount" to obj("number" to 35),
                "Tags" to obj("select" to obj("name" to "谷子")),
                "Real date" to
                    obj("formula" to obj("date" to obj("start" to "2026-11-30T15:00:00+08:00"))),
            )
        val fields = Fields(emptyMap(), props.keys.associateWith { it })
        val legacy = legacyPage(remotePage(newId(), props), source, fields)
        assertEquals("原备注", legacy.description)
        assertEquals(day, legacy.day)
        assertEquals("谷子", legacy.tag)
        assertEquals(
            source,
            notionId("https://www.notion.so/Test-${source.replace("-","")}?v=012345"),
        )
        val fx =
            """<Cube time='2026-11-30'><Cube currency='USD' rate='1.1'/><Cube currency='CNY' rate='7.92'/></Cube>"""
        assertEquals(price.rate, parseRates(fx, "CNY", setOf("USD")).single().quote.rate)
    }
}
