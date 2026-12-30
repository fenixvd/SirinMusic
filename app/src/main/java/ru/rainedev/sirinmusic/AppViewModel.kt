package ru.rainedev.sirinmusic

import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.strings
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.rainedev.sirinmusic.data.*
import ru.rainedev.sirinmusic.playback.AudioCache
import ru.rainedev.sirinmusic.playback.AuthenticatedDataSourceFactory
import ru.rainedev.sirinmusic.playback.PlaybackController
import ru.rainedev.sirinmusic.playback.CollectionCacheProgress
import ru.rainedev.sirinmusic.playback.QUEUE_CACHE_KEY
import ru.rainedev.sirinmusic.playback.mixCacheKey
import ru.rainedev.sirinmusic.playback.playlistCacheKey

class AppViewModel(
    private val settings: Settings,
    private val api: MusikApi,
    val playback: PlaybackController,
    private val store: LocalLibraryStore,
    private val libraryOutbox: LibraryOutbox,
    private val network: NetworkMonitor,
    private val audioCache: AudioCache,
    private val artworkCache: ru.rainedev.sirinmusic.data.ArtworkCache,
) : ViewModel() {
    private val _state = MutableStateFlow(AppState(loggedIn = settings.isConfigured))
    val state = _state.asStateFlow()
    /** musik://connect link from the system camera; kept here to survive Activity recreation. */
    val pendingLink = PendingLink()
    val pendingPlayerNavigation = PendingPlayerNavigation()
    private val jobs = TaskJobs(viewModelScope)
    private val playlists = PlaylistController(viewModelScope, MusikPlaylistRepository(api),
        store, libraryOutbox, network::isOnline) { message ->
        _state.update { it.copy(message = message) }
    }
    private val login = LoginController(viewModelScope, MusikLoginRepository(), { settings.clientId }) { draft, health, anonymous ->
        resetContentTasks()
        playback.stopDeviceControl()
        playback.stop(connection)
        settings.setConnection(draft.baseUrl, draft.token, authDisabled = anonymous)
        connection = settings.snapshot()
        bindConnection()
        _state.value = AppState(loggedIn = true, serverTracks = health.tracks, serverVersion = health.version)
        refreshAll()
    }
    private val favorites = FavoritesController(viewModelScope, MusikFavoritesRepository(api), playback::setFavorites, ::showMessage,
        store, libraryOutbox, network::isOnline)
    private val profile = ProfileController(viewModelScope, MusikProfileRepository(api), {
        playback.ui.value.let { player -> player.sessionId?.let { ContextSession(it, player.contextIds) } }
    }, playback::setContexts, ::showMessage)
    private val catalog = CatalogRepository(api)
    private var catalogTrackCount: Int? = null
    private val contentRefresh = ContentRefresh(
        scope = viewModelScope,
        now = { android.os.SystemClock.elapsedRealtime() },
        onLoading = { loading -> _state.update { it.copy(libraryLoading = loading) } },
        onError = { e ->
            _state.update { current ->
                val unreachable = e.isConnectionFailure()
                val hasLocal = current.tracks.isNotEmpty()
                val noNetwork = !network.isOnline()
                when {
                    unreachable && (hasLocal || noNetwork) -> current.copy(offline = true)
                    unreachable -> current.copy(message = strings(R.string.app_view_model_21), offline = noNetwork)
                    hasLocal -> current.copy(offline = true, message = e.userMessage())
                    else -> current.copy(message = e.userMessage(), offline = noNetwork)
                }
            }
        },
        fetch = {
            val snapshot = catalog.fetch()
            currentCoroutineContext().ensureActive()
            catalogTrackCount = snapshot.health.tracks
            store.saveCatalog(CatalogRecord(snapshot.tracks, snapshot.artists, snapshot.albums, snapshot.health.tracks, snapshot.health.version))
            _state.update { it.copy(tracks = snapshot.tracks, artists = snapshot.artists, albums = snapshot.albums,
                serverTracks = snapshot.health.tracks, serverVersion = snapshot.health.version, offline = !network.isOnline()) }
            refreshCachedTracks()
            loadArtistPhotos(); loadMixes(); loadFavorites(); loadPlaylists()
        },
    )
    @Volatile private var connection = settings.snapshot()
    val savedUrl get() = connection.baseUrl
    val savedToken get() = connection.token

    init {
        bindConnection()
        viewModelScope.launch { settings.connectionRevision.collect { syncConnection() } }
        viewModelScope.launch { favorites.state.collect { snapshot -> _state.update { it.copy(favoritesState = snapshot) } } }
        viewModelScope.launch { profile.state.collect { snapshot -> _state.update { it.copy(profileState = snapshot) } } }
        viewModelScope.launch {
            login.state.collect { snapshot -> _state.update { it.copy(loginState = snapshot) } }
        }
        viewModelScope.launch {
            playlists.state.collect { snapshot -> _state.update { it.copy(playlistState = snapshot) } }
        }
        viewModelScope.launch {
            api.unauthorized.collect { rejected ->
                if (!api.isCurrentConnection(rejected)) return@collect
                // Keep the saved URL for re-authentication, but never keep a rejected token active.
                logout(forgetUrl = false)
                login.cancel(error = strings(R.string.app_view_model_1))
            }
        }
        viewModelScope.launch {
            network.online.collect { online ->
                _state.update { it.copy(offline = settings.isConfigured && !online) }
                refreshCachedTracks()
                if (online && settings.isConfigured) {
                    syncPending()
                    refreshContent(force = true)
                }
            }
        }
        if (settings.isConfigured) {
            task("hydrate") { hydrateFromStore() }
            refreshAll()
        }
    }

    private fun bindConnection() {
        store.bind(LocalLibraryStore.connectionKey(connection.baseUrl, connection.token))
    }

    private fun syncPending() {
        val bound = connection
        if (!network.isOnline() || !settings.isConfigured || bound != settings.snapshot()) return
        jobs.launchIfIdle("outbox") {
            val client = MusikApi(bound)
            try {
                favorites.flushOutbox(MusikFavoritesRepository(client))
                currentCoroutineContext().ensureActive()
                playlists.flushOutbox(MusikPlaylistRepository(client))
                currentCoroutineContext().ensureActive()
                playback.flushOutbox(client)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { showMessage(e.userMessage()) }
        }
    }

    private suspend fun hydrateFromStore() {
        store.catalog()?.let { cached ->
            catalogTrackCount = cached.serverTracks
            _state.update { it.copy(tracks = cached.tracks, artists = cached.artists, albums = cached.albums,
                serverTracks = cached.serverTracks, serverVersion = cached.serverVersion, offline = !network.isOnline()) }
        }
        store.artistPhotos()?.let { photos -> _state.update { it.copy(artistPhotos = photos) } }
        store.mixes()?.let { mixes -> _state.update { it.copy(mixes = mixes.mixes, hint = mixes.hint) } }
        favorites.hydrate()
        playlists.hydrate()
        refreshCachedTracks()
    }

    private fun task(key: String, block: suspend () -> Unit) {
        jobs.launch(key) {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (taskIsCurrent(key)) _state.update { current ->
                    val hide = e.isConnectionFailure() && (current.offline || current.tracks.isNotEmpty() || !network.isOnline())
                    current.copy(message = if (hide) current.message else e.userMessage())
                }
            }
        }
    }

    private suspend fun taskIsCurrent(key: String): Boolean = jobs.isCurrent(key, currentCoroutineContext()[Job])

    private fun cancelTasks() {
        login.cancel()
        resetContentTasks()
    }

    private fun resetContentTasks() {
        cacheScan?.cancel()
        artworkPrefetch?.cancel()
        jobs.cancelAll()
        playlists.reset()
        favorites.reset()
        profile.reset()
        contentRefresh.reset()
        catalogTrackCount = null
    }

    fun refreshPausedPlayback() {
        if (settings.isConfigured) playback.restoreIfIdle(refreshPaused = true)
    }

    fun onForeground() {
        syncConnection()
        syncPending()
        playback.startDeviceControl()
        refreshPausedPlayback()
        refreshContent(force = false)
        refreshCachedTracks()
    }

    fun syncConnection() {
        val current = settings.snapshot()
        if (connection == current) return
        playback.stopDeviceControl()
        cancelTasks(); playback.stop(connection); connection = current
        bindConnection()
        _state.value = AppState(loggedIn = settings.isConfigured)
        if (settings.isConfigured) {
            task("hydrate") { hydrateFromStore() }
            refreshAll()
        }
    }

    fun login(url: String, token: String) { login.token(url, token) }
    fun loginWithoutToken(url: String) { login.token(url, "", anonymous = true) }
    fun loginPassword(url: String, username: String, password: String) { login.password(url, username, password) }
    fun chooseLoginProfile(id: String) { login.chooseProfile(id) }
    fun cancelAccountLogin() = login.cancel()

    fun logout(forgetUrl: Boolean = true) {
        val previous = store.profileDir
        playback.stopDeviceControl()
        cancelTasks(); playback.stop(connection)
        if (forgetUrl) settings.clear() else settings.token = ""
        connection = settings.snapshot()
        bindConnection()
        viewModelScope.launch { store.clear(previous) }
        _state.value = AppState()
    }

    fun dismissMessage() { _state.update { it.copy(message = null) } }
    fun showMessage(text: String) { _state.update { it.copy(message = text) } }
    fun refreshAll() {
        syncPending()
        playback.startDeviceControl()
        playback.restoreIfIdle()
        refreshContent()
        loadProfile()
    }

    /** Refresh the server catalogue without changing the active playback session or queue. */
    fun refreshContent(force: Boolean = true) {
        if (settings.isConfigured) contentRefresh.request(force)
    }

    /** Cheap foreground probe; a periodic full fetch also catches edits with an unchanged count. */
    fun checkLibraryChanges() = task("catalog-check") {
        if (!settings.isConfigured) return@task
        try {
            val health = api.health()
            if (health.tracks != catalogTrackCount || contentRefresh.isOlderThan(5 * 60_000)) refreshContent()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* A background probe must not replace usable content with an error. */ }
    }
    fun loadArtistPhotos() = task("artistPhotos") {
        try {
            val photos = api.artistPhotos().photos.filterValues { path ->
                path.startsWith("/api/artist-photos/") && runCatching { api.url(path) }.isSuccess
            }
            store.saveArtistPhotos(photos)
            _state.update { it.copy(artistPhotos = photos) }
        } catch (e: CancellationException) { throw e }
        catch (e: ApiException) {
            if (e.code == 404) _state.update { it.copy(artistPhotos = emptyMap()) }
            else _state.update { it.copy(message = strings(R.string.app_view_model_10)) }
        } catch (_: Exception) {
            store.artistPhotos()?.let { photos -> _state.update { it.copy(artistPhotos = photos) } }
        }
    }
    fun loadMixes() = task("mixes") {
        try {
            val r = api.mixes()
            store.saveMixes(MixesRecord(r.mixes, r.hint))
            _state.update { it.copy(mixes = r.mixes, hint = r.hint) }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val cached = store.mixes()
            if (cached != null) _state.update { it.copy(mixes = cached.mixes, hint = cached.hint) }
            else throw e
        }
    }
    fun loadLibrary() = refreshContent()
    fun openProfile() {
        if (profile.needsRefresh()) loadProfile()
    }

    fun loadProfile() {
        profile.load()
        task("profile-health") {
            val h = api.health()
            currentCoroutineContext().ensureActive()
            _state.update { it.copy(serverTracks = h.tracks, serverVersion = h.version) }
        }
    }
    fun saveExplore(lo: Double, hi: Double) { profile.saveExplore(lo, hi) }
    fun createContext(name: String, kind: String) { profile.createContext(name, kind) }
    fun toggleContext(id: String, active: Boolean) { profile.toggleContext(id, active) }
    fun deleteContext(id: String) { profile.deleteContext(id) }
    fun restoreRule(id: String?) { profile.restoreRule(id) }
    fun createShare(send: Boolean = false) { profile.createShare(send) }
    fun shareRadio() { profile.shareRadio() }
    fun consumeShare() = profile.consumeShare()
    fun revokeShare(token: String) { profile.revokeShare(token) }
    fun refreshServerMixes() = mutation("mix-refresh") {
        val job = api.refreshMixes()
        require(job.id > 0) { strings(R.string.app_view_model_15) }
        _state.update { it.copy(message = strings(R.string.app_view_model_16)) }
        repeat(90) {
            delay(2000)
            val current = api.mixJob(job.id)
            when (current.status) {
                "done" -> {
                    val mixes = api.mixes()
                    _state.update { it.copy(mixes = mixes.mixes, hint = mixes.hint, message = strings(R.string.app_view_model_17)) }
                    return@mutation
                }
                "failed", "error" -> error(strings(R.string.app_view_model_18))
            }
        }
        _state.update { it.copy(message = strings(R.string.app_view_model_19)) }
    }

    fun loadFavorites() { favorites.load() }
    fun loadFavoriteRecommendations() { favorites.loadRecommendations() }

    private fun mutation(key: String, block: suspend () -> Unit) {
        if (key in _state.value.busy) return
        _state.update { it.copy(operations = it.operations + key) }
        task(key) {
            try { block() }
            finally { if (taskIsCurrent(key)) _state.update { it.copy(operations = it.operations - key) } }
        }
    }
    fun toggleFavorite(id: Long) {
        val track = _state.value.tracks.firstOrNull { it.key == id }
            ?: _state.value.favorites.firstOrNull { it.key == id }
            ?: playback.ui.value.current?.takeIf { it.key == id } ?: Track(id = id)
        favorites.toggleTrack(track)
    }
    fun toggleArtistFavorite(artist: String) {
        favorites.toggleArtist(_state.value.artists.firstOrNull { it.artist == artist } ?: ArtistRow(artist = artist))
    }
    fun toggleAlbumFavorite(artist: String, album: String) {
        favorites.toggleAlbum(_state.value.albums.firstOrNull { it.artist == artist && it.album == album }
            ?: AlbumRow(artist = artist, album = album))
    }

    fun loadPlaylists() { playlists.load() }
    fun openPlaylist(id: Long) { playlists.open(id); refreshCachedTracks() }
    fun closePlaylist() = playlists.close()
    fun openPlaylistEditor(playlist: Playlist? = null) = playlists.edit(playlist)
    fun changePlaylistName(name: String) = playlists.changeName(name)
    fun changePlaylistDescription(description: String) = playlists.changeDescription(description)
    fun changePlaylistSmart(smart: Boolean) = playlists.changeSmart(smart)
    fun changePlaylistRuleJson(ruleJson: String) = playlists.changeRuleJson(ruleJson)
    fun dismissPlaylistEditor() = playlists.dismissEditor()
    fun savePlaylistEditor() { playlists.save() }
    fun consumePlaylistDeletion(id: Long) = playlists.consumeDeletion(id)
    fun deletePlaylist(id: Long) { playlists.delete(id) }
    fun addToPlaylist(id: Long, trackId: Long) { playlists.add(id, trackId) }
    fun removeFromPlaylist(id: Long, itemId: String) { playlists.remove(id, itemId) }
    fun movePlaylistItem(p: Playlist, index: Int, delta: Int) { playlists.move(p, index, delta) }
    fun reorderPlaylistItem(p: Playlist, from: Int, to: Int) {
        playlists.reorder(p, from, to)
        val next = ru.rainedev.sirinmusic.ui.moveItem(p.tracks, from, to)
            .filter { it.trackId > 0 && !it.unresolved }
            .map { it.asTrack() }
        syncPlayingQueue(playlistCacheKey(p.id), next)
    }

    fun openMix(kind: String) = task("mix-detail") {
        val mix = _state.value.mixes.firstOrNull { it.kind == kind }
        _state.update { it.copy(mixDetail = MixDetailState(kind = kind, mix = mix,
            title = mix?.name?.ifBlank { null } ?: mix?.title ?: kind, loading = true)) }
        try {
            val playlist = mix?.playlistId?.takeIf { it > 0 }?.let { id ->
                store.playlist(id) ?: if (network.isOnline()) {
                    try { api.playlist(id).also { store.savePlaylist(it) } }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { null }
                } else null
            }
            val tracks = when {
                playlist != null && playlist.tracks.isNotEmpty() -> playlist.tracks.map { it.asTrack() }
                else -> store.collection(mixCacheKey(kind))?.tracks?.takeIf { it.isNotEmpty() }
                    ?: if (network.isOnline()) mixTracks(kind, mix) else emptyList()
            }.filter { it.ready && it.key > 0 }
            if (_state.value.mixDetail.kind == kind) {
                _state.update { it.copy(mixDetail = it.mixDetail.copy(playlist = playlist, tracks = tracks, loading = false,
                    title = playlist?.name?.ifBlank { null } ?: it.mixDetail.title)) }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val cached = store.collection(mixCacheKey(kind))?.tracks.orEmpty()
            if (_state.value.mixDetail.kind == kind) {
                _state.update { it.copy(mixDetail = it.mixDetail.copy(tracks = cached, loading = false),
                    message = if (cached.isEmpty()) e.userMessage() else it.message) }
            }
        }
    }

    fun closeMix() {
        jobs.cancel("mix-detail")
        _state.update { it.copy(mixDetail = MixDetailState()) }
    }

    fun playMixTrack(index: Int) {
        val detail = _state.value.mixDetail
        val kind = detail.kind ?: return
        val playable = mixTracksOnDevice(detail.tracks, state.value.cachedTrackIds, state.value.offline)
        val start = playable.getOrNull(index) ?: return
        // start_track_id у сервера имеет приоритет над индексом и выбирает первый дубль.
        val repeated = (0 until index).any { playable[it].key == start.key }
        if (detail.reordered || state.value.offline || repeated) playback.playTracks(playable, index, detail.title.ifBlank { kind }, mixCacheKey(kind))
        else playback.playMix(kind, index, start.key)
    }

    fun reorderMixTrack(from: Int, to: Int) {
        val detail = _state.value.mixDetail
        val snapshot = state.value
        val visible = mixTracksOnDevice(detail.tracks, snapshot.cachedTrackIds, snapshot.offline)
        val moved = ru.rainedev.sirinmusic.ui.moveItem(visible, from, to).iterator()
        val next = detail.tracks.map {
            if (it.ready && it.key > 0 && (!snapshot.offline || it.key in snapshot.cachedTrackIds)) moved.next() else it
        }
        if (next == detail.tracks) return
        _state.update { it.copy(mixDetail = detail.copy(tracks = next, reordered = true)) }
        val kind = detail.kind ?: return
        task("save-mix-$kind") {
            store.collection(mixCacheKey(kind))?.let { store.saveCollection(it.copy(tracks = next)) }
        }
        syncPlayingQueue(mixCacheKey(kind), next)
    }

    private fun syncPlayingQueue(source: String, tracks: List<Track>) {
        val player = playback.ui.value
        if (!player.fixed || player.sourceKey != source) return
        val playing = player.queue.groupingBy { it.key }.eachCount()
        val next = tracks.filter { it.key in playing }
        if (next.groupingBy { it.key }.eachCount() == playing) playback.replaceQueue(next)
    }

    fun reorderPlayingQueue(from: Int, to: Int) {
        val queue = playback.ui.value.queue
        if (!playback.ui.value.fixed) return
        val playlist = _state.value.playlist
        val mix = _state.value.mixDetail
        playback.reorderQueue(from, to)
        val source = playback.ui.value.sourceKey
        if (playlist != null && playlist.editable && source == playlistCacheKey(playlist.id)) {
            val playable = playlist.tracks.filter { it.trackId > 0 && !it.unresolved }
            if (playable.map { it.trackId } == queue.map { it.key }) {
                val fromItem = playlist.tracks.indexOfFirst { it.itemId == playable.getOrNull(from)?.itemId }
                val toItem = playlist.tracks.indexOfFirst { it.itemId == playable.getOrNull(to)?.itemId }
                if (fromItem >= 0 && toItem >= 0) playlists.reorder(playlist, fromItem, toItem)
            }
        }
        if (mix.kind != null && source == mixCacheKey(mix.kind) && mix.tracks.map { it.key } == queue.map { it.key }) {
            val next = ru.rainedev.sirinmusic.ui.moveItem(mix.tracks, from, to)
            _state.update { it.copy(mixDetail = mix.copy(tracks = next, reordered = true)) }
            mix.kind.let { kind ->
                task("save-mix-$kind") {
                    store.collection(mixCacheKey(kind))?.let { store.saveCollection(it.copy(tracks = next)) }
                }
            }
        }
    }

    fun cachePlaylist(id: Long) = cacheCollection(playlistCacheKey(id)) {
        val playlist = _state.value.playlist?.takeIf { it.id == id } ?: store.playlist(id) ?: api.playlist(id)
        store.savePlaylist(playlist)
        val catalog = _state.value.tracks.associateBy { it.key }
        playlist.name to playlist.tracks.map { item -> catalog[item.trackId] ?: item.asTrack() }
    }

    fun cacheMix(kind: String) = cacheCollection(mixCacheKey(kind)) {
        val mix = _state.value.mixes.firstOrNull { it.kind == kind }
        val title = mix?.name?.ifBlank { null } ?: mix?.title ?: kind
        title to mixTracks(kind, mix)
    }

    fun cacheCurrentQueue() = cacheCollection(QUEUE_CACHE_KEY) {
        val player = playback.ui.value
        val tracks = if (player.fixed) player.queue else listOfNotNull(player.current) + player.queue
        strings(R.string.queue_cache_save) to tracks
    }

    fun cancelPlaylistCache() {
        jobs.cancel("collection-cache")
        _state.update { it.copy(playlistCache = null) }
    }

    private fun cacheCollection(key: String, resolve: suspend () -> Pair<String, List<Track>>) = task("collection-cache") {
        // Новая задача уже отменила предыдущую, даже если получение списка завершится ошибкой.
        _state.update { it.copy(playlistCache = null) }
        if (!network.isOnline()) {
            _state.update { it.copy(message = strings(R.string.offline_need_server)) }
            return@task
        }
        if (!settings.cache.value.cacheMusic) settings.setCacheSettings(settings.cache.value.copy(cacheMusic = true))
        val (title, resolved) = resolve()
        val catalog = _state.value.tracks.associateBy { it.key }
        val ordered = resolved.filter { it.ready && it.key > 0 }.map { catalog[it.key] ?: it }.filter { it.ready }
        val tracks = ordered.distinctBy { it.key }
        if (tracks.isEmpty()) {
            _state.update { it.copy(message = strings(R.string.playlist_cache_failed)) }
            return@task
        }
        val upstream = AuthenticatedDataSourceFactory(api)
        val keep = tracks.map { api.url(it.streamPath) }.toSet()
        _state.update { it.copy(playlistCache = CollectionCacheProgress(key, 0, tracks.size)) }
        try {
            audioCache.saveCollection(keep) {
                tracks.forEachIndexed { index, track ->
                    currentCoroutineContext().ensureActive()
                    audioCache.download(api.url(track.streamPath), upstream)
                    listOf(96, 640).forEach { width ->
                        val path = track.artworkPath
                        networkArtworkUrl(path, width)?.let { url ->
                            try { artworkCache.ensure(api.client, url, path, width) }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { /* Обложка необязательна для офлайн-воспроизведения. */ }
                        }
                    }
                    _state.update { it.copy(playlistCache = CollectionCacheProgress(key, index + 1, tracks.size),
                        cachedTrackIds = it.cachedTrackIds + track.key) }
                }
            }
            store.saveCollection(CachedCollection(key, title, ordered))
            val limit = settings.cache.value.limitBytes
            if (limit > 0) audioCache.trimTo(limit, keep)
            refreshCachedTracks()
            _state.update { it.copy(playlistCache = CollectionCacheProgress(key, tracks.size, tracks.size, running = false),
                message = strings(R.string.playlist_cache_done)) }
        } catch (e: CancellationException) {
            if (taskIsCurrent("collection-cache")) _state.update { it.copy(playlistCache = null) }
            trimIncompleteDownload()
            throw e
        } catch (e: Exception) {
            trimIncompleteDownload()
            if (taskIsCurrent("collection-cache")) {
                _state.update { it.copy(playlistCache = null, message = e.userMessage(R.string.playlist_cache_failed)) }
            }
        }
    }

    private fun trimIncompleteDownload() {
        val limit = settings.cache.value.limitBytes
        if (limit <= 0) return
        task("trim-incomplete") {
            audioCache.trimTo(limit)
            refreshCachedTracks()
        }
    }

    private suspend fun mixTracks(kind: String, mix: Mix?): List<Track> {
        mix?.playlistId?.takeIf { it > 0 }?.let { id ->
            runCatching { api.playlist(id) }.getOrNull()?.tracks?.map { it.asTrack() }?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return when (mix?.special ?: kind) {
            "favorites" -> _state.value.favorites.ifEmpty {
                api.favorites().tracks.map { it.asTrack() }
            }
            "later" -> {
                val catalog = _state.value.tracks.associateBy { it.key }
                api.later().tracks.map { catalog[it.trackId] ?: it.asTrack() }
            }
            else -> tracksFromRadio(api.playMix(kind))
        }
    }

    private var cacheScan: Job? = null
    fun refreshCachedTracks() {
        cacheScan?.cancel()
        val bound = connection
        val snapshot = _state.value
        cacheScan = viewModelScope.launch {
            val (ids, available, covers) = withContext(Dispatchers.IO) {
                val current = snapshot.playlist?.tracks.orEmpty().map { it.asTrack() }
                val playlists = store.savedPlaylists()
                val collections = store.savedCollections()
                val tracks = buildList {
                    addAll(snapshot.tracks)
                    addAll(snapshot.favorites)
                    addAll(current)
                    playlists.forEach { playlist -> playlist.tracks.mapTo(this) { it.asTrack() } }
                    collections.forEach { addAll(it.tracks) }
                }
                val cached = cachedTrackIds(tracks, {
                    ensureActive()
                    api.url(it.streamPath, bound)
                }, audioCache::isFullyCached)
                Triple(cached, availableCollections(collections, cached), tracks.filter { it.key in cached } + current)
            }
            _state.update { it.copy(cachedTrackIds = ids, cachedCollections = available) }
            if (network.online.value) prefetchArtwork(covers)
        }
    }

    private var artworkPrefetch: Job? = null
    private fun prefetchArtwork(tracks: List<Track>) {
        artworkPrefetch?.cancel()
        artworkPrefetch = viewModelScope.launch(Dispatchers.IO) {
            val covers = tracks.filter { it.ready && it.key > 0 }.distinctBy { it.key }
            val playlistCovers = _state.value.playlists.mapNotNull { playlist ->
                playlist.coverArtwork ?: playlist.coverTrackId?.let { "/api/artwork/$it" }
            }
            (covers.map { it.artworkPath } + playlistCovers).distinct().forEach { path ->
                listOf(96, 640).forEach { width ->
                    currentCoroutineContext().ensureActive()
                    val url = networkArtworkUrl(path, width) ?: return@forEach
                    runCatching { artworkCache.ensure(api.client, url, path, width) }
                }
            }
        }
    }

    private fun networkArtworkUrl(path: String?, width: Int): String? = path?.let {
        runCatching { api.url(it, connection) + (if (it.contains('?')) "&" else "?") + "w=$width" }.getOrNull()
    }

    // Повторная отрисовка строк и мини-плеера не должна проверять файлы на каждом тике.
    private data class CoverKey(val path: String, val width: Int, val offline: Boolean, val profile: String, val revision: Long)
    private val coverUrls = android.util.LruCache<CoverKey, String>(256)

    fun artworkUrl(path: String?, width: Int): String? {
        if (path.isNullOrBlank()) return null
        val key = CoverKey(path, width, !network.online.value, store.profileKey, artworkCache.revision)
        coverUrls.get(key)?.let { return it }
        val url = artworkCache.localUrl(path, width, allowFallback = key.offline) ?: networkArtworkUrl(path, width)
        if (url != null) coverUrls.put(key, url)
        return url
    }

    class Factory(private val app: SirinApp) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            AppViewModel(app.settings, app.api, app.playback, app.libraryStore, app.libraryOutbox, app.networkMonitor, app.audioCache, app.artworkCache) as T
    }
}
