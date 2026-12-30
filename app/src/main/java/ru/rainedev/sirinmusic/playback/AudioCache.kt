package ru.rainedev.sirinmusic.playback

import android.content.Context
import androidx.annotation.OptIn
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import ru.rainedev.sirinmusic.data.atomicWrite

/**
 * Read-through кеш очереди: проигранные и prefetch-треки оседают в filesDir/audio_cache.
 * Пользовательский лимит применяется после предзагрузки; ноль означает «без лимита».
 * Очистка не трогает обложки, настройки и историю.
 */
@OptIn(UnstableApi::class)
class AudioCache(context: Context) {
    private val mutex = Mutex()
    private val pinsFile = File(context.filesDir, "audio_cache_pins")
    private val pinned = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile var playingKey: String? = null
    @Volatile private var downloading: Set<String> = emptySet()

    /** SimpleCache обязан существовать в одном экземпляре на каталог — живёт в SirinApp. */
    val cache: Cache

    init {
        val directory = durableDir(context)
        migrateLegacyCache(context, directory)
        cache = SimpleCache(directory, NoOpCacheEvictor(), StandaloneDatabaseProvider(context))
        if (pinsFile.isFile) pinned.addAll(pinsFile.readLines().filter { it.isNotBlank() })
    }

    suspend fun saveCollection(keys: Set<String>, downloadAll: suspend () -> Unit) {
        downloading = keys
        try {
            downloadAll()
            pin(keys)
        } finally {
            if (downloading === keys) downloading = emptySet()
        }
    }

    private suspend fun pin(keys: Collection<String>) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val complete = keys.filter(::isFullyCached)
            check(complete.size == keys.size) { "Incomplete cache download" }
            pinsFile.atomicWrite((pinned + complete).joinToString("\n"))
            pinned.addAll(complete)
        }
    }

    suspend fun bytes(): Long = withContext(Dispatchers.IO) { cache.cacheSpace }

    fun isFullyCached(key: String): Boolean {
        val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
        return length > 0 && cache.isCached(key, 0, length)
    }

    /** Скачивает трек целиком в тот же SimpleCache, которым пользуется плеер. */
    suspend fun download(key: String, upstream: DataSource.Factory) = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (isFullyCached(key)) return@withContext
            val source = CacheDataSource(cache, upstream.createDataSource(), CacheDataSource.FLAG_BLOCK_ON_CACHE)
            val writer = CacheWriter(source, DataSpec(Uri.parse(key), 0L, C.LENGTH_UNSET.toLong()), null, null)
            suspendCancellableCoroutine<Unit> { continuation ->
                continuation.invokeOnCancellation { writer.cancel() }
                continuation.resumeWith(runCatching { writer.cache() })
            }
        }
    }

    data class Entry(
        val key: String, val bytes: Long, val complete: Boolean,
        val pinned: Boolean, val playing: Boolean, val downloading: Boolean,
    ) {
        val removable get() = !playing && !downloading
    }

    suspend fun entries(): List<Entry> = withContext(Dispatchers.IO) {
        cache.keys.mapNotNull { key ->
            val size = cache.getCachedSpans(key).sumOf { it.length }
            if (size == 0L) null else Entry(key, size, isFullyCached(key),
                key in pinned, key == playingKey, key in downloading)
        }.sortedByDescending { it.bytes }
    }

    suspend fun clear() = remove(null)

    /** null — очистка всего кеша. Состояние плеера могло измениться после выбора. */
    suspend fun remove(keys: Set<String>?): Int = mutex.withLock {
        withContext(Dispatchers.IO) {
            val removed = mutableSetOf<String>()
            for (key in keys ?: (cache.keys + pinned)) {
                if (key == playingKey || key in downloading) continue
                cache.removeResource(key)
                if (cache.getCachedSpans(key).isEmpty()) removed.add(key)
            }
            if (removed.any { it in pinned }) {
                pinsFile.atomicWrite((pinned - removed).joinToString("\n"))
                pinned.removeAll(removed)
            }
            removed.size
        }
    }

    /** Исключаем закреплённые треки и те, которые сейчас нужны плееру. */
    suspend fun trimTo(limit: Long, keep: Set<String> = emptySet()) = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (limit <= 0) return@withContext
            if (cache.cacheSpace <= limit) return@withContext
            for (key in evictionOrder(cache.keys, keep + downloading, pinned, cache::getCachedSpans)) {
                if (cache.cacheSpace <= limit) break
                if (key == playingKey || key in downloading) continue
                cache.removeResource(key)
            }
        }
    }

    companion object {
        internal fun evictionOrder(
            keys: Set<String>,
            keep: Set<String>,
            pinned: Set<String>,
            spans: (String) -> Iterable<CacheSpan>,
        ): List<String> = keys
            .filter { it !in keep && it !in pinned }
            // SimpleCache регистрирует ключ до записи первого фрагмента.
            .mapNotNull { key -> spans(key).minOfOrNull { it.lastTouchTimestamp }?.let { key to it } }
            .sortedBy { it.second }
            .map { it.first }

        const val DEFAULT_LIMIT_BYTES: Long = 300L * 1024 * 1024

        fun durableDir(context: Context) = File(context.filesDir, "audio_cache")

        fun migrateLegacyCache(context: Context, target: File) {
            val legacy = File(context.cacheDir, "audio_cache")
            if (!legacy.exists() || target.exists()) return
            if (!legacy.renameTo(target)) {
                target.mkdirs()
                legacy.copyRecursively(target, overwrite = false)
            }
        }
    }
}
