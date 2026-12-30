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
    private open class TestHost : MobileHost {
        var writes = 0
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
            writes++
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

    private class PickerHost : TestHost(), LegacyBackupHost {
        var request: LegacyAccess? = null
        var requests = 0
        var cancellations = 0
        var fail = false

        override fun pickV1Backup(form: LegacyAccess) {
            if (fail) error("private-detail")
            request = form
            requests++
        }

        override fun cancelV1Backup(form: LegacyAccess) {
            assertSame(request, form)
            cancellations++
        }
    }

    private fun exercise(
        configure: TestHost.() -> Unit = {},
        host: TestHost = TestHost(),
        block: suspend (TestHost, LedgerSession, String) -> Unit,
    ) = runBlocking {
        val folder = createTempDirectory().toFile()
        val file = folder.resolve("test.db").absolutePath
        Dispatchers.setMain(Dispatchers.Unconfined)
        host.configure()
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

    @Test
    fun originalSyncRequiresFreshExplicitOptInAndPersistsWithTheExistingCredential() =
        exercise { host, session, _ ->
            val fixture = OriginalWorkspace(session.current)
            fixture.addRemote()
            val credential = "fixture-original-secret"
            session.includeLegacy(LegacyPreview(fixture.saved, emptyList(), emptyMap()), credential)
            val oldWrites = host.writes
            val first =
                fixture.api.previewOriginal(session.current, fixture.saved, fixture.account.id)
            val local = fixture.local(direction = Direction.INCOME)
            session.apply { it.edit(local) }
            assertFails { session.activateOriginal(first, fixture.api) }
            assertTrue(fixture.writes.isEmpty())
            assertFalse(session.originalMode)
            val next =
                fixture.api.previewOriginal(session.current, fixture.saved, fixture.account.id)
            assertEquals(1, next.queue.create.size)
            assertEquals(1, next.merge.newEntries)
            session.activateOriginal(next, fixture.api)
            assertTrue(session.originalMode)
            assertEquals(2, session.current.entries.size)
            assertEquals(1, session.originalQueue?.pending)
            assertEquals(0, fixture.detailCreates)
            session.synchronize(false) {
                assertEquals(credential, it)
                fixture.api
            }
            assertEquals(1, fixture.detailCreates)
            assertEquals(0, session.originalQueue?.pending)
            val written = format.decodeFromString<LegacyLink>(session.store.option("legacy")!!)
            assertEquals(session.legacyLink, written)
            assertTrue(requireNotNull(written.original).lastSync > 0)
            assertEquals(session.current.documents, session.store.load().documents)
            assertFalse(format.encodeToString(session.current.archive()).contains(credential))
            assertEquals(oldWrites, host.writes)
            assertFails {
                session.includeLegacy(
                    LegacyPreview(fixture.saved, emptyList(), emptyMap()),
                    "other-token",
                    written,
                )
            }
            val other = Account(name = "备用", currency = "CNY")
            assertFails { session.apply { it.edit(other, fixture.account.copy(hidden = true)) } }
            session.pauseOriginal()
            withTimeout(4000) { while (session.busy) delay(10) }
            assertFalse(session.originalMode)
            assertEquals(credential, host.secret("legacy"))
            assertNull(session.originalQueue)
            session.apply { it.edit(local.copy(note = "暂停时更改")) }
            session.synchronize(false) { fail("Automatic sync while paused") }
            val resume =
                fixture.api.previewOriginal(
                    session.current,
                    requireNotNull(session.legacyLink),
                    fixture.account.id,
                )
            assertEquals(0, resume.queue.create.size)
            assertEquals(1, resume.queue.revise.size)
            assertEquals(0, resume.missingKeys)
        }

    @Test
    fun pausedConflictRemainsReviewableOfflineAndNewEditsAreRecheckedOnResume() =
        exercise { _, session, _ ->
            val fixture = OriginalWorkspace(session.current)
            val page = fixture.addRemote()
            session.includeLegacy(LegacyPreview(fixture.saved, emptyList(), emptyMap()), "fixture")
            val plan =
                fixture.api.previewOriginal(session.current, fixture.saved, fixture.account.id)
            session.activateOriginal(plan, fixture.api)
            val row = session.current.entries.single()
            session.apply { it.edit(row.copy(minor = 700L)) }
            fixture.modify(page, obj("Amount" to obj("number" to 12)))
            session.synchronize(true) { fixture.api }
            val pending = requireNotNull(session.originalQueue).conflicts.single()
            val count = fixture.writes.size
            session.pauseOriginal()
            withTimeout(4000) { while (session.busy) delay(10) }
            val cached = session.store.load().documents.getValue(pending.id)
            assertTrue(cached.needsOriginalChoice())
            assertTrue("只更新本机" in session.originalChoiceHint(cached))
            session.apply { it.chooseOriginal(cached, true) }
            session.apply { it.edit(row.copy(minor = 800L)) }
            session.synchronize(false) { fail("Automatic write after pausing") }
            fixture.modify(page, obj("Amount" to obj("number" to 15)))
            val resume =
                fixture.api.previewOriginal(
                    session.current,
                    requireNotNull(session.legacyLink),
                    fixture.account.id,
                )
            assertEquals(1, resume.queue.conflicts.size)
            assertEquals(0, resume.queue.pending)
            assertEquals(800L, session.current.entries.single().minor)
            assertEquals(count, fixture.writes.size)
        }

    @Test
    fun failureToCommitOriginalBindingsLeavesNoActiveWriterAndCanResumeWithoutReaddingColumns() =
        exercise { host, s, path ->
            val fixture = OriginalWorkspace(s.current)
            fixture.addRemote()
            s.includeLegacy(LegacyPreview(fixture.saved, emptyList(), emptyMap()), "preserved")
            val first = fixture.api.previewOriginal(s.current, fixture.saved, fixture.account.id)
            val before = s.current
            sql(
                path,
                "CREATE TRIGGER reject_sync BEFORE INSERT ON preferences WHEN NEW.name='legacy' BEGIN SELECT RAISE(ABORT, 'test'); END",
            )
            assertFails { s.activateOriginal(first, fixture.api) }
            assertSame(before, s.current)
            assertEquals(before.documents, s.store.load().documents)
            assertFalse(s.originalMode)
            assertEquals("preserved", host.secret("legacy"))
            assertEquals(2, fixture.writes.size)
            sql(path, "DROP TRIGGER reject_sync")
            val again = fixture.api.previewOriginal(s.current, fixture.saved, fixture.account.id)
            assertEquals(0, again.missingKeys)
            s.activateOriginal(again, fixture.api)
            assertEquals(2, fixture.writes.size)
            assertTrue(s.originalMode)
        }

    private fun sql(path: String, statement: String) {
        BundledSQLiteDriver().open(path).use { db -> db.prepare(statement).use { it.step() } }
    }

    @Test
    fun v1ScanIsOptionalAndReportsPresenceOnly() {
        val offer = V1Connection("sample-key", "sample-db", week = false, month = true)
        assertTrue(offer.found && offer.usable && offer.hasToken && offer.hasDatabase)
        assertEquals(
            listOf(
                "连接令牌" to "已找到",
                "交易库" to "已找到",
                "周度总结" to "未找到",
                "月度总结" to "已找到",
            ),
            offer.status,
        )
        assertFalse(offer.toString().contains("sample"))
        assertFalse(offer.status.toString().contains("sample"))
        val empty = V1Connection(" ", "   ", week = false, month = false)
        assertFalse(empty.found || empty.usable)
        exercise { _, s, _ ->
            val form = LegacyAccess(s)
            assertFalse(form.canPickBackup)
            form.chooseBackup()
            form.receiveBackup(offer)
            assertFalse(form.readingBackup)
            assertNull(form.backupOffer)
            assertFalse(form.hasToken || form.hasDatabase)
        }
    }

    @Test
    fun v1CancellationErrorsAndLateResultsLeaveTheFormUntouched() {
        val picker = PickerHost()
        exercise(host = picker) { _, s, _ ->
            val form = LegacyAccess(s)
            form.token = "manual-input"
            form.link = "manual-dashboard"
            val offer = V1Connection("sample-key", "sample-db", true, true)
            form.chooseBackup()
            form.chooseBackup()
            assertTrue(form.readingBackup)
            assertSame(form, picker.request)
            assertEquals(1, picker.requests)
            form.receiveBackup(null)
            assertFalse(form.readingBackup)
            assertNull(form.backupOffer)
            assertTrue(form.backupError.isBlank())
            form.chooseBackup()
            form.cancelBackup()
            assertEquals(1, picker.cancellations)
            form.receiveBackup(offer)
            assertNull(form.backupOffer)
            form.chooseBackup()
            form.receiveBackup(offer)
            form.cancelBackup()
            assertEquals(1, picker.cancellations)
            form.confirmBackup()
            assertFalse(form.backupApplied)
            form.chooseBackup()
            form.receiveBackup(null, "无法读取备份")
            assertEquals("无法读取备份", form.backupError)
            picker.fail = true
            form.chooseBackup()
            assertFalse(form.readingBackup)
            assertTrue(form.backupError.isNotBlank())
            assertFalse(form.backupError.contains("private-detail"))
            assertEquals("manual-input", form.token)
            assertEquals("manual-dashboard", form.link)
            assertFalse(s.busy || s.saving)
            assertEquals(0, picker.writes)
            assertNull(s.store.option("legacy"))
            assertTrue(s.drafts.isEmpty())
        }
    }

    @Test
    fun v1ConfirmationAndUndoAreLocalAndNeverExposeImportedFields() {
        val picker = PickerHost()
        exercise(
            {
                credentials["v1"] = "device-key"
                database = "device-source"
            },
            host = picker,
        ) { host, s, _ ->
            val before = s.current
            val form = LegacyAccess(s)
            val offer = V1Connection("picked-key", "picked-db", false, false)
            form.token = "manual-key"
            form.link = "manual-dashboard"
            form.chooseBackup()
            form.receiveBackup(offer)
            assertSame(offer, form.backupOffer)
            assertContains(form.backupPreviewHint, "本次填写")
            assertFalse(form.backupPreviewHint.contains("picked"))
            assertEquals("manual-key", form.token)
            assertEquals("manual-dashboard", form.link)
            assertFalse(form.backupApplied)
            assertFalse(s.busy || s.saving)
            assertNull(s.store.option("legacy"))
            assertEquals(0, picker.writes)

            form.confirmBackup()
            assertEquals(0, picker.cancellations)
            assertTrue(form.backupApplied && form.backupHasToken && form.backupHasDatabase)
            assertNull(form.backupOffer)
            assertTrue(form.hasToken && form.hasDatabase)
            assertTrue(form.token.isEmpty() && form.link.isEmpty())
            assertFalse(form.setupHint.contains("picked"))
            form.chooseBackup()
            assertEquals(1, picker.requests)
            form.editBackupLink()
            assertFalse(form.backupHasDatabase || form.hasDatabase)
            assertTrue(form.backupHasToken && form.hasToken)
            form.link = "changed-dashboard"
            assertTrue(form.hasDatabase)
            assertEquals("changed-dashboard", form.link)
            assertTrue(form.token.isEmpty())
            assertFalse(s.busy || s.saving)
            assertTrue(s.progress.isEmpty())
            assertSame(before, s.current)
            assertTrue(s.drafts.isEmpty())
            assertNull(s.legacyLink)
            assertNull(s.store.option("legacy"))
            assertNull(s.store.option("legacy_recovery"))
            assertEquals(0, picker.writes)
            assertEquals(mapOf("v1" to "device-key"), host.credentials)
            assertFalse(host.oldKeyRemoved)
            assertEquals("device-key", LegacyAccess(s).token)
            assertEquals("device-source", LegacyAccess(s).link)

            form.undoBackup()
            assertFalse(form.backupApplied || form.backupHasToken || form.backupHasDatabase)
            assertEquals("manual-key", form.token)
            assertEquals("manual-dashboard", form.link)
            assertEquals(0, picker.writes)
            assertEquals(before.documents, s.store.load().documents)
        }
    }

    @Test
    fun v1PartialFileCanBeCompletedManuallyAndSummariesAloneCannotBeApplied() =
        exercise(host = PickerHost()) { _, s, _ ->
            val form = LegacyAccess(s)
            fun preview(key: String = "", source: String = "", week: Boolean = false) {
                form.chooseBackup()
                form.receiveBackup(V1Connection(key, source, week, false))
            }
            preview(week = true)
            assertTrue(requireNotNull(form.backupOffer).found)
            assertFalse(requireNotNull(form.backupOffer).usable)
            assertContains(form.backupPreviewHint, "总结")
            form.confirmBackup()
            assertFalse(form.backupApplied)
            form.cancelBackup()
            preview(source = "db-only")
            assertContains(form.backupPreviewHint, "手动填写令牌")
            form.confirmBackup()
            assertFalse(form.hasToken)
            assertTrue(form.hasDatabase)
            form.token = "entered-later"
            assertTrue(form.hasToken)
            assertFalse(form.backupHasToken)
            form.undoBackup()
            assertFalse(form.hasToken || form.hasDatabase)

            form.link = "dashboard"
            preview(key = "key-only")
            assertContains(form.backupPreviewHint, "保留当前交易库链接")
            form.confirmBackup()
            assertTrue(form.backupHasToken && form.hasToken)
            assertFalse(form.backupHasDatabase)
            assertEquals("dashboard", form.link)
            form.undoBackup()
            assertEquals("dashboard", form.link)
            assertFalse(form.hasToken)
            assertNull(s.store.option("legacy"))
            assertTrue(s.drafts.isEmpty())
        }

    @Test
    fun v1UndoRestoresPriorSourceChoicesAndIgnoresFilesFromAnotherBook() =
        exercise(host = PickerHost()) { host, s, _ ->
            val link =
                LegacyLink(
                    "expenses",
                    emptyMap(),
                    "支出明细",
                    Direction.EXPENSE,
                    listOf(LegacySource("income", emptyMap(), "收入明细", Direction.INCOME)),
                )
            s.includeLegacy(LegacyPreview(link, emptyList(), emptyMap()), "existing-key")
            s.replaceBook(Book.new())
            val recovery = s.store.option("legacy_recovery")
            val writes = host.writes
            val form = LegacyAccess(s)
            form.toggle("income")
            val choices = form.sources
            val offer = V1Connection("sample-key", "sample-db", false, false)
            form.chooseBackup()
            form.receiveBackup(offer)
            form.confirmBackup()
            assertTrue(form.selected.isEmpty() && form.sources.isEmpty())
            form.undoBackup()
            assertEquals(choices, form.sources)
            assertEquals(setOf("expenses"), form.selected)
            assertEquals("existing-key", form.token)
            assertEquals(writes, host.writes)
            assertEquals(recovery, s.store.option("legacy_recovery"))

            form.chooseBackup()
            s.demoMode(true)
            form.receiveBackup(offer)
            assertFalse(form.canPickBackup || form.readingBackup)
            assertNull(form.backupOffer)
            assertFalse(form.backupApplied)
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
    fun batchReviewCommitsEligibleRowsAtomicallyAndKeepsExceptionsAcrossReloads() =
        exercise { _, s, path ->
            val link = LegacyLink("expenses", emptyMap(), "支出明细", Direction.EXPENSE)
            val rows =
                List(1969) { index ->
                    val amount =
                        when (index) {
                            in 0 until 1959 -> "-1.23"
                            1968 -> "2.345"
                            else -> "0"
                        }
                    Legacy(
                        "fixture-$index",
                        "",
                        amount,
                        "日用",
                        today(),
                        source = link.source,
                        edited = "v1",
                    )
                }
            val preview = LegacyPreview(link, rows, emptyMap())
            s.includeLegacy(preview, "synthetic")
            val form = LegacyReviewForm(s)
            assertEquals(listOf("可导入 1959", "待处理 10"), form.counts)
            assertEquals("导入 1959 笔支出", form.button)
            assertEquals(1959 * 123L, form.total)
            assertEquals(1959, form.visible.size)
            assertTrue(form.canCommit)
            form.showIssues(true)
            assertNull(form.selection)
            assertEquals(10, form.visible.size)
            form.showIssues(false)
            val request = assertNotNull(form.selection)
            suspend fun submit(selection: LegacyImport) {
                form.commit(selection)
                withTimeout(15000) { while (s.saving) delay(10) }
            }
            sql(
                path,
                "CREATE TRIGGER abort_import BEFORE INSERT ON records WHEN NEW.id = 'import:fixture-800' BEGIN SELECT RAISE(ABORT, 'test'); END",
            )
            submit(request)
            assertTrue(s.current.entries.isEmpty())
            assertTrue(s.store.load().entries.isEmpty())
            assertEquals(1969, s.current.legacy.size)
            sql(path, "DROP TRIGGER abort_import")
            submit(request)
            val saved = s.store.load()
            assertEquals(1959, saved.entries.size)
            assertEquals(1959 * 123L, saved.totals(saved.entries).expense)
            assertEquals(10, saved.legacy.size)
            assertEquals(9, saved.legacy.count { it.amount == "0" })
            assertEquals(10, form.visible.size)
            assertTrue(form.showingIssues)
            assertNull(form.selection)
            assertFails { request.apply(saved) }

            val bad = form.visible.single { it.amount != "0" }
            form.select(bad)
            assertTrue(form.correctingAmount)
            assertEquals("", form.amount)
            for (value in listOf("0", "-4", "2.345")) {
                form.amount = value
                assertFalse(form.canCommit)
            }
            form.amount = "2.35"
            submit(assertNotNull(form.selection))
            assertEquals(9, form.visible.size)
            assertNull(form.single)
            assertEquals("", form.amount)
            assertEquals(235L, s.current.entries.single { it.legacyPage == bad.page }.minor)
            assertEquals(bad, s.store.load().documents[bad.id]?.effective)
            s.refreshLegacy(link, preview.copy(rows = rows.map { it.copy(edited = "linked") }))
            assertEquals(1960, s.current.entries.size)
            assertEquals(9, s.store.load().legacy.size)
            assertNull(form.selection)
        }

    @Test
    fun filtersNeverMoveAmountsOrDirectionsBetweenSources() = exercise { _, s, _ ->
        val link =
            LegacyLink(
                "out",
                emptyMap(),
                "支出",
                Direction.EXPENSE,
                listOf(LegacySource("in", emptyMap(), "收入", Direction.INCOME)),
            )
        val expense = Legacy("cost", "", "3.20", "餐饮", today(), source = "out")
        val issue = Legacy("zero", "", "0", "日用", today(), source = "out")
        val income = Legacy("pay", "", "9.99", "工资", null, source = "in")
        s.includeLegacy(
            LegacyPreview(link, listOf(expense, issue, income), emptyMap()),
            "synthetic",
        )
        val form = LegacyReviewForm(s)
        form.selectSource("out")
        form.selectTag("餐饮")
        assertEquals(listOf(expense), form.visible)
        assertTrue(form.batch.issues.isEmpty())
        form.selectDirection("支出")
        form.selectSource("in")
        assertEquals("", form.tag)
        assertEquals(Direction.INCOME, form.direction)
        assertEquals(listOf(income), form.visible)
        form.select(income)
        assertNull(form.selection)
        form.date = today().toString()
        form.commit(assertNotNull(form.selection))
        withTimeout(8000) { while (s.saving) delay(10) }
        assertEquals(Direction.INCOME, s.current.entries.single().direction)
        assertEquals("out", form.source?.source)
        assertEquals(Direction.EXPENSE, form.direction)
        assertEquals(listOf(expense), form.batch.ready)
        assertEquals(listOf(issue), form.batch.issues)
    }

    @Test
    fun signedReviewAndStoredCorrectionsUseTheSameAmountsAndMaskBothPreviews() =
        exercise { _, s, _ ->
            val link = LegacyLink("income", emptyMap(), suggested = Direction.INCOME)
            val credit =
                Legacy("pay", "工资", "200", "工资", today(), source = link.source, edited = "v1")
            val debit =
                Legacy("fee", "费用", "-3.45", "其他", today(), source = link.source, edited = "v1")
            val old = Legacy("old", "年费", "-12", "其他", today(), source = link.source, edited = "v1")
            s.includeLegacy(LegacyPreview(link, listOf(credit, debit, old), emptyMap()), "fixture")
            val account = s.current.accounts.single()
            s.apply {
                it.edit(
                    Entry(
                        "import:old",
                        Direction.INCOME,
                        today(),
                        account.id,
                        1200,
                        "其他",
                        "保留",
                        legacyPage = old.page,
                        legacyRevision = old.edited,
                    )
                )
            }
            val form = LegacyReviewForm(s)
            assertEquals("导入 2 笔收支", form.button)
            assertEquals(listOf("收入 · 1 笔" to "200.00 CNY", "支出 · 1 笔" to "3.45 CNY"), form.summary)
            val correction = s.incomeCorrections.single()
            assertEquals(1, s.syncIssues)
            s.toggleMask()
            assertTrue(form.summary.all { it.second == "••••" })
            assertEquals("••••", form.price(debit))
            assertFalse(correction.confirmation(s.mask).contains("12"))
            form.select(debit)
            assertEquals(Direction.EXPENSE, form.postingDirection)
            assertEquals("确认这笔支出", form.button)
            assertEquals("支出", form.selection?.label)
            form.select(null)
            s.toggleMask()
            assertEquals("12.00 CNY", correction.amountText(s.mask))
            s.correctIncome(correction)
            withTimeout(5000) { while (s.saving) delay(10) }
            assertEquals(-1200L, s.current.balance(account.id))
            assertEquals(0, s.syncIssues)
            s.apply(assertNotNull(form.selection)::apply)
            val restored = s.store.load()
            assertEquals(s.current.documents, restored.documents)
            assertEquals(18455L, restored.balance(account.id))
            assertEquals("保留", (restored.documents["import:old"]?.effective as Entry).note)
            assertTrue(restored.incomeCorrections(link).isEmpty())
            assertTrue(restored.legacy.isEmpty())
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
