package com.mahcrui.devicestool.romquery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 结果卡片的显示规则（纯 JVM，不需要 Android 运行时）。
 *
 * 这里钉住的每一条都是卡片上"看得见"的规则：大小单位、MD5 全量、长日志截断、
 * 四条下载链接的 URL 形态、以及"打开"只放行 http(s)。
 */
class RomFormatTest {

    // —— 文件大小 ——

    @Test
    fun fileSizeKeepsServerNumberAndCompletesUnit() {
        // miotaV3 实测下发的是 "6.6G" 这种「数字 + 单位」
        assertEquals("6.6 GB", RomFormat.humanFileSize("6.6G"))
        assertEquals("1.2 MB", RomFormat.humanFileSize("1.2M"))
        assertEquals("512 KB", RomFormat.humanFileSize("512k"))
        assertEquals("6.6 GB", RomFormat.humanFileSize("6.6GB"))
    }

    @Test
    fun fileSizeConvertsRawBytes() {
        assertEquals("1.00 MB", RomFormat.humanFileSize("1048576"))
        assertEquals("6.58 GB", RomFormat.humanFileSize("7059879504"))
        assertEquals("512 B", RomFormat.humanFileSize("512"))
    }

    @Test
    fun fileSizePassesThroughUnknownText() {
        assertEquals("", RomFormat.humanFileSize(""))
        assertEquals("", RomFormat.humanFileSize("   "))
        assertEquals("unknown", RomFormat.humanFileSize("unknown"))
    }

    // —— MD5 ——

    @Test
    fun md5IsFullAndLowerCased() {
        val raw = "E13481F873AF1B41B064B6B23060EE09"
        val text = RomFormat.md5Text(raw)
        assertEquals(32, text.length)
        assertEquals("e13481f873af1b41b064b6b23060ee09", text)
        assertTrue(RomFormat.isMd5(text))
        assertTrue(RomFormat.isMd5(raw))
    }

    @Test
    fun md5RejectsShortOrNonHex() {
        assertFalse(RomFormat.isMd5("e13481f8"))
        assertFalse(RomFormat.isMd5("z13481f873af1b41b064b6b23060ee09"))
    }

    // —— 更新日志截断 ——

    @Test
    fun changelogTruncatesToLimit() {
        val lines = (1..30).map { "· 第 " + it + " 条" }
        val view = RomFormat.changelogView(lines, 12)
        assertTrue(view.truncated)
        assertEquals(12, view.shown.size)
        assertEquals(18, view.hidden)
        assertEquals("· 第 1 条", view.shown.first())
    }

    @Test
    fun changelogShortListIsNotTruncated() {
        val lines = listOf("· 一", "· 二")
        val view = RomFormat.changelogView(lines, 12)
        assertFalse(view.truncated)
        assertEquals(2, view.shown.size)
        assertEquals(0, view.hidden)
    }

    @Test
    fun changelogLimitZeroMeansNoTruncation() {
        val lines = (1..50).map { "line " + it }
        val view = RomFormat.changelogView(lines, 0)
        assertFalse(view.truncated)
        assertEquals(50, view.shown.size)
    }

    @Test
    fun changelogCopyTextKeepsEverything() {
        val lines = (1..30).map { "line " + it }
        val text = RomFormat.joinLines(lines)
        assertTrue(text.startsWith("line 1"))
        assertTrue(text.endsWith("line 30"))
        assertEquals(30, text.split("\n").size)
    }

    // —— 四条下载链接 ——

    @Test
    fun fourDownloadUrlsAreBuiltForOfficialAndCdn() {
        val fileName = "fuxi-ota_full-OS3.0.310.0.WMCCNXM-user-16.0-e13481f873.zip"
        val signed = fileName + "?t=1795777844&s=9cd2f82458b2d9396036987a96d2201c"
        val urls = RomApi.downloadUrlsOf(
            version = "OS3.0.310.0.WMCCNXM",
            rawFilename = signed,
            officialAvailable = true,
        )
        assertEquals(4, urls.size)
        assertEquals("官方线路 1", urls[0].label)
        assertEquals("官方线路 2", urls[1].label)
        assertEquals("CDN 线路 1", urls[2].label)
        assertEquals("CDN 线路 2", urls[3].label)
        // 四条都指向同一个 (版本 / 文件名)，只是主机不同
        val suffix = "/OS3.0.310.0.WMCCNXM/" + signed
        assertTrue(urls[0].url == "https://ultimateota.d.miui.com" + suffix)
        assertTrue(urls[1].url == "https://superota.d.miui.com" + suffix)
        assertTrue(urls[2].url.startsWith("https://bkt-sgp-miui-ota-update-alisgp"))
        assertTrue(urls[3].url == "https://cdnorg.d.miui.com" + suffix)
        urls.forEach { assertTrue("不可打开的链接: " + it.url, RomFormat.isOpenable(it.url)) }
    }

    @Test
    fun onlyTwoCdnUrlsWhenOfficialUnavailable() {
        val urls = RomApi.downloadUrlsOf("OS1.0.1.0.UMCCNXM", "miui_FUXI_OS1.0.1.0.UMCCNXM.zip", false)
        assertEquals(2, urls.size)
        assertEquals("CDN 线路 1", urls[0].label)
        assertEquals("CDN 线路 2", urls[1].label)
    }

    @Test
    fun noUrlsWithoutFileName() {
        assertTrue(RomApi.downloadUrlsOf("OS1.0.1.0.UMCCNXM", "", true).isEmpty())
    }

    // —— 「打开」的放行规则 ——

    @Test
    fun openableAcceptsHttpAndHttpsOnly() {
        assertTrue(RomFormat.isOpenable("https://cdnorg.d.miui.com/a/b.zip"))
        assertTrue(RomFormat.isOpenable("http://update.miui.com/x"))
        assertFalse(RomFormat.isOpenable("file:///sdcard/a.zip"))
        assertFalse(RomFormat.isOpenable("javascript:alert(1)"))
        assertFalse(RomFormat.isOpenable("https://"))
        assertFalse(RomFormat.isOpenable(""))
        assertNull(RomFormat.openableUrl("content://media/1"))
        assertEquals("https://a.b/c", RomFormat.openableUrl("  https://a.b/c  "))
    }
}
