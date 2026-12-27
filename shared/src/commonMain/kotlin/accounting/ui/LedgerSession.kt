package accounting.ui

import accounting.model.*
import accounting.storage.*
import accounting.sync.*
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.*
import kotlinx.serialization.encodeToString

@Stable
class LedgerSession(val host: MobileHost, internal val store: Store) : SyncStorage {
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val http by lazy { networkClient() }
    private val lock = Mutex()
    private var persisted by mutableStateOf<Book?>(null)
    private var sandbox by mutableStateOf<Book?>(null)
    val demo get() = sandbox != null
    val book get() = sandbox ?: persisted
    val current get() = requireNotNull(book)
    var failure by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
    var saving by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        internal set
    var progress by mutableStateOf("")
        internal set
    var lastError by mutableStateOf("")
        internal set
    var appearance by mutableStateOf(Appearance.SYSTEM)
        private set
    var mask by mutableStateOf(false)
        private set
    var reminders by mutableStateOf(false)
        private set
    var day by mutableStateOf(today())
        private set
    var month by mutableStateOf(day.monthStart())
    var search by mutableStateOf(Search())
    var reportDate by mutableStateOf(day)
    var range by mutableStateOf(Range.MONTH)
    var customSpan by mutableStateOf<Span?>(null)
    var incomeChart by mutableStateOf(false)
    var connection by mutableStateOf<Connection?>(null)
        internal set
    var legacyLink by mutableStateOf<LegacyLink?>(null)
        internal set
    var preview by mutableStateOf<Book?>(null)
    var rollbackAvailable by mutableStateOf(false)
    var drafts = mutableStateMapOf<String,Map<String,String>>()
    var pendingReminder: String? = null
    var editedEntry by mutableStateOf<String?>(null)
    private var syncJob: Job? = null
    private var toast: Job? = null

    init { load() }

    fun load() {
        if (persisted != null) return
        failure = false
        scope.launch {
            try {
                val b = withContext(Dispatchers.Default) { store.load() }
                connection = store.option("connection")?.takeIf { it.isNotBlank() }?.let { format.decodeFromString<Connection>(it) }
                legacyLink = store.option("legacy")?.takeIf { it.isNotBlank() }?.let { format.decodeFromString<LegacyLink>(it) }
                val savedAppearance = store.option("appearance")
                appearance = Appearance.entries.find { it.name == savedAppearance } ?: Appearance.SYSTEM
                mask = store.option("mask") == "true"
                reminders = store.option("reminders") == "true"
                rollbackAvailable = !store.option("rollback").isNullOrEmpty()
                persisted = b
                host.theme(appearance.name)
                resetFilters()
                foreground()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failure = true }
        }
    }

    private fun resetFilters() {
        day = today(current.settings.zone)
        month = day.monthStart()
        search = Search()
        reportDate = day
        range = Range.MONTH
        customSpan = null
        editedEntry = null
        drafts.clear()
    }

    fun foreground() {
        val b = book ?: return
        val actual = today(b.settings.zone)
        if (month == day.monthStart()) month = actual.monthStart()
        if (reportDate == day) reportDate = actual
        day = actual
        pendingReminder?.let { openReminder(it) }
        if (!demo) {
            updateAlerts()
            if ((connection != null || legacyLink != null) && !busy) enqueueSync()
        }
    }

    fun openReminder(key: String) {
        if (book == null) { pendingReminder = key; return }
        pendingReminder = null
        if (demo) return
        host.select(2)
        val due = current.occurrence(key)
        if (due != null) host.open("receive/$key","核对到账",true)
    }

    private fun updateAlerts(request: Boolean = false) {
        if (!demo) host.alerts(if (reminders) current.reminders(day) else emptyList(),request)
    }

    fun notifyUser(value: String) {
        toast?.cancel()
        message = value
        toast = scope.launch { delay(if (value.length<=12) 2000L else 4800L); message = "" }
    }

    private fun preference(key: String, value: String) {
        scope.launch {
            try { store.setOption(key,value) }
            catch (_: Exception) { notifyUser("偏好未能保存，请检查设备空间") }
        }
    }
    fun chooseTheme(value: Appearance) {
        appearance = value
        host.theme(value.name)
        preference("appearance",value.name)
    }
    fun toggleMask() { mask = !mask; preference("mask",mask.toString()) }
    fun setAlerts(enabled: Boolean) {
        reminders = enabled
        preference("reminders",enabled.toString())
        updateAlerts(enabled)
    }
    fun alertsDenied() {
        setAlerts(false)
        notifyUser("通知权限未开启，可在系统设置中允许。计划仍会按时显示。")
    }

    fun demoMode(enable: Boolean) {
        if (busy || saving) { notifyUser("请等待当前操作完成"); return }
        sandbox = if (enable) exampleBook(today()) else null
        resetFilters()
        host.select(0)
    }

    override suspend fun apply(change: (Book) -> Book): Book = lock.withLock {
        val old = current
        val sandboxMode = demo
        val next = withContext(Dispatchers.Default) { change(old) }
        if (old !== next) {
            if (!sandboxMode) {
                withContext(Dispatchers.Default) { store.write(old,next) }
                persisted = next
                day = today(next.settings.zone)
                if (reminders && (next.plans != old.plans || next.entries != old.entries ||
                    next.decisions != old.decisions || old.settings.zone != next.settings.zone)) updateAlerts()
            } else sandbox = next
        }
        next
    }

    fun save(close: Boolean = true, success: String = "", after: () -> Unit = {}, change: (Book) -> Book) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                apply(change)
                if (close) host.close()
                after()
                if (success.isNotBlank()) notifyUser(success)
                enqueueSync()
            } catch (e: CancellationException) { throw e }
            catch (e: IllegalArgumentException) { notifyUser(e.message ?: "请检查填写内容") }
            catch (_: Exception) { notifyUser("未能写入本机，请检查内容和存储空间。已保留输入。") }
            finally { saving = false }
        }
    }

    internal fun enqueueSync() {
        if (demo || connection == null && legacyLink == null) return
        syncJob?.cancel()
        syncJob = scope.launch {
            delay(1700)
            while (busy) delay(900)
            sync()
        }
    }

    internal suspend fun replaceBook(next: Book, link: Connection? = null) = lock.withLock {
        require(!demo)
        val old = current
        val same = old.settings.bookId == next.settings.bookId && link != null
        val options = buildList {
            if (!same) add(Preference("rollback",format.encodeToString(old.archive())))
            if (link != null) add(Preference("connection",format.encodeToString(link)))
        }
        withContext(Dispatchers.Default) { store.write(null,next,unbind = !same,options = options) }
        if (!same) {
            rollbackAvailable = true
            legacyLink = null
            host.saveSecret("legacy","")
        }
        connection = link
        if (link == null) host.saveSecret("ledger","")
        persisted = next
        preview = null
        resetFilters()
        updateAlerts()
    }

    fun exportBackup() {
        if (demo) return
        val snapshot = current.archive()
        scope.launch {
            val text = withContext(Dispatchers.Default) { format.encodeToString(snapshot) }
            host.saveBackup(text)
        }
    }

    fun readBackup(contents: String) {
        if (demo || busy) return
        scope.launch {
            try {
                preview = withContext(Dispatchers.Default) {
                    require(contents.length <= 64*1024*1024)
                    Book.from(format.decodeFromString<Archive>(contents))
                }
                host.open("restore","恢复预览",true)
            } catch (_: Exception) { notifyUser("备份无效、版本不符或超过 64 MB，原账未更改") }
        }
    }

    fun previous() { scope.launch { store.option("rollback")?.let { readBackup(it) } } }
    fun restore() {
        val archive = preview ?: return
        network("正在恢复本地账本") {
            replaceBook(archive)
            host.close()
            notifyUser("已恢复到本机，重新连接后可继续同步")
        }
    }

    fun close() { scope.cancel(); store.close(); http.close() }
}

fun Book.occurrence(key: String): Occurrence? {
    val date = runCatching { LocalDate.parse(key.substringAfterLast('@')) }.getOrNull() ?: return null
    if (date.year !in 1900..2200 || plans.none { it.id == key.substringBeforeLast('@') }) return null
    return occurrences(date,true).find { it.key == key }
}
