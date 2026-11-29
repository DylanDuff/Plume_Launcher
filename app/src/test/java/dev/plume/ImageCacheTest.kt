package dev.plume

import org.junit.Assert.assertEquals
import org.junit.Test

class ImageCacheTest {
    private val hour = 3_600_000L
    private fun e(name: String, hoursAgo: Long, size: Long = 10) = ImageCache.Entry(name, 1_000 * hour - hoursAgo * hour, size)
    private val now = 1_000 * hour

    @Test fun picturesUnusedForTwoDaysGo() {
        val gone = ImageCache.stale(listOf(e("fresh", 1), e("yesterday", 30), e("old", 49)), now, 48 * hour, 1_000)
        assertEquals(listOf("old"), gone)
    }

    @Test fun pastTheSizeLimitTheLeastRecentlyUsedGoFirst() {
        val gone = ImageCache.stale(listOf(e("a", 1, 40), e("b", 5, 40), e("c", 3, 40)), now, 48 * hour, 80)
        assertEquals(listOf("b"), gone)
    }

    @Test fun anAddressAlwaysGetsTheSameName() {
        assertEquals(ImageCache.key("https://example.com/a.jpg"), ImageCache.key("https://example.com/a.jpg"))
        assertEquals(40, ImageCache.key("https://example.com/a.jpg").length)
    }
}
