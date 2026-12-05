package com.machrui.devicestool.updater

import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * releases/latest 的 JSON 解析（无 tag / 无资产 / 非法 JSON 的边界）。
 *
 * `org.json` 在**纯 JVM** 单测里是 android.jar 的空壳（调用即抛），所以这一组跑 Robolectric；
 * 纯 JVM 的版本比较与判定逻辑见 [GitHubReleasesVersionTest]。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GitHubReleaseParseTest {

    @Test
    fun fullReleaseIsParsed() {
        val body = """
            {
              "tag_name": "v2.18",
              "html_url": "https://github.com/macherui/DevicesTool/releases/tag/v2.18",
              "body": "## 新增\n- 检查更新",
              "assets": [
                {
                  "name": "DevicesTool-2.18-release.apk",
                  "browser_download_url": "https://example.invalid/a.apk",
                  "size": 12345678
                },
                {
                  "name": "notes.txt",
                  "browser_download_url": "https://example.invalid/n.txt",
                  "size": 10
                }
              ]
            }
        """.trimIndent()
        val release = GitHubReleases.parseRelease(body)
        assertEquals("2.18", release.versionName)
        assertEquals("v2.18", release.tagName)
        assertEquals("https://github.com/macherui/DevicesTool/releases/tag/v2.18", release.pageUrl)
        assertTrue("更新说明应当原样带出", release.notes.contains("检查更新"))
        assertEquals("https://example.invalid/a.apk", release.apkUrl)
        assertEquals("APK 体积", 12_345_678L, release.apkSize!!)
    }

    @Test
    fun releaseWithoutApkAssetHasNoDownloadUrl() {
        val body = """
            {"tag_name":"v2.18","html_url":"https://example.invalid/r","body":"",
             "assets":[{"name":"notes.txt","browser_download_url":"https://example.invalid/n.txt","size":10}]}
        """.trimIndent()
        val release = GitHubReleases.parseRelease(body)
        assertNull("没有 .apk 资产时不能给出下载地址", release.apkUrl)
        assertNull(release.apkSize)
        assertEquals("2.18", release.versionName)
    }

    @Test
    fun releaseWithoutAssetsArrayFallsBackToTheReleasesPage() {
        val release = GitHubReleases.parseRelease("""{"tag_name":"v2.18","body":""}""")
        assertNull(release.apkUrl)
        assertNull(release.apkSize)
        assertEquals(UpdateRepo.RELEASES_PAGE, release.pageUrl)
    }

    @Test
    fun missingTagFallsBackToNameThenToEmpty() {
        val byName = GitHubReleases.parseRelease("""{"name":"v2.18","assets":[]}""")
        assertEquals("2.18", byName.versionName)
        val neither = GitHubReleases.parseRelease("""{"assets":[]}""")
        assertEquals("", neither.versionName)
        assertEquals("", neither.tagName)
    }

    @Test
    fun malformedJsonFails() {
        val failure = runCatching { GitHubReleases.parseRelease("not json") }.exceptionOrNull()
        assertTrue("非法 JSON 应当抛 JSONException，实际：" + failure, failure is JSONException)
    }
}
