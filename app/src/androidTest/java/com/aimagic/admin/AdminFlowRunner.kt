package com.aimagic.admin

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import java.util.Collections
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaType
import okio.Buffer

class AdminFlowRunner : Instrumentation() {
    private val requests = Collections.synchronizedList(mutableListOf<FakeRequest>())
    @Volatile private var staffRole = "owner"
    @Volatile private var usersRead: java.util.concurrent.CountDownLatch? = null
    @Volatile private var usersResponse = "unchanged"
    private var capturePreviews = false

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        capturePreviews = arguments?.getString("capturePreviews") == "true"
        start()
    }

    override fun newActivity(classLoader: ClassLoader, className: String, intent: Intent): Activity {
        return super.newActivity(classLoader, className, intent).also { activity ->
            if (activity is MainActivity) {
                if (android.os.Build.VERSION.SDK_INT >= 27) activity.setShowWhenLocked(true)
                val client = OkHttpClient.Builder().addInterceptor { chain ->
                    val request = chain.request()
                    val body = Buffer().also { buffer -> request.body?.writeTo(buffer) }.readUtf8()
                    val call = FakeRequest(request.method, request.url.encodedPath, body, request.header("Authorization"))
                    requests.add(call)
                    val (status, contents) = fixture(call)
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status)
                        .message("Fixture").body(contents.toResponseBody("application/json".toMediaType())).build()
                }.build()
                activity.api = AiMagicApi(client = client)
            }
        }
    }

    override fun onStart() {
        val result = Bundle()
        try {
            ownerFlow()
            administratorFlow()
            nonStaffFlow()
            assertSeen("POST", "/auth/login")
            assertSeen("POST", "/auth/verify", "\"client\":\"admin-mobile\"")
            assertSeen("GET", "/v1/admin/health")
            assertSeen("PATCH", "/v1/tickets/test-ticket", "\"admin_notes\":\"Fixture note\"")
            assertSeen("GET", "/v1/admin/audit-log")
            assertSeen("GET", "/v1/keys/gateway")
            assertSeen("GET", "/v1/models/gateway-routing")
            assertSeen("GET", "/v1/queue/status")
            assertSeen("POST", "/v1/queue/pause")
            assertSeen("PATCH", "/v1/admin/system/payment", "\"upi_1\":\"updated@bank\"")
            assertSeen("POST", "/v1/admin/announcements", "\"target_audience\":\"all\"")
            assertSeen("POST", "/auth/logout")
            check(requests.filter { it.path.startsWith("/v1/") }.all { it.auth == "Bearer fixture-token" })
            verifyProductionConnection()
            result.putString("stream", "\nPassed: live backend connectivity; Users delayed refresh, unchanged records, new records, offline fallback, cached navigation and automatic sync; profile; Support draft and targeted note save; Usage; Owner controls; theme; role gate.\n")
            finish(Activity.RESULT_OK, result)
        } catch (error: Throwable) {
            result.putString("stream", "\n" + error.stackTraceToString())
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun verifyProductionConnection() {
        val production = AiMagicApi()
        val health = production.call("GET", "/health/deep", signedIn = false).objectValue()
        check(health.string("status") == "ok") { "The production backend is degraded" }
        val denial = runCatching { production.get("/auth/me") }.exceptionOrNull()
        check(denial is ApiFailure && denial.status == 401) { "Production did not reject an unauthenticated session request" }
    }

    @Suppress("DEPRECATION")
    private fun ownerFlow() {
        val activity = launch()
        awaitText(activity, "Coatcard AiMagic")
        capture(activity, "login-light")
        signIn(activity, "owner@example.test")
        awaitText(activity, "Overview")
        awaitText(activity, "Healthy")
        awaitText(activity, "Total Users")
        capture(activity, "overview-light")
        click(activity, "Users")
        verifyDirectorySync(activity)
        capture(activity, "users")
        clickParent(activity, "customer@example.test")
        awaitText(activity, "User details")
        awaitText(activity, "Change plan")
        capture(activity, "user-profile")
        click(activity, "Support")
        awaitText(activity, "Fixture support ticket")
        capture(activity, "support")
        clickParent(activity, "Fixture support ticket")
        val oldNotes = awaitText(activity, "Private staff notes")
        val oldConversation = awaitText(activity, "Conversation")
        edit(activity, 0, "Keep this reply draft")
        val oldDraft = awaitText(activity, "Keep this reply draft")
        editLast(activity, "Fixture note")
        click(activity, "Save private notes")
        until { seen("PATCH", "/v1/tickets/test-ticket") }
        until { find(activity, "Syncing…") == null }
        check(find(activity, "Private staff notes") === oldNotes)
        check(find(activity, "Conversation") === oldConversation)
        check(find(activity, "Keep this reply draft") === oldDraft)
        click(activity, "Usage")
        awaitText(activity, "Gateway totals")
        capture(activity, "usage")
        click(activity, "More")
        clickParent(activity, "Audit log")
        awaitText(activity, "Recorded administrative events")
        runOnMainSync(activity::onBackPressed)
        clickParent(activity, "Provider keys")
        clickParent(activity, "Gateway credentials")
        awaitText(activity, "Fixture key")
        runOnMainSync(activity::onBackPressed)
        runOnMainSync(activity::onBackPressed)
        clickParent(activity, "Models and routing")
        clickParent(activity, "Gateway routing")
        awaitText(activity, "Web chat")
        runOnMainSync(activity::onBackPressed)
        runOnMainSync(activity::onBackPressed)
        clickParent(activity, "Legacy queue")
        val oldQueue = awaitText(activity, "Fixture queue")
        click(activity, "Pause queue")
        confirmDialog(activity)
        until { seen("POST", "/v1/queue/pause") }
        awaitReplacement(activity, "Fixture queue", oldQueue)
        runOnMainSync(activity::onBackPressed)
        clickParent(activity, "Platform settings")
        clickParent(activity, "Payment details")
        val oldPayment = awaitText(activity, "UPI destinations")
        edit(activity, 0, "updated@bank")
        click(activity, "Review destination changes")
        check(!seen("PATCH", "/v1/admin/system/payment"))
        confirmDialog(activity)
        until { seen("PATCH", "/v1/admin/system/payment") }
        awaitReplacement(activity, "UPI destinations", oldPayment)
        runOnMainSync(activity::onBackPressed)
        runOnMainSync(activity::onBackPressed)
        clickParent(activity, "Announcements")
        click(activity, "New announcement")
        edit(activity, 0, "Fixture announcement")
        editLast(activity, "Fixture broadcast")
        click(activity, "Preview and publish")
        click(activity, "Publish announcement")
        check(!seen("POST", "/v1/admin/announcements"))
        confirmDialog(activity)
        until { seen("POST", "/v1/admin/announcements") }
        awaitText(activity, "New announcement")
        runOnMainSync(activity::onBackPressed)
        click(activity, "Appearance")
        runOnMainSync {
            val options = checkNotNull(activity.activeDialog?.listView)
            check(options.adapter.count == 9) { "App should expose every frontend theme and System" }
            options.performItemClick(options.getChildAt(2), 2, options.adapter.getItemId(2))
        }
        awaitText(activity, "Sign out")
        runOnMainSync { check(activity.palette.id == "dark" && activity.palette.accent == android.graphics.Color.rgb(60, 131, 246)) }
        click(activity, "Overview")
        awaitText(activity, "Healthy")
        capture(activity, "overview-dark")
        click(activity, "More")
        signOut(activity)
    }

    private fun verifyDirectorySync(activity: MainActivity) {
        val cachedRow = awaitText(activity, "customer@example.test")
        val slow = java.util.concurrent.CountDownLatch(1)
        usersRead = slow
        try {
            click(activity, "Refresh screen")
            awaitText(activity, "Syncing…")
            check(find(activity, "customer@example.test") === cachedRow)
            check(find(activity, "Loading…") == null)
        } finally {
            slow.countDown()
            usersRead = null
        }
        until { find(activity, "Syncing…") == null }
        check(find(activity, "customer@example.test") === cachedRow)

        usersResponse = "offline"
        click(activity, "Refresh screen")
        awaitText(activity, "Cached")
        check(find(activity, "customer@example.test") === cachedRow)

        usersResponse = "updated"
        click(activity, "Refresh screen")
        awaitText(activity, "new@example.test")
        click(activity, "Overview")
        val revisit = java.util.concurrent.CountDownLatch(1)
        usersRead = revisit
        try {
            click(activity, "Users")
            awaitText(activity, "Syncing…")
            check(find(activity, "new@example.test") != null)
            check(find(activity, "Loading…") == null)
        } finally {
            revisit.countDown()
            usersRead = null
        }
        until { find(activity, "Syncing…") == null }
        usersResponse = "background"
        until("Background sync did not update the directory", timeoutMs = 42_000) {
            find(activity, "background@example.test") != null
        }
    }

    private fun administratorFlow() {
        staffRole = "admin"
        val activity = launch()
        signIn(activity, "admin@example.test")
        awaitText(activity, "Healthy")
        click(activity, "More")
        awaitText(activity, "Administrator")
        check(find(activity, "Owner operations") == null)
        check(find(activity, "Provider keys") == null)
        signOut(activity)
    }

    private fun signOut(activity: MainActivity) {
        awaitText(activity, "Sign out")
        click(activity, "Sign out")
        confirmDialog(activity)
        awaitText(activity, "Send sign-in code")
        runOnMainSync(activity::finish)
    }

    private fun confirmDialog(activity: MainActivity) {
        runOnMainSync {
            val confirm = checkNotNull(activity.activeDialog?.getButton(android.content.DialogInterface.BUTTON_POSITIVE))
            confirm.performClick()
        }
    }

    private fun nonStaffFlow() {
        staffRole = "user"
        val activity = launch()
        signIn(activity, "user@example.test")
        awaitText(activity, "Use an AiMagic administrator or owner account.")
        check(find(activity, "Overview") == null)
        runOnMainSync(activity::finish)
    }

    private fun launch(): MainActivity {
        val intent = Intent(Intent.ACTION_MAIN).setClassName(targetContext.packageName, MainActivity::class.java.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return startActivitySync(intent) as MainActivity
    }

    private fun signIn(activity: MainActivity, email: String) {
        awaitText(activity, "Send sign-in code")
        editLast(activity, email)
        click(activity, "Send sign-in code")
        awaitText(activity, "Verify and sign in")
        editLast(activity, "123456")
        click(activity, "Verify and sign in")
    }

    private fun click(activity: MainActivity, text: String) {
        val view = awaitText(activity, text)
        until { var ready = false; runOnMainSync { ready = view.isEnabled }; ready }
        runOnMainSync { check(view.performClick()) { "Could not click ${text}" } }
    }

    private fun clickParent(activity: MainActivity, text: String) {
        val view = awaitText(activity, text)
        runOnMainSync {
            val target = generateSequence(view as View?) { it.parent as? View }.first { it.isClickable }
            check(target.performClick()) { "Could not open ${text}" }
        }
    }

    private fun editLast(activity: MainActivity, text: String) {
        edit(activity, -1, text)
    }

    private fun edit(activity: MainActivity, index: Int, text: String) {
        runOnMainSync {
            val fields = flatten(activity.window.decorView).filterIsInstance<EditText>().toList()
            check(fields.isNotEmpty())
            fields[if (index < 0) fields.lastIndex else index].setText(text)
        }
    }

    private fun awaitText(activity: MainActivity, text: String): View {
        var view: View? = null
        until("Missing screen text: ${text}") { view = find(activity, text); view != null }
        return checkNotNull(view)
    }

    private fun awaitReplacement(activity: MainActivity, text: String, old: View) {
        until("Screen did not refresh: ${text}") {
            val view = find(activity, text)
            view != null && view !== old
        }
    }

    private fun capture(activity: MainActivity, name: String) {
        if (!capturePreviews) return
        SystemClock.sleep(550)
        runOnMainSync {
            val content = activity.findViewById<View>(android.R.id.content)
            val image = android.graphics.Bitmap.createBitmap(content.width, content.height, android.graphics.Bitmap.Config.ARGB_8888)
            content.draw(android.graphics.Canvas(image))
            activity.filesDir.resolve("${name}.png").outputStream().use {
                check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        }
    }

    private fun find(activity: MainActivity, value: String): View? {
        var match: View? = null
        runOnMainSync {
            match = flatten(activity.window.decorView).firstOrNull { view ->
                view.contentDescription == value || view is TextView && view.text.toString() == value
            }
        }
        return match
    }

    private fun flatten(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(flatten(view.getChildAt(index)))
    }

    private fun until(failure: String = "Timed out", timeoutMs: Long = 8_000, done: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        do {
            if (done()) return
            SystemClock.sleep(60)
        } while (SystemClock.uptimeMillis() < deadline)
        error(failure)
    }

    private fun assertSeen(method: String, path: String, fragment: String = "") {
        check(seen(method, path, fragment)) { "Missing ${method} ${path}" }
    }

    private fun seen(method: String, path: String, fragment: String = "") = synchronized(requests) {
        requests.any { it.method == method && it.path == path && fragment in it.body }
    }

    private fun fixture(request: FakeRequest): Pair<Int, String> {
        val body = when (request.path) {
            "/auth/login" -> """{"session_client":"admin-mobile"}"""
            "/auth/verify" -> """{"token":"fixture-token"}"""
            "/auth/logout" -> """{"message":"Logged out"}"""
            "/auth/me" -> """{"role":"${staffRole}","email":"${staffRole}@example.test"}"""
            "/v1/admin/health" -> """{"pulse":"healthy","timestamp":"2026-12-07T00:00:00Z","mongo":{"status":"up"},"redis":{"status":"up"},"queue":{"waiting":1,"failed":0}}"""
            "/v1/admin/ai/keys/health" -> """{"keys":{"active":2}}"""
            "/v1/users/stats" -> """{"total":2,"by_status":{"active":2},"by_plan":{"premium":1}}"""
            "/v1/users" -> {
                usersRead?.await(5, java.util.concurrent.TimeUnit.SECONDS)
                when (usersResponse) {
                    "offline" -> return 503 to """{"error":"Fixture unavailable"}"""
                    "updated" -> """{"users":[{"email":"customer@example.test","role":"user","status":"active","plan":"free"},{"email":"new@example.test","role":"user","status":"active","plan":"premium"}],"total":2}"""
                    "background" -> """{"users":[{"email":"customer@example.test","role":"user","status":"active","plan":"free"},{"email":"background@example.test","role":"user","status":"active","plan":"premium"}],"total":2}"""
                    else -> """{"users":[{"email":"customer@example.test","role":"user","status":"active","plan":"free"}],"total":1}"""
                }
            }
            "/v1/users/customer@example.test" -> """{"email":"customer@example.test","role":"user","status":"active","plan":"free"}"""
            "/v1/tickets/stats" -> """{"total":1,"by_status":{"open":1},"by_priority":{"high":1}}"""
            "/v1/tickets" -> """{"total":1,"tickets":[{"id":"test-ticket","subject":"Fixture support ticket","user_email":"customer@example.test","status":"open","priority":"high"}]}"""
            "/v1/tickets/test-ticket" -> {
                val note = if (seen("PATCH", request.path)) "Fixture note" else ""
                """{"id":"test-ticket","subject":"Fixture support ticket","user_email":"customer@example.test","status":"open","priority":"high","admin_notes":"${note}", "messages":[]}"""
            }
            "/v1/admin/ai/usage" -> """{"from":"2026-11-30T00:00:00Z","to":"2026-12-07T00:00:00Z","totals":{"total_requests":124,"succeeded":118,"failed":6},"by_product":[{"product":"web","requests":84},{"product":"flow","requests":40}],"by_user":[],"recent_events":[{"operation":"web_chat","product":"web","status":"SUCCEEDED","occurred_at":"2026-12-07T00:00:00Z"}]}"""
            "/v1/admin/audit-log" -> """{"logs":[],"total":0}"""
            "/v1/keys/gateway" -> """{"credentials":[{"id":"key-id","display_hint":"Fixture key","status":"active"}]}"""
            "/v1/models/gateway-routing" -> """{"routes":[{"product":"web","operation":"web_chat","kind":"stream","default_model":"fixture-model"}],"imported":[]}"""
            "/v1/queue/status" -> """{"queue":"Fixture queue","counts":{"waiting":1,"paused":${if (seen("POST", "/v1/queue/pause")) 1 else 0}}}"""
            "/v1/queue/pause" -> """{"paused":true}"""
            "/v1/system/payment-details" -> """{"upi_1":"${if (seen("PATCH", "/v1/admin/system/payment")) "updated@bank" else "initial@bank"}","upi_2":"","has_qr":false}"""
            "/v1/admin/system/payment" -> """{"updated":true,"upi_1":"updated@bank"}"""
            "/v1/admin/announcements" -> if (request.method == "POST") """{"_id":"fixture","title":"Fixture announcement"}""" else "[]"
            else -> return 404 to """{"error":"No fixture for this request"}"""
        }
        return 200 to body
    }

    private data class FakeRequest(val method: String, val path: String, val body: String, val auth: String?)
}
