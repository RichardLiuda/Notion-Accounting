package accounting.model

import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.*
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val format = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

fun newId() = Uuid.random().toString()

fun now() = Clock.System.now().toEpochMilliseconds()

fun today(zone: String = TimeZone.currentSystemDefault().id) =
    Clock.System.now().toLocalDateTime(TimeZone.of(zone)).date

fun LocalDate.monthStart() = LocalDate(year, month, 1)

fun LocalDate.monthEnd() = monthStart().plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY)

fun LocalDate.shift(days: Int) = plus(days, DateTimeUnit.DAY)

fun LocalDate.monthShift(months: Int) = plus(months, DateTimeUnit.MONTH)

fun LocalDate.chineseDay() = "${month.number}月${day}日"

@Serializable
enum class Direction(val label: String) {
    EXPENSE("支出"),
    INCOME("收入"),
    TRANSFER("转账"),
    REFUND("退款"),
}

@Serializable
enum class Frequency(val label: String) {
    WEEKLY("每周"),
    FORTNIGHT("每两周"),
    MONTHLY("每月"),
    LAST_DAY("每月最后一天"),
    YEARLY("每年"),
}

@Serializable
enum class Resolution {
    DEFER,
    SKIP,
    SETTLE,
}

@Serializable
enum class Appearance(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色"),
}

val expenses = listOf("吃饭", "交通", "日用", "娱乐", "零食", "数码", "学习", "旅行", "谷子", "医疗", "住房", "其他")
val incomes = listOf("工资", "奖金", "兼职", "利息", "投资收益", "礼金", "其他")

@Serializable
sealed interface Item {
    val id: String
}

@Serializable
@SerialName("book")
data class Settings(
    override val id: String = "settings",
    val bookId: String = newId(),
    val base: String = "CNY",
    val zone: String = TimeZone.currentSystemDefault().id,
    val expenseTags: List<String> = expenses,
    val incomeTags: List<String> = incomes,
    val weekStartsMonday: Boolean = true,
) : Item

@Serializable
@SerialName("account")
data class Account(
    override val id: String = newId(),
    val name: String,
    val currency: String,
    val opening: Long = 0,
    val since: LocalDate? = null,
    val hidden: Boolean = false,
) : Item {
    val label: String
        get() = "$name · $currency"
}

@Serializable data class Quote(val rate: Long, val date: LocalDate, val source: String = "手动")

@Serializable
@SerialName("rate")
data class Rate(
    val currency: String,
    val base: String,
    val quote: Quote,
    override val id: String = "rate:$currency:$base:${quote.date}",
) : Item

@Serializable
@SerialName("entry")
data class Entry(
    override val id: String = newId(),
    val direction: Direction,
    val date: LocalDate,
    val account: String,
    val minor: Long,
    val category: String,
    val note: String = "",
    val quote: Quote? = null,
    val pending: Boolean = false,
    val destination: String? = null,
    val received: Long = 0,
    val fee: Long = 0,
    val feeAccount: String? = null,
    val feeQuote: Quote? = null,
    val originalCurrency: String? = null,
    val originalMinor: Long = 0,
    val refundOf: String? = null,
    val occurrence: String? = null,
    val appliedMinor: Long = 0,
    val installment: Int? = null,
    val legacyPage: String? = null,
    val legacyRevision: String? = null,
    val sentQuote: Quote? = null,
    val receivedQuote: Quote? = null,
) : Item {
    val incoming
        get() = direction == Direction.INCOME || direction == Direction.REFUND

    val signed
        get() = if (incoming) minor else -minor

    val transfer
        get() = direction == Direction.TRANSFER
}

@Serializable
@SerialName("schedule")
data class Plan(
    override val id: String = newId(),
    val title: String,
    val start: LocalDate,
    val frequency: Frequency,
    val minor: Long,
    val currency: String,
    val account: String,
    val category: String = "工资",
    val end: LocalDate? = null,
    val paused: Boolean = false,
    val reminder: Boolean = true,
    val reminderHour: Int = 9,
) : Item

@Serializable
@SerialName("decision")
data class Decision(
    val occurrence: String,
    val action: Resolution,
    val until: LocalDate? = null,
    override val id: String = "decision:$occurrence",
) : Item

/** A legacy page stays outside the totals until its ambiguous fields are reviewed. */
@Serializable
@SerialName("legacy")
data class Legacy(
    val page: String,
    val title: String,
    val amount: String,
    val tag: String,
    val day: LocalDate?,
    val description: String = "",
    val source: String = "",
    val edited: String = "",
    override val id: String = "legacy:$page",
) : Item

@Serializable
data class Version(
    val item: Item,
    val removed: Boolean = false,
    val changed: Long = now(),
    val operation: String = newId(),
    val superseded: Set<String> = emptySet(),
)

@Serializable
data class Document(
    val current: Version,
    val page: String? = null,
    val synced: Version? = null,
    val remote: Version? = null,
    val remotePage: String? = null,
    val uncertainCreate: Boolean = false,
    @SerialName("detailSync") val original: OriginalState? = null,
) {
    val id
        get() = current.item.id

    val dirty
        get() = current != synced

    val effective: Item?
        get() = (if (remote != null) synced else current)?.takeUnless { it.removed }?.item
}
