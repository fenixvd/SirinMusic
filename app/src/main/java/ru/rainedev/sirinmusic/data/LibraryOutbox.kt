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
    val desired: Boolean? = null,
    val operationId: String = java.util.UUID.randomUUID().toString(),
)

/** Очередь локальных правок избранного и плейлистов, пока сервер недоступен. */
class LibraryOutbox(private val file: File, private val mutex: Mutex = Mutex()) {
    internal fun scoped(store: LocalLibraryStore?) =
        if (store == null) this else LibraryOutbox(File(store.profileDir, file.name), mutex)
    private val json = apiJson

    suspend fun enqueue(mutation: LibraryMutation) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val pending = read()
            val retained = if (mutation.desired == null) pending else pending.filterNot {
                it.type == mutation.type && it.trackId == mutation.trackId &&
                    it.artist == mutation.artist && it.album == mutation.album
            }
            write(retained + mutation)
        }
    }

    suspend fun pending(): List<LibraryMutation> = mutex.withLock {
        withContext(Dispatchers.IO) { read() }
    }

    suspend fun acknowledge(mutation: LibraryMutation, addedId: String? = null) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val remaining = read().filterNot { it.operationId == mutation.operationId }
            if (mutation.type != "playlist_add" || mutation.itemId.isEmpty()) {
                write(remaining)
                return@withContext
            }
            // Если сервер пропустил дубликат, его локальная строка не существует на сервере.
            write(remaining.mapNotNull { next ->
                when {
                    next.playlistId != mutation.playlistId -> next
                    next.type == "playlist_remove" && next.itemId == mutation.itemId ->
                        addedId?.let { next.copy(itemId = it) }
                    next.type == "playlist_reorder" -> next.copy(itemIds = next.itemIds.mapNotNull {
                        if (it == mutation.itemId) addedId else it
                    })
                    else -> next
                }
            })
        }
    }

    suspend fun clear() = mutex.withLock { withContext(Dispatchers.IO) { file.delete() } }

    private fun read(): List<LibraryMutation> =
        if (!file.isFile) emptyList()
        else runCatching { json.decodeFromString<List<LibraryMutation>>(file.readText()) }.getOrDefault(emptyList())

    private fun write(value: List<LibraryMutation>) {
        file.parentFile?.mkdirs()
        if (value.isEmpty()) file.delete()
        else file.atomicWrite(json.encodeToString(value))
    }
}

internal fun File.atomicWrite(text: String) {
    val tmp = File(parentFile, "$name.tmp")
    tmp.writeText(text)
    java.nio.file.Files.move(tmp.toPath(), toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
}
