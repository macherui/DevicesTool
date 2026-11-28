package com.mahcrui.devicestool.romquery

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RNA-ROM 增量能力的回归测试。
 *
 * 参考值全部有出处，不是随手写的：
 *  - MobileModels 的行样本原样摘自 `brands/xiaomi.md`（master），期望输出是拿 RNA
 *    `getrom.sh` 里那段 `parse_mm xiaomi` 的 awk **真跑一遍**得到的（同一份文件上跑出 568 条）；
 *  - `device.json` 那条 jsDelivr 地址与改造前 [RomApi] 里写死的那条逐字相同，属于「线路只增不减」的钉子；
 *  - `_xiaomi_official()` 的判定照抄 rna.bin 里 getrom.py 的 docstring 原文：
 *    「CurrentRom 与 LatestRom 的 md5 一致时直接用 LatestRom 文件名; 否则重发一次不带分支的
 *    请求取 LatestRom; 仍取不到则官方直链不可用」。
 *
 * org.json 在纯 JVM 单测里是桩实现，所以走 Robolectric（与其余 UI 测试同一套环境）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RomRnaExtrasTest {

    // —— MobileModels Markdown（RNA parse_mm xiaomi）——

    /** 原样摘自 `brands/xiaomi.md`：标题行、产品号行、单代号行、多代号行都在。 */
    private val markdown = """
        # 小米手机型号汇总

        - codename: ✅

        ## 小米数字系列

        **[`X1`] 小米 1 (`mione_plus`):**

        `MI-ONE PLUS`: 小米 1 联通版

        **[`X2`] 小米 2 (`aries`):**

        **[`X2`] 小米 2S (`aries`):**

        **[`K1A`] 小米 11 Pro (`star`) (`mars`):**

        **[`M3`] Xiaomi 13 (`fuxi`):**

        `2012061`: 小米 2 联通版
    """.trimIndent()

    @Test
    fun parseMobileModels_matchesRnaParseMmOutput() {
        val expected = listOf(
            "mione_plus" to "小米 1 (mione_plus)",
            "aries" to "小米 2 (aries)",
            "aries" to "小米 2S (aries)",
            "star" to "小米 11 Pro (star)",
            "mars" to "小米 11 Pro (mars)",
            "fuxi" to "Xiaomi 13 (fuxi)",
        )
        assertEquals(expected, RomRnaExtras.parseMobileModels(markdown))
    }

    @Test
    fun parseMobileModels_ignoresProductCodeLinesAndHeadings() {
        val pairs = RomRnaExtras.parseMobileModels(markdown)
        // `MI-ONE PLUS` / `2012061` 是产品号行，awk 里只有 vivo 才吃，xiaomi 必须跳过
        assertTrue(pairs.none { it.first == "MI-ONE PLUS" })
        assertTrue(pairs.none { it.first == "2012061" })
        assertTrue(pairs.none { it.second.contains("# 小米手机型号汇总") })
    }

    @Test
    fun parseMobileModels_dedupesIdenticalCodeAndLabel() {
        val line = "**[`M3`] Xiaomi 13 (`fuxi`):**"
        assertEquals(listOf("fuxi" to "Xiaomi 13 (fuxi)"), RomRnaExtras.parseMobileModels(line + "\n" + line))
    }

    @Test
    fun aliasMap_keepsFirstLabelPerCodename() {
        val map = RomRnaExtras.aliasMap(
            listOf("aries" to "小米 2 (aries)", "aries" to "小米 2S (aries)", "fuxi" to "Xiaomi 13 (fuxi)"),
        )
        assertEquals(2, map.size)
        assertEquals("小米 2 (aries)", map["aries"])
        assertEquals("Xiaomi 13 (fuxi)", map["fuxi"])
    }

    // —— GitHub 加速镜像（RNA XIAOMI_DEVICES_MIRROR / MM_MIRROR_TMPL）——

    @Test
    fun mirrorCandidates_triesGhProxyThenRawThenJsDelivr() {
        val raw = "https://raw.githubusercontent.com/YuKongA/Updater-KMP/device-list/device.json"
        assertEquals(
            listOf(
                RomRnaExtras.GH_PROXY + raw,
                raw,
                // 与改造前 RomApi 里写死的 DEVICE_LIST_CDN 逐字相同
                "https://cdn.jsdelivr.net/gh/YuKongA/Updater-KMP@device-list/device.json",
            ),
            RomRnaExtras.mirrorCandidates(raw),
        )
    }

    @Test
    fun mirrorCandidates_foldsRefsHeadsIntoTagsForMobileModels() {
        val raw = RomRnaExtras.mobileModelsUrl("xiaomi.md")
        assertEquals(
            "https://raw.githubusercontent.com/KHwang9883/MobileModels/refs/heads/master/brands/xiaomi.md",
            raw,
        )
        assertEquals(
            listOf(
                RomRnaExtras.GH_PROXY + raw,
                raw,
                "https://cdn.jsdelivr.net/gh/KHwang9883/MobileModels@master/brands/xiaomi.md",
            ),
            RomRnaExtras.mirrorCandidates(raw),
        )
    }

    @Test
    fun mirrorCandidates_doesNotDoublePrefixAnAlreadyMirroredUrl() {
        val raw = "https://raw.githubusercontent.com/YuKongA/Updater-KMP/device-list/device.json"
        assertEquals(
            listOf(RomRnaExtras.GH_PROXY + raw),
            RomRnaExtras.mirrorCandidates(RomRnaExtras.GH_PROXY + raw),
        )
        assertTrue(RomRnaExtras.jsDelivrOf("https://example.com/x").isNullOrEmpty())
    }

    // —— device.json 容错（RNA load_xiaomi_devices）——

    @Test
    fun repairTrailingCommas_makesDeviceJsonParseable() {
        val broken = """{"version":"1.2.2","devices":[{"deviceName":"Xiaomi 10","deviceCodeName":"umi","deviceCode":"JB",},],}"""
        var strictFailed = false
        try {
            JSONObject(broken)
        } catch (t: Throwable) {
            strictFailed = true
        }
        assertTrue("原样必须解析失败，否则这条用例没意义", strictFailed)

        val repaired = RomRnaExtras.repairTrailingCommas(broken)
        assertFalse(repaired.contains(",}"))
        assertFalse(repaired.contains(",]"))
        val device = JSONObject(repaired).getJSONArray("devices").getJSONObject(0)
        assertEquals("umi", device.getString("deviceCodeName"))
        assertEquals("JB", device.getString("deviceCode"))
    }

    @Test
    fun repairTrailingCommas_leavesCleanJsonUntouched() {
        val clean = """{"version":"1.2.2","devices":[{"deviceCodeName":"umi"},{"deviceCodeName":"cmi"}]}"""
        assertEquals(clean, RomRnaExtras.repairTrailingCommas(clean))
    }

    // —— 版本号规范化（RNA query_xiaomi: --android 15 与 15.0 等价）——

    @Test
    fun normalizeAndroid_padsBareMajorVersionAndKeepsEverythingElse() {
        assertEquals("15.0", RomRnaExtras.normalizeAndroid("15"))
        assertEquals("16.0", RomRnaExtras.normalizeAndroid(" 16 "))
        assertEquals("15.0", RomRnaExtras.normalizeAndroid("15.0"))
        assertEquals("", RomRnaExtras.normalizeAndroid(""))
        assertEquals("abc", RomRnaExtras.normalizeAndroid("abc"))
        // 规范化之后必须还能查进现有安卓字母表，否则这步就是空转
        assertEquals("V", RomCatalog.androidLetterOf(RomRnaExtras.normalizeAndroid("15")))
        assertEquals("W", RomCatalog.androidLetterOf(RomRnaExtras.normalizeAndroid("16")))
    }

    // —— find_xiaomi()：--device 同时收代号与机型名 ——

    @Test
    fun resolveDevice_acceptsCodenameOrModelName() {
        val devices = listOf(
            RomDevice("Xiaomi 10", "umi", "JB"),
            RomDevice("Xiaomi 10 Pro", "cmi", "JA"),
        )
        assertEquals("umi", RomApi.resolveDevice("umi", devices)?.codeName)
        assertEquals("umi", RomApi.resolveDevice("UMI", devices)?.codeName)
        assertEquals("umi", RomApi.resolveDevice("Xiaomi 10", devices)?.codeName)
        assertEquals("cmi", RomApi.resolveDevice("Xiaomi 10 Pro", devices)?.codeName)
        assertNull(RomApi.resolveDevice("no-such-model", devices))
        assertNull(RomApi.resolveDevice("", devices))
    }

    // —— _xiaomi_official() ——

    private fun rom(version: String, md5: String, file: String = ""): JSONObject = JSONObject()
        .put("version", version)
        .put("md5", md5)
        .put("filename", file)

    private fun info(current: JSONObject, latest: JSONObject): JSONObject = JSONObject()
        .put("CurrentRom", current)
        .put("LatestRom", latest)

    @Test
    fun needsBranchlessRetry_onlyWhenBothMd5KnownAndDifferent() {
        assertFalse(RomRnaExtras.needsBranchlessRetry(info(rom("OS2.0.1.0", "aa"), rom("OS2.0.2.0", "aa"))))
        assertTrue(RomRnaExtras.needsBranchlessRetry(info(rom("OS2.0.1.0", "aa"), rom("OS2.0.2.0", "bb"))))
        // md5 大小写不该产生一次多余往返
        assertFalse(RomRnaExtras.needsBranchlessRetry(info(rom("OS2.0.1.0", "AA"), rom("OS2.0.2.0", "aa"))))
        // 缺 md5 / 缺节点：无从比较，按 Updater 的写法不发第二次
        assertFalse(RomRnaExtras.needsBranchlessRetry(info(rom("OS2.0.1.0", ""), rom("OS2.0.2.0", "bb"))))
        assertFalse(RomRnaExtras.needsBranchlessRetry(JSONObject().put("CurrentRom", rom("OS2.0.1.0", "aa"))))
        assertFalse(RomRnaExtras.needsBranchlessRetry(null))
    }

    @Test
    fun officialPlan_prefersFirstResponseLatestRom() {
        val first = info(
            rom("OS2.0.1.0", "aa"),
            rom("OS2.0.2.0", "bb", "umi_global_images_OS2.0.2.0.zip"),
        )
        val plan = RomRnaExtras.officialPlan(first, null)
        assertTrue(plan.available)
        assertEquals("OS2.0.2.0", plan.version)
        assertEquals("umi_global_images_OS2.0.2.0.zip", plan.fileName)
    }

    @Test
    fun officialPlan_fallsBackToBranchlessRetryWhenFirstHasNoFile() {
        val first = info(rom("OS2.0.1.0", "aa"), rom("OS2.0.2.0", "bb"))
        val retry = info(
            rom("OS2.0.1.0", "aa"),
            rom("OS2.0.3.0", "cc", "umi_global_images_OS2.0.3.0.zip"),
        )
        val plan = RomRnaExtras.officialPlan(first, retry)
        assertTrue(plan.available)
        assertEquals("OS2.0.3.0", plan.version)
        assertEquals("umi_global_images_OS2.0.3.0.zip", plan.fileName)
    }

    @Test
    fun officialPlan_unavailableWhenNeitherResponseHasAFile() {
        val first = info(rom("OS2.0.1.0", "aa"), rom("OS2.0.2.0", "bb"))
        val plan = RomRnaExtras.officialPlan(first, info(rom("OS2.0.1.0", "aa"), rom("OS2.0.2.0", "bb")))
        assertFalse(plan.available)
        assertEquals("", plan.fileName)
        assertEquals("", plan.version)
    }
}
