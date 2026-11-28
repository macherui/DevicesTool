package com.machrui.devicestool.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.core.view.WindowInsetsControllerCompat
import com.machrui.devicestool.data.AppSettings
import com.machrui.devicestool.data.PaletteStyle
import com.machrui.devicestool.data.ThemeMode
import com.machrui.devicestool.ui.util.LocalCardGlass
import com.machrui.devicestool.ui.util.LocalOs4Ui
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeColorSpec
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.ThemePaletteStyle

/** 应用内调色板风格 → MIUIX `ThemePaletteStyle`（0.9.5 起新增 Vibrant / Expressive / Cmf）。 */
private fun PaletteStyle.toMiuix(): ThemePaletteStyle = when (this) {
    PaletteStyle.TonalSpot -> ThemePaletteStyle.TonalSpot
    PaletteStyle.Vibrant -> ThemePaletteStyle.Vibrant
    PaletteStyle.Expressive -> ThemePaletteStyle.Expressive
    PaletteStyle.Cmf -> ThemePaletteStyle.Cmf
}

/**
 * Devices Tool 应用主题。
 *
 * 两套配色来源，由 [AppSettings.monetEnabled] 选择：
 *  - **关闭 Monet（默认）**：使用 MIUIX 内置的**静态 MIUI 调色板**，其 primary 即
 *    `#3482FF`，鲜艳且一眼可辨的 MIUI 观感；
 *  - **开启 Monet**：以 [AppSettings.keyColor] 为种子经 Material 色彩算法生成整套配色，
 *    可自定义主色，但整体饱和度会更低。
 *
 * 另外按 [AppSettings.uiScale] 缩放全局密度（含字号），实现界面缩放。
 * 同步状态栏 / 导航栏图标明暗，避免暗色主题下图标不可辨。
 */
@Composable
fun DevicesToolTheme(
    settings: AppSettings = AppSettings(),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val darkTheme = when (settings.themeMode) {
        ThemeMode.System -> systemDark
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }

    // 注意把 darkTheme / systemDark 也放进 key：
    //  - darkTheme 同时取决于 themeMode 与 systemDark（「跟随系统」时系统切换明暗）；
    //  - 少了 systemDark 这一项，系统切到深色时 controller 不会重建，界面会停在旧明暗上
    //    ——「跟随系统」看起来就不实时。
    val controller = remember(
        settings.themeMode,
        systemDark,
        darkTheme,
        settings.monetEnabled,
        settings.keyColor,
        settings.paletteStyle,
    ) {
        if (settings.monetEnabled) {
            ThemeController(
                colorSchemeMode = if (darkTheme) {
                    ColorSchemeMode.MonetDark
                } else {
                    ColorSchemeMode.MonetLight
                },
                keyColor = Color(settings.keyColor),
                colorSpec = ThemeColorSpec.Spec2025,
                paletteStyle = settings.paletteStyle.toMiuix(),
                isDark = darkTheme,
            )
        } else {
            ThemeController(
                colorSchemeMode = if (darkTheme) ColorSchemeMode.Dark else ColorSchemeMode.Light,
                colorSpec = ThemeColorSpec.Spec2025,
            )
        }
    }

    // 状态栏 / 导航栏图标配色需与主题明暗一致。
    // 除了 darkTheme 变化，这里还跟一遍 controller：切换主题会重建 controller（同一帧），
    // 用 SideEffect 让窗口装饰在**同一帧**（而不是下一帧的组合副作用里）就跟上，
    // 避免出现「页面已经变浅色、状态栏图标还是白色」的一帧。
    val windowController = remember(context) {
        val window = (context as? Activity)?.window ?: return@remember null
        WindowInsetsControllerCompat(window, window.decorView)
    }
    if (windowController != null) {
        SideEffect {
            windowController.isAppearanceLightStatusBars = !darkTheme
            windowController.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    // OS4 是整体切换：设备画不了 runtime shader 时整界面退回 OS3，
    // 而不是「玻璃顶栏 + 实底卡片」的半套样式。
    val os4Ui = remember(settings.os4Ui) { settings.os4Ui && isRuntimeShaderSupported() }

    val baseDensity = LocalDensity.current
    val scaledDensity = remember(baseDensity, settings.uiScale) {
        Density(baseDensity.density * settings.uiScale, baseDensity.fontScale)
    }

    MiuixTheme(
        controller = controller,
        content = {
            CompositionLocalProvider(
                LocalOs4Ui provides os4Ui,
                LocalCardGlass provides settings.cardGlass,
            ) {
                CompositionLocalProvider(LocalDensity provides scaledDensity) {
                    content()
                }
            }
        },
    )
}
