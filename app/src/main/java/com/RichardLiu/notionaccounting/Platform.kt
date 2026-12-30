package com.RichardLiu.notionaccounting

import accounting.androidStore
import accounting.model.Money
import accounting.storage.Store
import accounting.ui.*
import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.*
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.security.KeyStore
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

internal class CredentialStore
private constructor(
    context: Context,
    file: String,
    private val alias: String,
) {
    constructor(context: Context) : this(context, "notion-v2-sealed", "notion-ledger-v2-key")

    companion object {
        fun forTile(context: Context) =
            CredentialStore(context, "quick-entry-sealed", "quick-entry-draft-key")
    }

    private val pref = context.getSharedPreferences(file, Context.MODE_PRIVATE)

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let {
            return it
        }
        check(create)
        val builder =
            KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(builder.build()) }
            .generateKey()
    }

    fun save(name: String, value: String): Boolean = runCatching {
        if (value.isEmpty()) return pref.edit().remove(name).commit()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        cipher.updateAAD(name.toByteArray())
        val bytes = cipher.iv + cipher.doFinal(value.toByteArray())
        pref.edit().putString(name, Base64.encodeToString(bytes, Base64.NO_WRAP)).commit()
    }
        .getOrDefault(false)

    fun get(name: String): String? = runCatching {
        val bytes = Base64.decode(pref.getString(name, null) ?: return null, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(name.toByteArray())
        cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
    }
        .getOrNull()
}

internal data class Destination(val route: String, val title: String)

internal open class MobileModel(
    application: Application,
    store: Store,
    private val display: SharedPreferences? = null,
    notionClient: ((String) -> accounting.sync.Notion)? = null,
) : AndroidViewModel(application), MobileHost, LegacyBackupHost {
    constructor(
        application: Application
    ) : this(
        application,
        androidStore(application),
        application.getSharedPreferences("notion-display", Context.MODE_PRIVATE),
    )

    private val context: Application
        get() = getApplication()

    private val credentials = CredentialStore(context)
    // Display settings belong to this installation, never to a synced book or its backup.
    private var prefersGlass by mutableStateOf(display?.getBoolean("glass", true) ?: true)
    var glassUnavailable by mutableStateOf(false)
        private set

    val useGlass: Boolean
        get() = prefersGlass && !glassUnavailable

    var rendererChange: (() -> Unit)? = null

    fun setUseGlass(enabled: Boolean) {
        if (enabled == useGlass) return
        prefersGlass = enabled
        glassUnavailable = false
        display?.edit { putBoolean("glass", enabled) }
        rendererChange?.invoke()
    }

    fun glassFailed() {
        // Keep a failed attempt separate from an explicit choice. The switch can retry.
        glassUnavailable = true
    }

    var tab by mutableIntStateOf(0)
    val stacks = List(4) { mutableStateListOf<Destination>() }
    val stack
        get() = stacks[tab]

    val v1Documents = V1DocumentFlow(application, viewModelScope)
    private var sheet by mutableStateOf<Destination?>(null)
    var modal: Destination?
        get() = sheet
        set(value) {
            if (value !== sheet) v1Documents.cancel()
            sheet = value
        }

    var copyText: ((String, String) -> Unit)? = null
    var saveRequest: ((String) -> Unit)? = null
    var loadRequest: (() -> Unit)? = null
    var alertRequest: (() -> Unit)? = null
    var tileRequest: (() -> Unit)? = null
    var paymentRequest: ((PaymentSetting) -> Unit)? = null
    var paymentStatus by mutableStateOf(PaymentStatus())
        private set

    var paymentSettingsError by mutableStateOf("")
    var pendingFile: String? = null
    var pendingAlerts = emptyList<Reminder>()
    val session = LedgerSession(this, store, notionClient)
    val presenter by lazy { GlassPresenter(this) }

    fun refreshPaymentStatus() {
        val previous = paymentStatus
        paymentStatus = PaymentReminders.status(context)
        if (previous.ready && !paymentStatus.ready) PaymentReminders.clear(context)
    }

    fun enablePayments(enabled: Boolean) {
        paymentSettingsError = ""
        runCatching { PaymentReminders.enable(context, enabled) }
            .onFailure {
                paymentSettingsError = "无法更改提醒，请检查系统通知设置。"
            }
        refreshPaymentStatus()
    }

    fun openQuickEntry(current: GlassPage?, paymentTicket: String? = null) {
        // Loading a book replaces QuickCapture. Request focus on the loaded
        // instance, and never discard a sheet or interrupt a pending save.
        viewModelScope.launch {
            snapshotFlow { session.book != null || session.failure }.first { it }
            if (session.failure) return@launch
            if (
                modal != null ||
                    session.saving ||
                    current?.back != null ||
                    current?.overlayVisible == true
            ) {
                session.notifyUser("请先完成当前操作，再使用快捷记账")
                return@launch
            }
            if (paymentTicket != null) {
                val receipt = PaymentReminders.lookup(context, paymentTicket)
                if (receipt == null) {
                    PaymentReminders.dismiss(context, paymentTicket)
                    select(0)
                    session.notifyUser("提醒已失效，请核对付款后手动记账")
                } else if (prefillPayment(receipt)) {
                    PaymentReminders.dismiss(context, paymentTicket)
                }
                return@launch
            }
            select(0)
            session.quick.focusAmount = true
        }
    }

    /** Only edit an empty expense draft. Saving still requires the usual explicit tap. */
    internal fun prefillPayment(receipt: Payment): Boolean {
        if (session.demo) {
            session.notifyUser("请先退出示例账本，再点付款提醒")
            return false
        }
        val quick = session.quick
        select(0)
        if (!quick.expense || quick.amount.isNotEmpty() || quick.note.isNotEmpty()) {
            session.notifyUser("已保留当前草稿，处理后可再点付款提醒")
            return false
        }
        val account =
            quick.account.takeIf { it.currency == "CNY" }
                ?: session.current.activeAccounts.firstOrNull { it.currency == "CNY" }
        if (account == null) {
            session.notifyUser("没有可用的人民币账户，未填入金额")
            return false
        }
        quick.selectedAccount = account.id
        quick.amount = Money.text(receipt.fen, "CNY", grouped = false)
        session.notifyUser("${receipt.app.label}付款，请核对金额、账户和分类")
        return true
    }

    override fun pickV1Backup(form: LegacyAccess) {
        check(modal?.route == "connect/legacy" && !session.demo)
        v1Documents.begin(form)
    }

    override fun cancelV1Backup(form: LegacyAccess) = v1Documents.cancel(form)

    override fun onCleared() {
        v1Documents.cancel()
        session.close()
    }

    override fun open(route: String, title: String, modal: Boolean) {
        val page = Destination(route, title)
        if (this.modal != null) return
        if (modal) this.modal = page else if (stack.lastOrNull() != page) stack.add(page)
    }

    override fun close() {
        if (modal != null) modal = null else if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
    }

    override fun select(tab: Int) {
        if (tab !in stacks.indices) return
        session.quick.focusAmount = false
        this.tab = tab
        stacks[tab].clear()
    }

    override fun theme(value: String) = Unit

    override fun openNotionConnections() {
        val url = "https://app.notion.com/developers/connections".toUri()
        try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: ActivityNotFoundException) {
            session.notifyUser("请在浏览器打开 Notion 开发者门户")
        }
    }

    private val oldPreferences
        get() = context.getSharedPreferences("notion_settings", Context.MODE_PRIVATE)

    // Inspect each original setting independently. A missing/empty token must never hide
    // a recoverable database ID, or a missing ID a still usable read-only credential.
    private fun previousValue(key: String) = runCatching {
        oldPreferences.getString(key, null)?.trim()?.takeIf { it.isNotEmpty() }
    }
        .getOrNull()

    override fun previousDatabase() = previousValue("NOTION_DATABASE_ID")

    override fun previousSummary(weekly: Boolean) =
        previousValue(
            if (weekly) "NOTION_WEEK_SUMMARY_DATABASE_ID" else "NOTION_MONTH_SUMMARY_DATABASE_ID"
        ) != null

    override fun secret(slot: String): String? =
        if (slot == "v1") previousValue("NOTION_API_KEY") else credentials.get(slot)

    override fun saveSecret(slot: String, value: String): Boolean = credentials.save(slot, value)

    // Clear v1 only after secure storage and the database transaction have both succeeded.
    override fun finishLegacyMigration(token: String) {
        if (
            token.isNotEmpty() &&
                token == previousValue("NOTION_API_KEY") &&
                token == credentials.get("legacy")
        ) {
            oldPreferences.edit(commit = true) { remove("NOTION_API_KEY") }
        }
    }

    override fun saveBackup(contents: String) {
        pendingFile = contents
        saveRequest?.invoke("Notion-Accounting-${session.day}.json")
    }

    override fun chooseBackup() {
        loadRequest?.invoke()
    }

    override fun alerts(values: List<Reminder>, requestPermission: Boolean) {
        if (values.isEmpty()) {
            ReminderReceiver.schedule(context, values)
            return
        }
        if (
            Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
        ) {
            if (requestPermission) {
                pendingAlerts = values
                alertRequest?.invoke()
            }
            return
        }
        ReminderReceiver.schedule(context, values)
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (
            intent.action == Intent.ACTION_BOOT_COMPLETED ||
                intent.action == Intent.ACTION_TIME_CHANGED ||
                intent.action == Intent.ACTION_TIMEZONE_CHANGED
        ) {
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                val db = androidStore(context)
                try {
                    if (db.option("reminders") == "true") {
                        val book = db.load()
                        schedule(
                            context,
                            book.reminders(accounting.model.today(book.settings.zone)),
                        )
                    }
                } finally {
                    db.close()
                    pending.finish()
                }
            }
            return
        }
        val key = intent.getStringExtra(EXTRA) ?: return
        if (
            Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
        )
            return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("receipt", "到期提醒", NotificationManager.IMPORTANCE_DEFAULT)
        )
        val open =
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA, key)
                .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val tap = PendingIntent.getActivity(context, key.hashCode(), open, flags)
        val message =
            NotificationCompat.Builder(context, "receipt")
                .setSmallIcon(R.drawable.ic_receipt)
                .setContentTitle("有一笔收入待确认")
                .setContentText("轻点核对到账情况")
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
                .setContentIntent(tap)
                .build()
        manager.notify(key.hashCode(), message)
    }

    companion object {
        const val EXTRA = "due"
        private const val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        fun schedule(context: Context, values: List<Reminder>) {
            val alarms = context.getSystemService(AlarmManager::class.java)
            val pref = context.getSharedPreferences("alarms", Context.MODE_PRIVATE)
            val previous = pref.getInt("count", 0)
            for (i in 0 until maxOf(previous, values.size)) {
                val item = values.getOrNull(i)
                val alarm =
                    Intent(context, ReminderReceiver::class.java)
                        .setData("ledger-reminder://local/$i".toUri())
                        .putExtra(EXTRA, item?.key)
                val pending = PendingIntent.getBroadcast(context, i, alarm, flags)
                if (item == null) alarms.cancel(pending)
                else
                    alarms.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        item.epochSeconds * 1000,
                        pending,
                    )
            }
            pref.edit { putInt("count", values.size) }
        }
    }
}
