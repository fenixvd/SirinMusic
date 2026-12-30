package ru.rainedev.sirinmusic.playback

import android.content.ContextWrapper
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class AudioCacheTrimTest {
    private fun withCache(test: suspend (AudioCache) -> Unit) = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val root = kotlin.io.path.createTempDirectory(target.cacheDir.toPath(), "trim").toFile()
        val context = object : ContextWrapper(target) {
            override fun getFilesDir() = File(root, "files")
            override fun getCacheDir() = File(root, "cache")
        }
        val audio = AudioCache(context)
        try {
            test(audio)
        } finally {
            audio.cache.release()
            root.deleteRecursively()
        }
    }

    @Test fun removalRechecksPlaybackAndPreservesOtherPins() = withCache { audio ->
        val cache = audio.cache
        val keys = setOf("first", "second")
        audio.saveCollection(keys) {
            for (key in keys) {
                cache.applyContentMetadataMutations(key,
                    ContentMetadataMutations.setContentLength(ContentMetadataMutations(), 1024))
                val hole = cache.startReadWrite(key, 0, 1024)
                try {
                    val file = cache.startFile(key, 0, 1024)
                    file.writeBytes(ByteArray(1024))
                    cache.commitFile(file, 1024)
                } finally {
                    cache.releaseHoleSpan(hole)
                }
            }
        }
        val selected = audio.entries().map { it.key }.toSet()
        assertEquals(keys, selected)
        audio.playingKey = "second"
        assertEquals(1, audio.remove(selected))
        val remaining = audio.entries().single()
        assertEquals("second", remaining.key)
        assertTrue(remaining.pinned && remaining.complete && !remaining.removable)
        assertEquals(1024L, remaining.bytes)
    }

    @Test fun trimWhileFirstSpanIsStillBeingWritten() = withCache { audio ->
        val cache = audio.cache
        val old = cache.startReadWrite("old", 0, 1024)
        try {
            val file = cache.startFile("old", 0, 1024)
            file.writeBytes(ByteArray(1024))
            cache.commitFile(file, 1024)
        } finally {
            cache.releaseHoleSpan(old)
        }

        val writing = cache.startReadWrite("writing", 0, 1024)
        try {
            assertTrue("writing" in cache.keys)
            assertTrue(cache.getCachedSpans("writing").isEmpty())
            assertEquals(1024L, cache.cacheSpace)
            audio.trimTo(512)
            assertEquals(0L, cache.cacheSpace)
            val file = cache.startFile("writing", 0, 1024)
            file.writeBytes(ByteArray(1024))
            cache.commitFile(file, 1024)
            assertTrue(cache.isCached("writing", 0, 1024))
        } finally {
            cache.releaseHoleSpan(writing)
        }
    }
}
