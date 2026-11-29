package com.machrui.devicestool.adbwireless

import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import com.machrui.devicestool.temproot.AndroidDeviceFacts
import com.machrui.devicestool.temproot.AssetManagerTempRootAssetSource
import com.machrui.devicestool.temproot.ExecutionChannel
import com.machrui.devicestool.temproot.TempRootAssets
import com.machrui.devicestool.temproot.TempRootProcessHost
import com.machrui.devicestool.temproot.TempRootRunner
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 生产环境的「无线调试通道」执行器工厂。
 *
 * 为什么不在 temproot/TempRootChannelFactory 里加一个分支：那是另一个执行通道
 * （root / Shizuku）正在改的文件，两边同时动它会把门禁矩阵和日志格式搅在一起。
 * 这里用**同一个 TempRootRunner**、只换 host，于是三条通道的执行前复核
 * （profile / 包校验 / sha256）完全一致，分叉只在"谁来 spawn"。
 *
 * 关于 channel 参数：本文件写入 ExecutionChannel.Shizuku 只是因为枚举里暂时没有
 * "无线调试"这一项（新增枚举值属于 temproot 的改动，等 root 通道合入后再加）。
 * 它只影响 Runner 打的一行 `通道=…` 日志；真正的通道名由
 * [WirelessAdbProcessHost] 在执行首行打出「通道=无线调试（adb shell · uid 2000）」。
 */
@RequiresApi(Build.VERSION_CODES.R)
object WirelessTempRootFactory {

    /** 建一个走无线调试通道的执行器。 */
    fun create(context: Context, host: TempRootProcessHost): TempRootRunner {
        val root = File(context.filesDir, TempRootAssets.ROOT_DIR)
        return TempRootRunner(
            assetSource = AssetManagerTempRootAssetSource(context.assets),
            host = host,
            // 二进制仍落在应用私有目录：无线通道会像 Shizuku 通道一样先把它们搬到
            // /data/local/tmp（shell 读不到 /data/user/0/<pkg>），但本地暂存目录沿用同一套
            stageRoot = root,
            factsProvider = { AndroidDeviceFacts.read() },
            uidProvider = { android.os.Process.myUid() },
            selinuxProvider = { AndroidDeviceFacts.selinuxContext() },
            suProbe = { AndroidDeviceFacts.suId() },
            afterChmod = { file -> chmod755(file) },
            packRoot = File(root, "packs"),
            channel = ExecutionChannel.Shizuku,
        )
    }

    /** `chmod 755`：与 TempRootChannelFactory 同样的兜底（FUSE 下 setExecutable 可能不生效）。 */
    private fun chmod755(file: File) {
        try {
            val process = ProcessBuilder("chmod", "0755", file.absolutePath)
                .redirectErrorStream(true)
                .start()
            process.waitFor(2, TimeUnit.SECONDS)
        } catch (t: Throwable) {
            // 兜底动作失败不影响后续（无线通道远端还会再 chmod 一次）
        }
    }
}
