package com.machrui.devicestool.romquery

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * XMS（getXmsVer）的请求参数与响应解析测试。
 *
 * 响应样本按真机返回的结构裁剪（fuxi / OS3.0.310.0.WMCCNXM / C11）：
 * \`{"xmsVersion":{"size":898779185,"curVer":null,"lastVer":"C11"},
 *   "apkLists":[{"name":"小爱同学-内测-OS3.1","packName":"com.xiaomi.aicr",
 *                "lastVerCode":"2030036203","fileName":"aicr-3.62.3-universal-5c1b44827a.apk",
 *                "md5":"5C1B44827A6212BAE8694EFF9D1FB93B","size":62127243,
 *                "downloadUrls":["https://ultimateota.d.miui.com/xms/..."],
 *                "mirrorList":["https://cdnorg.d.miui.com"]}\`
 *
 * org.json 在纯 JVM 里是桩实现，所以走 Robolectric（与 romquery 其余 JSON 测试同一套环境）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RomXmsTest {

    private val dto = JSONObject(
        """
        {
          "gentleNotice": { "text": "<p>注意事项</p> <li> 连接正常</li> <li> 不会删除数据</li>" },
          "userLevel": 9,
          "xmsVersion": { "size": 898779185, "curVer": null, "lastVer": "C11" },
          "mirrorList": [ "https://cdnorg.d.miui.com" ],
          "apkLists": [
            {
              "md5": "5C1B44827A6212BAE8694EFF9D1FB93B",
              "fileName": "aicr-3.62.3-universal-5c1b44827a.apk",
              "packName": "com.xiaomi.aicr",
              "name": "小爱同学-内测-OS3.1",
              "curVerCode": "1",
              "lastVerCode": "2030036203",
              "size": 62127243,
              "downloadUrls": [
                "https://ultimateota.d.miui.com/xms/com/xiaomi/aicr/3.62.3/aicr.apk?t=1&s=2",
                "https://superota.d.miui.com/xms/com/xiaomi/aicr/3.62.3/aicr.apk?t=1&s=2"
              ]
            },
            {
              "md5": "c8d245b1e985667133c44b165d1dc660",
              "fileName": "aiservice-3.12.2_cn-universal-c8d245b1e9.apk",
              "packName": "com.xiaomi.aiservice",
              "name": "AIService-OS通知-设置",
              "lastVerCode": "312002",
              "size": 10022416,
              "downloadUrls": [ "xms/com/xiaomi/aiservice/3.12.2/aiservice.apk" ]
            }
          ]
        }
        """.trimIndent(),
    )

    // —— 请求体 ——

    @Test
    fun requestJsonMatchesUpstreamFields() {
        val json = JSONObject(
            RomXms.buildRequestJson(
                codeNameExt = "fuxi",
                regionCode = "CN",
                androidVersion = "16.0",
                romVersion = "OS3.0.310.0.WMCCNXM",
                lstVer = "C11",
                userId = "",
                packages = listOf("com.xiaomi.aicr", "com.miui.gallery"),
            ),
        )
        assertEquals("F", json.getString("b"))
        // 上游是 androidVersion.removeSuffix(".0")：16.0 → 16
        assertEquals("16", json.getString("c"))
        assertEquals("fuxi", json.getString("d"))
        assertEquals("1", json.getString("f"))
        assertEquals("zh_CN", json.getString("l"))
        assertEquals("C11", json.getString("lsv"))
        assertEquals("CN", json.getString("r"))
        assertEquals("OS3.0.310.0.WMCCNXM", json.getString("rv"))
        val pkgs = json.getJSONArray("pkgs")
        assertEquals(2, pkgs.length())
        assertEquals("com.xiaomi.aicr", pkgs.getJSONObject(0).getString("pkg"))
        assertEquals("1", pkgs.getJSONObject(0).getString("pkgVer"))
    }

    @Test
    fun globalDeviceUsesEnglishLocale() {
        val json = JSONObject(
            RomXms.buildRequestJson(
                codeNameExt = "fuxi_global",
                regionCode = "MI",
                androidVersion = "15.0",
                romVersion = "",
                lstVer = "C5",
                userId = "12345",
                packages = listOf("com.miui.gallery"),
            ),
        )
        assertEquals("en_US", json.getString("l"))
        assertEquals("15", json.getString("c"))
        assertEquals("12345", json.getString("id"))
        assertTrue("空 rv 不应写进请求体", !json.has("rv"))
    }

    // —— 响应解析 ——

    @Test
    fun mergeDtoBuildsAppsWithVersionAndUrls() {
        val raw = RomXmsInfo(hasUpdate = true, lstVer = "C11", pkgCnt = 2)
        val merged = RomXms.mergeDto(raw, dto)
        assertEquals("C11", merged.lstVer)
        assertEquals(2, merged.pkgCnt)
        assertEquals(2, merged.apps.size)

        val first = merged.apps[0]
        assertEquals("小爱同学-内测-OS3.1", first.name)
        assertEquals("com.xiaomi.aicr", first.packageName)
        assertEquals("2030036203", first.versionCode)
        assertEquals(RomFormat.humanBytes(62127243), first.fileSize)
        assertEquals("5c1b44827a6212bae8694eff9d1fb93b", first.md5)
        assertEquals(2, first.downloadUrls.size)
        assertTrue(first.downloadUrls[0].startsWith("https://ultimateota.d.miui.com/"))

        // 相对链接按 mirrorList 补全
        val second = merged.apps[1]
        assertEquals("https://cdnorg.d.miui.com/xms/com/xiaomi/aiservice/3.12.2/aiservice.apk", second.downloadUrls[0])

        // 注意事项去 HTML，并保留每条前面的 "· "
        assertTrue(merged.gentleNotice.contains("连接正常"))
        assertTrue(merged.gentleNotice.contains("不会删除数据"))
        assertTrue(!merged.gentleNotice.contains("<li>"))
    }

    @Test
    fun mergeDtoFallsBackToFirstHopWhenResponseIsEmpty() {
        val raw = RomXmsInfo(hasUpdate = true, lstVer = "C9", pkgCnt = 3, gentleNotice = "第一跳注意事项")
        val merged = RomXms.mergeDto(raw, JSONObject("{}"))
        assertEquals("C9", merged.lstVer)
        assertEquals(3, merged.pkgCnt)
        assertTrue(merged.apps.isEmpty())
        assertEquals("第一跳注意事项", merged.gentleNotice)
    }

    @Test
    fun resolveDownloadUrlRules() {
        val mirrors = listOf("https://cdnorg.d.miui.com/")
        assertEquals(
            "https://a.b/c.apk",
            RomXms.resolveDownloadUrl("https://a.b/c.apk", mirrors),
        )
        assertEquals(
            "https://cdnorg.d.miui.com/xms/a.apk",
            RomXms.resolveDownloadUrl("/xms/a.apk", mirrors),
        )
        assertEquals(
            "https://cdnorg.d.miui.com/xms/a.apk",
            RomXms.resolveDownloadUrl("xms/a.apk", mirrors),
        )
        assertNull("没有 mirrorList 时相对链接无法补全", RomXms.resolveDownloadUrl("xms/a.apk", emptyList()))
        assertNull(RomXms.resolveDownloadUrl("", mirrors))
    }

    // —— miotaV3 第一跳 ——

    @Test
    fun parseUpdateInfoReadsFirstHop() {
        val root = JSONObject(
            """
            {
              "hasXmsUpdate": 1,
              "lstVer": "C11",
              "pkgCnt": 2,
              "prio": 1,
              "pkgs": ["com.xiaomi.aicr", "com.miui.gallery"],
              "gentleNotice": { "text": "<p>注意</p> <li> 连接正常</li>" }
            }
            """.trimIndent(),
        )
        val info = RomXms.parseUpdateInfo(JSONObject().put("xmsUpdateInfo", root))!!
        assertTrue(info.hasUpdate)
        assertEquals("C11", info.lstVer)
        assertEquals(2, info.pkgCnt)
        assertEquals(1, info.prio)
        assertEquals(listOf("com.xiaomi.aicr", "com.miui.gallery"), info.packages)
        assertTrue(info.gentleNotice.contains("连接正常"))
    }

    @Test
    fun parseUpdateInfoAbsentReturnsNull() {
        assertNull(RomXms.parseUpdateInfo(JSONObject()))
        assertNull(RomXms.parseUpdateInfo(null))
    }

    @Test
    fun stripHtmlHandlesListAndParagraphTags() {
        assertEquals("· 一\n· 二", RomXms.stripHtml("<li>一</li><li>二</li>"))
        assertEquals("段落", RomXms.stripHtml("<p>段落</p>"))
    }
}
