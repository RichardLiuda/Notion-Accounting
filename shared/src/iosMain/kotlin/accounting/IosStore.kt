package accounting

import accounting.storage.*
import androidx.room.Room

fun iosStore(path: String) = openDatabase(Room.databaseBuilder<LedgerDatabase>(name = path))
