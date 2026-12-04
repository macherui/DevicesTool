package com.machrui.devicestool.hwprobe

import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import com.machrui.devicestool.adbwireless.WirelessAdbError
import com.machrui.devicestool.adbwireless.WirelessAdbSession
import com.machrui.devicestool.adbwireless.asWirelessError
import com.machrui.devicestool.temproot.ShizukuBridge
import kotlinx.coroutines.runBlocking

/**
 * 生产环境的三个执行域（顺序即优先级）。
 *
 *  - [HwProbeDomain.Su]：应用内 `su -c`（uid 0）；
 *  - [HwProbeDomain.Shizuku]：借 Shizuku 以 shell（uid 2000）身份起 `/system/bin/sh -c`；
 *  - [HwProbeDomain.Wireless]：复用「临时 Root」页已经连上的无线调试会话（adb shell，uid 2000）。
 *
 * 后两个域**只借用、不新建**任何连接：Shizuku 没授权 / 无线调试没连上时，它们只是把自己的
 * 不可用原文记进探测明细，不会去弹授权框、也不会去发起配对。
 *
 * 这个文件依赖 Android 与 temproot / adbwireless 两个包（只调用、不修改）；其余 hwprobe 文件都是纯 JVM。
 */
object HwProbeDomains {

    /** 生产环境的执行域列表。 */
    fun production(context: Context): List<HwProbeShell> {
        val appContext = context.applicationContext
        return listOf(
            suHwProbeShell(),
            shizuku(appContext),
            wireless(),
        )
    }

    /** Shizuku 域：未安装 / 未运行 / 未授权时 preflight 直接给出原文。 */
    private fun shizuku(context: Context): HwProbeShell = ProcessHwProbeShell(
        domain = HwProbeDomain.Shizuku,
        processFactory = { command ->
            ShizukuBridge.newShellProcess(
                argv = listOf("/system/bin/sh", "-c", command),
                env = emptyMap(),
                workDir = "/",
            )
        },
        preflightCheck = {
            val status = ShizukuBridge.status(
                context = context,
                binderAvailable = ShizukuBridge.isBinderAvailable(),
                permissionGranted = ShizukuBridge.hasPermission(),
            )
            if (status.isAuthorized) null else status.logText
        },
    )

    /** 无线调试域：只复用进程内已经连上的会话（[WirelessAdbSession.current]）。 */
    private fun wireless(): HwProbeShell = object : HwProbeShell {

        override val domain: HwProbeDomain = HwProbeDomain.Wireless

        override fun preflight(): String? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return "无线调试需要 Android 11 及以上"
            val session = WirelessAdbSession.current() ?: return "无线调试未配对"
            if (!session.isConnected) return "无线调试未连接"
            return null
        }

        @RequiresApi(Build.VERSION_CODES.R)
        override fun exec(command: String, timeoutMs: Long): HwShellResult {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                return HwShellResult(launchError = "无线调试需要 Android 11 及以上")
            }
            val session = WirelessAdbSession.current()
                ?: return HwShellResult(launchError = "无线调试未连接")
            return try {
                // 超时由 adb 连接的 SO_TIMEOUT 兜底（这条链路没有「中断单条命令」的语义）
                val result = runBlocking { session.exec(command) }
                HwShellResult(
                    exitCode = result.exitCode,
                    stdout = result.stdout,
                    stderr = result.stderr,
                    timedOut = result.timedOut,
                    launchError = if (result.exitCode == null) "adbd 不支持 shell 协议 v2，拿不到退出码" else null,
                )
            } catch (t: Throwable) {
                val error = asWirelessError(t)
                HwShellResult(
                    timedOut = error.error == WirelessAdbError.Timeout,
                    launchError = error.message ?: t.javaClass.simpleName,
                )
            }
        }
    }
}
