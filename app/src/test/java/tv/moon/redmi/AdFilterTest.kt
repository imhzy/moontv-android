package tv.moon.redmi

import org.junit.Assert.*
import org.junit.Test
import tv.moon.redmi.AdFilter.Segment

class AdFilterTest {
    private val base = "https://example.org/show/master.m3u8"
    private fun content(group: Int, count: Int = 80) =
        List(count) { Segment("main/$group-$it.ts", 4_000_000, group) }
    private fun insert(group: Int, path: String = "../spot") =
        listOf(3000, 3000, 5000, 3000, 3000, 640).mapIndexed { i, ms ->
            Segment("$path/$i.ts", ms * 1000L, group)
        }
    private fun episode(path: String = "../spot") =
        insert(0, path) + content(1) + insert(2, path) + content(3) + insert(4, path)
    private fun detect(parts: List<Segment>) = AdFilter.detect(base, parts)
    private fun reject(parts: List<Segment>) = assertTrue(detect(parts).isEmpty())

    @Test fun precisionAndPositionsOnSingleVariantPlaylist() {
        val expected = listOf(
            AdBreak(0, 17_640_000, AdPosition.START),
            AdBreak(337_640_000, 355_280_000, AdPosition.MIDDLE),
            AdBreak(675_280_000, 692_920_000, AdPosition.END)
        )
        assertEquals(expected, detect(episode()))
        assertEquals(expected, detect(episode("https://cdn.example.org/static")))
    }

    @Test fun twoInteriorCopiesAreEnoughWithoutOpeningOrClosing() {
        val result = detect(content(0) + insert(1) + content(2) + insert(3) + content(4))
        assertEquals(listOf(320000L, 657640L), result.map { it.startMs })
        assertTrue(result.all { it.position == AdPosition.MIDDLE })
    }

    @Test fun preserveIdenticalOpeningAndCreditsOrTwoCopiesWithOneAtEdge() {
        reject(insert(0) + content(1, 170) + insert(2))
        reject(insert(0) + content(1) + insert(2) + content(3))
        reject(content(0) + insert(1) + content(2) + insert(3))
    }

    @Test fun preserveUnmarkedAndOrdinaryDiscontinuities() {
        reject(episode().map { it.copy(discontinuity = 0) })
        reject((0..39).flatMap { content(it, 5) })
        reject(episode("main"))
        reject(episode("https://example.org/show/main"))
        reject(episode("main/./sub/.."))
        reject(episode() + listOf(Segment("../spot/unique.ts", 4_000_000, 5)))
        reject(episode().map { if (it.url == "main/1-0.ts") it.copy(url = "other/first.ts") else it })
    }

    @Test fun neverApproximateUrlOrDurationOrAcceptPartialMatches() {
        reject(episode().map { it.copy(url = it.url + "?variant=" + it.discontinuity) })
        reject(episode().map { if (it.discontinuity == 2) it.copy(durationUs = it.durationUs + 1) else it })
        reject(episode().map { if (it.url.endsWith("/1.ts")) it.copy(url = "other/1.ts") else it })
        reject(episode().map { if (it.url.startsWith("..")) it.copy(url = "../spot/loop.ts") else it })
        reject(insert(0) + content(1) + insert(2).drop(1) + content(3) + insert(4))
    }

    @Test fun preserveShortsFrequentLoopsAndExcessiveAdRatios() {
        reject(insert(0) + content(1, 40) + insert(2) + content(3, 40) + insert(4))
        reject(insert(0) + content(1, 10) + insert(2) + content(3, 180) + insert(4))
        reject(episode().map { if (it.url.startsWith("..")) it.copy(durationUs = 6_000_000) else it })
        reject(episode().map { if (it.url.startsWith("..")) it.copy(durationUs = 8_000_000) else it })
        reject(episode().map { if (it.url.startsWith("..")) it.copy(durationUs = 500_000) else it })
    }

    @Test fun malformedOrOversizedInputFailsOpen() {
        reject(emptyList())
        reject(episode() + Segment("", 0, 5))
        reject(episode() + Segment("x".repeat(4097), 2000, 5))
        reject(episode() + content(5, 20001))
        assertTrue(AdFilter.detect("invalid", episode()).isEmpty())
    }

    @Test fun skipOnceRespectManualSeekAndKeepOriginalTimestamps() {
        val parts = detect(episode())
        val s = AdSession(parts, AdOptions())
        assertTrue(s.options.notify)
        assertEquals(parts.first(), s.next(0))
        assertNull(s.next(17640))
        s.skipped(parts.first())
        assertEquals(parts.first(), s.last)
        assertNull(s.next(0))
        assertNull(s.next(337639))
        assertEquals(parts[1], s.next(337640))
        s.manualSeek(340000)
        assertNull(s.next(337640))
        assertEquals(parts.last(), s.next(675280))
        assertEquals(0L, s.commentTime(17640))
        assertEquals(320000L, s.commentTime(340000))
        assertEquals(640000L, s.commentTime(675280))
        assertEquals(675280L, parts.last().startMs)
        assertNotNull(AdSession(parts, AdOptions()).next(0))
    }

    @Test fun togglesApplyImmediatelyAndIndependently() {
        val parts = detect(episode())
        val s = AdSession(parts, AdOptions(enabled = false))
        assertTrue(parts.all { s.next(it.startMs) == null })
        assertEquals(675280L, s.commentTime(675280))
        s.options = AdOptions(start = false, end = false, notify = false)
        assertNull(s.next(0))
        assertEquals(parts[1], s.next(337640))
        assertNull(s.next(675280))
        s.options = AdOptions(middle = false)
        assertNull(s.next(337640))
        assertEquals(parts.last(), s.next(675280))
    }
}
