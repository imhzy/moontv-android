package tv.moon.redmi

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class ApiTest {
    private val moon = MockWebServer()
    private val base = moon.url("/tv").toString()
    private val api = MoonApi(Login(base, "viewer", "secret"))
    private fun json(s: String) = MockResponse().setBody(s).setHeader("Content-Type", "application/json")
    private fun loggedIn(token: String) = json("""{"ok":true}""").addHeader("Set-Cookie", "auth=$token; Path=/; SameSite=lax")
    private suspend fun login() {
        moon.enqueue(json("""{"StorageType":"redis","SiteName":"客厅"}"""))
        moon.enqueue(loggedIn("a"))
        api.connect()
        assertEquals("redis", api.storage)
        assertEquals("/tv/api/server-config", moon.takeRequest().path)
        assertEquals("viewer", JSONObject(moon.takeRequest().body.readUtf8()).getString("username"))
    }

    @After fun close() = moon.shutdown()

    @Test fun renewsExactlyOnceAndDiscoveryReadsTheInlineObject() = runBlocking {
        login()
        moon.enqueue(MockResponse().setResponseCode(401))
        moon.enqueue(loggedIn("b"))
        moon.enqueue(MockResponse().setBody("""<script>window.RUNTIME_CONFIG = {"DANMU_API_BASE_URL":"https://dm.example/path/"};</script>"""))
        assertEquals("https://dm.example/path", api.discoverDanmaku())
        assertEquals("auth=a", moon.takeRequest().getHeader("Cookie"))
        assertEquals("/tv/api/login", moon.takeRequest().path)
        assertEquals("auth=b", moon.takeRequest().getHeader("Cookie"))
    }

    @Test fun streamDoesNotDoubleCountAggregatedResults() = runBlocking {
        login()
        val film = """{"source":"a","source_name":"甲","id":123,"title":"星 海","episodes":["https://m.example/1.m3u8"]}"""
        moon.enqueue(MockResponse().setBody("""{"site":"a","pageResults":[$film]}
            |{"failedSources":[]}
            |{"aggregatedResults":[$film]}
        """.trimMargin()))
        val batches = mutableListOf<Film>()
        val results = api.search("星 海", "a,b") { batches.addAll(it) }
        assertEquals(results, batches)
        assertEquals("a+123", results.single().key)
        val req = moon.takeRequest()
        assertEquals("星 海", req.requestUrl?.queryParameter("q"))
        assertEquals("a,b", req.requestUrl?.queryParameter("sources"))
    }

    @Test fun commentsUseExternalServiceWithoutLoginCookie() = runBlocking {
        login()
        MockWebServer().use { service ->
            val dm = DanmakuApi(service.url("/external").toString(), api)
            service.enqueue(json("""{"matches":[{"episodeId":101,"episodeTitle":"第1集"}]}"""))
            service.enqueue(MockResponse().setBody("""<i><d p="1,5,25,333">测试</d></i>"""))
            assertEquals(1000L, dm.automatic(Film("星海"), 0, "qq")!!.single().ms)
            val request = service.takeRequest()
            assertNull(request.getHeader("Cookie"))
            assertEquals("星海 S1E1 @qq", JSONObject(request.body.readUtf8()).getString("fileName"))
            assertEquals("/external/api/v2/comment/101?format=xml", service.takeRequest().path)
        }
    }

    @Test fun missingMatchEndpointFallsBackToEpisodeListAndJson() = runBlocking {
        val dm = DanmakuApi(base, api)
        moon.enqueue(MockResponse().setResponseCode(404))
        moon.enqueue(json("""{"animes":[{"animeTitle":"山","episodes":[{"episodeId":9,"episodeTitle":"第5集"}]}]}"""))
        moon.enqueue(MockResponse().setResponseCode(406))
        moon.enqueue(json("""{"comments":[{"p":"1,5,255","m":"好"}]}"""))
        val comments = dm.automatic(Film("山", names = listOf("第5集")), 0, "qq")
        assertEquals("好", comments!!.single().text)
        repeat(3) { moon.takeRequest() }
        assertEquals("/tv/api/v2/comment/9?format=json", moon.takeRequest().path)
        assertEquals(4, moon.requestCount)
    }

    @Test fun manualChoiceTracksNumberAcrossJumpsAndGaps() {
        val series = Series("山", listOf(Track("c", "第 3 集"), Track("b", "第2集"), Track("a", "第1集")))
        val pick = TrackSelection(series, 2, 1)
        assertEquals("b", pick.resolve(2)?.id)
        assertEquals("c", pick.resolve(3)?.id)
        assertNull(pick.resolve(4))
        assertNull(series.copy(tracks = series.tracks.filterNot { it.id == "b" }).forEpisode(2))
        assertEquals("c", TrackSelection(series, 1, 1).resolve(2)?.id)
    }

    @Test fun nextEpisodeSkipsWrongMatchAndSearchesOtherSources() = runBlocking {
        val dm = DanmakuApi(base, api)
        val film = Film("星海", names = listOf("第1集", "第2集"))
        moon.enqueue(json("""{"comments":[]}"""))
        moon.enqueue(json("""{"matches":[{"episodeId":1,"episodeTitle":"第1集"}]}"""))
        moon.enqueue(json("""{"animes":[
          {"animeTitle":"星海","episodes":[{"episodeId":2,"episodeTitle":"第2集"}]},
          {"animeTitle":"星海 第二季","episodes":[{"episodeId":8,"episodeTitle":"第2集"}]},
          {"animeTitle":"星 海","episodes":[{"episodeId":3,"episodeTitle":"第 2 集"}]}]}"""))
        moon.enqueue(json("""{"comments":[{"p":"1,5,255","m":"第二集"}]}"""))
        assertEquals("第二集", dm.automatic(film, 1, "qq", Track("2", "第2集"))!!.single().text)
        assertEquals("/tv/api/v2/comment/2?format=xml", moon.takeRequest().path)
        assertEquals("星海 S1E2 @qq", JSONObject(moon.takeRequest().body.readUtf8()).getString("fileName"))
        assertTrue(moon.takeRequest().path!!.contains("/search/episodes"))
        assertEquals("/tv/api/v2/comment/3?format=xml", moon.takeRequest().path)
    }

    @Test fun failedMatchStillSearchesByEpisodeNumber() = runBlocking {
        moon.enqueue(MockResponse().setResponseCode(500))
        moon.enqueue(json("""{"animes":[{"animeTitle":"山","episodes":[{"episodeId":2,"episodeTitle":"第2集"}]}]}"""))
        moon.enqueue(json("""{"comments":[]}"""))
        val result = DanmakuApi(base, api).automatic(Film("山", names = listOf("第2集")), 0, "")
        // An empty comment response must not trigger another request to the same track.
        assertTrue(result!!.isEmpty())
        assertEquals(3, moon.requestCount)
    }

    @Test fun neverFollowsLoginRedirectsToAnotherOrigin() = runBlocking {
        MockWebServer().use { external ->
            moon.enqueue(json("""{"StorageType":"redis","SiteName":"客厅"}"""))
            moon.enqueue(MockResponse().setResponseCode(307).addHeader("Location", external.url("/login")))
            assertTrue(runCatching { api.connect() }.exceptionOrNull() is ServiceError)
            assertEquals(0, external.requestCount)
        }
    }
}
