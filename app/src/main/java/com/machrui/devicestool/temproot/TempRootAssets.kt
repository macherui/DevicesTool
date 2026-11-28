package com.machrui.devicestool.temproot

import java.io.File

/**
 * 打包在 `assets/temproot/<profileId>/` 下的资源读取入口。
 *
 * 抽象成接口只为一件事：**导出逻辑能在纯 JVM 单测里跑**（生产实现走 AssetManager，
 * 单测实现读临时目录）。
 */
interface TempRootAssetSource {

    /** 列目录（不存在返回空表）。 */
    fun list(dir: String): List<String>

    /** 读整个文件；不存在时抛 [java.io.FileNotFoundException]。 */
    fun read(path: String): ByteArray
}

/** 已导出到私有目录的资产。 */
data class TempRootStaged(
    /** 工作目录（`filesDir/temproot/<profileId>/`）。 */
    val dir: File,
    /** 入口可执行文件。 */
    val entry: File,
    /** 本次导出的全部文件（入口 + 配置）。 */
    val files: List<File>,
    /** 合计字节数（日志里报体积，方便核对「推上去的二进制没被截断」）。 */
    val totalBytes: Long,
) {
    /** 按文件名取同目录下的文件（如 `profile.json`）。 */
    fun file(name: String): File = File(dir, name)
}

/** 导出结果。 */
sealed interface TempRootStageResult {

    /** 导出成功。 */
    data class Ok(val staged: TempRootStaged) : TempRootStageResult

    /** 安装包里缺少该 profile 的文件（未打包 / 打包不完整）。 */
    data class Missing(val assetPaths: List<String>) : TempRootStageResult

    /** 写盘失败（磁盘满 / 目录不可写 / 内容为空）。 */
    data class Failed(val message: String) : TempRootStageResult
}

/**
 * 把 assets 里的链路二进制与配置导出到应用私有目录并置上可执行位。
 *
 * 设计要点：
 *  - **每次都重写**：不信任「上次已经导出过」的文件。CVE 仓库的 `docs/exp.md` 记录过
 *    panic 重启后 `/data/local/tmp` 里的二进制变成同尺寸全零文件、exec 静默失败的坑，
 *    所以这里还会检查内容是否全零（[isAllZero]），全零直接判失败而不是让用户看着「跑了没反应」；
 *  - **chmod 两步**：`File.setExecutable` 对应用私有目录的文件够用（Android 上 filesDir 可执行），
 *    但仍然再跑一次 `chmod 755`（[afterChmod]）兜底，避免个别 ROM 的 FUSE 语义差异；
 *  - 单测可用临时目录 + 假 source 完整走一遍（见 TempRootAssetsTest）。
 */
object TempRootAssets {

    /** assets 下的根目录。 */
    const val ROOT_DIR: String = "temproot"

    /** 某个 profile 的 assets 目录名。 */
    fun dirFor(profileId: String): String = ROOT_DIR + "/" + profileId

    /** 该 profile 需要导出的文件（入口在前）。 */
    fun requiredFiles(profile: TempRootProfile): List<String> =
        listOfNotNull(profile.binary?.takeIf { it.isNotBlank() }) + profile.extras

    /** 内容是否全为 0（panic 重启后的「同尺寸空文件」）。 */
    fun isAllZero(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return true
        for (b in bytes) if (b != 0.toByte()) return false
        return true
    }

    /**
     * 导出。
     *
     * @param profile 命中的 profile
     * @param source 资产来源（生产 = AssetManager，单测 = 临时目录）
     * @param destDir 目标目录（`filesDir/temproot/<profileId>`），不存在会创建
     * @param chmod 置可执行位（单测可注入记录器）
     * @param afterChmod 额外动作（生产传 `chmod 755` 子进程；单测传 null）
     */
    fun stage(
        profile: TempRootProfile,
        source: TempRootAssetSource,
        destDir: File,
        chmod: (File) -> Boolean = { it.setExecutable(true, false) },
        afterChmod: ((File) -> Unit)? = null,
    ): TempRootStageResult {
        val names = requiredFiles(profile)
        if (names.isEmpty()) {
            return TempRootStageResult.Missing(listOf(dirFor(profile.id)))
        }

        val missing = mutableListOf<String>()
        val written = mutableListOf<File>()
        var total = 0L

        if (!destDir.isDirectory && !destDir.mkdirs() && !destDir.isDirectory) {
            return TempRootStageResult.Failed("无法创建目录 " + destDir.name)
        }

        for ((index, name) in names.withIndex()) {
            val assetPath = dirFor(profile.id) + "/" + name
            val bytes = try {
                source.read(assetPath)
            } catch (t: Throwable) {
                missing += assetPath
                continue
            }
            if (bytes.isEmpty() || isAllZero(bytes)) {
                return TempRootStageResult.Failed("资产内容为空：" + assetPath)
            }
            val target = File(destDir, name)
            try {
                target.writeBytes(bytes)
            } catch (t: Throwable) {
                return TempRootStageResult.Failed(
                    "写入失败：" + name + "（" + (t.message ?: t.javaClass.simpleName) + "）",
                )
            }
            total += bytes.size.toLong()
            written += target
            // 只有入口需要可执行位；配置文件保持普通权限
            if (index == 0) {
                chmod(target)
                afterChmod?.invoke(target)
            }
        }

        if (missing.isNotEmpty()) return TempRootStageResult.Missing(missing)

        val entry = written.firstOrNull()
            ?: return TempRootStageResult.Failed("没有可执行的入口文件")
        return TempRootStageResult.Ok(
            TempRootStaged(dir = destDir, entry = entry, files = written, totalBytes = total),
        )
    }
}
