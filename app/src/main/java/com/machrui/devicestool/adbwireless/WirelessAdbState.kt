package com.machrui.devicestool.adbwireless

/**
 * 无线调试的状态机（纯逻辑，单测逐条覆盖合法 / 非法转移）。
 *
 * 四态对应需求里的四种显示：「未配对 / 已配对 / 已连接 / 失败」，
 * 另外把「正在进行」的两态（[Pairing] / [Connecting]）单列出来，
 * 是为了让页面在配对 / 连接期间禁用按钮，而不是靠布尔量堆。
 *
 * 状态只描述本页的链路，不复述 Shizuku / root：那两条通道有各自的判据
 * （ShizukuStatus / su -c id），混进来会让门禁矩阵变得没法单测。
 */
sealed interface WirelessAdbState {

    /** 还没有配对记录（进程内）：等用户填「IP:端口 + 6 位码」。 */
    data object NotPaired : WirelessAdbState

    /** 正在配对（TLS + SPAKE2 + PeerInfo 交换）。 */
    data object Pairing : WirelessAdbState

    /** 配对成功：设备已信任我们的 adb 公钥，等「连接」。 */
    data class Paired(val endpoint: WirelessAdbEndpoint) : WirelessAdbState

    /** 正在连接（A_CNXN → A_STLS → TLS → A_CNXN）。 */
    data object Connecting : WirelessAdbState

    /**
     * 已连接，且已经用 id 验证过执行身份。
     *
     * @param port 连接用的回环端口
     * @param identity id 输出的第一行（例如 uid=2000(shell) gid=2000(shell) ...）；
     *        必须是 shell 域才算成功，见 [WirelessAdbVerification]
     */
    data class Connected(val port: Int, val identity: String) : WirelessAdbState

    /**
     * 失败。
     *
     * @param error 分类（页面按它选文案，日志记 [WirelessAdbError.id]）
     * @param detail 已脱敏的细节（可为空；页面只在详情里显示）
     */
    data class Failed(val error: WirelessAdbError, val detail: String = "") : WirelessAdbState
}

/** 状态机事件。 */
sealed interface WirelessAdbEvent {

    /** 点了「配对」。 */
    data object StartPairing : WirelessAdbEvent

    /** 配对成功。 */
    data class PairSucceeded(val endpoint: WirelessAdbEndpoint) : WirelessAdbEvent

    /** 配对失败。 */
    data class PairFailed(val error: WirelessAdbError, val detail: String = "") : WirelessAdbEvent

    /** 点了「连接」。 */
    data object StartConnecting : WirelessAdbEvent

    /** 连接成功且身份校验通过。 */
    data class ConnectSucceeded(val port: Int, val identity: String) : WirelessAdbEvent

    /** 连接失败。 */
    data class ConnectFailed(val error: WirelessAdbError, val detail: String = "") : WirelessAdbEvent

    /** 用户点了「断开」/ 换端口：回到已配对（不清除信任）。 */
    data object Disconnect : WirelessAdbEvent

    /** 会话中途断了（adbd 重启 / 关掉无线调试）：回到已配对。 */
    data class Lost(val detail: String = "") : WirelessAdbEvent

    /** 完全复位（清掉进程内的配对记录）。 */
    data object Reset : WirelessAdbEvent
}

/**
 * 转移函数。
 *
 * 设计取舍：非法事件返回原状态而不是抛异常。
 *
 * 这些事件来自真实世界（用户连点、adbd 在配对过程中被关掉、界面重建后旧回调回来），
 * 抛异常只会把一次无害的竞态升级成崩溃；「状态没变」本身就是页面该看到的结果。
 * 单测里逐条断言「非法事件不改变状态」，等价于把这条约定钉住。
 */
object WirelessAdbMachine {

    /** 计算下一个状态。 */
    fun next(current: WirelessAdbState, event: WirelessAdbEvent): WirelessAdbState = when (event) {
        // 点「配对」：从 NotPaired / Paired / Failed 都可以重来
        is WirelessAdbEvent.StartPairing -> when (current) {
            is WirelessAdbState.Pairing,
            is WirelessAdbState.Connecting,
            is WirelessAdbState.Connected,
            -> current

            else -> WirelessAdbState.Pairing
        }

        is WirelessAdbEvent.PairSucceeded -> when (current) {
            is WirelessAdbState.Pairing -> WirelessAdbState.Paired(event.endpoint)
            // 界面重建后迟到的回调：接受它（否则页面会一直停在「配对中」）
            is WirelessAdbState.NotPaired -> WirelessAdbState.Paired(event.endpoint)
            else -> current
        }

        is WirelessAdbEvent.PairFailed -> when (current) {
            is WirelessAdbState.Pairing -> WirelessAdbState.Failed(event.error, event.detail)
            else -> current
        }

        is WirelessAdbEvent.StartConnecting -> when (current) {
            is WirelessAdbState.Paired -> WirelessAdbState.Connecting
            // 已连接时再点「连接」= 重连
            is WirelessAdbState.Connected -> WirelessAdbState.Connecting
            else -> current
        }

        is WirelessAdbEvent.ConnectSucceeded -> when (current) {
            is WirelessAdbState.Connecting,
            is WirelessAdbState.Paired,
            is WirelessAdbState.Connected,
            -> WirelessAdbState.Connected(event.port, event.identity)

            else -> current
        }

        is WirelessAdbEvent.ConnectFailed -> when (current) {
            is WirelessAdbState.Connecting -> WirelessAdbState.Failed(event.error, event.detail)
            else -> current
        }

        is WirelessAdbEvent.Disconnect -> when (current) {
            is WirelessAdbState.Connected ->
                WirelessAdbState.Paired(WirelessAdbEndpoint.loopback(current.port))

            is WirelessAdbState.Connecting, is WirelessAdbState.Pairing -> WirelessAdbState.NotPaired
            else -> current
        }

        is WirelessAdbEvent.Lost -> when (current) {
            is WirelessAdbState.Connected ->
                WirelessAdbState.Paired(WirelessAdbEndpoint.loopback(current.port))

            else -> current
        }

        is WirelessAdbEvent.Reset -> WirelessAdbState.NotPaired
    }
}

/** 是否已连接（页面 / 门禁用；避免各处散落 when）。 */
val WirelessAdbState.isConnected: Boolean
    get() = this is WirelessAdbState.Connected

/** 是否正在忙（配对中 / 连接中）：这两个态一律禁用输入。 */
val WirelessAdbState.isBusy: Boolean
    get() = this is WirelessAdbState.Pairing || this is WirelessAdbState.Connecting

/** 是否可以发起配对（有配对端口 + 配对码即可，与是否已连无关）。 */
val WirelessAdbState.canStartPairing: Boolean
    get() = !isBusy

/** 是否可以发起连接：只有「已配对」才允许（未配对时没有可信密钥，连也连不上）。 */
val WirelessAdbState.canStartConnecting: Boolean
    get() = this is WirelessAdbState.Paired

/** 已连接的端口（未连接时为 null）。 */
val WirelessAdbState.connectedPort: Int?
    get() = (this as? WirelessAdbState.Connected)?.port

/**
 * 身份判定：id 的输出能不能证明「我们拿到了 shell」。
 *
 * 只认两种输出：
 *  - uid=2000(shell)（adbd 的 shell 服务，正常情况）
 *  - uid=0(root)（adbd 以 root 跑且没降权；少数 root 过的机器）
 *
 * 其它 uid（比如 10123 = untrusted_app）一律判失败：那说明连的不是 adbd，
 * 或者 shell 服务被换掉了 —— 这种「看起来连上了但身份不对」的情况必须拦住，
 * 否则后面的链路会以「权限不足」莫名其妙地失败。
 */
object WirelessAdbVerification {

    /** shell 域的身份标记。 */
    const val SHELL_UID_MARK: String = "uid=2000(shell)"

    /** root 的身份标记（adbd 没降权）。 */
    const val ROOT_UID_MARK: String = "uid=0(root)"

    /** id 输出是否证明拿到了 shell / root 身份。 */
    fun isShellIdentity(idOutput: String): Boolean =
        idOutput.contains(SHELL_UID_MARK) || idOutput.contains(ROOT_UID_MARK)

    /** 从 id 输出里取出第一行（页面显示「证明」用）；取不到就空串。 */
    fun identityLine(idOutput: String): String =
        idOutput.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()

    /** 从 id 输出里取出 SELinux 上下文（context=u:r:shell:s0）；没有则空串。 */
    fun selinuxContext(idOutput: String): String {
        val marker = "context="
        val start = idOutput.indexOf(marker)
        if (start < 0) return ""
        val tail = idOutput.substring(start + marker.length)
        return tail.substringBefore(' ').substringBefore('\n').trim()
    }
}
