package ru.rainedev.sirinmusic.playback

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rainedev.sirinmusic.data.ArtworkCache

@androidx.annotation.OptIn(UnstableApi::class)
class CoilBitmapLoaderTest {
    @Test fun notificationUsesSmallOfflineCoverAndFallsBackForMissingImage() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = kotlin.io.path.createTempDirectory(context.cacheDir.toPath(), "covers").toFile()
        try {
            val cache = ArtworkCache(dir)
            val loader = CoilBitmapLoader(context, this, cache)
            val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.MAGENTA)
            val data = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, data)
            cache.store("/api/artwork/7", 96, data.toByteArray())
            val cover = loader.loadBitmap(Uri.parse("file:///api/artwork/7?w=640")).get(5, TimeUnit.SECONDS)
            assertEquals(Color.MAGENTA, cover.getPixel(0, 0))
            val fallback = loader.loadBitmap(Uri.parse("file:///api/artwork/8?w=640")).get(5, TimeUnit.SECONDS)
            assertTrue(fallback.width > 0 && fallback.height > 0)
        } finally {
            dir.deleteRecursively()
        }
    }
}
