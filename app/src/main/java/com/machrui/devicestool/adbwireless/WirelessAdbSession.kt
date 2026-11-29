package com.machrui.devicestool.adbwireless

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 无线调试会话（页面唯一的状态来源）。
 *
 * ## 安全约定（与需求逐条对应）
 *
 *  - **配对码不落盘**：只作为参数传进 [WirelessAdbPairingClient]，用完即随对象丢弃；
 *    进日志前一律过 [WirelessAdbRedaction]；
 *  - **连接信息只在内存**：host / port 只活在 [state] 里，不写 SharedPreferences；
 *  - **只有本机回环**：实际拨号地址永远是 127.0.0.1（[WirelessAdbEndpoint.loopback]），
 *    不向局域网 / 外网发任何数据；
 *  - **adb 私钥例外**：它必须持久化（否则每次都要重新配对），且用 AndroidKeyStore
 *    加密后落盘（见 [WirelessAdbKey] / SECURITY.md）。
 *
 * ## 线程模型
 *
 * 所有网络与 native 调用都在 [Dispatchers.IO]；[mutex] 保证不会同时开两条 adb 连接
 * （adbd 对同一句柄的多路复用会互相干扰）。
 */
class WirelessAdbSession(private val context: Context) {

    private val mutex = Mutex()

    private val _state = MutableStateFlow<WirelessAdbState>(WirelessAdbState.NotPaired)

    /** 当前状态（Compose 用 collectAsState 订阅）。 */
    val state: StateFlow<WirelessAdbState> = _state.asStateFlow()

    /** 逐行日志出口（页面接到日志卡；默认丢进 Logcat）。 */
    var logSink: ((String) -> Unit)? = null

    private var client: WirelessAdbShellClient? = null

    init {
        instance = this
    }

    private fun emit(event: WirelessAdbEvent) {
        _state.value = WirelessAdbMachine.next(_state.value, event)
    }

    private fun log(text: String) {
        val line = WirelessAdbRedaction.redactPairingLine(text)
        Log.i(TAG, line)
        logSink?.invoke(line)
    }

    /**
     * 配对。
     *
     * @param address 用户填的「IP:端口」（配对端口）
     * @param code 6 位配对码
     * @return 配对后的状态（成功是 [WirelessAdbState.Paired]，失败是 ...Failed）
     */
    @RequiresApi(Build.VERSION_CODES.R)
    suspend fun pair(address: String, code: String): WirelessAdbState = mutex.withLock {
        val endpoint = WirelessAdbEndpoint.parse(address).getOrElse { error ->
            emit(WirelessAdbEvent.PairFailed(WirelessAdbErrors.of(error), error.message.orEmpty()))
            return _state.value
        }
        val pairingCode = WirelessAdbPairingCode.validate(code).getOrElse { error ->
            emit(WirelessAdbEvent.PairFailed(WirelessAdbErrors.of(error), error.message.orEmpty()))
            return _state.value
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            emit(WirelessAdbEvent.PairFailed(WirelessAdbError.UnsupportedAndroid, "Android 11 起才有无线调试"))
            return _state.value
        }
        emit(WirelessAdbEvent.StartPairing)
        log("开始配对：" + endpoint.authority + "（配对码已脱敏）")
        val result = runCatching {
            val key = WirelessAdbIdentity.get(context)
            // 配对端口也只连回环：本应用与 adbd 在同一台设备上
            withContext(Dispatchers.IO) {
                WirelessAdbPairingClient(
                    host = WirelessAdbEndpoint.LOOPBACK,
                    port = endpoint.port,
                    pairingCode = pairingCode,
                    key = key,
                    log = ::log,
                ).pair()
            }
        }
        result.onSuccess {
            emit(WirelessAdbEvent.PairSucceeded(endpoint))
            log("配对成功。下一步：在「无线调试」主页面看连接端口，填进来点「连接」")
        }.onFailure {
            val error = asWirelessError(it)
            emit(WirelessAdbEvent.PairFailed(error.error, error.message.orEmpty()))
            log("配对失败：" + error.error.id + " · " + (error.message ?: ""))
        }
        _state.value
    }

    /**
     * 连接（并验证执行身份）。
     *
     * @param address 用户填的「IP:端口」（连接端口，不是配对端口）
     */
    @RequiresApi(Build.VERSION_CODES.R)
    suspend fun connect(address: String): WirelessAdbState = mutex.withLock {
        val endpoint = WirelessAdbEndpoint.parse(address).getOrElse { error ->
            emit(WirelessAdbEvent.ConnectFailed(WirelessAdbErrors.of(error), error.message.orEmpty()))
            return _state.value
        }
        emit(WirelessAdbEvent.StartConnecting)
        log("开始连接：" + endpoint.authority)
        closeClient()
        val result = runCatching {
            val key = WirelessAdbIdentity.get(context)
            withContext(Dispatchers.IO) {
                val shell = WirelessAdbShellClient(
                    host = WirelessAdbEndpoint.LOOPBACK,
                    port = endpoint.port,
                    key = key,
                    log = ::log,
                )
                shell.connect()
                val idOut = shell.exec("id").stdout
                shell to idOut
            }
        }
        result.onSuccess { (shell, idOut) ->
            val identity = WirelessAdbVerification.identityLine(idOut)
            if (!WirelessAdbVerification.isShellIdentity(idOut)) {
                runCatching { shell.close() }
                emit(
                    WirelessAdbEvent.ConnectFailed(
                        WirelessAdbError.ShellUnavailable,
                        "身份不是 shell：$identity",
                    ),
                )
                log("连接被拒：id 显示的身份不是 shell（" + identity + "）")
            } else {
                client = shell
                emit(WirelessAdbEvent.ConnectSucceeded(endpoint.port, identity))
                log("已连接。执行身份：" + identity)
                val selinux = WirelessAdbVerification.selinuxContext(idOut)
                if (selinux.isNotEmpty()) log("SELinux 上下文：" + selinux)
            }
        }.onFailure {
            val error = asWirelessError(it)
            emit(WirelessAdbEvent.ConnectFailed(error.error, error.message.orEmpty()))
            log("连接失败：" + error.error.id + " · " + (error.message ?: ""))
        }
        _state.value
    }

    /** 断开（保留配对信任）。 */
    fun disconnect() {
        closeClient()
        emit(WirelessAdbEvent.Disconnect)
        log("已断开无线调试连接（设备上的配对信任仍然有效）")
    }

    private fun closeClient() {
        val old = client
        client = null
        // 关 socket 只是系统调用，直接在主线程做（不做 IO 等待），避免把非 suspend 的
        // disconnect() 变成 suspend，页面就不必为了"点一下断开"再起一个协程。
        if (old != null) runCatching { old.close() }
    }

    /**
     * 在当前连接上执行命令。
     *
     * @throws WirelessAdbException 没连接 / 执行失败（分类见 [WirelessAdbError]）
     */
    @RequiresApi(Build.VERSION_CODES.R)
    suspend fun exec(
        command: String,
        stdin: ByteArray? = null,
        onLine: ((Boolean, String) -> Unit)? = null,
    ): WirelessAdbExecResult {
        val shell = client ?: throw WirelessAdbException(
            WirelessAdbError.ConnectionLost,
            "无线调试未连接",
        )
        return withContext(Dispatchers.IO) { shell.exec(command, stdin, onLine) }
    }

    /** 是否已连接。 */
    val isConnected: Boolean get() = _state.value.isConnected

    /** 当前连接的端口（未连接为 null）。 */
    val connectedPort: Int? get() = _state.value.connectedPort

    companion object {

        private const val TAG = "WirelessAdb"

        /** 进程内唯一的会话（adbd 只允许我们维护一条自用连接）。 */
        @Volatile
        private var instance: WirelessAdbSession? = null

        /** 取当前会话（页面还没创建过则为 null）。 */
        fun current(): WirelessAdbSession? = instance
    }
}
