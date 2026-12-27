package accounting

import accounting.storage.*
import android.content.Context
import androidx.room.Room

fun androidStore(context: Context, name: String = "ledger-v2.db"): Store =
    openDatabase(Room.databaseBuilder<LedgerDatabase>(context.applicationContext, name))
