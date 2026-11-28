package com.machrui.devicestool.flash

import android.util.Log
import com.machrui.devicestool.logging.AppLog
import java.io.File
import java.util.concurrent.TimeUnit

/** 应用内日志的 tag（与 Ak3Flasher 同一个 flash tag）。 */
private const val TAG = "flash"

/** logcat 的 tag：真机上 `adb logcat -s BootloaderProbe` 就能直接看到判定结论。 */
private const val LOGCAT_TAG = "BootloaderProbe"

/**
 * Bootloader 解锁状态。
 *
 * [SpoofedUnlocked] 是这次修复引入的「冲突态」：root 模块（resetprop 一类）改写 `ro.*` 属性后，
 * getprop 会撒谎说「已锁定」，但内核启动参数 `/proc/bootconfig` 它改不到 ——
 * 内核说 orange 就是 orange，这台机器其实能刷。判定优先级见 [BootloaderProbe]。
 */
enum class BootloaderState {
    /** 已解锁：允许刷写分区。 */
    Unlocked,

    /** 已锁定：拒绝刷写（写了也可能被 AVB 拒绝启动）。 */
    Locked,

    /** 读不到（部分 ROM / 内核隐藏了这些信号）：允许刷写但给出警告。 */
    Unknown,

    /** 内核说已解锁、系统属性却说已锁定：属性被伪装过 → 按「已解锁」放行。 */
    SpoofedUnlocked;

    /** 只有**确认为锁定**才拦刷写；[Unknown] / [SpoofedUnlocked] 都放行（由 UI 说明风险）。 */
    val blocksFlashing: Boolean get() = this == Locked

    /** 是否算「已解锁」（含属性被伪装的情况）。 */
    val isUnlocked: Boolean get() = this == Unlocked || this == SpoofedUnlocked
}

/** 判定依据，可信度从高到低。 */
enum class BootloaderSource {
    /** `/proc/bootconfig`：内核 bootconfig，权威（属性伪装改不到）。 */
    Bootconfig,

    /** `/proc/cmdline`：老内核没有 bootconfig 时的兜底（同样是内核启动参数）。 */
    Cmdline,

    /** getprop 三个属性：可被 resetprop 类模块伪装，只在两个内核入口都读不到时才用。 */
    Properties,

    /** 一条都读不到。 */
    None,
}

/** 一次 Bootloader 探测的结果：[state] 为判定，[detail] 为原始判据，便于排查。 */
data class BootloaderInfo(
    val state: BootloaderState,
    val detail: String = "",
    /** 判定依据（bootconfig / cmdline / 属性 / 都没有）。 */
    val source: BootloaderSource = BootloaderSource.None,
    /** 系统属性与内核结论冲突：属性被 resetprop 类模块伪装过。 */
    val spoofed: Boolean = state == BootloaderState.SpoofedUnlocked,
) {
    val canFlash: Boolean get() = !state.blocksFlashing
}

/**
 * 读内核启动参数文件（`/proc/bootconfig`、`/proc/cmdline`）的抽象。
 *
 * 抽成接口只为一件事：判定逻辑要能在**纯 JVM 单测**里跑 —— 单测机上没有这两个文件。
 * 生产实现是 [ProcBootloaderReader]，单测传假实现（见 `BootloaderBootconfigTest`）。
 */
interface BootloaderFileReader {
    /** 读整个文件；读不到返回 null（实现不得向外抛异常）。 */
    fun read(path: String): String?
}

/**
 * 生产实现：**先按普通身份读，失败再用 `su -c cat` 兜底（5s 超时）**。
 *
 * `/proc/bootconfig` 与 `/proc/cmdline` 对普通应用本来就可读（不需要 root），
 * 但个别 ROM 的 SELinux 策略会挡掉 `/proc/bootconfig`（返回 EACCES），这时退到 root 兜底。
 */
object ProcBootloaderReader : BootloaderFileReader {

    /** su 兜底的死线：su 授权提示会一直不返回，必须给它一个死线（否则探测会卡住界面）。 */
    const val SU_TIMEOUT_MS: Long = 5_000L

    override fun read(path: String): String? = readDirect(path) ?: readViaSu(path)

    /** 普通身份读（应用进程自己的权限，不需要 root）。 */
    fun readDirect(path: String): String? = runCatching {
        File(path).readText()
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /** root 兜底：`su -c cat <path>`，[SU_TIMEOUT_MS] 超时。su 不存在 / 未授权 / 超时都返回 null。 */
    fun readViaSu(path: String): String? = runCatching {
        val process = ProcessBuilder("su", "-c", "cat " + path).redirectErrorStream(true).start()
        val body = process.inputStream.bufferedReader().use { it.readText() }
        if (!process.waitFor(SU_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
            runCatching { process.destroy() }
            return@runCatching null
        }
        if (process.exitValue() != 0) null else body
    }.getOrNull()?.takeIf { it.isNotBlank() }
}

/**
 * Bootloader 解锁探测。
 *
 * ## 判定优先级（**内核信号压过系统属性**）
 *
 *  1. `/proc/bootconfig` 里的 `androidboot.verifiedbootstate`（格式是 `key = "value"`）——
 *     这是内核启动参数，root 模块的 resetprop 改不到，是这里的权威信号；
 *  2. 老内核没有 bootconfig 时，退回 `/proc/cmdline` 里的 `androidboot.verifiedbootstate=`；
 *  3. 两个内核入口都读不到，才退回 getprop 三个属性（[PROPS]，**可被伪装**）。
 *
 * 取值含义：`orange` / `yellow` → 已解锁；`green` → 已锁定；`red` → 校验失败（异常，
 * 既不当解锁也不当锁定 → [BootloaderState.Unknown]，放行但警告）。
 *
 * ## 冲突检测
 *
 * getprop 与内核结论不一致时**以内核为准**，并把 [BootloaderInfo.spoofed] 置 true。
 * 真机案例（Xiaomi 13 Pro / nuwa）：`ro.boot.flash.locked=1`、`ro.secureboot.lockstate=locked`、
 * `ro.boot.verifiedbootstate=green`，而 bootconfig 仍是 `androidboot.verifiedbootstate = "orange"`
 * —— 属性被 resetprop 类模块伪装成了「已锁定」，只有内核参数说了真话。
 *
 * 解析与判定全是纯函数（[findBootconfigValue] / [findCmdlineValue] /
 * [stateOfVerifiedBootState] / [evaluate] / [resolve] / [detect]），单测直接钉住优先级。
 */
object BootloaderProbe {

    const val PROP_FLASH_LOCKED = "ro.boot.flash.locked"
    const val PROP_VERIFIED_BOOT_STATE = "ro.boot.verifiedbootstate"
    const val PROP_LOCK_STATE = "ro.secureboot.lockstate"

    /** 需要读取的属性名（顺序即判定优先级）。 */
    val PROPS = listOf(PROP_FLASH_LOCKED, PROP_VERIFIED_BOOT_STATE, PROP_LOCK_STATE)

    /** 内核启动参数里的键名（bootconfig 与 cmdline 同名）。 */
    const val KEY_VERIFIED_BOOT_STATE = "androidboot.verifiedbootstate"

    /** 内核 bootconfig（新内核都有，比系统属性可信）。 */
    const val BOOTCONFIG_PATH = "/proc/bootconfig"

    /** 内核命令行（老内核没有 bootconfig 时的兜底）。 */
    const val CMDLINE_PATH = "/proc/cmdline"

    // ------------------------------------------------------------------ 解析

    /**
     * 在 bootconfig 文本里找 [key] 的取值。
     *
     * 格式是 `key = "value"`（等号两侧有空格、值带引号）：去掉引号与空白后返回 `orange`。
     * 注释行（`#`）与 `key.foo = ...` 这类前缀相同的键都不会误命中；找不到返回 null。
     */
    fun findBootconfigValue(text: String?, key: String = KEY_VERIFIED_BOOT_STATE): String? {
        if (text.isNullOrBlank()) return null
        // lineSequence 顺带处理 CRLF：回车符会被 trim 掉
        text.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || !line.contains('=')) return@forEach
            if (line.substringBefore('=').trim() != key) return@forEach
            unquote(line.substringAfter('='))?.let { return it }
        }
        return null
    }

    /**
     * 在 `/proc/cmdline` 里找 `key=` 的取值。
     *
     * cmdline 是空格分隔的 `key=value` 列表，值一般不带引号，但也容忍 `key="value"` 的写法。
     */
    fun findCmdlineValue(text: String?, key: String = KEY_VERIFIED_BOOT_STATE): String? {
        if (text.isNullOrBlank()) return null
        text.split(' ', '\t', '\n', '\r').forEach { token ->
            val item = token.trim()
            if (!item.startsWith(key + "=")) return@forEach
            unquote(item.substring(key.length + 1))?.let { return it }
        }
        return null
    }

    /**
     * `androidboot.verifiedbootstate` 的取值 → 判定；null = 不认识这个值（调用方继续往下找）。
     *
     * [BootloaderState.Unknown] 只用于 `red`：校验失败是「异常」，不能当锁定（可能其实能刷），
     * 也不能当解锁放行 —— 上层按 Unknown 处理（放行 + 警告）。
     */
    fun stateOfVerifiedBootState(raw: String?): BootloaderState? = when (raw?.trim()?.lowercase()) {
        "orange", "yellow" -> BootloaderState.Unlocked
        "green" -> BootloaderState.Locked
        "red" -> BootloaderState.Unknown
        else -> null
    }

    // ------------------------------------------------------------------ 判定

    /**
     * 纯判定：只看 getprop 三个属性（[resolve] 的最后一层兜底，也是老版本的行为）。
     *
     *  - `ro.boot.flash.locked`：`1` = 锁定、`0` = 已解锁（最直接，AVB 设备都有）；
     *  - `ro.boot.verifiedbootstate`：`orange`/`yellow` = 已解锁、`green` = 锁定，
     *    `red`（校验失败）不下结论、继续看第三条；
     *  - `ro.secureboot.lockstate`：`locked` / `unlocked`（老设备）。
     */
    fun evaluate(props: Map<String, String>): BootloaderState {
        props[PROP_FLASH_LOCKED]?.trim()?.lowercase()?.let { value ->
            when (value) {
                "0" -> return BootloaderState.Unlocked
                "1" -> return BootloaderState.Locked
            }
        }
        val fromVerified = stateOfVerifiedBootState(props[PROP_VERIFIED_BOOT_STATE])
        if (fromVerified == BootloaderState.Unlocked || fromVerified == BootloaderState.Locked) {
            return fromVerified
        }
        props[PROP_LOCK_STATE]?.trim()?.lowercase()?.let { value ->
            when (value) {
                "unlocked" -> return BootloaderState.Unlocked
                "locked" -> return BootloaderState.Locked
            }
        }
        return BootloaderState.Unknown
    }

    /**
     * 全量判定（纯函数）：内核信号 → 属性信号；冲突时**以内核为准**并标记 spoofed。
     *
     * @param props getprop 读到的属性（空 map = 一条都读不到）
     * @param bootconfig `/proc/bootconfig` 全文（null = 读不到）
     * @param cmdline `/proc/cmdline` 全文（null = 读不到）
     */
    fun resolve(
        props: Map<String, String>,
        bootconfig: String? = null,
        cmdline: String? = null,
    ): BootloaderInfo {
        val kernel = bootconfigVerdict(bootconfig) ?: cmdlineVerdict(cmdline)
        val propsState = evaluate(props)
        val propsDetail = detailOfProps(props)
        if (kernel == null) {
            // 两个内核入口都没有：退回属性（可能被伪装，但这里没有别的证据可用）
            return BootloaderInfo(
                state = propsState,
                detail = "bootconfig=-, cmdline=-, props: " + propsDetail,
                source = if (propsState == BootloaderState.Unknown) BootloaderSource.None else BootloaderSource.Properties,
            )
        }
        val conflict = propsState != BootloaderState.Unknown && propsState != kernel.state
        return BootloaderInfo(
            state = if (conflict && kernel.state == BootloaderState.Unlocked) {
                BootloaderState.SpoofedUnlocked
            } else {
                kernel.state
            },
            detail = kernel.source.name.lowercase() + ": " + KEY_VERIFIED_BOOT_STATE + "=" + kernel.raw +
                ", props: " + propsDetail,
            source = kernel.source,
            spoofed = conflict,
        )
    }

    /**
     * 一次判定：只读需要的内核入口（bootconfig 能下结论时不再读 cmdline）+ 属性。
     *
     * 单测传假的 [BootloaderFileReader] 就能把「读不到 bootconfig 时退回 cmdline」钉住。
     */
    fun detect(reader: BootloaderFileReader, props: Map<String, String>): BootloaderInfo {
        val bootconfig = reader.read(BOOTCONFIG_PATH)
        val cmdline = if (bootconfigVerdict(bootconfig) == null) reader.read(CMDLINE_PATH) else null
        return resolve(props = props, bootconfig = bootconfig, cmdline = cmdline)
    }

    /** 生产入口：读两个内核入口 + getprop，记一行日志（应用日志 + logcat）后返回判定。 */
    fun read(reader: BootloaderFileReader = ProcBootloaderReader): BootloaderInfo {
        val info = detect(reader, readProps())
        val line = "Bootloader 探测 " + info.detail + " → " + info.state +
            if (info.spoofed) "（系统属性与内核参数冲突：属性被伪装，以 bootconfig 为准）" else ""
        // 探测结论 + 判据一起记：判断「锁定 / 解锁 / 读不到 / 被伪装」时看这一行就够
        AppLog.info(TAG, line)
        // logcat 同步打一份：真机上 `adb logcat -s BootloaderProbe` 就能看到结论
        runCatching { Log.i(LOGCAT_TAG, line) }
        return info
    }

    // --------------------------------------------------------------- 内部实现

    /** 内核启动参数给出的判定。 */
    private data class Verdict(
        val source: BootloaderSource,
        val state: BootloaderState,
        val raw: String,
    )

    private fun bootconfigVerdict(text: String?): Verdict? {
        val raw = findBootconfigValue(text) ?: return null
        val state = stateOfVerifiedBootState(raw) ?: return null
        return Verdict(BootloaderSource.Bootconfig, state, raw)
    }

    private fun cmdlineVerdict(text: String?): Verdict? {
        val raw = findCmdlineValue(text) ?: return null
        val state = stateOfVerifiedBootState(raw) ?: return null
        return Verdict(BootloaderSource.Cmdline, state, raw)
    }

    /**
     * 三个属性的原值，拼成一行便于排查（读不到的记 `?`）。
     *
     * 用**完整属性名**：`ro.boot.flash.locked` 与 `ro.boot.verifiedbootstate` 只取末段会都变成
     * `locked` / `verifiedbootstate`，排查时反而看不出是哪个属性在撒谎。
     */
    private fun detailOfProps(props: Map<String, String>): String =
        PROPS.joinToString(", ") { name ->
            name + "=" + (props[name]?.ifBlank { "?" } ?: "?")
        }

    /** 去掉值两端的引号与空白：`"orange"` → `orange`；空值返回 null。 */
    private fun unquote(raw: String): String? {
        val value = raw.trim()
        val body = if (value.length >= 2 &&
            ((value.startsWith('"') && value.endsWith('"')) || (value.startsWith('\'') && value.endsWith('\'')))
        ) {
            value.substring(1, value.length - 1)
        } else {
            value
        }
        return body.trim().ifEmpty { null }
    }

    /** 一次 shell 读取三条属性（不需要 root：getprop 对普通应用可读）。 */
    private fun readProps(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val script = PROPS.joinToString("; ") { name -> "getprop " + name }
        val text = runCatching {
            val process = ProcessBuilder("sh", "-c", script).redirectErrorStream(true).start()
            val body = process.inputStream.bufferedReader().use { it.readText() }
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                runCatching { process.destroy() }
            }
            body
        }.getOrDefault("")
        val lines = text.split('\n')
        PROPS.forEachIndexed { index, name ->
            out[name] = lines.getOrNull(index)?.trim().orEmpty()
        }
        return out
    }
}
