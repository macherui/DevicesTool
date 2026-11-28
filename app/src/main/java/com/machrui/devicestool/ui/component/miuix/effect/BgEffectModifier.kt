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

import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 画背景效果。
 *
 * [painter] 为 null 表示这台设备画不了 runtime shader：此时直接画一层竖向渐变
 * （主题 surface → background），页面照常显示，不会因为缺少 shader 而白屏。
 */
internal fun Modifier.bgEffectDraw(
    painter: BgEffectPainter?,
    preset: BgEffectConfig.Config,
    deviceType: DeviceType,
    isDarkTheme: Boolean,
    surface: Color,
    fallbackBottom: Color,
    effectBackground: Boolean,
    isFullSize: Boolean,
    playing: Boolean,
    colorStage: () -> Float,
    alpha: () -> Float,
): Modifier = this then BgEffectElement(
    painter = painter,
    preset = preset,
    deviceType = deviceType,
    isDarkTheme = isDarkTheme,
    surface = surface,
    fallbackBottom = fallbackBottom,
    effectBackground = effectBackground,
    isFullSize = isFullSize,
    playing = playing,
    colorStage = colorStage,
    alpha = alpha,
)

private data class BgEffectElement(
    val painter: BgEffectPainter?,
    val preset: BgEffectConfig.Config,
    val deviceType: DeviceType,
    val isDarkTheme: Boolean,
    val surface: Color,
    val fallbackBottom: Color,
    val effectBackground: Boolean,
    val isFullSize: Boolean,
    val playing: Boolean,
    val colorStage: () -> Float,
    val alpha: () -> Float,
) : ModifierNodeElement<BgEffectNode>() {

    override fun create(): BgEffectNode = BgEffectNode(
        painter = painter,
        preset = preset,
        deviceType = deviceType,
        isDarkTheme = isDarkTheme,
        surface = surface,
        fallbackBottom = fallbackBottom,
        effectBackground = effectBackground,
        isFullSize = isFullSize,
        playing = playing,
        colorStage = colorStage,
        alpha = alpha,
    )

    override fun update(node: BgEffectNode) {
        node.update(
            painter = painter,
            preset = preset,
            deviceType = deviceType,
            isDarkTheme = isDarkTheme,
            surface = surface,
            fallbackBottom = fallbackBottom,
            effectBackground = effectBackground,
            isFullSize = isFullSize,
            playing = playing,
            colorStage = colorStage,
            alpha = alpha,
        )
    }
}

private class BgEffectNode(
    private var painter: BgEffectPainter?,
    private var preset: BgEffectConfig.Config,
    private var deviceType: DeviceType,
    private var isDarkTheme: Boolean,
    private var surface: Color,
    private var fallbackBottom: Color,
    private var effectBackground: Boolean,
    private var isFullSize: Boolean,
    private var playing: Boolean,
    private var colorStage: () -> Float,
    private var alpha: () -> Float,
) : Modifier.Node(),
    DrawModifierNode {

    private var animationJob: Job? = null
    private var animTime: Float = 0f
    private var startOffset: Float = 0f

    /**
     * 绘制期抛过异常就永久退化：真机上一旦 shader 这里抛出去，整页都画不出来，
     * 所以第一次失败之后只用渐变，不再碰 shader。
     */
    private var degraded: Boolean = false

    override fun onAttach() {
        if (playing && painter != null) startAnimation()
    }

    override fun onDetach() {
        animationJob?.cancel()
        animationJob = null
    }

    fun update(
        painter: BgEffectPainter?,
        preset: BgEffectConfig.Config,
        deviceType: DeviceType,
        isDarkTheme: Boolean,
        surface: Color,
        fallbackBottom: Color,
        effectBackground: Boolean,
        isFullSize: Boolean,
        playing: Boolean,
        colorStage: () -> Float,
        alpha: () -> Float,
    ) {
        this.painter = painter
        this.preset = preset
        this.deviceType = deviceType
        this.isDarkTheme = isDarkTheme
        this.surface = surface
        this.fallbackBottom = fallbackBottom
        this.effectBackground = effectBackground
        this.isFullSize = isFullSize
        this.colorStage = colorStage
        this.alpha = alpha

        val shouldPlay = playing && painter != null && !degraded
        if (this.playing != shouldPlay) {
            this.playing = shouldPlay
            if (shouldPlay) {
                startAnimation()
            } else {
                animationJob?.cancel()
                animationJob = null
            }
        }
        invalidateDraw()
    }

    private fun startAnimation() {
        animationJob?.cancel()
        startOffset = animTime
        animationJob = coroutineScope.launch {
            val minDeltaNanos = 1_000_000_000L / 60L
            val origin = withFrameNanos { it }
            var lastEmit = origin
            while (isActive) {
                val now = withFrameNanos { it }
                if (now - lastEmit < minDeltaNanos) continue
                lastEmit = now
                animTime = startOffset + (now - origin) / 1_000_000_000f
                invalidateDraw()
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawRect(surface)
        if (effectBackground) {
            val alphaValue = alpha()
            if (alphaValue > 0f) {
                val p = painter
                if (p == null || degraded) {
                    drawFallback(alphaValue)
                } else {
                    try {
                        val drawHeight = if (isFullSize) size.height * 0.8f else size.height * 0.5f

                        p.updateResolution(size.width, size.height)
                        p.updateBoundIfNeeded(drawHeight, size.height, size.width)
                        p.updatePresetIfNeeded(deviceType, isDarkTheme)
                        p.updateColors(preset, colorStage())
                        p.updateAnimTime(animTime)
                        p.updatePointsAnim(animTime, preset)

                        drawRect(p.brush, alpha = alphaValue)
                    } catch (throwable: Throwable) {
                        // AGSL 没编出来 / uniform 名对不上 / 驱动拒绝：这一帧起退化成渐变。
                        degraded = true
                        animationJob?.cancel()
                        animationJob = null
                        playing = false
                        drawFallback(alphaValue)
                    }
                }
            }
        }
        drawContent()
    }

    /** 官方渐变兜底：竖向的 surface → background，和页面底色同一个调子。 */
    private fun ContentDrawScope.drawFallback(alphaValue: Float) {
        drawRect(
            brush = Brush.verticalGradient(listOf(surface, fallbackBottom)),
            alpha = alphaValue,
        )
    }
}
