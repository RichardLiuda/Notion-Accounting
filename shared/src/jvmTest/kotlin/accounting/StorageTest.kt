package accounting

import accounting.model.*
import accounting.storage.*
import androidx.room.Room
import kotlin.io.path.createTempDirectory
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate

class StorageTest {
    @Test
    fun restartReadsTheCommittedState() = runTest {
        val dir = createTempDirectory().toFile()
        val file = dir.resolve("account.db")
        fun db() = openDatabase(Room.databaseBuilder<LedgerDatabase>(file.absolutePath))
        try {
            val first = db()
            val old = first.load()
            val example = exampleBook(LocalDate(2026, 12, 12))
            first.write(old, example)
            first.setOption("appearance", "dark")
            first.close()
            val second = db()
            assertEquals("dark", second.option("appearance"))
            assertEquals(example.documents, second.load().documents)
            second.close()
        } finally {
            dir.deleteRecursively()
        }
    }
}
