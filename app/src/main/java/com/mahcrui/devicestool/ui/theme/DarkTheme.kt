package com.mahcrui.devicestool.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.luminance
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 当前主题是否为暗色。
 *
 * 直接由当前配色方案的背景亮度推断，因此对
 * 「跟随系统 / 浅色 / 深色」以及 Monet 开关的任意组合都成立，
 * 不会出现「按系统判断但主题被强制为浅色」这类不一致。
 */
@Composable
fun isInDarkTheme(): Boolean = MiuixTheme.colorScheme.background.luminance() < 0.5f
