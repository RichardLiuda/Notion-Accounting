package accounting

import accounting.model.*
import accounting.storage.*
import accounting.sync.*
import accounting.ui.*
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlin.io.path.createTempDirectory
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*

/** The host and all files are disposable. No network connection or platform credential is used. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReplacementTest {
    private class TestHost : MobileHost {
        val credentials = mutableMapOf<String, String>()
        val loaded = CompletableDeferred<Unit>()
        var oldKeyRemoved = false
        var database: String? = null
        var week = false
        var month = false
        var unreadable: String? = null

        override fun theme(value: String) {
            loaded.complete(Unit)
        }

        override fun secret(slot: String) = credentials[slot]?.takeUnless { it == unreadable }

        override fun saveSecret(slot: String, value: String): Boolean {
            if (value.isEmpty()) credentials.remove(slot) else credentials[slot] = value
            return true
        }

        override fun finishLegacyMigration(token: String) {
            oldKeyRemoved = true
            if (credentials["v1"] == token && credentials["legacy"] == token)
                credentials.remove("v1")
        }

        override fun open(route: String, title: String, modal: Boolean) = Unit

        override fun close() = Unit

        override fun select(tab: Int) = Unit

        override fun openNotionConnections() = Unit

        override fun previousDatabase(): String? = database

        override fun previousSummary(weekly: Boolean) = if (weekly) week else month

        override fun saveBackup(contents: String) = Unit

        override fun chooseBackup() = Unit

        override fun alerts(values: List<Reminder>, requestPermission: Boolean) = Unit
    }

    private fun exercise(
        configure: TestHost.() -> Unit = {},
        block: suspend (TestHost, LedgerSession, String) -> Unit,
    ) = runBlocking {
        val folder = createTempDirectory().toFile()
        val file = folder.resolve("test.db").absolutePath
        Dispatchers.setMain(Dispatchers.Unconfined)
        val host = TestHost().apply(configure)
        val session = LedgerSession(host, openDatabase(Room.databaseBuilder<LedgerDatabase>(file)))
        try {
            withTimeout(8000) { host.loaded.await() }
            block(host, session, file)
        } finally {
            session.close()
            Dispatchers.resetMain()
            folder.deleteRecursively()
        }
    }

    private fun sql(path: String, statement: String) {
        BundledSQLiteDriver().open(path).use { db -> db.prepare(statement).use { it.step() } }
    }

    @Test
    fun quickEntryOnlyClearsOnCommitAndCannotLeakIntoAnotherBook() = exercise { _, s, path ->
        val form = s.quick
        form.expense = false
        form.amount = "982.40"
        form.note = "试用期工资"
        sql(
            path,
            "CREATE TRIGGER fail_quick BEFORE INSERT ON records BEGIN SELECT RAISE(ABORT, 'test'); END",
        )
        form.submit()
        withTimeout(8000) { while (s.saving) delay(10) }
        assertTrue(s.current.entries.isEmpty())
        assertTrue(s.store.load().entries.isEmpty())
        assertEquals("982.40", form.amount)
        assertEquals("试用期工资", form.note)
        assertFalse(form.expense)
        sql(path, "DROP TRIGGER fail_quick")
        form.submit()
        form.submit()
        withTimeout(8000) { while (s.saving) delay(10) }
        val saved = s.store.load().entries.single()
        assertTrue(saved.incoming)
        assertEquals(98240L, saved.minor)
        assertEquals("试用期工资", saved.note)
        assertEquals("", form.amount)
        assertEquals("", form.note)
        assertTrue(form.expense)
        form.amount = "265"
        s.demoMode(true)
        assertEquals("", s.quick.amount)
        s.quick.note = "仅演示"
        s.demoMode(false)
        assertEquals("", s.quick.note)
        assertEquals(saved, s.current.entries.single())
    }

    @Test
    fun replacingRowsAndBindingsRollsBackOnWriteFailure() = exercise { host, s, path ->
        val original = s.current
        val replacement = exampleBook(today())
        val link = Connection("database", "source", replacement.settings.bookId)
        host.credentials["ledger"] = "before"
        sql(
            path,
            "CREATE TRIGGER fail_replace BEFORE INSERT ON preferences WHEN NEW.name='connection' BEGIN SELECT RAISE(ABORT, 'test'); END",
        )
        assertFails { s.replaceBook(replacement, link, token = "example") }
        assertEquals("before", host.secret("ledger"))
        assertEquals(original.documents, s.store.load().documents)
        assertSame(original, s.current)
        assertNull(s.store.option("connection"))
        assertFalse(s.store.hasRollback())
        sql(path, "DROP TRIGGER fail_replace")
        s.replaceBook(replacement, link, token = "example")
        assertEquals("example", host.secret("ledger"))
        assertEquals(replacement.documents, s.store.load().documents)
        assertEquals(link, format.decodeFromString<Connection>(s.store.option("connection")!!))
        assertTrue(s.store.hasRollback())
        val saved = Book.from(format.decodeFromString<Archive>(s.store.option("rollback")!!))
        assertEquals(original.documents, saved.documents)
        assertFails { s.replaceBook(saved, expected = original) }
        s.replaceBook(saved)
        assertNull(s.store.option("connection"))
        assertNull(host.secret("ledger"))
        assertEquals(original.documents, s.store.load().documents)
    }

    @Test
    fun legacyMigrationOnlyFinishesAfterRowsAndLinkAreDurable() = exercise { host, s, path ->
        val original = s.current
        val row = Legacy("page", "早餐", "12", "吃饭", today())
        val link = LegacyLink("source", emptyMap())
        val preview = LegacyPreview(link, listOf(row), emptyMap())
        sql(
            path,
            "CREATE TRIGGER fail_import BEFORE INSERT ON preferences WHEN NEW.name='legacy' BEGIN SELECT RAISE(ABORT, 'test'); END",
        )
        assertFails { s.includeLegacy(preview, "example") }
        assertFalse(host.oldKeyRemoved)
        assertNull(host.secret("legacy"))
        assertEquals(original.documents, s.store.load().documents)
        assertNull(s.store.option("legacy"))
        sql(path, "DROP TRIGGER fail_import")
        s.includeLegacy(preview, "example")
        assertTrue(host.oldKeyRemoved)
        assertEquals(listOf(row), s.store.load().legacy)
        assertEquals(link, format.decodeFromString<LegacyLink>(s.store.option("legacy")!!))
        assertEquals(0L, s.current.totals(s.current.entries).expense)
    }

    @Test
    fun buildOnlyLegacyConnectionDoesNotCreateOrOverwriteSavedSettings() = exercise { host, s, _ ->
        // A v1 installation that only used build constants has no persisted preference values.
        val form = LegacyAccess(s)
        assertFalse(s.previousNotion.found)
        assertTrue(form.status.all { it.second == "未找到" })
        assertTrue(form.setupHint.contains("编译"))
        assertTrue(form.token.isEmpty() && form.link.isEmpty())
        form.link = "draft-dashboard"
        form.token = "not-a-valid-token"
        form.reset()
        assertTrue(host.credentials.isEmpty())
        assertFalse(host.oldKeyRemoved)
        assertNull(s.store.option("legacy"))
        assertNull(s.legacyLink)
        assertTrue(LegacyAccess(s).run { token.isEmpty() && link.isEmpty() })
        assertTrue(s.current.entries.isEmpty())
    }

    @Test
    fun partialPreferencesAreDetectedIndependentlyAndEditingIsReadOnly() {
        exercise({
            database = "  fixture-source "
            credentials["v1"] = "  "
            month = true
        }) { host, s, _ ->
            val form = LegacyAccess(s)
            assertTrue(s.previousNotion.found)
            assertFalse(s.previousNotion.hasToken)
            assertEquals("fixture-source", form.link)
            assertEquals("", form.token)
            assertEquals(listOf("未找到", "已找到", "未找到", "已找到"), form.status.map { it.second })
            form.token = "mock-secret"
            form.link = "edited"
            form.reset()
            assertFalse(host.oldKeyRemoved)
            assertNull(host.secret("legacy"))
            assertEquals("fixture-source", LegacyAccess(s).link)
            assertFalse(form.status.toString().contains("mock-secret"))
        }
        exercise({
            credentials["v1"] = "mock-secret"
            week = true
        }) { _, s, _ ->
            val form = LegacyAccess(s)
            assertTrue(s.previousNotion.found)
            assertEquals("mock-secret", form.token)
            assertTrue(form.link.isEmpty())
            assertEquals(listOf("已找到", "未找到", "已找到", "未找到"), form.status.map { it.second })
            assertTrue(s.drafts.isEmpty())
        }
        exercise { _, s, _ ->
            assertFalse(s.previousNotion.found)
            assertTrue(LegacyAccess(s).status.all { it.second == "未找到" })
        }
    }

    @Test
    fun unreadableSealedKeyNeverRemovesOriginalOrCommitsLink() =
        exercise({
            credentials["v1"] = "v1-secret"
            credentials["legacy"] = "sealed-before"
            unreadable = "v1-secret-copy"
        }) { host, s, _ ->
            val data = LegacyPreview(LegacyLink("fixture", emptyMap()), emptyList(), emptyMap())
            assertFails { s.includeLegacy(data, "v1-secret-copy") }
            assertEquals("v1-secret", host.secret("v1"))
            assertEquals("sealed-before", host.secret("legacy"))
            assertFalse(host.oldKeyRemoved)
            assertNull(s.legacyLink)
            assertNull(s.store.option("legacy"))
        }

    @Test
    fun detachedLegacyRequiresConfirmationAndPreservesKeyUntilExplicitDisconnect() =
        exercise({
            credentials["v1"] = "original"
            database = "fixture"
        }) { host, s, path ->
            val link =
                LegacyLink(
                    "out",
                    emptyMap(),
                    "支出明细",
                    Direction.EXPENSE,
                    listOf(LegacySource("in", emptyMap(), "收入明细", Direction.INCOME)),
                )
            val old = s.current
            val rows =
                link.sources.map {
                    Legacy("page-${it.source}", "账目", "2", "其他", today(), source = it.source)
                }
            val data = LegacyPreview(link, rows, emptyMap())
            s.includeLegacy(data, "original")
            assertNull(host.secret("v1"))
            assertEquals("original", host.secret("legacy"))
            assertEquals(link.sources, s.legacySources)
            assertTrue(s.current.entries.isEmpty())
            assertTrue(s.previousNotion.sealed)
            assertFails { s.includeLegacy(data, "unconfirmed") }
            s.replaceBook(Book.new())
            assertNull(s.legacyLink)
            assertNull(s.store.option("legacy"))
            assertEquals(
                link,
                format.decodeFromString<LegacyLink>(s.store.option("legacy_recovery")!!),
            )
            assertEquals("original", host.secret("legacy"))
            assertTrue(s.current.legacy.isEmpty())
            assertFalse(format.encodeToString(s.current.archive()).contains("original"))
            val reconnect = LegacyAccess(s)
            assertEquals("original", reconnect.token)
            assertEquals(setOf("in", "out"), reconnect.selected)
            reconnect.toggle("in")
            assertEquals(setOf("out"), reconnect.selected)
            reconnect.token = "changed"
            assertTrue(reconnect.sources.isEmpty())
            assertTrue(reconnect.selected.isEmpty())
            assertNull(s.legacyLink)
            sql(
                path,
                "CREATE TRIGGER fail_detach BEFORE INSERT ON preferences WHEN NEW.name='legacy' BEGIN SELECT RAISE(ABORT, 'test'); END",
            )
            assertFails { s.clearConnection(legacy = true) }
            assertEquals("original", host.secret("legacy"))
            assertTrue(s.previousNotion.sealed)
            sql(path, "DROP TRIGGER fail_detach")
            s.clearConnection(legacy = true)
            assertFalse(s.previousNotion.sealed)
            assertNull(host.secret("legacy"))
            assertEquals("", s.store.option("legacy_recovery"))
            assertTrue(s.current.entries.isEmpty() && old.entries.isEmpty())
        }

    @Test
    fun oldEditsAndMissingPagesNeverChangeAlreadyReviewedEntries() = exercise { _, s, _ ->
        val link = LegacyLink("source", emptyMap())
        val first =
            Legacy("one", "早餐", "10", "吃饭", today(), source = link.source, edited = "before")
        val second = first.copy(page = "two", id = "legacy:two", title = "地铁", amount = "5")
        val data = LegacyPreview(link, listOf(first, second), emptyMap())
        s.includeLegacy(data, "test-key")
        val account = s.current.activeAccounts.first()
        s.apply { it.importLegacy(it.legacy, account, Direction.EXPENSE) }
        val entries = s.current.entries
        assertTrue(s.current.legacy.isEmpty())
        val edited = first.copy(amount = "999", title = "改过的旧账", edited = "after")
        s.refreshLegacy(link, data.copy(rows = listOf(edited)))
        assertEquals(entries, s.current.entries)
        assertEquals(listOf(edited), s.current.legacy)
        assertEquals(-1500L, s.current.balance(account.id))
        s.refreshLegacy(link, data.copy(rows = emptyList()))
        assertEquals(entries, s.store.load().entries)
        assertEquals(-1500L, s.current.balance(account.id))
        assertFails { s.apply { it.importLegacy(listOf(first), account, Direction.EXPENSE) } }
        s.apply { it.importLegacy(listOf(edited), account, Direction.EXPENSE) }
        assertEquals(2, s.current.entries.size)
        assertEquals(-100400L, s.current.balance(account.id))
        assertTrue(s.current.legacy.isEmpty())
    }

    @Test
    fun autoSyncUsesOnlyNewTemplateAndManualRefreshSurvivesEitherFailure() = exercise { _, s, _ ->
        val newSource = "aaaa0000-aaaa-4444-8888-111111111111"
        val oldSource = "cccc0000-aaaa-4444-8888-111111111111"
        val connection = Connection(newSource, newSource, s.current.settings.bookId)
        s.replaceBook(s.current, connection, token = "new-token")
        s.includeLegacy(
            LegacyPreview(LegacyLink(oldSource, emptyMap()), emptyList(), emptyMap()),
            "old-token",
        )
        var failed = "new-token"
        val requests = mutableListOf<String>()
        val initial = s.current
        val remote =
            initial.documents.values.map { d ->
                obj(
                    "id" to newId(),
                    "properties" to properties(initial, d.current),
                    "parent" to obj("data_source_id" to newSource),
                )
            }
        fun list(rows: List<JsonObject>) = obj("results" to JsonArray(rows), "has_more" to false)
        fun fields(spec: Map<String, String>) =
            obj(
                "properties" to
                    JsonObject(spec.mapValues { (key, type) -> obj("id" to key, "type" to type) })
            )
        val oldBill =
            obj(
                "id" to "legacy-123",
                "properties" to
                    obj(
                        "Reminder" to obj("title" to rich("退款待核对")),
                        "Amount" to obj("number" to 200),
                    ),
            )
        val engine = MockEngine { req ->
            val token = req.headers[HttpHeaders.Authorization].orEmpty().removePrefix("Bearer ")
            requests.add(token)
            if (token == failed) return@MockEngine respond("{}", HttpStatusCode.Unauthorized)
            val answer =
                when (req.url.encodedPath) {
                    "/v1/data_sources/$oldSource" ->
                        fields(mapOf("Reminder" to "title", "Amount" to "number"))
                    "/v1/data_sources/$oldSource/query" -> list(listOf(oldBill))
                    "/v1/data_sources/$newSource" -> fields(schema)
                    "/v1/data_sources/$newSource/query" -> list(remote)
                    else -> fail("unexpected write during sync")
                }
            respond(answer.toString())
        }
        HttpClient(engine).use { client ->
            suspend fun sync(full: Boolean) = s.synchronize(full) { Notion(client, it) }
            val interrupted = assertFailsWith<ConnectionError> { sync(true) }
            assertContains(interrupted.message.orEmpty(), "新版模板")
            assertEquals("legacy-123", s.current.legacy.single().page)
            assertTrue(s.current.entries.isEmpty())
            failed = "old-token"
            requests.clear()
            sync(false)
            assertEquals(listOf("new-token", "new-token"), requests)
            assertTrue(requireNotNull(s.connection).lastSync > 0)
            requests.clear()
            val warning = assertFailsWith<ConnectionError> { sync(true) }
            assertContains(warning.message.orEmpty(), "旧库")
            assertEquals(listOf("new-token", "new-token", "old-token"), requests)
            assertEquals("legacy-123", s.current.legacy.single().page)
            assertTrue(s.current.entries.isEmpty())
            assertEquals(s.current.documents, s.store.load().documents)
        }
    }
}
