package com.androidlab.tuileme.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject

class UpdateCheckerTest {

    private fun releaseJson(
        tag: String = "v1.3.0",
        body: String = "### 新功能\n- 翻页更顺滑\n- 更新入口上线",
        phone: Boolean = true,
        car: Boolean = true,
        html: String = "https://github.com/lucikap/tuileme/releases/tag/v1.3.0",
    ): String {
        val assets = JSONArray()
        if (phone) {
            assets.put(
                JSONObject()
                    .put("name", "tuileme-phone-v1.3.0.apk")
                    .put(
                        "browser_download_url",
                        "https://github.com/lucikap/tuileme/releases/download/v1.3.0/tuileme-phone-v1.3.0.apk",
                    )
            )
        }
        if (car) {
            assets.put(
                JSONObject()
                    .put("name", "tuileme-car-v1.3.0.apk")
                    .put(
                        "browser_download_url",
                        "https://github.com/lucikap/tuileme/releases/download/v1.3.0/tuileme-car-v1.3.0.apk",
                    )
            )
        }
        return JSONObject()
            .put("tag_name", tag)
            .put("html_url", html)
            .put("body", body)
            .put("assets", assets)
            .toString()
    }

    @Test
    fun normalizeVersion_handlesPrefixDebugAndBuildMetadata() {
        assertEquals("1.2.0", UpdateChecker.normalizeVersion("v1.2.0"))
        assertEquals("1.2.0", UpdateChecker.normalizeVersion(" 1.2.0-debug "))
        assertEquals("1.2.0", UpdateChecker.normalizeVersion("v1.2.0+20261229"))
        assertEquals("", UpdateChecker.normalizeVersion("   "))
    }

    @Test
    fun isNewer_comparesNumericSegmentsNotStrings() {
        assertTrue(UpdateChecker.isNewer("v1.10.0", "1.9.0"))
        assertTrue(UpdateChecker.isNewer("1.2.1", "1.2.0-debug"))
        assertTrue(UpdateChecker.isNewer("2.0", "1.99.99"))
        assertFalse(UpdateChecker.isNewer("1.2.0", "1.2.0"))
        assertFalse(UpdateChecker.isNewer("v1.1.9", "1.2.0"))
        assertFalse(UpdateChecker.isNewer("not-a-version", "1.2.0"))
        assertFalse(UpdateChecker.isNewer("1.2.0", "not-a-version"))
    }

    @Test
    fun newerRelease_phoneSelectsPhoneAssetAndKeepsNotes() {
        val result = UpdateChecker.parseLatest(releaseJson(), isCar = false, currentVersion = "1.2.0")
        assertTrue(result is UpdateCheckResult.Newer)
        val newer = result as UpdateCheckResult.Newer
        assertEquals("1.3.0", newer.release.versionName)
        assertEquals("v1.3.0", newer.release.tagName)
        assertEquals(
            "https://github.com/lucikap/tuileme/releases/download/v1.3.0/tuileme-phone-v1.3.0.apk",
            newer.release.downloadUrl,
        )
        assertTrue(newer.release.hasMatchingAsset)
        assertTrue(newer.release.releaseNotes.contains("更新入口上线"))
    }

    @Test
    fun newerRelease_carSelectsCarAsset() {
        val result = UpdateChecker.parseLatest(releaseJson(), isCar = true, currentVersion = "1.2.0")
        val newer = result as UpdateCheckResult.Newer
        assertEquals(
            "https://github.com/lucikap/tuileme/releases/download/v1.3.0/tuileme-car-v1.3.0.apk",
            newer.release.downloadUrl,
        )
        assertTrue(newer.release.hasMatchingAsset)
    }

    @Test
    fun newerRelease_withoutFlavorAsset_fallsBackToReleasePage() {
        val result = UpdateChecker.parseLatest(
            releaseJson(phone = false, car = true),
            isCar = false,
            currentVersion = "1.2.0",
        )
        val newer = result as UpdateCheckResult.Newer
        assertFalse(newer.release.hasMatchingAsset)
        assertEquals("https://github.com/lucikap/tuileme/releases/tag/v1.3.0", newer.release.downloadUrl)
    }

    @Test
    fun sameOrOlderVersion_isUpToDate() {
        val same = UpdateChecker.parseLatest(releaseJson(tag = "v1.2.0"), isCar = false, currentVersion = "1.2.0-debug")
        assertTrue(same is UpdateCheckResult.UpToDate)
        assertEquals("1.2.0", (same as UpdateCheckResult.UpToDate).latestVersion)

        val older = UpdateChecker.parseLatest(releaseJson(tag = "v1.1.0"), isCar = false, currentVersion = "1.2.0")
        assertTrue(older is UpdateCheckResult.UpToDate)
    }

    @Test
    fun malformedResponses_areFailureNotCrash() {
        assertTrue(UpdateChecker.parseLatest("not-json", false, "1.2.0") is UpdateCheckResult.Failure)
        assertTrue(UpdateChecker.parseLatest("{}", false, "1.2.0") is UpdateCheckResult.Failure)
        assertTrue(UpdateChecker.parseLatest("""{"tag_name":"nightly"}""", false, "1.2.0") is UpdateCheckResult.Failure)
        assertTrue(UpdateChecker.parseLatest("""{"tag_name":"v1.3.0"}""", false, "1.2.0") is UpdateCheckResult.Newer)
    }

    @Test
    fun check_usesLatestApiAndPropagatesResultOrFailure() {
        var requested: String? = null
        val newer = UpdateChecker.check("1.2.0", false) { url ->
            requested = url
            releaseJson()
        }
        assertTrue(newer is UpdateCheckResult.Newer)
        assertEquals(UpdateChecker.LATEST_RELEASE_API, requested)
        assertEquals("https://api.github.com/repos/lucikap/tuileme/releases/latest", requested)

        val failure = UpdateChecker.check("1.2.0", false) { throw java.io.IOException("offline") }
        assertTrue(failure is UpdateCheckResult.Failure)
        assertTrue((failure as UpdateCheckResult.Failure).message.contains("offline"))
    }
}
