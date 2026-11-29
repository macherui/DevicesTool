package com.machrui.devicestool.temproot.payload

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 单测用的假载荷与假压缩包（纯 JVM，不碰真机）。
 *
 * [elf] 造一个**结构合法的最小 ELF 头**：测试只关心 `e_type` / `e_machine`，
 * 所以头部按真实布局写（magic + EI_CLASS=2 + EI_DATA=1 + e_type@16 + e_machine@18），
 * 其余字节填 0 并补到指定长度。
 */
object PayloadFixtures {

    /** AArch64 的 `e_machine`。 */
    const val AARCH64: Int = 0xB7

    /** ARM 32 位的 `e_machine`。 */
    const val ARM: Int = 0x28

    /** x86-64 的 `e_machine`。 */
    const val X86_64: Int = 0x3E

    /** `ET_DYN`：共享对象（月虹那 118 个 `libksu_*` 就是这一类）。 */
    const val ET_DYN: Int = 3

    /** `ET_EXEC`：可执行文件（DirtyFrag VR 的 `libdfroot.so` 是这一类）。 */
    const val ET_EXEC: Int = 2

    /**
     * 造一份最小 ELF。
     *
     * @param type `e_type`（默认 ET_DYN）
     * @param machine `e_machine`（默认 AArch64）
     * @param size 总字节数（默认 2048，超过索引的下限）
     * @param seed 让内容不同 → sha256 不同（测「同名不同内容」时用）
     */
    fun elf(
        type: Int = ET_DYN,
        machine: Int = AARCH64,
        size: Int = 2048,
        seed: Int = 0,
    ): ByteArray {
        require(size >= 64) { "ELF 至少要 64 字节" }
        val bytes = ByteArray(size) { index -> if (index >= 64) (seed + index).toByte() else 0 }
        bytes[0] = 0x7F
        bytes[1] = 'E'.code.toByte()
        bytes[2] = 'L'.code.toByte()
        bytes[3] = 'F'.code.toByte()
        bytes[4] = 2   // ELFCLASS64
        bytes[5] = 1   // little endian
        bytes[6] = 1   // EV_CURRENT
        bytes[16] = (type and 0xFF).toByte()
        bytes[17] = ((type shr 8) and 0xFF).toByte()
        bytes[18] = (machine and 0xFF).toByte()
        bytes[19] = ((machine shr 8) and 0xFF).toByte()
        return bytes
    }

    /** 造一个载荷文件。 */
    fun file(name: String, type: Int = ET_DYN, machine: Int = AARCH64, seed: Int = 0): PayloadFile =
        PayloadFile(name, elf(type = type, machine = machine, seed = seed))

    /** 造一个目录。 */
    fun dir(
        label: String = "载荷库目录",
        kind: PayloadSourceKind = PayloadSourceKind.LibraryDir,
        files: List<PayloadFile> = emptyList(),
        manifest: Map<String, PayloadManifestEntry> = emptyMap(),
    ): PayloadDir = PayloadDir(kind = kind, label = label, files = files, manifest = manifest)

    /** 造一个 `.dtpack`（返回 zip 字节；调用方写到临时文件后交给 PayloadPack）。 */
    fun zip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return buffer.toByteArray()
    }

    /** `payloads.json` 文本。 */
    fun manifest(vararg items: String, schema: String = PayloadPackFormat.SCHEMA): String = buildString {
        append("{\"schema\":\"").append(schema).append("\",")
        append("\"label\":\"单测载荷包\",")
        append("\"payloads\":[")
        items.forEachIndexed { index, item ->
            if (index > 0) append(",")
            append(item)
        }
        append("]}")
    }

    /** 清单里的一条。 */
    fun item(file: String, cve: String = "", abi: String = "", command: String = ""): String = buildString {
        append("{\"file\":\"").append(file).append("\"")
        if (cve.isNotEmpty()) append(",\"cve\":\"").append(cve).append("\"")
        if (abi.isNotEmpty()) append(",\"abi\":\"").append(abi).append("\"")
        if (command.isNotEmpty()) append(",\"command\":\"").append(command).append("\"")
        append("}")
    }
}
