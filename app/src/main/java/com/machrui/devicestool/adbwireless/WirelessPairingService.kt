package com.machrui.devicestool.adbwireless

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.machrui.devicestool.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 通知式配对的前台服务（照 Shizuku 的做法）。
 *
 * ## 为什么要一个服务 + 通知，而不是就地弹输入框
 *
 * 系统的「使用配对码配对设备」是一张**系统浮层**，浮层一消失，配对端口立刻关闭。
 * 如果点「配对」就弹本应用的输入框，用户去设置里抄码时浮层已被切走，抄完回来端口已经没了。
 * 所以流程是：
 *
 *  1. 用户点「配对」（配对端口手填，不做自动扫描）；
 *  2. 本服务 [start] → 前台通知「输入配对码以完成配对」，**浮层继续留在前台**；
 *  3. 用户看完 6 位码，下拉通知栏点那条通知 → 系统把本应用带回前台
 *     （[com.machrui.devicestool.ui.screen.TempRootScreen] 在 ON_RESUME 里认出
 *     [prompt] 仍是 [PairingPromptState.AwaitingCode] → 弹出配对码输入框）；
 *  4. 提交 → [markCodeSubmitted]（通知变「正在配对…」）→ [PairingPromptState.Pairing]；
 *  5. 结束 → [finish]（成功 / 失败都改成一次性通知并撤掉前台服务）。
 *
 * ## 前台服务为什么用 `shortService`
 *
 * 配对是「必须尽快跑完的短任务」，正好是 `shortService` 的定义：只允许在前台启动、无需额外的
 * 运行前置权限、约 3 分钟后由系统回调 [Service.onTimeout]。
 * - 没有用 `connectedDevice`：API 34+ 要求声明 BLUETOOTH_* / CHANGE_WIFI_STATE / NFC 之类的前置权限，
 *   本应用一个都不需要，硬凑会被系统直接拒绝；
 * - 没有用 `dataSync`：带「6 小时 / 24 小时」配额与「同步数据」的语义，和配对完全不符。
 *
 * 3 分钟不够用户慢慢抄码时，[onTimeout] 会把通知降级成普通通知（配对流程照旧可以继续）。
 *
 * ## 退化路径（新系统上 FGS 可能被拒）
 *
 * API 34+ 若因为类型 / 权限被系统拒绝（`SecurityException` / `ForegroundServiceStartNotAllowedException`）
 * 或通知权限被关掉，[start] 会**退化成普通通知**（不再占用前台服务），并把
 * [foregroundDegraded] 置 true：UI 里仍然可以点「输入配对码」直接填，
 * 用户点了通知也能回到本应用弹框（只是通知不再是"进行中"、可能被系统回收）。
 *
 * ## 配对本身不在这里做
 *
 * 真正跑 TLS + SPAKE2 + PeerInfo 的是页面持有的 [WirelessAdbSession]（它要更新 UI 状态）；
 * 本服务只负责**通知的生命周期**与状态机 [PairingPromptMachine]。
 * 这样切页面 / 重建 UI 时配对不会中断，服务被系统回收也只影响通知，不影响已经连上的会话。
 */
class WirelessPairingService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(intent.getIntExtra(EXTRA_PORT, 0))
            ACTION_SUBMITTED -> handleSubmitted()
            ACTION_RESULT -> handleResult(
                ok = intent.getBooleanExtra(EXTRA_OK, false),
                detail = intent.getStringExtra(EXTRA_DETAIL).orEmpty(),
            )
            ACTION_CANCEL -> handleCancel()
            ACTION_DISMISS -> handleDismiss()
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    // ———— 各动作 ————

    private fun handleStart(port: Int) {
        if (port <= 0) {
            stopSelf()
            return
        }
        update(PairingPromptEvent.Request(port))
        val spec = PairingNotifications.spec(prompt.value) ?: return
        val notification = build(port, spec)
        if (!startForegroundSafely(notification)) {
            // 退化：普通通知 + 停掉自己（状态仍然保留，UI 可以直接弹框）
            _foregroundDegraded.value = true
            postPlain(notification)
            stopSelf()
            return
        }
        _foregroundDegraded.value = false
        foreground = true
    }

    private fun handleSubmitted() {
        update(PairingPromptEvent.CodeSubmitted)
        val spec = PairingNotifications.spec(prompt.value) ?: return
        val notification = build(portOf(prompt.value), spec)
        if (foreground) {
            runCatching { notifier().notify(PairingNotifications.NOTIFICATION_ID, notification) }
        } else {
            postPlain(notification)
        }
    }

    private fun handleResult(ok: Boolean, detail: String) {
        update(PairingPromptEvent.Finished(ok, detail))
        val spec = PairingNotifications.spec(prompt.value) ?: run { stopSelf(); return }
        val notification = build(portOf(prompt.value), spec)
        // 前台服务结束 → 断掉"进行中"，再以普通通知的形式留下结果（点一下自动消失）
        stopForegroundCompat()
        postPlain(notification)
        stopSelf()
    }

    private fun handleCancel() {
        update(PairingPromptEvent.Cancel)
        stopForegroundCompat()
        NotificationManagerCompat.from(this).cancel(PairingNotifications.NOTIFICATION_ID)
        stopSelf()
    }

    private fun handleDismiss() {
        update(PairingPromptEvent.Dismiss)
        NotificationManagerCompat.from(this).cancel(PairingNotifications.NOTIFICATION_ID)
        stopForegroundCompat()
        stopSelf()
    }

    // ———— 通知 ————

    private fun notifier(): NotificationManagerCompat = NotificationManagerCompat.from(this)

    private fun postPlain(notification: Notification) {
        if (!notifier().areNotificationsEnabled()) {
            _notificationsBlocked.value = true
            return
        }
        runCatching { notifier().notify(PairingNotifications.NOTIFICATION_ID, notification) }
            .onFailure { Log.w(TAG, "发通知失败：" + it.message) }
    }

    private fun startForegroundSafely(notification: Notification): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                PairingNotifications.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE,
            )
        } else {
            // API 29..33 没有 shortService 这个类型位，传未知类型会被判 IllegalArgumentException，
            // 用两参重载即可（33 及以下不强制类型）
            startForeground(PairingNotifications.NOTIFICATION_ID, notification)
        }
        true
    } catch (t: Throwable) {
        // targetSdk 34+ 的类型 / 权限限制、FGS 启动限制、通知被关：全部退化
        Log.w(TAG, "前台服务不可用，退化为普通通知：" + t.javaClass.simpleName + " " + (t.message ?: ""))
        false
    }

    /**
     * API 34+ 的 shortService 到时（约 3 分钟）：系统要求立刻停掉前台状态。
     *
     * 这里**不取消通知**，只把前台服务降级成普通通知 —— 用户可能还在系统浮层上抄码，
     * 配对本身由页面持有的 WirelessAdbSession 继续跑。
     */
    override fun onTimeout(startId: Int) {
        Log.w(TAG, "shortService 到期：前台服务降级为普通通知")
        _foregroundDegraded.value = true
        val spec = PairingNotifications.spec(prompt.value)
        stopForegroundCompat()
        if (spec != null) postPlain(build(portOf(prompt.value), spec))
        stopSelf(startId)
    }

    private fun stopForegroundCompat() {
        if (!foreground) return
        foreground = false
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
    }

    private fun build(port: Int, spec: PairingNotificationSpec): Notification {
        val builder = NotificationCompat.Builder(this, PairingNotifications.CHANNEL_ID)
            // 单色图标才有正常的状态栏效果（mipmap 的彩色启动图标会被系统裁成一团）
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title(spec))
            .setContentText(text(spec))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text(spec)))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setOnlyAlertOnce(true)
            .setOngoing(spec.ongoing)
            .setAutoCancel(spec.autoCancel)
            .setContentIntent(openIntent())
        if (spec.cancelAction) {
            builder.addAction(0, getString(R.string.adbwireless_notif_cancel), cancelIntent())
        }
        return builder.build()
    }

    /** 点通知 = 把本应用带回前台（页面在 ON_RESUME 里弹出配对码输入框）。 */
    private fun openIntent(): PendingIntent {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
            ?: Intent(Intent.ACTION_MAIN).setPackage(packageName)
        launch.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP,
        )
        return PendingIntent.getActivity(
            this,
            REQUEST_OPEN,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun cancelIntent(): PendingIntent = PendingIntent.getService(
        this,
        REQUEST_CANCEL,
        Intent(this, WirelessPairingService::class.java).setAction(ACTION_CANCEL),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun title(spec: PairingNotificationSpec): String = when (spec.titleKey) {
        "adbwireless_notif_title_awaiting" -> getString(R.string.adbwireless_notif_title_awaiting)
        "adbwireless_notif_title_pairing" -> getString(R.string.adbwireless_notif_title_pairing)
        "adbwireless_notif_title_success" -> getString(R.string.adbwireless_notif_title_success)
        "adbwireless_notif_title_failed" -> getString(R.string.adbwireless_notif_title_failed)
        "adbwireless_notif_title_cancelled" -> getString(R.string.adbwireless_notif_title_cancelled)
        else -> getString(R.string.adbwireless_notif_title_awaiting)
    }

    /**
     * 正文。
     *
     * 每个带占位符的资源都在**这里**真正传参（[com.machrui.devicestool.ui.StringPlaceholderAuditTest]
     * 会检查「带占位符的字符串不能只当 id 传」）。
     */
    private fun text(spec: PairingNotificationSpec): String = when (spec.textKey) {
        "adbwireless_notif_text_awaiting" ->
            getString(R.string.adbwireless_notif_text_awaiting, spec.portArg ?: 0)

        "adbwireless_notif_text_pairing" ->
            getString(R.string.adbwireless_notif_text_pairing, spec.portArg ?: 0)

        "adbwireless_notif_text_success" ->
            getString(R.string.adbwireless_notif_text_success, spec.portArg ?: 0)

        "adbwireless_notif_text_failed" ->
            getString(R.string.adbwireless_notif_text_failed, spec.detailArg.orEmpty())

        "adbwireless_notif_text_cancelled" -> getString(R.string.adbwireless_notif_text_cancelled)
        else -> ""
    }

    // ———— 状态 ————

    private fun update(event: PairingPromptEvent) {
        _prompt.value = PairingPromptMachine.next(_prompt.value, event)
    }

    private fun portOf(state: PairingPromptState): Int = when (state) {
        is PairingPromptState.AwaitingCode -> state.port
        is PairingPromptState.Pairing -> state.port
        is PairingPromptState.Succeeded -> state.port
        is PairingPromptState.Failed -> state.port
        else -> 0
    }

    companion object {

        /** 日志 tag（与 temproot 分开，便于真机抓）。 */
        const val TAG: String = "wireless-pairing"

        private const val CHANNEL_ID = PairingNotifications.CHANNEL_ID
        private const val REQUEST_OPEN = 1
        private const val REQUEST_CANCEL = 2

        /** 服务动作。 */
        const val ACTION_START: String = "com.machrui.devicestool.action.PAIRING_START"
        const val ACTION_SUBMITTED: String = "com.machrui.devicestool.action.PAIRING_SUBMITTED"
        const val ACTION_RESULT: String = "com.machrui.devicestool.action.PAIRING_RESULT"
        const val ACTION_CANCEL: String = "com.machrui.devicestool.action.PAIRING_CANCEL"
        const val ACTION_DISMISS: String = "com.machrui.devicestool.action.PAIRING_DISMISS"

        /** 附加参数。 */
        const val EXTRA_PORT: String = "port"
        const val EXTRA_OK: String = "ok"
        const val EXTRA_DETAIL: String = "detail"

        private val _prompt = MutableStateFlow<PairingPromptState>(PairingPromptState.Idle)

        /** 当前配对提示状态（页面订阅；进程内唯一）。 */
        val prompt: StateFlow<PairingPromptState> = _prompt.asStateFlow()

        private val _foregroundDegraded = MutableStateFlow(false)

        /** 前台服务不可用、已退化成普通通知（UI 用它给一句说明）。 */
        val foregroundDegraded: StateFlow<Boolean> = _foregroundDegraded.asStateFlow()

        private val _notificationsBlocked = MutableStateFlow(false)

        /** 通知被系统关掉（API 33+ 未授权 POST_NOTIFICATIONS）：UI 要给出替代入口。 */
        val notificationsBlocked: StateFlow<Boolean> = _notificationsBlocked.asStateFlow()

        /** 当前是否真的在前台服务里（false = 已退化 / 已停止）。 */
        private var foreground = false

        /**
         * 建通知渠道（幂等；渠道 id / 名称都由系统持久化，重复建不会重复出现）。
         */
        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.adbwireless_notif_channel),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.adbwireless_notif_channel_desc)
                setShowBadge(false)
            }
            runCatching { manager.createNotificationChannel(channel) }
        }

        /** 点「配对」：起前台服务 + 发「输入配对码」通知。 */
        fun start(context: Context, port: Int) {
            ensureChannel(context)
            // 状态先落地：即使服务被系统拒绝启动，UI 也知道"该填码了"
            _prompt.value = PairingPromptMachine.next(_prompt.value, PairingPromptEvent.Request(port))
            val intent = Intent(context, WirelessPairingService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_PORT, port)
            runCatching { context.startForegroundService(intent) }
                .onFailure {
                    Log.w(TAG, "startForegroundService 失败：" + it.message)
                    _foregroundDegraded.value = true
                }
        }

        /** 用户提交了配对码：通知变「正在配对…」。 */
        fun markCodeSubmitted(context: Context) {
            _prompt.value = PairingPromptMachine.next(_prompt.value, PairingPromptEvent.CodeSubmitted)
            dispatch(context, Intent(context, WirelessPairingService::class.java).setAction(ACTION_SUBMITTED))
        }

        /** 配对结束（成功 / 失败都走这里）。 */
        fun finish(context: Context, ok: Boolean, detail: String = "") {
            _prompt.value = PairingPromptMachine.next(_prompt.value, PairingPromptEvent.Finished(ok, detail))
            dispatch(
                context,
                Intent(context, WirelessPairingService::class.java)
                    .setAction(ACTION_RESULT)
                    .putExtra(EXTRA_OK, ok)
                    .putExtra(EXTRA_DETAIL, detail),
            )
        }

        /** 取消（通知里的动作 / 弹窗取消）。 */
        fun cancel(context: Context) {
            _prompt.value = PairingPromptMachine.next(_prompt.value, PairingPromptEvent.Cancel)
            dispatch(context, Intent(context, WirelessPairingService::class.java).setAction(ACTION_CANCEL))
        }

        /** 把结束态的通知收掉，状态回 [PairingPromptState.Idle]。 */
        fun dismiss(context: Context) {
            _prompt.value = PairingPromptMachine.next(_prompt.value, PairingPromptEvent.Dismiss)
            dispatch(context, Intent(context, WirelessPairingService::class.java).setAction(ACTION_DISMISS))
        }

        /** 单测 / 截图用：把状态重置成 Idle（不碰 Android）。 */
        fun resetForTest() {
            _prompt.value = PairingPromptState.Idle
            _foregroundDegraded.value = false
            _notificationsBlocked.value = false
            foreground = false
        }

        private fun dispatch(context: Context, intent: Intent) {
            runCatching { context.startService(intent) }
                .onFailure { Log.w(TAG, "startService 失败：" + it.message) }
        }
    }
}
