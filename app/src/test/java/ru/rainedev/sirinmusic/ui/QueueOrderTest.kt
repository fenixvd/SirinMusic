package ru.rainedev.sirinmusic.ui

import org.junit.Assert.*
import org.junit.Test

class QueueOrderTest {
    @Test fun moveItemRelocatesTrackAndKeepsTheRest() {
        assertEquals(listOf("b", "c", "a"), moveItem(listOf("a", "b", "c"), 0, 2))
        assertEquals(listOf("c", "a", "b"), moveItem(listOf("a", "b", "c"), 2, 0))
        assertEquals(listOf("a", "b", "c"), moveItem(listOf("a", "b", "c"), 1, 1))
        assertEquals(listOf("a", "b"), moveItem(listOf("a", "b"), 4, 0))
    }

    @Test fun currentTrackPinsOnlyAfterScrollingPastIt() {
        assertTrue(shouldPinCurrentTrack(currentIndex = 3, firstVisibleIndex = 5, currentVisible = false))
        assertTrue(shouldPinCurrentTrack(currentIndex = 3, firstVisibleIndex = 3, currentVisible = false))
        assertFalse(shouldPinCurrentTrack(currentIndex = 3, firstVisibleIndex = 2, currentVisible = false))
        assertFalse(shouldPinCurrentTrack(currentIndex = 3, firstVisibleIndex = 5, currentVisible = true))
        assertFalse(shouldPinCurrentTrack(currentIndex = 3, firstVisibleIndex = 3, currentVisible = true))
        assertFalse(shouldPinCurrentTrack(currentIndex = -1, firstVisibleIndex = 5, currentVisible = false))
    }

    @Test fun currentTrackIndexFindsPlayingSong() {
        assertEquals(1, currentTrackIndex(listOf(10, 20, 30), 20))
        assertEquals(-1, currentTrackIndex(listOf(10, 20), 99))
        assertEquals(-1, currentTrackIndex(listOf(10, 20), null))
    }

    @Test fun nowPlayingTitleCollapsesIntoPinnedBar() {
        assertEquals(0f, nowPlayingTitleCollapseProgress(headerVisible = true, titleTopPx = 240f, collapseStartPx = 120f))
        assertEquals(0.5f, nowPlayingTitleCollapseProgress(headerVisible = true, titleTopPx = 60f, collapseStartPx = 120f))
        assertEquals(1f, nowPlayingTitleCollapseProgress(headerVisible = true, titleTopPx = 0f, collapseStartPx = 120f))
        assertEquals(1f, nowPlayingTitleCollapseProgress(headerVisible = false, titleTopPx = 240f, collapseStartPx = 120f))
    }

    @Test fun morphStagesEaseArtworkAndBarSeparately() {
        assertEquals(0f, morphStage(0.1f, 0.16f, 1f))
        assertEquals(0.5f, morphStage(0.58f, 0.16f, 1f), 0.001f)
        assertEquals(1f, morphStage(1f, 0.16f, 1f))
        assertEquals(0f, smoothstep(0f))
        assertEquals(0.5f, smoothstep(0.5f), 0.001f)
        assertEquals(1f, smoothstep(1f))
    }
}
