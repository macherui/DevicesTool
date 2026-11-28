package com.machrui.devicestool.ui

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.machrui.devicestool.data.LocalSettingsStore
import com.machrui.devicestool.data.SettingsStore
import com.machrui.devicestool.ui.theme.DevicesToolTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 「换 Colors」那个 hack 的回归测试 —— 动态取色与卡片表面不能再被自定义背景改掉。
 *
 * 以前的 AppBackgroundHost 会在内容子树里套一份 `MiuixTheme(colors = ...)`：
 *  - background → alpha 0、surface → alpha 0.88（表面被压暗）；
 *  - 那份 Colors 不带 ColorSchemeMode，于是 `MiuixTheme.isDynamicColor` 在子树里变味
 *    （HomeScreen 的状态卡因此退回写死的静态配色）。
 *
 * 现在的实现只传 [com.machrui.devicestool.ui.component.LocalHasCustomBackground]，
 * 所以**子树里拿到的配色必须与外层完全同一份**。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class BackgroundHostColorsTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun store(monet: Boolean): SettingsStore = SettingsStore(context).apply {
        completeOobe()
        update {
            it.copy(
                monetEnabled = monet,
                customBackgroundUri = "file:///data/user/0/com.machrui.devicestool/cache/bg.png",
                backgroundScrim = 0.45f,
            )
        }
    }

    /** 在 [AppBackgroundHost] 内外各取一次配色 / Monet 判定，两者必须完全一致。 */
    private fun assertHostKeepsTheThemeColors(monet: Boolean) {
        val settingsStore = store(monet)
        var outerScheme: Colors? = null
        var innerScheme: Colors? = null
        var outerDynamic: Boolean? = null
        var innerDynamic: Boolean? = null

        composeRule.setContent {
            CompositionLocalProvider(LocalSettingsStore provides settingsStore) {
                DevicesToolTheme(settings = settingsStore.settings) {
                    outerScheme = MiuixTheme.colorScheme
                    outerDynamic = MiuixTheme.isDynamicColor
                    AppBackgroundHost(
                        uri = settingsStore.settings.customBackgroundUri,
                        scrimAlpha = settingsStore.settings.backgroundScrim,
                    ) {
                        innerScheme = MiuixTheme.colorScheme
                        innerDynamic = MiuixTheme.isDynamicColor
                    }
                }
            }
        }
        composeRule.waitForIdle()

        println("[colors] monet=$monet outerDynamic=$outerDynamic innerDynamic=$innerDynamic")

        assertEquals(
            "内容子树里的「是否 Monet」判定被改掉了（这就是旧 Colors hack 的副作用）",
            outerDynamic,
            innerDynamic,
        )
        assertEquals("内容子树拿到的配色必须是同一份（背景 alpha 不能被改成 0）", outerScheme, innerScheme)
        assertEquals("surface 不能被压暗", 1f, innerScheme!!.surface.alpha, 0f)
        assertEquals("background 不能变透明", 1f, innerScheme.background.alpha, 0f)
    }

    /** 开 Monet + 自定义背景：子树里的配色 / Monet 判定与外层一致（动态取色不再失效）。 */
    @Test
    fun monetColorsSurviveTheCustomBackground() {
        assertHostKeepsTheThemeColors(monet = true)
    }

    /** 关 Monet（静态 MIUI 调色板）+ 自定义背景：同样不许改配色。 */
    @Test
    fun staticColorsSurviveTheCustomBackground() {
        assertHostKeepsTheThemeColors(monet = false)
    }
}
