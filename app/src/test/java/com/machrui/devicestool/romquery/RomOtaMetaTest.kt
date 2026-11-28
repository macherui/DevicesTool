package com.machrui.devicestool.romquery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.TimeZone

/**
 * ROM 包内元数据（SDK 版本 / 安全补丁 / 指纹 / 构建时间）的解析器测试。
 *
 * 全部是纯 JVM：ZIP 与 protobuf 都在测试里**手工构造**，不连网、不依赖真包。
 * 期望值来自真机实测（fuxi / OS3.0.310.0.WMCCNXM 的 metadata.pb）：
 * \`post-sdk-level=36\`、\`post-security-patch-level=2026-10-01\`、
 * \`post-timestamp=1792077963\`、\`post-build=Xiaomi/fuxi/fuxi:16/...\`。
 */
class RomOtaMetaTest {

    // —— 构造一个最小 STORED zip ——

    private fun ByteArrayOutputStream.le16(value: Int) {
        write(value and 0xFF)
        write((value ushr 8) and 0xFF)
    }

    private fun ByteArrayOutputStream.le32(value: Long) {
        write((value and 0xFF).toInt())
        write(((value ushr 8) and 0xFF).toInt())
        write(((value ushr 16) and 0xFF).toInt())
        write(((value ushr 24) and 0xFF).toInt())
    }

    private fun buildZip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        val central = ByteArrayOutputStream()
        entries.forEach { (name, data) ->
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            val localOffset = out.size().toLong()
            out.le32(0x04034b50)
            out.le16(20)
            out.le16(0)
            out.le16(0) // method = STORED
            out.le16(0)
            out.le16(0)
            out.le32(0)
            out.le32(data.size.toLong())
            out.le32(data.size.toLong())
            out.le16(nameBytes.size)
            out.le16(0)
            out.write(nameBytes)
            out.write(data)

            central.le32(0x02014b50)
            central.le16(20)
            central.le16(20)
            central.le16(0)
            central.le16(0)
            central.le16(0)
            central.le16(0)
            central.le32(0)
            central.le32(data.size.toLong())
            central.le32(data.size.toLong())
            central.le16(nameBytes.size)
            central.le16(0)
            central.le16(0)
            central.le16(0)
            central.le16(0)
            central.le32(0)
            central.le32(localOffset)
            central.write(nameBytes)
        }
        val directoryOffset = out.size().toLong()
        out.write(central.toByteArray())
        out.le32(0x06054b50)
        out.le16(0)
        out.le16(0)
        out.le16(entries.size)
        out.le16(entries.size)
        out.le32(central.size().toLong())
        out.le32(directoryOffset)
        out.le16(0)
        return out.toByteArray()
    }

    // —— 构造 metadata.pb ——

    private fun varint(value: Long): ByteArray {
        var v = value
        val out = ByteArrayOutputStream()
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write(v.toInt())
                break
            }
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        return out.toByteArray()
    }

    private fun pbString(field: Int, value: String): ByteArray {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        out.write((field shl 3) or 2)
        out.write(varint(bytes.size.toLong()))
        out.write(bytes)
        return out.toByteArray()
    }

    private fun pbVarint(field: Int, value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(field shl 3)
        out.write(varint(value))
        return out.toByteArray()
    }

    private fun buildMetadataPb(): ByteArray {
        val post = ByteArrayOutputStream()
        post.write(pbString(1, "fuxi"))
        post.write(pbString(2, "Xiaomi/fuxi/fuxi:16/BP2A.250605.031.A3/OS3.0.310.0.WMCCNXM:user/release-keys"))
        post.write(pbString(3, "OS3.0.310.0.WMCCNXM"))
        post.write(pbVarint(4, 1792077963L))
        post.write(pbString(5, "36"))
        post.write(pbString(6, "2026-10-01"))
        val postBytes = post.toByteArray()
        val out = ByteArrayOutputStream()
        // 前置条件（precondition, field 5）里只有 device，用来验证"只取 postcondition"
        val pre = ByteArrayOutputStream()
        pre.write(pbString(1, "old-device"))
        val preBytes = pre.toByteArray()
        out.write(5 shl 3 or 2)
        out.write(varint(preBytes.size.toLong()))
        out.write(preBytes)
        out.write((6 shl 3) or 2)
        out.write(varint(postBytes.size.toLong()))
        out.write(postBytes)
        return out.toByteArray()
    }

    // —— ZIP 定位 ——

    @Test
    fun locatesCentralDirectoryAndEntries() {
        val pb = buildMetadataPb()
        val text = ("post-device=fuxi\npost-sdk-level=36\n").toByteArray(Charsets.UTF_8)
        val zip = buildZip(
            listOf(
                RomOtaMetaParser.METADATA_TXT to text,
                RomOtaMetaParser.METADATA_PB to pb,
            ),
        )
        val range = RomOtaMetaParser.locateCentralDirectory(zip, zip.size.toLong())
        assertNotNull(range)
        assertTrue("中央目录 offset 非法", range!![0] > 0)
        assertTrue("中央目录 size 非法", range[1] > 0)
        val directory = zip.copyOfRange(range[0].toInt(), (range[0] + range[1]).toInt())
        val entries = RomOtaMetaParser.locateEntries(
            directory,
            setOf(RomOtaMetaParser.METADATA_PB, RomOtaMetaParser.METADATA_TXT),
        )
        assertEquals(2, entries.size)
        val pbEntry = entries.getValue(RomOtaMetaParser.METADATA_PB)
        assertEquals(0, pbEntry.method)
        assertEquals(pb.size.toLong(), pbEntry.uncompressedSize)

        // local header 里的数据起点必须能算出来，且正好是 metadata.pb 的内容
        val headerOffset = pbEntry.localHeaderOffset.toInt()
        val header = zip.copyOfRange(headerOffset, headerOffset + 256)
        val dataOffset = RomOtaMetaParser.localDataOffset(header)
        assertTrue(dataOffset > 0)
        val data = zip.copyOfRange(headerOffset + dataOffset, headerOffset + dataOffset + pb.size)
        assertTrue(data.contentEquals(pb))
    }

    @Test
    fun missingEocdReturnsNull() {
        assertNull(RomOtaMetaParser.locateCentralDirectory(ByteArray(64), 64L))
    }

    @Test
    fun nonLocalHeaderYieldsMinusOne() {
        assertEquals(-1, RomOtaMetaParser.localDataOffset(ByteArray(256)))
    }

    // —— metadata.pb ——

    @Test
    fun parsesMetadataPbIntoFourDisplayFields() {
        val meta = RomOtaMetaParser.parseMetadataPb(buildMetadataPb())
        assertNotNull(meta)
        requireNotNull(meta)
        assertEquals("36", meta.sdkLevel)
        assertEquals("2026-10-01", meta.securityPatchLevel)
        assertEquals(
            "Xiaomi/fuxi/fuxi:16/BP2A.250605.031.A3/OS3.0.310.0.WMCCNXM:user/release-keys",
            meta.fingerprint,
        )
        assertEquals("OS3.0.310.0.WMCCNXM", meta.buildIncremental)
        assertTrue(meta.buildTime.isNotEmpty())
    }

    @Test
    fun prefersOdmPartitionFingerprint() {
        val odm = ByteArrayOutputStream()
        odm.write(pbString(1, "odm"))
        odm.write(pbString(3, "Xiaomi/fuxi/fuxi:16/odm-fingerprint"))
        val odmBytes = odm.toByteArray()
        val post = ByteArrayOutputStream()
        post.write(pbString(2, "post-build-fingerprint"))
        post.write(pbString(5, "36"))
        post.write(7 shl 3 or 2)
        post.write(varint(odmBytes.size.toLong()))
        post.write(odmBytes)
        val postBytes = post.toByteArray()
        val out = ByteArrayOutputStream()
        out.write((6 shl 3) or 2)
        out.write(varint(postBytes.size.toLong()))
        out.write(postBytes)

        val meta = RomOtaMetaParser.parseMetadataPb(out.toByteArray())
        assertEquals("Xiaomi/fuxi/fuxi:16/odm-fingerprint", meta!!.fingerprint)
    }

    // —— metadata（纯文本兜底）——

    @Test
    fun parsesTextMetadata() {
        val text = """
            ota-type=AB
            post-device=fuxi
            post-build=Xiaomi/fuxi/fuxi:16/BP2A.250605.031.A3/OS3.0.310.0.WMCCNXM:user/release-keys
            post-build-incremental=OS3.0.310.0.WMCCNXM
            post-sdk-level=36
            post-security-patch-level=2026-10-01
            post-timestamp=1792077963
        """.trimIndent()
        val meta = RomOtaMetaParser.parseMetadataText(text)
        requireNotNull(meta)
        assertEquals("36", meta.sdkLevel)
        assertEquals("2026-10-01", meta.securityPatchLevel)
        assertEquals("OS3.0.310.0.WMCCNXM", meta.buildIncremental)
        assertTrue(meta.fingerprint.startsWith("Xiaomi/fuxi/fuxi:16/"))
    }

    @Test
    fun emptyTextMetadataReturnsNull() {
        assertNull(RomOtaMetaParser.parseMetadataText("ota-type=AB\n"))
    }

    // —— 构建时间 ——

    @Test
    fun buildTimeIsFormattedInGivenZone() {
        assertEquals(
            "2026/10/15 15:26:03",
            RomOtaMetaParser.formatEpochSeconds(1792077963L, TimeZone.getTimeZone("UTC")),
        )
        assertEquals("", RomOtaMetaParser.formatEpochSeconds(0L, TimeZone.getTimeZone("UTC")))
        assertEquals("", RomOtaMetaParser.formatEpochSeconds(-1L, TimeZone.getTimeZone("UTC")))
    }
}
