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
)

/** Копит события прослушивания и состояние плеера, пока нет сети. */
class PlaybackOutbox(private val file: File) {
    private val mutex = Mutex()
    private val json = apiJson

    suspend fun enqueue(event: PlaybackEventRecord) = mutex.withLock {
        withContext(Dispatchers.IO) { write(read().copy(events = read().events + event)) }
    }

    suspend fun saveState(state: PlaybackState) = mutex.withLock {
        withContext(Dispatchers.IO) { write(read().copy(playback = state)) }
    }

    suspend fun snapshot(): PlaybackOutboxState = mutex.withLock {
        withContext(Dispatchers.IO) { read() }
    }

    suspend fun replace(value: PlaybackOutboxState) = mutex.withLock {
        withContext(Dispatchers.IO) { write(value) }
    }

    suspend fun clear() = mutex.withLock { withContext(Dispatchers.IO) { file.delete() } }

    private fun read(): PlaybackOutboxState =
        if (!file.isFile) PlaybackOutboxState()
        else runCatching { json.decodeFromString<PlaybackOutboxState>(file.readText()) }.getOrDefault(PlaybackOutboxState())

    private fun write(value: PlaybackOutboxState) {
        file.parentFile?.mkdirs()
        if (value.events.isEmpty() && value.playback == null) file.delete()
        else file.writeText(json.encodeToString(value))
    }
}
