package com.machrui.devicestool.adbwireless

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 通知式配对的状态机与通知规格（纯 JVM）。
 *
 * 覆盖两类约定：
 *  1. **合法 / 非法转移**：用户连点「配对」、通知里的「取消」晚到、配对协程结束时服务已被杀，
 *     这些真实竞态都不能把状态机带到错误的分支（非法事件 = 状态不变，不抛异常）；
 *  2. **通知内容**：每个状态该显示什么（标题 / 正文键、是否"进行中"、是否带取消、是否自动消失），
 *     以及 Idle 必须没有通知（要撤掉）。
 */
class WirelessPairingPromptTest {

    private val awaiting = PairingPromptState.AwaitingCode(37123)
    private val pairing = PairingPromptState.Pairing(37123)

    private fun next(state: PairingPromptState, event: PairingPromptEvent) =
        PairingPromptMachine.next(state, event)

    // ———— 合法转移 ————

    /** 点「配对」→ 等码（通知发出）。 */
    @Test
    fun requestMovesToAwaitingCode() {
        assertEquals(awaiting, next(PairingPromptState.Idle, PairingPromptEvent.Request(37123)))
    }

    /** 提交配对码 → 配对中，端口保持不变。 */
    @Test
    fun codeSubmittedMovesToPairingAndKeepsPort() {
        assertEquals(pairing, next(awaiting, PairingPromptEvent.CodeSubmitted))
    }

    /** 配对成功 → Succeeded。 */
    @Test
    fun finishedOkMovesToSucceeded() {
        assertEquals(
            PairingPromptState.Succeeded(37123),
            next(pairing, PairingPromptEvent.Finished(ok = true)),
        )
    }

    /** 配对失败 → Failed 并保留细节（页面把它当第二行显示）。 */
    @Test
    fun finishedFailMovesToFailedWithDetail() {
        assertEquals(
            PairingPromptState.Failed(37123, "PairingCodeRejected"),
            next(pairing, PairingPromptEvent.Finished(ok = false, detail = "PairingCodeRejected")),
        )
    }

    /** 取消 → Cancelled。 */
    @Test
    fun cancelMovesToCancelled() {
        assertEquals(PairingPromptState.Cancelled, next(awaiting, PairingPromptEvent.Cancel))
        assertEquals(PairingPromptState.Cancelled, next(pairing, PairingPromptEvent.Cancel))
    }

    /** Dismiss → Idle（撤通知）。 */
    @Test
    fun dismissReturnsToIdle() {
        assertEquals(PairingPromptState.Idle, next(PairingPromptState.Cancelled, PairingPromptEvent.Dismiss))
        assertEquals(
            PairingPromptState.Idle,
            next(PairingPromptState.Succeeded(1), PairingPromptEvent.Dismiss),
        )
    }

    /** 在等码（还没提交）时收到结果：界面重建 / 服务被回收后重放结果，也要落到终态。 */
    @Test
    fun resultArrivingWhileWaitingForCodeIsAccepted() {
        assertEquals(
            PairingPromptState.Succeeded(37123),
            next(awaiting, PairingPromptEvent.Finished(ok = true)),
        )
        assertEquals(
            PairingPromptState.Failed(37123, "x"),
            next(awaiting, PairingPromptEvent.Finished(ok = false, detail = "x")),
        )
    }

    // ———— 非法转移（状态不变） ————

    /** 没在等码时提交配对码：忽略（重复点确认、迟到的输入）。 */
    @Test
    fun codeSubmittedIsIgnoredWhenNotAwaitingCode() {
        assertEquals(PairingPromptState.Idle, next(PairingPromptState.Idle, PairingPromptEvent.CodeSubmitted))
        assertEquals(
            PairingPromptState.Succeeded(1),
            next(PairingPromptState.Succeeded(1), PairingPromptEvent.CodeSubmitted),
        )
    }

    /** 配对中再点「配对」：重开一轮（换端口重试是常见操作）。 */
    @Test
    fun requestWhilePairingRestartsWithNewPort() {
        assertEquals(
            PairingPromptState.AwaitingCode(40000),
            next(pairing, PairingPromptEvent.Request(40000)),
        )
    }

    /** 已经失败的会话收到「取消」：不动（通知里的取消按钮可能是旧的那条）。 */
    @Test
    fun cancelIsIgnoredAfterFailure() {
        val failed = PairingPromptState.Failed(37123, "boom")
        assertEquals(failed, next(failed, PairingPromptEvent.Cancel))
    }

    /** 已成功后再收到失败结果：不动（第一次结果就是结论）。 */
    @Test
    fun finishedIsIgnoredAfterSuccess() {
        val succeeded = PairingPromptState.Succeeded(37123)
        assertEquals(succeeded, next(succeeded, PairingPromptEvent.Finished(ok = false, detail = "late")))
    }

    // ———— 通知规格 ————

    /** Idle：没有通知（必须把旧通知撤掉）。 */
    @Test
    fun idleHasNoNotification() {
        assertNull(PairingNotifications.spec(PairingPromptState.Idle))
    }

    /** 等码：进行中 + 可取消 + 前台服务，正文带端口。 */
    @Test
    fun awaitingCodeNotificationIsOngoingWithCancelAndPort() {
        val spec = PairingNotifications.spec(awaiting)!!
        assertEquals("adbwireless_notif_title_awaiting", spec.titleKey)
        assertEquals("adbwireless_notif_text_awaiting", spec.textKey)
        assertEquals(37123, spec.portArg)
        assertTrue(spec.ongoing)
        assertTrue(spec.cancelAction)
        assertTrue("等码时通知属于前台服务", spec.foreground)
        assertFalse(spec.autoCancel)
    }

    /** 配对中：仍是进行中，标题换成「正在配对」。 */
    @Test
    fun pairingNotificationUsesPairingTitle() {
        val spec = PairingNotifications.spec(pairing)!!
        assertEquals("adbwireless_notif_title_pairing", spec.titleKey)
        assertEquals(37123, spec.portArg)
        assertTrue(spec.ongoing)
        assertTrue(spec.cancelAction)
    }

    /** 成功：一次性通知、点一下消失、不再"进行中"、不再带取消。 */
    @Test
    fun successNotificationIsOneShot() {
        val spec = PairingNotifications.spec(PairingPromptState.Succeeded(37123))!!
        assertEquals("adbwireless_notif_title_success", spec.titleKey)
        assertTrue(spec.autoCancel)
        assertFalse(spec.ongoing)
        assertFalse(spec.cancelAction)
        assertFalse(spec.foreground)
    }

    /** 失败：正文带（已脱敏的）原因。 */
    @Test
    fun failedNotificationCarriesDetail() {
        val spec = PairingNotifications.spec(
            PairingPromptState.Failed(37123, "tls-exporter-unavailable"),
        )!!
        assertEquals("adbwireless_notif_title_failed", spec.titleKey)
        assertEquals("adbwireless_notif_text_failed", spec.textKey)
        assertEquals("tls-exporter-unavailable", spec.detailArg)
        assertTrue(spec.autoCancel)
    }

    /** 取消：一次性、无端口。 */
    @Test
    fun cancelledNotificationHasNoPort() {
        val spec = PairingNotifications.spec(PairingPromptState.Cancelled)!!
        assertEquals("adbwireless_notif_title_cancelled", spec.titleKey)
        assertNull(spec.portArg)
        assertTrue(spec.autoCancel)
    }

    /** 渠道 id / 通知 id 固定（真机排查时能按 id 找）。 */
    @Test
    fun notificationIdsAreStable() {
        assertEquals("wireless_pairing", PairingNotifications.CHANNEL_ID)
        assertEquals(0x0ADB, PairingNotifications.NOTIFICATION_ID)
    }
}
