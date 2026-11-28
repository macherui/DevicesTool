package com.machrui.devicestool.flash

import com.machrui.devicestool.logging.AppLog
import java.util.concurrent.TimeUnit

/** AppLog 的 tag：开发者选项这条链路的读 / 写 / 校验结果都挂它。 */
private const val TAG = "developer"

/**
 * 开发者选项的开关所在的 settings 命名空间。
 *
 * AOSP 的 `Settings.Global.DEVELOPMENT_SETTINGS_ENABLED` / `ADB_ENABLED` / `ADB_WIFI_ENABLED`
 * 全在 `global` 这张表里。早先这里还有一个 `SettingsNamespace` 枚举（secure / global / system），
 * 它是为「枚举整张表、在 secure 里找 MIUI 私有的『USB 调试（安全设置）』key」而存在的；
 * 那个功能已经整体删除，枚举与命名空间也就没有第二个使用者——只剩 global 一个值，
 * 直接拍平成常量，`settings list` 的全量枚举能力一并删掉（进一次设置页因此少 2 次 su 调用）。
 */
const val SETTINGS_NAMESPACE: String = "global"

/** 一个 settings 项的定位；命名空间见 [SETTINGS_NAMESPACE]。 */
data class SettingsKey(val key: String) {

    /** 完整名（如 `global/adb_enabled`），日志 / Snackbar 里一行一条。 */
    val qualified: String get() = "$SETTINGS_NAMESPACE/$key"
}

/**
 * 开发者选项卡片上的三个开关。
 *
 * 三个 key 都是 AOSP 全局设置，名字稳定、值就是 1/0 —— 不需要任何「候选表 / 关键字匹配 /
 * 全量枚举」来猜它们的名字。
 */
object DeveloperKeys {

    /** 开发者选项总开关。 */
    val developmentSettings = SettingsKey("development_settings_enabled")

    /** USB 调试（`Settings.Global.ADB_ENABLED`）。 */
    val usbDebugging = SettingsKey("adb_enabled")

    /**
     * 无线调试（`Settings.Global.ADB_WIFI_ENABLED`）。
     *
     * 真机（Xiaomi 13 Pro / HyperOS）上 `settings list global | grep -i adb` 的命中之一：
     * key 稳定、值就是 1/0，读 / 写 / 读回校验与 [usbDebugging] 完全同一套流程。
     */
    val wifiDebugging = SettingsKey("adb_wifi_enabled")
}

/**
 * settings 命令构造（纯函数，单测直接断言字符串）。
 *
 * key 来自上面的常量，照理不会有怪字符；这里仍做一次白名单校验，
 * 因为这些字符串最终会进 `su -c` 的命令行，一个空格或引号就能把命令拆坏。
 */
object SettingsCommand {

    /** 允许出现在 key 里的字符：字母、数字、下划线、点。 */
    private val SAFE_KEY = Regex("[A-Za-z0-9_.]+")

    /** `settings get global <key>` */
    fun read(key: SettingsKey): List<String> =
        listOf("settings", "get", SETTINGS_NAMESPACE, requireSafeKey(key.key))

    /** `settings put global <key> <1|0>` */
    fun write(key: SettingsKey, on: Boolean): List<String> =
        listOf("settings", "put", SETTINGS_NAMESPACE, requireSafeKey(key.key), value(on))

    /** 开关值 → settings 里存的字符串。 */
    fun value(on: Boolean): String = if (on) "1" else "0"

    /** 命令的 shell 形态（如 `settings put global adb_enabled 1`），诊断与单测都用它。 */
    fun shell(command: List<String>): String = command.joinToString(" ")

    private fun requireSafeKey(key: String): String {
        require(SAFE_KEY.matches(key)) { "非法的 settings key: $key" }
        return key
    }
}

/**
 * `settings get` 的原样输出 → 布尔值。
 *
 * 只认 `1` / `0`。`null`（key 不存在）、空行、以及 ROM 打回的异常文本一律算「未知」——
 * 绝不把「读不到」当成「关闭」：那会让开关回弹到一个假值，用户以为关掉了、实际还开着。
 */
fun parseSettingsBool(raw: String?): Boolean? = when (raw?.trim()) {
    "1" -> true
    "0" -> false
    else -> null
}

/** 一次 shell 调用的结果：退出码 + 合并后的标准输出/错误。 */
data class ShellOutcome(val exitCode: Int, val output: String) {

    /** 退出码为 0 才算成功。 */
    val succeeded: Boolean get() = exitCode == 0
}

/** shell 执行器（可注入：单测用假实现替换真实进程，见 DeveloperSettingsTest）。 */
fun interface CommandRunner {
    fun run(command: List<String>): ShellOutcome
}

/** 把一条命令包成 `su -c "<一整条 shell>"`；整条命令必须是一个 argv 元素，不能让 sh 再拆一次。 */
fun suShell(script: String): List<String> = listOf("su", "-c", script)

/**
 * 真实执行器：直接跑 argv。
 *
 * **必须带超时**：设备上没有 su、或 su 停在「是否授予权限」的提示上时，进程不会自己退出，
 * 直接 `waitFor` 会把设置页卡死。超时按失败处理（exit = -1），与 FlasherRepository.runSu 一致。
 */
class ProcessCommandRunner(
    private val timeoutSeconds: Long = TIMEOUT_SECONDS,
) : CommandRunner {

    override fun run(command: List<String>): ShellOutcome {
        val startedAt = System.currentTimeMillis()
        // 只记 argv 与耗时：命令本身是 settings get/put、stop adbd 这类固定串，不含用户数据
        AppLog.debug(TAG, "shell 执行 argv=" + command)
        val process = try {
            ProcessBuilder(command).redirectErrorStream(true).start()
        } catch (t: Throwable) {
            AppLog.error(TAG, "shell 启动失败 err=" + (t.message ?: ""))
            return ShellOutcome(-1, t.message ?: "${command.firstOrNull() ?: "command"}: 无法启动")
        }
        val output = StringBuilder()
        val sink = Thread {
            runCatching {
                process.inputStream.bufferedReader().forEachLine { line ->
                    synchronized(output) { output.append(line).append('\n') }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        val finished = runCatching { process.waitFor(timeoutSeconds, TimeUnit.SECONDS) }.getOrDefault(false)
        if (!finished) {
            runCatching { process.destroyForcibly() }
            runCatching { sink.join(500) }
            val text = synchronized(output) { output.toString() }
            AppLog.error(TAG, "shell 超时 " + timeoutSeconds + "s（多半是没授予 root）")
            return ShellOutcome(-1, text + "\n(超时 ${timeoutSeconds}s 未返回，可能是没有授予 root 权限)")
        }
        runCatching { sink.join(500) }
        val exit = runCatching { process.exitValue() }.getOrDefault(-1)
        AppLog.debug(TAG, "shell 结束 exit=" + exit + " 耗时=" + (System.currentTimeMillis() - startedAt) + "ms")
        return ShellOutcome(exit, synchronized(output) { output.toString() })
    }

    private companion object {
        /** 单条 settings 命令的最长等待：授权提示 / 无 su 时不再无限阻塞。 */
        const val TIMEOUT_SECONDS = 5L
    }
}

/** 读一个设置项的结果。 */
sealed interface SettingsRead {

    /** 读到了可判定的值：[raw] 是原样输出，[on] 是解析结果。 */
    data class Value(val raw: String, val on: Boolean) : SettingsRead

    /** 命令跑通了但值不可判定：key 不存在（`null`）/ 空 / ROM 打回的异常文本。 */
    data class Unknown(val raw: String?) : SettingsRead

    /** 命令没跑起来（没有 su、被拒、超时）。 */
    data class Unavailable(val message: String) : SettingsRead
}

/** 写一个开关的结果。 */
sealed interface SwitchOutcome {

    /** 写入并读回校验一致；[key] 是真正写下去的那一个。 */
    data class Ok(val key: SettingsKey? = null) : SwitchOutcome

    /** 没有 root 权限，写不了（连尝试都不做）。 */
    data object NeedsRoot : SwitchOutcome

    /** 写入 / 校验失败，[message] 是具体原因（原样命令输出，直接给 Snackbar 用）。 */
    data class Failed(val message: String) : SwitchOutcome
}

/**
 * 开发者选项的读写实现。
 *
 * 读：**不需要 root**——有 root 的机器走 su 更准，没有 root 也有机会用应用身份读到；
 * 两条通道都在 [read] 里按「先准后全」的顺序试过。
 * 写：必须 root，写完立刻**读回校验**，读回值不等于目标值就算失败——ROM 把写入静默丢掉时，
 * 只有读回才看得见。
 *
 * @param rootAvailable 是否已授予 root（用 lambda：设置页一次组合期里状态会从「检测中」变成「已授权」）
 * @param runner 命令执行器，单测注入假实现
 */
class DeveloperSettings(
    private val rootAvailable: () -> Boolean = { false },
    private val runner: CommandRunner = ProcessCommandRunner(),
) {

    /**
     * 读一个 key。
     *
     * 有 root 时先走 su（最准），没 root 时先试应用身份。两条通道的取舍：
     *  - su 跑通了却读到 `null`：那就是真的没有这一项，不再拿应用身份试一遍（省一次进程）；
     *  - 应用身份读到 `null` / 被拒：多半是 SELinux 不给普通应用读 settings 表，回退到 su 再试一次。
     */
    fun read(key: SettingsKey): SettingsRead {
        val preferRoot = rootAvailable()
        val first = readChannel(key, preferRoot)
        if (first is SettingsRead.Value) return first
        if (preferRoot && first !is SettingsRead.Unavailable) return first
        val second = readChannel(key, !preferRoot)
        return when (second) {
            is SettingsRead.Value -> second
            is SettingsRead.Unknown -> second
            // 回退通道也起不来：报第一通道的原因，它更贴近「为什么读不到」
            is SettingsRead.Unavailable -> first
        }
    }

    /** 只走一条通道读一次。 */
    private fun readChannel(key: SettingsKey, viaRoot: Boolean): SettingsRead {
        val outcome = runner.run(commandFor(viaRoot, SettingsCommand.read(key)))
        AppLog.debug(
            TAG,
            "读取 " + key.qualified + " viaRoot=" + viaRoot + " exit=" + outcome.exitCode +
                " out=" + AppLog.preview(outcome.output, 60),
        )
        if (!outcome.succeeded) {
            return SettingsRead.Unavailable(
                outcome.output.trim().ifEmpty { "settings get 失败（exit=${outcome.exitCode}）" },
            )
        }
        val on = parseSettingsBool(outcome.output)
        if (on != null) return SettingsRead.Value(outcome.output.trim(), on)
        return SettingsRead.Unknown(outcome.output.trim().let { if (it.isEmpty()) null else it })
    }

    /**
     * 写入并读回校验。
     *
     * 没有 root 直接返回 [SwitchOutcome.NeedsRoot]，**不启动任何进程**（避免在无 su 的机器上白等 5 秒）。
     */
    fun setEnabled(key: SettingsKey, on: Boolean): SwitchOutcome {
        if (!rootAvailable()) return SwitchOutcome.NeedsRoot
        AppLog.debug(TAG, "写入 " + key.qualified + "=" + SettingsCommand.value(on))
        val write = runner.run(suShell(SettingsCommand.shell(SettingsCommand.write(key, on))))
        if (!write.succeeded) {
            AppLog.error(
                TAG,
                "写入失败 " + key.qualified + " exit=" + write.exitCode +
                    " out=" + AppLog.preview(write.output, 80),
            )
            return SwitchOutcome.Failed(
                write.output.trim().ifBlank { "settings put 失败（exit=${write.exitCode}）" },
            )
        }
        val verify = read(key)
        val outcome = when (verify) {
            is SettingsRead.Value -> if (verify.on == on) {
                SwitchOutcome.Ok(key)
            } else {
                SwitchOutcome.Failed("写入后读回仍为 ${verify.raw}（期望 ${SettingsCommand.value(on)}）")
            }

            is SettingsRead.Unknown ->
                SwitchOutcome.Failed("写入后读不到该设置项（settings get 返回 ${verify.raw ?: "空"}）")

            is SettingsRead.Unavailable -> SwitchOutcome.Failed("写入后校验失败：${verify.message}")
        }
        AppLog.info(
            TAG,
            "写入校验 " + key.qualified + " 期望=" + SettingsCommand.value(on) +
                " 读回=" + verify.snapshot().raw + " 结果=" + outcome,
        )
        return outcome
    }

    /**
     * 重启 adbd（`stop adbd; start adbd`）。
     *
     * 只有改了 [DeveloperKeys.usbDebugging] 之后才有必要：部分 ROM 的 adbd 不会自己重新读
     * `adb_enabled`，重启一次 USB 调试才会真正生效。
     */
    fun restartAdbd(): SwitchOutcome {
        if (!rootAvailable()) return SwitchOutcome.NeedsRoot
        val outcome = runner.run(suShell(ADBD_RESTART))
        AppLog.info(TAG, "重启 adbd exit=" + outcome.exitCode)
        return if (outcome.succeeded) {
            SwitchOutcome.Ok()
        } else {
            SwitchOutcome.Failed(outcome.output.trim().ifBlank { "stop adbd 失败（exit=${outcome.exitCode}）" })
        }
    }

    private fun commandFor(viaRoot: Boolean, command: List<String>): List<String> =
        if (viaRoot) suShell(SettingsCommand.shell(command)) else command

    companion object {
        /** 重启 adbd 的 shell 片段：`;` 必须在同一个 `su -c` 字符串里，拆成 argv 就变成两个命令了。 */
        const val ADBD_RESTART = "stop adbd; start adbd"
    }
}

/** 单个开关的快照：settings get 的原样值 + 解析结果。 */
data class SwitchSnapshot(val raw: String? = null, val on: Boolean? = null) {

    /** 控件位置：只在读到 1 时才是「开」。 */
    val checked: Boolean get() = on == true
}

/**
 * 设置页「开发者选项」卡片的整块状态（纯数据，可单测）。
 *
 * 三个开关 + 一个「重启 adbd」入口，与卡片上的四行一一对应。
 */
data class DeveloperOptionsState(
    val development: SwitchSnapshot = SwitchSnapshot(),
    val usbDebugging: SwitchSnapshot = SwitchSnapshot(),
    val wifiDebugging: SwitchSnapshot = SwitchSnapshot(),
)

/** 读结果 → 单开关快照。 */
fun SettingsRead.snapshot(): SwitchSnapshot = when (this) {
    is SettingsRead.Value -> SwitchSnapshot(raw, on)
    is SettingsRead.Unknown -> SwitchSnapshot(raw, null)
    is SettingsRead.Unavailable -> SwitchSnapshot(null, null)
}

/** 进入设置页时读一次三个开关（读不需要 root，写入才需要）。 */
fun readDeveloperOptions(settings: DeveloperSettings): DeveloperOptionsState {
    val development = settings.read(DeveloperKeys.developmentSettings)
    val usb = settings.read(DeveloperKeys.usbDebugging)
    val wifi = settings.read(DeveloperKeys.wifiDebugging)
    return DeveloperOptionsState(
        development = development.snapshot(),
        usbDebugging = usb.snapshot(),
        wifiDebugging = wifi.snapshot(),
    )
}
