package com.androidlab.tuileme.data

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * GitHub Releases 更新检查（公开仓库，不需要 token）。
 *
 * 约定：GitHub Release 的 tag 形如 `v1.2.0`，资产文件名带 flavor 前缀：
 * `tuileme-phone-v1.2.0.apk` / `tuileme-car-v1.2.0.apk`。
 * App 只做「检查 + 提示」；下载在系统浏览器中打开 GitHub Release 资产，不在应用内静默安装。
 *
 * 纯 JVM 可测：解析与版本比较不依赖 Android；[check] 默认用 [HttpURLConnection] 读取
 * `releases/latest`，单测注入 fake fetch。
 */
data class AppRelease(
    val versionName: String,
    val tagName: String,
    val htmlUrl: String,
    val downloadUrl: String,
    val releaseNotes: String,
    val hasMatchingAsset: Boolean,
)

sealed class UpdateCheckResult {
    data class Newer(val currentVersion: String, val release: AppRelease) : UpdateCheckResult()
    data class UpToDate(val currentVersion: String, val latestVersion: String) : UpdateCheckResult()
    data class Failure(val message: String) : UpdateCheckResult()
}

object UpdateChecker {
    const val OWNER = "lucikap"
    const val REPO = "tuileme"
    const val RELEASES_PAGE_URL = "https://github.com/lucikap/tuileme/releases/latest"
    const val LATEST_RELEASE_API = "https://api.github.com/repos/lucikap/tuileme/releases/latest"
    const val PHONE_ASSET_PREFIX = "tuileme-phone-"
    const val CAR_ASSET_PREFIX = "tuileme-car-"

    /** 去掉前缀 v、debug 后缀与 build metadata，只留下用于比较的版本数字。 */
    fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").substringBefore("-").substringBefore("+").trim()

    private fun parts(raw: String): List<Int>? {
        val normalized = normalizeVersion(raw)
        if (normalized.isBlank()) return null
        val pieces = normalized.split('.').map { piece ->
            piece.toIntOrNull() ?: return null
        }
        return pieces.ifEmpty { null }
    }

    /** 语义化版本比较：1.10.0 > 1.9.0；无法解析时保守返回 false。 */
    fun isNewer(candidate: String, current: String): Boolean {
        val c = parts(candidate) ?: return false
        val b = parts(current) ?: return false
        val n = maxOf(c.size, b.size)
        for (i in 0 until n) {
            val cv = c.getOrElse(i) { 0 }
            val bv = b.getOrElse(i) { 0 }
            if (cv != bv) return cv > bv
        }
        return false
    }

    /**
     * 解析 GitHub `releases/latest` 的 JSON。
     * 任何格式问题都归为 [UpdateCheckResult.Failure]，不抛异常。
     */
    fun parseLatest(
        json: String,
        isCar: Boolean,
        currentVersion: String,
    ): UpdateCheckResult {
        val root = runCatching { JSONObject(json) }.getOrElse {
            return UpdateCheckResult.Failure("GitHub 返回了无法解析的数据")
        }
        val tag = root.optString("tag_name").trim()
        val latest = normalizeVersion(tag)
        if (parts(latest) == null) {
            return UpdateCheckResult.Failure("无法识别最新版本号")
        }
        val current = normalizeVersion(currentVersion)
        val htmlUrl = root.optString("html_url").trim().ifBlank { RELEASES_PAGE_URL }
        if (!isNewer(latest, current)) {
            return UpdateCheckResult.UpToDate(current, latest)
        }

        val prefix = if (isCar) CAR_ASSET_PREFIX else PHONE_ASSET_PREFIX
        var assetUrl: String? = null
        val assets = root.optJSONArray("assets")
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name")
                val url = asset.optString("browser_download_url").trim()
                if (url.isNotBlank() && name.startsWith(prefix) &&
                    name.endsWith(".apk", ignoreCase = true)
                ) {
                    assetUrl = url
                    break
                }
            }
        }
        val release = AppRelease(
            versionName = latest,
            tagName = tag,
            htmlUrl = htmlUrl,
            downloadUrl = assetUrl ?: htmlUrl,
            releaseNotes = root.optString("body").trim(),
            hasMatchingAsset = assetUrl != null,
        )
        return UpdateCheckResult.Newer(current, release)
    }

    /**
     * 真实检查。网络/HTTP/JSON 错误都收敛为 [UpdateCheckResult.Failure]（不抛异常）。
     * [fetch] 可注入；默认走 GitHub 公开 API，不携带任何凭证。
     */
    fun check(
        currentVersion: String,
        isCar: Boolean,
        fetch: (String) -> String = ::httpGet,
    ): UpdateCheckResult {
        return try {
            parseLatest(fetch(LATEST_RELEASE_API), isCar, currentVersion)
        } catch (t: Throwable) {
            UpdateCheckResult.Failure(t.message ?: t.javaClass.simpleName)
        }
    }

    private fun httpGet(url: String): String {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 8_000
            instanceFollowRedirects = true
            useCaches = false
            setRequestProperty("User-Agent", "tuileme-update-check")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                val err = connection.errorStream?.use {
                    it.readBytes().toString(StandardCharsets.UTF_8)
                }.orEmpty()
                throw IOException("GitHub HTTP $code${if (err.isBlank()) "" else "：${err.take(160)}"}")
            }
            return connection.inputStream.use {
                it.readBytes().toString(StandardCharsets.UTF_8)
            }
        } finally {
            connection.disconnect()
        }
    }
}
