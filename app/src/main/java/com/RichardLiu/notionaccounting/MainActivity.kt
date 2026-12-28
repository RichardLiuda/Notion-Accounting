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

open class MainActivity : ComponentActivity() {
    internal open val model: MobileModel by viewModels()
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
        if (savedInstanceState == null) reminder(intent)
        model.copyText = { label, text ->
            getSystemService(android.content.ClipboardManager::class.java)
                .setPrimaryClip(android.content.ClipData.newPlainText(label, text))
            model.session.notifyUser("已复制" + label)
        }
        glass = GlassBridge(this, model)
        setContentView(glass.container)
        glass.start()
    }

    private lateinit var glass: GlassBridge

    private var compatibility = false

    fun rendererFailed() {
        if (isFinishing || isDestroyed) return
        if (compatibility) return
        compatibility = true
        glass.close()
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        showCompatibility(model)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::glass.isInitialized) glass.trimMemory()
    }

    override fun onResume() {
        super.onResume()
        // Returning from the local picker must not trigger foreground synchronization.
        if (model.modal?.route != "connect/legacy") model.session.foreground()
        if (::glass.isInitialized) glass.resume()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        reminder(intent)
    }

    private fun reminder(intent: Intent) {
        intent.getStringExtra(ReminderReceiver.EXTRA)?.let { model.session.openReminder(it) }
        intent.removeExtra(ReminderReceiver.EXTRA)
    }

    override fun onDestroy() {
        if (::glass.isInitialized && !compatibility) glass.close()
        model.v1Documents.launchPicker = null
        model.copyText = null
        model.saveRequest = null
        model.loadRequest = null
        model.alertRequest = null
        super.onDestroy()
    }
}
