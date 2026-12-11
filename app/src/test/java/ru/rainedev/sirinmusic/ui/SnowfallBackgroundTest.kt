package ru.rainedev.sirinmusic.ui

import java.time.LocalDate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SnowfallBackgroundTest {
    @Test fun seasonStartsDecember15AndEndsJanuary15() {
        assertFalse(isSnowSeason(LocalDate.of(2026, 12, 14)))
        assertTrue(isSnowSeason(LocalDate.of(2026, 12, 15)))
        assertTrue(isSnowSeason(LocalDate.of(2027, 1, 15)))
        assertFalse(isSnowSeason(LocalDate.of(2027, 1, 16)))
    }
}
