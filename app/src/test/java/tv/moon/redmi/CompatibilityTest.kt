package tv.moon.redmi

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class CompatibilityTest {
    private val server = MockWebServer()
    private val base = server.url("/tv").toString()
    private val link = "$base/api/tvbox/config?pwd=demo%2Btest&un=dmlld2Vy"
    private fun reply(s: String, status: Int = 200) =
        server.enqueue(MockResponse().setResponseCode(status).setBody(s))
    private suspend fun account(): MoonApi {
        reply("""{"SiteName":"Test","StorageType":"kvrocks"}""")
        server.enqueue(MockResponse().setBody("""{"ok":true}""").addHeader("Set-Cookie", "auth=sample; Path=/"))
        return MoonApi(Login(base, "viewer", "pw")).also {
            it.connect()
            server.takeRequest()
            server.takeRequest()
        }
    }
    @After fun stop() = server.shutdown()

    @Test fun importSeparatesCredentialsIncludingSubpaths() {
        val box = Login.parse(link)
        assertEquals("viewer", box.user)
        assertEquals(base, box.base)
        assertEquals("", box.password)
        assertTrue(box.isBox)
        assertFalse(box.toString().contains("demo"))
        val manual = Login.parse(link, password = "manual")
        assertFalse(manual.isBox)
        assertEquals("manual", manual.password)
        assertEquals("viewer", manual.user)
        assertTrue(runCatching { Login.parse("$base/other?pwd=hidden") }.isFailure)
        assertTrue(runCatching { Login.parse("https://user:pw@test.invalid/api/tvbox/config") }.isFailure)
    }

    @Test fun configKeepsSecretsOnTheOriginAndUsesOnlySearchableSites() = runBlocking {
        MockWebServer().use { source ->
            val endpoint = source.url("/provide/vod?type=all")
            reply("""{"sites":[{"key":"douban_custom","type":1,"api":"$endpoint","searchable":0},
                {"key":"movie","type":1,"api":"$endpoint","name":"一"},
                {"key":"ignored","type":3,"api":"$endpoint"}]}""")
            val api = MoonApi(Login.parse(link))
            api.connect()
            assertEquals("demo+test", server.takeRequest().requestUrl!!.queryParameter("pwd"))
            assertFalse(api.cloud)
            assertEquals(listOf("movie" to "一"), api.sources())
            source.enqueue(MockResponse().setBody("""{"list":[{"vod_id":10,"vod_name":"星海",
                "vod_play_url":"第1集${'$'}https://media.invalid/1.m3u8?q=a%2Bb"}]}"""))
            val found = api.search("星海").single()
            assertEquals("movie+10", found.key)
            assertEquals("https://media.invalid/1.m3u8?q=a%2Bb", found.urls.single())
            val req = source.takeRequest()
            assertNull(req.getHeader("Cookie"))
            assertNull(req.getHeader("Referer"))
            assertEquals(setOf("type","ac","wd"), req.requestUrl!!.queryParameterNames)
            assertEquals("星海", req.requestUrl!!.queryParameter("wd"))
            source.enqueue(MockResponse().setBody("""{"list":[{"vod_id":10,"vod_name":"星海","vod_play_url":"https://media.invalid/1.mp4"}]}"""))
            assertEquals(1, api.detail(found).urls.size)
            assertEquals("10", source.takeRequest().requestUrl!!.queryParameter("ids"))
            api.logout()
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun rejectedSubscriptionNeverAttemptsAccountLogin() = runBlocking {
        val api = MoonApi(Login.parse(link))
        reply("""{"error":"denied"}""", 401)
        assertTrue(runCatching { api.connect() }.exceptionOrNull() is ServiceError)
        assertEquals(1, server.requestCount)
    }

    @Test fun publicBrowseAndDanmakuDiscoveryDoNotSendTheConfigQuery() = runBlocking {
        val api = MoonApi(Login.parse(link))
        reply("""{"sites":[{"key":"one","type":1,"api":"https://cdn.invalid/vod"}]}""")
        api.connect()
        server.takeRequest()
        reply("""<script>window.RUNTIME_CONFIG = {"DANMU_API_BASE_URL":"/comments"};</script>""")
        assertEquals(server.url("/comments").toString(), api.discoverDanmaku())
        assertEquals("/tv/login", server.takeRequest().path)
        reply("""{"list":[{"title":"星海","year":"2026"}]}""")
        assertEquals("星海", api.browse("tv", "热门", 24).single().title)
        val req = server.takeRequest()
        assertEquals("/tv/api/douban/recommends?kind=tv&start=24&limit=24", req.path)
        assertNull(req.getHeader("Cookie"))
    }

    @Test fun emptyDetailUsesOrionSingleSourceContract() = runBlocking {
        val api = account()
        reply("""{"title":"星海","episodes":[]}""")
        reply("""{"results":[{"source":"x","id":23,"title":"星海","episodes":["a","b"]}]}""")
        val found = api.detail(Film("星海", id = "23", source = "x"))
        assertEquals(2, found.urls.size)
        assertEquals("/tv/api/detail?source=x&id=23", server.takeRequest().path)
        val one = server.takeRequest()
        assertEquals("/tv/api/search/one", one.requestUrl!!.encodedPath)
        assertEquals("x", one.requestUrl!!.queryParameter("resourceId"))
        assertEquals("星海", one.requestUrl!!.queryParameter("q"))
        assertEquals("auth=sample", one.getHeader("Cookie"))
        reply("{}", 404)
        assertTrue(api.searchOne("星海", "x").isEmpty())
    }

    @Test fun nonStreamingServerAndSourceSelection() = runBlocking {
        val api = account()
        reply("{}", 400)
        reply("""{"results":[{"source":"a","id":3,"title":"星"},{"source":"b","id":2,"title":"星"}]}""")
        assertEquals("b+2", api.search("星","b").single().key)
        server.takeRequest()
        assertEquals(setOf("q"), server.takeRequest().requestUrl!!.queryParameterNames)
    }

    @Test fun singleFavoriteAndSelectiveDeleteUseEncodedKeys() = runBlocking {
        val api = account()
        reply("null")
        assertNull(api.favorite("site+12"))
        assertEquals("/tv/api/favorites?key=site%2B12", server.takeRequest().path)
        reply("""{"title":"星"}""")
        assertEquals("星", api.favorite("site+12")!!.str("title"))
        server.takeRequest()
        reply("{}")
        api.update("/api/searchhistory", null, "a + b&星")
        val deletion = server.takeRequest()
        assertEquals("DELETE", deletion.method)
        assertEquals("a + b&星", deletion.requestUrl!!.queryParameter("keyword"))
        assertTrue(runCatching { api.update("/api/favorites", null, "") }.isFailure)
        assertEquals(5, server.requestCount)
    }

    @Test fun rawCmsUsesLongestValidLineAndRetainsSignedUrls() {
        val data = JSONObject().put("vod_id", 4).put("vod_name", "星  海").put("vod_year", "中国 2026")
            .put("vod_content","<p>内容</p>").put("vod_play_url",
                "网页\$https://test.invalid/view\$\$\$第1集\$https://a.invalid/1.m3u8?token=abc#第2集\$https://a.invalid/2.mp4#坏\$file:///foo.mp4")
        val film = Cms.film(data, "src", "片源", "星")
        assertEquals(listOf("第1集","第2集"), film.names)
        assertEquals("https://a.invalid/1.m3u8?token=abc", film.urls.first())
        assertEquals("星 海", film.title)
        assertEquals("内容", film.desc)
        assertEquals("2026", film.year)
    }

    @Test fun extrasAndBackupEpisodesKeepOriginalCloudIndices() {
        val f = Film("星海", source="x", id="u", names=listOf("彩蛋1","第02集","第01集","第01集","第03集"),
            urls=listOf("trailer","two","one","copy","three"))
        assertEquals(listOf(2,1,4,0,3), f.guide.order)
        assertEquals(2, f.guide.start)
        assertEquals(1, f.guide.adjacent(2, 1))
        assertEquals(1, f.guide.adjacent(3, 1))
        assertNull(f.guide.adjacent(4,1))
        val saved = Film.parse(f.record(2, 17, 90), f.key)
        assertEquals(3, saved.episode)
        assertEquals("第01集", saved.lastLabel)
        assertEquals(2, f.guide.resume(saved))
        val backup = Film("星海", source="y", id="v", names=listOf("E1","E2"), urls=listOf("1","2"))
        assertEquals(0, backup.guide.corresponding(f, 2))
        assertEquals(0, backup.guide.resume(saved))
        assertNull(backup.guide.corresponding(f, 4))
        assertNull(backup.guide.corresponding(f, 0))
        assertEquals("星海 S1E1", Danmaku.fileName(f, f.guide.start, ""))
    }

    @Test fun newerCloudIndexWinsOverAStaleEpisodeTitle() {
        val film = Film("星海", source = "one", id = "1", names = listOf("第1集","第2集","第3集"),
            urls = listOf("one", "two", "three"))
        val updated = film.record(0, 3, 120).put("index", 3).put("play_time", 45)
        val fromWeb = Film.parse(updated, film.key)
        assertTrue(fromWeb.savedLabel.isBlank())
        assertEquals(2, film.guide.resume(fromWeb))
        assertEquals(45L, fromWeb.seconds)
        assertEquals("星海 S1E3", Danmaku.fileName(film, film.guide.resume(fromWeb)!!, ""))
    }

    @Test fun regionalVarietyUsesSeparateSelectors() = runBlocking {
        val api = account()
        reply("""{"list":[{"title":"综艺"}]}""")
        assertEquals(1, api.browse("tv", "国内综艺", 0).size)
        val url = server.takeRequest().requestUrl!!
        assertEquals("/tv/api/douban/recommends", url.encodedPath)
        assertEquals("综艺", url.queryParameter("category"))
        assertEquals("中国大陆", url.queryParameter("region"))
    }

    @Test fun orionLinkPreservesZeroBasedEpisodeAndMilliseconds() {
        val route = TvRoute.parse("oriontv://play?q=星海&source=one&id=9&episodeIndex=4&position=30000")!!
        assertEquals("one+9", route.film.key)
        assertEquals("星海", route.film.title)
        assertEquals(4, route.episode)
        assertEquals(30000L, route.positionMs)
        assertEquals("search", TvRoute.parse("oriontv:///search?q=test")!!.page)
        assertNull(TvRoute.parse("oriontv://play?url=file:///media"))
        assertNull(TvRoute.parse("oriontv://logout"))
    }

    @Test fun updatesAcceptOnlySameOriginPackagesWithADigest() {
        val url = "https://tv.invalid/releases/version.json"
        val data = JSONObject().put("version", "2.0.0").put("versionCode", 20)
            .put("downloadUrl", "MoonTV.apk").put("sha256", "f".repeat(64))
        assertEquals("https://tv.invalid/releases/MoonTV.apk", Release.parse(url, data).apk)
        assertTrue(runCatching { Release.parse(url, data.put("downloadUrl","https://other.invalid/evil.apk")) }.isFailure)
        assertTrue(runCatching { Release.parse(url, data.put("downloadUrl","MoonTV.apk").put("sha256","")) }.isFailure)
    }
}
