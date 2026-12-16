package com.aimagic.admin

import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject

class GitHubReleasesTest {
    private val installed = AppVersion(1, 3, 0)

    @Test
    fun onlyNewerStableReleasesAreOffered() {
        assertNull(releaseUpdate(metadata("v1.3.0"), installed))
        assertNull(releaseUpdate(metadata("v1.2.9"), installed))
        assertNull(releaseUpdate(metadata("v1.3.1").put("draft", true), installed))
        assertNull(releaseUpdate(metadata("v1.3.1").put("prerelease", true), installed))
        assertFailsWith<IOException> { releaseUpdate(metadata("nightly"), installed) }
        assertEquals(AppVersion(1, 10, 0), releaseUpdate(metadata("v1.10.0"), installed)?.version)
    }

    @Test
    fun rejectsUnverifiedAndUnexpectedAssets() {
        for ((key, value) in mapOf(
            "digest" to "sha256:invalid",
            "size" to 150L * 1024 * 1024,
            "browser_download_url" to "https://example.test/AiMagic-Admin-1.3.1.apk",
            "name" to "unrelated.apk",
            "state" to "new"
        )) {
            val release = metadata("v1.3.1")
            release.getJSONArray("assets").getJSONObject(0).put(key, value)
            assertFailsWith<IOException> { releaseUpdate(release, installed) }
        }
    }

    @Test
    fun readsLatestReleaseWithNoStaffToken() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(metadata("v1.3.1").toString()))
            val github = GitHubReleases(latestUrl = server.url("/releases/latest").toString())
            val result = github.latest(installed)
            assertEquals("AiMagic-Admin-1.3.1.apk", result?.apkName)
            val request = server.takeRequest()
            assertEquals("/releases/latest", request.path)
            assertNull(request.getHeader("Authorization"))
        }
    }

    @Test
    fun streamsProgressAndDeletesInvalidDownloads() {
        MockWebServer().use { server ->
            val content = "signed APK fixture".repeat(4096).toByteArray()
            val hash = MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { "%02x".format(it) }
            val release = requireNotNull(releaseUpdate(metadata("v1.3.1", content.size.toLong(), hash), installed))
                .copy(url = server.url("/apk").toString())
            val github = GitHubReleases()
            val dir = Files.createTempDirectory("aimagic-update-test").toFile()
            val target = dir.resolve("staged.apk")
            try {
                server.enqueue(MockResponse().setBody(okio.Buffer().write(content)))
                val progress = mutableListOf<Long>()
                github.download(release, github.downloadCall(release), target, progress::add)
                assertTrue(progress.size > 1)
                assertTrue(progress.zipWithNext().all { (previous, next) -> previous < next })
                assertEquals(content.size.toLong(), progress.last())
                assertTrue(target.readBytes().contentEquals(content))

                server.enqueue(MockResponse().setBody(okio.Buffer().write(content)))
                val wrong = release.copy(sha256 = "0".repeat(64))
                assertFailsWith<IOException> { github.download(wrong, github.downloadCall(wrong), target) {} }
                assertFalse(target.exists())

                server.enqueue(MockResponse().setBody("partial"))
                assertFailsWith<IOException> { github.download(release, github.downloadCall(release), target) {} }
                assertFalse(target.exists())
            } finally {
                target.delete()
                dir.delete()
            }
        }
    }

    private fun metadata(tag: String, size: Long = 262144L, digest: String = "a".repeat(64)): JSONObject {
        val name = "AiMagic-Admin-${tag.removePrefix("v")}.apk"
        return json("tag_name" to tag, "body" to "Release notes", "published_at" to "2026-12-07T09:00:00Z",
            "assets" to JSONArray().put(json("name" to name, "state" to "uploaded", "size" to size,
                "digest" to "sha256:${digest}", "browser_download_url" to "${RELEASES_WEB}/download/${tag}/${name}")))
    }
    @Test
    fun cacheReuseRequiresTheExpectedSizeAndDigest() {
        val file = Files.createTempFile("synthetic-installer-cache", ".bin").toFile()
        try {
            val bytes = byteArrayOf(1, 2, 3)
            file.writeBytes(bytes)
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val release = AppRelease(AppVersion(1, 3, 1), "fixture", "", hash, 3L, "", "")
            assertTrue(matchesReleaseBytes(file, release))
            assertFalse(matchesReleaseBytes(file, release.copy(size = 4L)))
            file.writeBytes(byteArrayOf(1, 2, 4))
            assertFalse(matchesReleaseBytes(file, release))
        } finally {
            file.delete()
        }
    }
}
