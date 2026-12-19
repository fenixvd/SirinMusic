package ru.rainedev.sirinmusic.playback

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.rainedev.sirinmusic.data.PlaybackState

class PlaybackOutboxTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun eventsAndStateSurviveUntilReplace() = runBlocking {
        val outbox = PlaybackOutbox(folder.newFile("outbox.json").also { it.delete() })
        outbox.enqueue(PlaybackEventRecord("skip", 7, "session", eventId = "e1"))
        outbox.saveState(PlaybackState("session", 7, 3.0, 1.0, false, "client"))
        val snapshot = outbox.snapshot()
        assertEquals("e1", snapshot.events.single().eventId)
        assertEquals(7L, snapshot.playback!!.trackId)
        outbox.replace(PlaybackOutboxState())
        assertTrue(outbox.snapshot().events.isEmpty())
        assertNull(outbox.snapshot().playback)
    }
}
