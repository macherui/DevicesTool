package com.machrui.devicestool.temproot.payload

/**
 * 载荷**文件名解析器**（纯 JVM，单测见 `PayloadNameTest`）。
 *
 * ## 规则来源
 *
 * 对齐月虹提权助手 `assistant/src/main/jniLibs/arm64-v8a/` 的 118 个 `libksu_*` 载荷：
 *
 * ```
 * libksu_<vendor>_<device>_<kernelHint>[_<tag>].so
 * ```
 *
 * 实测统计（对那 118 个文件逐个跑过度量）：**114 个是 4 段**（带 tag），**4 个是 3 段**（不带），
 * 所以两段式都要收：
 *
 * | 文件名 | vendor | device | kernelHint | tag |
 * |---|---|---|---|---|
 * | `libksu_google_pixel7_any_b0d4.so` | google | pixel7 | `any` | b0d4 |
 * | `libksu_vivo_neon10pp_6657_a.so` | vivo | neon10pp | `6657` | a |
 * | `libksu_google_pixel10proxl_any_fbdb.so` | google | pixel10proxl | `any` | fbdb |
 * | `libksu_<vendor>_<device>_<hint>.so` | … | … | … | （空） |
 *
 * 为什么 **tag 是必需的设计**而不是冗余：同一个 `pixel7` 有两份 `any` 载荷
 * （`b0d4` / `e3df`），对应两个不同的内核 build —— 只用前 3 段会撞名。
 *
 * ## `any` 通配
 *
 * `any` 出现在 **kernelHint** 位表示「任意内核都能试」（参考实现里 78/118 个是这类）。
 * 本应用同样允许它在 vendor / device 位出现，语义是「任意厂商 / 任意机型」——
 * 这对「一条载荷覆盖整个机型族」的场景有用，但**不会**在 UI 上被当成「推荐」。
 */

/** 内核提示的解析 / 匹配结果（`PayloadKernelHint.parse` 产出）。 */
sealed interface PayloadKernelHint {

    /** 原始 token（文件名里那一段）。 */
    val token: String

    /** 页面展示用的可读形式。 */
    val display: String

    /** 设备 `uname -r` 是否满足本提示。 */
    fun matches(kernelRelease: String): Boolean

    /** `any`：任意内核。 */
    data object Any : PayloadKernelHint {
        override val token: String get() = PayloadName.WILDCARD
        override val display: String get() = "any"
        override fun matches(kernelRelease: String): Boolean = true
    }

    /**
     * 紧凑版本数字，例如 `6657` 对应 `6.6.57`、`66127` 对应 `6.6.127`。
     *
     * 匹配规则：把 `uname -r` 里第一段版本号去掉小数点后的紧凑串**以本提示为前缀**即算命中。
     * 前缀语义与参考实现一致——它就是用前 4 位（`6657`）来区分的，后面 `-android16-…` 的构建号
     * 不参与文件名。
     */
    data class Digits(val digits: String) : PayloadKernelHint {
        override val token: String get() = digits
        override val display: String get() = "kernel " + digits + "…"
        override fun matches(kernelRelease: String): Boolean =
            PayloadName.compactKernelVersion(kernelRelease).startsWith(digits)
    }

    /**
     * `k66118-android15` 形态：内核紧凑版本 + Android 大版本。
     *
     * 两个条件都要满足（缺一不可）：版本前缀命中，且 `uname -r` 里出现 `android15`。
     */
    data class KernelAndroid(val digits: String, val android: Int) : PayloadKernelHint {
        override val token: String get() = "k" + digits + "-android" + android
        override val display: String get() = "kernel " + digits + "… · Android " + android
        override fun matches(kernelRelease: String): Boolean =
            PayloadName.compactKernelVersion(kernelRelease).startsWith(digits) &&
                PayloadName.androidTag(kernelRelease) == android
    }

    /** `a15` 形态：只约束 Android 大版本（内核任意）。 */
    data class AndroidOnly(val android: Int) : PayloadKernelHint {
        override val token: String get() = "a" + android
        override val display: String get() = "Android " + android
        override fun matches(kernelRelease: String): Boolean =
            PayloadName.androidTag(kernelRelease) == android
    }

    /**
     * `-abogki553682993-4k` 形态：`uname -r` 的**后缀精确相等**。
     *
     * 后缀里带着内核分支与 `abogki` 构建号，等价于一个精确 build 指纹；
     * 与 `TempRootKernelRule.Suffix` 的是同一套判据。
     */
    data class Suffix(val suffix: String) : PayloadKernelHint {
        override val token: String get() = suffix
        override val display: String get() = "*" + suffix
        override fun matches(kernelRelease: String): Boolean {
            val value = kernelRelease.trim()
            return value.length > suffix.length && value.endsWith(suffix)
        }
    }

    companion object {

        /** token → 提示；无法识别返回 null（解析器据此判 `UnknownKernelHint`）。 */
        fun parse(token: String): PayloadKernelHint? {
            val value = token.trim()
            if (value.isEmpty()) return null
            if (value.equals(PayloadName.WILDCARD, ignoreCase = true)) return Any
            // -abogki553682993-4k（后缀）
            if (value.startsWith("-") && value.length >= 4) return Suffix(value)
            // k66118-android15
            KEYED_ANDROID.matchEntire(value)?.let { match ->
                val digits = match.groupValues[1]
                val android = match.groupValues[2].toIntOrNull() ?: return null
                return KernelAndroid(digits, android)
            }
            // a15
            ANDROID_ONLY.matchEntire(value)?.let { match ->
                val android = match.groupValues[1].toIntOrNull() ?: return null
                return AndroidOnly(android)
            }
            // 6657 / 66127
            if (DIGITS.matches(value)) return Digits(value)
            return null
        }

        private val DIGITS = Regex("^\\d{3,6}$")
        private val ANDROID_ONLY = Regex("^a(\\d{1,2})$", RegexOption.IGNORE_CASE)
        private val KEYED_ANDROID = Regex("^k(\\d{3,6})-android(\\d{1,2})$", RegexOption.IGNORE_CASE)
    }
}

/** 解析失败的具体原因（页面 / 日志按 case 选文案，不拼字符串）。 */
enum class PayloadNameIssue(val label: String) {

    /** 文件名为空。 */
    Empty("文件名为空"),

    /** 不是 `.so`（本格式只收共享对象 / 以 `.so` 命名的可执行文件）。 */
    NotPayloadName("不是 .so 文件"),

    /** 段数不足（`<vendor>_<device>_<hint>` 至少要 3 段）。 */
    TooFewSegments("文件名段数不足（需要 vendor_device_hint）"),

    /** 段数过多（最多 `vendor_device_hint_tag` 4 段）。 */
    TooManySegments("文件名段数过多（最多 vendor_device_hint_tag）"),

    /** 某一段是空的（`a__b`）。 */
    EmptySegment("文件名里有空段"),

    /** 某一段含非法字符。 */
    IllegalCharacter("文件名含非法字符"),

    /** 内核提示那一段无法识别（既不是 `any`，也不是版本 / 后缀 / Android 标签）。 */
    UnknownKernelHint("内核提示无法识别"),
}

/** [PayloadName.parse] 的结果。 */
sealed interface PayloadNameResult {

    /** 解析成功。 */
    data class Ok(
        val vendor: String,
        val device: String,
        val hint: PayloadKernelHint,
        val tag: String,
        /** 归一化后的稳定 id：`vendor_device_hint[_tag]`（全小写）。 */
        val id: String,
    ) : PayloadNameResult

    /** 解析失败。 */
    data class Invalid(
        val issue: PayloadNameIssue,
        val detail: String = "",
    ) : PayloadNameResult
}

/** 文件名解析器（无状态，可随意并发调用）。 */
object PayloadName {

    /** 参考实现的固定前缀。 */
    const val PREFIX: String = "libksu_"

    /** 通配 token。 */
    const val WILDCARD: String = "any"

    /** 只收这个扩展名（大小写不敏感）。 */
    const val EXTENSION: String = ".so"

    /** 各段允许的字符（`-` / `.` / `+` 要放行：后缀提示与 `pixel10pro+` 这类机型名会用到）。 */
    private val SEGMENT = Regex("^[A-Za-z0-9.+-]{1,40}$")

    private val VERSION_HEAD = Regex("^[0-9][0-9.]*")

    private val ANDROID_IN_RELEASE = Regex("android(\\d{1,2})", RegexOption.IGNORE_CASE)

    /**
     * 解析文件名。
     *
     * 接受 `libksu_` 前缀，也接受不带前缀的 `<vendor>_<device>_<hint>[_<tag>].so`
     * （本应用的载荷包不强制沿用上游前缀）。
     */
    fun parse(fileName: String): PayloadNameResult {
        val raw = fileName.trim()
        if (raw.isEmpty()) return PayloadNameResult.Invalid(PayloadNameIssue.Empty)
        if (!raw.lowercase().endsWith(EXTENSION)) {
            return PayloadNameResult.Invalid(PayloadNameIssue.NotPayloadName, raw)
        }
        val stem = raw.substring(0, raw.length - EXTENSION.length)
        val stripped = if (stem.startsWith(PREFIX, ignoreCase = true)) {
            stem.substring(PREFIX.length)
        } else {
            stem
        }
        if (stripped.isEmpty()) {
            return PayloadNameResult.Invalid(PayloadNameIssue.TooFewSegments, raw)
        }
        val segments = stripped.split('_')
        if (segments.size < 3) {
            return PayloadNameResult.Invalid(PayloadNameIssue.TooFewSegments, stripped)
        }
        if (segments.size > 4) {
            return PayloadNameResult.Invalid(PayloadNameIssue.TooManySegments, stripped)
        }
        if (segments.any { it.isEmpty() }) {
            return PayloadNameResult.Invalid(PayloadNameIssue.EmptySegment, stripped)
        }
        val bad = segments.firstOrNull { !SEGMENT.matches(it) }
        if (bad != null) {
            return PayloadNameResult.Invalid(PayloadNameIssue.IllegalCharacter, bad)
        }
        val hint = PayloadKernelHint.parse(segments[2])
            ?: return PayloadNameResult.Invalid(PayloadNameIssue.UnknownKernelHint, segments[2])
        val vendor = segments[0].lowercase()
        val device = segments[1].lowercase()
        val tag = segments.getOrNull(3)?.lowercase().orEmpty()
        val id = if (tag.isEmpty()) {
            vendor + "_" + device + "_" + hint.token.lowercase()
        } else {
            vendor + "_" + device + "_" + hint.token.lowercase() + "_" + tag
        }
        return PayloadNameResult.Ok(vendor = vendor, device = device, hint = hint, tag = tag, id = id)
    }

    /**
     * `uname -r` → 紧凑版本串：`6.6.57-android16-6-g…` → `6657`。
     *
     * 只取**第一段**（到第一个 `-` 之前）的版本号并去掉小数点；读不到数字时返回空串
     * （空串不会 startsWith 任何非空提示，即「不命中」，符合 fail-closed 的取向）。
     */
    fun compactKernelVersion(kernelRelease: String): String {
        val value = kernelRelease.trim()
        if (value.isEmpty()) return ""
        val head = value.substringBefore('-').substringBefore(' ')
        val matched = VERSION_HEAD.find(head)?.value ?: return ""
        return matched.replace(".", "")
    }

    /** `uname -r` → Android 大版本（`-android16-` → 16）；读不到返回 -1。 */
    fun androidTag(kernelRelease: String): Int {
        val matched = ANDROID_IN_RELEASE.find(kernelRelease) ?: return -1
        return matched.groupValues[1].toIntOrNull() ?: -1
    }

    /** 机型代号归一化：只留字母数字并小写（`Pixel 7` → `pixel7`）。 */
    fun normalizeDevice(value: String): String =
        value.trim().lowercase().filter { it.isLetterOrDigit() }

    /** 设备 `ro.product.device` 是否与载荷登记的机型对上（`any` 通配）。 */
    fun deviceMatches(candidate: String, productDevice: String): Boolean {
        val token = candidate.trim()
        if (token.equals(WILDCARD, ignoreCase = true)) return true
        val actual = productDevice.trim()
        if (actual.isEmpty()) return false
        if (token.equals(actual, ignoreCase = true)) return true
        val normalizedToken = normalizeDevice(token)
        return normalizedToken.isNotEmpty() && normalizedToken == normalizeDevice(actual)
    }
}
