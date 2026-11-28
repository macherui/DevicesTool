package com.machrui.devicestool.ui.screen

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import com.machrui.devicestool.flash.BackupUiState
import com.machrui.devicestool.flash.FlashScriptUiState
import com.machrui.devicestool.flash.FlashUiState
import com.machrui.devicestool.flash.ImgEntry
import com.machrui.devicestool.flash.ScriptOptions
import com.machrui.devicestool.flash.ScriptTarget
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
 * v2.4 的两处界面改动截图（Robolectric 在 JVM 上真实渲染 Compose，导出 PNG 到 app/build/screenshots/）：
 *
 *  - 「分区刷写/备份」：分区页标题与功能页入口都换成了这个新名字；
 *  - 「USB 线刷」页的「刷机脚本 / 生成刷机脚本」两张卡（含跳过 mi_ / 清数据 / 切换槽位 / 重启 / 目标）。
 *
 * 这一组跑在 **zh-rCN** 语言环境下：改的是中文文案，截图也要能用中文核对。
 * （qualifiers 必须按 Android 资源限定符顺序书写：locale 在最前，随后才是尺寸与密度。）
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-xxhdpi")
class FlashScriptScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    private fun capture(name: String) {
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, name + ".png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  " + bitmap.width + "x" + bitmap.height)
    }

    /**
     * 把页面滚到底。
     *
     * 「刷机脚本 / 生成刷机脚本 / 脚本日志」三张卡在首屏之下（USB 刷写那几张卡占满了一屏），
     * 截图前必须滚下去，否则拍到的只有页面上半部分。
     */
    private fun scrollToBottom(times: Int = 3) {
        repeat(times) {
            runCatching {
                composeRule.onAllNodes(hasScrollAction()).onFirst().performTouchInput { swipeUp() }
            }
            composeRule.waitForIdle()
        }
    }

    /**
     * 只滚半屏。
     *
     * 整页高度不到两屏：一次性 swipeUp 会直接顶到底，把「刷机脚本」卡推到屏幕外。
     * 这里按视口高度的百分比滚一小段，让「刷机脚本」卡停在屏幕上方、下面正好接
     * 「生成刷机脚本」卡的各个开关——一张图能同时说明两张卡。
     */
    private fun scrollHalfScreen() {
        runCatching {
            composeRule.onAllNodes(hasScrollAction()).onFirst().performTouchInput {
                // swipeUp 的 startY / endY 是**像素**（默认值 bottom / top 也是像素），不是比例
                swipeUp(startY = height * 0.95f, endY = height * 0.45f, durationMillis = 400)
            }
        }
        composeRule.waitForIdle()
    }

    private fun partitions(): List<String> =
        listOf("boot", "dtbo", "init_boot", "vendor_boot", "super", "system", "vendor", "product")

    /**
     * 分区页标题：`partition_page_title` 已从「分区」改成「分区刷写/备份」，
     * 副标题也换成「选择目标分区刷写，或备份到 zip」。
     */
    @Test
    fun partitionPageTitleIsRenamed() {
        composeRule.setContent {
            DevicesToolTheme {
                PartitionScreen(
                    partitions = partitions(),
                    partitionsLoading = false,
                    onReloadPartitions = {},
                    bottomPadding = 0.dp,
                    flashState = FlashUiState(),
                    log = "",
                    running = false,
                    selectedPartition = "boot",
                    onSelectPartition = {},
                    imageUri = null,
                    imageInfo = null,
                    onPickImage = {},
                    verifyAfterFlash = true,
                    onVerifyChange = {},
                    onRequestFlash = {},
                    backupState = BackupUiState(),
                    backupSelection = emptySet(),
                    onToggleBackupPartition = {},
                    onSelectAllPartitions = {},
                    onClearBackupSelection = {},
                    onStartBackup = {},
                    onCancelBackup = {},
                    initialSection = PartitionSection.FLASH,
                )
            }
        }
        assertTrue(
            "分区页标题没改成「分区刷写/备份」",
            composeRule.onAllNodesWithText("分区刷写/备份").fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "功能页副标题没改成「选择目标分区刷写，或备份到 zip」",
            composeRule.onAllNodesWithText("选择目标分区刷写，或备份到 zip").fetchSemanticsNodes().isNotEmpty(),
        )
        capture("82-partition-renamed-zh")
    }

    /** USB 线刷页：两张脚本卡都在（脚本为空、目录未选时也要能看出各开关）。 */
    @Test
    fun fastbootScriptCards() {
        composeRule.setContent {
            DevicesToolTheme {
                FastbootScreen(
                    onBack = {},
                    onPickImage = {},
                    imageUri = null,
                    imageName = null,
                    // 截图环境没有真机：关掉 USB 轮询，页面才能等到 idle
                    usbPollingEnabled = false,
                    scriptState = FlashScriptUiState(),
                )
            }
        }
        assertTrue(
            "缺少「刷机脚本」区块",
            composeRule.onAllNodesWithText("刷机脚本").fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "缺少「生成刷机脚本」按钮",
            composeRule.onAllNodesWithText("生成刷机脚本").fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "缺少「跳过 mi_」开关",
            composeRule.onAllNodesWithText("跳过 mi_").fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "缺少「清数据」开关",
            composeRule.onAllNodesWithText("清数据").fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "缺少「切换槽位」下拉",
            composeRule.onAllNodesWithText("切换槽位").fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "缺少「重启」开关",
            composeRule.onAllNodesWithText("重启").fetchSemanticsNodes().isNotEmpty(),
        )
        // 半屏：这一张要同时拍到「刷机脚本」卡（执行脚本）与「生成刷机脚本」卡的各个开关
        scrollHalfScreen()
        capture("80-fastboot-script")
    }

    /** 生成之后的形态：保存路径、脚本名、可选「执行刚生成的脚本」、脚本日志有内容。 */
    @Test
    fun fastbootScriptGenerated() {
        val images = listOf(
            ImgEntry("boot.img", "boot", null, "/storage/emulated/0/flash/boot.img"),
            ImgEntry("dtbo.img", "dtbo", null, "/storage/emulated/0/flash/dtbo.img"),
            ImgEntry("vendor_boot.img", "vendor_boot", null, "/storage/emulated/0/flash/vendor_boot.img"),
            ImgEntry("mi_modem.img", "mi_modem", null, "/storage/emulated/0/flash/mi_modem.img"),
        )
        val state = FlashScriptUiState(
            scriptName = "flash_auto.sh",
            scriptText = "# DevicesTool:line-mode" + "\n",
            directoryName = "flash",
            images = images,
            options = ScriptOptions(skipMiImages = true, eraseData = true, slot = "b", reboot = true, target = ScriptTarget.FASTBOOT),
            generatedPath = "/storage/emulated/0/flash/flash_auto.sh",
            log = "[flashscript] 扫描 flash：4 个可写入镜像（mi_ 1 / 未知分区 0 / 非镜像 1 已忽略）" + "\n" +
                "[flashscript] 生成 flash_auto.sh → /storage/emulated/0/flash/flash_auto.sh" +
                "（34 行，目标=另一台机（fastboot），跳过 mi_=开｜清数据=开｜切换槽位=b｜重启=开）",
        )
        composeRule.setContent {
            DevicesToolTheme {
                FastbootScreen(
                    onBack = {},
                    onPickImage = {},
                    imageUri = null,
                    imageName = null,
                    usbPollingEnabled = false,
                    scriptState = state,
                )
            }
        }
        assertTrue(
            "没有显示脚本保存路径",
            composeRule
                .onAllNodesWithText("/storage/emulated/0/flash/flash_auto.sh", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
        scrollToBottom()
        capture("81-fastboot-script-generated")
    }
}
