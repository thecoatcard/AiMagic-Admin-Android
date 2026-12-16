package com.aimagic.admin

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal const val API_ORIGIN = "https://aimagicbackend.onrender.com"
internal const val ADMIN_MOBILE_CLIENT = "admin-mobile"

internal class ApiFailure(val status: Int, val code: String, message: String) : IOException(message)

internal fun json(vararg entries: Pair<String, Any?>): JSONObject =
    JSONObject().also { output -> entries.forEach { (key, value) -> output.put(key, value ?: JSONObject.NULL) } }

internal fun JSONObject.string(key: String, fallback: String = ""): String =
    if (isNull(key)) fallback else optString(key, fallback)

internal fun JSONObject.obj(key: String): JSONObject = optJSONObject(key) ?: JSONObject()
internal fun JSONObject.items(key: String): List<JSONObject> = optJSONArray(key).objects()
internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

internal data class Payload(val bytes: ByteArray, val mime: String, val location: String?) {
    fun parsed(): Any = if (bytes.isEmpty()) JSONObject() else JSONTokener(bytes.toString(Charsets.UTF_8)).nextValue()
    fun objectValue(): JSONObject = parsed() as JSONObject
    fun objects(): List<JSONObject> = (parsed() as JSONArray).objects()
}

internal class AiMagicApi(
    private val origin: HttpUrl = API_ORIGIN.toHttpUrl(),
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .build()
) {
    @Volatile var token: String? = null

    fun call(
        method: String,
        path: String,
        query: Map<String, String> = emptyMap(),
        body: JSONObject? = null,
        upload: RequestBody? = null,
        signedIn: Boolean = true,
        download: Boolean = false
    ): Payload {
        val url = origin.newBuilder()
            .encodedPath(path)
            .apply { query.forEach { (key, value) -> if (value.isNotBlank()) addQueryParameter(key, value) } }
            .build()
        val data = upload ?: body?.toString()?.toRequestBody(JSON)
            ?: if (method in setOf("POST", "PATCH", "PUT")) ByteArray(0).toRequestBody(null) else null
        val request = Request.Builder().url(url).method(method, data).apply {
            if (signedIn) token?.let { header("Authorization", "Bearer ${it}") }
            if (!download) header("Accept", "application/json")
        }.build()
        client.newCall(request).execute().use { response ->
            val bytes = response.body?.bytes() ?: ByteArray(0)
            if (response.isSuccessful || download && response.code == 302) {
                return Payload(bytes, response.header("Content-Type").orEmpty(), response.header("Location"))
            }
            val error = runCatching { JSONObject(bytes.toString(Charsets.UTF_8)) }.getOrElse { JSONObject() }
            val code = error.string("code")
            val reason = error.string("message").ifBlank { error.string("error") }
            throw ApiFailure(response.code, code, publicError(response.code, code, reason))
        }
    }

    fun get(path: String, query: Map<String, String> = emptyMap()): JSONObject =
        call("GET", path, query).objectValue().also { validateReadShape(path, it) }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}

private fun validateReadShape(path: String, value: JSONObject) {
    fun objects(vararg names: String) = names.forEach { require(value.opt(it) is JSONObject) }
    fun rows(vararg names: String) = names.forEach { name ->
        val rows = value.optJSONArray(name) ?: throw IllegalArgumentException("Invalid response rows")
        require((0 until rows.length()).all { rows.opt(it) is JSONObject })
    }
    fun count(name: String) { require(value.opt(name) is Number) }

    when (path) {
        "/v1/admin/ai/usage" -> {
            objects("totals")
            rows("by_product", "by_user", "recent_events")
        }
        "/v1/usage" -> { require(value.has("overall") && (value.isNull("overall") || value.opt("overall") is JSONObject)); rows("by_model") }
        "/v1/users/stats" -> { count("total"); objects("by_status", "by_plan") }
        "/v1/tickets/stats" -> objects("by_status", "by_priority")
        "/v1/tickets" -> { count("total"); rows("tickets") }
        "/v1/logs", "/v1/admin/audit-log" -> { count("total"); rows("logs") }
        "/v1/errors" -> { count("total"); rows("errors") }
        "/v1/analytics/users" -> rows("users")
        "/v1/analytics/time-series" -> rows("buckets")
        "/v1/analytics/errors/summary" -> objects("by_type")
    }
}

internal fun publicError(status: Int, code: String, reason: String): String = when (code) {
    "OTP_INVALID" -> when (reason) {
        "too_many_attempts" -> "Too many attempts. Request a new code after the current window expires."
        "otp_expired_or_not_found" -> "This code expired. Request another code."
        else -> "That code did not match. Check the six digits and try again."
    }
    "NOT_WHITELISTED" -> "This email is not allowed to sign in."
    "ACCOUNT_BLOCKED" -> "This account is blocked."
    "STAFF_ACCESS_REVOKED" -> "Your staff access has changed. Sign in with a current staff account."
    "REGISTRATION_DISABLED" -> "AiMagic sign-ins are temporarily disabled."
    "SERVICE_STARTING" -> "AiMagic is starting. Try again shortly."
    else -> when (status) {
        401 -> "Your session expired. Sign in again."
        403 -> "Your account does not have permission for this action."
        429 -> "Too many requests. Wait a moment and try again."
        in 500..599 -> "AiMagic could not complete this request. Try again shortly."
        else -> reason.take(240).ifBlank { "The request could not be completed (HTTP ${status})." }
    }
}

internal fun segment(value: String): String = HttpUrl.Builder()
    .scheme("https").host("example.invalid").addPathSegment(value).build().encodedPath.removePrefix("/")

internal enum class Role {
    ADMIN, OWNER;

    companion object {
        fun from(value: String): Role? = when (value) {
            "admin" -> ADMIN
            "owner" -> OWNER
            else -> null
        }
    }
}
