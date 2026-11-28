package com.mahcrui.devicestool.logging

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 日志级别。**声明顺序即详细程度**（越靠后越啰嗦）：Off 什么都不记，Verbose 全记。
 * 过滤时按声明顺序比较（[ordinal]），不要拿 [id] 比大小。
 *
 * [id] 只用于持久化（[com.mahcrui.devicestool.data.AppSettings.logLevel]），编码沿用需求给定的
 * 「2 = Info」：Off=0、Error=1、Info=2、Warn=3、Debug=4、Verbose=5。
 * 也就是说 **id 与声明顺序不是同一套编号**，两者不要混用。
 */
enum class LogLevel(val id: Int) {
    Off(0),
    Error(1),
    Warn(3),
    Info(2),
    Debug(4),
    Verbose(5);

    /** 是否比 [other] 更啰嗦。 */
    fun isMoreVerboseThan(other: LogLevel): Boolean = ordinal > other.ordinal

    companion object {
        /** 默认级别：Info（只记 Error / Warn / Info）。 */
        val Default: LogLevel = Info

        fun fromId(id: Int): LogLevel = entries.firstOrNull { it.id == id } ?: Default

        /** 容忍大小写 / 前后空格的名字解析（设置页的单选列表用得到）。 */
        fun fromName(name: String?): LogLevel =
            entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) } ?: Default
    }
}

/**
 * 一条日志记录。
 *
 * @param timeMillis 记录时的墙上时间（毫秒）
 * @param level 级别；界面按它着色
 * @param tag 来源模块（romquery / flash / developer …）
 * @param message **已经脱敏**的消息
 */
data class LogEntry(
    val timeMillis: Long,
    val level: LogLevel,
    val tag: String,
    val message: String,
) {
    /** 单行展示 / 复制的形态：HH:mm:ss.SSS 级别 tag 消息。 */
    fun line(): String = formatLogTime(timeMillis) + " " + level.name + " " + tag + " " + message
}

/** 每条日志的时间戳格式（HH:mm:ss.SSS）；SimpleDateFormat 不是线程安全的，按线程各持一份。 */
private val LOG_TIME_FORMAT = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
}

private fun formatLogTime(millis: Long): String =
    (LOG_TIME_FORMAT.get() ?: SimpleDateFormat("HH:mm:ss.SSS", Locale.US)).format(Date(millis))

/**
 * 应用内日志：环形缓冲 + 级别过滤 + 自动脱敏。
 *
 * 设计取舍：
 *  - **不依赖 Android**：纯 JVM 对象（唯一例外是镜像到 logcat 的 `android.util.Log.println`，
 *    见 [logcatSink]），单测里可以直接跑（AppLogTest），也方便在 flash / romquery
 *    这些「纯逻辑」包里打点；
 *  - **同时进 logcat**：每条记录原样镜像一行 `AppLog` 到 logcat（内容与 [LogEntry.line] 完全一致，
 *    脱敏也一致），于是 `adb logcat -d | grep AppLog` 就能拿到应用内日志，不用用户手动复制；
 *  - **有上限**：默认 [DEFAULT_CAPACITY] 条，写满后丢最旧的一条——排查完不用管，内存不会长；
 *  - **线程安全**：su / 刷写线程、IO 线程、UI 线程都会写，全部经 [lock] 串行；
 *  - **默认脱敏**：token / cookie / 密码一类键值、以及 >=[LONG_TOKEN_MIN_LENGTH] 个连续字母数字
 *    （典型是 base64 的 serviceToken、密文）一律打码，日志可以放心复制给别人。
 *
 * 级别由 [com.mahcrui.devicestool.data.AppSettings.logLevel] 持久化，SettingsStore 在读设置 /
 * 改设置时调用 [setLevel] 同步到这里。
 */
object AppLog {

    /** 环形缓冲容量（条）。 */
    const val DEFAULT_CAPACITY: Int = 800

    /** logcat 的 tag：`adb logcat -d | grep AppLog` 一条命令就能把应用日志全捞出来。 */
    const val LOGCAT_TAG: String = "AppLog"

    /** 连续多少位字母数字算「长 token」需要打码。 */
    const val LONG_TOKEN_MIN_LENGTH: Int = 24

    /** 键值打码的占位符；长 token 另带长度（`<隐藏:36>`），方便判断「这是不是一整段密文」。 */
    const val MASK: String = "<隐藏>"

    private val lock = Any()
    private val buffer = ArrayDeque<LogEntry>(DEFAULT_CAPACITY)

    @Volatile
    private var threshold: LogLevel = LogLevel.Default

    /**
     * logcat 镜像的落点：默认就是 `android.util.Log.println(priority, "AppLog", 同一行内容)`。
     *
     * 抽成一个可替换的 lambda 有两个原因：
     *  1. 纯 JVM 单测里 `android.util.Log` 是空壳（调用即抛 `RuntimeException: not mocked`），
     *     第一次失败就把镜像关掉，不能每条日志都造一次异常；
     *  2. 单测要能断言「镜像收到的就是脱敏后的那一行」，换成记录器即可。
     */
    @Volatile
    var logcatSink: ((priority: Int, line: String) -> Unit)? = { priority, line ->
        Log.println(priority, LOGCAT_TAG, line)
    }
        set(value) {
            logcatBroken = false
            field = value
        }

    /** `android.util.Log` 已经证明不可用（纯 JVM 单测）：之后直接跳过镜像，不再抛异常。 */
    @Volatile
    private var logcatBroken = false

    /** 当前级别（[LogLevel.Off] 表示一条都不记）。 */
    val level: LogLevel get() = threshold

    /** 设置级别；改级别不会补记以前的日志（缓冲也不会被清空）。 */
    fun setLevel(level: LogLevel) {
        threshold = level
    }

    /** 持久化的 Int → 级别（SettingsStore 用）。 */
    fun setLevelById(id: Int) = setLevel(LogLevel.fromId(id))

    /**
     * 记一条。
     *
     * @param level 本条级别；比当前阈值更啰嗦的直接丢弃（[LogLevel.Off] 时全部丢弃）
     */
    fun log(level: LogLevel, tag: String, message: String) {
        val current = threshold
        if (current == LogLevel.Off || level.ordinal > current.ordinal) return
        val entry = LogEntry(
            timeMillis = System.currentTimeMillis(),
            level = level,
            tag = tag,
            message = redact(message),
        )
        synchronized(lock) {
            if (buffer.size >= DEFAULT_CAPACITY) buffer.removeFirst()
            buffer.addLast(entry)
        }
        // 同一条（已脱敏）内容同时进 logcat：真机上不用开日志页，adb 一条命令就能取到现场
        mirrorToLogcat(entry.level, entry.line())
    }

    /** Android 的日志优先级常量（VERBOSE=2 / DEBUG=3 / INFO=4 / WARN=5 / ERROR=6）。 */
    internal fun androidPriority(level: LogLevel): Int = when (level) {
        LogLevel.Off -> 0
        LogLevel.Error -> 6
        LogLevel.Warn -> 5
        LogLevel.Info -> 4
        LogLevel.Debug -> 3
        LogLevel.Verbose -> 2
    }

    /**
     * 把**已经脱敏**的一行镜像到 logcat（内容与 [LogEntry.line] 逐字符一致）。
     *
     * 纯 JVM 单测里 `android.util.Log` 是空壳：第一次抛就把 [logcatBroken] 打开，之后
     * 整条镜像路径直接短路——不能让「打日志」在单测里变成「每条日志造一个异常」。
     */
    private fun mirrorToLogcat(level: LogLevel, line: String) {
        if (logcatBroken) return
        val sink = logcatSink ?: return
        try {
            sink(androidPriority(level), line)
        } catch (t: Throwable) {
            logcatBroken = true
        }
    }

    fun error(tag: String, message: String) = log(LogLevel.Error, tag, message)

    fun warn(tag: String, message: String) = log(LogLevel.Warn, tag, message)

    fun info(tag: String, message: String) = log(LogLevel.Info, tag, message)

    fun debug(tag: String, message: String) = log(LogLevel.Debug, tag, message)

    fun verbose(tag: String, message: String) = log(LogLevel.Verbose, tag, message)

    /** 当前缓冲的一份快照（旧 → 新）。 */
    fun snapshot(): List<LogEntry> = synchronized(lock) { buffer.toList() }

    /** 全部日志拼成一段文本（「复制全部」用）。 */
    fun dump(): String = snapshot().joinToString("\n") { it.line() }

    /** 清空缓冲（不改变级别）。 */
    fun clear() = synchronized(lock) { buffer.clear() }

    /** 当前条数（单测 / 状态展示用）。 */
    val size: Int get() = synchronized(lock) { buffer.size }

    // ———— 脱敏 ————

    /** 需要整体打码的键名（小写比较）。 */
    private val SECRET_KEYS = listOf(
        "password", "passwd", "pwd",
        "servicetoken", "service_token", "passtoken", "pass_token",
        "ssecurity", "security", "token", "cookie",
    )

    /**
     * 键值打码：password=xxx / "token":"xxx" / ssecurity: xxx 一律换成 键=<隐藏>。
     *
     * 键名按**长名优先**排列，避免 passToken 先被 token 吃成 pass + <隐藏>。
     */
    private val KEY_VALUE_REGEX: Regex = Regex(
        "(?i)\\b(" + SECRET_KEYS.joinToString("|") { Regex.escape(it) } + ")\\b\\s*[=:]\\s*" +
            "(\"[^\"]*\"|'[^']*'|[^\\s,;&})\\]]+)",
    )

    /** 长 token：连续 [LONG_TOKEN_MIN_LENGTH] 个以上字母数字。 */
    private val LONG_TOKEN_REGEX: Regex = Regex("[A-Za-z0-9]{" + LONG_TOKEN_MIN_LENGTH + ",}")

    /**
     * 自动脱敏。
     *
     * 先打码键值（否则长 token 规则会先把值换成 <隐藏:64>、丢掉「这是 password」的信息），
     * 再打码裸的长串（典型：贴进日志的 base64 密文 / serviceToken）。
     */
    fun redact(text: String): String {
        if (text.isEmpty()) return text
        val keyed = KEY_VALUE_REGEX.replace(text) { match -> match.groupValues[1] + "=" + MASK }
        return LONG_TOKEN_REGEX.replace(keyed) { match -> "<隐藏:" + match.value.length + ">" }
    }

    /** 响应预览：压成单行 → 脱敏 → 截 [limit] 个字符（超长补省略号）。 */
    fun preview(text: String, limit: Int = 120): String {
        val single = text
            .replace(Regex("[\\r\\n\\t]+"), " ")
            .replace(Regex(" {2,}"), " ")
            .trim()
        val safe = redact(single)
        if (safe.length <= limit) return safe
        return safe.substring(0, limit) + "…"
    }
}
