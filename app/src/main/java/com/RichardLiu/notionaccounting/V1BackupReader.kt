package com.RichardLiu.notionaccounting

import accounting.ui.V1Connection
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.iface.value.StringEncodedValue
import java.io.DataInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Only safe, fixed messages from this type can be shown by the connection editor. */
internal class BackupProblem(val hint: String) : Exception(hint)

/**
 * Read a document explicitly chosen by its owner. Never install, load, or run the old APK. Only a
 * signed Notion Accounting 1.0 package may reach the BuildConfig metadata reader.
 */
internal object V1BackupReader {
    private const val PACKAGE = "com.RichardLiu.notionaccounting"
    private const val SIGNER = "7aa0096bd21e98bd9a3c6a125c0c1b59167e419c014d6c7de8b41eb122841842"
    private const val MIB = 1024 * 1024
    private const val APK_LIMIT = 64 * MIB
    private const val INPUT_LIMIT = 256 * MIB
    private const val EXPANDED_LIMIT = 384 * MIB
    private const val TOO_BIG = "备份过大，请从旧工程中单独选择 app-debug.apk。"
    private const val NO_CONFIG = "这份 1.0 安装包没有内置连接。试试选择完整工程 ZIP 或另一份备份。"
    private const val WRONG_APP = "请选择使用原签名的 Notion Accounting 1.0 安装包或完整旧工程 ZIP。"
    private const val MULTIPLE = "工程内有多份连接配置，请单独选择要恢复的 1.0 APK。"
    private val configType = "Lcom/RichardLiu/notionaccounting/BuildConfig;"
    private val apkPath =
        Regex(
            """(?:[^/]+/)?app/build/(?:intermediates/apk/debug/app-debug|outputs/apk/debug/[^/]+)\.apk"""
        )
    private val dexPath = Regex("""classes(?:[1-9][0-9]*)?\.dex""")
    private val fields =
        setOf(
            "NOTION_API_KEY",
            "NOTION_DATABASE_ID",
            "NOTION_WEEK_SUMMARY_DATABASE_ID",
            "NOTION_MONTH_SUMMARY_DATABASE_ID",
        )

    // Android's package verifier requires a filesystem path. Only the selected APK is staged,
    // always inside this private directory. The surrounding project never goes to disk.
    private fun directory(context: Context) = File(context.cacheDir, "v1-migration")

    private val stagingLock = Any()

    fun discardAbandonedFiles(context: Context) =
        synchronized(stagingLock) {
            directory(context)
                .listFiles()
                ?.filter { it.name.startsWith("candidate-") && it.extension == "apk" }
                ?.forEach { it.delete() }
        }

    suspend fun read(context: Context, uri: Uri): V1Connection {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw BackupProblem(WRONG_APP)
        val resolver = context.contentResolver
        val name =
            resolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                .orEmpty()
        val direct =
            name.endsWith(".apk", true) ||
                (!name.endsWith(".zip", true) &&
                    resolver.getType(uri) == "application/vnd.android.package-archive")
        val stream = resolver.openInputStream(uri) ?: throw BackupProblem(WRONG_APP)
        return stream.use { read(context, it, direct) }
    }

    // Count bytes actually read, even on a provider that reports an unknown or inaccurate size.
    private class Bounded(input: InputStream) : FilterInputStream(input) {
        private var count = 0L

        private fun add(n: Int) {
            count += n
            if (count > INPUT_LIMIT) throw BackupProblem(TOO_BIG)
        }

        override fun read(): Int = super.read().also { if (it >= 0) add(1) }

        override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
            super.read(bytes, offset, length).also { if (it > 0) add(it) }
    }

    internal suspend fun read(
        context: Context,
        stream: InputStream,
        direct: Boolean,
    ): V1Connection {
        val dir = directory(context)
        if (!dir.isDirectory && !dir.mkdirs()) throw BackupProblem("无法使用临时空间，请检查可用存储。")
        val bytes = ByteArray(64 * 1024)
        val task = currentCoroutineContext()
        var expanded = 0L
        fun consume(input: InputStream, output: OutputStream?) {
            var size = 0L
            while (true) {
                task.ensureActive()
                val n = input.read(bytes)
                if (n < 0) break
                size += n
                expanded += n
                if (expanded > EXPANDED_LIMIT || (output != null && size > APK_LIMIT))
                    throw BackupProblem(TOO_BIG)
                output?.write(bytes, 0, n)
            }
        }

        fun inspect(input: InputStream): V1Connection =
            synchronized(stagingLock) {
                val file = File.createTempFile("candidate-", ".apk", dir)
                try {
                    file.outputStream().use { consume(input, it) }
                    task.ensureActive()
                    verify(context, file)
                    task.ensureActive()
                    connection(file)
                } finally {
                    file.delete()
                }
            }

        try {
            if (direct)
                return inspect(stream).also { if (!it.found) throw BackupProblem(NO_CONFIG) }
            var best: V1Connection? = null
            var candidates = 0
            ZipInputStream(Bounded(stream).buffered()).use { zip ->
                var count = 0
                while (true) {
                    task.ensureActive()
                    val entry = zip.nextEntry ?: break
                    if (++count > 12000) throw BackupProblem(TOO_BIG)
                    val path = entry.name.replace('\\', '/')
                    if (path.length <= 1024 && !path.startsWith("../") && apkPath.matches(path)) {
                        if (++candidates > 4) throw BackupProblem(MULTIPLE)
                        val offer = inspect(zip)
                        if (offer.usable && best?.usable == true) throw BackupProblem(MULTIPLE)
                        if (offer.usable || best?.found != true) best = offer
                    } else {
                        // Even entries we skip count towards the decompression budget.
                        consume(zip, null)
                    }
                }
            }
            return best?.takeIf { it.found }
                ?: throw BackupProblem(if (candidates == 0) WRONG_APP else NO_CONFIG)
        } finally {
            bytes.fill(0)
        }
    }

    @Suppress("DEPRECATION")
    private fun verify(context: Context, file: File) {
        val modern = Build.VERSION.SDK_INT >= 28
        val flags =
            if (modern) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val info =
            context.packageManager.getPackageArchiveInfo(file.absolutePath, flags)
                ?: throw BackupProblem(WRONG_APP)
        val version = if (modern) info.longVersionCode else info.versionCode.toLong()
        if (info.packageName != PACKAGE || version != 1L || info.versionName != "1.0")
            throw BackupProblem(WRONG_APP)
        val signatures = if (modern) info.signingInfo?.apkContentsSigners else info.signatures
        val certificate =
            signatures?.singleOrNull()?.toByteArray() ?: throw BackupProblem(WRONG_APP)
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(certificate).toHexString()
        if (fingerprint != SIGNER) throw BackupProblem(WRONG_APP)
    }

    private fun connection(file: File): V1Connection =
        ZipFile(file).use { zip ->
            // v1 debug builds split the app classes from Android dependencies. Never materialize
            // the large dependency shards or load the archive into a class loader.
            val entries =
                zip.entries()
                    .asSequence()
                    .filter { dexPath.matches(it.name) && it.size in 1L..(4L * MIB) }
                    .sortedBy { it.size }
                    .toList()
            if (entries.size > 32 || entries.sumOf { it.size } > 24 * MIB)
                throw BackupProblem(TOO_BIG)
            for (entry in entries) {
                val bytes = ByteArray(entry.size.toInt())
                try {
                    zip.getInputStream(entry).use { DataInputStream(it).readFully(bytes) }
                    val config =
                        DexBackedDexFile(null, bytes).classes.singleOrNull { it.type == configType }
                            ?: continue
                    val constants =
                        config.staticFields
                            .filter { it.name in fields && it.type == "Ljava/lang/String;" }
                            .associate { field ->
                                val value =
                                    (field.initialValue as? StringEncodedValue)
                                        ?.value
                                        .orEmpty()
                                        .trim()
                                if (value.length > 512 || value.any(Char::isISOControl))
                                    throw BackupProblem(WRONG_APP)
                                field.name to value
                            }
                    if (constants.keys != fields) throw BackupProblem(WRONG_APP)
                    return@use V1Connection(
                        constants.getValue("NOTION_API_KEY"),
                        constants.getValue("NOTION_DATABASE_ID"),
                        constants.getValue("NOTION_WEEK_SUMMARY_DATABASE_ID").isNotBlank(),
                        constants.getValue("NOTION_MONTH_SUMMARY_DATABASE_ID").isNotBlank(),
                    )
                } finally {
                    bytes.fill(0)
                }
            }
            throw BackupProblem(WRONG_APP)
        }
}
