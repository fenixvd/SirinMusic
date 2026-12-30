package ru.rainedev.sirinmusic.playback

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.graphics.drawable.toBitmap
import androidx.media3.common.util.BitmapLoader
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.ErrorResult
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import ru.rainedev.sirinmusic.data.ArtworkCache
import ru.rainedev.sirinmusic.data.isCachedArtworkPath

/** Uses the same authenticated, memory-cached and size-limited Coil loader as the UI. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class CoilBitmapLoader(
    private val context: Context,
    private val scope: CoroutineScope,
    private val cache: ArtworkCache,
) : BitmapLoader {
    override fun supportsMimeType(mimeType: String): Boolean = mimeType.startsWith("image/")

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = load(data)

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = load(uri)

    private suspend fun decode(data: Any): Bitmap? {
        val request = ImageRequest.Builder(context).data(data).size(512).allowHardware(false).build()
        return when (val image = SingletonImageLoader.get(context).execute(request)) {
            is SuccessResult -> image.image.toBitmap()
            is ErrorResult -> {
                // Не пишем в logcat адрес сервера и параметры запроса.
                android.util.Log.w("SirinArtwork", "${dataSourceName(data)}: ${image.throwable.javaClass.simpleName}")
                null
            }
        }
    }

    private fun dataSourceName(data: Any) = when (data) {
        is java.io.File -> "cache"
        is ByteArray -> "embedded"
        else -> "uri"
    }

    private suspend fun artwork(uri: Uri): Bitmap? {
        // Между созданием MediaItem и запросом из шторки обложку мог сохранить префетч.
        val path = uri.encodedPath
        if (path != null && isCachedArtworkPath(path)) {
            cache.localFile(path, 640)?.let { file ->
                decode(file)?.let { return it }
            }
        }
        return decode(uri.toString())
    }

    private fun load(data: Any): ListenableFuture<Bitmap> {
        val result = SettableFuture.create<Bitmap>()
        val job = scope.launch(Dispatchers.IO) {
            try {
                val bitmap = if (data is Uri) artwork(data) else decode(data)
                result.set(bitmap ?: context.packageManager.getApplicationIcon(context.packageName).toBitmap(256, 256))
            } catch (_: CancellationException) {
                result.cancel(false)
            } catch (error: Exception) {
                result.setException(error)
            }
        }
        job.invokeOnCompletion { if (it is CancellationException) result.cancel(false) }
        result.addListener({ if (result.isCancelled) job.cancel() }, MoreExecutors.directExecutor())
        return result
    }
}
