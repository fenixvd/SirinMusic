package ru.rainedev.sirinmusic.data

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

@Serializable
data class LibraryMutation(
    val type: String,
    val trackId: Long = 0,
    val artist: String = "",
    val album: String = "",
    val playlistId: Long = 0,
    val itemId: String = "",
    val itemIds: List<String> = emptyList(),
)

/** Очередь локальных правок избранного и плейлистов, пока сервер недоступен. */
class LibraryOutbox(private val file: File) {
    private val mutex = Mutex()
    private val json = apiJson

    suspend fun enqueue(mutation: LibraryMutation) = mutex.withLock {
        withContext(Dispatchers.IO) { write(read() + mutation) }
    }

    suspend fun pending(): List<LibraryMutation> = mutex.withLock {
        withContext(Dispatchers.IO) { read() }
    }

    suspend fun replace(remaining: List<LibraryMutation>) = mutex.withLock {
        withContext(Dispatchers.IO) { write(remaining) }
    }

    suspend fun clear() = mutex.withLock { withContext(Dispatchers.IO) { file.delete() } }

    private fun read(): List<LibraryMutation> =
        if (!file.isFile) emptyList()
        else runCatching { json.decodeFromString<List<LibraryMutation>>(file.readText()) }.getOrDefault(emptyList())

    private fun write(value: List<LibraryMutation>) {
        file.parentFile?.mkdirs()
        if (value.isEmpty()) file.delete()
        else file.writeText(json.encodeToString(value))
    }
}
