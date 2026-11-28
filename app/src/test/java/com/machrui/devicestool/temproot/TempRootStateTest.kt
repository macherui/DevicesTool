package com.machrui.devicestool.temproot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TempRootStateTest {

    private var clock = 1_000L

    private fun session() = TempRootSession(now = { clock })

    @Test
    fun happyPath() {
        val s = session()
        assertEquals(TempRootState.Idle, s.state)

        assertTrue(s.beginCheck())
        assertEquals(TempRootState.Checking, s.state)

        assertTrue(s.beginRun("pyb110-61821"))
        assertEquals(TempRootState.Running("pyb110-61821"), s.state)

        clock = 2_500L
        assertTrue(s.succeed("uid=0(root) gid=0(root) context=u:r:ksu:s0"))
        val done = s.state as TempRootState.Succeeded
        assertEquals("pyb110-61821", done.profileId)
        assertEquals(1_500L, done.elapsedMs)
        assertTrue(done.rootIdLine.contains("uid=0"))
        assertTrue(s.state.isFinished)
        assertFalse(s.state.isBusy)
    }

    @Test
    fun cannotRunWithoutChecking() {
        val s = session()
        assertFalse(s.beginRun("pyb110-61821"))
        assertEquals(TempRootState.Idle, s.state)
    }

    @Test
    fun cannotStartTwiceWhileRunning() {
        val s = session()
        s.beginCheck()
        s.beginRun("pyb110-61821")
        assertFalse(s.beginCheck())
        assertFalse(s.beginRun("pyb110-61821"))
        assertTrue(s.state.isBusy)
    }

    @Test
    fun failDuringCheckAndRetry() {
        val s = session()
        assertTrue(s.beginCheck())
        assertTrue(s.fail(TempRootFailureReason.UnsupportedProfile, "UnknownKernel"))
        val failed = s.state as TempRootState.Failed
        assertEquals(TempRootFailureReason.UnsupportedProfile, failed.reason)
        assertEquals("UnknownKernel", failed.detail)

        assertTrue(s.beginCheck())
        assertEquals(TempRootState.Checking, s.state)
    }

    @Test
    fun resetGuardsRunning() {
        val s = session()
        s.beginCheck()
        s.beginRun("pyb110-61821")
        assertFalse(s.reset())
        s.fail(TempRootFailureReason.Timeout)
        assertTrue(s.reset())
        assertEquals(TempRootState.Idle, s.state)
    }

    @Test
    fun cannotSucceedWithoutRunning() {
        val s = session()
        assertFalse(s.succeed("uid=0"))
        s.beginCheck()
        assertFalse(s.succeed("uid=0"))
        assertEquals(TempRootState.Checking, s.state)
    }

    @Test
    fun everyFailureHasText() {
        TempRootFailureReason.entries.forEach { reason ->
            assertTrue(reason.name + " 缺少文案", reason.text.isNotBlank())
        }
    }
}
