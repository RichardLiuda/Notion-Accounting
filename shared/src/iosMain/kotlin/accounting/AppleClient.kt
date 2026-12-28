package accounting

import accounting.model.Money
import accounting.ui.*
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.window.ComposeUIViewController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import platform.UIKit.UIViewController

/**
 * Expose the same draft to SwiftUI as to the shared editor. Never copy credentials into UI state.
 */
class AppleQuickState internal constructor(session: LedgerSession, val due: Int) {
    val capture = session.quick.takeIf { session.book != null }
    val accounts = session.book?.activeAccounts.orEmpty()
    val base = session.book?.settings?.base.orEmpty()
    val zero
        get() = capture?.let { Money.text(0L, it.account.currency) }.orEmpty()

    val demo = session.demo
    val failed = session.failure
    val saving = session.saving
    val message = session.message
    val reconnect =
        session.legacyLink == null && session.connection == null && session.previousNotion.found
    val legacyCount = session.book?.legacy?.size ?: 0
}

/** A single Room-backed session across the independent SwiftUI navigation stacks. */
class AppleClient(host: MobileHost, path: String) {
    private val session = LedgerSession(host, iosStore(path))

    private var observer: Job? = null

    fun observeQuick(update: (AppleQuickState) -> Unit) {
        observer?.cancel()
        observer =
            session.scope.launch(Dispatchers.Main) {
                // First launch may have no Compose controller yet. Drain snapshot writes on the
                // next
                // main-loop turn, never recursively from inside a SwiftUI binding or a Room
                // callback.
                val writes = Channel<Unit>(Channel.CONFLATED)
                val registration = Snapshot.registerGlobalWriteObserver { writes.trySend(Unit) }
                val pump = launch { for (ignored in writes) Snapshot.sendApplyNotifications() }
                val due = derivedStateOf {
                    val book = session.book ?: return@derivedStateOf 0
                    val day = session.day
                    book.occurrences(day).count { !it.completed && it.due <= day } +
                        book.entries.count { it.pending && it.date <= day }
                }
                try {
                    snapshotFlow { AppleQuickState(session, due.value) }.collect { update(it) }
                } finally {
                    registration.dispose()
                    writes.close()
                    pump.cancel()
                }
            }
    }

    fun stopObservingQuick() {
        observer?.cancel()
        observer = null
    }

    fun retryLoad() = session.load()

    fun exitExample() = session.demoMode(false)

    fun controller(route: String, reduced: Boolean): UIViewController = ComposeUIViewController {
        LedgerTheme(session, android = false, reduced = reduced) { LedgerContent(route) }
    }

    fun foreground() = session.foreground()

    fun openReminder(key: String) = session.openReminder(key)

    fun denied() = session.alertsDenied()

    fun backup(contents: String) = session.readBackup(contents)

    fun feedback(message: String) = session.notifyUser(message)
}
