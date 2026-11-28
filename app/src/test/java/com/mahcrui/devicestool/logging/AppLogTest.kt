package com.mahcrui.devicestool.logging

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * AppLog：级别过滤、环形缓冲、自动脱敏、单行格式（纯 JVM）。
 *
 * AppLog 是进程级单例，每个用例前后都 clear + 复位级别，避免相互污染。
 */
class AppLogTest {

    @Before
    fun setUp() {
        AppLog.clear()
        AppLog.setLevel(LogLevel.Default)
        // 纯 JVM 里 android.util.Log 是空壳：默认镜像落点会抛一次然后自己关掉；
        // 这里统一先摘掉，需要断言镜像的用例再换成记录器。
        AppLog.logcatSink = null
    }

    @After
    fun tearDown() {
        AppLog.clear()
        AppLog.setLevel(LogLevel.Default)
        AppLog.logcatSink = null
    }

    @Test
    fun defaultLevelIsInfo() {
        assertEquals(LogLevel.Info, AppLog.level)
        // 持久化编码：2 = Info（AppSettings.logLevel 的默认值就是它）
        assertEquals(2, LogLevel.Info.id)
        assertEquals(LogLevel.Info, LogLevel.fromId(2))
        assertEquals(LogLevel.Info, LogLevel.fromName("info"))
    }

    @Test
    fun levelOrderFollowsDeclarationOrder() {
        val order = LogLevel.entries
        assertEquals(
            listOf("Off", "Error", "Warn", "Info", "Debug", "Verbose"),
            order.map { it.name },
        )
        assertTrue(LogLevel.Verbose.isMoreVerboseThan(LogLevel.Error))
        assertFalse(LogLevel.Error.isMoreVerboseThan(LogLevel.Verbose))
    }

    @Test
    fun infoThresholdKeepsInfoAndAboveButDropsDebug() {
        AppLog.setLevel(LogLevel.Info)
        AppLog.error("t", "e")
        AppLog.warn("t", "w")
        AppLog.info("t", "i")
        AppLog.debug("t", "d")
        AppLog.verbose("t", "v")
        assertEquals(listOf("e", "w", "i"), AppLog.snapshot().map { it.message })
    }

    @Test
    fun offRecordsNothing() {
        AppLog.setLevel(LogLevel.Off)
        AppLog.error("t", "should be dropped")
        assertEquals(0, AppLog.size)
    }

    @Test
    fun ringBufferDropsOldestBeyondCapacity() {
        AppLog.setLevel(LogLevel.Verbose)
        val total = AppLog.DEFAULT_CAPACITY + 50
        repeat(total) { index -> AppLog.info("t", "#" + index) }
        val snapshot = AppLog.snapshot()
        assertEquals(AppLog.DEFAULT_CAPACITY, snapshot.size)
        assertEquals("#50", snapshot.first().message)
        assertEquals("#" + (total - 1), snapshot.last().message)
    }

    @Test
    fun lineStartsWithTimeLevelAndTag() {
        AppLog.setLevel(LogLevel.Info)
        AppLog.info("romquery", "查询开始")
        val line = AppLog.snapshot().single().line()
        assertTrue("行格式必须是 HH:mm:ss.SSS 级别 tag 消息：$line", TIME_PREFIX.containsMatchIn(line))
        assertTrue(line.endsWith(" Info romquery 查询开始"))
    }

    @Test
    fun redactsKeyValueSecrets() {
        AppLog.setLevel(LogLevel.Info)
        AppLog.info("t", "serviceToken=abc123 password: hunter2 ssecurity: AAAABBBB cookie=xyz")
        val message = AppLog.snapshot().single().message
        assertTrue("键值必须打码：$message", message.contains("<隐藏>"))
        assertFalse("serviceToken 的值不能留：$message", message.contains("abc123"))
        assertFalse("password 的值不能留：$message", message.contains("hunter2"))
        assertFalse("ssecurity 的值不能留：$message", message.contains("AAAABBBB"))
        assertFalse("cookie 的值不能留：$message", message.contains("xyz"))
    }

    @Test
    fun redactsLongTokensButKeepsShortOnes() {
        AppLog.setLevel(LogLevel.Info)
        val long = "abcdefghijklmnopqrstuvwxyz0123456789" // 36 位
        val short = "abcdefghijklmnopqrstuv" // 22 位（低于阈值）
        AppLog.info("t", "raw " + long + " and " + short)
        val message = AppLog.snapshot().single().message
        assertFalse("长 token 必须打码：$message", message.contains(long))
        assertTrue("打码后要带上长度：$message", message.contains("<隐藏:36>"))
        assertTrue("短串不该被误伤：$message", message.contains(short))
    }

    // ———— logcat 镜像（adb logcat -d | grep AppLog） ————

    @Test
    fun logcatTagIsGrepable() {
        assertEquals("AppLog", AppLog.LOGCAT_TAG)
    }

    @Test
    fun mirrorToLogcat_receivesExactlyTheRedactedLine() {
        val seen = ArrayList<Pair<Int, String>>()
        AppLog.logcatSink = { priority, line -> seen.add(priority to line) }
        AppLog.setLevel(LogLevel.Info)
        AppLog.info("romquery", "登录态 ssecurity 长度=12 serviceToken=abcdef123456")
        assertEquals(1, seen.size)
        val (priority, line) = seen.single()
        assertEquals("Info 对应 android.util.Log.INFO(4)", 4, priority)
        assertEquals("镜像内容必须与日志页那一行逐字符一致", AppLog.snapshot().single().line(), line)
        assertTrue("要能按 tag grep 到内容：$line", line.contains("romquery"))
        assertFalse("镜像也必须脱敏：$line", line.contains("abcdef123456"))
    }

    @Test
    fun mirrorToLogcat_usesAndroidPriorities() {
        val seen = ArrayList<Pair<Int, String>>()
        AppLog.logcatSink = { priority, line -> seen.add(priority to line) }
        AppLog.setLevel(LogLevel.Verbose)
        AppLog.verbose("t", "v")
        AppLog.debug("t", "d")
        AppLog.info("t", "i")
        AppLog.warn("t", "w")
        AppLog.error("t", "e")
        assertEquals(listOf(2, 3, 4, 5, 6), seen.map { it.first })
        assertEquals(listOf("v", "d", "i", "w", "e"), seen.map { it.second.substringAfterLast(" ") })
    }

    @Test
    fun mirrorToLogcat_skipsLevelsDroppedByThreshold() {
        val seen = ArrayList<String>()
        AppLog.logcatSink = { _, line -> seen.add(line) }
        AppLog.setLevel(LogLevel.Info)
        AppLog.debug("t", "被级别过滤掉")
        AppLog.info("t", "保留")
        assertEquals(1, seen.size)
        assertTrue(seen.single().endsWith(" Info t 保留"))
    }

    @Test
    fun mirrorToLogcat_disablesItselfWhenAndroidLogIsUnavailable() {
        // 纯 JVM 单测里 android.util.Log 调用即抛：镜像必须自己关掉，绝不能把打日志带崩
        var calls = 0
        AppLog.logcatSink = { _, _ ->
            calls++
            throw IllegalStateException("Stub!")
        }
        AppLog.setLevel(LogLevel.Info)
        AppLog.info("t", "first")
        AppLog.info("t", "second")
        assertEquals("只该尝试一次，之后短路", 1, calls)
        assertEquals("日志本身照记", 2, AppLog.size)
    }

    @Test
    fun previewIsSingleLineRedactedAndTruncated() {
        // 先脱敏（200 个 X → <隐藏:200>）再截断：短文本不补省略号，这条故意写长
        val text = "line1\nline2\t" + "word ".repeat(20) + "X".repeat(200)
        val preview = AppLog.preview(text, 30)
        assertFalse("预览里不能有换行：$preview", preview.contains("\n"))
        assertTrue("超长要截断并补省略号：$preview", preview.endsWith("…"))
        assertEquals(31, preview.length)
    }

    @Test
    fun clearEmptiesButKeepsLevel() {
        AppLog.setLevel(LogLevel.Debug)
        AppLog.debug("t", "x")
        AppLog.clear()
        assertEquals(0, AppLog.size)
        assertEquals(LogLevel.Debug, AppLog.level)
    }

    @Test
    fun dumpJoinsEveryLineWithNewline() {
        AppLog.setLevel(LogLevel.Info)
        AppLog.info("a", "1")
        AppLog.info("b", "2")
        assertEquals(2, AppLog.dump().split("\n").size)
    }

    private companion object {
        val TIME_PREFIX = Regex("^\\d{2}:\\d{2}:\\d{2}\\.\\d{3} ")
    }
}
