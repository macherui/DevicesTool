package com.machrui.devicestool.ui.screen

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import com.machrui.devicestool.romquery.RomQueryForm
import com.machrui.devicestool.romquery.RomQueryState
import com.machrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * ROM 查询页的下拉（设备 / 区域 / 渠道 / Android 版本）截图与交互用例。
 *
 * 这一页与分区页共用同一个组件 [MiuixDropdown]（分区页的「目标分区」也走它），
 * 所以两页的行样式、展开动画、点击反馈天然一致；这里负责留下证据：
 *
 *  1. ROM 查询页「区域 / 渠道 / Android 版本」三行下拉的排布截图；
 *  2. 点开其中一行后的覆盖层列表截图（与 11-partition-picker 同一套外观）；
 *  3. 组件本身可选可回调（点开 → 选项 → 回调）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class RomQueryDropdownSnapshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    private fun capture(name: String) {
        composeRule.mainClock.advanceTimeBy(800)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, name + ".png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  " + bitmap.width + "x" + bitmap.height)
    }

    private fun setRomPage() {
        composeRule.setContent {
            DevicesToolTheme {
                RomQueryScreen(
                    form = RomQueryForm(codeName = "fuxi"),
                    state = RomQueryState.Idle,
                    devices = emptyList(),
                    onBack = {},
                    onQuery = {},
                    onCodeNameChange = {},
                    onSelectDevice = {},
                    onRegionChange = {},
                    onCarrierChange = {},
                    onAndroidChange = {},
                    onSystemVersionChange = {},
                )
            }
        }
        composeRule.waitForIdle()
    }

    /** 下拉行的语义节点：Role = DropdownList，且文本里带标题（Region / Carrier / Android version）。 */
    private fun dropdownRow(title: String) = SemanticsMatcher("Dropdown row " + title) { node ->
        node.config.getOrNull(SemanticsProperties.Role) == Role.DropdownList &&
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.contains(title) } == true
    }

    @Test
    fun romQueryDropdownRowsScreenshot() {
        setRomPage()
        // 三个下拉在「Build」卡片里，先滚到 Region 那一行
        composeRule.onAllNodes(hasScrollAction()).onFirst()
            .performScrollToNode(hasText("Region", substring = true))
        composeRule.waitForIdle()
        assertTrue(
            "ROM 查询页没有渲染出 Region 下拉（应走公共组件 MiuixDropdown）",
            composeRule.onAllNodes(dropdownRow("Region")).fetchSemanticsNodes().isNotEmpty(),
        )
        capture("42-rom-query-dropdowns")
    }

    @Test
    fun romQueryDropdownOpensOverlayAndReportsSelection() {
        var selectedRegion: String? = null
        composeRule.setContent {
            DevicesToolTheme {
                RomQueryScreen(
                    form = RomQueryForm(codeName = "fuxi"),
                    state = RomQueryState.Idle,
                    devices = emptyList(),
                    onBack = {},
                    onQuery = {},
                    onCodeNameChange = {},
                    onSelectDevice = {},
                    onRegionChange = { selectedRegion = it },
                    onCarrierChange = {},
                    onAndroidChange = {},
                    onSystemVersionChange = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasScrollAction()).onFirst()
            .performScrollToNode(hasText("Region", substring = true))
        composeRule.waitForIdle()
        // 与分区页的用例同样的点法：点在行的上半部分（标题 / 取值那一行）
        composeRule.onNode(dropdownRow("Region")).performTouchInput {
            click(Offset(width / 2f, height * 0.18f))
        }
        composeRule.waitForIdle()
        // 覆盖层里应能看到候选项：GL (MI) 只出现在展开后的区域列表里
        assertTrue(
            "点开下拉后没有看到候选项列表",
            composeRule.onAllNodes(hasText("GL (MI)", substring = true)).fetchSemanticsNodes().isNotEmpty(),
        )
        capture("43-rom-query-dropdown-open")

        // 点一项：公共组件的 onSelect 必须回调回页面的业务回调（业务逻辑没被换掉）
        composeRule.onAllNodes(hasText("GL (MI)", substring = true)).onFirst().performClick()
        composeRule.waitForIdle()
        assertEquals("选中区域应回调给页面", "GL (MI)", selectedRegion)
    }

}
