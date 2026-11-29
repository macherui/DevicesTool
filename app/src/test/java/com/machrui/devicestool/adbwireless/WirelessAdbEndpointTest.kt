package com.machrui.devicestool.adbwireless

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException

/** 地址 / 配对码 / 错误分类 / 脱敏（全部纯 JVM）。 */
class WirelessAdbEndpointTest {

    private fun errorOf(raw: String): WirelessAdbError? =
        WirelessAdbEndpoint.parse(raw).exceptionOrNull()?.let { WirelessAdbErrors.of(it) }

    @Test
    fun parsesPlainIpv4Address() {
        val endpoint = WirelessAdbEndpoint.parse("192.168.1.5:37123").getOrThrow()
        assertEquals("192.168.1.5", endpoint.host)
        assertEquals(37123, endpoint.port)
        assertEquals("192.168.1.5:37123", endpoint.authority)
    }

    @Test
    fun trimsSurroundingWhitespace() {
        val endpoint = WirelessAdbEndpoint.parse("  127.0.0.1:40001  ").getOrThrow()
        assertEquals(40001, endpoint.port)
    }

    @Test
    fun parsesBracketedIpv6Address() {
        val endpoint = WirelessAdbEndpoint.parse("[::1]:37000").getOrThrow()
        assertEquals("::1", endpoint.host)
        assertEquals(37000, endpoint.port)
        assertEquals("[::1]:37000", endpoint.authority)
    }

    @Test
    fun rejectsBareIpv6WithoutBrackets() {
        assertEquals(WirelessAdbError.AddressMalformed, errorOf("::1:37000"))
    }

    @Test
    fun rejectsEmptyAddress() {
        assertEquals(WirelessAdbError.AddressMissing, errorOf("   "))
    }

    @Test
    fun rejectsAddressWithoutPort() {
        assertEquals(WirelessAdbError.AddressMalformed, errorOf("192.168.1.5"))
        assertEquals(WirelessAdbError.AddressMalformed, errorOf("192.168.1.5:"))
    }

    @Test
    fun rejectsNonNumericPort() {
        assertEquals(WirelessAdbError.PortOutOfRange, errorOf("127.0.0.1:abcd"))
    }

    @Test
    fun rejectsPortOutOfRange() {
        assertEquals(WirelessAdbError.PortOutOfRange, errorOf("127.0.0.1:0"))
        assertEquals(WirelessAdbError.PortOutOfRange, errorOf("127.0.0.1:65536"))
    }

    @Test
    fun acceptsBoundaryPorts() {
        assertEquals(1, WirelessAdbEndpoint.parse("127.0.0.1:1").getOrThrow().port)
        assertEquals(65535, WirelessAdbEndpoint.parse("127.0.0.1:65535").getOrThrow().port)
    }

    @Test
    fun loopbackForcesTheLocalHost() {
        val endpoint = WirelessAdbEndpoint(host = "192.168.1.5", port = 37123)
        val local = endpoint.loopback()
        assertEquals(WirelessAdbEndpoint.LOOPBACK, local.host)
        assertEquals(37123, local.port)
    }

    @Test
    fun pairingCodeAcceptsSixDigits() {
        assertEquals("123456", WirelessAdbPairingCode.validate("123456").getOrThrow())
        assertEquals("000000", WirelessAdbPairingCode.validate(" 000000 ").getOrThrow())
    }

    @Test
    fun pairingCodeRejectsWrongLength() {
        assertEquals(
            WirelessAdbError.PairingCodeMalformed,
            WirelessAdbErrors.of(WirelessAdbPairingCode.validate("12345").exceptionOrNull()),
        )
        assertEquals(
            WirelessAdbError.PairingCodeMalformed,
            WirelessAdbErrors.of(WirelessAdbPairingCode.validate("1234567").exceptionOrNull()),
        )
    }

    @Test
    fun pairingCodeRejectsNonAsciiDigits() {
        // 全角数字：中文输入法很容易打出这个，送到 SPAKE2 会变成一个"看起来没错但必失败"的口令
        assertEquals(
            WirelessAdbError.PairingCodeMalformed,
            WirelessAdbErrors.of(WirelessAdbPairingCode.validate("１２３４５６").exceptionOrNull()),
        )
        assertEquals(
            WirelessAdbError.PairingCodeMalformed,
            WirelessAdbErrors.of(WirelessAdbPairingCode.validate("12a456").exceptionOrNull()),
        )
    }

    @Test
    fun classifyConnectExceptionAsPortUnreachable() {
        assertEquals(WirelessAdbError.PortUnreachable, WirelessAdbErrors.of(ConnectException("Connection refused")))
    }

    @Test
    fun classifySocketTimeout() {
        assertEquals(WirelessAdbError.Timeout, WirelessAdbErrors.of(SocketTimeoutException("timeout")))
    }

    @Test
    fun classifyTlsFailure() {
        assertEquals(WirelessAdbError.TlsFailed, WirelessAdbErrors.of(SSLHandshakeException("handshake")))
    }

    @Test
    fun classifyNativeLoadFailure() {
        assertEquals(WirelessAdbError.NativeUnavailable, WirelessAdbErrors.of(UnsatisfiedLinkError("dlopen failed")))
        assertEquals(
            WirelessAdbError.NativeUnavailable,
            WirelessAdbErrors.of(ExceptionInInitializerError(UnsatisfiedLinkError("dlopen failed"))),
        )
    }

    @Test
    fun classifyBySanitisedMessageKeywords() {
        assertEquals(WirelessAdbError.SelinuxDenied, WirelessAdbErrors.of(RuntimeException("avc: denied { read }")))
        assertEquals(WirelessAdbError.AuthRejected, WirelessAdbErrors.of(RuntimeException("device not authenticated")))
        assertEquals(WirelessAdbError.ConnectionLost, WirelessAdbErrors.of(RuntimeException("connection reset by peer")))
        assertEquals(WirelessAdbError.Unknown, WirelessAdbErrors.of(RuntimeException("something odd")))
        assertEquals(WirelessAdbError.Unknown, WirelessAdbErrors.of(null))
    }

    @Test
    fun alreadyClassifiedErrorIsPreserved() {
        val original = WirelessAdbException(WirelessAdbError.PairingCodeRejected, "nope")
        assertEquals(WirelessAdbError.PairingCodeRejected, WirelessAdbErrors.of(original))
    }

    @Test
    fun errorIdsAreStableAndUnique() {
        val ids = WirelessAdbError.entries.map { it.id }
        assertEquals(ids.size, ids.distinct().size)
        assertEquals(WirelessAdbError.Timeout, WirelessAdbError.fromId("timeout"))
        assertNull(WirelessAdbError.fromId("nope"))
    }

    @Test
    fun redactionRemovesThePairingCode() {
        val line = "pair 192.168.1.5:37123 code 123456 -> ok"
        val redacted = WirelessAdbRedaction.redact(line, "123456")
        assertFalse(redacted.contains("123456"))
        assertTrue(redacted.contains(WirelessAdbRedaction.MASK))
        // 地址不是 secret，保留（否则日志失去可诊断性）
        assertTrue(redacted.contains("37123"))
    }

    @Test
    fun redactionIgnoresBlankSecrets() {
        val line = "nothing secret here"
        assertEquals(line, WirelessAdbRedaction.redact(line, null, "  ", ""))
    }

    @Test
    fun redactPairingCodeLikeMasksSixDigitRunsOnly() {
        assertEquals("port " + WirelessAdbRedaction.MASK, WirelessAdbRedaction.redactPairingCodeLike("port 123456"))
        // 7 位数字不是配对码形态，不该被打码
        assertEquals("port 1234567", WirelessAdbRedaction.redactPairingCodeLike("port 1234567"))
        // 5 位同理
        assertEquals("port 12345", WirelessAdbRedaction.redactPairingCodeLike("port 12345"))
    }

    @Test
    fun redactPairingLineCombinesBothLayers() {
        val line = "code=123456 retry with 654321"
        val redacted = WirelessAdbRedaction.redactPairingLine(line, "123456")
        assertFalse(redacted.contains("123456"))
        assertFalse(redacted.contains("654321"))
    }
}
