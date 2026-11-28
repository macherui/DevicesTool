package com.machrui.devicestool.data

import com.machrui.devicestool.ui.component.BackgroundImageSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自定义背景的数据层与「回退判定」（纯 JVM，不跑 Robolectric、不碰任何设备）。
 *
 * 覆盖两件事：
 *  1. [AppSettings.customBackgroundUri] 的默认值 / copy 语义（数据层）；
 *  2. uri 为空、空白、损坏（没有 scheme / 只有半截 / scheme 不认识）时「不画图」的判定，
 *     也就是 AppBackground 会静默回退纯色背景的那条路径。
 */
class CustomBackgroundSettingsTest {

    @Test
    fun defaultSettingsUseTheSolidBackground() {
        assertNull("默认必须是 null（纯色 / 渐变背景），否则老用户升级后背景会突然空掉", AppSettings().customBackgroundUri)
    }

    @Test
    fun copySetsTheUriAndKeepsEveryOtherField() {
        val base = AppSettings(themeMode = ThemeMode.Dark, uiScale = 1.1f, monetEnabled = true)
        val picked = base.copy(customBackgroundUri = "content://media/external/images/media/42")
        assertEquals("content://media/external/images/media/42", picked.customBackgroundUri)
        assertEquals(ThemeMode.Dark, picked.themeMode)
        assertEquals(1.1f, picked.uiScale, 0f)
        assertTrue(picked.monetEnabled)
        // 清除背景 = 再 copy 回 null
        assertNull(picked.copy(customBackgroundUri = null).customBackgroundUri)
    }

    @Test
    fun onlyEnabledWithANonBlankUriIsDrawable() {
        val uri = "content://media/external/images/media/42"
        assertTrue(BackgroundImageSupport.isDrawable(enabled = true, uri = uri))
        // 功能关掉：即使是合法 uri 也不画
        assertFalse(BackgroundImageSupport.isDrawable(enabled = false, uri = uri))
        // 没选过 / 被清成空串 / 只有空白：都不画
        assertFalse(BackgroundImageSupport.isDrawable(enabled = true, uri = null))
        assertFalse(BackgroundImageSupport.isDrawable(enabled = true, uri = ""))
        assertFalse(BackgroundImageSupport.isDrawable(enabled = true, uri = "   "))
    }

    @Test
    fun corruptedUrisAreRejected() {
        // 空 / 空白 / null
        assertFalse(BackgroundImageSupport.isSupportedUri(null))
        assertFalse(BackgroundImageSupport.isSupportedUri(""))
        assertFalse(BackgroundImageSupport.isSupportedUri("   "))
        // 没有 scheme（用户手输的路径、被截断的字符串）
        assertFalse(BackgroundImageSupport.isSupportedUri("/storage/emulated/0/DCIM/a.png"))
        assertFalse(BackgroundImageSupport.isSupportedUri("jpg"))
        // 只有半截 scheme，冒号后面没有主体
        assertFalse(BackgroundImageSupport.isSupportedUri("content:"))
        assertFalse(BackgroundImageSupport.isSupportedUri("file:"))
        // scheme 认识不了（网络地址 / javascript 之类都不该被当成本地图片打开）
        assertFalse(BackgroundImageSupport.isSupportedUri("https://example.com/a.png"))
        assertFalse(BackgroundImageSupport.isSupportedUri("javascript:alert(1)"))
        // 冒号在第 0 位
        assertFalse(BackgroundImageSupport.isSupportedUri(":content://x/y"))
    }

    @Test
    fun supportedSchemesAreAccepted() {
        assertTrue(BackgroundImageSupport.isSupportedUri("content://media/external/images/media/42"))
        assertTrue(BackgroundImageSupport.isSupportedUri("file:///data/user/0/pkg/cache/bg.png"))
        assertTrue(BackgroundImageSupport.isSupportedUri("android.resource://com.machrui.devicestool/2131230785"))
        // 大写 scheme 也要认（uri 规范里 scheme 不区分大小写）
        assertTrue(BackgroundImageSupport.isSupportedUri("CONTENT://media/external/images/media/42"))
        // 前后空白要能容忍
        assertTrue(BackgroundImageSupport.isSupportedUri("  content://media/external/images/media/42  "))
    }

    @Test
    fun sampleSizeDowngradesLargeImagesToTheScreenWidth() {
        // 4000x3000 的 12MP 相机照：像素预算（3 屏）下必须降两档 → 2000x1500
        assertEquals(2, BackgroundImageSupport.sampleSize(4000, 3000, 1080))
        // 8000x6000 的 48MP 原图：再降两档 → 2000x1500（与上一档落在同一条线上）
        assertEquals(4, BackgroundImageSupport.sampleSize(8000, 6000, 1080))
        // 4K 竖图（2160x3840，8.3MP）：采 2 → 1080x1920
        assertEquals(2, BackgroundImageSupport.sampleSize(2160, 3840, 1080))
        // 4K 横图（3840x2160）：同样采 2
        assertEquals(2, BackgroundImageSupport.sampleSize(3840, 2160, 1080))
        // 小图不放大（inSampleSize 不许小于 1）
        assertEquals(1, BackgroundImageSupport.sampleSize(320, 240, 1080))
        // 1080x2400 的手机壁纸本来就在预算内：不降档，否则铺满时会糊
        assertEquals(1, BackgroundImageSupport.sampleSize(1080, 2400, 1080))
    }

    @Test
    fun sampleSizeNeverReturnsZeroOrNegative() {
        assertEquals(1, BackgroundImageSupport.sampleSize(0, 0, 1080))
        assertEquals(1, BackgroundImageSupport.sampleSize(-1, -1, 1080))
        // 目标宽度为 0（理论上拿不到屏宽）时按 1px 处理：只会更容易降档，不会返回 0
        assertTrue(BackgroundImageSupport.sampleSize(4000, 3000, 0) >= 1)
    }

    /** 遮挡强度默认 0.45：比旧的写死 0.72 明显更透（用户反馈「背景太不透」的直接修复点）。 */
    @Test
    fun backgroundScrimDefaultsToASofterValue() {
        assertEquals(0.45f, AppSettings().backgroundScrim, 0.0001f)
        assertEquals(0.45f, AppSettings.DEFAULT_BACKGROUND_SCRIM, 0.0001f)
    }

    /** 0f..0.95f 之外的值一律夹回来；NaN 退回默认值（NaN 会让 scrim 那层画不出来）。 */
    @Test
    fun backgroundScrimIsClampedToTheSupportedRange() {
        assertEquals(0f, AppSettings.BACKGROUND_SCRIM_MIN, 0f)
        assertEquals(0.95f, AppSettings.BACKGROUND_SCRIM_MAX, 0f)
        assertEquals(0.15f, AppSettings.sanitizeBackgroundScrim(0.15f), 0.0001f)
        assertEquals(0f, AppSettings.sanitizeBackgroundScrim(-1f), 0f)
        assertEquals(0.95f, AppSettings.sanitizeBackgroundScrim(3f), 0f)
        assertEquals(0.45f, AppSettings.sanitizeBackgroundScrim(Float.NaN), 0.0001f)
    }

    /** 滑杆吸附档位：0 / 20 / 40 / 60 / 80 / 95（百分比）。 */
    @Test
    fun backgroundScrimKeyPointsMatchTheSlider() {
        assertEquals(listOf(0f, 0.2f, 0.4f, 0.6f, 0.8f, 0.95f), AppSettings.BACKGROUND_SCRIM_KEY_POINTS)
    }

    /** 可读性提示阈值 25%：低于它才提示，且只提示不阻止。 */
    @Test
    fun readabilityWarningSitsAtTwentyFivePercent() {
        assertEquals(0.25f, AppSettings.BACKGROUND_SCRIM_READABILITY_WARNING_BELOW, 0f)
        assertTrue(0.15f < AppSettings.BACKGROUND_SCRIM_READABILITY_WARNING_BELOW)
        assertFalse(0.25f < AppSettings.BACKGROUND_SCRIM_READABILITY_WARNING_BELOW)
        assertFalse(0.45f < AppSettings.BACKGROUND_SCRIM_READABILITY_WARNING_BELOW)
    }

    /** copy 只改遮挡强度，别的字段一个都不许动。 */
    @Test
    fun copyChangesOnlyTheScrim() {
        val base = AppSettings(monetEnabled = true, customBackgroundUri = "content://media/external/images/media/42")
        val picked = base.copy(backgroundScrim = 0.15f)
        assertEquals(0.15f, picked.backgroundScrim, 0.0001f)
        assertTrue(picked.monetEnabled)
        assertEquals("content://media/external/images/media/42", picked.customBackgroundUri)
        assertEquals(0.45f, base.backgroundScrim, 0.0001f)
    }
}
