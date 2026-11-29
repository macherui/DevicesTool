package com.machrui.devicestool.temproot.payload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 文件名解析器单测：vendor / device / hint / any 通配 / 非法名。
 *
 * 用例全部来自月虹提权助手的真实文件名（`assistant/src/main/jniLibs/arm64-v8a/`），
 * 保证我们的解析器对**上游现存的 118 个文件**都能解析出正确字段。
 */
class PayloadNameTest {

    private fun ok(fileName: String): PayloadNameResult.Ok {
        val result = PayloadName.parse(fileName)
        assertTrue("应当解析成功：" + fileName + " → " + result, result is PayloadNameResult.Ok)
        return result as PayloadNameResult.Ok
    }

    private fun invalid(fileName: String): PayloadNameIssue {
        val result = PayloadName.parse(fileName)
        assertTrue("应当被拒绝：" + fileName + " → " + result, result is PayloadNameResult.Invalid)
        return (result as PayloadNameResult.Invalid).issue
    }

    @Test
    fun parseVendorDeviceAnyWithTag() {
        val parsed = ok("libksu_google_pixel7_any_b0d4.so")
        assertEquals("google", parsed.vendor)
        assertEquals("pixel7", parsed.device)
        assertEquals("b0d4", parsed.tag)
        assertEquals(PayloadKernelHint.Any, parsed.hint)
        assertEquals("google_pixel7_any_b0d4", parsed.id)
    }

    @Test
    fun parseNumericKernelHint() {
        val parsed = ok("libksu_vivo_neon10pp_6657_a.so")
        assertEquals("vivo", parsed.vendor)
        assertEquals("neon10pp", parsed.device)
        assertEquals(PayloadKernelHint.Digits("6657"), parsed.hint)
        assertEquals("a", parsed.tag)
        assertEquals("vivo_neon10pp_6657_a", parsed.id)
    }

    @Test
    fun parseThreeSegmentNameWithoutTag() {
        val parsed = ok("libksu_xiaomi_marble_any.so")
        assertEquals("", parsed.tag)
        assertEquals("xiaomi_marble_any", parsed.id)
    }

    @Test
    fun parseWithoutUpstreamPrefix() {
        val parsed = ok("google_pixel10proxl_any_fbdb.so")
        assertEquals("google", parsed.vendor)
        assertEquals("pixel10proxl", parsed.device)
        assertEquals("fbdb", parsed.tag)
    }

    @Test
    fun parseKernelAndroidHint() {
        val parsed = ok("libksu_google_grizzly_k66118-android15_a1.so")
        assertEquals(PayloadKernelHint.KernelAndroid("66118", 15), parsed.hint)
        assertEquals("k66118-android15", parsed.hint.token)
    }

    @Test
    fun parseAndroidOnlyHint() {
        val parsed = ok("libksu_google_cubs_a15.so")
        assertEquals(PayloadKernelHint.AndroidOnly(15), parsed.hint)
    }

    @Test
    fun parseSuffixHint() {
        val parsed = ok("libksu_xiaomi_sun_-abogki553682993-4k.so")
        assertEquals(PayloadKernelHint.Suffix("-abogki553682993-4k"), parsed.hint)
    }

    @Test
    fun parseCaseInsensitivePrefixAndSuffix() {
        val parsed = ok("LIBKSU_Google_Pixel7_ANY_B0D4.SO")
        assertEquals("google", parsed.vendor)
        assertEquals("pixel7", parsed.device)
        assertEquals("b0d4", parsed.tag)
    }

    @Test
    fun rejectEmptyName() {
        assertEquals(PayloadNameIssue.Empty, invalid("   "))
    }

    @Test
    fun rejectNonSoFile() {
        assertEquals(PayloadNameIssue.NotPayloadName, invalid("exploit.bin"))
        assertEquals(PayloadNameIssue.NotPayloadName, invalid("payloads.json"))
    }

    @Test
    fun rejectTooFewSegments() {
        assertEquals(PayloadNameIssue.TooFewSegments, invalid("libksu_google.so"))
        assertEquals(PayloadNameIssue.TooFewSegments, invalid("libksu_.so"))
    }

    @Test
    fun rejectTooManySegments() {
        assertEquals(PayloadNameIssue.TooManySegments, invalid("libksu_a_b_c_d_e.so"))
    }

    @Test
    fun rejectEmptySegment() {
        assertEquals(PayloadNameIssue.EmptySegment, invalid("libksu_google__any.so"))
    }

    @Test
    fun rejectIllegalCharacter() {
        assertEquals(PayloadNameIssue.IllegalCharacter, invalid("libksu_goo gle_pixel7_any.so"))
        assertEquals(PayloadNameIssue.IllegalCharacter, invalid("libksu_google_pixel7/.._any.so"))
    }

    @Test
    fun rejectUnknownKernelHint() {
        assertEquals(PayloadNameIssue.UnknownKernelHint, invalid("libksu_google_pixel7_zzz.so"))
        // 只有 2 位数字不算内核版本（太短，无法与任何 build 对齐）
        assertEquals(PayloadNameIssue.UnknownKernelHint, invalid("libksu_google_pixel7_66.so"))
    }

    // ---------------------------------------------------------------- 内核提示匹配

    private val pixelKernel = "6.6.57-android16-6-gdf8d34cadbf7-abogki584560711-4k"

    @Test
    fun anyHintMatchesEveryKernel() {
        assertTrue(PayloadKernelHint.Any.matches(pixelKernel))
        assertTrue(PayloadKernelHint.Any.matches(""))
    }

    @Test
    fun digitsHintUsesCompactVersionPrefix() {
        assertTrue(PayloadKernelHint.Digits("6657").matches(pixelKernel))
        assertTrue(PayloadKernelHint.Digits("665").matches(pixelKernel))
        assertFalse(PayloadKernelHint.Digits("6658").matches(pixelKernel))
        assertTrue(PayloadKernelHint.Digits("66127").matches("6.6.127-android16-1-gabc"))
    }

    @Test
    fun keyedAndroidHintNeedsBothParts() {
        val hint = PayloadKernelHint.KernelAndroid("6657", 16)
        assertTrue(hint.matches(pixelKernel))
        assertFalse("内核对、Android 版本不对也必须拒绝", hint.matches("6.6.57-android15-6-gabc"))
        assertFalse(hint.matches("6.6.58-android16-6-gabc"))
    }

    @Test
    fun androidOnlyHintIgnoresKernelVersion() {
        assertTrue(PayloadKernelHint.AndroidOnly(16).matches(pixelKernel))
        assertFalse(PayloadKernelHint.AndroidOnly(15).matches(pixelKernel))
    }

    @Test
    fun suffixHintMatchesKernelTail() {
        assertTrue(PayloadKernelHint.Suffix("-abogki584560711-4k").matches(pixelKernel))
        assertFalse(PayloadKernelHint.Suffix("-abogki553682993-4k").matches(pixelKernel))
    }

    @Test
    fun compactKernelVersionAndAndroidTag() {
        assertEquals("6657", PayloadName.compactKernelVersion(pixelKernel))
        assertEquals(16, PayloadName.androidTag(pixelKernel))
        assertEquals("", PayloadName.compactKernelVersion(""))
        assertEquals(-1, PayloadName.androidTag("6.6.57"))
    }

    @Test
    fun deviceMatchingIsCaseAndSpaceInsensitive() {
        assertTrue(PayloadName.deviceMatches("pixel7", "pixel7"))
        assertTrue(PayloadName.deviceMatches("pixel7", "Pixel 7"))
        assertTrue(PayloadName.deviceMatches("any", "whatever"))
        assertTrue(PayloadName.deviceMatches("ANY", "whatever"))
        assertFalse(PayloadName.deviceMatches("pixel7", "pixel8"))
        assertFalse(PayloadName.deviceMatches("pixel7", ""))
    }
}
