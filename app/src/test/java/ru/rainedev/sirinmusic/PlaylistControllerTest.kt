package ru.rainedev.sirinmusic

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import ru.rainedev.sirinmusic.data.LocalLibraryStore
import ru.rainedev.sirinmusic.data.LibraryOutbox
import ru.rainedev.sirinmusic.data.LibraryMutation
import ru.rainedev.sirinmusic.data.playlistOnDevice
import ru.rainedev.sirinmusic.data.Playlist
import ru.rainedev.sirinmusic.data.PlaylistItem
import ru.rainedev.sirinmusic.data.PlaylistRepository
import java.io.File

class PlaylistControllerTest : LocalizedTest() {
    @Test fun offlineDuplicatesUseServerItemIdsForReorderAndRemoveAfterRestart() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("sirin-duplicates").toFile()
        try {
            val store = LocalLibraryStore(root)
            val queue = LibraryOutbox(File(root, "pending.json"))
            val repo = Repository()
            store.savePlaylist(Playlist(id = 1, allowDuplicates = true))
            val local = PlaylistController(this, repo, store, queue, { false }) {
                assertEquals(strings(R.string.app_view_model_23), it)
            }
            repeat(2) { local.add(1, 7)!!.join() }
            val playlist = store.playlist(1)!!
            local.reorder(playlist, 1, 0)!!.join()
            local.remove(1, playlist.tracks.first().itemId)!!.join()
            coroutineScope {
                PlaylistController(this, repo, store, queue) { fail(it) }.flushOutbox()
            }
            assertEquals(listOf("server-2", "server-1"), repo.reordered)
            assertEquals("server-1", repo.removed)
            assertTrue(queue.scoped(store).pending().isEmpty())
        } finally { root.deleteRecursively() }
    }

    @Test fun unreachableServerKeepsLocalEditsEvenWhenWifiIsConnected() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("sirin-unreachable").toFile()
        try {
            val store = LocalLibraryStore(root)
            val queue = LibraryOutbox(File(root, "pending.json"))
            val repo = Repository()
            store.savePlaylist(Playlist(id = 1))
            repo.beforeWrite = { throw java.io.IOException("offline") }
            val controller = PlaylistController(this, repo, store, queue) {
                assertEquals(strings(R.string.app_view_model_23), it)
            }
            controller.add(1, 7)!!.join()
            controller.open(1).join()
            assertEquals(7L, controller.state.value.playlist!!.tracks.single().trackId)
            controller.delete(1)!!.join()
            controller.load().join()
            assertTrue(controller.state.value.playlists.isEmpty())
            assertNull(store.playlist(1))
        } finally { root.deleteRecursively() }
    }

    @Test fun rejectedDeleteIsNotRetriedAfterReconnect() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("sirin-playlist").toFile()
        try {
            val outbox = LibraryOutbox(File(root, "pending.json"))
            val repo = Repository()
            repo.beforeWrite = { throw ru.rainedev.sirinmusic.data.ApiException(403, "Forbidden") }
            val messages = mutableListOf<String>()
            val controller = PlaylistController(this, repo, outbox = outbox, onMessage = messages::add)
            controller.delete(1)!!.join()
            assertEquals(listOf("Forbidden"), messages)
            assertNull(controller.state.value.deletedId)
            assertTrue(outbox.pending().isEmpty())
        } finally { root.deleteRecursively() }
    }

    @Test fun switchingProfilesDoesNotReplayAnotherUsersEdits() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("sirin-review").toFile()
        try {
            val store = LocalLibraryStore(root)
            val outbox = LibraryOutbox(File(root, "outbox.json"))
            store.bind("A")
            val p = Playlist(id = 1, tracks = listOf(PlaylistItem("X", 1), PlaylistItem("Y", 2)))
            val controller = PlaylistController(this, Repository(), store, outbox, { false }) { fail(it) }
            controller.reorder(p, 1, 0)!!.join()
            controller.reset()
            store.bind("B")
            val other = Repository()
            PlaylistController(this, other, store, outbox, { true }) { fail(it) }.flushOutbox()
            assertEquals(emptyList<String>(), other.reordered)
            store.bind("A")
            val original = Repository()
            coroutineScope {
                PlaylistController(this, original, store, outbox, { true }) { fail(it) }.flushOutbox()
            }
            assertEquals(listOf("Y", "X"), original.reordered)
            assertTrue(outbox.scoped(store).pending().isEmpty())
        } finally { root.deleteRecursively() }
    }

    @Test fun lateDetailCannotOverwriteSavedReorder() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("sirin-review").toFile()
        try {
            val store = LocalLibraryStore(root)
            store.bind("A")
            val repo = Repository()
            val p = Playlist(id = 1, tracks = listOf(PlaylistItem("X", 1), PlaylistItem("Y", 2)))
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            repo.get = { started.complete(Unit); finish.await(); p }
            val controller = PlaylistController(this, repo, store, online = { false }) { fail(it) }
            val loading = controller.open(1)
            started.await()
            controller.reorder(p, 1, 0)!!.join()
            finish.complete(Unit)
            loading.join()
            assertEquals(controller.state.value.playlist?.tracks, store.playlist(1)?.tracks)
        } finally { root.deleteRecursively() }
    }

    @Test fun offlineReorderPreservesHiddenItemsInStorageAndSync() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("sirin-review").toFile()
        try {
            val store = LocalLibraryStore(root)
            store.bind("A")
            val outbox = LibraryOutbox(File(root, "outbox.json"))
            val p = Playlist(id = 1, tracks = listOf(PlaylistItem("A", 1), PlaylistItem("B", 2), PlaylistItem("C", 3)))
            store.savePlaylist(p)
            val controller = PlaylistController(this, Repository(), store, outbox, { false }) { fail(it) }
            val visible = playlistOnDevice(p, setOf(1L, 3L), true)
            controller.reorder(visible, 1, 0)!!.join()
            val saved = store.playlist(1)!!.tracks.map { it.itemId }
            val sent = outbox.scoped(store).pending().single().itemIds
            assertEquals(listOf("C", "B", "A"), saved)
            assertEquals(saved, sent)
        } finally { root.deleteRecursively() }
    }

    @Test fun flushPreservesChangesQueuedDuringNetworkCall() = runBlocking {
        val root = java.nio.file.Files.createTempDirectory("sirin-review").toFile()
        try {
            val outbox = LibraryOutbox(File(root, "outbox.json"))
            val repo = Repository()
            val controller = PlaylistController(this, repo, outbox = outbox) { fail(it) }
            outbox.enqueue(LibraryMutation("playlist_add", playlistId = 1, trackId = 5))
            repo.beforeWrite = { outbox.enqueue(LibraryMutation("favorite_track", trackId = 7)) }
            controller.flushOutbox()
            assertEquals(listOf(7L), outbox.pending().map { it.trackId })
        } finally { root.deleteRecursively() }
    }

    private class Repository : PlaylistRepository {
        var rows = listOf(Playlist(id = 1, name = "Original"))
        var list: suspend () -> List<Playlist> = { rows }
        var get: suspend (Long) -> Playlist = { id -> rows.first { it.id == id } }
        var beforeWrite: suspend () -> Unit = {}
        var creates = 0
        var writes = 0
        var reordered = emptyList<String>()
        var smartRule = ""
        override suspend fun list() = list.invoke()
        override suspend fun get(id: Long) = get.invoke(id)
        override suspend fun create(name: String, description: String): Playlist {
            creates++; beforeWrite(); writes++
            return Playlist(id = 2, name = name, description = description).also { rows = rows + it }
        }
        override suspend fun edit(playlist: Playlist, name: String, description: String): Playlist {
            beforeWrite(); writes++
            return playlist.copy(name = name, description = description).also { saved -> rows = rows.map { if (it.id == saved.id) saved else it } }
        }
        override suspend fun createSmart(name: String, description: String, ruleJson: String): Playlist {
            smartRule = ruleJson; writes++
            return Playlist(id = 3, name = name, description = description, type = "smart", ruleJson = ruleJson)
                .also { rows = rows + it }
        }
        override suspend fun editSmart(playlist: Playlist, name: String, description: String, ruleJson: String): Playlist {
            smartRule = ruleJson; writes++
            return playlist.copy(name = name, description = description, ruleJson = ruleJson)
                .also { saved -> rows = rows.map { if (it.id == saved.id) saved else it } }
        }
        override suspend fun delete(id: Long) { beforeWrite(); writes++; rows = rows.filterNot { it.id == id } }
        var removed = ""
        override suspend fun add(id: Long, trackId: Long): String { beforeWrite(); return "server-${++writes}" }
        override suspend fun remove(id: Long, itemId: String) { beforeWrite(); writes++; removed = itemId }
        override suspend fun reorder(id: Long, itemIds: List<String>): Playlist {
            beforeWrite(); writes++; reordered = itemIds
            return rows.first { it.id == id }
        }
    }

    @Test fun failedCreationKeepsDraftAndRetryClosesIt() = runBlocking {
        val repo = Repository()
        val controller = PlaylistController(this, repo) { fail(it) }
        controller.edit(); controller.changeName("  Road  "); controller.changeDescription("  For driving  ")
        repo.beforeWrite = { error("Offline") }
        controller.save()!!.join()
        assertEquals("  Road  ", controller.state.value.editor?.name)
        assertEquals("  For driving  ", controller.state.value.editor?.description)
        assertEquals("Offline", controller.state.value.editor?.error)
        assertFalse(controller.state.value.busy)
        repo.beforeWrite = {}
        controller.save()!!.join()
        assertNull(controller.state.value.editor)
        assertEquals("Road", repo.rows.last().name)
        assertEquals("For driving", repo.rows.last().description)
        assertEquals(1, repo.writes)
    }
    @Test fun smartRuleIsValidatedAndPreservedOnEdit() = runBlocking {
        val repo = Repository()
        val controller = PlaylistController(this, repo) { fail(it) }
        controller.edit(); controller.changeName("Smart"); controller.changeSmart(true)
        controller.changeRuleJson("oops")
        assertNull(controller.save())
        assertNotNull(controller.state.value.editor?.error)
        assertEquals(0, repo.writes)
        val rule = """{"schema_version":1,"all":[{"field":"liked","op":"eq","value":true}]}"""
        controller.changeRuleJson(rule)
        controller.save()!!.join()
        assertEquals(rule, repo.smartRule)
        controller.edit(repo.rows.last())
        assertTrue(controller.state.value.editor!!.smart)
        assertEquals(rule, controller.state.value.editor!!.ruleJson)
    }

    @Test fun failedEditKeepsOriginalAndDraft() = runBlocking {
        val repo = Repository()
        val controller = PlaylistController(this, repo) { fail(it) }
        controller.open(1).join(); controller.edit(controller.state.value.playlist)
        controller.changeName("Renamed")
        repo.beforeWrite = { error("Permission denied") }
        controller.save()!!.join()
        assertEquals("Original", controller.state.value.playlist?.name)
        assertEquals("Renamed", controller.state.value.editor?.name)
        assertEquals(1L, controller.state.value.editor?.original?.id)
        repo.beforeWrite = {}; controller.save()!!.join()
        assertEquals("Renamed", controller.state.value.playlist?.name)
    }

    @Test fun failedRefreshAfterConfirmedCreationDoesNotOfferDuplicateCreation() = runBlocking {
        val repo = Repository()
        val messages = mutableListOf<String>()
        val controller = PlaylistController(this, repo, onMessage = messages::add)
        repo.list = { error("Refresh failed") }
        controller.edit(); controller.changeName("New")
        controller.save()!!.join(); yield()
        assertNull(controller.state.value.editor)
        assertNull(controller.save())
        assertEquals(1, repo.creates)
        assertEquals("New", controller.state.value.playlists.single().name)
        assertEquals(listOf("Refresh failed"), messages)
    }

    @Test fun savingFreezesDraftAndPreventsDoubleSubmission() = runBlocking {
        val repo = Repository()
        val gate = CompletableDeferred<Unit>()
        repo.beforeWrite = { gate.await() }
        val controller = PlaylistController(this, repo) { fail(it) }
        controller.edit(); controller.changeName("Keep")
        val job = controller.save()!!
        assertTrue(controller.state.value.busy)
        assertNull(controller.save())
        controller.changeName("Lost"); controller.changeDescription("Lost"); controller.dismissEditor(); controller.edit()
        assertEquals("Keep", controller.state.value.editor?.name)
        assertEquals("", controller.state.value.editor?.description)
        gate.complete(Unit); job.join()
        assertEquals(1, repo.creates)
    }

    @Test fun blankNameDoesNotWrite() = runBlocking {
        val repo = Repository()
        val controller = PlaylistController(this, repo) { fail(it) }
        controller.edit(); controller.changeName("   ")
        assertNull(controller.save())
        assertNotNull(controller.state.value.editor?.error)
        assertEquals(0, repo.creates)
    }

    @Test fun deletionIsReportedOnlyAfterSuccessfulWriteEvenWhenRefreshFails() = runBlocking {
        val repo = Repository()
        val messages = mutableListOf<String>()
        val controller = PlaylistController(this, repo, onMessage = messages::add)
        controller.load().join(); controller.open(1).join()
        repo.beforeWrite = { error("Cannot delete") }
        controller.delete(1)!!.join()
        assertNotNull(controller.state.value.playlist)
        assertEquals(1, controller.state.value.playlists.size)
        assertNull(controller.state.value.deletedId)
        repo.beforeWrite = {}; repo.list = { error("Cannot refresh") }
        controller.delete(1)!!.join(); yield()
        assertNull(controller.state.value.playlist)
        assertTrue(controller.state.value.playlists.isEmpty())
        assertEquals(1L, controller.state.value.deletedId)
        controller.consumeDeletion(2)
        assertEquals(1L, controller.state.value.deletedId)
        controller.consumeDeletion(1)
        assertNull(controller.state.value.deletedId)
        assertEquals(listOf("Cannot delete", "Cannot refresh"), messages)
    }

    @Test fun failedDetailLoadDoesNotReportDeletionAndCanBeRetried() = runBlocking {
        val repo = Repository()
        val messages = mutableListOf<String>()
        val controller = PlaylistController(this, repo, onMessage = messages::add)
        repo.get = { error("Unavailable") }
        controller.open(1).join()
        assertNull(controller.state.value.playlist)
        assertFalse(controller.state.value.detailLoading)
        assertNull(controller.state.value.deletedId)
        repo.get = { repo.rows.single() }
        controller.open(1).join()
        assertEquals(1L, controller.state.value.playlist?.id)
    }

    @Test fun resetRejectsCancelledWriteAndItsFinallyCannotUnlockNextWrite() = runBlocking {
        val repo = Repository()
        val gate = CompletableDeferred<Unit>()
        repo.beforeWrite = { withContext(NonCancellable) { gate.await() } }
        val controller = PlaylistController(this, repo) { fail(it) }
        controller.edit(); controller.changeName("Old server")
        val old = controller.save()!!; yield()
        controller.reset()
        controller.edit(); controller.changeName("New server")
        val nextGate = CompletableDeferred<Unit>()
        repo.beforeWrite = { nextGate.await() }
        val next = controller.save()!!; yield()
        gate.complete(Unit); old.join()
        assertTrue(controller.state.value.busy)
        assertEquals("New server", controller.state.value.editor?.name)
        nextGate.complete(Unit); next.join()
        assertFalse(controller.state.value.busy)
        assertNull(controller.state.value.editor)
    }

    @Test fun replacedDetailCannotOverwriteAnotherPlaylist() = runBlocking {
        val repo = Repository()
        val gate = CompletableDeferred<Unit>()
        val controller = PlaylistController(this, repo) { fail(it) }
        repo.get = { id ->
            if (id == 1L) withContext(NonCancellable) { gate.await() }
            Playlist(id = id, name = "List $id")
        }
        val old = controller.open(1); yield()
        controller.open(2).join()
        gate.complete(Unit); old.join()
        assertEquals(2L, controller.state.value.playlist?.id)
        assertFalse(controller.state.value.detailLoading)
    }

    @Test fun listReadStartedBeforeWriteCannotResurrectDeletedPlaylist() = runBlocking {
        val repo = Repository()
        val gate = CompletableDeferred<Unit>()
        val oldRows = repo.rows
        repo.list = { withContext(NonCancellable) { gate.await() }; oldRows }
        val controller = PlaylistController(this, repo) { fail(it) }
        val old = controller.load(); yield()
        repo.list = { repo.rows }
        controller.delete(1)!!.join()
        gate.complete(Unit); old.join(); yield()
        assertTrue(controller.state.value.playlists.isEmpty())
    }

    @Test fun detailReadStartedBeforeEditCannotReplaceConfirmedChanges() = runBlocking {
        val repo = Repository()
        val controller = PlaylistController(this, repo) { fail(it) }
        controller.load().join(); controller.open(1).join()
        val original = repo.rows.single()
        val gate = CompletableDeferred<Unit>()
        repo.get = { gate.await(); original }
        val oldRead = controller.open(1, clear = false); yield()
        controller.edit(original); controller.changeName("Updated")
        controller.save()!!.join()
        gate.complete(Unit); oldRead.join()
        assertEquals("Updated", controller.state.value.playlist?.name)
    }

    @Test fun reorderUsesItemIdentityForDuplicateTracksAndChecksBothBounds() = runBlocking {
        val repo = Repository()
        val p = Playlist(id = 1, tracks = listOf(PlaylistItem("first", 7), PlaylistItem("second", 7)))
        repo.rows = listOf(p)
        val controller = PlaylistController(this, repo) { fail(it) }
        assertNull(controller.move(p, -1, 1))
        assertNull(controller.move(p, 2, -1))
        assertNull(controller.move(p, 0, -1))
        controller.move(p, 0, 1)!!.join()
        assertEquals(listOf("second", "first"), repo.reordered)
        assertEquals(1, repo.writes)
        val three = Playlist(id = 1, tracks = listOf(PlaylistItem("a", 1), PlaylistItem("b", 2), PlaylistItem("c", 3)))
        repo.rows = listOf(three)
        controller.reorder(three, 0, 2)!!.join()
        assertEquals(listOf("b", "c", "a"), repo.reordered)
    }

    @Test fun offlineOpenUsesSavedPlaylistDetail() = runBlocking {
        val root = File.createTempFile("library", "").apply { delete(); mkdirs() }
        val store = LocalLibraryStore(root)
        store.bind("conn")
        store.savePlaylist(Playlist(id = 1, name = "Saved", tracks = listOf(PlaylistItem("a", 7, title = "One"))))
        val repo = Repository()
        repo.get = { error("offline") }
        val controller = PlaylistController(this, repo, store, online = { false }, onMessage = { fail(it) })
        controller.open(1).join()
        assertEquals("Saved", controller.state.value.playlist?.name)
        assertEquals(7L, controller.state.value.playlist?.tracks?.single()?.trackId)
        root.deleteRecursively()
        Unit
    }
}
