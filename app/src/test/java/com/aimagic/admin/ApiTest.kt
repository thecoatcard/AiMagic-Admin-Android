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
            server.enqueue(MockResponse().setBody("""{"totals":{"total_requests":3},"by_product":[],"by_user":[],"recent_events":[]}"""))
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
            val product = filter.gatewayProductParam()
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
        assertEquals(listOf("", "web", "flow", "interview", "dictation", "coatcard", "api"), gatewayProductFilters.map { it.gatewayProductParam() })
        assertEquals(Role.ADMIN, Role.from("admin"))
        assertEquals(Role.OWNER, Role.from("owner"))
        assertNull(Role.from("user"))
        assertNull(Role.from(""))
        val range = gatewayWindow(7, Instant.parse("2026-12-07T10:00:00.123456Z"))
        assertEquals("2026-11-30T10:00:00.123Z", range["from"])
        assertEquals("2026-12-07T10:00:00.123Z", range["to"])
    }
    @Test
    fun auditDatesUseLocalCalendarDaysAndInclusiveUtcBounds() {
        val utc = java.time.ZoneId.of("UTC")
        assertEquals(mapOf("from" to "", "to" to ""), auditLocalDayBounds("", "", utc))
        assertEquals("2026-12-16T23:59:59.999Z", auditLocalDayBounds("", "2026-12-16", utc)["to"])
        val india = java.time.ZoneId.of("Asia/Kolkata")
        assertEquals("2026-12-15T18:30:00Z", auditLocalDayBounds("2026-12-16", "", india)["from"])
        val newYork = java.time.ZoneId.of("America/New_York")
        assertEquals(mapOf("from" to "2026-03-08T05:00:00Z", "to" to "2026-03-09T03:59:59.999Z"),
            auditLocalDayBounds("2026-03-08", "2026-03-08", newYork))
        assertEquals(mapOf("from" to "2026-11-01T04:00:00Z", "to" to "2026-11-02T04:59:59.999Z"),
            auditLocalDayBounds("2026-11-01", "2026-11-01", newYork))
    }
    @Test
    fun auditShowsOnlySafeDeveloperRevocationMetadata() {
        val safe = listOf("key_id", "prefix")
        assertEquals(safe, developerRevocationAuditFields("developer_key.revoke"))
        assertEquals(safe, developerRevocationAuditFields("developer_key.admin_revoke"))
        assertTrue(developerRevocationAuditFields("developer_key.rotate").isEmpty())
        assertTrue(developerRevocationAuditFields("developer_key.admin_revoke_extra").isEmpty())
    }
    @Test
    fun readShapeDistinguishesEmptyFromMalformedWithoutRequiringOptionalMetadata() {
        MockWebServer().use { server ->
            server.start()
            val api = AiMagicApi(server.url("/"))
            fun reply(body: String) = server.enqueue(MockResponse().setBody(body))
            reply("""{"totals":{"total_requests":0},"by_product":[],"by_user":[],"recent_events":[]}""")
            assertEquals(0, api.get("/v1/admin/ai/usage").obj("totals").getInt("total_requests"))
            reply("""{"overall":null,"by_model":[]}""")
            assertTrue(api.get("/v1/usage").isNull("overall"))
            reply("""{"total":0,"logs":[]}""")
            assertEquals(0, api.get("/v1/admin/audit-log").getInt("total"))
            reply("""{"total":0,"logs":{}}""")
            assertFailsWith<IllegalArgumentException> { api.get("/v1/logs") }
            reply("""{"by_status":[],"by_priority":{}}""")
            assertFailsWith<IllegalArgumentException> { api.get("/v1/tickets/stats") }
        }
    }
    @Test
    fun replyConfirmationClearsOnlyTheDraftThatWasSent() {
        val firstTicket = TicketReplyDraft().apply { message = "first draft" }
        val secondTicket = TicketReplyDraft().apply { message = "separate draft" }
        assertTrue(!firstTicket.clearIfMatches("older draft", null))
        assertEquals("first draft", firstTicket.message)
        assertTrue(firstTicket.clearIfMatches("first draft", null))
        assertEquals("", firstTicket.message)
        assertEquals("separate draft", secondTicket.message)
    }
    @Test
    fun privateNoteDraftPinsItsBaselineUntilExplicitConflictReview() {
        val draft = StaffNoteDraft()
        val oldServer = JSONObject("""{"admin_notes":"unversioned"}""")
        assertNull(StaffNoteSnapshot.read(oldServer))
        assertNull(draft.submission())
        val first = StaffNoteSnapshot.read(JSONObject("""{"admin_notes":"before","admin_notes_version":null}"""))
        draft.observe(first)
        draft.text = "my draft"
        val latest = StaffNoteSnapshot("other staff edit", "v2")
        draft.observe(latest)
        assertTrue(draft.submission()!!.has("expected_admin_notes_version"))
        assertTrue(draft.submission()!!.isNull("expected_admin_notes_version"))
        draft.markConflict()
        draft.observe(latest)
        assertNull(draft.submission())
        assertEquals("my draft", draft.text)
        draft.acceptReviewed(latest)
        assertEquals("v2", draft.submission()!!.getString("expected_admin_notes_version"))
        draft.confirmSaved(StaffNoteSnapshot("my draft", "v3"), "my draft")
        assertNull(draft.submission())
        draft.text = "unsaved"
        draft.observe(null)
        assertNull(draft.submission())
        assertEquals("unsaved", draft.text)
    }
}
