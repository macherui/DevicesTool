package com.mahcrui.devicestool.updater

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * GitHub Releases 查询 + 版本比较。
 *
 * 只用 HttpURLConnection：不引入 OkHttp / Ktor（参考仓库 Updater-KMP 自己用 Ktor，但它没有
 * 发布物，依赖它只会引入一个无法编译的重依赖）。
 */
object GitHubReleases {

    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 20_000

    /**
     * 查询最新 release 并与 [currentVersion] 比较。
     *
     * 任何异常都折成 [UpdateUiState.Failed]，调用方只管展示文案。
     */
    suspend fun check(currentVersion: String): UpdateUiState = withContext(Dispatchers.IO) {
        try {
            val release = fetchLatest()
            if (release == null) {
                UpdateUiState.Failed("没有找到发布版本（仓库可能还没有 Release）")
            } else if (compareVersions(release.versionName, currentVersion) > 0) {
                UpdateUiState.Available(release)
            } else {
                UpdateUiState.Latest(currentVersion)
            }
        } catch (e: IOException) {
            UpdateUiState.Failed(e.message ?: "网络不可用")
        } catch (e: Exception) {
            UpdateUiState.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun fetchLatest(): ReleaseInfo? {
        val connection = (URL(UpdateRepo.LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/vnd.github+json")
            // GitHub API 强制要求 User-Agent，缺了会 403
            setRequestProperty("User-Agent", "DevicesTool-Android")
        }
        try {
            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND) return null
            if (code !in 200..299) throw IOException("HTTP " + code)
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            return parseRelease(body)
        } finally {
            connection.disconnect()
        }
    }

    /** 解析 releases/latest 的 JSON。字段缺失一律按「没有」处理，不抛异常。 */
    internal fun parseRelease(body: String): ReleaseInfo {
        val json = JSONObject(body)
        val tag = json.optString("tag_name").ifBlank { json.optString("name") }
        val pageUrl = json.optString("html_url").ifBlank { UpdateRepo.RELEASES_PAGE }
        var apkUrl: String? = null
        var apkSize: Long? = null
        val assets = json.optJSONArray("assets")
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name")
                if (!name.endsWith(".apk", ignoreCase = true)) continue
                apkUrl = asset.optString("browser_download_url").takeIf { it.isNotBlank() }
                apkSize = asset.optLong("size").takeIf { it > 0L }
                break
            }
        }
        return ReleaseInfo(
            versionName = normalizeVersion(tag),
            tagName = tag,
            notes = json.optString("body"),
            apkUrl = apkUrl,
            pageUrl = pageUrl,
            apkSize = apkSize,
        )
    }

    /** 去掉前导 v / V，只留版本号。 */
    fun normalizeVersion(tag: String): String {
        val trimmed = tag.trim()
        val stripped = trimmed.removePrefix("v").removePrefix("V")
        return stripped.ifBlank { trimmed }
    }

    /**
     * 版本比较：按非数字切段后逐段比数值（2.10 > 2.9，1.0.1 > 1.0）。
     *
     * 返回 > 0 表示 [a] 更新，< 0 表示 [b] 更新，0 表示相同。
     */
    fun compareVersions(a: String, b: String): Int {
        val left = segments(a)
        val right = segments(b)
        val size = maxOf(left.size, right.size)
        for (i in 0 until size) {
            val l = if (i < left.size) left[i] else 0
            val r = if (i < right.size) right[i] else 0
            if (l != r) return l.compareTo(r)
        }
        return 0
    }

    private fun segments(version: String): List<Int> =
        version.split('.', '-', '_', '+')
            .mapNotNull { part -> part.takeWhile { it.isDigit() }.toIntOrNull() }
}
