package com.machrui.devicestool.ui.screen

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.machrui.devicestool.hwprobe.HwProbeDiagnostics
import com.machrui.devicestool.hwprobe.HwProbeReport
import com.machrui.devicestool.hwprobe.HwProbeRunner
import com.machrui.devicestool.hwprobe.HwProbeScenarios
import com.machrui.devicestool.ui.theme.DevicesToolTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 「RAM/ROM 厂商」页的截图测试（Robolectric 在 JVM 上真实渲染并导出 PNG）。
 *
 * 报告由假执行域跑真实探测链路得到（见 [HwProbeScenarios]），所以两种状态看到的就是真机上的排布：
 *  - 取到 ROM 数据（13 Pro：/proc/mv 存在但应用内 su 读不到，sysfs 给出厂商 / 型号 / 固件 / 容量）；
 *  - 全部取不到（每个节点都不存在）；
 *  - 没有可用执行域（无 root）。
 * 「探测明细」默认收起：121 是收起态，124 / 125 是点开标题行后的展开态。
 * 产物在 app/build/screenshots/。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class HwProbeScreenshotTest {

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

    private fun setScreen(report: HwProbeReport, onRefresh: () -> Unit = {}) {
        composeRule.setContent {
            DevicesToolTheme {
                HwProbeScreen(report = report, loading = false, onRefresh = onRefresh)
            }
        }
        composeRule.waitForIdle()
    }

    private fun scrollDown(times: Int) {
        repeat(times) {
            runCatching {
                composeRule.onAllNodes(hasScrollAction()).onFirst().performTouchInput { swipeUp() }
            }
            composeRule.waitForIdle()
        }
    }

    /** 「探测明细（N 条）」标题行（英文文案）：默认收起时它常驻，点它展开。 */
    private fun detailTitle(report: HwProbeReport): String = "Probe details (" + report.attempts.size + ")"

    /** 点一下标题行（首屏上它在折叠线以下，先滚进视口再点）。 */
    private fun tapDetailTitle(report: HwProbeReport) {
        composeRule.onNodeWithText(detailTitle(report)).performScrollTo().performClick()
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
    }

    @Test
    fun romDataAvailable() {
        val report = HwProbeRunner.run(listOf(HwProbeScenarios.nuwaSysfsOnly()))
        setScreen(report)
        capture("120-hwprobe-rom")
        scrollDown(3)
        // 默认收起：只剩标题行（带条数）+ 右侧朝右的箭头
        capture("121-hwprobe-rom-details")
        tapDetailTitle(report)
        // 展开态：同一个滚动位置，标题行下面就是逐条明细（箭头转向下）
        capture("124-hwprobe-detail-expanded")
        scrollDown(3)
        capture("125-hwprobe-detail-expanded-more")
    }

    @Test
    fun detailIsCollapsedByDefaultAndExpandsOnTap() {
        val report = HwProbeRunner.run(listOf(HwProbeScenarios.nuwaSysfsOnly()))
        setScreen(report)
        // 标题行常驻，并带上条数
        composeRule.onNodeWithText(detailTitle(report)).assertExists()
        // 默认收起：明细行（每一条都含「Exit code:」）不在语义树里
        composeRule.onAllNodesWithText("Exit code:", substring = true).assertCountEquals(0)
        tapDetailTitle(report)
        // 点一下标题行：全部明细行出现，一行不少
        composeRule.onAllNodesWithText("Exit code:", substring = true).assertCountEquals(report.attempts.size)
        // 再点一下：收回，语义树里又没有明细行了
        tapDetailTitle(report)
        composeRule.onAllNodesWithText("Exit code:", substring = true).assertCountEquals(0)
        // 折叠只影响显示：诊断文本仍然包含完整明细
        val diagnostics = HwProbeDiagnostics.build(report, "header", "2026-12-05 00:00:00")
        assertTrue(
            "诊断文本必须包含每一条探测明细",
            report.attempts.all { diagnostics.contains(HwProbeDiagnostics.attemptLine(it)) },
        )
    }

    @Test
    fun nothingAvailable() {
        setScreen(HwProbeRunner.run(listOf(HwProbeScenarios.allMissing())))
        capture("122-hwprobe-none")
    }

    @Test
    fun noRoot() {
        setScreen(HwProbeRunner.run(HwProbeScenarios.noDomain()))
        capture("123-hwprobe-no-root")
    }

    @Test
    fun refreshRowTriggersTheCallback() {
        var refreshed = 0
        setScreen(HwProbeRunner.run(listOf(HwProbeScenarios.nuwaSysfsOnly())), onRefresh = { refreshed++ })
        composeRule.onNodeWithText("Refresh").performClick()
        composeRule.waitForIdle()
        assertEquals("点「刷新」应当触发一次重新探测", 1, refreshed)
        // 页面不编造：13 Pro 上 RAM 厂商取不到，必须写明原因
        composeRule.onAllNodesWithText("Not available", substring = true).onFirst().assertExists()
        composeRule.onAllNodesWithText("node exists but read returned ENOENT", substring = true).onFirst().assertExists()
        assertTrue(outDir.isDirectory)
    }
}
