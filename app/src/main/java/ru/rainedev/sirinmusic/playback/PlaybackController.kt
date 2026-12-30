package ru.rainedev.sirinmusic.playback

import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.isConnectionFailure
import ru.rainedev.sirinmusic.strings
import ru.rainedev.sirinmusic.userMessage
import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.media.AudioManager
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.rainedev.sirinmusic.SirinApp
import ru.rainedev.sirinmusic.data.ApiException
import ru.rainedev.sirinmusic.data.Connectivity
import ru.rainedev.sirinmusic.data.LastPlaybackRecord
import ru.rainedev.sirinmusic.data.LocalLibraryStore
import ru.rainedev.sirinmusic.data.PlaybackState
import ru.rainedev.sirinmusic.data.MusikApi
import ru.rainedev.sirinmusic.data.RadioStart
import ru.rainedev.sirinmusic.data.ServerConnection
import ru.rainedev.sirinmusic.data.Settings
import ru.rainedev.sirinmusic.data.Track
import java.io.IOException
import java.util.UUID


/**
 * Мозг воспроизведения. Очередь не строится на клиенте: ответ /api/events
 * содержит next — сервер сам решает, что играть дальше, и так работает обучение
 * вкуса. Клиент обязан честно присылать track_start / track_end / skip.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class PlaybackController(
    private val context: Context,
    private val api: MusikApi,
    private val settings: Settings,
    private val library: LocalLibraryStore,
    private val outbox: PlaybackOutbox,
    private val connectivity: Connectivity,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _ui = MutableStateFlow(PlayerUi())
    val ui: StateFlow<PlayerUi> = _ui.asStateFlow()

    private val audioCache = (context.applicationContext as SirinApp).audioCache
    private val artworkCache = (context.applicationContext as SirinApp).artworkCache

    /** Поток идёт через кеш, когда кеширование включено; иначе — напрямую с сервера. */
    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    private val streamFactory = DataSource.Factory {
        val upstream = AuthenticatedDataSourceFactory(api).createDataSource()
        if (settings.cache.value.cacheMusic || !connectivity.isOnline()) {
            CacheDataSource(audioCache.cache, upstream, CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        } else upstream
    }

    private var loadJob: Job? = null
    private var prefetchJob: Job? = null
    private var trimJob: Job? = null
    private val PREFETCH_TRACKS = 3
    private var generation = 0

    private val prefetchFactory = AuthenticatedDataSourceFactory(api)
    private val startGate = PlaybackStartGate()
    private var ticker: Job? = null
    private var listenedSec = 0.0
    private var startedReported = false
    private var ownsPlayback = false
    private var sessionConnection = settings.snapshot()
    private var syncUnavailable = false
    private var queueOwnedLocally = false
    private var syncTicker: Job? = null
    private val syncMutex = Mutex()
    private val pendingClose = PendingPlaybackClose()
    private val failures = PlaybackFailures()
    private var deviceControlJob: Job? = null
    private var deviceControlConnection: ServerConnection? = null

    private val devicePlayback = object : DevicePlaybackCommands {
        override suspend fun playSession(sessionId: String, autoplay: Boolean) = playSessionForDevice(sessionId, autoplay)
        override suspend fun pausePlayback() = pauseForDevice()
        override suspend fun resumePlayback() = resumeForDevice()
        override suspend fun seekTo(positionSec: Double) = seekForDevice(positionSec)
        override suspend fun nextTrack() = nextForDevice()
        override suspend fun previousTrack() = previousForDevice()
        override suspend fun setVolume(level: Double) = volumeForDevice(level)
    }

    private val restorer = PlaybackRestorer(scope,
        readState = { api.playbackState().state },
        readSession = { api.now(it) },
        canRestore = { !queueOwnedLocally && !player.playWhenReady && _ui.value.canRefreshFromServer() &&
            !syncUnavailable && connectivity.isOnline() },
        onRestore = { restored ->
            val (saved, now, track) = restored
            val item = mediaItem(track)
            generation++ // Old pause saves/events must not overwrite the restored session.
            startGate.pause()
            _ui.update { it.copy(sessionId = now.sessionId, queue = if (now.fixed) now.tracks else now.queue,
                ratings = if (it.sessionId == now.sessionId) it.ratings else emptyMap(),
                ratingPending = if (it.sessionId == now.sessionId) it.ratingPending else emptySet(),
                contextIds = if (it.sessionId == now.sessionId) it.contextIds else emptyList(),
                queueIndex = now.index ?: -1, sourceKey = it.sourceKey.takeIf { _ -> it.sessionId == now.sessionId },
                fixed = now.fixed, mode = now.mode.orEmpty(), maturity = now.maturity) }
            installTrack(track, safePlaybackPosition(saved.positionSec, track.duration ?: 0.0), saved.listenedSec, resumed = true, item = item)
        },
        onUnavailable = { syncUnavailable = true },
        onError = { error ->
            if (error is ApiException && error.code != 404) _ui.update { it.copy(error = strings(R.string.playback_controller_7)) }
            // Offline startup keeps the local player idle.
        },
    )

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) setPlaying(false)
        }
    }

    init {
        ContextCompat.registerReceiver(context.applicationContext, noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        scope.launch {
            settings.cache.collect { cache ->
                if (!cache.cacheMusic || !cache.prefetchQueue) prefetchJob?.cancel()
            }
        }
    }

    val player: ExoPlayer by lazy { buildPlayer() }
    val sessionPlayer: SessionPlayer by lazy { SessionPlayer(this) }

    private fun buildPlayer(): ExoPlayer {
        // Bearer нужен и потоку: без него /api/stream отвечает 401.
        return ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(streamFactory))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also { it.addListener(PlayerEvents()) }
    }

    private inner class PlayerEvents : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
                startGate.pause()
            }
        }
        override fun onPlayerError(error: PlaybackException) {
            if (_ui.value.busy) {
                _ui.update { it.copy(error = strings(R.string.playback_controller_1, error.errorCodeName)) }
                return // A pending source change or close request owns the transition.
            }
            _ui.update { it.copy(error = strings(R.string.playback_controller_1, error.errorCodeName), busy = false) }
            val current = _ui.value.current ?: return
            if (player.currentMediaItem?.mediaId != current.key.toString()) return
            val mediaFailure = error.errorCode in setOf(
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            )
            when (failures.failed(mediaFailure, player.playWhenReady && startGate.allows(startGate.ticket))) {
                PlaybackFailureAction.SHOW_ERROR -> Unit
                PlaybackFailureAction.RETRY_COMPATIBLE -> {
                    val position = player.currentPosition.coerceAtLeast(0)
                    val item = player.currentMediaItem?.buildUpon()?.setUri(api.compatibleStreamUrl(current))?.build() ?: return
                    // Keep this impression, position and listening time; do not emit another track_start.
                    player.setMediaItem(item, position)
                    player.prepare()
                    player.play()
                    _ui.update { it.copy(error = null) }
                }
                PlaybackFailureAction.ADVANCE -> {
                    val expected = generation
                    scope.launch {
                        if (generation != expected) return@launch
                        if (useLocalQueue()) advanceLocal("track_end", "unplayable")
                        else reportAndAdvance("track_end", "unplayable")
                    }
                }
                PlaybackFailureAction.STOP -> {
                    startGate.pause()
                    player.pause()
                    _ui.update { it.copy(error = strings(R.string.playback_controller_2)) }
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _ui.update { it.copy(isPlaying = isPlaying) }
            if (isPlaying) { failures.playing(); startTicker(); startSyncTicker() }
            else {
                ticker?.cancel(); syncTicker?.cancel()
                if (ownsPlayback) syncOnce()
            }
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) {
                val expected = generation
                scope.launch {
                    if (generation != expected) return@launch
                    if (useLocalQueue()) advanceLocal("track_end") else reportAndAdvance("track_end")
                }
            }
        }
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            var cacheTicks = 0
            while (true) {
                val pos = player.currentPosition.coerceAtLeast(0) / 1000.0
                val dur = player.duration.let { if (it == C.TIME_UNSET) 0L else it } / 1000.0
                if (player.isPlaying) listenedSec += 0.5
                _ui.update { it.copy(positionSec = pos, durationSec = dur) }
                if (++cacheTicks >= 60) {
                    cacheTicks = 0
                    val cacheSettings = settings.cache.value
                    if (cacheSettings.cacheMusic && cacheSettings.limitBytes > 0 && trimJob?.isActive != true) {
                        trimJob = scope.launch { audioCache.trimTo(cacheSettings.limitBytes) }
                    }
                }
                delay(500)
            }
        }
    }

    // ---- запуск источников ----

    fun startRadio(seed: Long? = null) {
        load { api.startRadio(seed) }
    }

    fun playMix(kind: String, index: Int = 0, trackId: Long? = null) {
        load(mixCacheKey(kind), offline = { localMixSession(kind, index, trackId) }) { api.playMix(kind, index, trackId) }
    }

    fun playTracks(tracks: List<Track>, index: Int, name: String, source: String? = null) {
        val ids = tracks.map { it.key }.filter { it > 0 }
        load(source, offline = { localFixedSession(tracks, index, "listen") }) { api.playTracks(ids, index, name) }
    }

    fun reorderQueue(from: Int, to: Int) {
        val snapshot = _ui.value
        if (!snapshot.fixed) return
        val order = ru.rainedev.sirinmusic.ui.moveItem(snapshot.queue.indices.toList(), from, to)
        replaceQueue(order.map(snapshot.queue::get), order.indexOf(snapshot.queueIndex))
    }

    fun replaceQueue(tracks: List<Track>, index: Int? = null) {
        val snapshot = _ui.value
        if (!snapshot.fixed || tracks == snapshot.queue) return
        queueOwnedLocally = true
        restorer.cancel()
        val key = snapshot.current?.key
        val occurrence = snapshot.queue.take(snapshot.queueIndex.coerceAtLeast(0)).count { it.key == key }
        val nextIndex = index ?: tracks.indices.filter { tracks[it].key == key }.getOrNull(occurrence) ?: -1
        _ui.update { it.copy(queue = tracks, queueIndex = nextIndex) }
        scope.launch { persistPlayback() }
    }

    fun playTrack(trackId: Long) {
        val resumeIndex = fixedResumeIndex(_ui.value, trackId)
        if (resumeIndex != null) jumpToIndex(resumeIndex)
        else load(offline = { localTrackSession(trackId) }) { api.playTrack(trackId) }
    }
    fun playFavorite(trackId: Long) = load(offline = { localFavoritesSession(trackId) }) { api.playFavorite(trackId) }

    fun playArtist(artist: String) = load(offline = { localArtistSession(artist) }) { api.playArtist(artist) }

    fun playAlbum(artist: String, album: String) = load(offline = { localAlbumSession(artist, album) }) { api.playAlbum(artist, album) }
    fun playPlaylist(id: Long, index: Int = 0, trackId: Long? = null) =
        load(playlistCacheKey(id), offline = { localPlaylistSession(id, index, trackId) }) { api.playPlaylist(id, index, trackId) }
    fun setContexts(session: String, ids: List<String>) { _ui.update { if (it.sessionId == session) it.copy(contextIds = ids) else it } }
    fun setFavorites(ids: Set<Long>) { _ui.update { it.copy(favorites = ids) } }


    private fun load(source: String? = null, offline: (suspend () -> RadioStart)? = null, block: suspend () -> RadioStart) {
        restorer.cancel()
        loadJob?.cancel()
        generation++
        val requestGeneration = generation
        val startTicket = startGate.requestPlay()
        loadJob = scope.launch {
            _ui.update { it.copy(busy = true, error = null) }
            try {
                val reply = if (!connectivity.isOnline() && offline != null) offline() else try {
                    block()
                } catch (e: Exception) {
                    if (offline != null && e.isConnectionFailure()) offline() else throw e
                }
                if (generation != requestGeneration) return@launch
                val current = reply.current?.takeIf { it.key > 0 && it.ready }
                    ?: reply.tracks.firstOrNull { it.key > 0 && it.ready }
                    ?: reply.queue.firstOrNull { it.key > 0 && it.ready }
                if (current == null) {
                    _ui.update { it.copy(busy = false, error = strings(R.string.playback_controller_3)) }
                    return@launch
                }
                if (!ensurePlayable(current)) {
                    _ui.update { it.copy(busy = false, error = strings(R.string.offline_track_unavailable)) }
                    return@launch
                }
                val item = mediaItem(current)
                queueOwnedLocally = false
                _ui.update { it.copy(
                    sourceKey = source, queueIndex = reply.index ?: -1,
                    sessionId = reply.sessionId ?: it.sessionId,
                    contextIds = emptyList(),
                    queue = if (reply.fixed) reply.tracks else reply.queue,
                    fixed = reply.fixed,
                    ended = false,
                    ratings = emptyMap(),
                    ratingPending = emptySet(),
                    maturity = reply.maturity ?: it.maturity,
                    mode = reply.mode ?: it.mode,
                    busy = false,
                ) }
                play(current, startTicket, item)
                prefetchQueue()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation == requestGeneration) _ui.update { it.copy(busy = false, error = e.userMessage()) }
            }
        }
    }

    // ---- управление ----

    fun dismissError(message: String) {
        _ui.update { if (it.error == message) it.copy(error = null) else it }
    }

    fun togglePlay() = setPlaying(!player.playWhenReady)

    fun setPlaying(playing: Boolean) {
        restorer.cancel()
        if (!playing) {
            startGate.pause()
            if (_ui.value.current != null) {
                val wasPlaying = player.isPlaying
                player.pause()
                if (!wasPlaying && ownsPlayback) syncOnce()
            }
            return
        }
        if (_ui.value.busy) return
        if (_ui.value.ended) {
            val snapshot = _ui.value
            if (snapshot.fixed && useLocalQueue()) {
                val first = OfflineQueueEngine.nextPlayableIndex(snapshot.queue, 0, ::ensurePlayable, wrap = false)
                if (first != null) jumpToIndex(first)
                else _ui.update { it.copy(error = strings(R.string.offline_track_unavailable)) }
            } else if (snapshot.fixed && snapshot.sessionId != null) jumpToIndex(0)
            else snapshot.current?.let { playTrack(it.key) }
            return
        }
        val current = _ui.value.current ?: return
        if (!ensurePlayable(current)) {
            _ui.update { it.copy(error = strings(R.string.offline_track_unavailable)) }
            return
        }
        beginPlayback(generation, startGate.requestPlay())
    }

    fun seekTo(sec: Double) {
        restorer.cancel()
        val position = safePlaybackPosition(sec, _ui.value.durationSec)
        player.seekTo((position * 1000).toLong())
        _ui.update { it.copy(positionSec = position) }
        if (ownsPlayback) syncOnce()
        else scope.launch { persistPlayback() }
    }

    fun skip() = scope.launch {
        if (useLocalQueue()) advanceLocal("skip") else reportAndAdvance("skip")
    }

    fun previous() = scope.launch {
        try { performPrevious(strict = false) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { _ui.update { it.copy(error = e.userMessage()) } }
    }

    private data class AdvanceOutcome(val trackId: Long, val ended: Boolean)

    private suspend fun performPrevious(strict: Boolean): AdvanceOutcome {
        val snapshot = _ui.value
        val session = snapshot.sessionId ?: if (strict) throw DeviceCommandError("nothing_playing")
            else return AdvanceOutcome(snapshot.current?.key ?: 0, snapshot.ended)
        if (snapshot.busy) {
            if (strict) throw DeviceCommandError("busy")
            return AdvanceOutcome(snapshot.current?.key ?: 0, snapshot.ended)
        }
        restorer.cancel()
        if (useLocalQueue()) {
            previousLocal(strict)
            return AdvanceOutcome(_ui.value.current?.key ?: 0, _ui.value.ended)
        }
        val requestGeneration = generation
        // Navigation preserves play/pause intent, including a pause while /previous is pending.
        val startTicket = startGate.ticket
        _ui.update { it.copy(busy = true, error = null) }
        try {
            val first = snapshot.fixed && snapshot.repeatAll && snapshot.queue.size > 1 &&
                snapshot.queueIndex == 0
            val reply = if (first) api.jumpIndex(session, snapshot.queue.lastIndex) else api.previous(session)
            if (strict && requestGeneration != generation) throw DeviceCommandError("busy")
            var outcome = AdvanceOutcome(reply.current?.key ?: snapshot.current?.key ?: 0, false)
            if (requestGeneration == generation) {
                val nextTrack = reply.current
                if (nextTrack == null) {
                    if (strict) throw DeviceCommandError("nothing_playing")
                } else {
                    val item = mediaItem(nextTrack)
                    _ui.update { it.copy(queue = if (reply.fixed) reply.tracks else reply.queue, fixed = reply.fixed, queueIndex = reply.index ?: -1) }
                    if (strict) playAndWait(nextTrack, startTicket, item) else play(nextTrack, startTicket, item)
                    outcome = AdvanceOutcome(_ui.value.current?.key ?: nextTrack.key, _ui.value.ended)
                }
            }
            return outcome
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (strict) throw e
            if (requestGeneration == generation) {
                if (e.isConnectionFailure()) previousLocal()
                else _ui.update { it.copy(error = e.userMessage()) }
            }
            return AdvanceOutcome(_ui.value.current?.key ?: 0, _ui.value.ended)
        } finally {
            if (requestGeneration == generation) _ui.update { it.copy(busy = false) }
        }
    }

    fun like() { _ui.value.current?.let { rate(it.key, "like") } }
    fun dislike() { _ui.value.current?.let { rate(it.key, "dislike") } }

    /** Повтор трека использует ExoPlayer; повтор списка возвращает серверную сессию к началу. */
    fun toggleRepeat() {
        val snapshot = _ui.value
        val one = !snapshot.repeatOne && !snapshot.repeatAll
        val all = snapshot.repeatOne && snapshot.fixed
        player.repeatMode = if (one) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        _ui.update { it.copy(repeatOne = one, repeatAll = all) }
        scope.launch { persistPlayback() }
    }

    fun rate(id: Long, type: String) {
        require(type == "like" || type == "dislike")
        val snapshot = _ui.value
        val session = snapshot.sessionId ?: return
        if (!snapshot.hasServerSession || id in snapshot.ratingPending || snapshot.ratings[id] == type) return
        restorer.cancel()
        val current = snapshot.current?.takeIf { it.key == id }
        val requestGeneration = generation
        _ui.update { it.copy(ratingPending = it.ratingPending + id) }
        scope.launch {
            var confirmed: String? = null
            try {
                val reply = api.event(type, id, session, current?.impressionId,
                    if (current != null) snapshot.positionSec else 0.0,
                    if (current != null) snapshot.durationSec else 0.0,
                    if (current != null) listenedSec else 0.0)
                confirmed = reply.rating ?: type.takeUnless { reply.ignored }
                if (generation == requestGeneration) applyQueue(reply)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (generation == requestGeneration) _ui.update { it.copy(error = e.userMessage()) } }
            finally { _ui.update { it.finishRating(session, id, confirmed) } }
        }
    }

    fun jumpTo(trackId: Long) = jump(trackId = trackId)
    fun jumpToIndex(index: Int) = jump(index = index)
    private fun jump(trackId: Long? = null, index: Int? = null) {
        if (_ui.value.busy) return
        restorer.cancel()
        if (useLocalQueue()) {
            jumpLocal(trackId, index, startGate.requestPlay())
            return
        }
        val session = _ui.value.sessionId ?: return
        val requestGeneration = generation
        val startTicket = startGate.requestPlay()
        _ui.update { it.copy(busy = true, error = null) }
        scope.launch {
            try {
                val reply = if (index != null) api.jumpIndex(session, index) else api.jump(session, requireNotNull(trackId))
                if (requestGeneration == generation) {
                    val item = reply.current?.let(::mediaItem)
                    _ui.update { it.copy(queue = if (reply.fixed) reply.tracks else reply.queue, fixed = reply.fixed, queueIndex = reply.index ?: index ?: -1) }
                    reply.current?.let { play(it, startTicket, requireNotNull(item)) }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (requestGeneration == generation) {
                    if (e.isConnectionFailure()) jumpLocal(trackId, index, startTicket)
                    else _ui.update { it.copy(error = e.userMessage()) }
                }
            }
            finally { if (requestGeneration == generation) _ui.update { it.copy(busy = false) } }
        }
    }

    private fun sendSimple(type: String) {
        val snapshot = _ui.value
        if (!snapshot.hasServerSession) return
        val cur = snapshot.current ?: return
        val requestGeneration = generation
        val event = PlaybackEventRecord(type, cur.key, snapshot.sessionId, cur.impressionId,
            snapshot.positionSec, snapshot.durationSec, listenedSec, UUID.randomUUID().toString())
        val profile = library.profileDir
        val queue = outbox.scoped(profile)
        scope.launch {
            if (!connectivity.isOnline()) {
                enqueueEvent(queue, event)
                return@launch
            }
            runCatching { event.send(api) }
                .onSuccess { if (generation == requestGeneration) applyQueue(it) }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    if (profile == library.profileDir && e.isConnectionFailure()) enqueueEvent(queue, event)
                    else if (generation == requestGeneration) _ui.update { it.copy(error = e.userMessage()) }
                }
        }
    }

    /** Only skip/end advance a session; ratings leave the current track in place. */
    private suspend fun reportAndAdvance(
        type: String,
        reason: String = if (type == "skip") "skipped" else "completed",
        forDevice: Boolean = false,
    ): AdvanceOutcome? {
        val snapshot = _ui.value
        val cur = snapshot.current
        if (cur == null) {
            if (forDevice) throw DeviceCommandError("nothing_playing")
            return null
        }
        if (snapshot.busy) {
            if (forDevice) throw DeviceCommandError("busy")
            return null
        }
        restorer.cancel()
        val requestGeneration = generation
        val startTicket = startGate.ticket
        _ui.update { it.copy(busy = true, error = null) }
        try {
            if (!saveRemoteState(!ownsPlayback, requestGeneration, strict = forDevice)) {
                if (forDevice) throw DeviceCommandError("sync_failed")
                return null
            }
            ownsPlayback = true
            val event = pendingClose.event(type, snapshot.sessionId, cur, snapshot.positionSec,
                snapshot.durationSec, listenedSec, reason)
            val reply = event.toRecord().send(api)
            if (requestGeneration != generation) {
                if (forDevice) throw DeviceCommandError("busy")
                return null
            }
            val action = advanceAction(reply, snapshot.fixed, cur)
            val nextItem = if (action == AdvanceAction.PLAY_NEXT) mediaItem(requireNotNull(reply.next)) else null
            applyQueue(reply)
            when (action) {
                AdvanceAction.PLAY_NEXT -> {
                    val next = requireNotNull(reply.next)
                    if (forDevice) playAndWait(next, startTicket, requireNotNull(nextItem))
                    else play(next, startTicket, requireNotNull(nextItem))
                }
                AdvanceAction.STOP -> {
                    if (snapshot.fixed && snapshot.repeatAll && snapshot.sessionId != null) {
                        val restart = api.jumpIndex(snapshot.sessionId, 0)
                        if (requestGeneration != generation) return AdvanceOutcome(_ui.value.current?.key ?: 0, _ui.value.ended)
                        val first = restart.current ?: error("Empty fixed list")
                        val firstItem = mediaItem(first)
                        _ui.update { it.copy(queue = restart.tracks, fixed = restart.fixed, queueIndex = 0) }
                        if (forDevice) playAndWait(first, startTicket, firstItem)
                        else {
                            play(first, startTicket, firstItem)
                            prefetchQueue()
                        }
                    } else {
                        player.pause()
                        _ui.update { it.copy(ended = true, isPlaying = false) }
                        persistPlayback()
                    }
                }
                AdvanceAction.START_RADIO -> if (startGate.allows(startTicket)) startRadio()
                AdvanceAction.KEEP_CURRENT -> Unit // Duplicate close: never seek/restart the same impression.
            }
            return AdvanceOutcome(_ui.value.current?.key ?: 0, _ui.value.ended)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (forDevice) throw e
            if (requestGeneration == generation) {
                if (e.isConnectionFailure()) advanceLocal(type, reason)
                else _ui.update { it.copy(error = e.userMessage()) }
            }
            return null
        } finally {
            if (requestGeneration == generation) _ui.update { it.copy(busy = false) }
        }
    }

    private fun applyQueue(reply: ru.rainedev.sirinmusic.data.EventReply) {
        _ui.update {
            it.copy(
                sessionId = reply.sessionId ?: it.sessionId,
                queueIndex = if (queueOwnedLocally) it.queueIndex else reply.index ?: it.queueIndex,
                queue = if (queueOwnedLocally) it.queue
                    else if (reply.fixed || it.fixed) reply.tracks ?: it.queue else reply.queue,
                maturity = reply.maturity ?: it.maturity,
            )
        }
        prefetchQueue()
    }

    /** Для радио очередь уже начинается со следующего трека. */
    private fun prefetchQueue() {
        prefetchJob?.cancel()
        val cache = settings.cache.value
        if (!connectivity.isOnline() || !cache.cacheMusic || !cache.prefetchQueue) return
        val snapshot = _ui.value
        val offset = if (snapshot.fixed) snapshot.queueIndex + 1 else 0
        val upcoming = snapshot.queue.asSequence().drop(offset.coerceAtLeast(0))
            .filter { it.ready && it.key > 0 }.take(PREFETCH_TRACKS).toList()
        if (upcoming.isEmpty()) return
        prefetchJob = scope.launch(Dispatchers.IO) {
            upcoming.forEach { track ->
                ensureActive()
                listOf(96, 640).forEach { width ->
                    ensureActive()
                    val path = track.artworkPath
                    val art = runCatching { api.url(path) + (if (path.contains('?')) "&" else "?") + "w=$width" }.getOrNull()
                    if (art != null) runCatching { artworkCache.ensure(api.client, art, path, width) }
                }
            }
            for (track in upcoming) {
                ensureActive()
                if (!settings.cache.value.cacheMusic || !settings.cache.value.prefetchQueue) return@launch
                try {
                    if (fullyCached(track)) continue
                    audioCache.download(streamUrl(track), prefetchFactory)
                    audioCache.trimTo(settings.cache.value.limitBytes)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* Предзагрузка не прерывает основной поток. */ }
            }
        }
    }

    private fun play(track: Track, startTicket: Long, item: MediaItem = mediaItem(track)) {
        generation++
        installTrack(track, 0.0, 0.0, resumed = false, item = item)
        if (startGate.allows(startTicket)) beginPlayback(generation, startTicket)
    }

    private suspend fun playAndWait(track: Track, startTicket: Long, item: MediaItem = mediaItem(track)) {
        generation++
        installTrack(track, 0.0, 0.0, resumed = false, item = item)
        val expected = generation
        _ui.update { it.copy(busy = true, error = null) }
        try {
            if (!startGate.allows(startTicket)) {
                if (!saveRemoteState(true, expected, playing = false, strict = true)) throw DeviceCommandError("sync_failed")
                ownsPlayback = true
                return
            }
            if (!startPlaybackNow(expected, startTicket, strict = true)) throw DeviceCommandError("playback_failed")
        } finally {
            if (generation == expected) _ui.update { it.copy(busy = false) }
        }
    }

    private fun mediaItem(track: Track): MediaItem {
        require(track.key > 0 && track.ready) { strings(R.string.playback_controller_3) }
        val connection = settings.snapshot()
        val artwork = try {
            val uri = android.net.Uri.parse(api.url(track.artworkPath, connection))
            if (uri.getQueryParameter("w") == null) uri.buildUpon().appendQueryParameter("w", "640").build() else uri
        } catch (_: IllegalArgumentException) {
            // Неверная ссылка на обложку не должна мешать воспроизведению.
            null
        }
        // Метаданные нужны не для UI, а для экрана блокировки и шторки.
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title.orEmpty())
            .setArtist(track.artist.orEmpty())
            .setAlbumTitle(track.album.orEmpty())
            .setArtworkUri(artwork)
            .build()
        return MediaItem.Builder()
            .setUri(api.url(track.streamPath, connection))
            .setMediaId(track.key.toString())
            .setMediaMetadata(metadata)
            .build()
    }

    private fun installTrack(track: Track, position: Double, listened: Double, resumed: Boolean,
                             item: MediaItem = mediaItem(track), ended: Boolean = false) {
        sessionConnection = settings.snapshot()
        audioCache.playingKey = streamUrl(track)
        pendingClose.clear()
        failures.newTrack()
        ownsPlayback = false
        syncTicker?.cancel()
        listenedSec = listened.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        startedReported = resumed
        _ui.update { it.copy(current = track, positionSec = position, durationSec = track.duration ?: 0.0,
            queueIndex = OfflineQueueEngine.currentIndex(it.queue, track, it.queueIndex),
            ended = ended, busy = false) }

        player.playWhenReady = false
        player.setMediaItem(item, (position * 1000).toLong())
        if (!ended) player.prepare()
        scope.launch { persistPlayback() }
    }

    private fun beginPlayback(expectedGeneration: Int, startTicket: Long) {
        _ui.update { it.copy(busy = true, error = null) }
        scope.launch {
            try {
                startPlaybackNow(expectedGeneration, startTicket, strict = false)
            } finally {
                if (generation == expectedGeneration) _ui.update { it.copy(busy = false) }
            }
        }
    }

    private suspend fun startPlaybackNow(expectedGeneration: Int, startTicket: Long, strict: Boolean): Boolean {
        if (!startGate.allows(startTicket)) return false
        if (saveRemoteState(true, expectedGeneration, playing = true, strict = strict) && generation == expectedGeneration) {
            ownsPlayback = true
            if (startGate.allows(startTicket)) {
                // An error leaves ExoPlayer idle. An explicit Play must prepare it again.
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.play()
                startPlaybackService()
                if (!startedReported) { startedReported = true; sendSimple("track_start") }
                return true
            } else {
                // A disconnect/pause arrived while the claim was in flight.
                saveRemoteState(false, expectedGeneration, playing = false)
            }
        }
        return false
    }

    private fun startSyncTicker() {
        syncTicker?.cancel()
        syncTicker = scope.launch {
            while (player.isPlaying && ownsPlayback) {
                delay(5000)
                if (player.isPlaying && ownsPlayback) saveRemoteState(false, generation)
            }
        }
    }

    private fun syncOnce() {
        val expected = generation
        scope.launch { if (ownsPlayback) saveRemoteState(false, expected) }
    }

    private suspend fun saveRemoteState(
        claim: Boolean,
        expected: Int,
        playing: Boolean = player.isPlaying,
        strict: Boolean = false,
    ): Boolean =
        syncMutex.withLock {
            if (generation != expected) return@withLock false
            val snapshot = _ui.value
            val current = snapshot.current ?: return@withLock false
            if (snapshot.sessionId?.startsWith(LOCAL_SESSION_PREFIX) == true) {
                persistPlayback()
                return@withLock !strict && generation == expected
            }
            if (syncUnavailable) {
                if (!playing) persistPlayback()
                return@withLock !strict && generation == expected
            }
            val state = PlaybackState(snapshot.sessionId.orEmpty(), current.key,
                safePlaybackPosition(player.currentPosition / 1000.0, snapshot.durationSec),
                listenedSec, playing, settings.clientId, deviceId = androidDeviceId(settings.clientId))
            try {
                if (!connectivity.isOnline()) throw IOException("offline")
                val result = api.savePlaybackState(state, claim)
                if (generation != expected) return@withLock false
                // Даже при потере владения старый heartbeat больше не актуален.
                try { outbox.scoped(library.profileDir).discardSavedState() }
                catch (_: IOException) { /* Запись на сервер уже завершена. */ }
                if (generation != expected) return@withLock false
                if (!result.ok) {
                    ownsPlayback = false
                    startGate.pause()
                    generation++
                    player.pause()
                    syncTicker?.cancel()
                    _ui.update { it.copy(busy = false, error = strings(R.string.playback_controller_4)) }
                    false
                } else {
                    if (!playing) persistPlayback()
                    generation == expected
                }
            } catch (e: CancellationException) { throw e }
            catch (e: ApiException) {
                if (generation != expected) false
                else if (e.code == 404) { syncUnavailable = true; !strict }
                else {
                    if (generation == expected) _ui.update { it.copy(error = strings(R.string.playback_controller_5, e.message)) }
                    if (strict) throw DeviceCommandError("sync_failed")
                    false
                }
            } catch (e: Exception) {
                if (generation != expected) return@withLock false
                if (!strict && (e.isConnectionFailure() || !connectivity.isOnline())) {
                    try { outbox.scoped(library.profileDir).saveState(state) }
                    catch (_: IOException) { /* Не прерывать музыку при заполнении диска. */ }
                    if (generation != expected) return@withLock false
                    persistPlayback()
                    return@withLock generation == expected
                }
                if (generation == expected) _ui.update { it.copy(error = strings(R.string.playback_controller_6)) }
                if (strict) throw DeviceCommandError("sync_failed")
                false
            }
        }

    /** Restore once while idle; no autoplay, claim, or duplicate listening event. */
    fun restoreIfIdle(refreshPaused: Boolean = false) {
        if (_ui.value.current != null && !refreshPaused) return
        val expected = generation
        scope.launch {
            restoreLocalIfIdle()
            if (generation == expected && connectivity.isOnline()) restorer.request { generation == expected }
        }
    }

    suspend fun flushOutbox(client: MusikApi) {
        if (!connectivity.isOnline()) return
        flushPlaybackOutbox(client)
    }

    // ---- MCP / remote device control ----

    fun startDeviceControl() {
        val connection = settings.snapshot()
        if (!settings.isConfigured) {
            stopDeviceControl()
            return
        }
        if (deviceControlJob?.isActive == true && deviceControlConnection == connection) return
        stopDeviceControl()
        deviceControlConnection = connection
        val bound = MusikApi(connection)
        val client = object : DeviceControlApi {
            override suspend fun registerDevice(deviceId: String, name: String, kind: String, capabilities: List<String>) =
                bound.registerDevice(deviceId, name, kind, capabilities)
            override suspend fun pollDeviceCommands(deviceId: String, waitSeconds: Int) =
                bound.pollDeviceCommands(deviceId, waitSeconds)
            override suspend fun ackDeviceCommand(deviceId: String, commandId: String, ok: Boolean, error: String, result: String?) =
                bound.ackDeviceCommand(deviceId, commandId, ok, error, result)
        }
        val control = DeviceControl(
            api = client,
            deviceId = androidDeviceId(connection.clientId),
            deviceName = androidDeviceName(),
            stillCurrent = { settings.snapshot() == connection },
            execute = { command -> executeDeviceCommand(command, devicePlayback) },
            journal = library.profileDir.resolve("device-acks.json"),
        )
        deviceControlJob = scope.launch {
            try { control.run() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Background polling failures are retried inside DeviceControl. */ }
        }
    }

    fun stopDeviceControl() {
        deviceControlJob?.cancel()
        deviceControlJob = null
        deviceControlConnection = null
    }

    private fun androidDeviceName(): String {
        val model = runCatching { android.os.Build.MODEL }.getOrNull()?.trim().orEmpty()
        return ("Sirin Music" + if (model.isEmpty()) " · Android" else " · $model").take(100)
    }

    private suspend fun playSessionForDevice(sessionId: String, autoplay: Boolean): DeviceCommandResult {
        val now = api.now(sessionId)
        val track = now.current?.takeIf { it.key > 0 && it.ready }
            ?: throw DeviceCommandError("nothing_playing")
        restorer.cancel()
        loadJob?.cancel()
        prefetchJob?.cancel()
        generation++
        val expected = generation
        val startTicket = if (autoplay) startGate.requestPlay() else {
            startGate.pause()
            startGate.ticket
        }
        val resolvedSession = now.sessionId ?: sessionId
        queueOwnedLocally = false
        _ui.update {
            it.copy(
                sessionId = resolvedSession,
                sourceKey = null, queueIndex = now.index ?: -1,
                contextIds = emptyList(),
                queue = if (now.fixed) now.tracks else now.queue,
                fixed = now.fixed,
                ended = false,
                ratings = emptyMap(),
                ratingPending = emptySet(),
                maturity = now.maturity ?: it.maturity,
                mode = now.mode ?: it.mode.orEmpty(),
                error = null,
            )
        }
        val item = mediaItem(track)
        installTrack(track, 0.0, 0.0, resumed = false, item = item)
        if (autoplay) {
            _ui.update { it.copy(busy = true, error = null) }
            try {
                if (!startPlaybackNow(expected, startTicket, strict = true)) throw DeviceCommandError("playback_failed")
            } finally {
                if (generation == expected) _ui.update { it.copy(busy = false) }
            }
        } else {
            val saved = saveRemoteState(true, expected, playing = false, strict = true)
            if (!saved) throw DeviceCommandError("sync_failed")
            ownsPlayback = true
        }
        prefetchQueue()
        val current = _ui.value.current ?: track
        return DeviceCommandResult(mapOf(
            "session_id" to resolvedSession,
            "track_id" to current.key,
            "playing" to autoplay,
            "position_sec" to safePlaybackPosition(player.currentPosition / 1000.0, _ui.value.durationSec),
        ))
    }

    private suspend fun pauseForDevice(): DeviceCommandResult {
        restorer.cancel()
        startGate.pause()
        val snapshot = _ui.value
        val current = snapshot.current
        player.pause()
        _ui.update { it.copy(isPlaying = false) }
        if (current != null && ownsPlayback) {
            if (!saveRemoteState(false, generation, playing = false, strict = true)) throw DeviceCommandError("sync_failed")
        }
        val position = safePlaybackPosition(player.currentPosition / 1000.0, snapshot.durationSec)
        return DeviceCommandResult(mapOf(
            "playing" to false,
            "track_id" to (current?.key ?: 0L),
            "position_sec" to position,
        ))
    }

    private suspend fun resumeForDevice(): DeviceCommandResult {
        restorer.cancel()
        val snapshot = _ui.value
        val current = snapshot.current?.takeIf { it.key > 0 && it.ready }
            ?: throw DeviceCommandError("nothing_playing")
        val requestGeneration = generation
        val startTicket = startGate.requestPlay()
        _ui.update { it.copy(busy = true, error = null) }
        try {
            if (player.playbackState == Player.STATE_ENDED) {
                player.seekTo(0)
                _ui.update { it.copy(positionSec = 0.0, ended = false) }
            }
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            if (!startPlaybackNow(requestGeneration, startTicket, strict = true)) {
                throw DeviceCommandError("playback_failed")
            }
            val active = _ui.value.current ?: current
            return DeviceCommandResult(mapOf(
                "playing" to true,
                "track_id" to active.key,
                "position_sec" to safePlaybackPosition(player.currentPosition / 1000.0, _ui.value.durationSec),
            ))
        } finally {
            if (generation == requestGeneration) _ui.update { it.copy(busy = false) }
        }
    }

    private suspend fun seekForDevice(positionSec: Double): DeviceCommandResult {
        val snapshot = _ui.value
        val current = snapshot.current ?: throw DeviceCommandError("nothing_playing")
        restorer.cancel()
        val duration = snapshot.durationSec.takeIf { it.isFinite() && it > 0.0 }
            ?: player.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.div(1000.0)
            ?: 0.0
        val position = safePlaybackPosition(positionSec, duration)
        player.seekTo((position * 1000).toLong())
        _ui.update { it.copy(positionSec = position) }
        if (ownsPlayback) {
            if (!saveRemoteState(false, generation, playing = player.isPlaying, strict = true)) throw DeviceCommandError("sync_failed")
        }
        return DeviceCommandResult(mapOf(
            "position_sec" to position,
            "track_id" to current.key,
        ))
    }

    private suspend fun nextForDevice(): DeviceCommandResult {
        if (_ui.value.current == null || _ui.value.sessionId.isNullOrBlank()) {
            throw DeviceCommandError("nothing_playing")
        }
        val outcome = if (useLocalQueue()) {
            if (_ui.value.busy) throw DeviceCommandError("busy")
            advanceLocal("skip", strict = true)
            AdvanceOutcome(_ui.value.current?.key ?: 0, _ui.value.ended)
        } else reportAndAdvance("skip", forDevice = true) ?: throw DeviceCommandError("nothing_playing")
        return DeviceCommandResult(mapOf(
            "track_id" to outcome.trackId,
            "ended" to outcome.ended,
        ))
    }

    private suspend fun previousForDevice(): DeviceCommandResult {
        if (_ui.value.current == null || _ui.value.sessionId.isNullOrBlank()) {
            throw DeviceCommandError("nothing_playing")
        }
        val outcome = performPrevious(strict = true)
        return DeviceCommandResult(mapOf("track_id" to outcome.trackId))
    }

    private suspend fun volumeForDevice(level: Double): DeviceCommandResult {
        val value = if (level.isFinite()) level.coerceIn(0.0, 1.0) else 0.0
        player.volume = value.toFloat()
        return DeviceCommandResult(mapOf("volume" to value))
    }

    fun stop(connection: ServerConnection = sessionConnection) {
        pendingClose.clear()
        failures.reset()
        startGate.pause()
        val snapshot = _ui.value
        val stoppedState = snapshot.current?.takeIf {
            ownsPlayback && !syncUnavailable && snapshot.sessionId?.startsWith(LOCAL_SESSION_PREFIX) != true
        }?.let {
            PlaybackState(snapshot.sessionId.orEmpty(), it.key,
                safePlaybackPosition(player.currentPosition / 1000.0, snapshot.durationSec),
                listenedSec, false, connection.clientId, deviceId = androidDeviceId(connection.clientId))
        }
        val stoppedConnection = connection
        generation++
        val expected = generation
        if (stoppedState != null) scope.launch {
            syncMutex.withLock {
                if (generation == expected) {
                    try { MusikApi(stoppedConnection).savePlaybackState(stoppedState, false) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* Logout/stop is local even when the server is unavailable. */ }
                }
            }
        }
        loadJob?.cancel()
        restorer.cancel()
        prefetchJob?.cancel()
        ownsPlayback = false
        syncTicker?.cancel()
        syncUnavailable = false
        player.stop()
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.clearMediaItems()
        audioCache.playingKey = null
        ticker?.cancel()
        queueOwnedLocally = false
        _ui.value = PlayerUi()
        val previous = library.profileDir
        scope.launch { library.clearLastPlayback(previous) }
    }

    private fun startPlaybackService() {
        try {
            ContextCompat.startForegroundService(context, Intent(context, PlaybackService::class.java))
        } catch (_: RuntimeException) {
            // A remote command can start playback while the app is in the background;
            // the player still runs, but Android may decline the foreground service start.
        }
    }

    private fun useLocalQueue() = queueOwnedLocally || !connectivity.isOnline() || _ui.value.sessionId?.startsWith(LOCAL_SESSION_PREFIX) == true

    private fun streamUrl(track: Track) = api.url(track.streamPath)

    private fun fullyCached(track: Track) = runCatching { audioCache.isFullyCached(streamUrl(track)) }.getOrDefault(false)

    private fun ensurePlayable(track: Track) = canStartTrack(connectivity.isOnline(), fullyCached(track), settings.cache.value.cacheMusic)

    private suspend fun persistPlayback() {
        val snapshot = _ui.value
        val current = snapshot.current ?: return
        try {
            library.saveLastPlayback(LastPlaybackRecord(
                sessionId = snapshot.sessionId,
                current = current,
                queue = snapshot.queue,
                queueIndex = snapshot.queueIndex,
                localOrder = queueOwnedLocally,
                sourceKey = snapshot.sourceKey,
                fixed = snapshot.fixed,
                mode = snapshot.mode,
                positionSec = snapshot.positionSec,
                listenedSec = listenedSec,
                ended = snapshot.ended,
                repeatOne = snapshot.repeatOne,
                repeatAll = snapshot.repeatAll,
            ))
        } catch (_: IOException) {
            // Сбой записи снимка (например, нет места) не останавливает воспроизведение.
        }
    }

    private suspend fun restoreLocalIfIdle() {
        if (_ui.value.current != null) return
        val expected = generation
        val saved = library.lastPlayback() ?: return
        if (generation != expected || _ui.value.current != null || _ui.value.busy) return
        val track = saved.current?.takeIf { it.key > 0 && it.ready } ?: return
        val item = mediaItem(track)
        startGate.pause()
        queueOwnedLocally = saved.localOrder
        _ui.update { it.copy(sessionId = saved.sessionId, queue = saved.queue, fixed = saved.fixed,
            queueIndex = saved.queueIndex, sourceKey = saved.sourceKey,
            mode = saved.mode, ended = saved.ended, repeatOne = saved.repeatOne, repeatAll = saved.repeatAll) }
        player.repeatMode = if (saved.repeatOne) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        installTrack(track, safePlaybackPosition(saved.positionSec, track.duration ?: 0.0), saved.listenedSec,
            resumed = true, item = item, ended = saved.ended)
    }

    private suspend fun localMixSession(kind: String, index: Int, trackId: Long?): RadioStart {
        val collection = library.collection(mixCacheKey(kind)) ?: error(strings(R.string.offline_need_server))
        val tracks = collection.tracks.filter { it.ready && it.key > 0 && fullyCached(it) }
        val start = OfflineQueueEngine.selectedIndex(tracks, index, trackId) ?: error(strings(R.string.offline_track_unavailable))
        return localFixedSession(tracks, start, kind)
    }

    private suspend fun localPlaylistSession(id: Long, index: Int, trackId: Long?): RadioStart {
        val playlist = library.playlist(id) ?: error(strings(R.string.offline_need_server))
        val tracks = playlist.tracks.map { it.asTrack() }.filter { it.ready && it.key > 0 && fullyCached(it) }
        val start = OfflineQueueEngine.selectedIndex(tracks, index, trackId) ?: error(strings(R.string.offline_track_unavailable))
        return localFixedSession(tracks, start, "playlist")
    }

    private suspend fun localFavoritesSession(trackId: Long): RadioStart {
        val tracks = library.favorites()?.tracks?.map { it.asTrack() }?.filter { it.ready && it.key > 0 && fullyCached(it) }.orEmpty()
        val index = OfflineQueueEngine.selectedIndex(tracks, 0, trackId) ?: error(strings(R.string.offline_track_unavailable))
        return localFixedSession(tracks, index, "favorites")
    }

    private suspend fun localArtistSession(artist: String): RadioStart {
        val tracks = library.catalog()?.tracks.orEmpty().filter { it.ready && it.artist == artist && fullyCached(it) }
        return localFixedSession(tracks, 0, "artist")
    }

    private suspend fun localAlbumSession(artist: String, album: String): RadioStart {
        val tracks = library.catalog()?.tracks.orEmpty().filter { it.ready && it.artist == artist && it.album == album && fullyCached(it) }
        return localFixedSession(tracks, 0, "album")
    }

    private suspend fun localTrackSession(trackId: Long): RadioStart {
        val track = library.catalog()?.tracks?.firstOrNull { it.key == trackId }
            ?: library.favorites()?.tracks?.map { it.asTrack() }?.firstOrNull { it.key == trackId }
            ?: error(strings(R.string.offline_track_unavailable))
        return localFixedSession(listOf(track), 0, "track")
    }

    private fun localFixedSession(tracks: List<Track>, index: Int, mode: String): RadioStart {
        val playable = tracks.filter { it.ready && it.key > 0 }
        val start = OfflineQueueEngine.nextPlayableIndex(playable, index, ::ensurePlayable, wrap = false)
            ?: error(strings(R.string.offline_track_unavailable))
        return RadioStart(sessionId = LOCAL_SESSION_PREFIX + UUID.randomUUID(), current = playable[start], index = start, tracks = playable,
            queue = playable, fixed = true, mode = mode)
    }

    private suspend fun advanceLocal(type: String, reason: String = if (type == "skip") "skipped" else "completed", strict: Boolean = false) {
        val snapshot = _ui.value
        val current = snapshot.current ?: return
        val expected = generation
        val ticket = startGate.ticket
        if (snapshot.hasServerSession) {
            val event = pendingClose.event(type, snapshot.sessionId, current, snapshot.positionSec,
                snapshot.durationSec, listenedSec, reason)
            enqueueEvent(outbox.scoped(library.profileDir), event.toRecord())
        }
        if (generation != expected) {
            if (strict) throw DeviceCommandError("busy")
            return
        }
        val nextIndex = OfflineQueueEngine.nextIndex(snapshot.queue, current, snapshot.repeatAll, snapshot.queueIndex)
        val index = nextIndex?.let { OfflineQueueEngine.nextPlayableIndex(snapshot.queue, it, ::ensurePlayable, snapshot.repeatAll) }
        if (index == null) {
            player.pause()
            _ui.update { it.copy(ended = true, busy = false) }
            persistPlayback()
            return
        }
        _ui.update { it.copy(queueIndex = index) }
        val next = snapshot.queue[index]
        if (strict) playAndWait(next, ticket) else play(next, ticket)
        prefetchQueue()
    }

    private suspend fun previousLocal(strict: Boolean = false) {
        val snapshot = _ui.value
        val index = OfflineQueueEngine.previousIndex(snapshot.queue, snapshot.current, snapshot.repeatAll, snapshot.queueIndex)
            ?.let { OfflineQueueEngine.previousPlayableIndex(snapshot.queue, it, ::ensurePlayable, snapshot.repeatAll) }
        val track = index?.let { snapshot.queue.getOrNull(it) }
        if (track == null) {
            if (strict) throw DeviceCommandError("nothing_playing")
            _ui.update { it.copy(error = strings(R.string.offline_track_unavailable)) }
            return
        }
        _ui.update { it.copy(queueIndex = index) }
        if (strict) playAndWait(track, startGate.ticket) else play(track, startGate.ticket)
    }

    private fun jumpLocal(trackId: Long?, index: Int?, startTicket: Long) {
        val snapshot = _ui.value
        val targetIndex = index ?: snapshot.queue.indexOfFirst { it.key == trackId }
        val track = snapshot.queue.getOrNull(targetIndex) ?: return
        if (!ensurePlayable(track)) {
            _ui.update { it.copy(error = strings(R.string.offline_track_unavailable)) }
            return
        }
        _ui.update { it.copy(queueIndex = targetIndex) }
        play(track, startTicket)
    }

    private suspend fun enqueueEvent(queue: PlaybackOutbox, event: PlaybackEventRecord) {
        try {
            queue.enqueue(event)
        } catch (_: IOException) {
            // Сбой записи истории не должен мешать переходу к следующему треку.
        }
    }

    private suspend fun flushPlaybackOutbox(client: MusikApi) {
        val queue = outbox.scoped(library.profileDir)
        queue.flushEvents { it.send(client) }
        syncMutex.withLock {
            val pending = queue.snapshot()
            val state = pending.playback ?: return@withLock
            // Не применять старую позицию поверх более новой сессии на этом телефоне.
            val active = _ui.value
            if (active.current == null || (active.sessionId == state.sessionId && active.current.key == state.trackId)) {
                client.savePlaybackState(state, false)
            }
            queue.acknowledge(emptySet(), pending.revision)
        }
    }
}
