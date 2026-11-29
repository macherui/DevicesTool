package com.machrui.devicestool.adbwireless

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assert.assertThrows

/** ADB 线协议 / shell v2 分包 / 命令串构造（全部纯 JVM）。 */
class WirelessAdbProtocolTest {

    @Test
    fun headerRoundTrip() {
        val frame = AdbFrame.of(AdbProtocol.A_CNXN, AdbProtocol.A_VERSION, AdbProtocol.A_MAXDATA, "host::x".toByteArray())
        val encoded = frame.encode()
        // "host::x" 是 7 字节
        assertEquals(AdbProtocol.HEADER_LENGTH + 7, encoded.size)
        val header = AdbMessageHeader.decode(encoded)
        assertEquals(AdbProtocol.A_CNXN, header.command)
        assertEquals(AdbProtocol.A_VERSION, header.arg0)
        assertEquals(AdbProtocol.A_MAXDATA, header.arg1)
        assertEquals(7, header.dataLength)
        assertTrue(header.validate())
        assertEquals("A_CNXN", header.commandName())
    }

    @Test
    fun magicIsTheBitwiseInverseOfCommand() {
        val frame = AdbFrame.of(AdbProtocol.A_OPEN, 1, 0, ByteArray(0))
        assertEquals(AdbProtocol.A_OPEN xor -0x1, frame.header.magic)
        assertTrue(frame.header.validate())
    }

    @Test
    fun corruptedMagicIsRejected() {
        val header = AdbMessageHeader(
            command = AdbProtocol.A_OPEN,
            arg0 = 1,
            arg1 = 0,
            dataLength = 0,
            dataChecksum = 0,
            magic = 0,
        )
        assertFalse(header.validate())
    }

    @Test
    fun checksumIsAnUnsignedByteSumNotCrc32() {
        // AOSP 的 data_crc32 实际是逐字节求和：0x01 + 0xFF = 256
        assertEquals(256, AdbProtocol.checksum(byteArrayOf(1, -1)))
        assertEquals(0, AdbProtocol.checksum(null))
        assertEquals(0, AdbProtocol.checksum(ByteArray(0)))
    }

    @Test
    fun stringPayloadsCarryATrailingNul() {
        val frame = AdbFrame.ofString(AdbProtocol.A_OPEN, 1, 0, "shell:id")
        assertEquals("shell:id".length + 1, frame.data.size)
        assertEquals(0.toByte(), frame.data.last())
        assertEquals("shell:id", AdbFrame.text(frame))
    }

    @Test
    fun textStripsEveryTrailingNul() {
        val frame = AdbFrame.of(AdbProtocol.A_CNXN, 0, 0, byteArrayOf(65, 0, 0))
        assertEquals("A", AdbFrame.text(frame))
    }

    @Test
    fun connectionBannerIsHostStyle() {
        assertEquals("host::localhost", AdbServiceStrings.connectBanner())
    }

    @Test
    fun shellServicePrefersV2WhenAdvertised() {
        assertEquals("shell,v2,raw:id", AdbServiceStrings.shell(setOf("shell_v2", "cmd"), "id"))
        assertEquals("shell:id", AdbServiceStrings.shell(setOf("cmd"), "id"))
        assertEquals("shell:id", AdbServiceStrings.shell(emptySet(), "id"))
    }

    @Test
    fun featuresAreParsedFromTheDeviceBanner() {
        val banner = "device::ro.product.name=lemonade;ro.product.model=LE2100;features=cmd,shell_v2,ls_v2"
        val features = AdbServiceStrings.parseFeatures(banner)
        assertEquals(setOf("cmd", "shell_v2", "ls_v2"), features)
    }

    @Test
    fun featuresAreEmptyWhenAbsent() {
        assertTrue(AdbServiceStrings.parseFeatures("device::ro.product.name=x").isEmpty())
    }

    @Test
    fun shellV2HeaderRoundTrip() {
        val header = ShellV2Packet.header(ShellV2Packet.ID_STDOUT, 1234)
        assertEquals(5, header.size)
        val (id, length) = ShellV2Packet.parseHeader(header)
        assertEquals(ShellV2Packet.ID_STDOUT, id)
        assertEquals(1234, length)
    }

    @Test
    fun shellV2ExitCodeIsASingleByte() {
        assertEquals(0, ShellV2Packet.exitCode(byteArrayOf(0)))
        assertEquals(127, ShellV2Packet.exitCode(byteArrayOf(127)))
        assertEquals(255, ShellV2Packet.exitCode(byteArrayOf(-1)))
        assertEquals(-1, ShellV2Packet.exitCode(ByteArray(0)))
    }

    @Test
    fun shellV2PacketNames() {
        assertEquals("STDIN", ShellV2Packet.name(ShellV2Packet.ID_STDIN))
        assertEquals("STDOUT", ShellV2Packet.name(ShellV2Packet.ID_STDOUT))
        assertEquals("STDERR", ShellV2Packet.name(ShellV2Packet.ID_STDERR))
        assertEquals("EXIT", ShellV2Packet.name(ShellV2Packet.ID_EXIT))
        assertEquals("WINDOW_SIZE", ShellV2Packet.name(ShellV2Packet.ID_WINDOW_SIZE))
    }

    @Test
    fun shellV2RejectsShortHeader() {
        assertThrows(IllegalArgumentException::class.java) {
            ShellV2Packet.parseHeader(byteArrayOf(1, 2))
        }
    }

    @Test
    fun shellV2RejectsNegativeLength() {
        val bad = byteArrayOf(1, -1, -1, -1, -1)
        assertThrows(WirelessAdbException::class.java) {
            ShellV2Packet.parseHeader(bad)
        }
    }

    // ———— 命令串构造 ————

    @Test
    fun quotesOnlyWhenNecessary() {
        assertEquals("id", WirelessAdbCommandLine.shQuote("id"))
        assertEquals("/data/local/tmp/x", WirelessAdbCommandLine.shQuote("/data/local/tmp/x"))
        assertEquals("--profile=/a/b", WirelessAdbCommandLine.shQuote("--profile=/a/b"))
        assertEquals("''", WirelessAdbCommandLine.shQuote(""))
        assertEquals("'a b'", WirelessAdbCommandLine.shQuote("a b"))
        // 字符串里的 $ 要写成拼接，否则 Kotlin 会当成模板插值
        assertEquals("'a" + "$" + "b'", WirelessAdbCommandLine.shQuote("a" + "$" + "b"))
    }

    @Test
    fun singleQuoteInsideArgumentIsEscapedPosixStyle() {
        // a'b → 'a'"'"'b'（单引号里不能出现单引号：关引号 + 双引号包一个单引号 + 重开）
        assertEquals("'a'\"'\"'b'", WirelessAdbCommandLine.shQuote("a'b"))
    }

    @Test
    fun commandLinePutsEnvironmentBeforeTheProgram() {
        val line = WirelessAdbCommandLine.line(
            argv = listOf("/data/local/tmp/exp", "--profile=/data/local/tmp/p.json"),
            env = linkedMapOf("KSU_WORKDIR" to "/data/local/tmp/w"),
            workDir = "/data/local/tmp/d",
        )
        assertEquals(
            "cd -- /data/local/tmp/d && KSU_WORKDIR=/data/local/tmp/w /data/local/tmp/exp --profile=/data/local/tmp/p.json",
            line,
        )
    }

    @Test
    fun commandLineWithoutWorkDirOrEnv() {
        assertEquals("id", WirelessAdbCommandLine.line(listOf("id")))
    }

    @Test
    fun writeAndSizeHelpersQuoteTheirPath() {
        assertEquals("cat > '/data/local/tmp/a b'", WirelessAdbCommandLine.writeFile("/data/local/tmp/a b"))
        assertEquals("wc -c < /data/local/tmp/x", WirelessAdbCommandLine.fileSize("/data/local/tmp/x"))
    }

    @Test
    fun commandLineWithSpacesKeepsArgumentIntegrity() {
        val line = WirelessAdbCommandLine.line(listOf("sh", "-c", "echo hi"), workDir = "/sdcard/a b")
        assertEquals("cd -- '/sdcard/a b' && sh -c 'echo hi'", line)
    }

    @Test
    fun frameEncodingIsStableAcrossRepeatedCalls() {
        val first = AdbFrame.of(AdbProtocol.A_WRTE, 3, 4, byteArrayOf(9, 8, 7)).encode()
        val second = AdbFrame.of(AdbProtocol.A_WRTE, 3, 4, byteArrayOf(9, 8, 7)).encode()
        assertArrayEquals(first, second)
    }

    @Test
    fun emptyFrameHasNoDataAndZeroChecksum() {
        val frame = AdbFrame.of(AdbProtocol.A_OKAY, 1, 2, null)
        assertEquals(0, frame.header.dataLength)
        assertEquals(0, frame.header.dataChecksum)
        assertEquals(0, AdbFrame.text(frame).length)
    }
}
