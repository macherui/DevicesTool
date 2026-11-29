package com.machrui.devicestool.temproot.payload

import com.machrui.devicestool.temproot.TempRootJson
import com.machrui.devicestool.temproot.objectOrNull
import com.machrui.devicestool.temproot.stringOrNull

/**
 * `payloads.json` 的解析（**纯 JVM**）。
 *
 * 同一份清单两处用：
 *  1. 载荷包里（[PayloadPack] 校验时自己读）；
 *  2. 载荷库目录里（用户手动放进 `payloads/` 时，用它补 `cve` / `abi` / `command`）。
 *
 * 解析失败一律返回空表 —— 清单只是「补充信息」，缺了它载荷照样能用（文件名本身就带
 * vendor / device / hint），不该因为一个坏 JSON 把整库变成不可用。
 */
object PayloadManifest {

    /**
     * @return 文件名 → 覆盖字段；非法 / 缺省时返回空表
     */
    fun parse(text: String): Map<String, PayloadManifestEntry> {
        val root = TempRootJson.parseObject(text) ?: return emptyMap()
        val array = (root["payloads"] as? TempRootJson.Value.Arr)?.items ?: return emptyMap()
        val result = LinkedHashMap<String, PayloadManifestEntry>()
        array.forEach { value ->
            val fields = value.objectOrNull() ?: return@forEach
            val file = fields["file"]?.stringOrNull()?.trim().orEmpty()
            if (file.isEmpty()) return@forEach
            result[file] = PayloadManifestEntry(
                cve = fields["cve"]?.stringOrNull()?.trim().orEmpty(),
                abi = fields["abi"]?.stringOrNull()?.trim().orEmpty(),
                command = fields["command"]?.stringOrNull()?.trim().orEmpty(),
            )
        }
        return result
    }
}
