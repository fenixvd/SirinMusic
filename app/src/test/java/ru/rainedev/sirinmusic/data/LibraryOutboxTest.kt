package ru.rainedev.sirinmusic.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryOutboxTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun skippedDuplicateCannotDeleteTheExistingServerItem() = runBlocking {
        val file = folder.root.resolve("skipped.json")
        val queue = LibraryOutbox(file)
        val add = LibraryMutation("playlist_add", playlistId = 1, trackId = 7, itemId = "local")
        queue.enqueue(add)
        queue.enqueue(LibraryMutation("playlist_reorder", playlistId = 1, itemIds = listOf("local", "original")))
        queue.enqueue(LibraryMutation("playlist_remove", playlistId = 1, itemId = "local"))
        queue.acknowledge(add, addedId = null)
        assertEquals(listOf("original"), LibraryOutbox(file).pending().single().itemIds)
    }

    @Test fun queuedMutationsFlushInOrder() = runBlocking {
        val outbox = LibraryOutbox(folder.newFile("library-outbox.json").also { it.delete() })
        outbox.enqueue(LibraryMutation("favorite_track", trackId = 4))
        outbox.enqueue(LibraryMutation("playlist_add", playlistId = 2, trackId = 4))
        assertEquals(listOf("favorite_track", "playlist_add"), outbox.pending().map { it.type })
        outbox.acknowledge(outbox.pending().first())
        assertEquals("playlist_add", outbox.pending().single().type)
    }
}
