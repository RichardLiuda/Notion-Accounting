package accounting

import accounting.ui.*
import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

/** A single Room-backed session across the independent SwiftUI navigation stacks. */
class AppleClient(host: MobileHost, path: String) {
    private val session = LedgerSession(host, iosStore(path))

    fun controller(route: String, reduced: Boolean): UIViewController = ComposeUIViewController {
        LedgerTheme(session, android = false, reduced = reduced) { LedgerContent(route) }
    }

    fun foreground() = session.foreground()

    fun openReminder(key: String) = session.openReminder(key)

    fun denied() = session.alertsDenied()

    fun backup(contents: String) = session.readBackup(contents)

    fun feedback(message: String) = session.notifyUser(message)
}
