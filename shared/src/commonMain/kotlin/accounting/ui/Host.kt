package accounting.ui

import accounting.model.*
import kotlin.time.Clock
import kotlinx.datetime.*

/** Native shells own sheets, system back, secure credentials, notifications and file pickers. */
interface MobileHost {
    fun open(route: String, title: String, modal: Boolean)

    fun close()

    fun select(tab: Int)

    fun theme(value: String)

    fun openNotionConnections()

    fun previousDatabase(): String?

    fun previousSummary(weekly: Boolean): Boolean

    fun secret(slot: String): String?

    fun saveSecret(slot: String, value: String): Boolean

    fun finishLegacyMigration(token: String)

    fun saveBackup(contents: String)

    fun chooseBackup()

    fun alerts(values: List<Reminder>, requestPermission: Boolean)
}

data class Reminder(val key: String, val epochSeconds: Long)

fun Book.reminders(from: LocalDate, epoch: Long = Clock.System.now().epochSeconds): List<Reminder> {
    val zone = TimeZone.of(settings.zone)
    return occurrences(from.monthShift(14))
        .asSequence()
        .filter { it.plan.reminder && !it.completed && it.due >= from }
        .map {
            Reminder(it.key, it.due.atTime(it.plan.reminderHour, 0).toInstant(zone).epochSeconds)
        }
        .filter { it.epochSeconds > epoch }
        .sortedBy { it.epochSeconds }
        .take(48)
        .toList()
}

object Pages {
    const val QUICK = "quick"
    const val SETTINGS = "settings"
    const val BOOK = "book"
    const val ACCOUNTS = "accounts"
    const val PLANS = "plans"
    const val REPORT = "report"
    val roots = listOf(QUICK, REPORT, BOOK, SETTINGS)
    val titles = listOf("添加", "统计", "记录", "设置")
}
