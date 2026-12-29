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
    val queueIndex: Int = -1,
    val localOrder: Boolean = false,
    val sourceKey: String? = null,
)

/** JSON-снимки библиотеки в filesDir: каталог переживает отсутствие сети и перезапуск. */
class LocalLibraryStore(private val root: File) {
    constructor(context: Context) : this(File(context.filesDir, "library"))

    private val mutex = Mutex()
    private val json = apiJson

    @Volatile private var profile = "default" to File(root, hash("default"))
    internal val profileKey get() = profile.first
    internal val profileDir get() = profile.second

    fun bind(connectionKey: String) {
        profile = connectionKey to File(root, hash(connectionKey))
    }

    // Фиксируем каталог до ожидания блокировки: за это время профиль может смениться.
    private suspend fun <T> inProfile(block: File.() -> T): T {
        val directory = profileDir
        return mutex.withLock { withContext(Dispatchers.IO) { directory.block() } }
    }

    suspend fun catalog(): CatalogRecord? = read("catalog.json")
    suspend fun saveCatalog(value: CatalogRecord) = write("catalog.json", value)

    suspend fun favorites(): FavoritesReply? = read("favorites.json")
    suspend fun saveFavorites(value: FavoritesReply) = write("favorites.json", value)

    suspend fun playlists(): List<Playlist>? = read<PlaylistsRecord>("playlists.json")?.playlists
    suspend fun savePlaylists(value: List<Playlist>) = write("playlists.json", PlaylistsRecord(value))

    suspend fun playlist(id: Long): Playlist? = read("playlist-$id.json")
    suspend fun removePlaylist(id: Long, remaining: List<Playlist>) = inProfile {
        resolve("playlist-$id.json").delete()
        writeUnlocked("playlists.json", PlaylistsRecord(remaining))
    }
    suspend fun savedPlaylists(): List<Playlist> = inProfile {
        listFiles().orEmpty()
            .filter { it.name.startsWith("playlist-") && it.name.endsWith(".json") }
            .mapNotNull { readUnlocked<Playlist>(it.name) }
    }
    suspend fun savePlaylist(value: Playlist) = inProfile {
        writeUnlocked("playlist-${value.id}.json", value)
        val list = readUnlocked<PlaylistsRecord>("playlists.json")?.playlists.orEmpty()
        val summary = value.copy(tracks = emptyList())
        val next = if (list.any { it.id == value.id }) list.map { if (it.id == value.id) summary else it } else list + summary
        writeUnlocked("playlists.json", PlaylistsRecord(next))
    }

    suspend fun mixes(): MixesRecord? = read("mixes.json")
    suspend fun saveMixes(value: MixesRecord) = write("mixes.json", value)

    suspend fun collection(key: String): CachedCollection? = read(collectionFileName(key))
    suspend fun saveCollection(value: CachedCollection) = write(collectionFileName(value.key), value)
    suspend fun savedCollections(): List<CachedCollection> = inProfile {
        listFiles().orEmpty()
            .filter { it.name.startsWith("collection-") && it.name.endsWith(".json") }
            .mapNotNull { readUnlocked<CachedCollection>(it.name) }
    }

    suspend fun artistPhotos(): Map<String, String>? = read("artist-photos.json")
    suspend fun saveArtistPhotos(value: Map<String, String>) = write("artist-photos.json", value)

    suspend fun lyrics(id: Long): Lyrics? = read("lyrics-$id.json")
    suspend fun saveLyrics(id: Long, value: Lyrics) = write("lyrics-$id.json", value)

    suspend fun lastPlayback(): LastPlaybackRecord? = read("playback.json")
    suspend fun saveLastPlayback(value: LastPlaybackRecord) = write("playback.json", value)
    suspend fun clearLastPlayback(profile: File = profileDir) = mutex.withLock {
        withContext(Dispatchers.IO) { File(profile, "playback.json").delete() }
    }

    suspend fun clear(profile: File = profileDir) = mutex.withLock {
        withContext(Dispatchers.IO) { profile.deleteRecursively() }
    }

    private suspend inline fun <reified T> read(name: String): T? = inProfile { readUnlocked<T>(name) }
    private suspend inline fun <reified T> write(name: String, value: T) = inProfile { writeUnlocked(name, value) }

    private inline fun <reified T> File.readUnlocked(name: String): T? {
        val target = resolve(name)
        if (!target.isFile) return null
        return runCatching { json.decodeFromString<T>(target.readText()) }.getOrNull()
    }

    private inline fun <reified T> File.writeUnlocked(name: String, value: T) {
        mkdirs()
        resolve(name).atomicWrite(json.encodeToString(value))
    }

    companion object {
        fun connectionKey(baseUrl: String, token: String) = hash("$baseUrl|$token")

        private fun hash(value: String): String =
            MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
    }
}
