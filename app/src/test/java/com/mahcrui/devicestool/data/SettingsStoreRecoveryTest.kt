package com.mahcrui.devicestool.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mahcrui.devicestool.logging.AppLog
import org.junit.Before
import com.mahcrui.devicestool.logging.LogLevel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 崩溃自愈的**存储层**回归（Robolectric：真的走 SharedPreferences）。
 *
 * 纯逻辑部分在 [com.mahcrui.devicestool.ui.util.CardGlassPlanTest] 里用内存实现跑；
 * 这里补的是「标记 / 自愈 / 落盘」与 [SettingsStore] 真正接上的那一段：
 *
 *  - 上次启动没走完（标记还在）→ beginLaunch（onCreate 里第一步）自动把 glassOverBackground 关掉并记 Error；
 *  - 正常启动 → 开关保持默认 true；
 *  - 用户手动开关 → 落盘、下次读得到；
 *  - 首帧之后清标记 → 下次启动不再自愈。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsStoreRecoveryTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    /** 直接读写生产用的那份 SharedPreferences（模拟「上次启动留下的标记」）。 */
    private fun prefs(): android.content.SharedPreferences =
        context.getSharedPreferences("flash_tools_settings", Context.MODE_PRIVATE)

    @Before
    fun resetBefore() {
        // 「本进程已检查过」是进程级状态：跨用例必须清掉，否则后面的用例不会自愈
        SettingsStore.resetLaunchStateForTests()
    }

    @After
    fun resetAfter() {
        SettingsStore.resetLaunchStateForTests()
    }

    @Test
    fun anUnfinishedLaunchTurnsGlassOverBackgroundOff() {
        // 模拟上一次启动：写了标记、然后崩了（没来得及清）
        prefs().edit().putBoolean(KEY_LAUNCH_IN_PROGRESS, true).apply()
        AppLog.clear()

        assertTrue("上次启动没走完必须被识别出来", SettingsStore.beginLaunch(context))
        val store = SettingsStore(context)
        assertFalse("自愈要关掉「玻璃叠背景」", store.settings.glassOverBackground)
        assertFalse("自愈结果必须落盘（下次启动不能再崩）", SettingsStore(context).settings.glassOverBackground)

        val line = AppLog.snapshot().firstOrNull { it.tag == GlassCrashRecovery.TAG }
        assertTrue("自愈必须在应用内日志留一条 Error", line != null)
        assertEquals(LogLevel.Error, line!!.level)
        assertTrue("日志要说明「已自动关闭玻璃叠背景」：" + line.message, line.message.contains("已自动关闭"))
    }

    @Test
    fun aNormalLaunchKeepsGlassOverBackgroundOn() {
        assertFalse("没有标记 = 上次启动正常，不该自愈", SettingsStore.beginLaunch(context))
        assertTrue("没崩过就保持默认开启", SettingsStore(context).settings.glassOverBackground)
    }

    @Test
    fun theSwitchIsPersisted() {
        val store = SettingsStore(context)
        store.update { it.copy(glassOverBackground = false) }
        assertFalse("关掉之后必须落盘", SettingsStore(context).settings.glassOverBackground)
        store.update { it.copy(glassOverBackground = true) }
        assertTrue("重新打开也要落盘", SettingsStore(context).settings.glassOverBackground)
    }

    @Test
    fun finishingTheLaunchPreventsHealingOnTheNextStart() {
        // 第一次启动：写了标记 → 首帧之后清掉
        SettingsStore.beginLaunch(context)
        SettingsStore.finishLaunch(context)
        // 第二次启动（新进程）：标记已经清了，不该自愈
        SettingsStore.resetLaunchStateForTests()
        assertFalse("清了标记 = 上次启动正常", SettingsStore.beginLaunch(context))
        assertTrue(SettingsStore(context).settings.glassOverBackground)
    }

    @Test
    fun healingRunsOnlyOncePerProcess() {
        prefs().edit().putBoolean(KEY_LAUNCH_IN_PROGRESS, true).apply()
        assertTrue(SettingsStore.beginLaunch(context))
        // Activity 重建 / 再次调用：同一个进程里不该重复自愈（也避免把用户手动打开的开关又关掉）
        assertFalse(SettingsStore.beginLaunch(context))
    }
}
