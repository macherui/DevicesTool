package com.machrui.devicestool.temproot.payload

import com.machrui.devicestool.temproot.TempRootJson
import com.machrui.devicestool.temproot.objectOrNull
import com.machrui.devicestool.temproot.stringOrNull

/**
 * **内置载荷清单**（`assets/temproot/payloads/payloads.json`）的解析（纯 JVM，单测见 `PayloadBuiltinTest`）。
 *
 * ## 这份清单是什么
 *
 * APK 里随包发布的 **118 个 KSuRoot 载荷**（`libksu_*.so`，Apache-2.0，见 `LICENSES/KSuRoot-Apache-2.0.txt`）。
 * 清单在打包时生成（`assets/temproot/payloads.json`），每条带：文件名、厂商、机型、内核提示、tag、
 * 体积、sha256、调用命令、许可证、上游地址。**没有**字段是从别的项目代码里抄的：
 * vendor / device / hint / tag 一律由文件名解析（[PayloadName]，与导入包同一套规则），
 * command 来自上游 `bundled_payloads.json`（取不到或含非法占位符时退回默认模板）。
 *
 * ## 为什么内置清单也要过一遍解析器
 *
 * 内置条目**同样**要参与匹配与「运行前复核 sha256」（[PayloadChannels]）——
 * 所以它们必须变成与导入包完全一样的 [PayloadEntry]，走同一个 [PayloadMatcher]。
 * 解析失败一律**拒绝并记录原因**（[PayloadRejection]），绝不「猜」一个能用的条目：
 * 少一条比多一条错的好，页面还能把「为什么没列出来」显示出来。
 *
 * ## 与导入包的合并
 *
 * 见 [PayloadLibrary.withBuiltin]：内置在前、导入在后，按 `id + sha256` 去重；
 * 同 id 不同内容追加 `#2`，两条都留（与同一目录内的规则完全一致）。
 */
object PayloadBuiltin {

    /** 清单 schema（与导入包的 `devicestool-payloads/1` 不同：字段不一样，别混）。 */
    const val SCHEMA: String = "devicestool-builtin-payloads/1"

    /** assets 下的目录名（完整路径 = `temproot/payloads/`）。 */
    const val ASSET_DIR: String = "payloads"

    /** 清单文件名（与载荷库目录里的清单同名，但内容格式不同）。 */
    const val MANIFEST: String = "payloads.json"

    /** 内置载荷的许可证（KSuRoot 为 Apache-2.0）。 */
    const val LICENSE: String = "Apache-2.0"

    /** 上游仓库地址（清单缺省时用它）。 */
    const val UPSTREAM: String = "https://github.com/hmascs/KSuRoot/"

    /** 来源标签（写进 [PayloadSource.label]；与 [PayloadSourceKind.Builtin] 的 label 一致）。 */
    const val SOURCE_LABEL: String = "builtin"

    /** sha256 的合法形态（64 位小写十六进制）。 */
    private val SHA256 = Regex("^[0-9a-f]{64}$")

    /** 空清单（assets 里没有清单 / 清单读不出来时用）。 */
    fun empty(): BuiltinPayloads = BuiltinPayloads()

    /**
     * 解析清单文本。
     *
     * @return 条目（已按 [PayloadLibrary.ENTRY_ORDER] 排序）+ 被拒绝的条目 + 体积合计
     */
    fun parse(text: String): BuiltinPayloads {
        val root = TempRootJson.parseObject(text) ?: return empty()
        val array = (root["payloads"] as? TempRootJson.Value.Arr)?.items ?: return empty()
        val upstream = root["upstream"]?.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: UPSTREAM
        val license = root["license"]?.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: LICENSE
        val declared = (root["count"] as? TempRootJson.Value.Num)?.value?.toInt() ?: array.size

        val entries = ArrayList<PayloadEntry>(array.size)
        val rejections = ArrayList<PayloadRejection>()
        var total = 0L

        array.forEach { value ->
            val fields = value.objectOrNull()
            if (fields == null) {
                rejections += PayloadRejection("", SOURCE_LABEL, PayloadIndexIssue.ManifestInvalid, "条目不是对象")
                return@forEach
            }
            val file = fields["file"]?.stringOrNull()?.trim().orEmpty()
            if (file.isEmpty()) {
                rejections += PayloadRejection("", SOURCE_LABEL, PayloadIndexIssue.ManifestInvalid, "缺少 file")
                return@forEach
            }
            val parsed = when (val result = PayloadName.parse(file)) {
                is PayloadNameResult.Invalid -> {
                    rejections += PayloadRejection(file, SOURCE_LABEL, result.issue, result.detail)
                    return@forEach
                }

                is PayloadNameResult.Ok -> result
            }

            // 清单里的 vendor / device / kernelHint / tag 必须与文件名解析结果一致：
            // 不一致说明清单是手改过的（或生成脚本坏了），这时「按文件名匹配」与「按清单展示」
            // 会给出两个不同的答案 —— 宁可拒绝，也不要让页面与匹配器各说各话。
            val vendor = fields["vendor"]?.stringOrNull()?.trim()?.lowercase().orEmpty()
            val device = fields["device"]?.stringOrNull()?.trim()?.lowercase().orEmpty()
            val hint = fields["kernelHint"]?.stringOrNull()?.trim()?.lowercase().orEmpty()
            val tag = fields["tag"]?.stringOrNull()?.trim()?.lowercase().orEmpty()
            if (vendor.isNotEmpty() && vendor != parsed.vendor ||
                device.isNotEmpty() && device != parsed.device ||
                hint.isNotEmpty() && hint != parsed.hint.token.lowercase() ||
                tag.isNotEmpty() && tag != parsed.tag
            ) {
                rejections += PayloadRejection(
                    file,
                    SOURCE_LABEL,
                    PayloadIndexIssue.ManifestMismatch,
                    "vendor/device/hint/tag 与文件名不一致",
                )
                return@forEach
            }

            val size = (fields["size"] as? TempRootJson.Value.Num)?.value?.toLong() ?: 0L
            if (size <= 0L) {
                rejections += PayloadRejection(file, SOURCE_LABEL, PayloadIndexIssue.ManifestInvalid, "size 非法")
                return@forEach
            }
            if (size > PayloadLibrary.MAX_ENTRY_BYTES) {
                rejections += PayloadRejection(
                    file,
                    SOURCE_LABEL,
                    PayloadIndexIssue.TooLarge,
                    PayloadEntry.formatSize(size),
                )
                return@forEach
            }
            val sha256 = fields["sha256"]?.stringOrNull()?.trim()?.lowercase().orEmpty()
            if (!SHA256.matches(sha256)) {
                rejections += PayloadRejection(file, SOURCE_LABEL, PayloadIndexIssue.ManifestInvalid, "sha256 非法")
                return@forEach
            }
            val command = fields["command"]?.stringOrNull()?.trim().orEmpty()
                .takeIf { it.isNotEmpty() }
                ?: PayloadLibrary.defaultCommandFor(PayloadKind.PreloadSharedObject)

            entries += PayloadEntry(
                id = parsed.id,
                vendor = parsed.vendor,
                device = parsed.device,
                kernelHint = parsed.hint.token,
                // 内置载荷没有 CVE 标注（KSuRoot 是「预加载提权」而非某一个 CVE 的 PoC）
                cve = "",
                abi = PayloadAbi.DEFAULT,
                size = size,
                sha256 = sha256,
                source = PayloadSource(
                    kind = PayloadSourceKind.Builtin,
                    label = SOURCE_LABEL,
                    fileName = file,
                ),
                tag = parsed.tag,
                kind = kindOf(command),
                command = command,
            )
            total += size
        }

        return BuiltinPayloads(
            entries = entries.sortedWith(PayloadLibrary.ENTRY_ORDER),
            rejections = rejections,
            declaredCount = declared,
            totalBytes = total,
            upstream = upstream,
            license = license,
        )
    }

    /** 命令形态 → 调用方式（`LD_PRELOAD` = 共享对象；其余按可执行文件处理）。 */
    fun kindOf(command: String): PayloadKind =
        if (command.contains("LD_PRELOAD")) PayloadKind.PreloadSharedObject else PayloadKind.Executable

    /** 文件名是否属于内置载荷（`libksu_*.so`）。 */
    fun isBuiltinFileName(fileName: String): Boolean =
        fileName.startsWith(PayloadName.PREFIX, ignoreCase = true) &&
            fileName.endsWith(PayloadName.EXTENSION, ignoreCase = true)
}

/**
 * 解析出来的内置清单。
 *
 * @param entries 条目（已排序，可直接入索引）
 * @param rejections 被拒绝的条目（页面「未纳入索引」一栏）
 * @param declaredCount 清单自报的条数（与 [entries] 不一致时说明有坏条目）
 * @param totalBytes 条目体积合计
 * @param upstream 上游仓库
 * @param license 许可证
 */
data class BuiltinPayloads(
    val entries: List<PayloadEntry> = emptyList(),
    val rejections: List<PayloadRejection> = emptyList(),
    val declaredCount: Int = 0,
    val totalBytes: Long = 0L,
    val upstream: String = PayloadBuiltin.UPSTREAM,
    val license: String = PayloadBuiltin.LICENSE,
) {

    /** 一条都没有（assets 缺清单 / 清单坏了）。 */
    val isEmpty: Boolean get() = entries.isEmpty()

    /** 条数。 */
    val size: Int get() = entries.size

    /** 全部文件名（打包核对 / 单测用）。 */
    fun files(): List<String> = entries.map { it.source.fileName }

    /** 按厂商分组计数（交付说明里的分布）。 */
    fun byVendor(): Map<String, Int> = entries.groupingBy { it.vendor }.eachCount()

    /** 按机型分组计数。 */
    fun byDevice(): Map<String, Int> = entries.groupingBy { it.device }.eachCount()
}
