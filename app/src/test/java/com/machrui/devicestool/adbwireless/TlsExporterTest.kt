package com.machrui.devicestool.adbwireless

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.ConnectException
import java.net.SocketException
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * exporter 的**多路径探测**（纯 JVM，不需要真机 / 真 TLS）。
 *
 * 用可注入的假 [ExporterPath] 覆盖这四件事：
 *  1. 顺序：第一条成功就不再碰后面的（不浪费 adbd 的配对端口）；
 *  2. 兜底：前面的路径失败（API 被删 / 网络不通）不影响后面的路径；
 *  3. 分类：**全部**是网络失败时保留原分类（端口不通 / TLS 失败），
 *     只有出现「拿到了 API 但导出失败」才归到 [WirelessAdbError.TlsExporterUnavailable]；
 *  4. 文案：错误里必须列出尝试过的每条「类#方法(签名)」，不能只说"不可用"。
 */
class TlsExporterTest {

    private fun dummySocket(): SSLSocket =
        (SSLContext.getDefault().socketFactory as SSLSocketFactory).createSocket() as SSLSocket

    private fun session(pathId: String, size: Int = TlsExporter.KEY_SIZE) =
        ExportedTlsSession(dummySocket(), ByteArray(size) { it.toByte() }, pathId)

    /** 记录调用顺序的假路径。 */
    private class FakePath(
        override val id: String,
        private val behaviour: () -> ExportedTlsSession,
    ) : ExporterPath {
        var calls = 0
        override fun run(): ExportedTlsSession {
            calls++
            return behaviour()
        }
    }

    // ———— 常量 ————

    /** adb 的 exporter 标签是 "adb-label\0"（末尾那个 NUL 不能少）。 */
    @Test
    fun labelIsAdbLabelWithTrailingNul() {
        assertEquals("adb-label" + 0.toChar(), TlsExporter.LABEL)
        // "adb-label" 9 个字符 + 末尾 NUL = 10
        assertEquals(10, TlsExporter.LABEL.length)
        assertEquals(0.toChar(), TlsExporter.LABEL.last())
    }

    /** AOSP 的 kExportedKeySize = 64：派生口令必须正好 64 字节。 */
    @Test
    fun keySizeIs64() {
        assertEquals(64, TlsExporter.KEY_SIZE)
    }

    // ———— 顺序 / 兜底 ————

    /** 第一条就成功：后面的路径一次都不该被调用。 */
    @Test
    fun firstPathWinsAndLaterPathsAreNeverTouched() {
        val first = FakePath("A#ok") { session("A#ok") }
        val second = FakePath("B#never") { session("B#never") }
        val outcome = ExporterProbe.firstSuccessful(listOf(first, second)) {}
        assertEquals("A#ok", outcome.session.pathId)
        assertEquals(1, first.calls)
        assertEquals(0, second.calls)
        assertEquals(1, outcome.attempts.size)
    }

    /** 第一条「API 被删」→ 第二条成功：返回值来自第二条，尝试记录里两条都在。 */
    @Test
    fun fallsBackWhenEarlierPathIsUnavailable() {
        val first = FakePath("pkg.First#exportKeyingMaterial(SSLSocket,String,byte[],int)") {
            throw ExporterUnavailableException("NoSuchMethodError")
        }
        val second = FakePath("org.conscrypt.Conscrypt#exportKeyingMaterial(SSLSocket,String,byte[],int)") {
            session("conscrypt")
        }
        val logs = mutableListOf<String>()
        val outcome = ExporterProbe.firstSuccessful(listOf(first, second)) { logs += it }
        assertEquals("conscrypt", outcome.session.pathId)
        assertEquals(2, outcome.attempts.size)
        assertTrue(outcome.attempts[0].unavailable)
        assertFalse(outcome.attempts[1].unavailable)
        // 失败那条必须进日志（真机排查全靠它）
        assertTrue(logs.any { it.contains("pkg.First#exportKeyingMaterial") })
        assertTrue(logs.any { it.contains("路径命中") })
    }

    /** 网络层失败同样要落到下一条（端口可能只是这一条路径的 SSLContext 建不起来）。 */
    @Test
    fun fallsBackWhenEarlierPathFailsOnTransport() {
        val first = FakePath("A#transport") { throw SocketException("connection reset") }
        val second = FakePath("B#ok") { session("B#ok") }
        val outcome = ExporterProbe.firstSuccessful(listOf(first, second)) {}
        assertEquals("B#ok", outcome.session.pathId)
        assertEquals(2, outcome.attempts.size)
        assertFalse("网络失败不算 API 缺失", outcome.attempts[0].unavailable)
    }

    // ———— 分类 ————

    /** 出现过「API 拿不到 / 导出失败」→ 结论是 exporter 不可用，错误里带全部尝试记录。 */
    @Test
    fun unavailableWhenAtLeastOnePathResolvedOrFailedTheApi() {
        val paths = listOf(
            FakePath("A#sock") { throw ExporterUnavailableException("NoSuchMethodError: exportKeyingMaterial") },
            FakePath("B#engine") { throw ExporterUnavailableException("NoSuchMethodError: exportKeyingMaterial") },
        )
        try {
            ExporterProbe.firstSuccessful(paths) {}
            fail("应当抛 WirelessAdbException")
        } catch (e: WirelessAdbException) {
            assertEquals(WirelessAdbError.TlsExporterUnavailable, e.error)
            val message = e.message.orEmpty()
            assertTrue("要有尝试条数：" + message, message.contains("尝试了 2 条路径"))
            assertTrue("要列出第一条的类#方法：" + message, message.contains("A#sock"))
            assertTrue("要列出第二条的类#方法：" + message, message.contains("B#engine"))
            assertTrue("要带失败原因：" + message, message.contains("NoSuchMethodError"))
        }
    }

    /** 全是网络失败 → **保留原分类**（端口不通），不能误报成 exporter 不可用。 */
    @Test
    fun allTransportFailuresKeepTheirOriginalClassification() {
        val paths = listOf(
            FakePath("A") { throw ConnectException("ECONNREFUSED") },
            FakePath("B") { throw ConnectException("ECONNREFUSED") },
        )
        try {
            ExporterProbe.firstSuccessful(paths) {}
            fail("应当抛出网络异常")
        } catch (e: Throwable) {
            assertFalse("不能包装成 WirelessAdbException", e is WirelessAdbException)
            assertEquals(WirelessAdbError.PortUnreachable, WirelessAdbErrors.of(e))
        }
    }

    /** 「签名在、但不适用（SSLEngine）」只记跳过，不算失败。 */
    @Test
    fun notApplicablePathIsSkippedNotFailed() {
        val engine = FakePath("C#engine") { throw ExporterNotApplicableException("需要 SSLEngine") }
        val ok = FakePath("D#ok") { session("D#ok") }
        val logs = mutableListOf<String>()
        val outcome = ExporterProbe.firstSuccessful(listOf(engine, ok)) { logs += it }
        assertEquals("D#ok", outcome.session.pathId)
        assertTrue(outcome.attempts[0].skipped)
        assertFalse(outcome.attempts[0].unavailable)
        assertTrue(logs.any { it.contains("跳过") })
    }

    /** 路径清单为空：直接报 exporter 不可用（配置错误的兜底）。 */
    @Test
    fun emptyPathListIsExporterUnavailable() {
        try {
            ExporterProbe.firstSuccessful(emptyList()) {}
            fail("应当抛 WirelessAdbException")
        } catch (e: WirelessAdbException) {
            assertEquals(WirelessAdbError.TlsExporterUnavailable, e.error)
            assertNotNull(e.message)
        }
    }

    // ———— 日志 ————

    /** 每条失败路径都记一行日志（含路径 id 与原因）。 */
    @Test
    fun everyFailedPathIsLogged() {
        val logs = mutableListOf<String>()
        val paths = listOf(
            FakePath("A#one") { throw ExporterUnavailableException("boom-1") },
            FakePath("B#two") { throw ExporterUnavailableException("boom-2") },
            FakePath("C#ok") { session("C#ok") },
        )
        ExporterProbe.firstSuccessful(paths) { logs += it }
        assertTrue(logs.any { it.contains("A#one") && it.contains("boom-1") })
        assertTrue(logs.any { it.contains("B#two") && it.contains("boom-2") })
        assertTrue(logs.any { it.contains("C#ok") })
    }

    /** 成功也要记一行（真机日志要能看出走的是哪条路径）。 */
    @Test
    fun successfulPathIsLogged() {
        val logs = mutableListOf<String>()
        ExporterProbe.firstSuccessful(listOf(FakePath("X#ok") { session("X#ok") })) { logs += it }
        assertTrue(logs.any { it.contains("X#ok") })
    }

    // ———— 生产路径清单 ————

    private fun productionPaths(): List<ExporterPath> {
        val key = WirelessAdbKey(MemoryAdbKeyStore())
        return TlsExporter.paths("127.0.0.1", 37123, key)
    }

    /** 第一条必须是独立 conscrypt（真机上平台 API 已经不可靠）。 */
    @Test
    fun productionPathsStartWithStandaloneConscrypt() {
        val paths = productionPaths()
        assertTrue(paths.isNotEmpty())
        assertTrue(paths[0].id.startsWith("org.conscrypt.Conscrypt#exportKeyingMaterial"))
        assertTrue("要标明用的是独立 conscrypt：" + paths[0].id, paths[0].id.contains("独立 conscrypt"))
    }

    /** 平台隐藏 API 的直调与反射都还在（第二 / 第三优先级）。 */
    @Test
    fun productionPathsStillContainPlatformDirectAndReflection() {
        val ids = productionPaths().map { it.id }
        assertTrue(ids.any { it.startsWith("com.android.org.conscrypt.Conscrypt#exportKeyingMaterial(SSLSocket") && it.contains("直调") })
        assertTrue(ids.any { it.contains("[反射]") })
    }

    /** SSLEngine 签名只做探测，也要在清单里（真机日志能看出签名是否存在）。 */
    @Test
    fun productionPathsContainEngineSignatureProbe() {
        val ids = productionPaths().map { it.id }
        assertTrue(ids.any { it.contains("SSLEngine") })
    }

    /** 宽松扫描是最后一条兜底。 */
    @Test
    fun productionPathsEndWithLenientScan() {
        val paths = productionPaths()
        assertTrue(paths.last().id.contains("宽松签名扫描"))
    }

    /** 尝试记录按顺序累计（失败在前、成功在后）。 */
    @Test
    fun attemptsAreRecordedInOrder() {
        val paths = listOf(
            FakePath("1") { throw ExporterUnavailableException("no") },
            FakePath("2") { throw ExporterUnavailableException("no") },
            FakePath("3") { session("3") },
        )
        val outcome = ExporterProbe.firstSuccessful(paths) {}
        assertEquals(listOf("1", "2", "3"), outcome.attempts.map { it.id })
    }

    /** 失败文案本身也是可读的（formatFailure 直接被 firstSuccessful 用）。 */
    @Test
    fun failureMessageListsEveryLine() {
        val message = ExporterProbe.formatFailure(
            listOf(
                ExporterProbe.Attempt("A#m", "NoClassDefFoundError", unavailable = true),
                ExporterProbe.Attempt("B#m", "NoSuchMethodError", unavailable = true),
            ),
        )
        assertTrue(message.contains("1) A#m"))
        assertTrue(message.contains("2) B#m"))
        assertTrue(message.contains("NoSuchMethodError"))
    }
}
