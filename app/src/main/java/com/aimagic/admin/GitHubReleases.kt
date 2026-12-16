package com.aimagic.admin

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

internal const val UPDATE_REPOSITORY = "thecoatcard/AiMagic-Admin-Android"
internal const val RELEASES_WEB = "https://github.com/${UPDATE_REPOSITORY}/releases"
private const val APK_LIMIT = 100L * 1024 * 1024

internal data class AppVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<AppVersion> {
    override fun compareTo(other: AppVersion) =
        compareValuesBy(this, other, AppVersion::major, AppVersion::minor, AppVersion::patch)

    override fun toString() = "${major}.${minor}.${patch}"

    companion object {
        private val format = Regex("v?(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)")

        fun parse(value: String): AppVersion? {
            val match = format.matchEntire(value) ?: return null
            val parts = match.groupValues.drop(1).map { it.toIntOrNull() ?: return null }
            return AppVersion(parts[0], parts[1], parts[2])
        }
    }
}

internal data class AppRelease(
    val version: AppVersion,
    val apkName: String,
    val url: String,
    val sha256: String,
    val size: Long,
    val publishedAt: String,
    val notes: String
)

internal fun releaseUpdate(metadata: JSONObject, installed: AppVersion): AppRelease? {
    if (metadata.optBoolean("draft") || metadata.optBoolean("prerelease")) return null
    val tag = metadata.string("tag_name")
    val version = AppVersion.parse(tag) ?: throw IOException("This release has an unsupported version tag.")
    if (version <= installed) return null

    val apk = "AiMagic-Admin-${version}.apk"
    val url = "${RELEASES_WEB}/download/${tag}/${apk}"
    val asset = metadata.items("assets").singleOrNull { it.string("name") == apk && it.string("state") == "uploaded" }
        ?: throw IOException("The GitHub release does not contain an Android installer.")
    val digest = asset.string("digest").lowercase()
    val size = asset.optLong("size")
    if (!Regex("sha256:[a-f0-9]{64}").matches(digest) ||
        asset.string("browser_download_url") != url || size !in 1..APK_LIMIT) {
        throw IOException("GitHub did not provide valid verification details for the installer.")
    }
    return AppRelease(version, apk, url, digest.removePrefix("sha256:"), size,
        metadata.string("published_at"), metadata.string("body").trim().take(12_000))
}

internal fun matchesReleaseBytes(candidate: File, expected: AppRelease): Boolean {
    if (!candidate.isFile || candidate.length() != expected.size) return false
    val digest = MessageDigest.getInstance("SHA-256")
    var read = 0L
    val buffer = ByteArray(32 * 1024)
    candidate.inputStream().use { input ->
        while (true) {
            val length = input.read(buffer)
            if (length < 0) break
            read += length
            if (read > expected.size) return false
            digest.update(buffer, 0, length)
        }
    }
    val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
    return read == expected.size && sha256 == expected.sha256
}

internal class GitHubReleases(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.MINUTES)
        .followSslRedirects(false)
        .build(),
    private val latestUrl: String = "https://api.github.com/repos/${UPDATE_REPOSITORY}/releases/latest"
) {
    fun latest(installed: AppVersion): AppRelease? {
        val request = Request.Builder().url(latestUrl)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException(when (response.code) {
                    403, 429 -> "GitHub is limiting release checks. Try again later."
                    else -> "GitHub could not load the latest release. Try again shortly."
                })
            }
            val input = response.body ?: throw IOException("GitHub returned an empty release.")
            if (!input.source().request(1)) throw IOException("GitHub returned an empty release.")
            if (input.source().request(512 * 1024L + 1)) throw IOException("GitHub returned too much release data.")
            return releaseUpdate(JSONObject(input.source().readUtf8()), installed)
        }
    }

    fun downloadCall(release: AppRelease): Call = client.newCall(Request.Builder().url(release.url).build())

    fun download(release: AppRelease, call: Call, destination: File, progress: (Long) -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32 * 1024)
        var received = 0L
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) throw IOException("GitHub could not download the update.")
                val payload = response.body ?: throw IOException("GitHub returned an empty installer.")
                if (payload.contentLength() >= 0 && payload.contentLength() != release.size) {
                    throw IOException("The download size differs from the GitHub release.")
                }
                destination.outputStream().buffered().use { output ->
                    payload.byteStream().use { input ->
                        while (true) {
                            val count = input.read(buffer)
                            if (count == -1) break
                            received += count
                            if (received > release.size) throw IOException("The download exceeded the expected size.")
                            output.write(buffer, 0, count)
                            digest.update(buffer, 0, count)
                            progress(received)
                        }
                    }
                }
            }
            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            if (received != release.size || sha256 != release.sha256) {
                throw IOException("The downloaded installer failed verification.")
            }
        } catch (error: Exception) {
            destination.delete()
            throw error
        }
    }
}
