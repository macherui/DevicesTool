package com.machrui.devicestool.updater

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 版本比较 + 「拿到 / 拿不到 release 之后怎么判」的**纯 JVM** 用例（不碰网络、不碰 Android）。
 *
 * [GitHubReleases.checkWith] 把网络那一层抽出去之后，这里可以钉住全部边界：
 * 仓库还没有任何 Release（GitHub 404）、网络失败、release 没有 tag、预发布 tag、缺 .apk 资产。
 */
class GitHubReleasesVersionTest {

    private fun release(
        versionName: String,
        tagName: String = "v" + versionName,
        apkUrl: String? = "https://example.invalid/DevicesTool-" + versionName + ".apk",
    ) = ReleaseInfo(
        versionName = versionName,
        tagName = tagName,
        notes = "",
        apkUrl = apkUrl,
        pageUrl = "https://github.com/macherui/DevicesTool/releases",
        apkSize = 1_234_567L,
    )

    // —— compareVersions：2.10 > 2.9 ——

    @Test
    fun twoDotTenIsNewerThanTwoDotNine() {
        assertTrue(GitHubReleases.compareVersions("2.10", "2.9") > 0)
        assertTrue(GitHubReleases.compareVersions("2.9", "2.10") < 0)
    }

    @Test
    fun moreSegmentsAndEquality() {
        assertTrue(GitHubReleases.compareVersions("1.0.1", "1.0") > 0)
        assertEquals(0, GitHubReleases.compareVersions("2.17", "2.17"))
        assertEquals("2.17 与 2.17.0 应当相等", 0, GitHubReleases.compareVersions("2.17", "2.17.0"))
        assertTrue(GitHubReleases.compareVersions("2.18", "2.17") > 0)
        assertTrue(GitHubReleases.compareVersions("2.17", "2.18") < 0)
    }

    @Test
    fun prereleaseSuffixDoesNotBreakTheComparison() {
        // 预发布 tag：非数字尾巴被丢掉，仍然按数字段比
        assertTrue("2.18-beta1 比 2.17 新", GitHubReleases.compareVersions("2.18-beta1", "2.17") > 0)
        // 同版本的预发布不算「更新」：2.18-beta1 与 2.18 数字段相同 → 相等（不弹更新）
        assertEquals("2.18-beta1 与 2.18 的数字段相同", 0, GitHubReleases.compareVersions("2.18-beta1", "2.18"))
        assertEquals(0, GitHubReleases.compareVersions("2.18", "2.18-beta1"))
    }

    @Test
    fun emptyVersionIsNeverNewer() {
        assertTrue(GitHubReleases.compareVersions("", "2.17") < 0)
    }

    // —— normalizeVersion ——

    @Test
    fun normalizeVersionStripsTheLeadingV() {
        assertEquals("2.2", GitHubReleases.normalizeVersion("v2.2"))
        assertEquals("2.2", GitHubReleases.normalizeVersion("V2.2"))
        assertEquals("2.2", GitHubReleases.normalizeVersion("  v2.2  "))
        assertEquals("2.2", GitHubReleases.normalizeVersion("2.2"))
        assertEquals("", GitHubReleases.normalizeVersion(""))
    }

    // —— checkWith：拿到 / 拿不到 release 之后怎么判 ——

    @Test
    fun noReleaseAtAllIsReportedAsNoRelease() {
        val state = GitHubReleases.checkWith("2.17") { null }
        assertTrue("404（仓库还没有 Release）应当是 Failed", state is UpdateUiState.Failed)
        assertEquals(UpdateFailure.NoRelease, (state as UpdateUiState.Failed).kind)
    }

    @Test
    fun networkFailureIsReportedAsNetwork() {
        val state = GitHubReleases.checkWith("2.17") { throw IOException("Unable to resolve host") }
        assertTrue(state is UpdateUiState.Failed)
        val failed = state as UpdateUiState.Failed
        assertEquals(UpdateFailure.Network, failed.kind)
        assertTrue("失败原因不能为空", failed.message.isNotBlank())
    }

    @Test
    fun unexpectedFailureIsReportedAsOther() {
        val state = GitHubReleases.checkWith("2.17") { throw IllegalStateException("boom") }
        assertTrue(state is UpdateUiState.Failed)
        assertEquals(UpdateFailure.Other, (state as UpdateUiState.Failed).kind)
    }

    @Test
    fun releaseWithoutTagIsAParseFailureNotUpToDate() {
        val state = GitHubReleases.checkWith("2.17") { release("", tagName = "") }
        assertTrue("没有 tag 的 release 不能谎报「已是最新」", state is UpdateUiState.Failed)
        assertEquals(UpdateFailure.Parse, (state as UpdateUiState.Failed).kind)
    }

    @Test
    fun newerReleaseIsAvailable() {
        val state = GitHubReleases.checkWith("2.17") { release("2.18") }
        assertTrue(state is UpdateUiState.Available)
        assertEquals("2.18", (state as UpdateUiState.Available).release.versionName)
    }

    @Test
    fun sameOrOlderReleaseIsLatest() {
        assertEquals(UpdateUiState.Latest("2.17"), GitHubReleases.checkWith("2.17") { release("2.17") })
        assertEquals(UpdateUiState.Latest("2.17"), GitHubReleases.checkWith("2.17") { release("2.16") })
        assertEquals(UpdateUiState.Latest("2.17"), GitHubReleases.checkWith("2.17") { release("2.9") })
    }

    @Test
    fun prereleaseTagStillCountsAsAvailable() {
        val state = GitHubReleases.checkWith("2.17") { release("2.18-beta1", tagName = "v2.18-beta1") }
        assertTrue(state is UpdateUiState.Available)
    }

    @Test
    fun releaseWithoutApkAssetIsStillAvailable() {
        // 缺资产不改变「有没有新版本」的判断；UI 用 update_no_apk 提示
        val state = GitHubReleases.checkWith("2.17") { release("2.18", apkUrl = null) }
        assertTrue(state is UpdateUiState.Available)
        assertNull((state as UpdateUiState.Available).release.apkUrl)
    }
}
