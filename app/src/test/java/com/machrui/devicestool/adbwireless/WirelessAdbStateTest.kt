package com.machrui.devicestool.adbwireless

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 状态机：合法转移 + 非法事件不改变状态。 */
class WirelessAdbStateTest {

    private val endpoint = WirelessAdbEndpoint(host = "127.0.0.1", port = 37123)

    @Test
    fun pairingFlowReachesConnected() {
        var state: WirelessAdbState = WirelessAdbState.NotPaired
        state = WirelessAdbMachine.next(state, WirelessAdbEvent.StartPairing)
        assertEquals(WirelessAdbState.Pairing, state)
        state = WirelessAdbMachine.next(state, WirelessAdbEvent.PairSucceeded(endpoint))
        assertEquals(WirelessAdbState.Paired(endpoint), state)
        assertTrue(state.canStartConnecting)
        state = WirelessAdbMachine.next(state, WirelessAdbEvent.StartConnecting)
        assertEquals(WirelessAdbState.Connecting, state)
        state = WirelessAdbMachine.next(state, WirelessAdbEvent.ConnectSucceeded(37123, "uid=2000(shell)"))
        assertEquals(WirelessAdbState.Connected(37123, "uid=2000(shell)"), state)
        assertTrue(state.isConnected)
        assertFalse(state.isBusy)
    }

    @Test
    fun pairFailureRecordsTheClassifiedReason() {
        val state = WirelessAdbMachine.next(
            WirelessAdbMachine.next(WirelessAdbState.NotPaired, WirelessAdbEvent.StartPairing),
            WirelessAdbEvent.PairFailed(WirelessAdbError.PairingCodeRejected, "PeerInfo 解密失败"),
        )
        assertEquals(WirelessAdbState.Failed(WirelessAdbError.PairingCodeRejected, "PeerInfo 解密失败"), state)
    }

    @Test
    fun failedStateCanRetryPairing() {
        val failed = WirelessAdbState.Failed(WirelessAdbError.PortUnreachable)
        assertEquals(
            WirelessAdbState.Pairing,
            WirelessAdbMachine.next(failed, WirelessAdbEvent.StartPairing),
        )
    }

    @Test
    fun latePairCallbackAfterRecreationIsAccepted() {
        // 界面重建后回调迟到：不能把用户永久卡在"配对中"
        assertEquals(
            WirelessAdbState.Paired(endpoint),
            WirelessAdbMachine.next(WirelessAdbState.NotPaired, WirelessAdbEvent.PairSucceeded(endpoint)),
        )
    }

    @Test
    fun cannotConnectBeforePairing() {
        assertEquals(
            WirelessAdbState.NotPaired,
            WirelessAdbMachine.next(WirelessAdbState.NotPaired, WirelessAdbEvent.StartConnecting),
        )
        assertFalse(WirelessAdbState.NotPaired.canStartConnecting)
    }

    @Test
    fun cannotStartPairingWhileBusy() {
        assertEquals(
            WirelessAdbState.Pairing,
            WirelessAdbMachine.next(WirelessAdbState.Pairing, WirelessAdbEvent.StartPairing),
        )
        assertEquals(
            WirelessAdbState.Connecting,
            WirelessAdbMachine.next(WirelessAdbState.Connecting, WirelessAdbEvent.StartPairing),
        )
        assertFalse(WirelessAdbState.Pairing.canStartPairing)
        assertTrue(WirelessAdbState.NotPaired.canStartPairing)
    }

    @Test
    fun disconnectKeepsThePairingButDropsThePort() {
        val connected = WirelessAdbState.Connected(37123, "uid=2000(shell)")
        val next = WirelessAdbMachine.next(connected, WirelessAdbEvent.Disconnect)
        assertTrue(next is WirelessAdbState.Paired)
        assertEquals(37123, (next as WirelessAdbState.Paired).endpoint.port)
        assertEquals(WirelessAdbEndpoint.LOOPBACK, next.endpoint.host)
        assertNull(next.connectedPort)
    }

    @Test
    fun lostConnectionFallsBackToPaired() {
        val connected = WirelessAdbState.Connected(37123, "uid=2000(shell)")
        assertTrue(WirelessAdbMachine.next(connected, WirelessAdbEvent.Lost("adbd restarted")) is WirelessAdbState.Paired)
        // 未连接时收到 Lost 不该改变状态
        assertEquals(WirelessAdbState.NotPaired, WirelessAdbMachine.next(WirelessAdbState.NotPaired, WirelessAdbEvent.Lost()))
    }

    @Test
    fun connectingAgainFromConnectedIsAllowed() {
        val connected = WirelessAdbState.Connected(37123, "uid=2000(shell)")
        assertEquals(WirelessAdbState.Connecting, WirelessAdbMachine.next(connected, WirelessAdbEvent.StartConnecting))
    }

    @Test
    fun resetClearsEverything() {
        assertEquals(
            WirelessAdbState.NotPaired,
            WirelessAdbMachine.next(WirelessAdbState.Connected(1, "x"), WirelessAdbEvent.Reset),
        )
    }

    @Test
    fun busyOrIdleStatesIgnoreStrayFailures() {
        assertEquals(
            WirelessAdbState.NotPaired,
            WirelessAdbMachine.next(WirelessAdbState.NotPaired, WirelessAdbEvent.ConnectFailed(WirelessAdbError.Timeout)),
        )
        assertEquals(
            WirelessAdbState.Paired(endpoint),
            WirelessAdbMachine.next(WirelessAdbState.Paired(endpoint), WirelessAdbEvent.ConnectFailed(WirelessAdbError.Timeout)),
        )
        assertEquals(
            WirelessAdbState.Paired(endpoint),
            WirelessAdbMachine.next(WirelessAdbState.Paired(endpoint), WirelessAdbEvent.PairFailed(WirelessAdbError.Timeout)),
        )
    }

    @Test
    fun connectedPortOnlyForConnectedState() {
        assertEquals(37123, WirelessAdbState.Connected(37123, "uid=2000(shell)").connectedPort)
        assertNull(WirelessAdbState.NotPaired.connectedPort)
        assertNull(WirelessAdbState.Paired(endpoint).connectedPort)
    }

    // ———— 身份判定 ————

    @Test
    fun shellIdentityIsRecognised() {
        assertTrue(WirelessAdbVerification.isShellIdentity("uid=2000(shell) gid=2000(shell) groups=2000(shell)"))
        assertTrue(
            WirelessAdbVerification.isShellIdentity("uid=2000(shell) gid=2000(shell) context=u:r:shell:s0"),
        )
    }

    @Test
    fun rootIdentityIsAlsoAccepted() {
        assertTrue(WirelessAdbVerification.isShellIdentity("uid=0(root) gid=0(root)"))
    }

    @Test
    fun appUidIsRejected() {
        assertFalse(WirelessAdbVerification.isShellIdentity("uid=10123(u0_a123) gid=10123(u0_a123)"))
        assertFalse(WirelessAdbVerification.isShellIdentity(""))
        // uid=2000 但没有 (shell) 后缀：不算（防止自定义 id 输出伪装）
        assertFalse(WirelessAdbVerification.isShellIdentity("uid=20000 something"))
    }

    @Test
    fun identityLineTakesTheFirstNonBlankLine() {
        assertEquals("uid=2000(shell) gid=2000(shell)", WirelessAdbVerification.identityLine("\n uid=2000(shell) gid=2000(shell) \n"))
        assertEquals("", WirelessAdbVerification.identityLine(""))
    }

    @Test
    fun selinuxContextIsExtracted() {
        assertEquals(
            "u:r:shell:s0",
            WirelessAdbVerification.selinuxContext("uid=2000(shell) context=u:r:shell:s0\nmore"),
        )
        assertEquals("", WirelessAdbVerification.selinuxContext("uid=2000(shell)"))
    }
}
