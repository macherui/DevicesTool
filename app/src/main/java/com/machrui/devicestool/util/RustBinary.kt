package com.machrui.devicestool.util

import android.content.Context
import android.os.Build
import java.io.File
import java.io.FileOutputStream

/**
 * 定位并导出打包在 assets 里的 rustflash 原生刷写引擎。
 *
 * 引擎按 ABI 存放在 `assets/rustflash/<abi>/rustflash`。如果未随包提供（例如
 * 尚未执行 build_rust.sh），则返回 null，由上层回退到 `su dd` 方案。
 */
object RustBinary {

    /** 返回可执行文件的绝对路径；若 assets 中不存在对应 ABI 的引擎则返回 null。 */
    fun binaryPath(context: Context): String? {
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: return null
        val assetPath = when (abi) {
            "arm64-v8a" -> "rustflash/arm64-v8a/rustflash"
            "armeabi-v7a" -> "rustflash/armeabi-v7a/rustflash"
            "x86_64" -> "rustflash/x86_64/rustflash"
            else -> null
        } ?: return null

        return try {
            val dest = File(context.filesDir, "rustflash")
            // 若已导出且存在，直接复用
            if (dest.exists()) return dest.absolutePath

            context.assets.open(assetPath).use { input ->
                FileOutputStream(dest).use { output -> input.copyTo(output) }
            }
            // 赋予可执行权限
            ProcessBuilder("chmod", "0755", dest.absolutePath)
                .redirectErrorStream(true)
                .start()
                .waitFor()
            dest.absolutePath
        } catch (t: Throwable) {
            null
        }
    }
}
