package com.machrui.devicestool.ui.screen

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.machrui.devicestool.flash.CommandRunner
import com.machrui.devicestool.flash.DeveloperSettings
import com.machrui.devicestool.flash.SettingsCommand
import com.machrui.devicestool.flash.ShellOutcome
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
 * 设置页「开发者选项」卡片在这台真机上的最终形态（Robolectric 真实渲染）。
 *
 * 卡片上只剩四行：**开发者选项 / USB 调试 / 无线调试** 三个开关 + **重启 adbd**。
 * 「USB 调试（安全设置）」那一行、它的「本机未暴露该 key」小字、以及进页面时那条探测摘要
 * Snackbar 都已经随安全 ADB 的整套逻辑删掉；进页面只读三个固定 key，
 * 不再 `settings list` 枚举整张表（原来一次进页要 2 次 su 枚举）。
 *
 * 这一页原来是设置页底部的一张卡，现在整块搬到「功能 → 开发者选项」的独立页面
 * （[DeveloperOptionsScreen]）；下面的断言同时也在守「搬家没有改掉任何行为」。
 *
 * 开发者选项的实现用假执行器注入（[DeveloperOptionsScreen] 的 devSettingsOverride），
 * 不启动任何真实进程。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class DeveloperOptionsUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    private var wifiStored = "0"

    private val shell = FakeShell { command ->
        when {
            command.endsWith("settings get global development_settings_enabled") -> ShellOutcome(0, "1")
            command.endsWith("settings get global adb_enabled") -> ShellOutcome(0, "1")
            command.endsWith("settings get global adb_wifi_enabled") -> ShellOutcome(0, wifiStored)
            command.endsWith("settings put global adb_wifi_enabled 1") -> {
                wifiStored = "1"
                ShellOutcome(0, "")
            }
            else -> ShellOutcome(0, "null")
        }
    }

    private val devSettings = DeveloperSettings(rootAvailable = { true }, runner = shell)

    /** Snackbar 文案（[DeveloperOptionsScreen] 通过 onMessage 回调交出来）。 */
    private val messages = mutableListOf<String>()

    private fun setDeveloperScreen() {
        composeRule.setContent {
            DevicesToolTheme {
                DeveloperOptionsScreen(
                    onBack = {},
                    rootAvailable = true,
                    onMessage = { messages += it },
                    devSettingsOverride = devSettings,
                )
            }
        }
        // 进页面的读取在 IO 线程上跑：等三行「Current value」都变成真实值（1 / 0）再断言。
        // 只等节点出现不够——初始状态的三行都是「Current value: unknown」，读完之后才会变成 1 / 0；
        // Robolectric 上重组也可能落在下一帧，断言会打在还没回填的状态上。
        composeRule.waitUntil(timeoutMillis = 20_000) {
            composeRule.onAllNodes(hasText("Current value: unknown"))
                .fetchSemanticsNodes().isEmpty() &&
                composeRule.onAllNodes(hasText("Current value", substring = true))
                    .fetchSemanticsNodes().size >= 3
        }
        composeRule.waitForIdle()
    }

    /** 开发者选项卡片在页面底部：滚到底才能点。 */
    private fun scrollToBottom() {
        repeat(4) {
            runCatching {
                composeRule.onAllNodes(hasScrollAction()).onFirst().performTouchInput { swipeUp() }
            }
            composeRule.waitForIdle()
        }
    }

    private fun capture(name: String) {
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, name + ".png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  " + bitmap.width + "x" + bitmap.height)
    }

    /** 「无线调试」那一行（Miuix 的 SwitchPreference：整行可点 / 可 toggle）。 */
    private fun wirelessRow(): SemanticsNodeInteraction {
        val toggleable = hasText("Wireless debugging") and isToggleable()
        return if (composeRule.onAllNodes(toggleable).fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNode(toggleable)
        } else {
            composeRule.onNode(hasText("Wireless debugging") and hasClickAction())
        }
    }

    /** 卡片只剩四行，且安全 ADB 那一行（含小字说明）彻底不存在。 */
    @Test
    fun developerOptionsHasExactlyFourRows() {
        setDeveloperScreen()
        scrollToBottom()

        // 三个开关各带一行「当前值」，第四行「重启 adbd」没有当前值
        composeRule.onAllNodes(hasText("Current value", substring = true)).assertCountEquals(3)
        composeRule.onNodeWithText("USB debugging").assertExists()
        composeRule.onNodeWithText("Wireless debugging").assertExists()
        composeRule.onNodeWithText("Restart adbd").assertExists()

        // 删掉的那一行 / 那行小字都不该再出现
        composeRule.onNodeWithText("USB debugging (Security settings)").assertDoesNotExist()
        composeRule.onNode(hasText("does not expose the key", substring = true)).assertDoesNotExist()
    }

    /** 「无线调试」真的渲染出来，并且显示系统里的真实值。 */
    @Test
    fun wirelessDebuggingIsRenderedWithItsValue() {
        setDeveloperScreen()

        composeRule.onNodeWithText("Wireless debugging").assertExists()
        // 只有无线调试是 0；开发者选项 / USB 调试都是 1
        composeRule.onAllNodesWithText("Current value: 0").assertCountEquals(1)
        composeRule.onAllNodesWithText("Current value: 1").assertCountEquals(2)
    }

    /** 点一下「无线调试」就走和 USB 调试同一套写入 + 读回校验。 */
    @Test
    fun wirelessDebuggingIsWritableFromTheSwitch() {
        setDeveloperScreen()
        scrollToBottom()

        wirelessRow().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) { wifiStored == "1" }
        composeRule.waitForIdle()

        assertTrue(
            "必须写 global/adb_wifi_enabled：${shell.calls}",
            shell.calls.any { it.contains("settings put global adb_wifi_enabled 1") },
        )
        assertTrue("写入成功要报给用户：$messages", messages.any { it.contains("Written and verified") })
    }

    /** 进页面不再枚举 settings：一条 `settings list` 都不该有（省掉 2 次 su）。 */
    @Test
    fun noSettingsEnumerationHappensOnEntry() {
        setDeveloperScreen()

        assertTrue(
            "进设置页不该再跑 settings list：${shell.calls}",
            shell.calls.none { it.contains("settings list") },
        )
        // 而且也没有任何探测摘要的 Snackbar
        assertTrue("不该再有安全 ADB 探测摘要：$messages", messages.none { it.contains("Probe summary") })
    }

    /** 截图：这台机器上开发者选项卡片的最终排布。 */
    @Test
    fun developerOptionsOnThisDeviceScreenshot() {
        setDeveloperScreen()
        scrollToBottom()
        capture("32-dev-options-this-device")
    }
}

/** 命令的可读形态：`su -c "<cmd>"` 记成 `su: <cmd>`，其余按 argv 拼接。 */
private fun displayForUi(command: List<String>): String =
    if (command.size == 3 && command[0] == "su" && command[1] == "-c") "su: ${command[2]}"
    else SettingsCommand.shell(command)

/** 假执行器：记录每次调用的可读命令，并按命令内容返回预设结果。 */
private class FakeShell(
    private val respond: (String) -> ShellOutcome,
) : CommandRunner {

    private val raw = mutableListOf<List<String>>()

    val calls: List<String> get() = raw.map(::displayForUi)

    override fun run(command: List<String>): ShellOutcome {
        raw += command
        return respond(displayForUi(command))
    }
}
