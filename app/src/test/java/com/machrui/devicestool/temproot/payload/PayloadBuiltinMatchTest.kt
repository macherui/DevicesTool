package com.machrui.devicestool.temproot.payload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **内置载荷的匹配矩阵**（[PayloadMatcher] + 真实的内置清单）。
 *
 * 与导入包走的是同一个匹配器，这里钉住四件事：
 *  1. `any` 内核提示 = 任意内核都命中（78/118 条是这类，占绝大多数）；
 *  2. 机型比较会归一化（`Pixel 7` == `pixel7`）；
 *  3. 具体的内核提示（`6630`）只命中对应内核前缀；
 *  4. 机型 / ABI 对不上时给的是**带原因**的结论（DeviceMismatch / AbiMismatch），不是一句「不支持」。
 */
class PayloadBuiltinMatchTest {

    private val manifestFile = File("src/main/assets/temproot/payloads.json")

    private val builtin: BuiltinPayloads = PayloadBuiltin.parse(manifestFile.readText())

    private val index: PayloadIndex = PayloadLibrary.withBuiltin(builtin, PayloadLibrary.empty())

    @Test
    fun realManifestIsIndexedAsBuiltin() {
        // 清单 118 条；其中 3 条（mi_sm8550/sm8650/sm8750，只有 SoC 段没有内核提示）如实拒绝，
        // 于是可索引 115 条 —— 拒绝记录也要一起进索引（页面「未纳入索引」一栏）。
        assertEquals(115, index.size)
        assertEquals(115, index.builtinCount)
        assertEquals(0, index.importedCount)
        assertEquals(3, index.rejections.size)
        assertTrue(index.entries.all { it.source.kind == PayloadSourceKind.Builtin })
    }

    /** `any` 内核提示：任意 `uname -r` 都算命中。 */
    @Test
    fun anyHintMatchesEveryKernel() {
        val kernels = listOf(
            "6.6.57-android16-6-gdf8d34cadbf7-abogki584560711-4k",
            "6.18.21-android17-5-g7fcbffcad3e1-ab16353812-4k",
            "5.10.101-android12-9-00001-g3f1c2b9e4a12",
            "",
        )
        kernels.forEach { kernel ->
            val match = PayloadMatcher.match(
                index = index,
                kernelRelease = kernel,
                productDevice = "pixel7",
                abi = "arm64-v8a",
            )
            assertTrue("kernel=" + kernel + " 应当命中 any 提示", match is PayloadMatch.Matched)
            assertEquals("google", match.entryOrNull?.vendor)
            assertEquals(PayloadName.WILDCARD, match.entryOrNull?.kernelHint)
        }
    }

    @Test
    fun deviceCodeIsNormalizedBeforeComparing() {
        val variants = listOf("pixel7", "Pixel 7", "PIXEL7", " pixel_7 ")
        variants.forEach { device ->
            val match = PayloadMatcher.match(index, "6.6.57-android16-6-gabc", device, "arm64-v8a")
            assertTrue(device + " 应当命中 google/pixel7", match is PayloadMatch.Matched)
            assertEquals("pixel7", match.entryOrNull?.device)
        }
    }

    /** 具体内核提示 `6630` 只命中 6.6.30 前缀。 */
    @Test
    fun specificKernelHintOnlyMatchesItsPrefix() {
        val hit = PayloadMatcher.match(
            index = index,
            kernelRelease = "6.6.30-android16-11-gabc-abogki123-4k",
            productDevice = "iqoo13",
            abi = "arm64-v8a",
        )
        assertTrue(hit is PayloadMatch.Matched)
        assertEquals("6630", hit.entryOrNull?.kernelHint)

        // 6.7.1 → 紧凑版本 671，iqoo13 只登记了 6630 / 6657 / 6689，三条都不命中
        val miss = PayloadMatcher.match(
            index = index,
            kernelRelease = "6.7.1-android16-11-gabc-abogki123-4k",
            productDevice = "iqoo13",
            abi = "arm64-v8a",
        )
        assertTrue(miss is PayloadMatch.KernelMismatch)
        assertEquals("6.7.1-android16-11-gabc-abogki123-4k", (miss as PayloadMatch.KernelMismatch).actual)
        assertTrue(miss.expected.contains("6630"))
    }

    @Test
    fun unknownDeviceGivesDeviceMismatch() {
        val match = PayloadMatcher.match(index, "6.6.57-android16-6-gabc", "nuwa", "arm64-v8a")
        assertTrue(match is PayloadMatch.DeviceMismatch)
        val mismatch = match as PayloadMatch.DeviceMismatch
        assertEquals("nuwa", mismatch.actual)
        assertTrue("期望里应当列出内置机型", mismatch.expected.contains("pixel7"))
    }

    @Test
    fun wrongAbiGivesAbiMismatch() {
        val match = PayloadMatcher.match(index, "6.6.57-android16-6-gabc", "pixel7", "x86_64")
        assertTrue(match is PayloadMatch.AbiMismatch)
        assertEquals("x86_64", (match as PayloadMatch.AbiMismatch).actual)
    }

    @Test
    fun emptyIndexGivesNoPayload() {
        assertEquals(PayloadMatch.NoPayload, PayloadMatcher.match(PayloadLibrary.empty(), "6.6.57", "pixel7", "arm64-v8a"))
    }

    /**
     * `any` 也能出现在 **vendor / device** 位（导入包可能这么写）：语义是「任意机型」。
     * 内置清单里没有这种条目（118 条全是真实机型），所以这条用例用合成索引钉规则。
     */
    @Test
    fun anyDeviceWildcardMatchesAnyModel() {
        val wildcard = PayloadLibrary.index(
            listOf(
                PayloadDir(
                    kind = PayloadSourceKind.ImportedPack,
                    label = "pack · wildcard",
                    files = listOf(PayloadFixtures.file("vendor_any_any_w.so")),
                ),
            ),
        )
        assertEquals(1, wildcard.size)
        listOf("pixel7", "nuwa", "PYB110", "iqoo13").forEach { device ->
            val match = PayloadMatcher.match(wildcard, "6.6.57-android16-6-gabc", device, "arm64-v8a")
            assertTrue(device + " 应当被 any 机型通配命中", match is PayloadMatch.Matched)
        }
    }

    /** 内置条目全部是 arm64-v8a、共享对象、命令为 LD_PRELOAD 模板。 */
    @Test
    fun everyBuiltinEntryUsesThePreloadShape() {
        index.entries.forEach { entry ->
            assertEquals(PayloadAbi.DEFAULT, entry.abi)
            assertEquals(PayloadKind.PreloadSharedObject, entry.kind)
            assertTrue(entry.command.startsWith("LD_PRELOAD="))
            assertTrue(entry.command.contains("<payload>"))
        }
    }
}
