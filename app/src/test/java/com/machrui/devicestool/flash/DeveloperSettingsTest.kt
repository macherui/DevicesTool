package com.machrui.devicestool.flash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 开发者选项（root 强制开关）的**纯 JVM** 单测：不启动真实进程、不需要 Robolectric。
 *
 * 钉住四件事：
 *  1. 命令构造——最终进 `su -c` 的字符串必须是 `settings put global adb_enabled 1`；
 *  2. 读回解析——只认 1 / 0，`null`、空行、ROM 的异常文本一律算「未知」，绝不冒充「关闭」；
 *  3. 无 root 分支——写操作直接返回 [SwitchOutcome.NeedsRoot] 且**不启动进程**；
 *  4. 卡片只剩四行（三个开关 + 重启 adbd），且三个 key 都能读、能写、能读回校验。
 *
 * 「USB 调试（安全设置）」的候选表 / 关键字匹配 / `settings list` 枚举已经整体删除，
 * 所以这里不再有「候选顺序」这类用例；反过来用 [readDeveloperOptionsReadsOnlyTheThreeSwitches]
 * 钉住「进一次设置页只读这三个 key，不做任何枚举」。
 */
/** 把 argv 还原成一眼能读的命令：`su -c "<cmd>"` 只留引号里的那段。 */
private fun flatten(command: List<String>): String =
    if (command.size == 3 && command[0] == "su" && command[1] == "-c") command[2]
    else SettingsCommand.shell(command)

class DeveloperSettingsTest {

    /** 假执行器：记录每次调用的 argv，并按调用序号返回预设结果。 */
    private class FakeShell(
        private val respond: (Int, String) -> ShellOutcome,
    ) : CommandRunner {

        /** 每次调用的原始 argv。 */
        val raw = mutableListOf<List<String>>()

        /** 每次调用的可读形态（把 `su -c "<cmd>"` 拆回里面的命令）。 */
        val calls: List<String> get() = raw.map(::flatten)

        override fun run(command: List<String>): ShellOutcome {
            val index = raw.size
            raw += command
            return respond(index, flatten(command))
        }
    }

    private fun readCommand(key: SettingsKey): String = SettingsCommand.shell(SettingsCommand.read(key))

    private fun writeCommand(key: SettingsKey, on: Boolean): String =
        SettingsCommand.shell(SettingsCommand.write(key, on))

    // ———— 1. 命令构造 ————

    @Test
    fun writeCommandIsTheLiteralSettingsPut() {
        // 需求里点名的这一条：settings put global adb_enabled 1
        assertEquals(
            "settings put global adb_enabled 1",
            SettingsCommand.shell(SettingsCommand.write(DeveloperKeys.usbDebugging, true)),
        )
        assertEquals(
            "settings put global adb_enabled 0",
            SettingsCommand.shell(SettingsCommand.write(DeveloperKeys.usbDebugging, false)),
        )
        assertEquals(
            "settings put global development_settings_enabled 1",
            SettingsCommand.shell(SettingsCommand.write(DeveloperKeys.developmentSettings, true)),
        )
        assertEquals(
            "settings put global adb_wifi_enabled 1",
            SettingsCommand.shell(SettingsCommand.write(DeveloperKeys.wifiDebugging, true)),
        )
    }

    @Test
    fun readCommandIsSettingsGet() {
        assertEquals(
            "settings get global adb_enabled",
            SettingsCommand.shell(SettingsCommand.read(DeveloperKeys.usbDebugging)),
        )
        assertEquals(
            listOf("settings", "get", "global", "development_settings_enabled"),
            SettingsCommand.read(DeveloperKeys.developmentSettings),
        )
    }

    @Test
    fun suWrappingKeepsOneShellString() {
        // su 只收一个 -c 参数：整条命令不能被拆成多个 argv
        assertEquals(
            listOf("su", "-c", "settings put global adb_enabled 1"),
            suShell("settings put global adb_enabled 1"),
        )
        // 重启 adbd 的两个命令必须在同一个 su 里，靠 ; 串联
        assertEquals(
            listOf("su", "-c", "stop adbd; start adbd"),
            suShell(DeveloperSettings.ADBD_RESTART),
        )
    }

    // ———— 2. 读回值解析 ————

    @Test
    fun parseSettingsBoolReadsOneAndZero() {
        assertEquals(true, parseSettingsBool("1"))
        assertEquals(false, parseSettingsBool("0"))
        // settings get 的输出带换行 / 空格
        assertEquals(true, parseSettingsBool("1\n"))
        assertEquals(false, parseSettingsBool(" 0 "))
    }

    @Test
    fun parseSettingsBoolTreatsEverythingElseAsUnknown() {
        val junk = listOf(null, "", "   ", "null", "2", "true", "Error: could not access the SettingsProvider")
        for (raw in junk) {
            assertNull("raw=$raw 不该被解析成开关值", parseSettingsBool(raw))
        }
    }

    @Test
    fun unknownValueNeverLooksLikeSwitchedOn() {
        // 「读不到」时控件必须是关的、并且值行显示「未知」，不能靠 on == false 蒙混
        assertFalse(SwitchSnapshot(raw = "null", on = null).checked)
        assertFalse(SwitchSnapshot().checked)
        assertTrue(SwitchSnapshot(raw = "1", on = true).checked)
    }

    // ———— 3. 无 root 分支 ————

    @Test
    fun withoutRootWritesAreRejectedBeforeAnyProcessStarts() {
        val shell = FakeShell { _, _ -> ShellOutcome(0, "1") }
        val settings = DeveloperSettings(rootAvailable = { false }, runner = shell)

        assertEquals(SwitchOutcome.NeedsRoot, settings.setEnabled(DeveloperKeys.usbDebugging, true))
        assertEquals(SwitchOutcome.NeedsRoot, settings.setEnabled(DeveloperKeys.wifiDebugging, true))
        assertEquals(SwitchOutcome.NeedsRoot, settings.restartAdbd())
        assertTrue("没有 root 时不该启动任何进程：${shell.calls}", shell.calls.isEmpty())
    }

    @Test
    fun readingFallsBackFromAppIdentityToSu() {
        // 没有 root：先按应用身份读（这张表多半读不到，返回 null），再回退到 su 通道
        val shell = FakeShell { index, _ -> if (index == 0) ShellOutcome(0, "null") else ShellOutcome(0, "1") }
        val settings = DeveloperSettings(rootAvailable = { false }, runner = shell)

        assertEquals(SettingsRead.Value("1", true), settings.read(DeveloperKeys.usbDebugging))
        assertEquals(listOf("settings", "get", "global", "adb_enabled"), shell.raw[0])
        assertEquals(listOf("su", "-c", "settings get global adb_enabled"), shell.raw[1])
    }

    // ———— 4. 写入 + 读回校验 ————

    @Test
    fun writeIsVerifiedByReadingBack() {
        val shell = FakeShell { _, command ->
            if (command.startsWith("settings put")) ShellOutcome(0, "") else ShellOutcome(0, "1\n")
        }
        val settings = DeveloperSettings(rootAvailable = { true }, runner = shell)

        assertEquals(SwitchOutcome.Ok(DeveloperKeys.usbDebugging), settings.setEnabled(DeveloperKeys.usbDebugging, true))
        assertEquals(
            listOf(writeCommand(DeveloperKeys.usbDebugging, true), readCommand(DeveloperKeys.usbDebugging)),
            shell.calls,
        )
    }

    @Test
    fun writeThatDoesNotStickIsReportedAsFailed() {
        // ROM 把写入静默丢掉：put 返回 0，读回还是 0 —— 只有读回校验能发现
        val shell = FakeShell { _, command ->
            if (command.startsWith("settings put")) ShellOutcome(0, "") else ShellOutcome(0, "0")
        }
        val outcome = DeveloperSettings(rootAvailable = { true }, runner = shell)
            .setEnabled(DeveloperKeys.usbDebugging, true)

        assertTrue("读回不一致必须判失败：$outcome", outcome is SwitchOutcome.Failed)
        assertTrue((outcome as SwitchOutcome.Failed).message.contains("读回仍为 0"))
    }

    @Test
    fun failedPutCarriesTheReasonAndSkipsVerification() {
        val shell = FakeShell { _, _ -> ShellOutcome(1, "java.lang.SecurityException: Permission denial") }
        val outcome = DeveloperSettings(rootAvailable = { true }, runner = shell)
            .setEnabled(DeveloperKeys.usbDebugging, false)

        assertTrue(outcome is SwitchOutcome.Failed)
        // Snackbar 要能说清原因，所以原样带上命令输出
        assertTrue((outcome as SwitchOutcome.Failed).message.contains("Permission denial"))
        // 写入就失败了，不该再多跑一次读回
        assertEquals(1, shell.calls.size)
    }

    // ———— 5. 卡片只剩四行：三个开关（可读写）+ 重启 adbd ————

    @Test
    fun theCardKeepsExactlyThreeKeys() {
        // 安全 ADB 的候选表已经删除：DeveloperKeys 里只有这三个固定 key
        assertEquals(
            listOf("development_settings_enabled", "adb_enabled", "adb_wifi_enabled"),
            listOf(
                DeveloperKeys.developmentSettings,
                DeveloperKeys.usbDebugging,
                DeveloperKeys.wifiDebugging,
            ).map { it.key },
        )
        // 三个都在 global 表里
        assertEquals(
            listOf(
                "global/development_settings_enabled",
                "global/adb_enabled",
                "global/adb_wifi_enabled",
            ),
            listOf(
                DeveloperKeys.developmentSettings.qualified,
                DeveloperKeys.usbDebugging.qualified,
                DeveloperKeys.wifiDebugging.qualified,
            ),
        )
    }

    @Test
    fun everyRemainingSwitchIsWritableAndVerifiable() {
        // 第四行是「重启 adbd」：没有 key，只有一条 shell；三个开关则读写都要正常
        val stored = mutableMapOf<String, String>()
        val shell = FakeShell { _, command ->
            when {
                command.startsWith("settings put") -> {
                    stored[command.split(" ")[3]] = command.substringAfterLast(' ')
                    ShellOutcome(0, "")
                }

                command.startsWith("settings get") -> ShellOutcome(0, stored[command.split(" ")[3]] ?: "0")
                else -> ShellOutcome(0, "null")
            }
        }
        val settings = DeveloperSettings(rootAvailable = { true }, runner = shell)

        for (key in listOf(
            DeveloperKeys.developmentSettings,
            DeveloperKeys.usbDebugging,
            DeveloperKeys.wifiDebugging,
        )) {
            assertEquals(SwitchOutcome.Ok(key), settings.setEnabled(key, true))
            assertEquals(SettingsRead.Value("1", true), settings.read(key))
        }
        // 一条 settings list 都没有：枚举能力随安全 ADB 一起删掉了
        assertTrue("不该再跑 settings list：${shell.calls}", shell.calls.none { it.startsWith("settings list") })
    }

    // ———— 6. 重启 adbd / 整页读取 ————

    @Test
    fun restartAdbdRunsStopAndStartThroughSu() {
        val shell = FakeShell { _, _ -> ShellOutcome(0, "") }
        assertEquals(SwitchOutcome.Ok(), DeveloperSettings(rootAvailable = { true }, runner = shell).restartAdbd())
        assertEquals(listOf(listOf("su", "-c", "stop adbd; start adbd")), shell.raw)
    }

    @Test
    fun restartAdbdFailureCarriesTheReason() {
        val shell = FakeShell { _, _ -> ShellOutcome(1, "stop: Operation not permitted") }
        val outcome = DeveloperSettings(rootAvailable = { true }, runner = shell).restartAdbd()
        assertTrue((outcome as SwitchOutcome.Failed).message.contains("Operation not permitted"))
    }

    @Test
    fun readDeveloperOptionsReadsOnlyTheThreeSwitches() {
        val shell = FakeShell { _, command ->
            when (command) {
                readCommand(DeveloperKeys.developmentSettings) -> ShellOutcome(0, "1")
                readCommand(DeveloperKeys.usbDebugging) -> ShellOutcome(0, "0")
                readCommand(DeveloperKeys.wifiDebugging) -> ShellOutcome(0, "1")
                else -> ShellOutcome(0, "null")
            }
        }
        val state = readDeveloperOptions(DeveloperSettings(rootAvailable = { true }, runner = shell))

        assertTrue(state.development.checked)
        assertEquals("1", state.development.raw)
        assertFalse(state.usbDebugging.checked)
        assertEquals("0", state.usbDebugging.raw)
        assertTrue(state.wifiDebugging.checked)
        assertEquals("1", state.wifiDebugging.raw)
        // 进一次页面**只读这三个 key**：没有 settings list、没有候选探测（原来要 2 次 su 枚举 + 5 次探测）
        assertEquals(
            listOf(
                readCommand(DeveloperKeys.developmentSettings),
                readCommand(DeveloperKeys.usbDebugging),
                readCommand(DeveloperKeys.wifiDebugging),
            ),
            shell.calls,
        )
    }
}
