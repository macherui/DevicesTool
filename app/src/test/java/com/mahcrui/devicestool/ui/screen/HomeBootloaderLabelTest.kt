package com.mahcrui.devicestool.ui.screen

import android.content.Context
import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import com.mahcrui.devicestool.R
import com.mahcrui.devicestool.flash.BootloaderInfo
import com.mahcrui.devicestool.flash.BootloaderState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * 主页「Bootloader」一行的文案映射（Robolectric 取真实资源，不渲染 Compose）。
 *
 * 钉住两件事：
 *
 *  1. 内核 bootconfig 说已解锁、getprop 说锁定（[BootloaderState.SpoofedUnlocked]）时，
 *     这一行**必须**显示「已解锁（系统属性被修改）」这类提示 —— 只显示「未解锁」会把用户吓退；
 *  2. 读不到时显示的是「未知 + 仍会继续刷写」的警告，而不是假装已解锁。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeBootloaderLabelTest {

    private val resources: Resources = ApplicationProvider.getApplicationContext<Context>().resources

    private fun label(info: BootloaderInfo?): String = resources.getString(bootloaderTextRes(info))

    @Test
    fun spoofedUnlockedShowsUnlockedPlusSpoofHint() {
        val text = label(BootloaderInfo(BootloaderState.SpoofedUnlocked))
        assertTrue("属性被伪装时也要显示「已解锁」：$text", text.contains("Unlocked", ignoreCase = true))
        assertTrue("还要点明系统属性被改过：$text", text.contains("properties", ignoreCase = true))
        assertNotEquals("不能显示成未解锁", resources.getString(R.string.bootloader_locked), text)
    }

    @Test
    fun lockedWithSpoofedPropertiesIsFlagged() {
        // 反向冲突（属性说解锁、内核说 green）：结论仍是锁定，但要说明属性被改过
        val text = label(BootloaderInfo(BootloaderState.Locked, spoofed = true))
        assertTrue("应显示未解锁：$text", text.contains("Locked", ignoreCase = true))
        assertTrue("还要点明系统属性被改过：$text", text.contains("properties", ignoreCase = true))
    }

    @Test
    fun unknownIsAWarningNotAFakeUnlocked() {
        val text = label(BootloaderInfo(BootloaderState.Unknown))
        assertTrue("读不到就说未知：$text", text.contains("Unknown", ignoreCase = true))
        assertTrue("要说明仍会继续刷写：$text", text.contains("flash", ignoreCase = true))
        assertNotEquals("不能假装已解锁", resources.getString(R.string.bootloader_unlocked), text)
    }

    @Test
    fun plainStatesMapToBaseLabels() {
        assertEquals(R.string.bootloader_unlocked, bootloaderTextRes(BootloaderInfo(BootloaderState.Unlocked)))
        assertEquals(R.string.bootloader_locked, bootloaderTextRes(BootloaderInfo(BootloaderState.Locked)))
        // 还没探测完（null）显示未知，不猜
        assertEquals(R.string.bootloader_unknown, bootloaderTextRes(null))
    }

    @Test
    fun englishSpoofedLabelMentionsModifiedProperties() {
        assertEquals(
            "Unlocked (system properties modified)",
            resources.getString(R.string.bootloader_unlocked_spoofed),
        )
    }

    @Test
    fun chineseSpoofedLabelSaysSystemPropertiesModified() {
        // 直接读 values-zh-rCN/strings.xml：中文界面下同样要说清「系统属性被修改」
        val zh = localeStrings("values-zh-rCN")
        val unlockedSpoofed = zh.getValue("bootloader_unlocked_spoofed")
        assertTrue("中文文案要出现「已解锁」：$unlockedSpoofed", unlockedSpoofed.contains("已解锁"))
        assertTrue("中文文案要出现「系统属性被修改」：$unlockedSpoofed", unlockedSpoofed.contains("系统属性被修改"))
        assertTrue(
            "中文未知态要说明仍会继续刷写：" + zh.getValue("bootloader_unknown_hint"),
            zh.getValue("bootloader_unknown_hint").contains("继续刷写"),
        )
    }

    @Test
    fun bothLocalesDefineTheSameBootloaderKeys() {
        val en = localeStrings("values")
        val zh = localeStrings("values-zh-rCN")
        val keys = listOf(
            "bootloader_unlocked",
            "bootloader_locked",
            "bootloader_unknown",
            "bootloader_unlocked_spoofed",
            "bootloader_locked_spoofed",
            "bootloader_unknown_hint",
            "info_bootloader",
        )
        keys.forEach { key ->
            assertTrue("values/strings.xml 缺少 $key", en.containsKey(key))
            assertTrue("values-zh-rCN/strings.xml 缺少 $key", zh.containsKey(key))
        }
    }

    // --------------------------------------------------------------- 资源读取

    /** 从 user.dir 向上找模块根（含 src/main/res/values/strings.xml 的目录）。 */
    private fun moduleRoot(): File {
        // System.getProperty 的静态类型是 String?（Java 互操作），这里显式要求非空
        var dir: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (dir != null) {
            if (File(dir, "src/main/res/values/strings.xml").isFile) return dir
            dir = dir.parentFile
        }
        error("找不到模块根：user.dir=" + System.getProperty("user.dir"))
    }

    /** 解析某个 values 目录下的 name → 原文。 */
    private fun localeStrings(localeDir: String): Map<String, String> {
        val file = File(moduleRoot(), "src/main/res/" + localeDir + "/strings.xml")
        assertTrue("资源文件不存在：" + file.path, file.isFile)
        val text = file.readText(StandardCharsets.UTF_8)
        val entry = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        return entry.findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
    }
}
