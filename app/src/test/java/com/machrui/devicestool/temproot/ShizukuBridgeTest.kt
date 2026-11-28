package com.machrui.devicestool.temproot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ShizukuStatus] 判定矩阵 + [ShizukuBridge] 里那些**纯**的辅助函数。
 *
 * 这里刻意只碰不依赖 Android / binder 的部分：`status(installed, binder, permission)`
 * 是纯函数，四态完全由三个布尔决定；真正的 `pingBinder()` / `checkSelfPermission()`
 * 只能在真机上验证（见 README 的「只能在真机验证」一节）。
 */
class ShizukuBridgeTest {

    // ———— 判定矩阵：装了没 × binder 活没 × 授权没（2×2×2 = 8 组）————

    @Test
    fun notInstalledWinsOverEverything() {
        // 没装 manager 时 binder 一定拿不到、权限也一定没有；即使调用方传了「有 binder 有权限」，
        // 也必须报「未安装」——否则页面会给出「用 ADB 启动 Shizuku」这种无效建议。
        assertEquals(
            ShizukuStatus.NotInstalled,
            ShizukuBridge.status(installed = false, binderAvailable = false, permissionGranted = false),
        )
        assertEquals(
            ShizukuStatus.NotInstalled,
            ShizukuBridge.status(installed = false, binderAvailable = false, permissionGranted = true),
        )
        assertEquals(
            ShizukuStatus.NotInstalled,
            ShizukuBridge.status(installed = false, binderAvailable = true, permissionGranted = false),
        )
        assertEquals(
            ShizukuStatus.NotInstalled,
            ShizukuBridge.status(installed = false, binderAvailable = true, permissionGranted = true),
        )
    }

    @Test
    fun installedButBinderMissingIsNotRunning() {
        assertEquals(
            ShizukuStatus.NotRunning,
            ShizukuBridge.status(installed = true, binderAvailable = false, permissionGranted = false),
        )
        // binder 都没有，「权限」这一项没有意义；仍是 NotRunning
        assertEquals(
            ShizukuStatus.NotRunning,
            ShizukuBridge.status(installed = true, binderAvailable = false, permissionGranted = true),
        )
    }

    @Test
    fun installedAndRunningWithoutPermissionIsDenied() {
        assertEquals(
            ShizukuStatus.PermissionDenied,
            ShizukuBridge.status(installed = true, binderAvailable = true, permissionGranted = false),
        )
    }

    @Test
    fun installedRunningAndGrantedIsAuthorized() {
        assertEquals(
            ShizukuStatus.Authorized,
            ShizukuBridge.status(installed = true, binderAvailable = true, permissionGranted = true),
        )
    }

    @Test
    fun onlyAuthorizedCountsAsUsable() {
        assertTrue(ShizukuStatus.Authorized.isAuthorized)
        assertFalse(ShizukuStatus.NotInstalled.isAuthorized)
        assertFalse(ShizukuStatus.NotRunning.isAuthorized)
        assertFalse(ShizukuStatus.PermissionDenied.isAuthorized)
    }

    @Test
    fun logTextIsStable() {
        // 失败详情 / 日志里的文案是「固定串」，单测钉住，避免有人顺手改成一句话之后
        // 页面和日志对不上（TempRootChannelPolicy 的 detail 就取这个值）
        assertEquals("未安装 Shizuku", ShizukuStatus.NotInstalled.logText)
        assertEquals("Shizuku 未运行", ShizukuStatus.NotRunning.logText)
        assertEquals("未授权 Shizuku", ShizukuStatus.PermissionDenied.logText)
        assertEquals("已授权", ShizukuStatus.Authorized.logText)
    }

    // ———— null context 等价于「没装」（页面在极端情况下拿不到 Context 时不能崩）————

    @Test
    fun nullContextBehavesAsNotInstalled() {
        assertEquals(
            ShizukuStatus.NotInstalled,
            ShizukuBridge.status(context = null, binderAvailable = true, permissionGranted = true),
        )
    }

    // ———— env → AIDL 的 String[] ————

    @Test
    fun envArrayKeepsOrderAndFormat() {
        val array = ShizukuBridge.envToArray(linkedMapOf("PATH" to "/system/bin", "KSU_LABEL" to "xring O1"))
        assertEquals(listOf("PATH=/system/bin", "KSU_LABEL=xring O1"), array.toList())
    }

    @Test
    fun emptyEnvIsEmptyArray() {
        assertEquals(0, ShizukuBridge.envToArray(emptyMap()).size)
    }

    // ———— 异常 → 一行文本 ————

    @Test
    fun describeFallsBackToClassNameWhenMessageIsBlank() {
        assertEquals("IllegalStateException", ShizukuBridge.describe(IllegalStateException()))
        assertEquals("binder 断了", ShizukuBridge.describe(IllegalStateException("binder 断了")))
    }

    @Test
    fun managerPackageIsTheOfficialOne() {
        assertEquals("moe.shizuku.privileged.api", ShizukuBridge.MANAGER_PACKAGE)
    }
}
