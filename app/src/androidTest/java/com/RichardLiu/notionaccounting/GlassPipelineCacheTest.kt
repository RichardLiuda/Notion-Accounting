package com.RichardLiu.notionaccounting

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GlassPipelineCacheTest {
    @Test
    fun corruptOrPartialCacheMissesAndCanBeRebuilt() {
        val root = ApplicationProvider.getApplicationContext<Application>().codeCacheDir
        val file = File.createTempFile("pipeline-test", ".bin", root)
        try {
            val data = ByteArray(1024) { it.toByte() }
            assertNull(GlassPipelineCache.read(file))
            GlassPipelineCache.write(file, data)
            assertArrayEquals(data, GlassPipelineCache.read(file))
            val written = file.readBytes()
            for (bad in listOf(
                written.copyOf(written.size - 1),
                written + 1.toByte(),
                written.clone().apply { this[lastIndex]++ },
                written.clone().apply { this[0] = 0x7f },
            )) {
                file.writeBytes(bad)
                assertNull(GlassPipelineCache.read(file))
            }
            GlassPipelineCache.write(file, data)
            assertArrayEquals(data, GlassPipelineCache.read(file))
        } finally {
            file.delete()
        }
    }
}
