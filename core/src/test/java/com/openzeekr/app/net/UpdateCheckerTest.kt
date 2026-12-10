package com.openzeekr.app.net

import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateCheckerTest {
    private fun release(tag: String) = """{"tag_name":"$tag", "body":"Release notes"}"""

    @Test fun newerBuildOpensTheMatchingZeekrMateRelease() {
        val result = UpdateChecker.interpret("0.3.1.9", 200, release("v0.3.1.27")) as UpdateResult.Available
        assertEquals("https://github.com/wysie/ZeekrMate/releases/tag/v0.3.1.27", result.release.url)
        assertEquals("Release notes", result.release.notes)
    }

    @Test fun equalOrOlderReleaseDoesNotPrompt() {
        for (tag in listOf("v0.3.1.27", "0.3.1", "0.3.1.27.0")) {
            assertEquals(UpdateResult.Current, UpdateChecker.interpret("0.3.1.27", 200, release(tag)))
        }
    }

    @Test fun emptyRepositoryHasItsOwnStatus() {
        assertEquals(UpdateResult.NoRelease, UpdateChecker.interpret("1", 404, null))
    }

    @Test fun failuresAreNeverReportedAsUpToDate() {
        for (status in listOf(403, 429, 503)) {
            assertEquals(UpdateResult.Unavailable, UpdateChecker.interpret("1", status, null))
        }
        for (body in listOf("", "{}", "[]", release("next"), """{"tag_name":{}}""")) {
            assertEquals(UpdateResult.Unavailable, UpdateChecker.interpret("1", 200, body))
        }
    }

    private val digest = "a3".repeat(32)
    private val name = "ZeekrMate-0.4.5.apk"
    private val url = "https://github.com/wysie/ZeekrMate/releases/download/v0.4.5/$name"
    private fun asset(file: String = name, link: String = url, hash: String = "sha256:$digest", size: Long = 123) =
        """{"name":"$file","browser_download_url":"$link","size":$size,"digest":"$hash"}"""
    private fun offered(vararg assets: String): ReleaseInfo {
        val json = """{"tag_name":"v0.4.5","body":"Fixes","assets":[${assets.joinToString(",")}]}"""
        return (UpdateChecker.interpret("0.4.4", 200, json) as UpdateResult.Available).release
    }

    @Test fun picksVersionedPhoneApkRegardlessOfAssetOrder() {
        val release = offered(asset(file = "ZeekrMate-Wear.apk"), asset(), asset(file = "$name.sha256"))
        assertEquals(ReleaseApk(url, 123, digest), release.apk)
        assertEquals("Fixes", release.notes)
    }

    @Test fun keepsNotesButDisablesAmbiguousOrUnverifiableDownloads() {
        for (invalid in listOf(emptyArray(), arrayOf(asset(), asset()), arrayOf(asset(file = "debug.apk")),
                arrayOf(asset(link = "https://example.com/$name")), arrayOf(asset(hash = "sha256:")),
                arrayOf(asset(size = 0)))) {
            assertEquals(null, offered(*invalid).apk)
        }
    }

    @Test fun skipsDraftsAndPrereleasesOnStableChannel() {
        for (flag in listOf("draft", "prerelease")) {
            assertEquals(UpdateResult.NoRelease,
                UpdateChecker.interpret("0.4.4", 200, """{"tag_name":"v0.4.5","$flag":true}"""))
        }
    }
}
