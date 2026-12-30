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

private const val MAX_ARCHIVE_BYTES = 64 * 1024 * 1024

@Stable
class LedgerSession(
    val host: MobileHost,
    internal val store: Store,
    internal val notionClient: ((String) -> Notion)? = null,
) : SyncStorage {
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val http by lazy { networkClient() }
    private val lock = Mutex()
    private var persisted by mutableStateOf<Book?>(null)
    private var sandbox by mutableStateOf<Book?>(null)
    val demo
        get() = sandbox != null

    val book
        get() = sandbox ?: persisted

    val current
        get() = requireNotNull(book)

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

    val originalMode
        get() = !demo && legacyLink?.original != null

    val originalQueue by derivedStateOf {
        val link = legacyLink
        if (originalMode && link != null) book?.originalQueue(link) else null
    }
    val incomeCorrections by derivedStateOf {
        book?.incomeCorrections(legacyLink ?: previousNotion.saved).orEmpty()
    }

    // Settings and the ledger share this count. Reuse it across selection and scroll changes.
    val syncIssues by derivedStateOf {
        val b = book ?: return@derivedStateOf 0
        b.conflictCount +
            b.documents.values.count { it.uncertainCreate } +
            (originalQueue?.syncIssues ?: 0) +
            incomeCorrections.sumOf { it.count }
    }

    val pendingSync by derivedStateOf {
        when {
            demo -> 0
            originalMode -> originalQueue?.pending ?: 0
            connection != null -> book?.unsent ?: 0
            else -> 0
        }
    }

    var previousNotion by mutableStateOf(PreviousNotion())
        private set

    private fun checkPrevious(detached: LegacyLink? = previousNotion.saved) {
        previousNotion = PreviousNotion.detect(host, legacyLink ?: detached)
    }

    var preview by mutableStateOf<Book?>(null)
    var rollbackAvailable by mutableStateOf(false)
    // Share the short form across tab changes and renderer recreation, but never across books.
    var quick by mutableStateOf(QuickCapture(this))
        private set

    var drafts = mutableStateMapOf<String, Map<String, String>>()
    var pendingReminder: String? = null
    var editedEntry by mutableStateOf<String?>(null)
    private var syncJob: Job? = null
    private var toast: Job? = null

    init {
        load()
    }

    fun load() {
        if (persisted != null) return
        failure = false
        scope.launch {
            try {
                val b = withContext(Dispatchers.Default) { store.load() }
                connection =
                    store
                        .option("connection")
                        ?.takeIf { it.isNotBlank() }
                        ?.let { format.decodeFromString<Connection>(it) }
                legacyLink =
                    store
                        .option("legacy")
                        ?.takeIf { it.isNotBlank() }
                        ?.let { format.decodeFromString<LegacyLink>(it) }
                val detached =
                    store
                        .option("legacy_recovery")
                        ?.takeIf { it.isNotBlank() }
                        ?.let {
                            runCatching { format.decodeFromString<LegacyLink>(it) }.getOrNull()
                        }
                checkPrevious(detached)
                val savedAppearance = store.option("appearance")
                appearance =
                    Appearance.entries.find { it.name == savedAppearance } ?: Appearance.SYSTEM
                mask = store.option("mask") == "true"
                reminders = store.option("reminders") == "true"
                rollbackAvailable = store.hasRollback()
                persisted = b
                host.theme(appearance.name)
                resetFilters()
                foreground()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failure = true
            }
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
        quick = QuickCapture(this)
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
            if ((connection != null || originalMode) && !busy) enqueueSync()
        }
    }

    fun openReminder(key: String) {
        if (book == null) {
            pendingReminder = key
            return
        }
        pendingReminder = null
        if (demo) return
        host.select(0)
        host.open("plans", "计划", false)
        val due = current.occurrence(key)
        if (due != null) host.open("receive/$key", "核对到账", true)
    }

    private fun updateAlerts(request: Boolean = false) {
        if (!demo) host.alerts(if (reminders) current.reminders(day) else emptyList(), request)
    }

    fun notifyUser(value: String) {
        toast?.cancel()
        message = value
        toast = scope.launch {
            delay(if (value.length <= 12) 2000L else 4800L)
            message = ""
        }
    }

    private fun preference(key: String, value: String) {
        scope.launch {
            try {
                store.setOption(key, value)
            } catch (_: Exception) {
                notifyUser("偏好未能保存，请检查设备空间")
            }
        }
    }

    fun chooseTheme(value: Appearance) {
        appearance = value
        host.theme(value.name)
        preference("appearance", value.name)
    }

    fun toggleMask() {
        mask = !mask
        preference("mask", mask.toString())
    }

    fun setAlerts(enabled: Boolean) {
        reminders = enabled
        preference("reminders", enabled.toString())
        updateAlerts(enabled)
    }

    fun alertsDenied() {
        setAlerts(false)
        notifyUser("通知权限未开启，可在系统设置中允许。计划仍会按时显示。")
    }

    fun demoMode(enable: Boolean) {
        if (busy || saving) {
            notifyUser("请等待当前操作完成")
            return
        }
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
                legacyLink?.original?.let { config ->
                    require(
                        next.activeAccounts.any { it.id == config.account && it.currency == "CNY" }
                    ) {
                        "这是原库同步接收账户，请先暂停同步再停用或更改币种"
                    }
                }
                withContext(Dispatchers.Default) { store.write(old, next) }
                persisted = next
                day = today(next.settings.zone)
                if (
                    reminders &&
                        (next.plans != old.plans ||
                            next.entries != old.entries ||
                            next.decisions != old.decisions ||
                            old.settings.zone != next.settings.zone)
                )
                    updateAlerts()
            } else sandbox = next
        }
        next
    }

    fun save(
        close: Boolean = true,
        success: String = "",
        after: () -> Unit = {},
        onError: (String) -> Unit = ::notifyUser,
        change: (Book) -> Book,
    ) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                apply(change)
                if (close) host.close()
                after()
                if (success.isNotBlank()) notifyUser(success)
                enqueueSync()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                onError(e.message ?: "请检查填写内容")
            } catch (_: Exception) {
                onError("未能写入本机，请检查内容和存储空间。已保留输入。")
            } finally {
                saving = false
            }
        }
    }

    internal fun trashReview(request: LegacyTrash, after: () -> Unit) {
        if (saving || busy || !originalMode) return
        network("正在核对 Notion 原页") {
            saving = true
            try {
                require(connection == null) { "请先核对原库连接" }
                request.run(client(originalToken()), this, requireNotNull(legacyLink))
            } finally {
                saving = false
            }
            after()
            notifyUser("已移入 Notion 回收站")
        }
    }

    internal fun enqueueSync() {
        if (demo || connection == null && !originalMode) return
        syncJob?.cancel()
        syncJob = scope.launch {
            delay(1700)
            while (busy) delay(900)
            sync()
        }
    }

    // The OS credential store is separate from Room. Never leave a new credential
    // paired with old rows if the database transaction fails.
    private suspend fun withCredential(slot: String, token: String, commit: suspend () -> Unit) {
        val before = host.secret(slot).orEmpty()
        require(token.isNotBlank()) { "请填写令牌" }
        if (before == token) {
            commit()
            return
        }
        try {
            require(host.saveSecret(slot, token)) { "系统无法安全保存令牌，本机可继续使用" }
            require(host.secret(slot) == token) { "无法验证安全存储，原连接未更改" }
            commit()
        } catch (failure: Throwable) {
            host.saveSecret(slot, before)
            throw failure
        }
    }

    internal suspend fun clearConnection(legacy: Boolean) = lock.withLock {
        require(!demo) { "请先退出示例账本" }
        val key = if (legacy) "legacy" else "ledger"
        val options =
            if (legacy) listOf(Preference("legacy", ""), Preference("legacy_recovery", ""))
            else listOf(Preference("connection", ""))
        val before = host.secret(key)
        withContext(NonCancellable) {
            try {
                require(host.saveSecret(key, "")) { "无法清除系统凭据，请重试" }
                store.write(current, current, options = options)
            } catch (error: Throwable) {
                if (before != null) host.saveSecret(key, before)
                throw error
            }
            if (legacy) {
                legacyLink = null
                checkPrevious(null)
            } else connection = null
        }
    }

    // Only the pending raw copies may change. Missing pages are never treated as
    // deletions, and reviewed entries get a new revision only through importLegacy.
    internal suspend fun refreshLegacy(expected: LegacyLink, batch: LegacyPreview) = lock.withLock {
        require(!demo && !originalMode && legacyLink == expected) { "旧库连接已变更，请重新检查" }
        val old = current
        val next = withContext(Dispatchers.Default) { old.edit(*batch.rows.toTypedArray()) }
        // Preserve an inaccessible source so a future manual retry can pick it up.
        val link = if (batch.warnings.isEmpty()) batch.link else expected
        val options =
            if (link != expected) listOf(Preference("legacy", format.encodeToString(link)))
            else emptyList()
        withContext(NonCancellable) {
            withContext(Dispatchers.Default) { store.write(old, next, options = options) }
            persisted = next
            if (link != expected) {
                legacyLink = link
                checkPrevious()
            }
        }
    }

    internal suspend fun includeLegacy(
        preview: LegacyPreview,
        token: String,
        expected: LegacyLink? = null,
    ) = lock.withLock {
        require(!demo && !originalMode && legacyLink == expected && preview.link.original == null) {
            "旧库连接已变更，请重新检查"
        }
        val old = current
        val next = withContext(Dispatchers.Default) { old.edit(*preview.rows.toTypedArray()) }
        val option = Preference("legacy", format.encodeToString(preview.link))
        withContext(NonCancellable) {
            withCredential("legacy", token) {
                withContext(Dispatchers.Default) {
                    store.write(
                        old,
                        next,
                        options = listOf(option, Preference("legacy_recovery", "")),
                    )
                }
            }
            persisted = next
            legacyLink = preview.link
            host.finishLegacyMigration(token)
            checkPrevious()
        }
    }

    /** Persist the preview, page bindings and opt-in as one transaction. Never rewrite the key. */
    internal suspend fun commitOriginal(
        expected: LegacyLink,
        next: LegacyLink,
        preview: OriginalPreview? = null,
    ) = lock.withLock {
        require(!demo && connection == null && legacyLink == expected) { "连接已变更，请重新检查" }
        require(
            if (preview != null) preview.expected === current && preview.expectedLink == expected
            else expected.original != null
        ) {
            "账本已变更，请重新预览"
        }
        val old = current
        val updated = preview?.merge?.book ?: old
        withContext(NonCancellable) {
            withContext(Dispatchers.Default) {
                store.write(
                    old,
                    updated,
                    options = listOf(Preference("legacy", format.encodeToString(next))),
                )
            }
            persisted = updated
            legacyLink = next
            checkPrevious()
            if (old !== updated) updateAlerts()
        }
    }

    suspend fun replaceBook(
        next: Book,
        link: Connection? = null,
        expected: Book = current,
        token: String? = null,
    ) = lock.withLock {
        require(!demo && expected === current) { "账本已更新，请重新预览" }
        require(link == null || !originalMode) { "请先暂停原库双向同步" }
        val old = current
        val same = old.settings.bookId == next.settings.bookId && link != null
        val options =
            withContext(Dispatchers.Default) {
                buildList {
                    if (!same) add(Preference("rollback", format.encodeToString(old.archive())))
                    if (!same)
                        legacyLink?.let {
                            add(Preference("legacy_recovery", format.encodeToString(it)))
                        }
                    if (link != null) add(Preference("connection", format.encodeToString(link)))
                }
            }
        suspend fun write() =
            withContext(Dispatchers.Default) {
                store.write(null, next, unbind = !same, options = options)
            }
        withContext(NonCancellable) {
            if (link == null) write()
            else withCredential("ledger", requireNotNull(token)) { write() }
        }
        if (!same) {
            lastError = ""
            rollbackAvailable = true
            // A book replacement disables sync. Only an explicit disconnect forgets the
            // legacy credential. Reconnecting still requires a read-only check and confirmation.
            val previous = legacyLink ?: previousNotion.saved
            legacyLink = null
            checkPrevious(previous)
        }
        connection = link
        if (link == null) host.saveSecret("ledger", "")
        persisted = next
        preview = null
        resetFilters()
        updateAlerts()
    }

    fun exportBackup() {
        if (demo) return
        val snapshot = current.archive()
        scope.launch {
            try {
                val text =
                    withContext(Dispatchers.Default) {
                        format.encodeToString(snapshot).also {
                            require(it.encodeToByteArray().size <= MAX_ARCHIVE_BYTES)
                        }
                    }
                host.saveBackup(text)
            } catch (e: CancellationException) {
                throw e
            } catch (_: IllegalArgumentException) {
                notifyUser("账本超过 64 MB，未生成无法恢复的备份")
            } catch (_: Exception) {
                notifyUser("未能导出备份，请检查可用空间")
            }
        }
    }

    fun readBackup(contents: String, fromDisk: Boolean = true) {
        if (demo || busy) return
        scope.launch {
            try {
                preview =
                    withContext(Dispatchers.Default) {
                        if (fromDisk)
                            require(
                                contents.length <= MAX_ARCHIVE_BYTES &&
                                    contents.encodeToByteArray().size <= MAX_ARCHIVE_BYTES
                            )
                        Book.from(format.decodeFromString<Archive>(contents))
                    }
                host.open("restore", "恢复预览", true)
            } catch (_: Exception) {
                notifyUser("备份无效、版本不符或超过 64 MB，原账未更改")
            }
        }
    }

    fun previous() {
        scope.launch {
            try {
                store.option("rollback")?.let { readBackup(it, fromDisk = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notifyUser("无法读取上次账本，本机数据未更改")
            }
        }
    }

    fun restore() {
        val archive = preview ?: return
        network("正在恢复本地账本", notion = false) {
            replaceBook(archive)
            host.close()
            notifyUser("已恢复到本机，重新连接后可继续同步")
        }
    }

    /**
     * Called from the Android window owner, outside the session scope. A local write can schedule a
     * delayed outbox flush, which can in turn launch a network job. Wait for those children too,
     * without needing a visible UI to publish snapshot changes.
     */
    suspend fun awaitPendingWrites() {
        while (true) {
            val jobs = scope.coroutineContext.job.children.filter { it !== toast }.toList()
            if (jobs.isEmpty()) return
            jobs.joinAll()
        }
    }

    fun close() {
        scope.cancel()
        store.close()
        http.close()
    }
}

fun Book.occurrence(key: String): Occurrence? {
    val date =
        runCatching { LocalDate.parse(key.substringAfterLast('@')) }.getOrNull() ?: return null
    if (date.year !in 1900..2200 || plans.none { it.id == key.substringBeforeLast('@') })
        return null
    return occurrences(date, true).find { it.key == key }
}
