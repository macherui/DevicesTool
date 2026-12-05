package com.machrui.devicestool.updater

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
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

    /** 非 2xx 且非 404 的响应：带上状态码，按 [UpdateFailure.Http] 展示。 */
    private class HttpStatusException(val code: Int) : IOException("HTTP " + code)

    /**
     * 查询最新 release 并与 [currentVersion] 比较。
     *
     * 任何异常都折成 [UpdateUiState.Failed]（带 [UpdateFailure] 分类），调用方只管展示文案。
     */
    suspend fun check(currentVersion: String): UpdateUiState = withContext(Dispatchers.IO) {
        checkWith(currentVersion) { fetchLatest() }
    }

    /**
     * 拿到（或拿不到）release 之后怎么判 —— 纯逻辑，不碰网络。
     *
     * 抽出来是为了让纯 JVM 单测能钉住边界：
     *  - [fetch] 返回 null = 仓库还没有任何 Release（GitHub 对空仓库返回 404）；
     *  - [fetch] 抛 [IOException] = 网络不可用；
     *  - release 没有 tag（[ReleaseInfo.versionName] 为空）= 解析失败，不谎报「已是最新」；
     *  - 预发布 tag（v2.18-beta1）与缺 .apk 资产（[ReleaseInfo.apkUrl] 为 null）照常判「有新版本」，
     *    没有 APK 的情况由 UI 用 update_no_apk 提示。
     */
    internal fun checkWith(currentVersion: String, fetch: () -> ReleaseInfo?): UpdateUiState =
        try {
            val release = fetch()
            when {
                release == null -> UpdateUiState.Failed("", UpdateFailure.NoRelease)
                release.versionName.isBlank() ->
                    UpdateUiState.Failed("tag_name missing", UpdateFailure.Parse)
                compareVersions(release.versionName, currentVersion) > 0 -> UpdateUiState.Available(release)
                else -> UpdateUiState.Latest(currentVersion)
            }
        } catch (e: HttpStatusException) {
            UpdateUiState.Failed(e.message ?: ("HTTP " + e.code), UpdateFailure.Http)
        } catch (e: IOException) {
            UpdateUiState.Failed(e.message.orEmpty(), UpdateFailure.Network)
        } catch (e: JSONException) {
            UpdateUiState.Failed(e.message.orEmpty(), UpdateFailure.Parse)
        } catch (e: Exception) {
            UpdateUiState.Failed(e.message ?: e.javaClass.simpleName, UpdateFailure.Other)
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
            // 404 = 仓库还没有任何 Release（GitHub 对空仓库就是这么回的），不是错误
            if (code == HttpURLConnection.HTTP_NOT_FOUND) return null
            if (code !in 200..299) throw HttpStatusException(code)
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
