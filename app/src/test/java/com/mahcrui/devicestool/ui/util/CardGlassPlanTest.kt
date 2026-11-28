package com.mahcrui.devicestool.ui.util

import com.mahcrui.devicestool.data.GlassCrashRecovery
import com.mahcrui.devicestool.data.KEY_GLASS_OVER_BACKGROUND
import com.mahcrui.devicestool.data.KEY_LAUNCH_IN_PROGRESS
import com.mahcrui.devicestool.data.LaunchMarkStorage
import com.mahcrui.devicestool.logging.AppLog
import com.mahcrui.devicestool.logging.LogLevel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 卡片玻璃路径的**纯逻辑**回归（不需要 Robolectric，纯 JVM 直接跑）。
 *
 * 钉住三件事：
 *  1. 决策函数 [planCardGlass] 的每条分支（没有背景 → 不透明；有背景 → 半透明；
 *     抛过异常 / 已熔断 → 一律回到不透明 = 改动前行为）；
 *  2. **「把记录层交给 glassPanel 采样」这条路恒关闭**（上一轮真机闪退的那条路）；
 *  3. 崩溃自愈：标记还在 → 关掉「玻璃叠背景」并记一条 Error（与应用内日志页对得上）。
 */
class CardGlassPlanTest {

    /** 内存版 [LaunchMarkStorage]：崩溃自愈的纯 JVM 替身。 */
    private class FakeStorage(
        private val values: MutableMap<String, Boolean> = mutableMapOf(),
    ) : LaunchMarkStorage {
        override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
            values[key] ?: defaultValue

        override fun putBoolean(key: String, value: Boolean) {
            values[key] = value
        }

        fun raw(key: String): Boolean? = values[key]
    }

    private fun plan(
        os4Ui: Boolean = true,
        cardGlass: Boolean = true,
        hasCustomBackground: Boolean = false,
        backdropAvailable: Boolean = false,
        overBackgroundEnabled: Boolean = true,
        materialRenderable: Boolean = true,
        degraded: Boolean = false,
        failure: Throwable? = null,
    ): CardGlassPlan = planCardGlass(
        os4Ui = os4Ui,
        cardGlass = cardGlass,
        hasCustomBackground = hasCustomBackground,
        backdropAvailable = backdropAvailable,
        overBackgroundEnabled = overBackgroundEnabled,
        materialRenderable = materialRenderable,
        degraded = degraded,
        failure = failure,
    )

    @Before
    fun setUp() {
        GlassPanelGuard.resetForTests()
        GlassDiagnostics.resetForTests()
        AppLog.clear()
        AppLog.setLevel(LogLevel.Info)
    }

    @After
    fun tearDown() {
        GlassPanelGuard.resetForTests()
        GlassDiagnostics.resetForTests()
    }

    // ———— 1. 决策函数 ————

    @Test
    fun withoutCustomBackgroundTheCardStaysOpaque() {
        val p = plan()
        assertTrue("OS4 玻璃界面下仍然要画 glassPanel（描边 / 阴影）", p.drawGlassPanel)
        assertEquals("没有自定义背景时卡片必须完全不透明（逐像素基线）", 1f, p.cardAlpha, 0f)
        assertFalse(p.sampleBackdrop)
    }

    @Test
    fun withCustomBackgroundTheCardBecomesSemiTransparent() {
        val p = plan(hasCustomBackground = true)
        assertTrue(p.drawGlassPanel)
        assertEquals(CARD_ALPHA_OVER_BACKGROUND, p.cardAlpha, 0f)
        assertTrue("半透明度必须真的能让背景透上来", p.cardAlpha < 1f)
        assertTrue("0.78 还得压得住正文，不能太透", p.cardAlpha > 0.6f)
    }

    @Test
    fun glassOverBackgroundSwitchedOffKeepsTheOpaqueFallback() {
        val p = plan(hasCustomBackground = true, overBackgroundEnabled = false)
        assertEquals("关掉开关（或崩溃自愈关掉）→ 回到改动前的不透明卡面", 1f, p.cardAlpha, 0f)
    }

    @Test
    fun os3OrCardGlassOffUsesAPlainCard() {
        assertFalse(plan(os4Ui = false).drawGlassPanel)
        assertFalse(plan(cardGlass = false).drawGlassPanel)
        assertEquals(1f, plan(os4Ui = false, hasCustomBackground = true).cardAlpha, 0f)
    }

    /** 上一轮闪退的根因：把非空 backdrop 交给 glassPanel。这条路必须**恒关闭**。 */
    @Test
    fun theGlassPanelNeverSamplesTheRecordedBackdrop() {
        assertFalse("记录层采样开关不能被人打开", GLASS_BACKDROP_SAMPLING_ENABLED)
        val p = plan(
            hasCustomBackground = true,
            backdropAvailable = true,
            overBackgroundEnabled = true,
            materialRenderable = true,
        )
        assertFalse("非空 backdrop 的 glassPanel 就是真机闪退那条路，不能再走", p.sampleBackdrop)
    }

    // ———— 2. 抛异常 → 回退不透明（含可注入开关） ————

    @Test
    fun aThrowingGlassPanelFallsBackToTheOpaqueCard() {
        val boom = IllegalStateException("construction of array type 'float2[25]' is not supported")
        val p = plan(hasCustomBackground = true, backdropAvailable = true, failure = boom)
        assertEquals("glassPanel 抛异常时必须回退成不透明（改动前的稳定行为）", 1f, p.cardAlpha, 0f)
        assertFalse(p.sampleBackdrop)
        assertTrue("原因里要能看出是哪一类异常", p.reason.contains("IllegalStateException"))
    }

    @Test
    fun aDegradedProcessStaysOpaque() {
        GlassPanelGuard.markDegraded(RuntimeException("shader 编不过"))
        assertTrue("熔断之后本进程永久兜底", GlassPanelGuard.degraded)
        // AppCard 每次都读一次熔断状态并传进决策函数（这里是同一条链路的纯逻辑部分）
        val p = plan(hasCustomBackground = true, degraded = GlassPanelGuard.degraded)
        assertEquals(1f, p.cardAlpha, 0f)
    }

    @Test
    fun theGuardCatchesAnInjectedExceptionInsteadOfCrashing() {
        assertNull("正常情况不返回异常", GlassPanelGuard.failureOrNull())
        val boom = IllegalArgumentException("模拟真机 AGSL 编译失败")
        GlassPanelGuard.injectedFailure = boom
        val caught = GlassPanelGuard.failureOrNull()
        assertNotNull("注入的异常必须被 runCatching 抓住（而不是抛给 Compose 绘制循环）", caught)
        assertEquals(boom, caught)
        // 熔断日志：一条 Error，带异常全文（应用内日志页能直接看到）
        GlassPanelGuard.markDegraded(caught!!)
        val line = AppLog.snapshot().first { it.tag == GlassDiagnostics.TAG && it.level == LogLevel.Error }
        assertTrue("日志要带异常消息：${line.message}", line.message.contains("模拟真机 AGSL 编译失败"))
        // 日志默认脱敏（长英文串 -> <隐藏:24>），所以这里断言的是「脱敏之后仍然可读」的那部分：
        // 「文件名:行号 + 短类名.方法名」，一眼能定位到哪一行抛的。
        assertTrue("日志要能定位到抛异常的位置：${line.message}", line.message.contains("CardGlassPlanTest.kt:"))
        assertTrue("日志要继续走默认脱敏（长英文串打码）：${line.message}", line.message.contains("<隐藏"))
    }

    @Test
    fun failureLogIsWrittenOnlyOnce() {
        val boom = RuntimeException("boom")
        GlassPanelGuard.markDegraded(boom)
        GlassPanelGuard.markDegraded(boom)
        GlassPanelGuard.markDegraded(boom)
        val errors = AppLog.snapshot().count { it.tag == GlassDiagnostics.TAG }
        assertEquals("失败日志一帧一次，重复失败不能刷屏", 1, errors)
    }

    // ———— 3. 崩溃自愈（纯 JVM） ————

    @Test
    fun anUnfinishedLaunchDisablesGlassOverBackground() {
        val storage = FakeStorage(mutableMapOf(KEY_LAUNCH_IN_PROGRESS to true))
        val recovered = GlassCrashRecovery.recover(storage)
        assertTrue("上次启动没走完 → 必须自愈", recovered)
        assertEquals("自愈要把「玻璃叠背景」关掉", false, storage.raw(KEY_GLASS_OVER_BACKGROUND))
        val line = AppLog.snapshot().first { it.tag == GlassCrashRecovery.TAG }
        assertEquals(LogLevel.Error, line.level)
        assertTrue("日志要说清「已自动关闭玻璃叠背景以恢复启动」：${line.message}",
            line.message.contains("已自动关闭") && line.message.contains("玻璃叠背景"))
    }

    @Test
    fun aFinishedLaunchChangesNothing() {
        val storage = FakeStorage(mutableMapOf(KEY_LAUNCH_IN_PROGRESS to false))
        assertFalse(GlassCrashRecovery.recover(storage))
        assertNull("没崩就不该写任何开关", storage.raw(KEY_GLASS_OVER_BACKGROUND))
        assertTrue(AppLog.snapshot().none { it.tag == GlassCrashRecovery.TAG })
    }

    @Test
    fun launchMarksRoundTrip() {
        val storage = FakeStorage()
        assertFalse("默认没有标记", GlassCrashRecovery.isLastLaunchUnfinished(storage))
        GlassCrashRecovery.markLaunchInProgress(storage)
        assertTrue(GlassCrashRecovery.isLastLaunchUnfinished(storage))
        GlassCrashRecovery.markLaunchFinished(storage)
        assertFalse(GlassCrashRecovery.isLastLaunchUnfinished(storage))
    }
}
