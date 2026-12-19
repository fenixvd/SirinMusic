package ru.rainedev.sirinmusic.data

import android.content.Context
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

@Serializable
data class CatalogRecord(
    val tracks: List<Track> = emptyList(),
    val artists: List<ArtistRow> = emptyList(),
    val albums: List<AlbumRow> = emptyList(),
    val serverTracks: Int = 0,
    val serverVersion: String? = null,
)

@Serializable
data class MixesRecord(val mixes: List<Mix> = emptyList(), val hint: String? = null)

@Serializable
data class PlaylistsRecord(val playlists: List<Playlist> = emptyList())

@Serializable
data class LastPlaybackRecord(
    val sessionId: String? = null,
    val current: Track? = null,
    val queue: List<Track> = emptyList(),
    val fixed: Boolean = false,
    val mode: String = "",
    val positionSec: Double = 0.0,
    val listenedSec: Double = 0.0,
    val ended: Boolean = false,
    val repeatOne: Boolean = false,
    val repeatAll: Boolean = false,
)

/** JSON-снимки библиотеки в filesDir: каталог переживает отсутствие сети и перезапуск. */
class LocalLibraryStore(private val root: File) {
    constructor(context: Context) : this(File(context.filesDir, "library"))

    private val mutex = Mutex()
    private val json = apiJson

    suspend fun bind(connectionKey: String) = mutex.withLock {
        withContext(Dispatchers.IO) {
            root.mkdirs()
            File(root, "connection").writeText(connectionKey)
        }
    }

    suspend fun catalog(): CatalogRecord? = read("catalog.json")
    suspend fun saveCatalog(value: CatalogRecord) = write("catalog.json", value)

    suspend fun favorites(): FavoritesReply? = read("favorites.json")
    suspend fun saveFavorites(value: FavoritesReply) = write("favorites.json", value)

    suspend fun playlists(): List<Playlist>? = read<PlaylistsRecord>("playlists.json")?.playlists
    suspend fun savePlaylists(value: List<Playlist>) = write("playlists.json", PlaylistsRecord(value))

    suspend fun playlist(id: Long): Playlist? = read("playlist-$id.json")
    suspend fun savedPlaylists(): List<Playlist> = mutex.withLock {
        withContext(Dispatchers.IO) {
            dir().listFiles().orEmpty()
                .filter { it.name.startsWith("playlist-") && it.name.endsWith(".json") }
                .mapNotNull { readUnlocked<Playlist>(it.name) }
        }
    }
    suspend fun savePlaylist(value: Playlist) = mutex.withLock {
        withContext(Dispatchers.IO) {
            writeUnlocked("playlist-${value.id}.json", value)
            val list = readUnlocked<PlaylistsRecord>("playlists.json")?.playlists.orEmpty()
            val summary = value.copy(tracks = emptyList())
            val next = if (list.any { it.id == value.id }) list.map { if (it.id == value.id) summary else it } else list + summary
            writeUnlocked("playlists.json", PlaylistsRecord(next))
        }
    }

    suspend fun mixes(): MixesRecord? = read("mixes.json")
    suspend fun saveMixes(value: MixesRecord) = write("mixes.json", value)

    suspend fun collection(key: String): CachedCollection? = read(collectionFileName(key))
    suspend fun saveCollection(value: CachedCollection) = write(collectionFileName(value.key), value)
    suspend fun savedCollections(): List<CachedCollection> = mutex.withLock {
        withContext(Dispatchers.IO) {
            dir().listFiles().orEmpty()
                .filter { it.name.startsWith("collection-") && it.name.endsWith(".json") }
                .mapNotNull { readUnlocked<CachedCollection>(it.name) }
        }
    }

    suspend fun artistPhotos(): Map<String, String>? = read("artist-photos.json")
    suspend fun saveArtistPhotos(value: Map<String, String>) = write("artist-photos.json", value)

    suspend fun lyrics(id: Long): Lyrics? = read("lyrics-$id.json")
    suspend fun saveLyrics(id: Long, value: Lyrics) = write("lyrics-$id.json", value)

    suspend fun lastPlayback(): LastPlaybackRecord? = read("playback.json")
    suspend fun saveLastPlayback(value: LastPlaybackRecord) = write("playback.json", value)
    suspend fun clearLastPlayback() = mutex.withLock { withContext(Dispatchers.IO) { file("playback.json").delete() } }

    suspend fun clear() = mutex.withLock {
        withContext(Dispatchers.IO) { dir().deleteRecursively(); root.mkdirs() }
    }

    private fun connectionKey(): String = File(root, "connection").takeIf { it.isFile }?.readText().orEmpty()

    private fun dir(): File = File(root, hash(connectionKey().ifBlank { "default" })).also { it.mkdirs() }

    private fun file(name: String) = File(dir(), name)

    private suspend inline fun <reified T> read(name: String): T? = mutex.withLock {
        withContext(Dispatchers.IO) { readUnlocked(name) }
    }

    private suspend inline fun <reified T> write(name: String, value: T) = mutex.withLock {
        withContext(Dispatchers.IO) { writeUnlocked(name, value) }
    }

    private inline fun <reified T> readUnlocked(name: String): T? {
        val target = file(name)
        if (!target.isFile) return null
        return runCatching { json.decodeFromString<T>(target.readText()) }.getOrNull()
    }

    private inline fun <reified T> writeUnlocked(name: String, value: T) {
        val target = file(name)
        val tmp = File(target.parentFile, "$name.tmp")
        tmp.writeText(json.encodeToString(value))
        if (!tmp.renameTo(target)) {
            target.writeText(tmp.readText())
            tmp.delete()
        }
    }

    companion object {
        fun connectionKey(baseUrl: String, token: String) = hash("$baseUrl|$token")

        private fun hash(value: String): String =
            MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
    }
}
