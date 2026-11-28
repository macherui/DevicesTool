package com.mahcrui.devicestool.flash

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager

/**
 * 纯 Kotlin 的 fastboot 协议客户端（USB bulk transfer，Android 官方 fastboot 协议）。
 *
 * C-to-C 线刷架构：本机（工具机，USB Host）经 OTG/C-to-C 线连接目标机（bootloader 模式），
 * 通过 [UsbManager] 打开目标设备的 fastboot 接口，直接与 bootloader 通信——
 * 不依赖 adb / fastboot 二进制，也不需要 PC。
 *
 * 协议要点（source.android.com fastboot）：
 *  - 命令：ASCII 文本经 bulk-OUT 发送（如 `getvar:product`、`download:00080000`、`flash:boot`）
 *  - 响应（bulk-IN，前 4 字节为状态码）：
 *      INFO…  进度/日志（可多条，继续读）
 *      OKAY…  成功
 *      FAIL…  失败（文本为原因）
 *      DATA<hex> 设备确认接收 `<hex>` 字节数据（download 命令）
 */
class UsbFastbootClient(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val bulkIn: UsbEndpoint,
    private val bulkOut: UsbEndpoint,
) {
    /** 单次 bulk 传输分块大小。 */
    private val chunkSize = 64 * 1024

    /** 读响应（自动吞掉 INFO 行）。 */
    private fun readStatus(timeoutMs: Int): Pair<String, String> {
        val buf = ByteArray(256)
        while (true) {
            val n = connection.bulkTransfer(bulkIn, buf, buf.size, timeoutMs)
            if (n < 4) throw FastbootException("读取设备响应超时或失败")
            val status = String(buf, 0, 4, Charsets.US_ASCII)
            val payload = String(buf, 4, n - 4, Charsets.US_ASCII)
            when (status) {
                "INFO" -> continue
                "OKAY" -> return "OKAY" to payload
                "FAIL" -> throw FastbootException(payload.ifBlank { "设备返回失败" })
                "DATA" -> return "DATA" to payload
                else -> throw FastbootException("未知响应: $status$payload")
            }
        }
    }

    /** 发送命令并等待最终状态。 */
    private fun command(cmd: String, timeoutMs: Int = CMD_TIMEOUT): String {
        val bytes = (cmd + "\u0000").toByteArray(Charsets.US_ASCII)
        val written = connection.bulkTransfer(bulkOut, bytes, bytes.size, CMD_TIMEOUT)
        if (written < 0) throw FastbootException("命令发送失败: $cmd")
        val (status, payload) = readStatus(timeoutMs)
        if (status == "FAIL") throw FastbootException(payload)
        return payload
    }

    /** 读取变量（getvar）。 */
    fun getVar(name: String, timeoutMs: Int = CMD_TIMEOUT): String =
        runCatching { command("getvar:$name", timeoutMs) }.getOrElse { "" }

    /**
     * 流式下载镜像（download:<hex>）→ 刷写（flash:<partition>）。
     *
     * @param input 镜像输入流（从 ContentResolver 打开）
     * @param size 镜像总字节数
     * @param partition 目标分区名
     * @param onProgress (written, total) 进度回调
     */
    fun flashFromStream(input: java.io.InputStream, size: Long, partition: String, onProgress: (Long, Long) -> Unit = { _, _ -> }) {
        // 1) 下载数据
        val sizeHex = java.lang.Long.toHexString(size).padStart(8, '0')
        command("download:$sizeHex", CMD_TIMEOUT)
        // 2) 流式发送原始数据（64KB 分块，避免大镜像撑爆内存）
        var written = 0L
        val buf = ByteArray(chunkSize)
        while (written < size) {
            val toRead = minOf(chunkSize.toLong(), size - written).toInt()
            var offset = 0
            while (offset < toRead) {
                val n = input.read(buf, offset, toRead - offset)
                if (n < 0) throw FastbootException("镜像数据提前结束")
                offset += n
            }
            val sent = connection.bulkTransfer(bulkOut, buf, toRead, FLASH_TIMEOUT)
            if (sent != toRead) throw FastbootException("数据传输中断（$written/$size）")
            written += toRead
            onProgress(written, size)
        }
        readStatus(FLASH_TIMEOUT)
        // 3) 刷写
        command("flash:$partition", FLASH_TIMEOUT)
    }

    /** 擦除分区。 */
    fun erase(partition: String) = command("erase:$partition", FLASH_TIMEOUT)

    /** 重启目标设备；[reason] 可为空（正常重启）或 bootloader。 */
    fun rebootTarget(reason: String = "") =
        if (reason.isBlank()) command("reboot", CMD_TIMEOUT) else command("reboot:$reason", CMD_TIMEOUT)

    fun close() {
        try {
            connection.releaseInterface(usbInterface)
        } catch (_: Exception) {
        }
        try {
            connection.close()
        } catch (_: Exception) {
        }
    }

    class FastbootException(message: String) : Exception(message)

    companion object {
        private const val CMD_TIMEOUT = 5_000
        private const val FLASH_TIMEOUT = 120_000

        /** fastboot 接口特征：class 0xFF (vendor) / subclass 0x42 / protocol 0x03。 */
        fun isFastbootDevice(device: UsbDevice): Boolean = findFastbootInterface(device) != null

        fun findFastbootInterface(device: UsbDevice): UsbInterface? {
            for (i in 0 until device.interfaceCount) {
                val itf = device.getInterface(i)
                if (itf.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC &&
                    itf.interfaceSubclass == 0x42 &&
                    itf.interfaceProtocol == 0x03 &&
                    itf.endpointCount >= 2
                ) {
                    return itf
                }
            }
            return null
        }

        /** 打开目标设备的 fastboot 客户端。 */
        fun open(manager: UsbManager, device: UsbDevice): UsbFastbootClient? {
            val itf = findFastbootInterface(device) ?: return null
            val connection = manager.openDevice(device) ?: return null
            return runCatching {
                connection.claimInterface(itf, true)
                var bulkIn: UsbEndpoint? = null
                var bulkOut: UsbEndpoint? = null
                for (i in 0 until itf.endpointCount) {
                    val ep = itf.getEndpoint(i)
                    when (ep.direction) {
                        UsbConstants.USB_DIR_IN -> bulkIn = ep
                        UsbConstants.USB_DIR_OUT -> bulkOut = ep
                    }
                }
                if (bulkIn == null || bulkOut == null) {
                    connection.close()
                    return null
                }
                UsbFastbootClient(connection, itf, bulkIn, bulkOut)
            }.getOrElse {
                runCatching { connection.close() }
                null
            }
        }
    }
}
