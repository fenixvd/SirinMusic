package ru.rainedev.sirinmusic.data

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

internal val ARTWORK_WIDTHS = listOf(96, 256, 640)

fun snapArtworkWidth(width: Int): Int = when {
    width <= 96 -> 96
    width <= 256 -> 256
    else -> 640
}

fun artworkCacheFileName(path: String, width: Int): String {
    val clean = path.substringBefore('?').trim().trimStart('/')
    val safe = clean.replace(Regex("[^A-Za-z0-9._-]+"), "_").ifBlank { "artwork" }
    return "${safe}_${snapArtworkWidth(width)}.img"
}

fun isCachedArtworkPath(path: String): Boolean {
    val clean = path.substringBefore('?')
    return clean.startsWith("/api/artwork/") || clean.startsWith("/api/artist-photos/")
}

/** Обложки рядом с аудиокешем: Coil в cacheDir система может стереть, а сервер без сети недоступен. */
class ArtworkCache(private val dir: File) {
    constructor(context: Context) : this(File(context.filesDir, "artwork_cache"))

    private val known = ConcurrentHashMap.newKeySet<String>()

    init {
        dir.mkdirs()
        dir.listFiles()?.forEach { if (it.isFile && it.length() > 0L) known.add(it.name) }
    }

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

    fun store(path: String, width: Int, bytes: ByteArray) {
        if (bytes.isEmpty() || !isCachedArtworkPath(path)) return
        val target = file(path, width)
        val tmp = File(dir, "${target.name}.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
        known.add(target.name)
    }

    suspend fun ensure(client: OkHttpClient, url: String, path: String, width: Int) = withContext(Dispatchers.IO) {
        if (has(path, width)) return@withContext
        val request = Request.Builder().url(url).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use
            val bytes = response.body.bytes()
            store(path, width, bytes)
        }
    }

    suspend fun bytes(): Long = withContext(Dispatchers.IO) {
        dir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        dir.listFiles()?.forEach { it.delete() }
        known.clear()
    }

    private fun file(path: String, width: Int) = File(dir, artworkCacheFileName(path, width))
}
