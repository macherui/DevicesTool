/*
 * Adapted from HyperNavBar (https://github.com/HyperNavBar/HyperNavBar),
 * licensed under the Apache License, Version 2.0.
 *
 * Changes in HyperMusicCover: package renamed, project links and strings replaced,
 * and the pieces this project does not use removed.
 */
// Copyright 2026, compose-miuix-ui contributors
// SPDX-License-Identifier: Apache-2.0

package com.machrui.devicestool.ui.component.miuix.effect

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.machrui.devicestool.ui.theme.isInDarkTheme
import com.machrui.devicestool.ui.util.shouldShowSplitPane
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.floor

/**
 * JVM 截图测试（Robolectric）环境判定。
 *
 * 这层效果是「每帧重绘」的运行期动画，真机上由 vsync 驱动；测试环境没有真实 vsync，
 * 动画循环会让 Compose 一直处于 busy，`waitForIdle()` 60 秒后抛 AppNotIdleException。
 * 因此测试环境只画一帧静态效果（与真机首帧完全一致），动效不跑；真机行为不变。
 */
private val isJvmScreenshotTest: Boolean =
    Build.FINGERPRINT.contains("robolectric", ignoreCase = true)

/**
 * 这台设备到底能不能画这层 AGSL 背景；画不了就返回 null。
 *
 * 三道闸，任何一道不过都退化成渐变，绝不让异常冒到绘制阶段（真机上冒出去就是整页画不出来）：
 *
 *  1. `SDK_INT < 33`：系统没有 `android.graphics.RuntimeShader`，连创建都不尝试；
 *  2. [isRuntimeShaderSupported] 说不支持；
 *  3. **真的编译一次**：MIUIX 的 [isRuntimeShaderSupported] 只判版本号，AGSL 本身编译不过
 *     （老驱动、GLES 后端、被裁掉的编译器）要到 `RuntimeShader()` 构造时才抛
 *     `IllegalArgumentException`。这里在组合阶段接住它，页面照常显示，只是没有这层光效。
 */
private fun createBgEffectPainter(isOs3Effect: Boolean): BgEffectPainter? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
    val supported = runCatching { isRuntimeShaderSupported() }.getOrDefault(false)
    if (!supported) return null
    return runCatching {
        BgEffectPainter(isOs3Effect).also { it.ensureShader() }
    }.getOrNull()
}

/**
 * HyperOS 设置页同款流动背景。
 *
 * 这一层是**纯装饰**：任何时候它都不能让页面挂掉。所以
 *  - 设备画不了 runtime shader 时根本不创建 shader，直接用主题色的竖向渐变兜底；
 *  - shader 的 uniform 更新与绘制整段包在 try/catch 里，真机上第一次抛异常就永久退化成渐变；
 *  - 动画循环只在效果真的可用时才启动。
 */
@Composable
fun BgEffectBackground(
    dynamicBackground: Boolean,
    modifier: Modifier = Modifier,
    bgModifier: Modifier = Modifier,
    isFullSize: Boolean = false,
    effectBackground: Boolean = true,
    isOs3Effect: Boolean = true,
    alpha: () -> Float = { 1f },
    content: @Composable (BoxScope.() -> Unit),
) {
    val colorScheme = MiuixTheme.colorScheme
    val surface = colorScheme.surface
    val fallbackBottom = colorScheme.background
    val isDarkTheme = isInDarkTheme()
    val deviceType = if (shouldShowSplitPane()) DeviceType.PAD else DeviceType.PHONE

    val painter = remember(isOs3Effect) { createBgEffectPainter(isOs3Effect) }
    val preset = remember(deviceType, isDarkTheme, isOs3Effect) {
        BgEffectConfig.get(deviceType, isDarkTheme, isOs3Effect)
    }

    val colorStage = remember { Animatable(0f) }

    // 只有效果真的可用（shader 编出来了）才跑动画：否则渐变是静态的，没必要每帧重绘。
    val playing = painter != null && dynamicBackground && !isJvmScreenshotTest

    LaunchedEffect(playing, preset) {
        if (!playing) return@LaunchedEffect
        val animatesColors = preset.colors1 !== preset.colors2 || preset.colors2 !== preset.colors3
        if (!animatesColors) return@LaunchedEffect

        var targetStage = floor(colorStage.value) + 1f
        while (isActive) {
            delay((preset.colorInterpPeriod * 500).toLong())
            colorStage.animateTo(
                targetValue = targetStage,
                animationSpec = spring(dampingRatio = 0.9f, stiffness = 35f),
            )
            targetStage += 1f
        }
    }

    Box(
        modifier = modifier,
    ) {
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .then(bgModifier)
                .bgEffectDraw(
                    painter = painter,
                    preset = preset,
                    deviceType = deviceType,
                    isDarkTheme = isDarkTheme,
                    surface = surface,
                    fallbackBottom = fallbackBottom,
                    effectBackground = effectBackground,
                    isFullSize = isFullSize,
                    playing = playing,
                    colorStage = { colorStage.value },
                    alpha = alpha,
                ),
        )
        content()
    }
}
