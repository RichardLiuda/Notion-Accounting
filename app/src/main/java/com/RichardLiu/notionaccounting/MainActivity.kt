package com.RichardLiu.notionaccounting

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.*

private const val QUICK_ENTRY = "com.RichardLiu.notionaccounting.QuickEntry"

internal fun quickEntryIntent(context: Context) =
    Intent()
        .setClassName(context, QUICK_ENTRY)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)

open class MainActivity : ComponentActivity() {
    private val ledgerWindow: LedgerWindow by viewModels()
    internal open val model: MobileModel
        get() = ledgerWindow.model
    private val save =
        registerForActivityResult(CreateDocument("application/json")) { uri ->
            val text = model.pendingFile
            model.pendingFile = null
            if (uri != null && text != null)
                lifecycleScope.launch {
                    val ok =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                requireNotNull(contentResolver.openOutputStream(uri, "wt"))
                                    .bufferedWriter()
                                    .use { it.write(text) }
                            }
                                .isSuccess
                        }
                    model.session.notifyUser(if (ok) "备份已保存" else "文件写入失败")
                }
        }
    private val load =
        registerForActivityResult(OpenDocument()) { uri ->
            if (uri != null)
                lifecycleScope.launch {
                    val contents =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                requireNotNull(contentResolver.openInputStream(uri)).use { input ->
                                    val buffer = ByteArray(8192)
                                    val output = ByteArrayOutputStream()
                                    while (true) {
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        require(output.size() + count <= 64 * 1024 * 1024)
                                        output.write(buffer, 0, count)
                                    }
                                    output.toString("UTF-8")
                                }
                            }
                                .getOrNull()
                        }
                    if (contents != null) model.session.readBackup(contents)
                    else model.session.notifyUser("请检查文件大小和权限")
                }
        }
    private val v1File =
        registerForActivityResult(
            object : OpenDocument() {
                override fun createIntent(context: Context, input: Array<String>) =
                    super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            }
        ) { uri ->
            model.v1Documents.selected(uri)
        }

    private val ask =
        registerForActivityResult(RequestPermission()) { granted ->
            if (granted) model.alerts(model.pendingAlerts, false) else model.session.alertsDenied()
        }

    private var requestedPosting = false
    private val askPayment =
        registerForActivityResult(RequestPermission()) {
            model.refreshPaymentStatus()
        }

    private fun paymentSettings(option: PaymentSetting) {
        if (!model.paymentStatus.enabled) return
        if (
            option == PaymentSetting.ALERTS &&
                Build.VERSION.SDK_INT >= 33 &&
                !model.paymentStatus.notifications &&
                !requestedPosting
        ) {
            requestedPosting = true
            askPayment.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        for (target in PaymentReminders.settings(this, option)) {
            if (runCatching { startActivity(target) }.isSuccess) return
        }
        model.paymentSettingsError = "请在系统设置中搜索“通知使用权”或“应用通知”，选择 Notion Accounting。"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycleScope.launch(Dispatchers.IO) {
            V1BackupReader.discardAbandonedFiles(applicationContext)
        }
        // Document providers may label an APK or the project ZIP as generic binary data.
        model.v1Documents.launchPicker = { v1File.launch(arrayOf("*/*")) }
        model.saveRequest = { save.launch(it) }
        model.loadRequest = {
            load.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
        model.alertRequest = {
            if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        model.tileRequest = {
            requestQuickEntryTile(this) { message -> model.session.notifyUser(message) }
        }
        model.paymentRequest = ::paymentSettings
        if (savedInstanceState == null) handleLaunch(intent)
        model.copyText = { label, text ->
            getSystemService(android.content.ClipboardManager::class.java)
                .setPrimaryClip(android.content.ClipData.newPlainText(label, text))
            model.session.notifyUser("已复制" + label)
        }
        model.rendererChange = {
            // Leave the current input callback before detaching its view hierarchy.
            window.decorView.post {
                if (!isDestroyed && !isFinishing && model.useGlass != (glass != null)) {
                    showRenderer()
                }
            }
        }
        showRenderer()
    }

    private var glass: GlassBridge? = null

    private fun showRenderer() {
        GlassTrace.renderer(model.useGlass, model.glassUnavailable)
        glass?.close()
        glass = null
        // Keep the same Activity, model, navigation stack and drafts. Compose starts
        // without loading the UiUi native library when chosen in settings.
        if (model.useGlass) {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
            val bridge = GlassBridge(this, model)
            glass = bridge
            setContentView(bridge.container)
            bridge.start()
        } else {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            showCompatibility(model)
        }
    }

    fun rendererFailed() {
        if (isFinishing || isDestroyed || glass == null) return
        model.glassFailed()
        showRenderer()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        glass?.trimMemory()
    }

    override fun onResume() {
        super.onResume()
        // Returning from the local picker must not trigger foreground synchronization.
        if (model.modal?.route != "connect/legacy") model.session.foreground()
        model.refreshPaymentStatus()
        glass?.resume()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLaunch(intent)
    }

    private fun handleLaunch(intent: Intent) {
        if (intent.component?.className == QUICK_ENTRY) {
            val ticket = intent.getStringExtra(PaymentReminders.EXTRA)
            intent.removeExtra(PaymentReminders.EXTRA)
            model.openQuickEntry(glass?.page, ticket)
            return
        }
        intent.getStringExtra(ReminderReceiver.EXTRA)?.let { model.session.openReminder(it) }
        intent.removeExtra(ReminderReceiver.EXTRA)
    }

    override fun onDestroy() {
        model.rendererChange = null
        glass?.close()
        glass = null
        model.v1Documents.launchPicker = null
        model.copyText = null
        model.saveRequest = null
        model.loadRequest = null
        model.alertRequest = null
        model.tileRequest = null
        model.paymentRequest = null
        super.onDestroy()
    }
}
