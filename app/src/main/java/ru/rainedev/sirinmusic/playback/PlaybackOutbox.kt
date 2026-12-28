package ru.rainedev.sirinmusic.playback

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import ru.rainedev.sirinmusic.data.PlaybackState
import ru.rainedev.sirinmusic.data.apiJson
import ru.rainedev.sirinmusic.data.atomicWrite

@Serializable
data class PlaybackEventRecord(
    val type: String,
    val trackId: Long,
    val sessionId: String? = null,
    val impressionId: String? = null,
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val listenedSec: Double = 0.0,
    val eventId: String,
    val reason: String? = null,
)

@Serializable
data class PlaybackOutboxState(
    val events: List<PlaybackEventRecord> = emptyList(),
    val playback: PlaybackState? = null,
    val revision: Long = 0,
)

/** Копит события прослушивания и состояние плеера, пока нет сети. */
class PlaybackOutbox(private val file: File, private val mutex: Mutex = Mutex()) {
    internal fun scoped(profile: File) = PlaybackOutbox(File(profile, file.name), mutex)
    private val json = apiJson

    suspend fun enqueue(event: PlaybackEventRecord) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val state = read()
            write(state.copy(events = state.events + event))
        }
    }

    suspend fun saveState(state: PlaybackState) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val current = read()
            write(current.copy(playback = state, revision = current.revision + 1))
        }
    }

    suspend fun snapshot(): PlaybackOutboxState = mutex.withLock {
        withContext(Dispatchers.IO) { read() }
    }

    suspend fun acknowledge(sent: Set<String>, savedRevision: Long?) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val current = read()
            write(current.copy(events = current.events.filterNot { it.eventId in sent },
                playback = current.playback.takeUnless { savedRevision == current.revision }))
        }
    }

    suspend fun clear() = mutex.withLock { withContext(Dispatchers.IO) { file.delete() } }

    private fun read(): PlaybackOutboxState =
        if (!file.isFile) PlaybackOutboxState()
        else runCatching { json.decodeFromString<PlaybackOutboxState>(file.readText()) }.getOrDefault(PlaybackOutboxState())

    private fun write(value: PlaybackOutboxState) {
        file.parentFile?.mkdirs()
        if (value.events.isEmpty() && value.playback == null) file.delete()
        else file.atomicWrite(json.encodeToString(value))
    }
}
