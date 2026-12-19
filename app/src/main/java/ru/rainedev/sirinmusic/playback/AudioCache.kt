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
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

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

    /** SimpleCache обязан существовать в одном экземпляре на каталог — живёт в SirinApp. */
    val cache: Cache

    init {
        val directory = durableDir(context)
        migrateLegacyCache(context, directory)
        cache = SimpleCache(directory, NoOpCacheEvictor(), StandaloneDatabaseProvider(context))
        if (pinsFile.isFile) pinned.addAll(pinsFile.readLines().filter { it.isNotBlank() })
    }

    fun pin(keys: Collection<String>) {
        pinned.addAll(keys)
        pinsFile.writeText(pinned.joinToString("\n"))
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
            val source = CacheDataSource(cache, upstream.createDataSource())
            CacheWriter(source, DataSpec(Uri.parse(key), 0L, C.LENGTH_UNSET.toLong()), null, null).cache()
        }
    }

    suspend fun clear() = mutex.withLock {
        withContext(Dispatchers.IO) {
            // Играющий сейчас трек держит спан — SimpleCache его не отдаст, остальное удалится.
            cache.keys.forEach { cache.removeResource(it) }
            pinned.clear()
            pinsFile.delete()
        }
    }

    /** Вытесняет самые старые ресурсы, пока кеш не впишется в лимит. Занятые ресурсы SimpleCache пропускает сам. */
    suspend fun trimTo(limit: Long, keep: Set<String> = emptySet()) = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (limit <= 0) return@withContext
            if (cache.cacheSpace <= limit) return@withContext
            val oldestFirst = cache.keys
                .filter { it !in keep && it !in pinned }
                .map { key -> Triple(key, cache.getCachedSpans(key).sumOf { it.length }, cache.getCachedSpans(key).minOf { it.lastTouchTimestamp }) }
                .sortedBy { (_, _, touch) -> touch }
            for ((key, _, _) in oldestFirst) {
                if (cache.cacheSpace <= limit) break
                cache.removeResource(key)
            }
        }
    }

    companion object {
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
