package com.machrui.devicestool.flash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.TimeZone
import java.util.zip.ZipFile

/**
 * 分区备份的纯 JVM 单元测试（不需要 Robolectric / 真机）。
 *
 * 覆盖的是「读 → 打包 → 落盘」里最容易出错、也最容易在真机上没法复现的那部分：
 *  - 流式打包的条目顺序与内容（假 InputStream 造 2 个分区）；
 *  - 每个条目的 MD5 只算 img 内容；
 *  - manifest.json 的字段齐全、README 里写了 md5 校验方法；
 *  - 文件名格式（本地时区）；
 *  - 进度回调：总量已知 → 确定进度；总量未知 → fraction 为 null（UI 用不定长）；
 *  - 取消后可清理（抛取消异常 + 半成品删除）；
 *  - 分区名合法性（会被拼进 shell 命令与设备路径）。
 */
class PartitionBackupTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun md5Of(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("MD5")
        return digest.digest(bytes).joinToString("") { String.format("%02x", it) }
    }

    private fun meta(): PartitionBackupArchive.ManifestMeta = PartitionBackupArchive.ManifestMeta(
        appVersion = "2.3",
        deviceCodename = "marble",
        deviceModel = "2211133C",
        androidVersion = "14",
        buildFingerprint = "xiaomi/marble/marble:14/UKQ1.230804.001/V816:user/release-keys",
        backupTimeIso = "2025-01-02T03:04:05+08:00",
        sdkInt = 34,
    )

    private fun source(name: String, payload: ByteArray, declaredSize: Long = payload.size.toLong()) =
        PartitionBackupArchive.Source(
            partition = name,
            devicePath = "/dev/block/by-name/" + name,
            sizeBytes = declaredSize,
            open = { ByteArrayInputStream(payload) as InputStream },
        )

    /** 两个分区 → zip 里 2 个 img + manifest + README，顺序固定。 */
    @Test
    fun archivesTwoPartitionsInOrder() {
        val boot = ByteArray(300_000) { (it % 251).toByte() }
        val dtbo = ByteArray(11) { (it + 1).toByte() }
        val file = File(temp.root, "backup.zip")
        val entries = file.outputStream().use { out ->
            PartitionBackupArchive.write(
                out = out,
                sources = listOf(source("boot", boot), source("dtbo", dtbo)),
                meta = meta(),
            )
        }

        assertEquals(listOf("boot", "dtbo"), entries.map { it.partition })
        assertEquals(listOf("boot.img", "dtbo.img"), entries.map { it.file })
        assertEquals(listOf(300_000L, 11L), entries.map { it.bytes })
        assertEquals(md5Of(boot), entries[0].md5)
        assertEquals(md5Of(dtbo), entries[1].md5)
        assertEquals("/dev/block/by-name/boot", entries[0].devicePath)

        ZipFile(file).use { zip ->
            val names = zip.entries().toList().map { it.name }
            assertEquals(
                listOf("boot.img", "dtbo.img", "manifest.json", "README.txt"),
                names,
            )
            val bootBytes = zip.getInputStream(zip.getEntry("boot.img")).use { it.readBytes() }
            assertTrue("boot.img 内容必须与源流一致", boot.contentEquals(bootBytes))
            val dtboBytes = zip.getInputStream(zip.getEntry("dtbo.img")).use { it.readBytes() }
            assertTrue(dtbo.contentEquals(dtboBytes))
        }
    }

    /** manifest.json 的字段齐全（设备代号 / 型号 / Android 版本 / 指纹 / 时间 / md5 / 来源路径 / 应用版本）。 */
    @Test
    fun manifestContainsEveryRequiredField() {
        val boot = ByteArray(1024) { 7 }
        val file = File(temp.root, "manifest.zip")
        file.outputStream().use { out ->
            PartitionBackupArchive.write(
                out = out,
                sources = listOf(source("boot", boot)),
                meta = meta(),
            )
        }
        val manifest = ZipFile(file).use { zip ->
            zip.getInputStream(zip.getEntry(PartitionBackupArchive.MANIFEST_NAME))
                .use { it.readBytes().toString(Charsets.UTF_8) }
        }
        val expectedMd5 = md5Of(boot)
        listOf(
            "\"schema\": 1",
            "\"name\": \"Devices Tool\"",
            "\"package\": \"com.machrui.devicestool\"",
            "\"version\": \"2.3\"",
            "\"codename\": \"marble\"",
            "\"model\": \"2211133C\"",
            "\"androidVersion\": \"14\"",
            "\"sdkInt\": 34",
            "\"buildFingerprint\": \"xiaomi/marble/marble:14/UKQ1.230804.001/V816:user/release-keys\"",
            "\"backupTime\": \"2025-01-02T03:04:05+08:00\"",
            "\"name\": \"boot\"",
            "\"file\": \"boot.img\"",
            "\"bytes\": 1024",
            "\"md5\": \"" + expectedMd5 + "\"",
            "\"source\": \"/dev/block/by-name/boot\"",
            "\"totalBytes\": 1024",
        ).forEach { fragment ->
            assertTrue("manifest 缺少字段：" + fragment, manifest.contains(fragment))
        }
    }

    /**
     * README 现在是**全中文**，并必须包含这几件事：
     * 原始镜像说明 / 写回方式 / 每个分区的块设备路径与 MD5 / 三种校验方法 / 备份时间与设备信息 / 警告。
     */
    @Test
    fun readmeIsChineseAndExplainsRawImageAndMd5() {
        val entries = listOf(
            PartitionBackupArchive.EntryMeta(
                partition = "boot",
                file = "boot.img",
                bytes = 4,
                md5 = "c0ffee00000000000000000000000000",
                devicePath = "/dev/block/by-name/boot",
            ),
            PartitionBackupArchive.EntryMeta(
                partition = "dtbo",
                file = "dtbo.img",
                bytes = 2,
                md5 = "deadbeef000000000000000000000000",
                devicePath = "/dev/block/by-name/dtbo",
            ),
        )
        val readme = PartitionBackupArchive.buildReadme(meta(), entries)

        // 1) 这是原始镜像 + 可以用「分区刷写/备份」页写回
        assertTrue("README 没说明这是原始镜像", readme.contains("原始镜像"))
        assertTrue("README 没指向「分区刷写/备份」页", readme.contains("分区刷写/备份"))
        // 2) 两种补充写回方式
        assertTrue(readme.contains("fastboot flash"))
        assertTrue(readme.contains("dd if="))
        // 3) 每个分区都要有文件名、块设备路径与 MD5
        for (entry in entries) {
            assertTrue("缺少文件名 " + entry.file, readme.contains(entry.file))
            assertTrue("缺少块设备路径 " + entry.devicePath, readme.contains(entry.devicePath))
            assertTrue("缺少 MD5 " + entry.md5, readme.contains(entry.md5))
        }
        // 4) 校验方法：md5sum / Termux / certutil -hashfile
        assertTrue(readme.contains("md5sum"))
        assertTrue(readme.contains("Termux"))
        assertTrue(readme.contains("certutil -hashfile"))
        // 5) 备份时间与设备信息
        assertTrue(readme.contains("2025-01-02T03:04:05+08:00"))
        assertTrue(readme.contains("marble"))
        assertTrue(readme.contains("2211133C"))
        // 6) 警告：写回错误分区可能开不了机
        assertTrue(readme.contains("警告"))
        assertTrue(readme.contains("无法开机"))
        assertTrue(readme.contains("manifest.json"))
        // 7) 旧的英文说明不能残留
        assertFalse("README 还留着英文原稿", readme.contains("raw partition backup"))
        assertFalse("README 还留着英文写回步骤", readme.contains("Partitions -> Flash"))
        assertFalse(readme.contains("Write an image back"))
    }

    /** 文件名：DevicesTool-backup-<yyyyMMdd-HHmmss>.zip，时间取给定时区。 */
    @Test
    fun fileNameUsesLocalTimeZoneFormat() {
        val zone = TimeZone.getTimeZone("Asia/Shanghai")
        // 2025-01-02 03:04:05 +08:00 == 2025-01-01 19:04:05 UTC
        val epochMs = 1735758245000L
        assertEquals(
            "DevicesTool-backup-20250102-030405.zip",
            PartitionBackupArchive.fileName(epochMs, zone),
        )
        // 同一时刻换成 UTC，文件名里的时间必须跟着时区走（不是写死 UTC）
        assertEquals(
            "DevicesTool-backup-20250101-190405.zip",
            PartitionBackupArchive.fileName(epochMs, TimeZone.getTimeZone("UTC")),
        )
        assertTrue(PartitionBackupArchive.fileName(epochMs, zone).endsWith(".zip"))
    }

    /** ISO 8601 备份时间带时区偏移。 */
    @Test
    fun iso8601HasOffset() {
        val zone = TimeZone.getTimeZone("Asia/Shanghai")
        assertEquals("2025-01-02T03:04:05+08:00", PartitionBackupArchive.iso8601(1735758245000L, zone))
        assertEquals(
            "2025-01-01T19:04:05+00:00",
            PartitionBackupArchive.iso8601(1735758245000L, TimeZone.getTimeZone("UTC")),
        )
    }

    /** 进度回调：总量已知 → 单调递增、最后恰好 100%，并且带当前分区名。 */
    @Test
    fun progressReportsDeterminateValues() {
        val boot = ByteArray(700_000) { 1 }
        val dtbo = ByteArray(5_000) { 2 }
        val events = mutableListOf<BackupProgress>()
        File(temp.root, "progress.zip").outputStream().use { out ->
            PartitionBackupArchive.write(
                out = out,
                sources = listOf(source("boot", boot), source("dtbo", dtbo)),
                meta = meta(),
                onProgress = { events += it },
            )
        }
        assertTrue("至少要回调多次", events.size > 3)
        assertEquals(705_000L, events.last().bytesRead)
        assertEquals(705_000L, events.last().totalBytes)
        assertEquals(1f, events.last().fraction)
        assertTrue("已读字节必须单调不减", events.zipWithNext().all { (a, b) -> b.bytesRead >= a.bytesRead })
        assertTrue("总量已知时 fraction 不能为 null", events.all { it.fraction != null })
        assertEquals(setOf("boot", "dtbo"), events.map { it.partition }.toSet())
        assertEquals(2, events.last().partitionCount)
        assertEquals(2, events.last().partitionIndex)
    }

    /** 进度回调：任一分区大小未知 → 总长未知 → fraction 为 null（UI 换成不定长）。 */
    @Test
    fun progressIsIndeterminateWhenTotalUnknown() {
        val events = mutableListOf<BackupProgress>()
        val payload = ByteArray(400_000) { 3 }
        File(temp.root, "unknown.zip").outputStream().use { out ->
            PartitionBackupArchive.write(
                out = out,
                // 声明的 size = 0：blockdev 与 /proc/partitions 都读不到时就是这种状态
                sources = listOf(source("super", payload, declaredSize = 0L)),
                meta = meta(),
                onProgress = { events += it },
            )
        }
        assertTrue(events.isNotEmpty())
        assertTrue(events.all { !it.hasKnownTotal })
        assertTrue(events.all { it.fraction == null })
        assertEquals(payload.size.toLong(), events.last().bytesRead)
    }

    /** 取消：写一半抛 BackupCancelledException，随后能把半成品删干净。 */
    @Test
    fun cancelThrowsAndPartialFileCanBeRemoved() {
        val payload = ByteArray(900_000) { 5 }
        val file = File(temp.root, "cancelled.zip")
        var chunks = 0
        val cancelled = try {
            file.outputStream().use { out ->
                PartitionBackupArchive.write(
                    out = out,
                    sources = listOf(source("boot", payload)),
                    meta = meta(),
                    isCancelled = {
                        chunks++
                        chunks > 2
                    },
                )
            }
            false
        } catch (e: BackupCancelledException) {
            true
        }
        assertTrue("取消必须抛 BackupCancelledException", cancelled)
        assertTrue("取消前的半成品应该已经写出一部分", file.length() > 0L)
        assertTrue("discardPartial 必须真的删掉半成品", PartitionBackupArchive.discardPartial(file))
        assertFalse(file.exists())
    }

    /** 分区名合法性：允许正常名字，拒绝路径穿越 / 绝对路径 / 空白。 */
    @Test
    fun partitionNameValidation() {
        listOf("boot", "dtbo", "init_boot", "vendor_boot", "super", "system_a", "modemst1", "vbmeta_system")
            .forEach { assertTrue(it + " 应该是合法分区名", PartitionBackupArchive.isValidPartitionName(it)) }
        listOf("", ".", "..", "../data", "a/b", "/dev/block/by-name/boot", "boot img", "boot\timg", "x".repeat(65))
            .forEach { assertFalse(it + " 应该是非法分区名", PartitionBackupArchive.isValidPartitionName(it)) }
    }

    /** /proc/partitions 退路：按 1024 字节块换算，同名取最大。 */
    @Test
    fun parsesProcPartitions() {
        val table = """
            major minor  #blocks  name

               1        0       8192 ram0
               8        0    1048576 sda
               8        1     524288 sda1
             259        0    4194304 nvme0n1
             259        1     131072 boot
             259        2     131072 boot
        """.trimIndent()
        assertEquals(131072L * 1024L, PartitionBackupArchive.parseProcPartitions(table, "boot"))
        assertEquals(4194304L * 1024L, PartitionBackupArchive.parseProcPartitions(table, "nvme0n1"))
        assertNull(PartitionBackupArchive.parseProcPartitions(table, "dtbo"))
    }

    /** 人类可读大小 / 速率（UI 的「已写入 / 速率」直接用它们）。 */
    @Test
    fun formatsBytesAndRate() {
        assertEquals("512 B", PartitionBackupArchive.formatBytes(512))
        assertEquals("1.0 KB", PartitionBackupArchive.formatBytes(1024))
        assertEquals("1.5 MB", PartitionBackupArchive.formatBytes(1024L * 1024 * 3 / 2))
        assertEquals("2.00 GB", PartitionBackupArchive.formatBytes(2L * 1024 * 1024 * 1024))
        assertEquals("—", PartitionBackupArchive.formatBytes(0))
        assertEquals("1.0 KB/s", PartitionBackupArchive.formatRate(1024))
        assertEquals("—", PartitionBackupArchive.formatRate(0))
    }

    /** 空选择必须被拒绝（UI 的按钮也会禁用，但核心也要兜）。 */
    @Test
    fun emptySelectionIsRejected() {
        val error = runCatching {
            File(temp.root, "empty.zip").outputStream().use { out ->
                PartitionBackupArchive.write(out = out, sources = emptyList(), meta = meta())
            }
        }.exceptionOrNull()
        assertTrue(error is BackupException)
        assertEquals(BackupFailure.NoPartitions, (error as BackupException).failure)
    }
}
