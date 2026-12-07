package com.aimagic.admin

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject

class ApiTest {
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
        assertEquals(Role.ADMIN, Role.from("admin"))
        assertEquals(Role.OWNER, Role.from("owner"))
        assertNull(Role.from("user"))
        assertNull(Role.from(""))
        val range = gatewayWindow(7, Instant.parse("2026-12-07T10:00:00.123456Z"))
        assertEquals("2026-11-30T10:00:00.123Z", range["from"])
        assertEquals("2026-12-07T10:00:00.123Z", range["to"])
    }
}
