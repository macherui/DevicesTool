package com.machrui.devicestool.temproot.payload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 装载方式单测：模板展开、危险分隔符拒绝、四步 argv 的形状。
 *
 * 这一组用例钉的是**参考实现的调用方式**：`LD_PRELOAD=<payload> /system/bin/id`
 * 经 `sh -c` 执行（见 [PayloadLaunch] 的文档与交付说明第 1 节）。
 */
class PayloadLaunchTest {

    private fun preloadEntry(
        command: String = PayloadLaunch.DEFAULT_PRELOAD_COMMAND,
        kind: PayloadKind = PayloadKind.PreloadSharedObject,
    ): PayloadEntry = PayloadEntry(
        id = "google_pixel7_any_b0d4",
        vendor = "google",
        device = "pixel7",
        kernelHint = "any",
        cve = "CVE-2026-98260",
        abi = "arm64-v8a",
        size = 2048L,
        sha256 = "0".repeat(64),
        source = PayloadSource(PayloadSourceKind.ImportedPack, "导入包 · google", "libksu_google_pixel7_any_b0d4.so"),
        tag = "b0d4",
        kind = kind,
        command = command,
    )

    @Test
    fun defaultPreloadCommandMatchesReferenceImplementation() {
        // 参考实现的 bundled_payloads.json 里每一条都是这一行
        assertEquals("LD_PRELOAD=<payload> /system/bin/id", PayloadLaunch.DEFAULT_PRELOAD_COMMAND)
        val check = PayloadLaunch.commandLine(
            preloadEntry(),
            PayloadLaunch.REMOTE_DESTINATION,
        )
        assertTrue(check is PayloadCommandCheck.Ok)
        assertEquals(
            "LD_PRELOAD=/data/local/tmp/preload.so /system/bin/id",
            (check as PayloadCommandCheck.Ok).commandLine,
        )
    }

    @Test
    fun remoteDestinationMatchesReferenceImplementation() {
        // StellarShellController.STELLAR_PAYLOAD_DESTINATION
        assertEquals("/data/local/tmp/preload.so", PayloadLaunch.REMOTE_DESTINATION)
        assertEquals("0755", PayloadLaunch.MODE)
    }

    @Test
    fun commandQuotesDestinationWithSpaces() {
        val check = PayloadLaunch.commandLine(
            preloadEntry(),
            "/data/local/tmp/my payload.so",
        )
        assertTrue(check is PayloadCommandCheck.Ok)
        assertEquals(
            "LD_PRELOAD='/data/local/tmp/my payload.so' /system/bin/id",
            (check as PayloadCommandCheck.Ok).commandLine,
        )
    }

    @Test
    fun executableDefaultCommandIsTheBinaryItself() {
        val plan = PayloadLaunch.plan(
            preloadEntry(command = PayloadLaunch.DEFAULT_EXEC_COMMAND, kind = PayloadKind.Executable),
            "/data/local/tmp/libdfroot.so",
        )
        assertTrue(plan.isReady)
        assertEquals("/data/local/tmp/libdfroot.so", plan.commandLine)
        assertEquals(
            listOf("sh", "-c", "/data/local/tmp/libdfroot.so 2>&1"),
            plan.execArgv,
        )
    }

    @Test
    fun planHasFourStepsInOrder() {
        val plan = PayloadLaunch.plan(preloadEntry(), "/data/local/tmp/preload.so")
        assertTrue(plan.isReady)
        assertEquals(4, plan.steps.size)
        assertEquals(listOf("sh", "-c", "cat > /data/local/tmp/preload.so"), plan.installArgv)
        assertEquals(listOf("sh", "-c", "chmod 0755 /data/local/tmp/preload.so"), plan.chmodArgv)
        assertEquals(
            listOf("sh", "-c", "[ -f /data/local/tmp/preload.so ] && [ -x /data/local/tmp/preload.so ]"),
            plan.verifyArgv,
        )
        assertEquals(3, plan.execArgv.size)
        assertEquals("sh", plan.execArgv[0])
        assertEquals("-c", plan.execArgv[1])
        assertTrue(plan.execArgv[2].endsWith("2>&1"))
    }

    @Test
    fun missingPlaceholderIsRejected() {
        val check = PayloadLaunch.commandLine(preloadEntry(command = "/system/bin/id"), "/x.so")
        assertEquals(
            PayloadCommandIssue.MissingPlaceholder,
            (check as PayloadCommandCheck.Invalid).issue,
        )
    }

    @Test
    fun emptyTemplateIsRejected() {
        val check = PayloadLaunch.commandLine(preloadEntry(command = "   "), "/x.so")
        assertEquals(PayloadCommandIssue.Empty, (check as PayloadCommandCheck.Invalid).issue)
    }

    @Test
    fun semicolonAndBackgroundAndOrAreRejected() {
        listOf(
            "LD_PRELOAD=<payload> /system/bin/id; reboot",
            "LD_PRELOAD=<payload> /system/bin/id & reboot",
            "LD_PRELOAD=<payload> /system/bin/id || reboot",
            "LD_PRELOAD=<payload> /system/bin/id\nreboot",
        ).forEach { template ->
            val check = PayloadLaunch.commandLine(preloadEntry(command = template), "/x.so")
            assertTrue(
                "应当拒绝：" + template,
                check is PayloadCommandCheck.Invalid &&
                    (check as PayloadCommandCheck.Invalid).issue == PayloadCommandIssue.ForbiddenToken,
            )
        }
    }

    @Test
    fun singlePipeAndPlainRedirectAreAllowed() {
        // 参考实现的 validateCommand 允许单个管道 / 重定向（只禁 ; & || 换行）
        assertTrue(
            PayloadLaunch.commandLine(
                preloadEntry(command = "LD_PRELOAD=<payload> /system/bin/id > /data/local/tmp/out"),
                "/x.so",
            ) is PayloadCommandCheck.Ok,
        )
        assertTrue(
            PayloadLaunch.commandLine(
                preloadEntry(command = "LD_PRELOAD=<payload> /system/bin/id | /system/bin/cat"),
                "/x.so",
            ) is PayloadCommandCheck.Ok,
        )
    }

    @Test
    fun redirectWithAmpersandIsRejectedLikeTheReference() {
        // `2>&1` 里带 `&`：参考实现的 validateCommand 把 `&` 列为禁止分隔符，
        // 所以这条路也不放行（宁可少一个便利写法，也不要一个能拼 `&` 的入口）。
        val check = PayloadLaunch.commandLine(
            preloadEntry(command = "LD_PRELOAD=<payload> /system/bin/id 2>&1"),
            "/x.so",
        )
        assertEquals(
            PayloadCommandIssue.ForbiddenToken,
            (check as PayloadCommandCheck.Invalid).issue,
        )
    }

    @Test
    fun tooLongTemplateIsRejected() {
        val long = "LD_PRELOAD=<payload> /system/bin/id " + "a".repeat(PayloadLaunch.MAX_COMMAND_BYTES)
        val check = PayloadLaunch.commandLine(preloadEntry(command = long), "/x.so")
        assertEquals(PayloadCommandIssue.TooLong, (check as PayloadCommandCheck.Invalid).issue)
    }

    @Test
    fun invalidTemplateYieldsEmptyExecArgv() {
        val plan = PayloadLaunch.plan(preloadEntry(command = "rm -rf /"), "/x.so")
        assertFalse(plan.isReady)
        assertEquals(emptyList<List<String>>(), plan.execArgv)
        // 前置的写入 / chmod 步骤还在（页面据此也能把「为什么没执行」讲清楚）
        assertEquals(3, plan.steps.size)
    }
}
