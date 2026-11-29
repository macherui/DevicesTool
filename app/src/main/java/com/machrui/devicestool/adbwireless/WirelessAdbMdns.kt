package com.machrui.devicestool.adbwireless

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * 无线调试端口的 mDNS 自动发现（_adb-tls-pairing._tcp / _adb-tls-connect._tcp）。
 *
 * ## 为什么需要它
 *
 * Android 11+ 的无线调试端口是**随机**的，且配对端口只在「使用配对码配对设备」弹窗
 * 打开期间存在。让用户抄那个端口当然可行（Shizuku 也是两条路都给：对话框手填 + mDNS），
 * 但自动发现体验好得多。
 *
 * ## 只认本机
 *
 * 解析出来的服务地址必须落在本机网卡地址上，且端口在本机**未被监听**
 * （能被 bind 说明本地没有进程在听，即"这是别人家的 adbd"）——
 * 与 Shizuku 的 AdbMdns 判据一致，避免把局域网里同事手机的 adbd 端口填进来。
 */
@RequiresApi(Build.VERSION_CODES.R)
class WirelessAdbMdns(
    context: Context,
    /** 服务类型：[TLS_PAIRING] 或 [TLS_CONNECT]。 */
    private val serviceType: String,
    /** 发现回调（主线程）：端口；-1 表示服务消失。 */
    private val onPort: (Int) -> Unit,
) {

    private val nsdManager: NsdManager? = context.getSystemService(NsdManager::class.java)

    private var registered = false
    private var running = false
    private var serviceName: String? = null

    private val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) {
            registered = true
        }

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            registered = false
        }

        override fun onDiscoveryStopped(serviceType: String) {
            registered = false
        }

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
            registered = false
        }

        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            runCatching { nsdManager?.resolveService(serviceInfo, resolveListener) }
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            if (serviceInfo.serviceName == serviceName) onPort(-1)
        }
    }

    private val resolveListener = object : NsdManager.ResolveListener {
        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit

        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
            if (!running) return
            val host = serviceInfo.host ?: return
            if (!isLocalAddress(host.hostAddress)) return
            if (!isPortFree(serviceInfo.port)) return
            serviceName = serviceInfo.serviceName
            onPort(serviceInfo.port)
        }
    }

    /** 开始发现。 */
    fun start() {
        if (running) return
        running = true
        if (!registered) {
            runCatching {
                nsdManager?.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            }
        }
    }

    /** 停止发现。 */
    fun stop() {
        if (!running) return
        running = false
        if (registered) runCatching { nsdManager?.stopServiceDiscovery(discoveryListener) }
    }

    private fun isLocalAddress(address: String?): Boolean {
        if (address.isNullOrBlank()) return false
        return runCatching {
            java.net.NetworkInterface.getNetworkInterfaces().toList()
                .flatMap { it.inetAddresses.toList() }
                .any { it.hostAddress == address }
        }.getOrDefault(false)
    }

    /** 端口能 bind 说明本机没人听 → 不是我们自己的 adbd。 */
    private fun isPortFree(port: Int): Boolean = try {
        ServerSocket().use {
            it.bind(InetSocketAddress(WirelessAdbEndpoint.LOOPBACK, port), 1)
        }
        true
    } catch (e: IOException) {
        false
    }

    companion object {

        /** 配对服务。 */
        const val TLS_PAIRING: String = "_adb-tls-pairing._tcp"

        /** 连接服务。 */
        const val TLS_CONNECT: String = "_adb-tls-connect._tcp"
    }
}
