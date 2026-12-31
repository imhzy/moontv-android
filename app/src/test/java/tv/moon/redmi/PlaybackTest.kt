package tv.moon.redmi

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlaybackTest {
    @Test fun roundTripProgressMatchesMoonTVSecondsAndOneBasedEpisodes() {
        val film = Film.parse(JSONObject("""{"id":17,"source":"one","source_name":"本地",
            "title":"星海","episodes":["a","b"],"episodes_titles":["先导","第12集"]}"""))
        assertEquals("one+17", film.key)
        assertEquals("第12集", film.label(1))
        val data = film.record(1, 9, 30)
        assertEquals(2, data.getInt("index"))
        assertEquals(2, data.getInt("total_episodes"))
        assertEquals(9, data.getInt("play_time"))
        val resume = Film.parse(data, film.key)
        assertEquals(0.3f, resume.progress, 0.001f)
        assertEquals(film.key, resume.key)
        assertFalse(film.record().has("index"))
    }

    @Test fun outroIsNegativeOnWire() {
        val skip = Skip(true, 63, 42)
        assertEquals(-42, skip.json().getInt("outro_time"))
        assertEquals(skip, Skip.parse(skip.json()))
        assertEquals(Skip(), Skip.parse(null))
    }

    @Test fun parseLiveUrlsAndIgnoreInvalidSchemes() {
        val entries = channels("""#EXTM3U
            #EXTINF:-1 group-title="电视" tvg-logo="logo",新闻
            channel.m3u8
            #EXTINF:-1,电影
            https://cdn.example/video.ts?x=3
            #EXTINF:-1,无效
            file:///private""".trimIndent(), "https://tv.example/a/list.m3u")
        assertEquals(2, entries.size)
        assertEquals(Channel("新闻", "电视", "https://tv.example/a/channel.m3u8", "logo"), entries[0])
        assertEquals("电影", entries[1].name)
    }

    @Test fun xmlAndJsonFormatsKeepTimingAndColor() {
        val list = Danmaku.xml("""<i><d p="3.4,4,25,255,x">乙</d>
            <d p="0.5,1,25,16777215">甲 &amp; 乙</d><d p="x">invalid</d>
            <d p="NaN,1,25,0">bad</d></i>""".reader())
        assertEquals(listOf(Comment(500, 1, -1, "甲 & 乙"), Comment(3400, 4, 0xff0000ff.toInt(), "乙")), list)
        val json = Danmaku.json("""{"comments":[{"p":"4.0,5,255","m":"乙","t":0.125},{"p":"2,1,0","m":"丙"}]}""")
        assertEquals(Comment(125, 5, 0xff0000ff.toInt(), "乙"), json[0])
        assertEquals(2000L, json[1].ms)
        assertEquals("一", Danmaku.json("""{"data":[{"text":"一","time":4}]}""").single().text)
    }

    @Test fun episodeAndSeasonAreTakenFromTheLabelBeforePosition() {
        val f = Film("某剧 第2季", names = listOf("先导", "第012集 正片", "EP03", "S02E06"))
        assertEquals("某剧 第2季 S2E12 @bilibili1", Danmaku.fileName(f, 1, "bilibili1"))
        assertEquals("某剧 第2季 S2E1", Danmaku.fileName(f, 0, ""))
        assertEquals("某剧 第2季 S2E3", Danmaku.fileName(f, 2, ""))
        assertEquals("某剧 第2季 S2E6", Danmaku.fileName(f, 3, ""))
        assertEquals("某剧第十一季 S11E1", Danmaku.fileName(Film("某剧第十一季"), 0, ""))
        assertEquals("某剧S03 S3E3", Danmaku.fileName(Film("某剧S03"), 2, ""))
    }

    @Test fun timelineAvoidsOverlapAndRebuildsOnBackwardSeek() {
        val timeline = Timeline().apply {
            items = listOf(0L, 50L, 1100L, 15000L).map { Comment(it, 1, -1, it.toString()) }
        }
        fun draw(ms: Long): List<String> {
            timeline.advance(ms, 1, 1000, 8000L) { 100f }
            return timeline.active.map { it.comment.text }
        }
        assertEquals(listOf("0"), draw(200))
        assertEquals(listOf("0", "1100"), draw(1200))
        assertEquals(listOf("0", "1100"), draw(1200))
        assertEquals(listOf("15000"), draw(15200))
        assertEquals(listOf("0"), draw(55))
        timeline.items = emptyList()
        assertTrue(draw(55).isEmpty())
    }

    @Test fun fixedCommentsReserveLanesAndExpire() {
        val timeline = Timeline().apply {
            items = listOf(Comment(10, 4, -1, "下"), Comment(10, 5, -1, "上"), Comment(110, 1, -1, "被挡"))
        }
        timeline.advance(150, 2, 100, 7000) { 30f }
        assertEquals(listOf(1, 0), timeline.active.map { it.lane })
        timeline.advance(4100, 2, 100, 7000) { 30f }
        assertTrue(timeline.active.isEmpty())
    }

    @Test fun masterPlaylistReportsHighestAdvertisedResolution() {
        val source = """#EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1280x720
            low.m3u8
            #EXT-X-STREAM-INF:RESOLUTION=1920x1080,BANDWIDTH=4200000
            high.m3u8
            #EXTINF:5,RESOLUTION=3840x2160
            segment.ts"""
        assertEquals(1080, StreamInfo.maxHeight(source))
        assertNull(StreamInfo.maxHeight("#EXTM3U\n#EXTINF:3,\n0.ts"))
    }

    @Test fun preservePrefixesAndEncodeQueries() {
        assertEquals("http://192.168.0.25:3000/test", " 192.168.0.25:3000/test/ ".address())
        assertEquals("https://tv.example", "tv.example".address())
        assertEquals("https://tv.example/f?key=a%2Bb", url("https://tv.example", "/f", "key" to "a+b"))
        assertTrue(runCatching { "file:///sdcard".address() }.isFailure)
        assertTrue(runCatching { "https://me:secret@host".address() }.isFailure)
    }
}
