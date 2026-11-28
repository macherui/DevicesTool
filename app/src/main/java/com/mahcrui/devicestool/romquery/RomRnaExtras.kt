package com.mahcrui.devicestool.romquery

import org.json.JSONObject

/**
 * RNA-ROM（`com.rna.tools`）里 `rna getrom xiaomi` 有、而 Updater-KMP 没有的**增量能力**。
 *
 * 证据全部来自逆向产物 `_re/RNA-ROM/out/rna_inner.elf`（Nuitka 保留的函数名 / 常量 /
 * docstring 原文，见 `out/doc_windows.txt`）。已和现有 [RomApi] / [RomCrypto] / [RomCatalog]
 * 逐项对照过：端点、AES 密钥与 IV、`q/s` 参数、Cookie、请求 JSON 字段、四条下载线路、
 * 区域/渠道表、AUTO 补全、`.DEV` 分支、`AuthResult` 刷新——这些全是重复的，没有搬。
 * 这里只放四件 RNA 独有的事：
 *
 *  1. **GitHub 加速镜像**：RNA 的 `XIAOMI_DEVICES_MIRROR = "https://gh-proxy.com/"` 与
 *     `MM_MIRROR_TMPL`；机型库（device.json / MobileModels）镜像优先、原址兜底。
 *  2. **MobileModels Markdown 机型库**：RNA `getrom.sh` 的 `parse_mm()` awk，从
 *     `brands/xiaomi.md` 抽出「代号 → 中文机型名」。现有 App 只有 device.json 的英文名。
 *  3. **device.json 容错**：RNA `load_xiaomi_devices()` 先做 `re.sub(r',\s*([}\]])', r'\1')`
 *     再解析（容忍尾逗号）。
 *  4. **`_xiaomi_official()` 的官方直链判定**：CurrentRom 与 LatestRom 的 md5 一致时直接用
 *     LatestRom 文件名，否则**重发一次「不带分支」的请求**再取 LatestRom；仍取不到则官方
 *     直链不可用，只保留 CDN 两条。
 *
 * 没有引入任何新依赖（JSON 用 org.json，HTTP 仍在 [RomApi] 里用 HttpURLConnection）。
 */
internal object RomRnaExtras {

    /** RNA 的 GitHub 加速前缀（`XIAOMI_DEVICES_MIRROR` / `HONOR_MIRROR_DEFAULT`）。 */
    const val GH_PROXY: String = "https://gh-proxy.com/"

    /** MobileModels 品牌目录（RNA `MM_RAW_TMPL` 去掉 `<files.md>` 之后的前缀）。 */
    private const val MOBILE_MODELS_BRANDS =
        "https://raw.githubusercontent.com/KHwang9883/MobileModels/refs/heads/master/brands/"

    private const val RAW_HOST = "https://raw.githubusercontent.com/"
    private const val JSDELIVR_HOST = "https://cdn.jsdelivr.net/gh/"

    /**
     * 小米机型 Markdown 的文件名，顺序与 RNA `emit_xiaomi()` 一致：
     * 先 `xiaomi.md`（MobileModels 里本身就是中文名），再 `xiaomi_cn.md`。
     */
    val MOBILE_MODELS_FILES: List<String> = listOf("xiaomi.md", "xiaomi_cn.md")

    /** MobileModels 某个品牌文件的原始地址（对应 RNA 的 `src_url()`）。 */
    fun mobileModelsUrl(file: String): String = MOBILE_MODELS_BRANDS + file

    /**
     * 同一条 GitHub 地址的候选线路，顺序照抄 RNA 的「镜像优先」：
     * `gh-proxy.com` 前缀 → 原址 → jsDelivr（现有 [RomApi] 用的那条 CDN）。
     *
     * 传进来的地址如果已经带头加速前缀，就直接用它，不再套第二层。
     */
    fun mirrorCandidates(rawUrl: String): List<String> {
        val out = ArrayList<String>(3)
        if (rawUrl.startsWith(GH_PROXY)) {
            out.add(rawUrl)
        } else {
            out.add(GH_PROXY + rawUrl)
            out.add(rawUrl)
        }
        val cdn = jsDelivrOf(rawUrl)
        if (cdn != null && !out.contains(cdn)) out.add(cdn)
        return out
    }

    /**
     * `https://raw.githubusercontent.com/<owner>/<repo>/<ref>/<path>` →
     * `https://cdn.jsdelivr.net/gh/<owner>/<repo>@<ref>/<path>`；
     * `refs/heads/<branch>` 这种长写法的 `<ref>` 会被折叠成 `<branch>`。
     * 非 GitHub raw 地址返回 null。
     */
    fun jsDelivrOf(rawUrl: String): String? {
        if (!rawUrl.startsWith(RAW_HOST)) return null
        val parts = rawUrl.removePrefix(RAW_HOST).split('/')
        if (parts.size < 4 || parts[0].isEmpty() || parts[1].isEmpty()) return null
        val owner = parts[0]
        val repo = parts[1]
        val (ref, rest) = if (parts.size >= 6 && parts[2] == "refs" && parts[3] == "heads") {
            parts[4] to parts.drop(5)
        } else {
            parts[2] to parts.drop(3)
        }
        if (ref.isEmpty() || rest.isEmpty()) return null
        return JSDELIVR_HOST + owner + "/" + repo + "@" + ref + "/" + rest.joinToString("/")
    }

    /** RNA `load_xiaomi_devices()` 的尾逗号修补：`,\s*([}\]]) ` → `\1`。 */
    fun repairTrailingCommas(text: String): String =
        text.replace(Regex(",\\s*([}\\]])"), "$1")

    /**
     * RNA `query_xiaomi()` 的安卓版本规范化：纯数字补一个 `.0`（`15` → `15.0`），
     * 其它原样返回（`"15.0"` → `"15.0"`）。
     */
    fun normalizeAndroid(value: String): String {
        val trimmed = value.trim()
        return if (trimmed.isNotEmpty() && trimmed.all { it in '0'..'9' }) "$trimmed.0" else trimmed
    }

    /**
     * RNA `getrom.sh` 里 `parse_mm xiaomi` 的等价实现：从 MobileModels 的
     * `brands/xiaomi.md` 抽出 `(代号, 展示名)`。
     *
     * 只认这种行（awk 的条件是以两个星号开头、以冒号加两个星号结尾）：
     *
     *     **X 小米 11 Pro (`star`) (`mars`):**
     *
     * 处理顺序与 awk 完全一致：去行首 `**`、去行尾 `:**`、去行首 `[`xx`] ` 链接、
     * 收集所有 `(`code`)`、名字里删掉这些分组；一行多个代号就每个代号各产一条，
     * 展示名形如 `小米 11 Pro (star)`。代号+展示名重复的只留第一条（awk 用 `seen[key]` 去重）。
     *
     * 返回 **List 而非 Map**：同一个代号可能对应多个机型名（如 `mione_plus` 既是
     * 小米 1 又是小米 1S），Map 会吃掉后面的条目。
     */
    fun parseMobileModels(text: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val seen = HashSet<String>()
        val codeGroup = Regex("\\(`([^`]+)`\\)")
        val codeGroupWithSpaces = Regex("[ \\t]*\\(`[^`]+`\\)")
        val leadingLink = Regex("^\\[`[^`]+`\\][ \\t]+")
        val trailingColon = Regex(":\\*\\*[ \\t\\r]*$")
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (!line.startsWith("**") || !line.endsWith(":**")) continue
            var inner = line.substring(2)
            inner = inner.replace(trailingColon, "").trim()
            inner = inner.replace(leadingLink, "")
            val codes = codeGroup.findAll(inner).map { it.groupValues[1] }.toList()
            if (codes.isEmpty()) continue
            val name = inner.replace(codeGroupWithSpaces, "").trim()
            for (code in codes) {
                val label = "$name ($code)"
                if (seen.add(code + "\u0000" + label)) out.add(code to label)
            }
        }
        return out
    }

    /** MobileModels 解析结果转「代号 → 展示名」，同代号保留第一条。 */
    fun aliasMap(pairs: List<Pair<String, String>>): Map<String, String> {
        val map = LinkedHashMap<String, String>(pairs.size)
        for ((code, label) in pairs) map.putIfAbsent(code, label)
        return map
    }

    /**
     * RNA `_xiaomi_official()` 的判定结果：官方直链（ultimateota / superota）该用哪一套
     * `(版本, 文件名)`，以及能不能用。
     */
    data class OfficialPlan(
        val version: String,
        val fileName: String,
        val available: Boolean,
    ) {
        companion object {
            /** 官方直链不可用：RNA 这时只打印 CDN 两条。 */
            val UNAVAILABLE: OfficialPlan = OfficialPlan("", "", false)
        }
    }

    /**
     * RNA `_xiaomi_official()` 的触发条件，原文：
     * 「对齐 Updater 策略: CurrentRom 与 LatestRom 的 md5 一致时直接用 LatestRom 文件名;
     * 否则重发一次不带分支的请求取 LatestRom」。
     *
     * 两个 md5 任缺一个都算「无从比较」，按 Updater 的写法不发第二次（省一次往返）。
     */
    fun needsBranchlessRetry(info: JSONObject?): Boolean {
        if (info == null) return false
        val current = info.optJSONObject("CurrentRom") ?: return false
        val latest = info.optJSONObject("LatestRom") ?: return false
        val currentMd5 = current.optString("md5")
        val latestMd5 = latest.optString("md5")
        if (currentMd5.isEmpty() || latestMd5.isEmpty()) return false
        return !currentMd5.equals(latestMd5, ignoreCase = true)
    }

    /**
     * RNA `_xiaomi_official()` 的结果。
     *
     *  - LatestRom 有 `filename`：官方直链就用它的 `(version, filename)`；
     *  - 没有（说明这一分支没下发可下载的整包）：用「不带分支」补查那条响应的 LatestRom；
     *  - 仍然没有：官方直链不可用。
     *
     * 与 RNA 的唯一差异（有意为之，写在交付说明里）：RNA 在补查失败时直接判「官方直链不可用」，
     * 哪怕第一次响应里其实是带文件名的；这里退一步沿用第一次的结果，避免因为一次补查抖动
     * 把本来能用的两条线路丢掉。
     */
    fun officialPlan(info: JSONObject?, retry: JSONObject?): OfficialPlan {
        val first = latestFileOf(info)
        if (first != null) return first
        return latestFileOf(retry) ?: OfficialPlan.UNAVAILABLE
    }

    private fun latestFileOf(info: JSONObject?): OfficialPlan? {
        val latest = info?.optJSONObject("LatestRom") ?: return null
        val fileName = latest.optString("filename")
        if (fileName.isEmpty()) return null
        return OfficialPlan(latest.optString("version"), fileName, true)
    }
}
