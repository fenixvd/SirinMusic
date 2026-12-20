package ru.rainedev.sirinmusic

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import ru.rainedev.sirinmusic.data.*

internal class FavoritesController(
    scope: CoroutineScope,
    private val repository: FavoritesRepository,
    private val onFavorites: (Set<Long>) -> Unit,
    private val onMessage: (String) -> Unit,
    private val store: LocalLibraryStore? = null,
    private val outbox: LibraryOutbox? = null,
    private val online: () -> Boolean = { true },
) {
    private val jobs = TaskJobs(scope)
    private val mutex = Mutex()
    private val _state = MutableStateFlow(FavoritesState())
    val state = _state.asStateFlow()
    private suspend fun current(key: String) = jobs.isCurrent(key, currentCoroutineContext()[Job])
    private fun publish() = onFavorites(_state.value.trackIds)

    fun load(refreshRecommendations: Boolean = true): Job = jobs.launch("list") {
        try {
            mutex.withLock {
                val reply = repository.list()
                currentCoroutineContext().ensureActive()
                if (!current("list")) return@withLock
                store?.saveFavorites(reply)
                applyFavorites(reply)
                if (refreshRecommendations && online()) loadRecommendations()
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val cached = store?.favorites()
            if (cached != null && current("list")) applyFavorites(cached)
            else if (current("list")) onMessage(e.userMessage())
        }
    }

    suspend fun hydrate() {
        store?.favorites()?.let(::applyFavorites)
    }

    private fun applyFavorites(reply: FavoritesReply) {
        val tracks = reply.tracks.map { it.asTrack() }.filter { it.key > 0 }.distinctBy { it.key }
        _state.update { it.copy(tracks = tracks, artists = reply.artists, albums = reply.albums) }
        publish()
    }

    fun loadRecommendations(): Job = jobs.launch("recommendations") {
        if (!online()) {
            _state.update { it.copy(recommendationsLoading = false) }
            return@launch
        }
        _state.update { it.copy(recommendationsLoading = true, recommendationsError = null) }
        try {
            val result = repository.recommendations()
            currentCoroutineContext().ensureActive()
            if (current("recommendations")) _state.update { it.copy(recommendations = result) }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (current("recommendations")) _state.update {
                when {
                    e is ApiException && e.code == 404 -> it.copy(recommendations = null, recommendationsError = null)
                    e is ApiException -> it.copy(recommendationsError = strings(R.string.app_view_model_20))
                    else -> it.copy(recommendationsError = strings(R.string.app_view_model_21))
                }
            }
        } finally { if (current("recommendations")) _state.update { it.copy(recommendationsLoading = false) } }
    }

    fun toggleTrack(track: Track): Job? = mutate("favorite:${track.key}") {
        val favorited = toggleOrQueue(LibraryMutation("favorite_track", trackId = track.key)) { repository.toggleTrack(track.key).favorited }
            ?: !_state.value.tracks.any { it.key == track.key }
        currentCoroutineContext().ensureActive()
        _state.update { it.copy(tracks = if (favorited) {
            if (it.tracks.any { row -> row.key == track.key }) it.tracks else it.tracks + track
        } else it.tracks.filterNot { row -> row.key == track.key }) }
        persistFavorites()
        publish()
    }
    fun toggleArtist(artist: ArtistRow): Job? = mutate("artist:${artist.artist}") {
        val favorited = toggleOrQueue(LibraryMutation("favorite_artist", artist = artist.artist)) { repository.toggleArtist(artist.artist).favorited }
            ?: !_state.value.artists.any { it.artist == artist.artist }
        currentCoroutineContext().ensureActive()
        _state.update { it.copy(artists = if (favorited) {
            if (it.artists.any { row -> row.artist == artist.artist }) it.artists else it.artists + artist
        } else it.artists.filterNot { row -> row.artist == artist.artist }) }
        persistFavorites()
    }
    fun toggleAlbum(album: AlbumRow): Job? = mutate("album:${album.artist}/${album.album}") {
        val favorited = toggleOrQueue(LibraryMutation("favorite_album", artist = album.artist, album = album.album)) {
            repository.toggleAlbum(album.artist, album.album).favorited
        } ?: !_state.value.albums.any { it.artist == album.artist && it.album == album.album }
        currentCoroutineContext().ensureActive()
        _state.update { it.copy(albums = if (favorited) {
            if (it.albums.any { row -> row.artist == album.artist && row.album == album.album }) it.albums else it.albums + album
        } else it.albums.filterNot { row -> row.artist == album.artist && row.album == album.album }) }
        persistFavorites()
    }

    suspend fun flushOutbox() {
        val pending = outbox?.pending().orEmpty()
        if (pending.isEmpty() || !online()) return
        val remaining = mutableListOf<LibraryMutation>()
        for (mutation in pending) {
            try {
                when (mutation.type) {
                    "favorite_track" -> repository.toggleTrack(mutation.trackId)
                    "favorite_artist" -> repository.toggleArtist(mutation.artist)
                    "favorite_album" -> repository.toggleAlbum(mutation.artist, mutation.album)
                    else -> remaining += mutation
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { remaining += mutation }
        }
        outbox?.replace(remaining)
        if (remaining.none { it.type.startsWith("favorite_") }) load(refreshRecommendations = false)
    }

    private suspend fun toggleOrQueue(mutation: LibraryMutation, write: suspend () -> Boolean): Boolean? {
        return try {
            if (!online()) throw IOException("offline")
            write()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (e is IOException || !online()) {
                outbox?.enqueue(mutation)
                null
            } else throw e
        }
    }

    private suspend fun persistFavorites() {
        store?.saveFavorites(FavoritesReply(
            tracks = _state.value.tracks.map { FavoriteEntry(trackId = it.key, track = it) },
            artists = _state.value.artists,
            albums = _state.value.albums,
        ))
    }

    private fun mutate(key: String, write: suspend () -> Unit): Job? {
        if (key in _state.value.busy) return null
        _state.update { it.copy(busy = it.busy + key) }
        return jobs.launchIfIdle(key) {
            try {
                mutex.withLock {
                    write()
                    currentCoroutineContext().ensureActive()
                    // Follow-up reads have their own error handling; never retry a confirmed toggle.
                    jobs.cancel("list")
                    if (online()) loadRecommendations()
                    load(refreshRecommendations = false)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (current(key)) onMessage(e.userMessage()) }
            finally { if (current(key)) _state.update { it.copy(busy = it.busy - key) } }
        }
    }

    fun reset() {
        jobs.cancelAll()
        _state.value = FavoritesState()
        publish()
    }
}
