package com.machrui.devicestool.ui.screen

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.machrui.devicestool.temproot.DeviceFacts
import com.machrui.devicestool.temproot.ShizukuStatus
import com.machrui.devicestool.temproot.TempRootMode
import com.machrui.devicestool.temproot.TempRootProfiles
import com.machrui.devicestool.temproot.TempRootState
import com.machrui.devicestool.temproot.payload.BuiltinPayloads
import com.machrui.devicestool.temproot.payload.PayloadAbi
import com.machrui.devicestool.temproot.payload.PayloadEntry
import com.machrui.devicestool.temproot.payload.PayloadFixtures
import com.machrui.devicestool.temproot.payload.PayloadIndex
import com.machrui.devicestool.temproot.payload.PayloadKind
import com.machrui.devicestool.temproot.payload.PayloadLaunch
import com.machrui.devicestool.temproot.payload.PayloadLibrary
import com.machrui.devicestool.temproot.payload.PayloadMatcher
import com.machrui.devicestool.temproot.payload.PayloadName
import com.machrui.devicestool.temproot.payload.PayloadNameResult
import com.machrui.devicestool.temproot.payload.PayloadSource
import com.machrui.devicestool.temproot.payload.PayloadSourceKind
import com.machrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import top.yukonga.miuix.kmp.basic.Scaffold
import java.io.File

/**
 * **重构后的工作台版式与交互**（v2.10）。
 *
 * 视觉改了、组织方式改了，但三件事必须仍然成立：
 *  1. **模式切换**仍然可用：一行 `ArrowPreference` → 官方 `AppDialog` 单选列表 → 回调换模式；
 *  2. **可用性文案**照旧逐条给出（不可用不是一句「不可用」，而是具体原因）；
 *  3. **日志区**还在，且空态与非空态都有内容。
 *
 * 另外出三张图（111-113）：
 *  - 111：模式单选弹窗；
 *  - 112：载荷库「内置 N 个 / 导入 M 个」；
 *  - 113：风险卡默认折叠（一行摘要）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class TempRootWorkbenchLayoutTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    /** 命中 pyb110 profile（PYB110），同时是载荷库里 google/pixel7 那条。 */
    private val supportedFacts = DeviceFacts(
        kernelRelease = "6.6.57-android16-6-gdf8d34cadbf7-abogki584560711-4k",
        buildId = "BP2A.250705.008",
        productDevice = "pixel7",
        boardPlatform = "tensor",
        pageSize = 4096,
        abi = "arm64-v8a",
    )

    private fun builtinEntry(file: String, sha: String): PayloadEntry {
        val parsed = PayloadName.parse(file) as PayloadNameResult.Ok
        return PayloadEntry(
            id = parsed.id,
            vendor = parsed.vendor,
            device = parsed.device,
            kernelHint = parsed.hint.token,
            cve = "",
            abi = PayloadAbi.DEFAULT,
            size = 2048L,
            sha256 = sha,
            source = PayloadSource(PayloadSourceKind.Builtin, "builtin", file),
            tag = parsed.tag,
            kind = PayloadKind.PreloadSharedObject,
            command = PayloadLaunch.DEFAULT_PRELOAD_COMMAND,
        )
    }

    /** 内置 2 条 + 导入 1 条（页面应显示「Built-in 2 · imported 1」）。 */
    private val mixedIndex: PayloadIndex = PayloadLibrary.withBuiltin(
        BuiltinPayloads(
            entries = listOf(
                builtinEntry("libksu_google_pixel7_any_b0d4.so", "a".repeat(64)),
                builtinEntry("libksu_vivo_iqoo13_6630_a.so", "b".repeat(64)),
            ),
            declaredCount = 2,
            totalBytes = 4096L,
        ),
        PayloadLibrary.index(
            listOf(
                PayloadFixtures.dir(
                    label = "pack · yuehong-arm64",
                    kind = PayloadSourceKind.ImportedPack,
                    files = listOf(PayloadFixtures.file("libksu_samsung_dm1q_any_1a2b.so", seed = 5)),
                ),
            ),
        ),
    )

    private fun capture(name: String) {
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, name + ".png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  " + bitmap.width + "x" + bitmap.height)
    }

    /** 不推进时钟直接拍（配合 mainClock.autoAdvance = false 拍中间帧）。 */
    private fun captureNow(name: String) {
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, name + ".png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  mid " + bitmap.width + "x" + bitmap.height)
    }

    /** 有状态宿主：模式由本用例持有，[onModeChange] 记录最后一次选择。 */
    private fun setPage(
        facts: DeviceFacts = supportedFacts,
        initialMode: TempRootMode = TempRootMode.Root,
        payloadIndex: PayloadIndex = mixedIndex,
        rootAvailable: Boolean = true,
        shizuku: ShizukuStatus = ShizukuStatus.NotInstalled,
        logLines: List<String> = emptyList(),
        onModeSelected: (TempRootMode) -> Unit = {},
    ) {
        val payloadMatch = PayloadMatcher.match(payloadIndex, facts)
        composeRule.setContent {
            var mode by remember { mutableStateOf(initialMode) }
            var risk by remember { mutableStateOf(false) }
            DevicesToolTheme {
                Scaffold {
                    TempRootPage(
                        facts = facts,
                        match = TempRootProfiles.match(facts),
                        state = TempRootState.Idle,
                        logLines = logLines,
                        confirmVisible = false,
                        onStartClick = {},
                        onConfirmStart = {},
                        onDismissConfirm = {},
                        onCopyLog = {},
                        onBack = {},
                        shizukuStatus = shizuku,
                        rootAvailable = rootAvailable,
                        mode = mode,
                        onModeChange = {
                            mode = it
                            onModeSelected(it)
                        },
                        sdkInt = 35,
                        payloadIndex = payloadIndex,
                        payloadMatch = payloadMatch,
                        selectedPayload = payloadMatch.entryOrNull,
                        riskExpanded = risk,
                        onToggleRisk = { risk = !risk },
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    /** 模式行 → 官方弹窗 → 选另一个模式 → 回调与右侧「当前：X」都跟着变。 */
    @Test
    fun modeRowOpensDialogAndSwitchesMode() {
        var selected: TempRootMode? = null
        setPage(initialMode = TempRootMode.Root, onModeSelected = { selected = it })
        composeRule.onNodeWithText("Current: Rooted").assertExists()
        composeRule.onNodeWithText("Mode").performClick()
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.waitForIdle()
        // 弹窗里四个模式都在（单选列表）
        composeRule.onNodeWithText("Wireless debugging").assertExists()
        composeRule.onNodeWithText("External payload").assertExists()
        composeRule.onNodeWithText("Shizuku").performClick()
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        assertEquals(TempRootMode.Shizuku, selected)
        composeRule.onNodeWithText("Current: Shizuku").assertExists()
    }

    /** 不可用的模式：弹窗里逐条给出具体原因（不是一句「不可用」）。 */
    @Test
    fun dialogShowsSpecificReasonsForUnavailableModes() {
        setPage(
            initialMode = TempRootMode.Root,
            rootAvailable = false,
            shizuku = ShizukuStatus.NotInstalled,
            payloadIndex = PayloadLibrary.empty(),
        )
        composeRule.onNodeWithText("Mode").performClick()
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("No root detected (su unavailable)").onFirst().assertExists()
        composeRule.onNodeWithText("Shizuku is not installed").assertExists()
        composeRule.onNodeWithText("Payload library is empty — import a payload pack first").assertExists()
    }

    /** 模式行下方也给出当前模式的阻塞原因（与设置页的「行 + 摘要」同一种排版）。 */
    @Test
    fun modeRowExplainsWhyTheCurrentModeIsBlocked() {
        setPage(
            initialMode = TempRootMode.Shizuku,
            rootAvailable = false,
            shizuku = ShizukuStatus.PermissionDenied,
        )
        composeRule.onAllNodesWithText("Shizuku is not authorized for this app").onFirst().assertExists()
    }

    /** 载荷库卡片：内置 N 个 / 导入 M 个（内置来自 assets，导入来自 .dtpack）。 */
    @Test
    fun payloadCardShowsBuiltinAndImportedCounts() {
        setPage(initialMode = TempRootMode.ExternalPayload)
        composeRule.onNodeWithTag(PAYLOAD_CARD_TAG).performScrollTo()
        composeRule.onNodeWithText("Built-in 2 · imported 1").assertExists()
        composeRule.onNodeWithText("Bundled: KSuRoot · Apache-2.0 · sha256 pinned").assertExists()
        // 匹配命中的那条被钉在最前面
        composeRule.onAllNodesWithText("google · pixel7", substring = true).onFirst().assertExists()
    }

    /** 日志区空态：有小标题、有说明、有一行占位（不是一块空白）。 */
    @Test
    fun logSectionShowsEmptyState() {
        setPage(initialMode = TempRootMode.Root, logLines = emptyList())
        composeRule.onNodeWithText("Log").assertExists()
        composeRule.onNodeWithText("Live output (also tagged temproot in the app log).").assertExists()
        composeRule.onNodeWithText("No output yet.").assertExists()
    }

    /** 日志区非空态：逐行显示（与全屏日志页同一套等宽规格）。 */
    @Test
    fun logSectionShowsFilledState() {
        setPage(
            initialMode = TempRootMode.Root,
            logLines = listOf("[app] ==== 开始执行 pyb110-61821 ====", "[shell] uid=0(root) gid=0(root)"),
        )
        composeRule.onNodeWithText("[shell] uid=0(root) gid=0(root)").assertExists()
        composeRule.onNodeWithText("[app] ==== 开始执行 pyb110-61821 ====").assertExists()
    }

    /** 风险卡默认折叠成一行摘要，点开才出现正文（合规说明随之出现）。 */
    @Test
    fun riskCardStartsCollapsedAndExpandsOnTap() {
        setPage(initialMode = TempRootMode.Root)
        composeRule.onNodeWithText("Hits a kernel bug · owned devices only · temporary, gone after reboot.")
            .assertExists()
        composeRule.onAllNodesWithText("Temporary elevation exploits a kernel vulnerability", substring = true)
            .assertCountEquals(0)
        composeRule.onNodeWithText("⚠ Risk").performClick()
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Temporary elevation exploits a kernel vulnerability", substring = true)
            .onFirst()
            .assertExists()
    }

    // ———— 截图 ————

    @Test
    fun modeDialogScreenshot() {
        setPage(initialMode = TempRootMode.Root, rootAvailable = false)
        composeRule.onNodeWithText("Mode").performClick()
        capture("111-temproot-workbench-mode-dialog")
    }

    /** 第 7 条：模式单选改成官方底部弹层后的展开 / 收起帧（收起走「取消」）。 */
    @Test
    fun modeSheetExpandAndCollapse() {
        setPage(initialMode = TempRootMode.Root, rootAvailable = false)
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithText("Mode").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(120)
        captureNow("115-temproot-mode-sheet-expand-mid")
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        captureNow("116-temproot-mode-sheet-expanded")
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(100)
        captureNow("117-temproot-mode-sheet-collapse-mid")
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        captureNow("118-temproot-mode-sheet-collapsed")
        composeRule.mainClock.autoAdvance = true
    }

    /**
     * **真实内置清单**（115 条，全部可索引）渲染一次载荷库：截图里就是用户装好 App 看到的数字。
     * 上游那 3 条被拒的 `libksu_mi_sm*` 不再内置，所以「Not indexed」一栏不再出现。
     */
    @Test
    fun payloadLibraryRealManifestScreenshot() {
        val manifest = File("src/main/assets/temproot/payloads.json")
        val realIndex = PayloadLibrary.withBuiltin(
            com.machrui.devicestool.temproot.payload.PayloadBuiltin.parse(manifest.readText()),
            PayloadLibrary.empty(),
        )
        setPage(initialMode = TempRootMode.ExternalPayload, payloadIndex = realIndex)
        composeRule.onNodeWithTag(PAYLOAD_CARD_TAG).performScrollTo()
        composeRule.onNodeWithText("Built-in 115 · imported 0").assertExists()
        // 计数行滚进视野，截图里能直接读到「内置 115 / 导入 0」
        // （LazyColumn 只有「整页一个 item」，子节点的 performScrollTo 不会移动它，
        //  所以这里用一次下滑手势把卡片顶部那行计数带进视野）
        composeRule.onRoot().performTouchInput { swipeDown(startY = 900f, endY = 1250f) }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Not indexed").assertCountEquals(0)
        capture("114-temproot-workbench-payload-real")
    }

    @Test
    fun payloadLibraryCountsScreenshot() {
        setPage(initialMode = TempRootMode.ExternalPayload)
        composeRule.onNodeWithTag(PAYLOAD_CARD_TAG).performScrollTo()
        composeRule.onNodeWithText("Built-in 2 · imported 1").assertExists()
        capture("112-temproot-workbench-payload-counts")
    }

    @Test
    fun collapsedRiskCardScreenshot() {
        setPage(initialMode = TempRootMode.Root)
        capture("113-temproot-workbench-risk-collapsed")
    }
}
