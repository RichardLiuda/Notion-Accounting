package accounting

import accounting.storage.*
import android.content.Context
import androidx.room.Room

fun androidStore(context: Context): Store =
    openDatabase(Room.databaseBuilder<LedgerDatabase>(context.applicationContext, "ledger-v2.db"))
