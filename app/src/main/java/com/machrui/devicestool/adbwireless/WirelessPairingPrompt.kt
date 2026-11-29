package com.machrui.devicestool.adbwireless

/**
 * 通知式配对的状态机（**纯逻辑**，JVM 单测逐条覆盖合法 / 非法转移）。
 *
 * ## 为什么把配对码输入放到通知里（照 Shizuku 的做法）
 *
 * 系统的「使用配对码配对设备」是一张**系统浮层**，它一关掉，配对端口就没了。
 * 如果点「配对」就地弹出本应用的输入框，用户要么去设置里抄码（浮层被切到后台），
 * 要么抄完码回来浮层已经消失 —— 两种都会白跑一次。
 *
 * Shizuku 的解法是：点「配对」→ 起前台服务 + 发一条通知，**浮层继续留着**；
 * 用户看完码，下拉通知栏点那条通知回到本应用，这时才弹输入框。
 * 本文件就是这条流程的状态机，与 Android API 完全无关（[PairingNotifications] 只产出纯数据规格，
 * 真正建通知在 [WirelessPairingService]）。
 */
sealed interface PairingPromptState {

    /** 没有进行中的配对（通知应该被撤掉）。 */
    data object Idle : PairingPromptState

    /** 已点「配对」、通知已发：等用户在通知里回到本应用填 6 位配对码。 */
    data class AwaitingCode(val port: Int) : PairingPromptState

    /** 配对码已提交，正在跑 TLS + SPAKE2 + PeerInfo。 */
    data class Pairing(val port: Int) : PairingPromptState

    /** 配对成功：设备已信任本应用的 adb 公钥。 */
    data class Succeeded(val port: Int) : PairingPromptState

    /** 配对失败（[detail] 已脱敏，可为空）。 */
    data class Failed(val port: Int, val detail: String) : PairingPromptState

    /** 用户点了通知里的「取消」/ 在弹窗里取消。 */
    data object Cancelled : PairingPromptState
}

/** 状态机事件。 */
sealed interface PairingPromptEvent {

    /** 点了「配对」：已经拿到配对端口（手填）。 */
    data class Request(val port: Int) : PairingPromptEvent

    /** 用户在弹窗里提交了配对码。 */
    data object CodeSubmitted : PairingPromptEvent

    /** 配对结束。 */
    data class Finished(val ok: Boolean, val detail: String = "") : PairingPromptEvent

    /** 取消（通知动作 / 弹窗取消）。 */
    data object Cancel : PairingPromptEvent

    /** 结束态被用户关掉（撤通知、状态回到 Idle）。 */
    data object Dismiss : PairingPromptEvent
}

/**
 * 转移函数。
 *
 * 与 [WirelessAdbMachine] 同样的取舍：**非法事件返回原状态，不抛异常**。
 * 这些事件来自真实世界（用户连点「配对」、通知的「取消」晚到、配对协程跑完时服务已被杀），
 * 抛异常只会把一次无害的竞态升级成崩溃。
 */
object PairingPromptMachine {

    /** 计算下一个状态。 */
    fun next(current: PairingPromptState, event: PairingPromptEvent): PairingPromptState = when (event) {
        // 任何时刻点「配对」都重开一轮（换端口重试是常见操作）
        is PairingPromptEvent.Request -> PairingPromptState.AwaitingCode(event.port)

        // 只有「等码」才受理提交：配对中 / 结束后迟到的提交不能再改状态
        is PairingPromptEvent.CodeSubmitted -> when (current) {
            is PairingPromptState.AwaitingCode -> PairingPromptState.Pairing(current.port)
            else -> current
        }

        is PairingPromptEvent.Finished -> when (current) {
            is PairingPromptState.Pairing -> if (event.ok) {
                PairingPromptState.Succeeded(current.port)
            } else {
                PairingPromptState.Failed(current.port, event.detail)
            }
            // 服务被系统回收后重放的结果：直接落到 AwaitingCode 之外，避免卡在「配对中」
            is PairingPromptState.AwaitingCode -> if (event.ok) {
                PairingPromptState.Succeeded(current.port)
            } else {
                PairingPromptState.Failed(current.port, event.detail)
            }
            else -> current
        }

        is PairingPromptEvent.Cancel -> when (current) {
            is PairingPromptState.AwaitingCode,
            is PairingPromptState.Pairing,
            -> PairingPromptState.Cancelled

            is PairingPromptState.Succeeded -> current
            else -> current
        }

        is PairingPromptEvent.Dismiss -> PairingPromptState.Idle
    }
}

/**
 * 通知的**纯数据规格**（不碰 Android 资源，单测可直接断言）。
 *
 * @param titleKey strings.xml 里的资源名（不含 `R.string.` 前缀）
 * @param textKey 正文资源名
 * @param portArg 正文里的端口参数（模板里带 `%1$d` 时用）
 * @param detailArg 正文里的细节参数（失败原因，已脱敏）
 * @param ongoing 是否是"进行中"通知（不可划掉）
 * @param cancelAction 是否带「取消」动作
 * @param autoCancel 点一下是否自动消失
 * @param foreground 是否仍在**前台服务**里（false = 已停止前台服务，改成普通通知）
 */
data class PairingNotificationSpec(
    val titleKey: String,
    val textKey: String,
    val portArg: Int? = null,
    val detailArg: String? = null,
    val ongoing: Boolean = false,
    val cancelAction: Boolean = false,
    val autoCancel: Boolean = false,
    val foreground: Boolean = false,
)

/** 状态 → 通知规格；[PairingPromptState.Idle] 返回 null（撤通知）。 */
object PairingNotifications {

    /** 通知渠道 id（建一次，之后复用）。 */
    const val CHANNEL_ID: String = "wireless_pairing"

    /** 通知 id（同一时刻只有一条配对通知）。 */
    const val NOTIFICATION_ID: Int = 0x0ADB

    fun spec(state: PairingPromptState): PairingNotificationSpec? = when (state) {
        is PairingPromptState.Idle -> null

        is PairingPromptState.AwaitingCode -> PairingNotificationSpec(
            titleKey = "adbwireless_notif_title_awaiting",
            textKey = "adbwireless_notif_text_awaiting",
            portArg = state.port,
            ongoing = true,
            cancelAction = true,
            foreground = true,
        )

        is PairingPromptState.Pairing -> PairingNotificationSpec(
            titleKey = "adbwireless_notif_title_pairing",
            textKey = "adbwireless_notif_text_pairing",
            portArg = state.port,
            ongoing = true,
            cancelAction = true,
            foreground = true,
        )

        is PairingPromptState.Succeeded -> PairingNotificationSpec(
            titleKey = "adbwireless_notif_title_success",
            textKey = "adbwireless_notif_text_success",
            portArg = state.port,
            autoCancel = true,
        )

        is PairingPromptState.Failed -> PairingNotificationSpec(
            titleKey = "adbwireless_notif_title_failed",
            textKey = "adbwireless_notif_text_failed",
            portArg = state.port,
            detailArg = state.detail,
            autoCancel = true,
        )

        is PairingPromptState.Cancelled -> PairingNotificationSpec(
            titleKey = "adbwireless_notif_title_cancelled",
            textKey = "adbwireless_notif_text_cancelled",
            autoCancel = true,
        )
    }
}
