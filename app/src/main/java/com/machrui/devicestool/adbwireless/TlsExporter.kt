package com.machrui.devicestool.adbwireless

import javax.net.ssl.SSLSocket

/**
 * 从 TLS 会话里导出密钥材料（RFC 5705 exporter）。
 *
 * ## 为什么必须用隐藏 API
 *
 * adb 的配对口令是 `配对码 ‖ exporter("adb-label\0", 64 字节)`：exporter 把配对
 * 绑在**这次 TLS 会话**上，所以中间人拿不到口令。问题在于 Java 标准库没有导出
 * exporter 的 API（`SSLSession` 只提供 cipher / protocol）。Android 11 起，
 * 平台 conscrypt 提供了 `com.android.org.conscrypt.Conscrypt#exportKeyingMaterial` ——
 * 这也是 Shizuku 要求 Android 11+ 的真正原因（`AdbPairingClient` 里同一行调用）。
 *
 * ## 为什么是"直调"而不是反射
 *
 * 反射调用隐藏 API 在 targetSdk ≥ 28 上会被 non-SDK 拦截（NoSuchMethodException）。
 * 但对隐藏 API 的**直接字节码引用**不做拦截（只记一条 warning），这正是
 * `dev.rikka.hidden:stub` 这类 compileOnly 桩能工作的原因。
 * 本项目用 `app/libs/conscrypt-stub.jar`（compileOnly，不进 APK）提供编译期的
 * `com.android.org.conscrypt.Conscrypt`，运行时解析到系统实现。
 *
 * 代价与风险（写进 SECURITY.md）：
 *  - 这不是公开 API，未来 Android 版本可能改签名或删除；删了就会抛
 *    [WirelessAdbError.TlsExporterUnavailable]，本功能会在配对前就明确失败，
 *    不会静默降级；
 *  - 不会把密钥材料写进任何日志（只在内存里拼成 SPAKE2 口令）。
 */
internal object TlsExporter {

    /** adb 的 exporter 标签（AOSP `kExportedKeyLabel` = "adb-label\0"）。 */
    val LABEL: String = "adb-label" + 0.toChar()

    /** 导出的字节数（AOSP `kExportedKeySize` = 64）。 */
    const val KEY_SIZE: Int = 64

    /**
     * 导出 64 字节密钥材料。
     *
     * @throws WirelessAdbException 导出不可用（隐藏 API 不存在 / 被拦）
     */
    fun export(socket: SSLSocket): ByteArray {
        try {
            return com.android.org.conscrypt.Conscrypt.exportKeyingMaterial(
                socket,
                LABEL,
                null,
                KEY_SIZE,
            )
        } catch (t: Throwable) {
            throw WirelessAdbException(
                if (t is NoSuchMethodError || t is NoClassDefFoundError) {
                    WirelessAdbError.TlsExporterUnavailable
                } else {
                    WirelessAdbError.TlsFailed
                },
                "TLS exporter 不可用：" + (t.message ?: t.javaClass.simpleName),
                t,
            )
        }
    }
}
