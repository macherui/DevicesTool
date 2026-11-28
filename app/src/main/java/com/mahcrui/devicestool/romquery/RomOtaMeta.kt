package com.mahcrui.devicestool.romquery

import com.mahcrui.devicestool.logging.AppLog
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * OTA 包元数据：**SDK 版本 / 安全补丁 / 指纹 / 构建时间**。
 *
 * 这四个字段不在 miotaV3 的响应里——它们只存在于 ROM 整包内的
 * `META-INF/com/android/metadata.pb`（protobuf）或 `META-INF/com/android/metadata`
 * （`key=value` 纯文本）这两个 ZIP 条目中。本文件按 Updater-KMP 的做法把它们取出来：
 *
 *  1. `HEAD` + `Range: bytes=0-0` 问出包的总长度（`Content-Range: bytes 0-0/7059879504`）；
 *  2. `Range` 读文件尾部 4 KiB → 找 ZIP 的 EOCD（必要时走 ZIP64）→ 中央目录的 offset/size；
 *  3. `Range` 只读中央目录那几百字节 → 找到那两个条目的 local header offset；
 *  4. `Range` 读 256 字节 local header → 算出数据起点 → 读条目本身（metadata.pb 实测 **1457 字节**）；
 *  5. protobuf（或纯文本）解析出 postcondition 里的四个字段。
 *
 * 真机实测（fuxi / OS3.0.310.0.WMCCNXM，7.06 GB 整包）：全程 **4 次 Range 请求、约 6.4 KB**，
 * 不需要下载整包，也不会占用存储。官方两条直链（ultimateota / superota）与 bigota 现在都回
 * 403，只有 CDN 线路（cdnorg / bkt-sgp）能用，所以 [RomOtaMetaFetcher] 会按顺序试完
 * 结果卡片里的四条链接。
 */
data class RomOtaMeta(
    /** `post-sdk-level`，如 `36`。 */
    val sdkLevel: String = "",
    /** `post-security-patch-level`，如 `2026-10-01`。 */
    val securityPatchLevel: String = "",
    /** 指纹：优先 `odm` 分区的 build，其次 postcondition 的 build（完整 build fingerprint）。 */
    val fingerprint: String = "",
    /** `post-timestamp` 换算成本地时间，如 `2026/10/15 20:46:03`。 */
    val buildTime: String = "",
    /** `post-build-incremental`（= 版本号）。 */
    val buildIncremental: String = "",
) {
    /** 四个展示字段全空 ⇒ 视为没拿到。 */
    val isEmpty: Boolean
        get() = sdkLevel.isEmpty() &&
            securityPatchLevel.isEmpty() &&
            fingerprint.isEmpty() &&
            buildTime.isEmpty()
}

/**
 * 元数据的加载状态：结果卡片必须**说得出**现在是「加载中 / 成功 / 失败（原因）」，
 * 不允许出现空白行让用户以为是数据没了。
 */
sealed interface RomOtaMetaState {

    /** 还没开始（例如这条条目本来就没有可下载链接）。 */
    data object Idle : RomOtaMetaState

    /** 正在做 Range 请求。 */
    data object Loading : RomOtaMetaState

    /** 拿到了。 */
    data class Ready(val meta: RomOtaMeta) : RomOtaMetaState

    /** 没拿到，[reason] 是给用户看的一句话原因（HTTP 状态 / 不支持 Range / 包里没有元数据）。 */
    data class Unavailable(val reason: String) : RomOtaMetaState
}

/**
 * ZIP 尾部 + protobuf 的**纯字节层**解析：不做任何网络 / Android 调用。
 *
 * 纯 JVM 单测（`RomOtaMetaTest`）用构造出来的 ZIP 字节直接钉住每一步，
 * 不需要真包也不需要真机。
 */
internal object RomOtaMetaParser {

    const val METADATA_PB = "META-INF/com/android/metadata.pb"
    const val METADATA_TXT = "META-INF/com/android/metadata"

    /** 中央目录里我们关心的一个条目。 */
    data class ZipEntryRef(
        val name: String,
        val localHeaderOffset: Long,
        val compressedSize: Long,
        val uncompressedSize: Long,
        val method: Int,
    )

    private const val CENSIG = 0x02014b50L
    private const val LOCSIG = 0x04034b50L
    private const val ENDSIG = 0x06054b50L
    private const val ZIP64_ENDSIG = 0x06064b50L
    private const val ZIP64_LOCSIG = 0x07064b50L
    private const val ENDHDR = 22
    private const val ZIP64_LOCHDR = 20
    private const val ZIP64_MAGICVAL = 0xFFFFFFFFL

    // ———— ZIP 结构 ————

    /**
     * 在文件末尾那一段 [tail] 里找 EOCD，返回 `[中央目录 offset, 中央目录 size]`。
     *
     * [fileLength] 是整包长度，只用来把 ZIP64 记录的文件内偏移换算成 [tail] 内的下标。
     * 找不到（不是 ZIP / 尾部被截断）返回 null。
     */
    fun locateCentralDirectory(tail: ByteArray, fileLength: Long): LongArray? {
        if (tail.size < ENDHDR) return null
        var position = tail.size - ENDHDR
        while (position >= 0) {
            if (u32(tail, position) == ENDSIG) {
                var size = u32(tail, position + 12)
                var offset = u32(tail, position + 16)
                if (offset == ZIP64_MAGICVAL || size == ZIP64_MAGICVAL) {
                    val locator = position - ZIP64_LOCHDR
                    if (locator >= 0 && u32(tail, locator) == ZIP64_LOCSIG) {
                        val recordOffset = u64(tail, locator + 8)
                        val distance = fileLength - recordOffset
                        if (distance in 0..tail.size.toLong()) {
                            val inBuffer = tail.size - distance.toInt()
                            if (inBuffer >= 0 && inBuffer + 56 <= tail.size &&
                                u32(tail, inBuffer) == ZIP64_ENDSIG
                            ) {
                                size = u64(tail, inBuffer + 40)
                                offset = u64(tail, inBuffer + 48)
                            }
                        }
                    }
                }
                if (offset < 0 || size <= 0) return null
                return longArrayOf(offset, size)
            }
            position--
        }
        return null
    }

    /** 在中央目录 [centralDirectory] 里按名字找条目（找不到的名字不会出现在返回值里）。 */
    fun locateEntries(centralDirectory: ByteArray, names: Set<String>): Map<String, ZipEntryRef> {
        val found = HashMap<String, ZipEntryRef>(names.size)
        var position = 0
        while (position + 46 <= centralDirectory.size) {
            if (u32(centralDirectory, position) != CENSIG) break
            val method = u16(centralDirectory, position + 10)
            var compressedSize = u32(centralDirectory, position + 20)
            var uncompressedSize = u32(centralDirectory, position + 24)
            val nameLength = u16(centralDirectory, position + 28)
            val extraLength = u16(centralDirectory, position + 30)
            val commentLength = u16(centralDirectory, position + 32)
            var localHeaderOffset = u32(centralDirectory, position + 42)

            val nameStart = position + 46
            if (nameStart + nameLength > centralDirectory.size) break
            val name = String(centralDirectory, nameStart, nameLength, Charsets.UTF_8)
            if (name in names) {
                // 被 0xFFFFFFFF 打满的字段，真值在 ZIP64 extra（0x0001）里，按固定顺序排列。
                val extraStart = nameStart + nameLength
                val extraEnd = minOf(extraStart + extraLength, centralDirectory.size)
                if (uncompressedSize == ZIP64_MAGICVAL ||
                    compressedSize == ZIP64_MAGICVAL ||
                    localHeaderOffset == ZIP64_MAGICVAL
                ) {
                    var extraPosition = extraStart
                    while (extraPosition + 4 <= extraEnd) {
                        val id = u16(centralDirectory, extraPosition)
                        val size = u16(centralDirectory, extraPosition + 2)
                        val dataStart = extraPosition + 4
                        if (dataStart + size > extraEnd) break
                        if (id == 0x0001) {
                            var fieldPosition = dataStart
                            if (uncompressedSize == ZIP64_MAGICVAL && fieldPosition + 8 <= dataStart + size) {
                                uncompressedSize = u64(centralDirectory, fieldPosition)
                                fieldPosition += 8
                            }
                            if (compressedSize == ZIP64_MAGICVAL && fieldPosition + 8 <= dataStart + size) {
                                compressedSize = u64(centralDirectory, fieldPosition)
                                fieldPosition += 8
                            }
                            if (localHeaderOffset == ZIP64_MAGICVAL && fieldPosition + 8 <= dataStart + size) {
                                localHeaderOffset = u64(centralDirectory, fieldPosition)
                            }
                            break
                        }
                        extraPosition = dataStart + size
                    }
                }
                found[name] = ZipEntryRef(
                    name = name,
                    localHeaderOffset = localHeaderOffset,
                    compressedSize = compressedSize,
                    uncompressedSize = uncompressedSize,
                    method = method,
                )
                if (found.size == names.size) break
            }
            position = nameStart + nameLength + extraLength + commentLength
        }
        return found
    }

    /**
     * local file header 里「数据段」相对 header 起点的偏移；不是 local header 时返回 -1。
     *
     * 中央目录里的 `filename` / `extra` 长度与 local header 里的**不一定相同**，
     * 所以必须读一次 local header 自己算，不能按中央目录的长度硬套。
     */
    fun localDataOffset(localHeader: ByteArray): Int {
        if (localHeader.size < 30) return -1
        if (u32(localHeader, 0) != LOCSIG) return -1
        return 30 + u16(localHeader, 26) + u16(localHeader, 28)
    }

    // ———— metadata.pb（protobuf）————

    /**
     * 解析 `META-INF/com/android/metadata.pb`。
     *
     * 只认需要的字段：顶层 6 = postcondition，其 1=device、2=build、3=build_incremental、
     * 4=timestamp、5=sdk_level、6=security_patch_level、7=partition_state。
     * 其它字段（以及整个 pre 条件）一律跳过——未知字段按 wire type 跳过即可，schema 变了也不会崩。
     */
    fun parseMetadataPb(bytes: ByteArray): RomOtaMeta? {
        var sdkLevel = ""
        var securityPatchLevel = ""
        var fingerprint = ""
        var buildIncremental = ""
        var timestamp = 0L
        var odmBuild = ""
        var postBuild = ""

        scanProto(bytes, 0, bytes.size) { field, wire, _, dataStart, dataEnd ->
            if (field == 6 && wire == 2) {
                scanProto(bytes, dataStart, dataEnd) { innerField, innerWire, number, start, end ->
                    when {
                        // 1 = device（设备代号列表），2 = build（完整 build fingerprint）。
                        // 指纹只能取 2：真机 dump 里 1 是 "fuxi"、2 才是
                        // "Xiaomi/fuxi/fuxi:16/BP2A.../OS3.0.310.0.WMCCNXM:user/release-keys"。
                        innerField == 2 && innerWire == 2 -> {
                            if (postBuild.isEmpty()) postBuild = String(bytes, start, end - start, Charsets.UTF_8)
                        }
                        innerField == 3 && innerWire == 2 ->
                            buildIncremental = String(bytes, start, end - start, Charsets.UTF_8)
                        innerField == 4 && innerWire == 0 -> timestamp = number
                        innerField == 5 && innerWire == 2 ->
                            sdkLevel = String(bytes, start, end - start, Charsets.UTF_8)
                        innerField == 6 && innerWire == 2 ->
                            securityPatchLevel = String(bytes, start, end - start, Charsets.UTF_8)
                        innerField == 7 && innerWire == 2 -> {
                            var partitionName = ""
                            var partitionBuild = ""
                            scanProto(bytes, start, end) { partitionField, partitionWire, _, pStart, pEnd ->
                                if (partitionWire == 2) {
                                    when (partitionField) {
                                        1 -> partitionName =
                                            String(bytes, pStart, pEnd - pStart, Charsets.UTF_8)
                                        3 -> if (partitionBuild.isEmpty()) {
                                            partitionBuild =
                                                String(bytes, pStart, pEnd - pStart, Charsets.UTF_8)
                                        }
                                    }
                                }
                                true
                            }
                            if (partitionName == "odm" && partitionBuild.isNotEmpty()) {
                                odmBuild = partitionBuild
                            }
                        }
                    }
                    true
                }
            }
            true
        }

        fingerprint = odmBuild.ifEmpty { postBuild }
        val meta = RomOtaMeta(
            sdkLevel = sdkLevel,
            securityPatchLevel = securityPatchLevel,
            fingerprint = fingerprint,
            buildTime = formatEpochSeconds(timestamp),
            buildIncremental = buildIncremental,
        )
        return if (meta.isEmpty) null else meta
    }

    /** 解析 `META-INF/com/android/metadata`（`key=value` 纯文本，老包 / 兜底路径）。 */
    fun parseMetadataText(text: String): RomOtaMeta? {
        val map = HashMap<String, String>()
        text.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
            val index = trimmed.indexOf('=')
            if (index > 0) map[trimmed.substring(0, index)] = trimmed.substring(index + 1)
        }
        val meta = RomOtaMeta(
            sdkLevel = map["post-sdk-level"].orEmpty(),
            securityPatchLevel = map["post-security-patch-level"].orEmpty(),
            fingerprint = map["post-build"].orEmpty(),
            buildTime = formatEpochSeconds(map["post-timestamp"]?.toLongOrNull() ?: 0L),
            buildIncremental = map["post-build-incremental"].orEmpty(),
        )
        return if (meta.isEmpty) null else meta
    }

    /**
     * 秒级时间戳 → `2026/10/15 20:46:03`（本机时区）。
     *
     * 不用 `java.time`：minSdk 24，没开 desugaring 时 `java.time` 在 6.x 上会 NoClassDefFound。
     * [zone] 只给单测用（钉住 UTC 结果）。
     */
    fun formatEpochSeconds(seconds: Long, zone: TimeZone = TimeZone.getDefault()): String {
        if (seconds <= 0L) return ""
        val calendar = Calendar.getInstance(zone)
        calendar.timeInMillis = seconds * 1000L
        return String.format(
            Locale.US,
            "%04d/%02d/%02d %02d:%02d:%02d",
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH) + 1,
            calendar.get(Calendar.DAY_OF_MONTH),
            calendar.get(Calendar.HOUR_OF_DAY),
            calendar.get(Calendar.MINUTE),
            calendar.get(Calendar.SECOND),
        )
    }

    // ———— protobuf wire format 走查 ————

    /**
     * 走一遍 protobuf 二进制；[visit] 返回 false 就停。
     *
     * 未知字段 / 截断的数据直接结束遍历（不抛异常）：schema 演进时最坏也只是少几个字段。
     */
    private fun scanProto(
        buffer: ByteArray,
        start: Int,
        end: Int,
        visit: (field: Int, wire: Int, number: Long, dataStart: Int, dataEnd: Int) -> Boolean,
    ) {
        var position = start
        while (position < end) {
            val key = readVarint(buffer, position, end) ?: return
            position = key.second
            val field = (key.first ushr 3).toInt()
            val wire = (key.first and 7L).toInt()
            var number = 0L
            var dataStart = 0
            var dataEnd = 0
            when (wire) {
                0 -> {
                    val value = readVarint(buffer, position, end) ?: return
                    number = value.first
                    position = value.second
                }
                1 -> {
                    if (position + 8 > end) return
                    position += 8
                }
                2 -> {
                    val length = readVarint(buffer, position, end) ?: return
                    position = length.second
                    if (length.first < 0 || position + length.first > end) return
                    dataStart = position
                    dataEnd = position + length.first.toInt()
                    position = dataEnd
                }
                5 -> {
                    if (position + 4 > end) return
                    position += 4
                }
                else -> return
            }
            if (!visit(field, wire, number, dataStart, dataEnd)) return
        }
    }

    private fun readVarint(buffer: ByteArray, start: Int, end: Int): Pair<Long, Int>? {
        var value = 0L
        var shift = 0
        var position = start
        while (position < end) {
            val byte = buffer[position++].toInt() and 0xFF
            value = value or ((byte and 0x7F).toLong() shl shift)
            if (byte and 0x80 == 0) return value to position
            shift += 7
            if (shift > 63) return null
        }
        return null
    }

    private fun u16(buffer: ByteArray, position: Int): Int =
        (buffer[position].toInt() and 0xFF) or ((buffer[position + 1].toInt() and 0xFF) shl 8)

    private fun u32(buffer: ByteArray, position: Int): Long =
        (buffer[position].toLong() and 0xFF) or
            ((buffer[position + 1].toLong() and 0xFF) shl 8) or
            ((buffer[position + 2].toLong() and 0xFF) shl 16) or
            ((buffer[position + 3].toLong() and 0xFF) shl 24)

    private fun u64(buffer: ByteArray, position: Int): Long =
        u32(buffer, position) or (u32(buffer, position + 4) shl 32)
}

/**
 * 真正的取数：对结果卡片里的四条下载链接依次做 HTTP Range 读，直到某一条给出元数据。
 *
 * 每条链接只读「尾部 4 KiB + 中央目录 + local header + 元数据条目」，**不下载整包**。
 * 失败原因逐条带出来（`HTTP 403` / `不支持 Range` / `包里没有 metadata`），
 * UI 直接把原因显示在卡片上——不允许静默留空。
 */
internal object RomOtaMetaFetcher {

    private const val TAG = "romquery"
    private const val END_BYTES = 4096
    private const val LOCAL_HEADER_BYTES = 256
    private const val CONNECT_TIMEOUT = 12_000
    private const val READ_TIMEOUT = 20_000

    private const val USER_AGENT =
        "Dalvik/2.1.0 (Linux; U; Android 16; 2509FPN0BC Build/BP2A.250605.031.A3)"

    /** 一次取数的内部失败：message 就是给用户看的原因。 */
    private class FetchFailure(message: String) : Exception(message)

    /**
     * 依次试 [candidates]，返回第一个成功的结果。
     *
     * @return [RomOtaMetaState.Ready] 或 [RomOtaMetaState.Unavailable]（全部失败时带上逐条原因）。
     */
    fun fetch(candidates: List<String>): RomOtaMetaState {
        val urls = candidates.filter { it.isNotBlank() }
        if (urls.isEmpty()) return RomOtaMetaState.Unavailable("没有可用的下载链接")
        val reasons = ArrayList<String>(urls.size)
        for (url in urls) {
            try {
                val meta = fetchOne(url)
                AppLog.info(
                    TAG,
                    "OTA 元数据成功 host=" + hostOf(url) +
                        " sdk=" + meta.sdkLevel +
                        " patch=" + meta.securityPatchLevel +
                        " build=" + meta.buildTime,
                )
                return RomOtaMetaState.Ready(meta)
            } catch (t: Throwable) {
                val reason = t.message ?: t.javaClass.simpleName
                reasons.add(hostOf(url) + ": " + reason)
                AppLog.warn(TAG, "OTA 元数据失败 host=" + hostOf(url) + " 原因=" + reason)
            }
        }
        return RomOtaMetaState.Unavailable(reasons.joinToString("；"))
    }

    private fun fetchOne(url: String): RomOtaMeta {
        val length = fileLength(url) ?: throw FetchFailure("拿不到文件长度")
        if (length <= 0L) throw FetchFailure("文件长度为 0")

        val tailSize = minOf(length, END_BYTES.toLong()).toInt()
        val tail = readRange(url, length - tailSize, tailSize)
            ?: throw FetchFailure("读不到文件尾部")

        val centralDirectory = RomOtaMetaParser.locateCentralDirectory(tail, length)
            ?: throw FetchFailure("不是 ZIP 或尾部被截断")
        val directoryOffset = centralDirectory[0]
        val directorySize = centralDirectory[1]
        if (directorySize > Int.MAX_VALUE) throw FetchFailure("中央目录过大")

        val directory = readRange(url, directoryOffset, directorySize.toInt())
            ?: throw FetchFailure("读不到中央目录")
        val entries = RomOtaMetaParser.locateEntries(
            directory,
            setOf(RomOtaMetaParser.METADATA_PB, RomOtaMetaParser.METADATA_TXT),
        )

        val pb = entries[RomOtaMetaParser.METADATA_PB]
        if (pb != null && pb.method == 0) {
            val bytes = readEntry(url, pb, length)
            if (bytes != null) {
                RomOtaMetaParser.parseMetadataPb(bytes)?.let { return it }
            }
        }
        val text = entries[RomOtaMetaParser.METADATA_TXT]
        if (text != null && text.method == 0) {
            val bytes = readEntry(url, text, length)
            if (bytes != null) {
                val parsed = RomOtaMetaParser.parseMetadataText(String(bytes, Charsets.UTF_8))
                if (parsed != null) return parsed
            }
        }
        throw FetchFailure("包里没有 metadata（或不是 STORED 存储）")
    }

    /** 读一个条目的内容：先读 local header 算出数据起点，再读 uncompressedSize 字节。 */
    private fun readEntry(url: String, entry: RomOtaMetaParser.ZipEntryRef, fileLength: Long): ByteArray? {
        val headerOffset = entry.localHeaderOffset
        if (headerOffset !in 0..<fileLength) return null
        val headerSize = minOf(fileLength - headerOffset, LOCAL_HEADER_BYTES.toLong()).toInt()
        if (headerSize < 30) return null
        val header = readRange(url, headerOffset, headerSize) ?: return null
        val internal = RomOtaMetaParser.localDataOffset(header)
        if (internal < 0) return null
        val dataOffset = headerOffset + internal
        val size = entry.uncompressedSize
        if (size <= 0L || size > Int.MAX_VALUE) return null
        if (dataOffset + size > fileLength) return null
        return readRange(url, dataOffset, size.toInt())
    }

    /** 总长度：优先 `Content-Range: bytes 0-0/N`，其次 `Content-Length`。 */
    private fun fileLength(url: String): Long? {
        val connection = open(url)
        return try {
            connection.requestMethod = "HEAD"
            connection.setRequestProperty("Range", "bytes=0-0")
            val code = connection.responseCode
            if (code !in 200..299) throw FetchFailure("HTTP " + code)
            val contentRange = connection.getHeaderField("Content-Range")
            val fromRange = contentRange?.substringAfterLast('/')?.toLongOrNull()
            if (fromRange != null && fromRange > 0) return fromRange
            connection.getHeaderField("Content-Length")?.toLongOrNull()?.takeIf { it > 0 }
        } finally {
            connection.disconnect()
        }
    }

    /** 读一段字节；服务端不支持 Range（回 200 或长度不符）时返回 null。 */
    private fun readRange(url: String, start: Long, size: Int): ByteArray? {
        if (size <= 0) return null
        val connection = open(url)
        return try {
            connection.setRequestProperty("Range", "bytes=" + start + "-" + (start + size - 1))
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_PARTIAL && !(code == 200 && start == 0L)) {
                throw FetchFailure("HTTP " + code)
            }
            val bytes = connection.inputStream.use { it.readBytes() }
            when {
                bytes.size < size -> null
                bytes.size == size -> bytes
                else -> bytes.copyOf(size)
            }
        } catch (e: IOException) {
            throw FetchFailure(e.message ?: "网络异常")
        } finally {
            connection.disconnect()
        }
    }

    private fun open(url: String): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT
        connection.readTimeout = READ_TIMEOUT
        connection.setRequestProperty("User-Agent", USER_AGENT)
        return connection
    }

    /** 只取主机名做日志 / 失败原因的前缀，别把带签名的整条链接打出来。 */
    private fun hostOf(url: String): String {
        val withoutScheme = url.substringAfter("://", url)
        return withoutScheme.substringBefore('/')
    }
}
