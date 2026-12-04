package com.machrui.devicestool.temproot.payload

/**
 * 「外部载荷包」的载荷条目（**纯 JVM**，无 Android 依赖，单测直接跑）。
 *
 * ## 为什么是这个形状
 *
 * 字段与月虹提权助手（yuehong-privilege-assistant，MPL-2.0）的 `libksu_*` 载荷目录对得上，
 * 但**一行代码、一个字节都没有从那边复制**（见 SECURITY.md 的「载荷来源与许可证责任」）：
 *
 *  - `vendor` / `device` / `kernelHint` 来自文件名（[PayloadName] 解析）；
 *  - `cve` / `abi` / `command` 来自载荷包清单 `payloads.json`（可缺省）；
 *  - `sha256` / `size` 在索引时算出来，运行前再核一次（防止用户中途替换文件）。
 *
 * 载荷本身**不随 APK 发布**：本应用只做「库 + 匹配 + 按参考实现的方式加载」，
 * 真正的二进制一律由用户导入（见 [PayloadLibrary] 与 `scripts/build_payload_pack.sh`）。
 */

/** 载荷来源：APK 内置、内置的「载荷库」目录，或用户导入的 `.dtpack` 包。 */
enum class PayloadSourceKind {

    /**
     * **APK 内置**：`assets/temproot/payloads/` 下随包发布的 KSuRoot 载荷（Apache-2.0）。
     *
     * 与另外两种来源的区别只有一个：字节在 APK 里（[com.machrui.devicestool.temproot.payload.PayloadLibraryStore.read]
     * 走 AssetManager），不需要用户导入就能参与匹配。
     */
    Builtin,

    /** `filesDir/temproot/payloads/`（用户手动放进去，或早期版本解出来的）。 */
    LibraryDir,

    /** 用户导入的载荷包（`filesDir/temproot/payloads/<packId>/`）。 */
    ImportedPack,
    ;

    /** 页面 / 日志里的一行说明。 */
    val label: String
        get() = when (this) {
            // 语言中立的短标签：它会拼进「来源 / 文件名」那一行，混进中文会让英文界面很怪
            Builtin -> "builtin"
            LibraryDir -> "library"
            ImportedPack -> "pack"
        }
}

/**
 * 载荷的出处。
 *
 * @param kind 来源类型
 * @param label 来源的展示名（`载荷库目录` / `导入包 · vivo-2026.11`）
 * @param fileName 实际文件名（`libksu_google_pixel7_any_b0d4.so`）
 */
data class PayloadSource(
    val kind: PayloadSourceKind,
    val label: String,
    val fileName: String,
) {
    /** 日志用的一行：`导入包 · vivo-2026.11 / libksu_vivo_neon10pp_6657_a.so`。 */
    val display: String get() = label + " / " + fileName
}

/**
 * 载荷的调用形态 —— 这一格直接来自对参考实现的**实测**（见交付说明第 1 节）：
 *
 *  - 月虹的 118 个 `libksu_*` 载荷的 ELF 头是 `e_type = 3 (ET_DYN)`，
 *    即**共享对象**；它的 `bundled_payloads.json` 里每条 `command` 都是
 *    `LD_PRELOAD=<payload> /system/bin/id`，由 Stellar 的 shell / root 身份 `sh -c` 执行。
 *    所以它们是「被动态链接器预加载进一个正常进程」的 `.so`，不是 `System.loadLibrary`，
 *    也不是 `dlopen`。
 *  - 同一份实现里另有一类（DirtyFrag VR 的 `libdfroot.so` / `libbootstrap.so`）：
 *    拷到可写目录 `setExecutable(true)` 之后用 `ProcessBuilder` **当可执行文件跑**
 *    （见 `DirtyFragVrRunner.runBinary`）。
 *
 * 本应用两种都支持：由 ELF 头自动判定（[PayloadLibrary.kindOf]），
 * 清单里也可以显式写 `command` 覆盖。
 */
enum class PayloadKind {

    /** `ET_DYN`：共享对象，按 `LD_PRELOAD=<payload> <系统二进制>` 跑。 */
    PreloadSharedObject,

    /** `ET_EXEC`：可执行文件，按 `<payload> <参数…>` 跑。 */
    Executable,

    /** 不是合法 ELF（索引时直接拒绝，不会走到这里）。 */
    Unknown,
    ;

    val label: String
        get() = when (this) {
            PreloadSharedObject -> "LD_PRELOAD（共享对象）"
            Executable -> "可执行文件"
            Unknown -> "未知"
        }
}

/** ABI 是否兼容（`arm64-v8a` 与 `arm64` 等价，`armeabi-v7a` 与 `armeabi` 等价）。 */
object PayloadAbi {

    /** 默认 ABI：参考实现里的 `libksu_*` 全是 aarch64。 */
    const val DEFAULT: String = "arm64-v8a"

    /** ABI 族的规范名（用于比较；未知原样返回）。 */
    fun normalize(abi: String): String {
        val value = abi.trim().lowercase()
        return when {
            value == "arm64" || value == "arm64-v8a" || value == "aarch64" -> "arm64-v8a"
            value == "armeabi" || value == "armeabi-v7a" || value == "arm" -> "armeabi-v7a"
            value == "x86_64" || value == "x86-64" -> "x86_64"
            value == "x86" -> "x86"
            else -> value
        }
    }

    /** 载荷的 ABI 是否能在设备上跑。 */
    fun accepts(deviceAbi: String, payloadAbi: String): Boolean =
        normalize(deviceAbi) == normalize(payloadAbi)
}

/**
 * 一条载荷。
 *
 * @param id 稳定 id：`<vendor>_<device>_<hint>[_<tag>]`（同名不同内容时追加 `#2`）
 * @param vendor 厂商（`google` / `vivo` …）
 * @param device 机型代号（`pixel7` / `neon10pp` …）
 * @param kernelHint 内核提示 token（`any` / `6657` / `k66118-android15` …）
 * @param cve 标注的 CVE（清单可缺省，缺省时为空串，页面显示「未标注」）
 * @param abi 载荷的 ABI
 * @param size 字节数
 * @param sha256 小写十六进制 sha256
 * @param source 出处
 * @param tag 文件名里的消歧后缀（`b0d4` / `a` …）
 * @param kind 调用形态（由 ELF 头判定）
 * @param command 调用模板（含 `<payload>` 占位符）
 */
data class PayloadEntry(
    val id: String,
    val vendor: String,
    val device: String,
    val kernelHint: String,
    val cve: String,
    val abi: String,
    val size: Long,
    val sha256: String,
    val source: PayloadSource,
    val tag: String = "",
    val kind: PayloadKind = PayloadKind.PreloadSharedObject,
    val command: String = PayloadLaunch.DEFAULT_PRELOAD_COMMAND,
) {

    /** 内核提示的可读形式（`any（任意内核）` / `内核 6657…` …）。 */
    val hintDisplay: String
        get() = PayloadKernelHint.parse(kernelHint)?.display ?: kernelHint

    /** 页面标题：`google · pixel7`。 */
    val deviceDisplay: String get() = vendor + " · " + device

    /** 页面副标题：`内核 any（任意内核） · CVE-… · arm64-v8a`。 */
    val detailDisplay: String
        get() = buildString {
            append(hintDisplay)
            if (cve.isNotBlank()) append(" · ").append(cve)
            append(" · ").append(abi)
            append(" · ").append(formatSize(size))
        }

    companion object {

        /** 字节 → 人类可读。 */
        fun formatSize(bytes: Long): String = when {
            bytes >= 1024L * 1024L ->
                String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))

            bytes >= 1024L -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
            else -> bytes.toString() + " B"
        }
    }
}
