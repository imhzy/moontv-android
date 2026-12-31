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
            val track = dm.match(Film("星海"), 0, "qq")!!
            assertEquals(1000L, dm.load(track).single().ms)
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
        val track = dm.match(Film("山", names = listOf("第5集")), 0, "qq")!!
        assertEquals("9", track.id)
        assertEquals("好", dm.load(track).single().text)
        assertEquals(4, moon.requestCount)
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
