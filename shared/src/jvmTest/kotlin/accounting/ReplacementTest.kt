package accounting

import accounting.model.*
import accounting.storage.*
import accounting.sync.*
import accounting.ui.*
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlin.io.path.createTempDirectory
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*

/** The host and all files are disposable. No network connection or platform credential is used. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReplacementTest {
    private class TestHost : MobileHost {
        val credentials = mutableMapOf<String, String>()
        val loaded = CompletableDeferred<Unit>()
        var oldKeyRemoved = false

        override fun theme(value: String) {
            loaded.complete(Unit)
        }

        override fun secret(slot: String) = credentials[slot]

        override fun saveSecret(slot: String, value: String): Boolean {
            if (value.isEmpty()) credentials.remove(slot) else credentials[slot] = value
            return true
        }

        override fun finishLegacyMigration(token: String) {
            oldKeyRemoved = true
        }

        override fun open(route: String, title: String, modal: Boolean) = Unit

        override fun close() = Unit

        override fun select(tab: Int) = Unit

        override fun previousDatabase(): String? = null

        override fun saveBackup(contents: String) = Unit

        override fun chooseBackup() = Unit

        override fun alerts(values: List<Reminder>, requestPermission: Boolean) = Unit
    }

    private fun exercise(block: suspend (TestHost, LedgerSession, String) -> Unit) = runBlocking {
        val folder = createTempDirectory().toFile()
        val file = folder.resolve("test.db").absolutePath
        Dispatchers.setMain(Dispatchers.Unconfined)
        val host = TestHost()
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
}
