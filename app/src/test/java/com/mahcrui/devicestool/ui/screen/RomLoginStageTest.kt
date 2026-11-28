package com.mahcrui.devicestool.ui.screen

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mahcrui.devicestool.R
import com.mahcrui.devicestool.romquery.RomLoginStage
import com.mahcrui.devicestool.romquery.RomLoginUiState
import com.mahcrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import top.yukonga.miuix.kmp.basic.Scaffold
import java.io.File

/**
 * 登录弹窗的**阶段互斥**回归：同一时刻只有一个登录框可见。
 *
 * 真机现象：账号密码登录后要求两步验证，验证码弹窗出来时底下的账号密码框**还在**，
 * 两个登录框叠在一起。
 *
 * 现在 [RomLoginStage] 是唯一的开关：账号密码那套表单在两步验证阶段**根本不在组合里**
 *（不是被盖住、不是变透明），所以语义树上也查不到——这正是下面几条用例断言的东西。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class RomLoginStageTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    private lateinit var holder: MutableState<RomLoginUiState>

    /** 账号密码阶段的状态（服务端已经说过「需要两步验证」，但阶段还停在第一步）。 */
    private fun credentialsState() = RomLoginUiState(
        showDialog = true,
        stage = RomLoginStage.Credentials,
        account = "13800138000",
        password = "hunter2hunter2",
        twoFactorOptions = listOf(4, 8),
    )

    /** 两步验证阶段的状态：验证码已发出，等用户填。 */
    private fun twoFactorState() = credentialsState().copy(
        stage = RomLoginStage.TwoFactor,
        twoFactorOptions = emptyList(),
        twoFactorSent = true,
        twoFactorFlag = 4,
    )

    /** 弹窗接到真实状态上；「返回账号密码」走与 ViewModel 相同的迁移（只切阶段，不清账号密码）。 */
    private fun showDialog(initial: RomLoginUiState) {
        composeRule.setContent {
            // remember：每次重组都新建一个 MutableState 会把已经输入的账号密码丢回初始值
            val state = remember { mutableStateOf(initial) }
            holder = state
            DevicesToolTheme {
                Scaffold {
                    RomLoginDialog(
                        login = state.value,
                        onDismiss = {},
                        onAccountChange = { state.value = state.value.copy(account = it) },
                        onPasswordChange = { state.value = state.value.copy(password = it) },
                        onGlobalChange = { state.value = state.value.copy(global = it) },
                        onSavePasswordChange = { state.value = state.value.copy(savePassword = it) },
                        onSubmit = {},
                        onSelectTwoFactor = {},
                        onTicketChange = { state.value = state.value.copy(ticket = it) },
                        onSubmitTicket = {},
                        onBackToCredentials = {
                            state.value = state.value.copy(
                                stage = RomLoginStage.Credentials,
                                twoFactorOptions = emptyList(),
                                twoFactorSent = false,
                                twoFactorFlag = null,
                                ticket = "",
                            )
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun string(id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun capture(name: String) {
        composeRule.mainClock.advanceTimeBy(1_200)
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val file = File(outDir, name + ".png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("[screenshot] " + file.absolutePath + "  " + bitmap.width + "x" + bitmap.height)
    }

    /** 第一步：只有账号密码框，没有两步验证的痕迹。 */
    @Test
    fun credentialsStageShowsOnlyTheCredentialsForm() {
        showDialog(credentialsState())

        // 注意：英文里 rom_login_title 与 rom_account_label 都是 "Xiaomi account"，
        // 所以这里用**只在账号密码阶段出现**的文案定位（密码标题 / 国际版账号）。
        composeRule.onNodeWithText(string(R.string.rom_password_label)).assertExists()
        composeRule.onNodeWithText(string(R.string.rom_login_global)).assertExists()
        // 账号标题 = 账号输入框标签（英文两者都是 "Xiaomi account"）：至少有一个
        assertTrue(
            "账号标题 / 账号输入框标签必须存在",
            composeRule.onAllNodesWithText(string(R.string.rom_account_label)).fetchSemanticsNodes().isNotEmpty(),
        )

        composeRule.onAllNodesWithText(string(R.string.rom_login_two_factor_title)).assertCountEquals(0)
        composeRule.onAllNodesWithText(string(R.string.rom_login_ticket_label)).assertCountEquals(0)
    }

    /** 第二步：只有验证码框；账号密码框**不存在**（不是被盖住）。 */
    @Test
    fun twoFactorStageHidesTheCredentialsForm() {
        showDialog(twoFactorState())

        composeRule.onNodeWithText(string(R.string.rom_login_two_factor_title)).assertExists()
        composeRule.onNodeWithText(string(R.string.rom_login_ticket_label)).assertExists()

        // 账号密码那一套（标题 / 账号 / 密码 / 国际版 / 保存密码）一个都不能在
        composeRule.onAllNodesWithText(string(R.string.rom_login_title), substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText(string(R.string.rom_account_label), substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText(string(R.string.rom_password_label)).assertCountEquals(0)
        composeRule.onAllNodesWithText(string(R.string.rom_login_global)).assertCountEquals(0)
        composeRule.onAllNodesWithText(string(R.string.rom_login_save_password)).assertCountEquals(0)

        capture("41-login-two-factor")
    }

    /** 返回：从验证码阶段退回账号密码阶段，账号密码框回来、验证码框消失，账号内容还在。 */
    @Test
    fun backToCredentialsReturnsToTheCredentialsForm() {
        showDialog(twoFactorState())
        composeRule.onNodeWithText(string(R.string.rom_login_two_factor_title)).assertExists()

        composeRule.onNodeWithText(string(R.string.rom_login_back_to_credentials)).performClick()
        composeRule.waitForIdle()

        assertEquals("返回后必须回到账号密码阶段", RomLoginStage.Credentials, holder.value.stage)
        composeRule.onNodeWithText(string(R.string.rom_password_label)).assertExists()
        composeRule.onNodeWithText(string(R.string.rom_login_global)).assertExists()
        composeRule.onAllNodesWithText(string(R.string.rom_login_two_factor_title)).assertCountEquals(0)
        composeRule.onAllNodesWithText(string(R.string.rom_login_ticket_label)).assertCountEquals(0)
        // 返回不等于关掉弹窗：已经输入的账号密码不能被清掉
        assertEquals("13800138000", holder.value.account)
        assertEquals("hunter2hunter2", holder.value.password)
    }

    /** 中文界面：验证码弹窗同样只有一个（截图 + 文案核对）。 */
    @Test
    @Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-xxhdpi")
    fun zhTwoFactorDialogHidesTheCredentialsForm() {
        showDialog(twoFactorState())

        composeRule.onNodeWithText(string(R.string.rom_login_two_factor_title)).assertExists()
        composeRule.onNodeWithText(string(R.string.rom_login_ticket_label)).assertExists()
        composeRule.onAllNodesWithText(string(R.string.rom_password_label)).assertCountEquals(0)
        composeRule.onAllNodesWithText(string(R.string.rom_account_label)).assertCountEquals(0)

        capture("43-login-two-factor-zh")
    }

    /** 账号密码阶段里输入框仍然可用（阶段切换不能把输入状态弄丢）。 */
    @Test
    fun credentialsStageStillAcceptsInput() {
        showDialog(credentialsState())
        composeRule.onNodeWithTag(RomLoginTags.Account).performTextInput("9")
        composeRule.waitForIdle()
        assertEquals("138001380009", holder.value.account)
    }
}
