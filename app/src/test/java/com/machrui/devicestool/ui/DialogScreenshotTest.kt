package com.machrui.devicestool.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import androidx.test.core.app.ApplicationProvider
import com.machrui.devicestool.data.LocalSettingsStore
import com.machrui.devicestool.data.SettingsStore
import com.machrui.devicestool.flash.FlasherRepository
import com.machrui.devicestool.flash.FlashingViewModel
import com.machrui.devicestool.romquery.RomLoginError
import com.machrui.devicestool.romquery.RomLoginUiState
import com.machrui.devicestool.ui.component.RebootDialog
import com.machrui.devicestool.ui.screen.RomLoginDialog
import com.machrui.devicestool.ui.theme.DevicesToolTheme
import com.machrui.devicestool.ui.util.LocalPageBackdrop
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File

/**
 * 弹窗截图：换成官方的 OS4 [top.yukonga.miuix.kmp.glass.GlassDialog] 之后，
 * 弹窗的观感（蒙层、圆角、玻璃面板对外观的采样、内容排布）在 JVM 上先核对一遍。
 *
 * 页面内容用一段彩色渐变「假页面」+ 真实的 [rememberLayerBackdrop] 记录层，
 * 这样玻璃弹窗采到的是页面，而不是一块纯色——与真机上的采样路径一致。
 *
 * 产物：`app/build/screenshots/30..32-*.png`。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class DialogScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    private fun capture(name: String) {
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, "$name.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] ${file.absolutePath}  ${bitmap.width}x${bitmap.height}")
    }

    /** 不推进时钟直接拍（配合 mainClock.autoAdvance = false 拍中间帧）。 */
    private fun captureNow(name: String) {
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, "$name.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] ${file.absolutePath}  mid ${bitmap.width}x${bitmap.height}")
    }

    /** 假的「页面」：彩色渐变 + 几行文字，被记录层记下来给玻璃弹窗采样。 */
    @Composable
    private fun FakePage() {
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF7FB2F0), Color(0xFFB6E0C8), Color(0xFFF3C4A0)),
                    ),
                ),
        ) {
            Column(Modifier.fillMaxWidth().padding(24.dp)) {
                Text("ROM query", style = MiuixTheme.textStyles.title2)
                Spacer(Modifier.height(8.dp))
                Text("Look up official HyperOS / MIUI builds", style = MiuixTheme.textStyles.body2)
                Spacer(Modifier.height(24.dp))
                repeat(6) {
                    Text("Card row $it — 设备代号 / 版本信息 / 下载链接", style = MiuixTheme.textStyles.body1)
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }

    private fun showDialog(block: @Composable () -> Unit) {
        composeRule.setContent {
            DevicesToolTheme {
                val backdrop = rememberLayerBackdrop()
                Scaffold {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .layerBackdrop(backdrop),
                    ) {
                        FakePage()
                    }
                    CompositionLocalProvider(LocalPageBackdrop provides backdrop) {
                        block()
                    }
                }
            }
        }
    }

    private fun showLoginDialog(error: RomLoginError, detail: String) {
        showDialog {
            RomLoginDialog(
                login = RomLoginUiState(
                    showDialog = true,
                    account = "13800138000",
                    password = "hunter2hunter2",
                    error = error,
                    errorDetail = detail,
                ),
                onDismiss = {},
                onAccountChange = {},
                onPasswordChange = {},
                onGlobalChange = {},
                onSavePasswordChange = {},
                onSubmit = {},
                onSelectTwoFactor = {},
                onTicketChange = {},
                onSubmitTicket = {},
                onBackToCredentials = {},
            )
        }
    }

    /** 登录失败（服务端拒绝、带原话）：主文案必须是「Server said: <原话>」，不是 %1$s。 */
    @Test
    fun loginServerRejected() {
        showLoginDialog(
            RomLoginError.ServerRejected,
            "登录失败，请检查您的用户名或密码是否正确",
        )
        capture("30-login-server-rejected")
    }

    /** 同一状态的中文界面（用户截图里的语言）。 */
    @Test
    @Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-xxhdpi")
    fun loginServerRejectedZh() {
        showLoginDialog(
            RomLoginError.ServerRejected,
            "登录失败，请检查您的用户名或密码是否正确",
        )
        capture("31-login-server-rejected-zh")
    }

    /** 重启弹窗：同一个官方玻璃弹窗（GlassDialog）的观感。 */
    @Test
    fun rebootDialog() {
        showDialog { RebootDialog(onDismiss = {}, onReboot = {}) }
        capture("32-reboot-dialog")
    }

    /**
     * 弹窗盖住底栏：MainScreen 里弹窗写在 Scaffold 的 content 内，由 popupHost 承载，
     * 而 popupHost 是 Scaffold 的最高层（最先测量、最后绘制）——底栏也压不住它。
     * 这里用一条高对比的假底栏复现同一层级关系。
     */
    @Test
    fun dialogCoversBottomBar() {
        composeRule.setContent {
            DevicesToolTheme {
                Scaffold(
                    bottomBar = {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(84.dp)
                                .background(Color(0xFF3949AB)),
                        ) {
                            Text("BOTTOM BAR", color = Color.White, modifier = Modifier.padding(16.dp))
                        }
                    },
                ) {
                    Box(Modifier.fillMaxSize().background(Color(0xFFEDEDED)))
                    RebootDialog(onDismiss = {}, onReboot = {})
                }
            }
        }
        capture("33-dialog-over-bottom-bar")
    }

    /**
     * 第 7 条：登录弹窗改成官方底部弹层（GlassBottomSheet）后的展开 / 收起帧。
     *
     * 收起走「点蒙层」：登录弹层内容里没有取消按钮，关闭只能靠拖拽 / 点蒙层 / 返回键。
     */
    @Test
    fun loginSheetExpandAndCollapse() {
        val dismissed = mutableStateOf(false)
        composeRule.setContent {
            DevicesToolTheme {
                val backdrop = rememberLayerBackdrop()
                Scaffold {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .layerBackdrop(backdrop),
                    ) {
                        FakePage()
                    }
                    CompositionLocalProvider(LocalPageBackdrop provides backdrop) {
                        if (!dismissed.value) {
                            RomLoginDialog(
                                login = RomLoginUiState(
                                    showDialog = true,
                                    account = "13800138000",
                                    password = "hunter2hunter2",
                                ),
                                onDismiss = { dismissed.value = true },
                                onAccountChange = {},
                                onPasswordChange = {},
                                onGlobalChange = {},
                                onSavePasswordChange = {},
                                onSubmit = {},
                                onSelectTwoFactor = {},
                                onTicketChange = {},
                                onSubmitTicket = {},
                                onBackToCredentials = {},
                            )
                        }
                    }
                }
            }
        }
        composeRule.mainClock.autoAdvance = false
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(120)
        captureNow("34-login-sheet-expand-mid")
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        captureNow("35-login-sheet-expanded")
        // 点弹层上方的蒙层
        composeRule.onRoot().performTouchInput { click(Offset(600f, 60f)) }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeBy(100)
        captureNow("36-login-sheet-collapse-mid")
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        captureNow("37-login-sheet-collapsed")
        composeRule.mainClock.autoAdvance = true
        assertTrue(
            "弹层收起后账号输入框应当消失",
            composeRule.onAllNodesWithText("13800138000").fetchSemanticsNodes().isEmpty(),
        )
    }
}
