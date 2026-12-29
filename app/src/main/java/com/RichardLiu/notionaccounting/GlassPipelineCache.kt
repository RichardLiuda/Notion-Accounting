package com.RichardLiu.notionaccounting

import android.util.AtomicFile
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Compiled Vulkan pipelines only. Never serialize a scene, texture or account here. */
internal object GlassPipelineCache {
    private const val LIMIT = 4 * 1024 * 1024

    // Activity recreation can overlap an asynchronous write from the previous renderer.
    @Synchronized
    fun read(file: File): ByteArray? =
        try {
            DataInputStream(AtomicFile(file).openRead()).use { input ->
                val size = input.readInt()
                if (size !in 1..LIMIT) return null
                val crc = input.readLong()
                val data = ByteArray(size)
                input.readFully(data)
                data.takeIf { input.read() == -1 && checksum(data) == crc }
            }
        } catch (_: IOException) {
            null
        }

    fun save(file: File, bytes: ByteArray) {
        // Carry only the app-private file and the immutable driver snapshot to the I/O worker.
        CoroutineScope(Dispatchers.IO).launch { write(file, bytes) }
    }

    @Synchronized
    fun write(file: File, bytes: ByteArray) {
        if (bytes.size !in 1..LIMIT) return
        val cache = AtomicFile(file)
        try {
            val stream = cache.startWrite()
            try {
                val out = DataOutputStream(stream)
                out.writeInt(bytes.size)
                out.writeLong(checksum(bytes))
                out.write(bytes)
                cache.finishWrite(stream)
            } catch (error: IOException) {
                cache.failWrite(stream)
            }
        } catch (_: IOException) {
            // A missing or full cache directory must not prevent accounting.
        }
    }

    private fun checksum(bytes: ByteArray) = CRC32().apply { update(bytes) }.value
}
