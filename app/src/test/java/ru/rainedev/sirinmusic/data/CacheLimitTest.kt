package ru.rainedev.sirinmusic.data

import org.junit.Assert.*
import org.junit.Test

class CacheLimitTest {
    @Test fun customGigabytesBecomeBytesAndBack() {
        assertEquals(2L * CACHE_LIMIT_GB_BYTES, parseCacheLimitGb("2"))
        assertEquals((1.5 * CACHE_LIMIT_GB_BYTES).toLong(), parseCacheLimitGb("1,5"))
        assertEquals("2", cacheLimitGbText(2L * CACHE_LIMIT_GB_BYTES))
        assertEquals("0.3", cacheLimitGbText(CacheSettings.DEFAULT_LIMIT_BYTES))
    }

    @Test fun rejectsEmptyAndOutOfRangeLimits() {
        assertNull(parseCacheLimitGb(""))
        assertNull(parseCacheLimitGb("0"))
        assertNull(parseCacheLimitGb("0.05"))
        assertNull(parseCacheLimitGb("513"))
        assertNull(parseCacheLimitGb("abc"))
        assertNull(parseCacheLimitGb("NaN"))
    }
}
