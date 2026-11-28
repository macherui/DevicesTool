package com.machrui.devicestool.ui.screen

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToNode
import com.machrui.devicestool.romquery.RomDownload
import com.machrui.devicestool.romquery.RomEntry
import com.machrui.devicestool.romquery.RomEntryKind
import com.machrui.devicestool.romquery.RomOtaMeta
import com.machrui.devicestool.romquery.RomOtaMetaState
import com.machrui.devicestool.romquery.RomQueryForm
import com.machrui.devicestool.romquery.RomQueryState
import com.machrui.devicestool.romquery.RomXmsApp
import com.machrui.devicestool.romquery.RomXmsInfo
import com.machrui.devicestool.romquery.RomXmsState
import com.machrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * ROM 查询结果卡片 / XMS 区块的截图与字段齐全性用例。
 *
 * 这一组用例守的是「字段不许漏」：官方 Updater 结果页上的每一项都必须能在卡片里找到
 * 对应文本（设备代号 / 分支版本 / 系统版本 / 主要版本 / 安卓版本 / SDK 版本 / 安全补丁 /
 * 指纹信息 / 构建时间 / 文件名称 / 文件校验 / 文件大小 / 四条下载链接 / 更新日志），
 * 少一项就断言失败——不靠人眼比对截图。
 *
 * 数据是构造出来的（不连网）：版本 / 文件名 / MD5 / 指纹都取真机实测的那一套
 * （fuxi / OS3.0.310.0.WMCCNXM），这样截图与真机结果长得一样。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class RomResultCardScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    private val fileName = "fuxi-ota_full-OS3.0.310.0.WMCCNXM-user-16.0-e13481f873.zip"
    private val signedName = fileName + "?t=1795777844&s=9cd2f82458b2d9396036987a96d2201c"

    private fun entry() = RomEntry(
        kind = RomEntryKind.Latest,
        version = "OS3.0.310.0.WMCCNXM",
        bigVersion = "HyperOS 3.1",
        androidBase = "16.0",
        branch = "F",
        packageType = "rom",
        device = "fuxi",
        fileName = fileName,
        fileSize = "6.6G",
        md5 = "E13481F873AF1B41B064B6B23060EE09",
        isBeta = false,
        isGov = false,
        officialAvailable = true,
        downloads = listOf(
            RomDownload("官方线路 1", "https://ultimateota.d.miui.com/OS3.0.310.0.WMCCNXM/" + signedName),
            RomDownload("官方线路 2", "https://superota.d.miui.com/OS3.0.310.0.WMCCNXM/" + signedName),
            RomDownload("CDN 线路 1", "https://bkt-sgp-miui-ota-update-alisgp.oss-ap-southeast-1.aliyuncs.com/OS3.0.310.0.WMCCNXM/" + signedName),
            RomDownload("CDN 线路 2", "https://cdnorg.d.miui.com/OS3.0.310.0.WMCCNXM/" + signedName),
        ),
        changelog = (1..18).map { "· 系统优化第 " + it + " 项（用于验证折叠与滚动）" },
    )

    private fun setContent(xms: RomXmsState = RomXmsState.NotAvailable) {
        val card = entry()
        composeRule.setContent {
            DevicesToolTheme {
                RomQueryScreen(
                    form = RomQueryForm(codeName = "fuxi", systemVersion = "OS3.0.310.0.WMCCNXM"),
                    state = RomQueryState.Success(
                        entries = listOf(card),
                        notice = "小米温馨提示：升级前请备份数据。\n升级完成后系统会在后台进行一系列优化。",
                    ),
                    devices = emptyList(),
                    onBack = {},
                    onQuery = {},
                    onCodeNameChange = {},
                    onSelectDevice = {},
                    onRegionChange = {},
                    onCarrierChange = {},
                    onAndroidChange = {},
                    onSystemVersionChange = {},
                    otaMeta = mapOf(
                        card.id to RomOtaMetaState.Ready(
                            RomOtaMeta(
                                sdkLevel = "36",
                                securityPatchLevel = "2026-10-01",
                                fingerprint = "Xiaomi/fuxi/fuxi:16/BP2A.250605.031.A3/OS3.0.310.0.WMCCNXM:user/release-keys",
                                buildTime = "2026/10/15 20:46:03",
                                buildIncremental = "OS3.0.310.0.WMCCNXM",
                            ),
                        ),
                    ),
                    xms = xms,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun capture(name: String) {
        composeRule.mainClock.advanceTimeBy(800)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, name + ".png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  " + bitmap.width + "x" + bitmap.height)
    }

    private fun scrollTo(text: String) {
        composeRule.onAllNodes(hasScrollAction()).onFirst()
            .performScrollToNode(hasText(text, substring = true))
        composeRule.waitForIdle()
    }

    private fun assertVisible(text: String) {
        assertTrue(
            "结果卡片里没有找到文本：" + text,
            composeRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun romResultCardShowsEveryField() {
        setContent()
        scrollTo("SDK level")
        // —— 官方 Updater 结果页的字段逐项核对 ——
        assertVisible("Device")
        assertVisible("fuxi")
        assertVisible("Branch")
        assertVisible("System version")
        assertVisible("OS3.0.310.0.WMCCNXM")
        assertVisible("Major version")
        assertVisible("HyperOS 3.1")
        assertVisible("16.0")
        assertVisible("SDK level")
        assertVisible("36")
        assertVisible("Security patch")
        assertVisible("2026-10-01")
        assertVisible("Fingerprint")
        assertVisible("Xiaomi/fuxi/fuxi:16/")
        assertVisible("Build time")
        assertVisible("2026/10/15 20:46:03")
        assertVisible(fileName)
        // MD5 必须全量：32 位十六进制（小写归一）
        assertVisible("e13481f873af1b41b064b6b23060ee09")
        assertVisible("6.6 GB")
        // 四条下载链接：两个官方 + 两个 CDN
        assertVisible("官方线路 1")
        assertVisible("官方线路 2")
        assertVisible("CDN 线路 1")
        assertVisible("CDN 线路 2")
        capture("45-rom-result-card")

        // —— 元数据四行 + 文件/校验/大小 + 四条下载链接 ——
        scrollTo("Build time")
        assertVisible("Build time")
        capture("46-rom-result-meta")

        // —— 更新日志（折叠态 + 复制按钮 + 剩余行数）——
        scrollTo("Changelog")
        assertVisible("Changelog")
        capture("47-rom-result-changelog")
    }

    @Test
    fun romXmsSectionShowsPackages() {
        setContent(
            xms = RomXmsState.Ready(
                RomXmsInfo(
                    hasUpdate = true,
                    curVer = "C10",
                    lstVer = "C11",
                    pkgCnt = 2,
                    prio = 1,
                    packages = listOf("com.xiaomi.aicr", "com.miui.gallery"),
                    apps = listOf(
                        RomXmsApp(
                            name = "小爱同学-内测-OS3.1",
                            packageName = "com.xiaomi.aicr",
                            versionCode = "2030036203",
                            fileName = "aicr-3.62.3-universal-5c1b44827a.apk",
                            fileSize = "59.25 MB",
                            md5 = "5c1b44827a6212bae8694eff9d1fb93b",
                            downloadUrls = listOf("https://ultimateota.d.miui.com/xms/com/xiaomi/aicr/3.62.3/aicr.apk"),
                        ),
                        RomXmsApp(
                            name = "相册-内测-OS3",
                            packageName = "com.miui.gallery",
                            versionCode = "4030116",
                            fileName = "cn-4.3.1.16-cn-universal-1d35f02697.apk",
                            fileSize = "85.41 MB",
                            md5 = "1d35f02697aef52abab0a1515efe8a23",
                            downloadUrls = listOf("https://superota.d.miui.com/xms/com/miui/gallery/cn/4.3.1.16/cn.apk"),
                        ),
                    ),
                    gentleNotice = "· 连接正常\n· 不会删除数据",
                ),
            ),
        )
        // 滚到第一个安装包，整张 XMS 卡片才完整进画面
        scrollTo("小爱同学-内测-OS3.1")
        assertVisible("XMS · Packages")
        assertVisible("Target version")
        assertVisible("C11")
        assertVisible("Current version")
        assertVisible("Packages")
        assertVisible("小爱同学-内测-OS3.1")
        assertVisible("2030036203")
        assertVisible("4030116")
        capture("48-rom-xms-section")
    }
}
