package dev.n2k02.localadb
import org.junit.Assert.*
import org.junit.Test

class FreshSummaryCacheTest {
    @Test fun cachedSummaryExpiresAndRejectsClockRollback() {
        val cache = FreshSummaryCache<Pair<Int, Int>>(5000)
        assertNull(cache.read(10))
        cache.publish(cache.generation(), 100, 2 to 7)
        assertEquals(2 to 7, cache.read(5099))
        assertNull(cache.read(5100))
        assertNull(cache.read(99))
    }
    @Test fun invalidationRejectsLateInFlightResults() {
        val cache = FreshSummaryCache<Int>(5000)
        val old = cache.generation()
        cache.publish(old, 100, 1)
        cache.invalidate()
        cache.publish(old, 200, 9)
        assertNull(cache.read(201))
        cache.publish(cache.generation(), 300, 2)
        assertEquals(2, cache.read(301))
    }
    @Test fun zeroIsAValidVerifiedSummary() {
        val cache = FreshSummaryCache<Int>(5000)
        cache.publish(cache.generation(), 0, 0)
        assertEquals(0, cache.read(1))
    }
}
