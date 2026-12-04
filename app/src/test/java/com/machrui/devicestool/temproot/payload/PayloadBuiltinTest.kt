package com.machrui.devicestool.temproot.payload

import com.machrui.devicestool.temproot.TempRootJson
import com.machrui.devicestool.temproot.objectOrNull
import com.machrui.devicestool.temproot.stringOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **内置载荷清单**（`app/src/main/assets/temproot/payloads.json`）的真实数据校验。
 *
 * 这些用例读的是**打包进 APK 的那份清单与那 118 个 .so**（不是 fixture）：
 *  - 清单 118 条、总计 16,319,724 B，全部是 `libksu_*`；
 *  - 文件名按 [PayloadName] 的既有规则解析：**115 条可索引**，3 条被拒；
 *  - 每个文件的体积与 sha256 与清单逐字节一致（复制时不许改字节）；
 *  - 厂商 / 机型 / 内核提示的分布与上游一致。
 *
 * ## 为什么是 115 而不是 118
 *
 * 上游有 3 个文件是 `libksu_mi_sm8550_a.so` / `sm8650` / `sm8750`：只有
 * `<vendor>_<device>_<tag>` 三段，**没有内核提示段**（第 3 段 `a` 是变体字母，不是 `a15` 那种 Android 标签）。
 * 按既有解析规则（[`PayloadName.parse`] 要求第 3 段必须是 `any` / 版本号 / `k66118-android15` /
 * `a15` / 后缀）它们解析不出来，于是**如实拒绝并记录原因**，绝不替它们猜一个 `any`：
 *  - 这 3 条登记的是 SoC（`sm8550` …），而匹配用的是 `ro.product.device`（`xuanyuan` 这类），
 *    即使硬塞进去也永远匹配不到真机；
 *  - 猜成 `any` 反而会让一条不针对任何内核的载荷在任意内核上被选中，风险更大。
 *
 * 文件仍然**原样保留在 APK 里**（清单 118 条、sha256 全部登记），页面的「未纳入索引」一栏会列出这 3 条。
 *
 * 工作目录是模块目录（`app/`），与既有的截图用例（`build/screenshots`）同一个前提。
 */
class PayloadBuiltinTest {

    private val assetsDir = File("src/main/assets/temproot")
    private val manifestFile = File(assetsDir, "payloads.json")
    private val payloadDir = File(assetsDir, "payloads")

    private fun builtin(): BuiltinPayloads = PayloadBuiltin.parse(manifestFile.readText())

    /** 清单原文（不经 [PayloadBuiltin] 解析，用来核对「118 条都在」）。 */
    private fun manifestRecords(): List<Map<String, TempRootJson.Value>> {
        val root = TempRootJson.parseObject(manifestFile.readText()) ?: error("清单不是合法 JSON")
        val array = root["payloads"] as? TempRootJson.Value.Arr ?: error("清单缺 payloads 数组")
        return array.items.mapNotNull { it.objectOrNull() }
    }

    private val sha256Hex = Regex("^[0-9a-f]{64}$")

    /** 那 3 个「只有 SoC、没有内核提示」的文件（解析不出来，如实拒绝）。 */
    private val socOnlyFiles = setOf(
        "libksu_mi_sm8550_a.so",
        "libksu_mi_sm8650_a.so",
        "libksu_mi_sm8750_a.so",
    )

    @Test
    fun manifestParsesWith118Records() {
        assertTrue("缺少内置清单：" + manifestFile.absolutePath, manifestFile.isFile)
        assertEquals(118, manifestRecords().size)
        val builtin = builtin()
        assertEquals(118, builtin.declaredCount)
        assertEquals(115, builtin.size)
        assertEquals(3, builtin.rejections.size)
        assertFalse(builtin.isEmpty)
        assertEquals(PayloadBuiltin.LICENSE, builtin.license)
        assertEquals(PayloadBuiltin.UPSTREAM, builtin.upstream)
        // 115 条的体积合计（118 条合计 16,319,724 B，其中 3 条 256,840 B）
        assertEquals(16_062_884L, builtin.totalBytes)
    }

    /** 解析不出来的那 3 条：原因明确（内核提示无法识别），不是「静默丢掉」。 */
    @Test
    fun socOnlyPayloadsAreRejectedWithReason() {
        val builtin = builtin()
        assertEquals(socOnlyFiles, builtin.rejections.map { it.fileName }.toSet())
        builtin.rejections.forEach { rejection ->
            assertEquals(PayloadNameIssue.UnknownKernelHint, rejection.issue)
            assertEquals(PayloadBuiltin.SOURCE_LABEL, rejection.sourceLabel)
            assertTrue("拒绝原因要能读出来：" + rejection.display, rejection.display.contains(rejection.fileName))
        }
    }

    @Test
    fun everyIndexedEntryIsAKsuBuiltinPayload() {
        val builtin = builtin()
        val ids = HashSet<String>()
        builtin.entries.forEach { entry ->
            assertTrue("id 重复：" + entry.id, ids.add(entry.id))
            assertTrue("不是 libksu_ 前缀：" + entry.source.fileName, entry.source.fileName.startsWith("libksu_"))
            assertEquals(PayloadSourceKind.Builtin, entry.source.kind)
            assertEquals(PayloadBuiltin.SOURCE_LABEL, entry.source.label)
            assertTrue("sha256 形态非法：" + entry.sha256, sha256Hex.matches(entry.sha256))
            assertTrue("体积非法：" + entry.size, entry.size > 0L)
            assertEquals(PayloadAbi.DEFAULT, entry.abi)
            assertTrue("命令缺占位符：" + entry.command, entry.command.contains(PayloadLaunch.PLACEHOLDER))
            assertFalse(
                "命令里还有别的占位符：" + entry.command,
                Regex("<(?!payload>)[^>]*>").containsMatchIn(entry.command),
            )
            val check = PayloadLaunch.commandLine(entry, PayloadLaunch.REMOTE_DESTINATION)
            assertTrue("命令未通过校验：" + entry.command, check is PayloadCommandCheck.Ok)
        }
        assertEquals(115, ids.size)
    }

    /** **118 个文件全在，且逐个 sha256 与清单一致**（被拒绝的 3 个也一样核对）。 */
    @Test
    fun copiedFilesMatchTheManifestByteForByte() {
        val records = manifestRecords()
        val onDisk = payloadDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".so") }
            ?.map { it.name }
            ?.toSet()
            ?: emptySet()
        val declared = records.mapNotNull { it["file"]?.stringOrNull() }.toSet()
        assertEquals(118, declared.size)
        assertEquals(declared, onDisk)
        var total = 0L
        records.forEach { fields ->
            val name = fields["file"]?.stringOrNull() ?: return@forEach
            val size = (fields["size"] as? TempRootJson.Value.Num)?.value?.toLong() ?: -1L
            val sha = fields["sha256"]?.stringOrNull().orEmpty()
            val file = File(payloadDir, name)
            assertTrue("缺文件：" + file.absolutePath, file.isFile)
            assertEquals("体积不一致：" + name, size, file.length())
            assertEquals("sha256 不一致：" + name, sha, PayloadLibrary.sha256(file.readBytes()))
            total += size
        }
        assertEquals(16_319_724L, total)
    }

    @Test
    fun fileNameParsingAgreesWithTheManifest() {
        val builtin = builtin()
        builtin.entries.forEach { entry ->
            val parsed = PayloadName.parse(entry.source.fileName)
            assertTrue("文件名解析失败：" + entry.source.fileName, parsed is PayloadNameResult.Ok)
            val ok = parsed as PayloadNameResult.Ok
            assertEquals(entry.vendor, ok.vendor)
            assertEquals(entry.device, ok.device)
            assertEquals(entry.kernelHint, ok.hint.token)
            assertEquals(entry.tag, ok.tag)
            assertEquals(entry.id, ok.id)
        }
    }

    /** 上游分布（115 条可索引的）：7 个厂商、73 个机型、78 条 `any` 内核提示。 */
    @Test
    fun distributionMatchesUpstream() {
        val builtin = builtin()
        assertEquals(
            mapOf(
                "google" to 29,
                "oppo" to 5,
                "other" to 14,
                "realme" to 1,
                "samsung" to 31,
                "vivo" to 34,
                "xiaomi" to 1,
            ),
            builtin.byVendor(),
        )
        assertEquals(73, builtin.byDevice().size)
        assertEquals(78, builtin.entries.count { it.kernelHint == PayloadName.WILDCARD })
        // 每一条的 vendor / device 都不含 any（内置清单全是真实机型，没有通配）
        assertTrue(builtin.entries.none { it.vendor == PayloadName.WILDCARD || it.device == PayloadName.WILDCARD })
    }

    /** 清单坏了就**拒绝**，不猜：解析不到 payloads 数组 → 空表；字段与文件名冲突 → 记一条拒绝。 */
    @Test
    fun brokenManifestIsRejectedNotGuessed() {
        assertTrue(PayloadBuiltin.parse("").isEmpty)
        assertTrue(PayloadBuiltin.parse("{}").isEmpty)
        assertTrue(PayloadBuiltin.parse("not json").isEmpty)

        val sha = "a".repeat(64)
        val mismatch = "{\"schema\":\"" + PayloadBuiltin.SCHEMA + "\",\"payloads\":[" +
            "{\"file\":\"libksu_google_pixel7_any_b0d4.so\",\"vendor\":\"vivo\",\"device\":\"pixel7\"," +
            "\"kernelHint\":\"any\",\"tag\":\"b0d4\",\"size\":2048,\"sha256\":\"" + sha + "\"," +
            "\"command\":\"LD_PRELOAD=<payload> /system/bin/id\"}]}"
        val parsed = PayloadBuiltin.parse(mismatch)
        assertTrue(parsed.isEmpty)
        assertEquals(1, parsed.rejections.size)
        assertEquals(PayloadIndexIssue.ManifestMismatch, parsed.rejections.single().issue)

        val badSha = "{\"payloads\":[{\"file\":\"libksu_google_pixel7_any_b0d4.so\",\"size\":2048,\"sha256\":\"zz\"}]}"
        val bad = PayloadBuiltin.parse(badSha)
        assertTrue(bad.isEmpty)
        assertEquals(PayloadIndexIssue.ManifestInvalid, bad.rejections.single().issue)
    }

    /** 清单条目的 id 稳定：同一个文件名永远解析出同一个 id（页面选中 / 运行前复核都靠它）。 */
    @Test
    fun idsAreStableAcrossParses() {
        val first = builtin().entries.map { it.id to it.sha256 }
        val second = builtin().entries.map { it.id to it.sha256 }
        assertEquals(first, second)
        assertNotNull(first.firstOrNull())
    }
}
