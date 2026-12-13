package com.aimagic.admin

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

class ApiTest {
    @Test
    fun isolatedStaffSessionReachesOverviewAndSignsOut() {
        MockWebServer().use { server ->
            val api = AiMagicApi(server.url("/"))
            val email = "staff@example.test"
            server.enqueue(MockResponse().setBody("""{"session_client":"admin-mobile"}"""))
            server.enqueue(MockResponse().setBody("""{"token":"mobile-token"}"""))
            server.enqueue(MockResponse().setBody("""{"email":"staff@example.test","role":"admin"}"""))
            server.enqueue(MockResponse().setBody("""{"pulse":"healthy"}"""))
            server.enqueue(MockResponse().setBody("""{"totals":{"total_requests":3}}"""))
            server.enqueue(MockResponse().setResponseCode(204))
            val slot = api.call("POST", "/auth/login", signedIn = false,
                body = json("email" to email, "client" to ADMIN_MOBILE_CLIENT)).objectValue().string("session_client")
            assertEquals(ADMIN_MOBILE_CLIENT, slot)
            api.token = api.call("POST", "/auth/verify", signedIn = false,
                body = json("email" to email, "otp" to "123456", "client" to slot)).objectValue().string("token")
            assertEquals(Role.ADMIN, Role.from(api.get("/auth/me").string("role")))
            assertEquals("healthy", api.get("/v1/admin/health").string("pulse"))
            assertEquals(3, api.get("/v1/admin/ai/usage", mapOf("limit" to "1")).obj("totals").getInt("total_requests"))
            api.call("POST", "/auth/logout")
            val requests = List(6) { server.takeRequest() }
            assertEquals(listOf("POST", "POST", "GET", "GET", "GET", "POST"), requests.map { it.method })
            assertEquals(listOf("/auth/login", "/auth/verify", "/auth/me", "/v1/admin/health",
                "/v1/admin/ai/usage?limit=1", "/auth/logout"), requests.map { it.path })
            requests.take(2).forEach {
                assertNull(it.getHeader("Authorization"))
                assertEquals(ADMIN_MOBILE_CLIENT, JSONObject(it.body.readUtf8()).getString("client"))
            }
            requests.drop(2).forEach { assertEquals("Bearer mobile-token", it.getHeader("Authorization")) }
        }
    }

    @Test
    fun localBackendStaffOverview() {
        val base = System.getenv("AIMAGIC_LOCAL_TEST_URL").orEmpty()
        org.junit.Assume.assumeTrue(base.isNotEmpty())
        require(base.matches(Regex("http://127[.]0[.]0[.]1:[0-9]+")))
        val api = AiMagicApi(base.toHttpUrl()).apply { token = requireNotNull(System.getenv("AIMAGIC_TEST_TOKEN")) }
        assertTrue(Role.from(api.get("/auth/me").string("role")) != null)
        assertTrue(api.get("/v1/admin/health").has("pulse"))
        assertTrue(api.get("/v1/users/stats").has("total"))
        assertTrue(api.get("/v1/tickets/stats").has("by_status"))
        for (filter in gatewayProductFilters) {
            val product = filter.filterValue()
            val usage = api.get("/v1/admin/ai/usage", mapOf("limit" to "1", "product" to product))
            assertTrue(usage.obj("totals").has("total_requests"))
            if (product.isNotEmpty()) assertTrue(usage.items("by_product").all { it.string("product") == product })
        }
        assertTrue(api.get("/v1/admin/ai/keys/health").has("keys"))
    }

    @Test
    fun emailInPathAndSearchQueryAreEncodedSeparately() {
        MockWebServer().use { server ->
            val api = AiMagicApi(server.url("/"))
            api.token = "session"
            server.enqueue(MockResponse().setBody("""{"email":"a+b@example.com"}"""))
            val email = "a+b@example.com"
            val result = api.get("/v1/users/${segment(email)}", mapOf("search" to "a + b", "status" to ""))
            val request = server.takeRequest()
            assertEquals(email, result.string("email"))
            assertEquals(email, request.requestUrl!!.pathSegments.last())
            assertEquals("a + b", request.requestUrl!!.queryParameter("search"))
            assertNull(request.requestUrl!!.queryParameter("status"))
            assertEquals("Bearer session", request.getHeader("Authorization"))
        }
    }

    @Test
    fun otpDoesNotCarryAnExistingSession() {
        MockWebServer().use { server ->
            val api = AiMagicApi(server.url("/")).apply { token = "old-session" }
            server.enqueue(MockResponse().setBody("""{"message":"OTP sent"}"""))
            api.call("POST", "/auth/login", body = json("email" to "staff@example.com"), signedIn = false)
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertNull(request.getHeader("Authorization"))
            assertEquals("staff@example.com", JSONObject(request.body.readUtf8()).getString("email"))
        }
    }

    @Test
    fun bodylessPostAndJsonDeleteFollowExistingContracts() {
        MockWebServer().use { server ->
            val api = AiMagicApi(server.url("/"))
            server.enqueue(MockResponse().setBody("""{"paused":true}"""))
            assertTrue(api.call("POST", "/v1/queue/pause").objectValue().getBoolean("paused"))
            assertEquals(0L, server.takeRequest().bodySize)
            server.enqueue(MockResponse().setResponseCode(204))
            val result = api.call("DELETE", "/v1/admin/whitelist", body = json("type" to "domain", "value" to "example.com"))
            assertTrue(result.bytes.isEmpty())
            val request = server.takeRequest()
            assertEquals("DELETE", request.method)
            assertEquals("example.com", JSONObject(request.body.readUtf8()).getString("value"))
        }
    }

    @Test
    fun externalDownloadDoesNotFollowTheRedirectWithStaffHeaders() {
        MockWebServer().use { server ->
            val api = AiMagicApi(server.url("/")).apply { token = "session" }
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", server.url("/external").toString()))
            val payload = api.call("GET", "/v1/tools/abc/download", download = true)
            assertEquals(server.url("/external").toString(), payload.location)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun failuresNormalizeOtpAndPermissionErrors() {
        MockWebServer().use { server ->
            val api = AiMagicApi(server.url("/"))
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"code":"OTP_INVALID","error":"invalid_otp"}"""))
            val error = assertFailsWith<ApiFailure> { api.call("POST", "/auth/verify", body = json()) }
            assertEquals("OTP_INVALID", error.code)
            assertTrue(error.message.orEmpty().contains("six digits"))
            server.enqueue(MockResponse().setResponseCode(403).setBody("""{"code":"FORBIDDEN","error":"Forbidden"}"""))
            assertFailsWith<ApiFailure> { api.get("/v1/admin/system") }.also { assertEquals(403, it.status) }
        }
    }

    @Test
    fun staffGateAndDateWindowMatchTheBackend() {
        assertEquals(listOf("", "web", "flow", "interview", "dictation", "coatcard"), gatewayProductFilters.map { it.filterValue() })
        assertEquals(Role.ADMIN, Role.from("admin"))
        assertEquals(Role.OWNER, Role.from("owner"))
        assertNull(Role.from("user"))
        assertNull(Role.from(""))
        val range = gatewayWindow(7, Instant.parse("2026-12-07T10:00:00.123456Z"))
        assertEquals("2026-11-30T10:00:00.123Z", range["from"])
        assertEquals("2026-12-07T10:00:00.123Z", range["to"])
    }
}
