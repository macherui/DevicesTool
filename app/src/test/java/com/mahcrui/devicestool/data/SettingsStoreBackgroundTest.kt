package com.mahcrui.devicestool.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [SettingsStore] 里自定义背景的持久化（Robolectric 提供 SharedPreferences，代码全部跑在 JVM 上）。
 *
 * 「新建一个 store 再读一次」等价于杀进程重启：只有真的落到 SharedPreferences 里才读得回来。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsStoreBackgroundTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    /** 每次 new 都重新从 SharedPreferences 读一遍（与冷启动同一条路径）。 */
    private fun newStore() = SettingsStore(context)

    @Test
    fun defaultIsNull() {
        assertNull(newStore().settings.customBackgroundUri)
    }

    @Test
    fun pickedUriSurvivesAProcessRestart() {
        val uri = "content://media/external/images/media/7"
        val first = newStore()
        first.update { it.copy(customBackgroundUri = uri) }
        assertEquals(uri, first.settings.customBackgroundUri)

        // 换一个实例：模拟进程重启后重新 load()
        assertEquals(uri, newStore().settings.customBackgroundUri)
    }

    @Test
    fun clearingWritesNullAndRemovesTheKey() {
        val store = newStore()
        store.update { it.copy(customBackgroundUri = "file:///data/user/0/pkg/cache/bg.png") }
        store.update { it.copy(customBackgroundUri = null) }

        assertNull(store.settings.customBackgroundUri)
        assertNull(newStore().settings.customBackgroundUri)

        // putString(key, null) 等价于 remove：prefs 里不该留一个空串，否则「未选择」与「空串」两态混淆
        val prefs = context.getSharedPreferences("flash_tools_settings", Context.MODE_PRIVATE)
        assertFalse(prefs.contains("custom_background_uri"))
    }

    @Test
    fun backgroundChangeDoesNotDisturbOtherSettings() {
        val store = newStore()
        store.update { it.copy(themeMode = ThemeMode.Dark, monetEnabled = true, uiScale = 1.1f) }
        store.update { it.copy(customBackgroundUri = "content://media/external/images/media/9") }

        val reloaded = newStore().settings
        assertEquals(ThemeMode.Dark, reloaded.themeMode)
        assertTrue(reloaded.monetEnabled)
        assertEquals(1.1f, reloaded.uiScale, 0f)
        assertEquals("content://media/external/images/media/9", reloaded.customBackgroundUri)

        // 再清掉背景，其余字段同样不受影响
        store.update { it.copy(customBackgroundUri = null) }
        val cleared = newStore().settings
        assertEquals(ThemeMode.Dark, cleared.themeMode)
        assertTrue(cleared.monetEnabled)
        assertNull(cleared.customBackgroundUri)
    }

    /** 遮挡强度：默认 0.45，写盘后换实例（重启）读得回来。 */
    @Test
    fun scrimSurvivesAProcessRestart() {
        val first = newStore()
        assertEquals(0.45f, first.settings.backgroundScrim, 0.0001f)

        first.update { it.copy(backgroundScrim = 0.15f) }
        assertEquals(0.15f, first.settings.backgroundScrim, 0.0001f)

        assertEquals(0.15f, newStore().settings.backgroundScrim, 0.0001f)
        // 落盘的 key 与需求一致：custom_background_scrim
        assertEquals(
            0.15f,
            context.getSharedPreferences("flash_tools_settings", Context.MODE_PRIVATE)
                .getFloat("custom_background_scrim", -1f),
            0.0001f,
        )
    }

    /** 越界值：内存里就被夹到 0f..0.95f，落盘的也是夹过的值。 */
    @Test
    fun scrimIsClampedOnBothWriteAndRead() {
        val store = newStore()
        store.update { it.copy(backgroundScrim = 2f) }
        assertEquals(0.95f, store.settings.backgroundScrim, 0.0001f)
        assertEquals(0.95f, newStore().settings.backgroundScrim, 0.0001f)

        store.update { it.copy(backgroundScrim = -1f) }
        assertEquals(0f, store.settings.backgroundScrim, 0f)
        assertEquals(0f, newStore().settings.backgroundScrim, 0f)
    }

    /** 清背景不该顺手把遮挡强度也清掉（用户下次选图仍然是上次的强度）。 */
    @Test
    fun clearingTheBackgroundKeepsTheScrim() {
        val store = newStore()
        store.update { it.copy(customBackgroundUri = "content://media/external/images/media/9", backgroundScrim = 0.7f) }
        store.update { it.copy(customBackgroundUri = null) }

        assertNull(store.settings.customBackgroundUri)
        assertEquals(0.7f, newStore().settings.backgroundScrim, 0.0001f)
    }
}
