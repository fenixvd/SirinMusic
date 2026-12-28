package ru.rainedev.sirinmusic

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.jsonObject
import java.io.IOException
import ru.rainedev.sirinmusic.data.LibraryMutation
import ru.rainedev.sirinmusic.data.LibraryOutbox
import ru.rainedev.sirinmusic.data.LocalLibraryStore
import ru.rainedev.sirinmusic.data.Playlist
import ru.rainedev.sirinmusic.data.PlaylistItem
import ru.rainedev.sirinmusic.data.PlaylistRepository

/** Owns playlist operations and drafts; server writes complete independently of follow-up reads. */
internal class PlaylistController(
    scope: CoroutineScope,
    private val repository: PlaylistRepository,
    private val store: LocalLibraryStore? = null,
    private val outbox: LibraryOutbox? = null,
    private val online: () -> Boolean = { true },
    private val onMessage: (String) -> Unit,
) {
    private val jobs = TaskJobs(scope)
    private val _state = MutableStateFlow(PlaylistState())
    val state = _state.asStateFlow()
    private var listRevision = 0L
    private val revisions = mutableMapOf<Long, Long>()

    private suspend fun current(key: String): Boolean = jobs.isCurrent(key, currentCoroutineContext()[Job])
    private fun message(e: Exception) = e.userMessage()

    fun load(): Job = jobs.launch("list") {
        val revision = listRevision
        _state.update { it.copy(loading = true) }
        try {
            val playlists = repository.list()
            currentCoroutineContext().ensureActive()
            if (current("list") && revision == listRevision) {
                store?.savePlaylists(playlists)
                if (!current("list") || revision != listRevision) return@launch
                _state.update { it.copy(playlists = playlists) }
                if (online()) prefetchDetails(playlists)
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val cached = store?.playlists()
            if (cached != null && current("list") && revision == listRevision) _state.update { it.copy(playlists = cached) }
            else if (current("list")) onMessage(message(e))
        }
        finally { if (current("list")) _state.update { it.copy(loading = false) } }
    }

    fun open(id: Long, clear: Boolean = true): Job {
        _state.update { it.copy(selectedId = id, playlist = if (clear) null else it.playlist, detailLoading = true) }
        return jobs.launch("detail") {
            val revision = revisions[id]
            store?.playlist(id)?.let { cached ->
                if (current("detail") && _state.value.selectedId == id) {
                    _state.update { it.copy(playlist = cached, detailLoading = online()) }
                }
            }
            try {
                val playlist = repository.get(id)
                currentCoroutineContext().ensureActive()
                if (current("detail") && _state.value.selectedId == id && revisions[id] == revision) {
                    store?.savePlaylist(playlist)
                    if (!current("detail") || revisions[id] != revision) return@launch
                    _state.update { it.copy(playlist = playlist) }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val cached = store?.playlist(id)
                if (cached != null && current("detail") && _state.value.selectedId == id && revisions[id] == revision) _state.update { it.copy(playlist = cached) }
                else if (current("detail") && _state.value.playlist == null) onMessage(message(e))
            }
            finally { if (current("detail")) _state.update { it.copy(detailLoading = false) } }
        }
    }

    fun close() {
        jobs.cancel("detail")
        _state.update { it.copy(selectedId = null, playlist = null, detailLoading = false) }
    }

    fun edit(playlist: Playlist? = null) {
        if (!_state.value.busy) _state.update { it.copy(editor = PlaylistDraft(playlist)) }
    }
    fun changeName(name: String) {
        if (!_state.value.busy) _state.update { it.copy(editor = it.editor?.copy(name = name, error = null)) }
    }
    fun changeDescription(description: String) {
        if (!_state.value.busy) _state.update { it.copy(editor = it.editor?.copy(description = description, error = null)) }
    }
    fun changeSmart(smart: Boolean) {
        if (!_state.value.busy) _state.update { it.copy(editor = it.editor?.copy(smart = smart, error = null)) }
    }
    fun changeRuleJson(ruleJson: String) {
        if (!_state.value.busy) _state.update { it.copy(editor = it.editor?.copy(ruleJson = ruleJson, error = null)) }
    }
    fun dismissEditor() {
        if (!_state.value.busy) _state.update { it.copy(editor = null) }
    }

    fun save(): Job? {
        val draft = _state.value.editor ?: return null
        if (draft.name.isBlank()) {
            _state.update { it.copy(editor = draft.copy(error = strings(R.string.app_view_model_22))) }
            return null
        }
        if (draft.smart) {
            try {
                val rule = kotlinx.serialization.json.Json.parseToJsonElement(draft.ruleJson).jsonObject
                require(rule["schema_version"]?.toString() == "1")
            } catch (_: Exception) {
                _state.update { it.copy(editor = draft.copy(error = strings(R.string.smart_playlist_invalid_rule))) }
                return null
            }
        }
        return mutate(editor = true) {
            val saved = when {
                draft.smart && draft.original != null -> repository.editSmart(draft.original, draft.name.trim(), draft.description.trim(), draft.ruleJson)
                draft.smart -> repository.createSmart(draft.name.trim(), draft.description.trim(), draft.ruleJson)
                draft.original != null -> repository.edit(draft.original, draft.name.trim(), draft.description.trim())
                else -> repository.create(draft.name.trim(), draft.description.trim())
            }
            currentCoroutineContext().ensureActive()
            changed(saved.id)
            _state.update { it.copy(editor = null,
                playlists = if (it.playlists.any { row -> row.id == saved.id })
                    it.playlists.map { row -> if (row.id == saved.id) saved else row } else it.playlists + saved,
                playlist = if (it.selectedId == saved.id) saved else it.playlist) }
            load() // A failed refresh must not turn a confirmed creation into a retry/duplicate.
        }
    }

    fun delete(id: Long): Job? = mutate {
        writeOrQueue(LibraryMutation("playlist_delete", playlistId = id)) { repository.delete(id) }
        currentCoroutineContext().ensureActive()
        changed(id)
        if (_state.value.selectedId == id) jobs.cancel("detail")
        val next = _state.value.playlists.filterNot { p -> p.id == id }
        _state.update { it.copy(playlists = next,
            playlist = if (it.selectedId == id) null else it.playlist,
            detailLoading = if (it.selectedId == id) false else it.detailLoading,
            deletedId = id) }
        store?.savePlaylists(next)
        if (online()) load()
    }

    fun consumeDeletion(id: Long) {
        _state.update { if (it.deletedId == id) it.copy(deletedId = null) else it }
    }

    fun add(id: Long, trackId: Long): Job? = mutate {
        writeOrQueue(LibraryMutation("playlist_add", trackId = trackId, playlistId = id)) { repository.add(id, trackId) }
        currentCoroutineContext().ensureActive()
        changed(id)
        if (online()) refreshAfterWrite(id) else applyLocalAdd(id, trackId)
        onMessage(strings(R.string.app_view_model_23))
    }
    fun remove(id: Long, itemId: String): Job? = mutate {
        writeOrQueue(LibraryMutation("playlist_remove", playlistId = id, itemId = itemId)) { repository.remove(id, itemId) }
        currentCoroutineContext().ensureActive()
        changed(id)
        if (online()) refreshAfterWrite(id) else applyLocalRemove(id, itemId)
    }
    fun move(playlist: Playlist, index: Int, delta: Int): Job? = reorder(playlist, index, index + delta)

    fun reorder(playlist: Playlist, from: Int, to: Int): Job? {
        if (from == to || from !in playlist.tracks.indices || to !in playlist.tracks.indices) return null
        return mutate {
            val full = _state.value.playlist?.takeIf { it.id == playlist.id }
                ?: store?.playlist(playlist.id) ?: playlist
            val visible = playlist.tracks.map { it.itemId }.toSet()
            val moved = ru.rainedev.sirinmusic.ui.moveItem(playlist.tracks, from, to).iterator()
            if (visible.size != playlist.tracks.size || full.tracks.count { it.itemId in visible } != visible.size) return@mutate
            // Скрытые офлайн строки остаются на своих местах.
            val ordered = full.tracks.map { if (it.itemId in visible) moved.next() else it }
            val ids = ordered.map { it.itemId }
            val saved = try {
                if (!online()) throw IOException("offline")
                repository.reorder(playlist.id, ids)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e.isConnectionFailure()) {
                    outbox?.scoped(store)?.enqueue(LibraryMutation("playlist_reorder", playlistId = playlist.id, itemIds = ids))
                    full.copy(tracks = ordered)
                } else throw e
            }
            currentCoroutineContext().ensureActive()
            changed(playlist.id)
            store?.savePlaylist(saved)
            if (_state.value.selectedId == playlist.id) _state.update { it.copy(playlist = saved) }
            if (online()) load()
        }
    }

    suspend fun hydrate() {
        store?.playlists()?.let { cached -> _state.update { it.copy(playlists = cached) } }
    }

    private fun prefetchDetails(playlists: List<Playlist>) {
        jobs.launch("details") {
            for (playlist in playlists) {
                currentCoroutineContext().ensureActive()
                if (!online()) return@launch
                val revision = revisions[playlist.id]
                try {
                    val detail = repository.get(playlist.id)
                    if (current("details") && revision == revisions[playlist.id]) store?.savePlaylist(detail)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* Сохраняем предыдущий снимок. */ }
            }
        }
    }

    suspend fun flushOutbox(target: PlaylistRepository = repository) {
        val queue = outbox?.scoped(store) ?: return
        val pending = queue.pending().filter { it.type.startsWith("playlist_") }
        if (pending.isEmpty() || !online()) return
        val blocked = mutableSetOf<Long>()
        for (mutation in pending) {
            if (mutation.playlistId in blocked) continue
            try {
                when (mutation.type) {
                    "playlist_delete" -> target.delete(mutation.playlistId)
                    "playlist_add" -> target.add(mutation.playlistId, mutation.trackId)
                    "playlist_remove" -> target.remove(mutation.playlistId, mutation.itemId)
                    "playlist_reorder" -> target.reorder(mutation.playlistId, mutation.itemIds)
                    else -> continue
                }
                queue.acknowledge(mutation)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { blocked += mutation.playlistId }
        }
        if (blocked.isEmpty()) load()
    }

    private suspend fun writeOrQueue(mutation: LibraryMutation, write: suspend () -> Unit) {
        try {
            if (!online()) throw IOException("offline")
            write()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (e.isConnectionFailure()) outbox?.scoped(store)?.enqueue(mutation) ?: throw e
            else throw e
        }
    }

    private suspend fun applyLocalAdd(id: Long, trackId: Long) {
        val current = _state.value.playlist?.takeIf { it.id == id } ?: store?.playlist(id) ?: return
        val item = PlaylistItem(itemId = "local-$trackId-${current.tracks.size}", trackId = trackId)
        val saved = current.copy(tracks = current.tracks + item, trackCount = current.trackCount + 1)
        store?.savePlaylist(saved)
        if (_state.value.selectedId == id) _state.update { it.copy(playlist = saved) }
    }

    private suspend fun applyLocalRemove(id: Long, itemId: String) {
        val current = _state.value.playlist?.takeIf { it.id == id } ?: store?.playlist(id) ?: return
        val saved = current.copy(tracks = current.tracks.filterNot { it.itemId == itemId }, trackCount = (current.trackCount - 1).coerceAtLeast(0))
        store?.savePlaylist(saved)
        if (_state.value.selectedId == id) _state.update { it.copy(playlist = saved) }
    }

    private fun refreshAfterWrite(id: Long) {
        load()
        if (_state.value.selectedId == id) open(id, clear = false)
    }
    private fun changed(id: Long) { listRevision++; revisions[id] = (revisions[id] ?: 0) + 1 }

    private fun mutate(editor: Boolean = false, block: suspend () -> Unit): Job? {
        if (_state.value.busy) return null
        _state.update { it.copy(busy = true, editor = it.editor?.copy(error = null)) }
        return jobs.launchIfIdle("mutation") {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (current("mutation")) {
                    if (editor) _state.update { it.copy(editor = it.editor?.copy(error = message(e))) }
                    else onMessage(message(e))
                }
            } finally { if (current("mutation")) _state.update { it.copy(busy = false) } }
        }
    }

    fun reset() {
        jobs.cancelAll(); listRevision++; revisions.clear()
        _state.value = PlaylistState()
    }
}
