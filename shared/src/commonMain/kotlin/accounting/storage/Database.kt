package accounting.storage

import accounting.model.*
import androidx.room.*
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.serialization.encodeToString

@Entity(tableName = "records") data class SavedRecord(@PrimaryKey val id: String, val body: String)

@Entity(tableName = "preferences")
data class Preference(@PrimaryKey val name: String, val value: String)

@Dao
abstract class RecordDao {
    @Query("SELECT * FROM records ORDER BY id") abstract suspend fun all(): List<SavedRecord>

    @Query("SELECT value FROM preferences WHERE name = :key")
    abstract suspend fun read(key: String): String?

    @Query("SELECT EXISTS(SELECT 1 FROM preferences WHERE name = 'rollback' AND length(value) > 0)")
    abstract suspend fun hasRollback(): Boolean

    @Upsert abstract suspend fun set(row: Preference)

    @Upsert protected abstract suspend fun upsert(rows: List<SavedRecord>)

    @Query("DELETE FROM records") protected abstract suspend fun clearRecords()

    @Query("DELETE FROM preferences WHERE name IN ('connection', 'legacy')")
    protected abstract suspend fun disconnect()

    @Transaction
    open suspend fun commit(
        rows: List<SavedRecord>,
        replace: Boolean,
        unbind: Boolean,
        options: List<Preference>,
    ) {
        if (replace) clearRecords()
        if (unbind) disconnect()
        upsert(rows)
        for (option in options) set(option)
    }
}

@Database(entities = [SavedRecord::class, Preference::class], version = 1)
@ConstructedBy(LedgerConstructor::class)
abstract class LedgerDatabase : RoomDatabase() {
    abstract fun records(): RecordDao
}

@Suppress("NO_ACTUAL_FOR_EXPECT")
expect object LedgerConstructor : RoomDatabaseConstructor<LedgerDatabase> {
    override fun initialize(): LedgerDatabase
}

fun openDatabase(builder: RoomDatabase.Builder<LedgerDatabase>): Store =
    Store(builder.setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build())

class Store(private val database: LedgerDatabase) {
    private val dao = database.records()

    suspend fun load(): Book {
        val rows = dao.all()
        if (rows.isEmpty()) {
            val seed = Book.new()
            write(null, seed)
            return seed
        }
        return Book(rows.associate { it.id to format.decodeFromString<Document>(it.body) })
            .validated()
    }

    suspend fun write(
        old: Book?,
        next: Book,
        unbind: Boolean = false,
        options: List<Preference> = emptyList(),
    ) {
        val replace = old == null || !next.documents.keys.containsAll(old.documents.keys)
        val rows =
            next.documents.values
                .filter { replace || old.documents[it.id] != it }
                .map { SavedRecord(it.id, format.encodeToString(it)) }
        dao.commit(rows, replace, unbind, options)
    }

    suspend fun hasRollback() = dao.hasRollback()

    suspend fun option(key: String) = dao.read(key)

    suspend fun setOption(key: String, value: String) = dao.set(Preference(key, value))

    fun close() = database.close()
}
