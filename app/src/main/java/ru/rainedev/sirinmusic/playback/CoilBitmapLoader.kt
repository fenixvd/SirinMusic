package ru.rainedev.sirinmusic.playback

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.media3.common.util.BitmapLoader
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Uses the same authenticated, memory-cached and size-limited Coil loader as the UI. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class CoilBitmapLoader(private val context: Context, private val scope: CoroutineScope) : BitmapLoader {
    override fun supportsMimeType(mimeType: String): Boolean = mimeType.startsWith("image/")

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = load(data)

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = load(uri.toString())

    private fun load(data: Any): ListenableFuture<Bitmap> {
        val result = SettableFuture.create<Bitmap>()
        val job = scope.launch {
            try {
                val request = ImageRequest.Builder(context).data(data).size(512).allowHardware(false).build()
                val image = SingletonImageLoader.get(context).execute(request) as? SuccessResult
                    ?: error("Could not load artwork")
                result.set(image.image.toBitmap())
            } catch (_: CancellationException) {
                result.cancel(false)
            } catch (error: Exception) {
                result.setException(error)
            }
        }
        result.addListener({ if (result.isCancelled) job.cancel() }, MoreExecutors.directExecutor())
        return result
    }
}
