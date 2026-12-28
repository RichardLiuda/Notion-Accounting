package com.RichardLiu.notionaccounting

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** These fixtures use only this isolated test APK and in-memory data. */
@RunWith(AndroidJUnit4::class)
class V1BackupReaderTest {
    private val app
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun leftovers() =
        File(app.cacheDir, "v1-migration")
            .listFiles()
            .orEmpty()
            .filter { it.name.startsWith("candidate-") }
            .map { it.name }
            .toSet()

    @Test
    fun rejectsAnUnrelatedSignedApkAndDeletesOnlyTheTemporaryCopy() = runBlocking {
        val before = leftovers()
        val result = runCatching {
            File(app.applicationInfo.sourceDir).inputStream().use {
                V1BackupReader.read(app, it, true)
            }
        }
        assertTrue(result.exceptionOrNull() is BackupProblem)
        assertEquals(before, leftovers())
    }

    @Test
    fun projectSourcesAndArbitraryApksAreNeverTreatedAsASavedConnection() = runBlocking {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for (name in
                listOf(
                    "project/local.properties",
                    "unrelated/app-debug.apk",
                    "project/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk",
                )) {
                zip.putNextEntry(ZipEntry(name))
                zip.write("SYNTHETIC-ACCOUNTING-FIXTURE".toByteArray())
                zip.closeEntry()
            }
        }
        val before = leftovers()
        val result = runCatching {
            V1BackupReader.read(app, ByteArrayInputStream(out.toByteArray()), false)
        }
        val error = result.exceptionOrNull()
        assertTrue(error is BackupProblem)
        assertFalse(error?.message.orEmpty().contains("SYNTHETIC"))
        assertEquals(before, leftovers())
    }

    @Test
    fun cancellingDuringAReadReleasesStagingFiles() = runBlocking {
        val before = leftovers()
        val task =
            launch(Dispatchers.IO) {
                val job = currentCoroutineContext().job
                val stop =
                    object : InputStream() {
                        override fun read() = error("Expected a bounded bulk read")

                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            b[off] = 0
                            job.cancel()
                            return 1
                        }
                    }
                V1BackupReader.read(app, stop, true)
            }
        task.join()
        assertTrue(task.isCancelled)
        assertEquals(before, leftovers())
    }
}
