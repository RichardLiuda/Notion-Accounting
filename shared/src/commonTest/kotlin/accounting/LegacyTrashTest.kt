package accounting

import accounting.model.*
import accounting.sync.*
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*

class LegacyTrashTest {
    private fun OriginalWorkspace.request(id: String): LegacyTrash {
        val row = book.legacy.single { it.page == id }
        val table = active!!.sources.single { it.source == row.source }
        return LegacyTrash(row, table, book.settings.bookId)
    }

    @Test
    fun oneInvalidRowMovesToTrashAndNotionRestoreMakesItReviewableAgain() = runTest {
        with(OriginalWorkspace()) {
            val id = addRemote(amount = "0")
            val other = addRemote(incomes, amount = "0.003")
            addRemote()
            activate(preview())
            val posted = book.entries
            val original = props(id)
            writes.clear()
            request(id).run(api, this, active!!)
            assertEquals(listOf("pages/$id" to obj("in_trash" to true)), writes)
            assertEquals(original, props(id))
            assertEquals(listOf(other), book.legacy.map { it.page })
            reboot()
            sync(true)
            assertEquals(posted, book.entries)
            assertEquals(listOf(other), book.legacy.map { it.page })
            modify(id)
            sync(true)
            assertEquals(setOf(id, other), book.legacy.map { it.page }.toSet())
            assertEquals(posted, book.entries)
        }
    }

    @Test
    fun staleMissingMovedOrReadOnlyRowsNeverIssueADelete() = runTest {
        with(OriginalWorkspace()) {
            val id = addRemote(incomes, amount = "0")
            activate(preview())
            val request = request(id)
            val before = book
            val page = rows.getValue(id)
            writes.clear()
            assertFailsWith<IllegalArgumentException> { request.run(api, this, saved) }
            assertFailsWith<IllegalArgumentException> {
                request.run(api, this, active!!.copy(additional = emptyList()))
            }
            assertTrue(writes.isEmpty())
            denied = id
            assertFailsWith<IllegalArgumentException> { request.run(api, this, active!!) }
            denied = null
            rows[id] =
                JsonObject(page + ("last_edited_time" to JsonPrimitive("2026-02-01T00:00:00Z")))
            assertFailsWith<IllegalArgumentException> { request.run(api, this, active!!) }
            modify(id, obj("Amount" to obj("number" to 35)))
            assertFailsWith<IllegalArgumentException> { request.run(api, this, active!!) }
            rows[id] = JsonObject(page + ("parent" to obj("data_source_id" to expenses)))
            assertFailsWith<IllegalArgumentException> { request.run(api, this, active!!) }
            assertSame(before, book)
            assertTrue(writes.isEmpty())
        }
    }

    @Test
    fun changedLocalRecordOrAnExistingImportIsProtectedEvenDuringRead() = runTest {
        with(OriginalWorkspace()) {
            val id = addRemote(amount = "0")
            activate(preview())
            val request = request(id)
            val row = book.legacy.single()
            writes.clear()
            beforeRead = {
                beforeRead = null
                book = book.edit(row.copy(title = "已修改"))
            }
            assertFailsWith<IllegalArgumentException> { request.run(api, this, active!!) }
            val entry = local().copy(legacyPage = id, legacyRevision = "old")
            book = book.edit(row, entry)
            assertEquals(row, book.legacy.single())
            assertFailsWith<IllegalArgumentException> { request.run(api, this, active!!) }
            assertTrue(writes.isEmpty())
            assertEquals(entry, book.entries.single())
        }
    }

    @Test
    fun throttledReviewNeedsFreshConfirmationWithoutAnAutomaticRetry() = runTest {
        with(OriginalWorkspace()) {
            val id = addRemote(incomes, amount = "0.123")
            activate(preview())
            writes.clear()
            limitPatch = true
            val error = assertFailsWith<ConnectionError> { request(id).run(api, this, active!!) }
            assertEquals(429, error.code)
            assertEquals(1, writes.size)
            assertEquals("false", rows.getValue(id).str("in_trash"))
            assertEquals(id, book.legacy.single().page)
            limitPatch = false
            modify(id, removed = true)
            request(id).run(api, this, active!!)
            assertTrue(book.legacy.isEmpty())
            assertEquals(1, writes.size)
        }
    }

    @Test
    fun lostResponseKeepsLocalRowAndManualRetryDoesNotTrashTwice() = runTest {
        with(OriginalWorkspace()) {
            val id = addRemote(amount = "0")
            activate(preview())
            writes.clear()
            losePatch = true
            assertFailsWith<ConnectionError> { request(id).run(api, this, active!!) }
            reboot()
            assertEquals(id, book.legacy.single().page)
            assertEquals("true", rows.getValue(id).str("in_trash"))
            request(id).run(api, this, active!!)
            assertTrue(book.legacy.isEmpty())
            assertTrue(book.entries.isEmpty())
            assertEquals(1, writes.size)
        }
    }
}
