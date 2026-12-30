package ru.rainedev.sirinmusic.data

import android.content.Context
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

internal val ARTWORK_WIDTHS = listOf(96, 256, 640)
private val unsafeFileChars = Regex("[^A-Za-z0-9._-]+")

fun snapArtworkWidth(width: Int): Int = when {
    width <= 96 -> 96
    width <= 256 -> 256
    else -> 640
}

fun artworkCacheFileName(path: String, width: Int): String {
    val clean = path.substringBefore('?').trim().trimStart('/')
    val safe = clean.replace(unsafeFileChars, "_").ifBlank { "artwork" }
    return "${safe}_${snapArtworkWidth(width)}.img"
}

fun isCachedArtworkPath(path: String): Boolean {
    val clean = path.substringBefore('?')
    return clean.startsWith("/api/artwork/") || clean.startsWith("/api/artist-photos/")
}

/** Обложки рядом с аудиокешем: Coil в cacheDir система может стереть, а сервер без сети недоступен. */
class ArtworkCache(private val dir: File, private val profile: () -> String = { "default" }) {
    private val changes = java.util.concurrent.atomic.AtomicLong()
    internal val revision get() = changes.get()
    constructor(context: Context, profile: () -> String) : this(File(context.filesDir, "artwork_cache"), profile)

    fun localUrl(path: String?, width: Int, allowFallback: Boolean = true): String? {
        val file = localFile(path, width, allowFallback) ?: return null
        return "file://${file.absolutePath}"
    }

    fun localFile(path: String?, width: Int, allowFallback: Boolean = true): File? {
        if (path.isNullOrBlank()) return null
        val exact = file(path, width)
        if (exact.isFile && exact.length() > 0L) return exact
        if (!allowFallback) return null
        return ARTWORK_WIDTHS.sortedByDescending { it }
            .map { file(path, it) }
            .firstOrNull { it.isFile && it.length() > 0L }
    }

    fun has(path: String, width: Int): Boolean = localFile(path, width, allowFallback = false) != null

    fun store(path: String, width: Int, bytes: ByteArray, owner: String = profile()) {
        if (bytes.isEmpty() || !isCachedArtworkPath(path)) return
        val target = file(path, width, owner)
        try {
            dir.mkdirs()
            val tmp = File.createTempFile("cover-", ".tmp", dir)
            try {
                tmp.writeBytes(bytes)
                if (tmp.renameTo(target)) changes.incrementAndGet()
            } finally { tmp.delete() }
        } catch (_: java.io.IOException) {
            // Недоступный диск не должен ломать ответ OkHttp.
        }
    }

    suspend fun ensure(client: OkHttpClient, url: String, path: String, width: Int) = withContext(Dispatchers.IO) {
        if (has(path, width)) return@withContext
        val request = Request.Builder().url(url).tag(ArtworkCache::class.java, this@ArtworkCache).build()
        val owner = profile()
        client.newCall(request).awaitBody { response ->
            if (!response.isSuccessful) return@awaitBody
            val bytes = response.peekBody(MAX_ART_BYTES + 1).bytes()
            if (bytes.size <= MAX_ART_BYTES) store(path, width, bytes, owner)
        }
    }

    suspend fun bytes(): Long = withContext(Dispatchers.IO) {
        dir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        dir.listFiles()?.forEach { it.delete() }
        changes.incrementAndGet()
        Unit
    }

    private fun file(path: String, width: Int, owner: String = profile()) =
        File(dir, "${owner}_${artworkCacheFileName(path, width)}")

    companion object { const val MAX_ART_BYTES = 4L * 1024 * 1024 }
}
