package com.RichardLiu.notionaccounting

import accounting.ui.LegacyAccess
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Owns one system picker request. No URI, credential, or result goes into saved instance state. */
internal class V1DocumentFlow(private val context: Context, private val scope: CoroutineScope) {
    var launchPicker: (() -> Unit)? = null
    private var form: LegacyAccess? = null
    private var work: Job? = null

    fun begin(target: LegacyAccess) {
        check(form == null)
        val open = checkNotNull(launchPicker)
        form = target
        try {
            open()
        } catch (e: Exception) {
            form = null
            throw e
        }
    }

    fun cancel(target: LegacyAccess? = null) {
        if (target != null && form !== target) return
        work?.cancel()
        work = null
        form = null
    }

    fun selected(uri: Uri?) {
        val target = form ?: return
        if (uri == null) {
            cancel(target)
            target.receiveBackup(null)
            return
        }
        work = scope.launch {
            try {
                val offer = withContext(Dispatchers.IO) { V1BackupReader.read(context, uri) }
                if (form === target) target.receiveBackup(offer)
            } catch (e: CancellationException) {
                throw e
            } catch (e: BackupProblem) {
                if (form === target) target.receiveBackup(null, e.hint)
            } catch (_: Exception) {
                // Provider and parser exceptions can contain file names or private values.
                if (form === target) target.receiveBackup(null, "未能读取备份，请检查文件、可用空间或改选 1.0 APK。")
            } finally {
                if (form === target && work === coroutineContext[Job]) {
                    work = null
                    form = null
                }
            }
        }
    }
}
