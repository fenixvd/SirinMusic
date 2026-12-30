package ru.rainedev.sirinmusic.data

import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Клиент к Go-плееру musik. Запросы простые, поэтому без Retrofit: OkHttp плюс
 * kotlinx.serialization. Токен подставляется интерсептором — он нужен не только
 * для JSON, но и для /api/stream и /api/artwork, иначе те отвечают 401.
 */
class MusikApi(
    private val settings: ConnectionSettings,
    private val artworkCache: ArtworkCache? = null,
) {

    private val json = apiJson

    private val _unauthorized = MutableSharedFlow<ServerConnection>(extraBufferCapacity = 1)
    val unauthorized = _unauthorized.asSharedFlow()

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .addInterceptor(Interceptor { chain ->
            val request = chain.request()
            val connection = request.tag(ServerConnection::class.java) ?: settings.snapshot()
            val base = connection.baseUrl.toHttpUrlOrNull()
            val sameServer = base != null && request.url.scheme == base.scheme &&
                request.url.host == base.host && request.url.port == base.port
            val authorized = request.newBuilder().removeHeader("Authorization").apply {
                if (sameServer && connection.token.isNotEmpty()) header("Authorization", "Bearer ${connection.token}")
            }.build()
            val response = chain.proceed(authorized)
            if (sameServer && response.code == 401) {
                if (isCurrentConnection(connection)) _unauthorized.tryEmit(connection)
            }
            if (sameServer && response.isSuccessful && request.tag(ArtworkCache::class.java) == null)
                storeArtwork(authorized, response, connection)
            response
        })
        .build()

    fun isCurrentConnection(connection: ServerConnection): Boolean {
        val current = settings.snapshot()
        return current.baseUrl == connection.baseUrl && current.token == connection.token
    }

    fun url(path: String): String = url(path, settings.snapshot())

    internal fun url(path: String, connection: ServerConnection): String {
        val base = connection.baseUrl.toHttpUrlOrNull() ?: throw IllegalArgumentException(strings(R.string.musik_api_1))
        val target = if (path.startsWith("/")) (connection.baseUrl + path).toHttpUrlOrNull()
            else path.toHttpUrlOrNull()
        require(target != null && target.scheme == base.scheme && target.host == base.host && target.port == base.port) {
            strings(R.string.musik_api_2)
        }
        return target.toString()
    }

    private suspend fun raw(path: String, body: String?, method: String = if (body == null) "GET" else "POST",
                            connection: ServerConnection = settings.snapshot()): String = withContext(Dispatchers.IO) {
        val payload = body?.toRequestBody(JSON_TYPE)
        val request = Request.Builder().url(url(path, connection)).tag(ServerConnection::class.java, connection)
            .method(method, payload).build()
        client.newCall(request).awaitBody { response ->
            val text = response.body.string()
            if (!response.isSuccessful) {
                val error = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                val serverCode = (error?.get("code") as? JsonPrimitive)?.content
                throw ApiException(response.code, shortError(response.code, text), serverCode)
            }
            text
        }
    }

    private fun shortError(code: Int, text: String): String = when (code) {
        401 -> strings(R.string.musik_api_3)
        404 -> strings(R.string.musik_api_4)
        429 -> strings(R.string.musik_api_5)
        else -> strings(R.string.musik_api_6, code, text.take(120))
    }

    private suspend inline fun <reified T> get(path: String): T =
        decodeApiJson(raw(path, null))

    private suspend inline fun <reified T> post(path: String, body: String = "{}"): T =
        decodeApiJson(raw(path, body))

    suspend fun serverSettings(): ServerSettingsReply = get("/api/settings")
    suspend fun saveServerSettings(values: ServerValues): ServerSettingsReply =
        json.decodeFromString(raw("/api/settings", "{\"addr\":${quote(values.addr)},\"public_base_url\":${quote(values.publicUrl)},\"library\":${quote(values.library)}}", "PUT"))
    suspend fun serverDirs(path: String): ServerDirs = get("/api/settings/dirs?path=${segment(path)}")
    suspend fun serverExternalIp(): ServerExternalIp = get("/api/settings/external-ip?refresh=1")
    suspend fun restartServer() { raw("/api/settings/restart", "{}") }

    suspend fun authStatus(): AuthStatus = get("/api/auth/me")

    suspend fun passwordToken(username: String, password: String, profileId: String? = null): TokenReply {
        require(password.isNotEmpty()) { strings(R.string.app_view_model_3) }
        val body = buildString {
            append("{\"password\":${quote(password)},\"device_name\":\"Sirin Music Android\"")
            if (username.isNotBlank()) append(",\"username\":${quote(username.trim())}")
            if (profileId != null) append(",\"profile_id\":${quote(profileId)}")
            append("}")
        }
        return post("/api/auth/token", body)
    }

    /** Health is public; only auth/me can validate the supplied credential. */
    suspend fun validateConnection(): Health {
        val status = authStatus()
        check(status.ok) { strings(R.string.app_view_model_1) }
        return health().also { check(it.ok) { strings(R.string.musik_api_7) } }
    }

    suspend fun validateAnonymousConnection(): Health {
        val status = authStatus()
        check(status.ok && !status.authEnabled && !status.multiUser) {
            strings(R.string.musik_api_8)
        }
        return health().also { check(it.ok) { strings(R.string.musik_api_7) } }
    }

    suspend fun playbackState(): PlaybackStateReply = get("/api/playback/state")
    suspend fun savePlaybackState(state: PlaybackState, claim: Boolean): PlaybackStateReply {
        val device = if (state.deviceId.isNotBlank()) """"device_id":${quote(state.deviceId)},""" else ""
        val body = """{"session_id":${quote(state.sessionId)},"track_id":${state.trackId},"position_sec":${fmt(state.positionSec)},"listened_sec":${fmt(state.listenedSec)},"playing":${state.playing},"client_id":${quote(state.clientId)},${device}"claim":$claim}"""
        return json.decodeFromString(raw("/api/playback/state", body, "PUT"))
    }
    suspend fun now(sessionId: String): RadioStart = get("/api/now?session_id=${segment(sessionId)}")

    suspend fun registerDevice(deviceId: String, name: String, kind: String, capabilities: List<String>) {
        val body = """{"device_id":${quote(deviceId)},"name":${quote(name)},"kind":${quote(kind)},"controllable":true,"capabilities":[${capabilities.joinToString(",") { quote(it) }}]}"""
        raw("/api/devices/register", body)
    }

    suspend fun pollDeviceCommands(deviceId: String, waitSeconds: Int = 20): DeviceCommandsReply =
        get("/api/devices/${segment(deviceId)}/commands?wait=${waitSeconds.coerceIn(0, 25)}")

    suspend fun ackDeviceCommand(deviceId: String, commandId: String, ok: Boolean, error: String = "", result: String? = null) {
        val body = """{"ok":$ok,"error":${quote(error)},"result":${result ?: "null"}}"""
        raw("/api/devices/${segment(deviceId)}/commands/${segment(commandId)}/ack", body)
    }
    suspend fun artistPhotos(): ArtistPhotosReply = get("/api/artist-photos")

    suspend fun trackDetails(id: Long): Track = get("/api/tracks/$id")

    suspend fun health(): Health = get("/api/health")

    suspend fun startRadio(seedTrackId: Long? = null): RadioStart =
        post("/api/radio/start", if (seedTrackId != null) """{"seed_track_id":$seedTrackId}""" else "{}")

    suspend fun mixes(): MixesReply = get("/api/mixes")

    suspend fun favoriteRecommendations(): FavoriteRecommendations = get("/api/recommend/favorites")

    fun compatibleStreamUrl(track: Track): String = url(track.streamPath).toHttpUrlOrNull()!!
        .newBuilder().setQueryParameter("q", "mp3").build().toString()

    suspend fun playMix(kind: String, index: Int = 0, trackId: Long? = null): RadioStart =
        post("/api/mixes/$kind/play", """{"start_index":$index${trackId?.let { ",\"start_track_id\":$it" } ?: ""}}""")

    suspend fun playTracks(ids: List<Long>, index: Int, name: String): RadioStart =
        post("/api/play", """{"track_ids":[${ids.joinToString(",")}],"start_index":$index,"name":${quote(name)}}""")

    suspend fun later(): LaterReply = get("/api/later")

    suspend fun playTrack(trackId: Long): RadioStart = post("/api/play", """{"track_id":$trackId}""")

    /** Keep the server's favorites queue, starting at the tapped track. */
    suspend fun playFavorite(trackId: Long): RadioStart {
        require(trackId > 0) { strings(R.string.musik_api_9) }
        val reply: RadioStart = post("/api/mixes/favorites/play", """{"start_track_id":$trackId}""")
        check(reply.current?.key == trackId) { strings(R.string.musik_api_10) }
        return reply
    }

    suspend fun playArtist(artist: String): RadioStart =
        post("/api/play", """{"artist":${quote(artist)}}""")

    suspend fun playAlbum(artist: String, album: String): RadioStart =
        post("/api/play", """{"artist":${quote(artist)},"album":${quote(album)}}""")

    /**
     * Серверного поиска НЕТ: у /api/library нет параметра q (проверено — сервер его
     * игнорирует и отдаёт начало списка). Веб-морда грузит библиотеку целиком и
     * фильтрует у себя, здесь так же: фильтрация в LibraryScreen.
     */
    suspend fun library(): List<Track> = get("/api/library")

    suspend fun artists(): ArtistsReply = get("/api/artists")

    suspend fun albums(): AlbumsReply = get("/api/albums")

    suspend fun toggleFavorite(trackId: Long): FavoriteReply =
        post("/api/favorites/toggle", """{"type":"track","track_id":$trackId}""")

    suspend fun favorites(): FavoritesReply = withContext(Dispatchers.Default) {
        val element = json.parseToJsonElement(raw("/api/favorites", null))
        // Older installations returned a flat track array.
        if (element is JsonArray) FavoritesReply(tracks = json.decodeFromJsonElement<List<Track>>(element).map { FavoriteEntry(trackId = it.key, track = it) })
        else json.decodeFromJsonElement(element)
    }

    suspend fun toggleArtistFavorite(artist: String): FavoriteReply =
        post("/api/favorites/toggle", """{"type":"artist","artist":${quote(artist)}}""")

    suspend fun toggleAlbumFavorite(artist: String, album: String): FavoriteReply =
        post("/api/favorites/toggle", """{"type":"album","artist":${quote(artist)},"album":${quote(album)}}""")

    suspend fun playlists(): PlaylistsReply = get("/api/playlists")
    suspend fun playlist(id: Long): Playlist = get("/api/playlists/$id")
    suspend fun createPlaylist(name: String, description: String): Playlist =
        post("/api/playlists", """{"name":${quote(name)},"description":${quote(description)},"type":"manual"}""")
    suspend fun createSmartPlaylist(name: String, description: String, ruleJson: String): Playlist =
        post("/api/playlists", """{"name":${quote(name)},"description":${quote(description)},"type":"smart","rule_json":${quote(ruleJson)}}""")
    suspend fun editSmartPlaylist(playlist: Playlist, name: String, description: String, ruleJson: String): Playlist =
        decodeApiJson(raw("/api/playlists/${playlist.id}",
            """{"name":${quote(name)},"description":${quote(description)},"type":"smart","rule_json":${quote(ruleJson)}}""", "PATCH"))
    suspend fun previewSmartPlaylist(ruleJson: String): SmartPlaylistPreview =
        post("/api/playlists/preview", """{"rule_json":${quote(ruleJson)}}""")
    suspend fun editPlaylist(playlist: Playlist, name: String, description: String): Playlist =
        decodeApiJson(raw("/api/playlists/${playlist.id}",
            """{"name":${quote(name)},"description":${quote(description)},"sort_mode":${quote(playlist.sortMode)},"allow_duplicates":${playlist.allowDuplicates}}""", "PATCH"))
    suspend fun deletePlaylist(id: Long) { raw("/api/playlists/$id?hard=1", null, "DELETE") }
    suspend fun addPlaylistTrack(id: Long, trackId: Long): String? =
        post<PlaylistAddReply>("/api/playlists/$id/tracks", """{"track_id":$trackId}""").itemId?.takeIf { it.isNotBlank() }
    suspend fun removePlaylistTrack(id: Long, itemId: String) {
        val encoded = java.net.URLEncoder.encode(itemId, "UTF-8").replace("+", "%20")
        raw("/api/playlists/$id/tracks/$encoded", null, "DELETE")
    }
    suspend fun reorderPlaylist(id: Long, itemIds: List<String>): Playlist =
        post("/api/playlists/$id/reorder", """{"item_ids":[${itemIds.joinToString(",") { quote(it) }}]}""")
    suspend fun playPlaylist(id: Long, index: Int = 0, trackId: Long? = null): RadioStart =
        post("/api/playlists/$id/play", """{"start_index":$index${trackId?.let { ",\"start_track_id\":$it" } ?: ""}}""")
    suspend fun lyrics(id: Long): Lyrics = get("/api/tracks/$id/lyrics")


    suspend fun profile(): Profile = get("/api/profile")
    suspend fun weeklyMetrics(): WeeklyMetrics = get("/api/metrics/weekly")
    suspend fun recommendations(): Recommendations = get("/api/metrics/recommendations")
    suspend fun saveExplore(lo: Double, hi: Double) {
        require(lo.isFinite() && hi.isFinite() && lo in 0.0..1.0 && hi in lo..1.0) { strings(R.string.musik_api_11) }
        raw("/api/profile/explore", """{"explore_lo":$lo,"explore_hi":$hi}""", "PUT")
    }
    suspend fun contexts(): ContextsReply = get("/api/contexts")
    suspend fun createContext(name: String, kind: String): TasteContext {
        require(name.isNotBlank() && kind in setOf("mood", "place", "activity"))
        return post("/api/contexts", """{"name":${quote(name.trim())},"kind":${quote(kind)},"influence":1,"learning_enabled":true}""")
    }
    suspend fun activateContext(id: String, session: String, active: Boolean): ContextActivation =
        post("/api/contexts/${segment(id)}/${if (active) "activate" else "deactivate"}", """{"session_id":${quote(session)}}""")
    suspend fun deleteContext(id: String) { raw("/api/contexts/${segment(id)}", null, "DELETE") }
    suspend fun rules(): RulesReply = get("/api/rules")
    suspend fun restoreRule(id: String) { raw("/api/rules/${segment(id)}", null, "DELETE") }
    suspend fun undoRule() { raw("/api/rules/undo", "{}") }
    suspend fun shares(): SharesReply = get("/api/share/radio")
    suspend fun createShare(): RadioShare = post("/api/share/radio", """{"name":"Sirin Music"}""")
    suspend fun revokeShare(token: String) { raw("/api/share/radio/${segment(token)}", null, "DELETE") }
    suspend fun refreshMixes(): MixJob = post("/api/jobs/mix_pack")
    suspend fun mixJob(id: Long): MixJob = get("/api/jobs/$id")
    private fun segment(value: String) = java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")


    suspend fun jump(sessionId: String, trackId: Long): RadioStart =
        post("/api/session/jump", """{"session_id":${quote(sessionId)},"track_id":$trackId}""")

    suspend fun jumpIndex(sessionId: String, index: Int): RadioStart =
        post("/api/session/jump", """{"session_id":${quote(sessionId)},"index":$index}""")

    suspend fun previous(sessionId: String): RadioStart =
        post("/api/session/back", """{"session_id":${quote(sessionId)}}""")

    /**
     * Событие прослушивания. Ответ сервера содержит next — именно он решает,
     * что играть дальше, поэтому очередь не строится на клиенте.
     */
    suspend fun event(
        type: String,
        trackId: Long,
        sessionId: String?,
        impressionId: String?,
        positionSec: Double,
        durationSec: Double,
        listenedSec: Double,
        eventId: String = randomId(),
        reason: String? = null,
    ): EventReply {
        val body = buildString {
            append("{")
            append(""""type":${quote(type)},""")
            append(""""event_id":${quote(eventId)},""")
            append(""""track_id":$trackId,""")
            if (sessionId != null) append(""""session_id":${quote(sessionId)},""")
            if (impressionId != null) append(""""impression_id":${quote(impressionId)},""")
            if (reason != null) append(""""reason":${quote(reason)},""")
            append(""""client_id":${quote(settings.clientId)},""")
            append(""""device_id":"android",""")
            append(""""position_sec":${fmt(positionSec)},""")
            append(""""duration_sec":${fmt(durationSec)},""")
            append(""""listened_sec":${fmt(listenedSec)}""")
            append("}")
        }
        return post("/api/events", body)
    }

    private fun storeArtwork(request: Request, response: okhttp3.Response, connection: ServerConnection) {
        val cache = artworkCache ?: return
        val path = request.url.encodedPath
        if (!isCachedArtworkPath(path)) return
        val width = request.url.queryParameter("w")?.toIntOrNull() ?: 640
        val bytes = runCatching { response.peekBody(ArtworkCache.MAX_ART_BYTES + 1).bytes() }.getOrNull() ?: return
        if (bytes.size <= ArtworkCache.MAX_ART_BYTES) {
            cache.store(path, width, bytes, LocalLibraryStore.connectionKey(connection.baseUrl, connection.token))
        }
    }

    private fun fmt(v: Double): String = if (v.isFinite()) "%.3f".format(java.util.Locale.US, v) else "0"

    /** Корректное экранирование: имена артистов и альбомов содержат кавычки и слэши. */
    private fun quote(s: String): String = JsonPrimitive(s).toString()

    companion object {
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

        fun randomId(): String = java.util.UUID.randomUUID().toString().replace("-", "")
    }
}


fun validateServerUrl(value: String): String? {
    val parsed = value.trim().toHttpUrlOrNull() ?: return strings(R.string.musik_api_12)
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty() || parsed.query != null || parsed.fragment != null)
        return strings(R.string.musik_api_13)
    return null
}
