package com.machrui.devicestool.romquery

import java.util.Locale

/**
 * 结果卡片的纯文本格式化：文件大小单位、MD5、更新日志截断、链接可用性判定。
 *
 * 为什么单独拆出来：这些是「显示规则」，跟网络 / Compose 都无关，拆开后纯 JVM 单测
 * （`RomFormatTest`）可以直接钉住每一条规则——真机上只看得到渲染结果，规则退化时
 * 只能靠截图肉眼比对，那是不可回归的。
 *
 * 所有函数都不碰 Android API，也不做 IO。
 */
object RomFormat {

    /** 一段更新日志的展示形态：[shown] 是要渲染的行，[hidden] 是被折叠掉的行数。 */
    data class ChangelogView(
        val shown: List<String>,
        val hidden: Int,
    ) {
        /** 是否发生了截断（UI 据此决定显不显示「展开」按钮）。 */
        val truncated: Boolean get() = hidden > 0
    }

    /** `6.6G` / `6.6GB` / `1024` 这类写法：数字 + 可选单位 + 可选 B。 */
    private val SIZE_PATTERN = Regex("^(\\d+(?:\\.\\d+)?)\\s*([KMGTP]?)B?$", RegexOption.IGNORE_CASE)

    private val UNITS = listOf("KB", "MB", "GB", "TB", "PB")

    /**
     * 文件大小 → 人类可读。
     *
     * miotaV3 的 `filesize` 一般是 `6.6G` 这种「数字 + 单位」，个别节点给纯字节数。
     * 两种都收：纯数字按字节换算（`7059879504` → `6.58 GB`），带单位的只把单位补全
     * （`6.6G` → `6.6 GB`），**不改数字**——服务端给的是它自己四舍五入过的值，
     * 再换算一遍反而会跟官方页面对不上。
     */
    fun humanFileSize(raw: String): String {
        val text = raw.trim()
        if (text.isEmpty()) return ""
        if (text.all { it.isDigit() }) {
            val bytes = text.toLongOrNull() ?: return text
            return humanBytes(bytes)
        }
        val match = SIZE_PATTERN.matchEntire(text) ?: return text
        val number = match.groupValues[1]
        val unit = match.groupValues[2].uppercase(Locale.US)
        if (unit.isEmpty()) {
            val bytes = number.toDoubleOrNull() ?: return text
            return humanBytes(bytes.toLong())
        }
        return number + " " + unit + "B"
    }

    /** 纯字节数 → `6.58 GB`（1024 进制，两位小数；小于 1 KB 用 B）。 */
    fun humanBytes(bytes: Long): String {
        if (bytes < 0) return ""
        if (bytes < 1024) return bytes.toString() + " B"
        var value = bytes.toDouble()
        var index = 0
        while (value >= 1024.0 && index < UNITS.size) {
            value /= 1024.0
            index++
        }
        return String.format(Locale.US, "%.2f %s", value, UNITS[index - 1])
    }

    /**
     * MD5 展示值：**全量 32 位**，只做大小写归一（统一小写，方便跟官方页面比对）。
     *
     * 这里刻意不截断、不分组：结果卡片上的 MD5 是给用户「拷走校验」用的，
     * 截断过的值等于没有；也正因为要能整段复制，UI 侧把它排成等宽字体并允许换行。
     */
    fun md5Text(raw: String): String = raw.trim().lowercase(Locale.US)

    /** 是不是一个像样的 MD5（32 位十六进制）。 */
    fun isMd5(raw: String): Boolean = MD5_PATTERN.matches(md5Text(raw))

    private val MD5_PATTERN = Regex("^[0-9a-f]{32}$")

    /**
     * 更新日志截断：折叠态只显示前 [limit] 行，[hidden] 记录还剩多少行。
     *
     * @param limit <= 0 表示不截断。
     */
    fun changelogView(lines: List<String>, limit: Int): ChangelogView {
        if (limit <= 0 || lines.size <= limit) return ChangelogView(lines, 0)
        return ChangelogView(lines.take(limit), lines.size - limit)
    }

    /** 一次性把更新日志拼成可复制的纯文本（「复制」按钮用）。 */
    fun joinLines(lines: List<String>): String = lines.joinToString("\n").trim()

    /**
     * 这条链接能不能直接交给浏览器打开。
     *
     * 只认 http / https：结果里的 URL 全部由我们按 http(s) 拼出来，
     * 出现别的 scheme 说明数据不对，此时「打开」要给提示而不是崩溃。
     */
    fun isOpenable(url: String): Boolean {
        val text = url.trim()
        if (text.length <= 8) return false
        val lower = text.lowercase(Locale.US)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        // 至少要有主机名：https:// 之后不能直接是 / 或 ? 或空
        val host = lower.removePrefix("https://").removePrefix("http://")
        return host.isNotEmpty() && host.first() != '/' && host.first() != '?'
    }

    /** 可交给 Intent.ACTION_VIEW 的 URL（不可打开时返回 null）。 */
    fun openableUrl(url: String): String? = if (isOpenable(url)) url.trim() else null
}
