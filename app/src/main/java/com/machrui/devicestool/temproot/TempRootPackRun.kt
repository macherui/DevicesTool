package com.machrui.devicestool.temproot

import java.io.File

/**
 * 已导入链路包 → **运行副本**（纯 JVM，单测用临时目录跑）。
 *
 * ## 为什么必须先拷贝再执行
 *
 * 入口、profile.json 与清单都在 filesDir/temproot/packs/&lt;family&gt;/ 里，而执行器
 * （[RootShellHost]）跑完会 cleanup 掉入口所在目录 —— 直接在包目录里跑，**跑一次链路，
 * 已导入的包就被整个删掉**，用户下次得重新导入（prague / xring / pyb110 都成立）。
 *
 * 所以从 v2.14 起：执行前把包目录**完整拷贝**到 filesDir/temproot/run/&lt;entryId&gt;/
 * （保留可执行位），--profile / --workdir / 入口 / KSU_MODULE / KSUD_SRC 全部指向运行副本；
 * 执行完**只**清理运行副本，包目录一个字节都不动。
 *
 * 三条通道（Root / Shizuku / 无线调试）走的是同一个 [TempRootRunner]，所以「先拷贝再执行」
 * 对三条通道一致成立；Root 通道另外还有一道兜底（[RootShellHost] 绝不删 packs/ 下的目录）。
 */
object TempRootPackRun {

    /** 运行副本根目录名（filesDir/temproot/run）。 */
    const val RUN_DIR: String = TempRootRootLayout.RUN_DIR

    /** 某条链路的运行副本目录：filesDir/temproot/run/&lt;entryId&gt;/（段名经安全化，.. 穿不出去）。 */
    fun runDir(runRoot: File, entryId: String): File =
        File(runRoot, TempRootShellLayout.safeRelative(entryId))

    /** 拷贝结果。 */
    sealed interface Result {

        /** 成功：[dir] 是运行副本目录。 */
        data class Ok(val dir: File, val files: Int, val bytes: Long) : Result

        /** 失败：[message] 是一行原因（日志里直接显示）。 */
        data class Failed(val message: String) : Result
    }

    /**
     * [dir] 是否就是 [root] 或落在它下面。
     *
     * 两边都先归一成 / 再比：纯 JVM 单测在 Windows 上跑时 [File.getAbsolutePath] 用的是反斜杠。
     */
    fun isUnder(dir: File, root: File): Boolean {
        val base = TempRootShellLayout.normalize(root.absolutePath).trimEnd('/')
        val value = TempRootShellLayout.normalize(dir.absolutePath)
        return value == base || value.startsWith(base + "/")
    }

    /**
     * 把包目录完整拷贝到运行目录（保留可执行位）。
     *
     * - 运行目录里上一次留下的残留先整目录删掉；
     * - 包目录与运行目录互相包含时直接拒绝（否则清理运行副本会连带删掉包）；
     * - 中途出错会把半成品删掉，不留一个「看起来完整」的副本。
     */
    fun stage(packDir: File, runDir: File): Result {
        if (!packDir.isDirectory) return Result.Failed("包目录不存在：" + packDir.absolutePath)
        if (isUnder(runDir, packDir) || isUnder(packDir, runDir)) {
            return Result.Failed("运行目录与包目录互相包含，拒绝拷贝：" + runDir.absolutePath)
        }
        return try {
            if (runDir.exists() && !runDir.deleteRecursively()) {
                return Result.Failed("无法清理上一次的运行副本：" + runDir.absolutePath)
            }
            if (!runDir.mkdirs()) return Result.Failed("无法创建运行副本目录：" + runDir.absolutePath)
            var files = 0
            var bytes = 0L
            packDir.walkTopDown().forEach { source ->
                val target = File(runDir, source.relativeTo(packDir).path)
                if (source.isDirectory) {
                    target.mkdirs()
                } else if (source.isFile) {
                    source.copyTo(target, overwrite = true)
                    // 入口 / ksud 要能直接 exec：源文件有可执行位就原样带上
                    if (source.canExecute()) target.setExecutable(true, false)
                    files++
                    bytes += target.length()
                }
            }
            Result.Ok(dir = runDir, files = files, bytes = bytes)
        } catch (t: Throwable) {
            runCatching { runDir.deleteRecursively() }
            Result.Failed("复制运行副本失败：" + (t.message ?: t.javaClass.simpleName))
        }
    }
}
