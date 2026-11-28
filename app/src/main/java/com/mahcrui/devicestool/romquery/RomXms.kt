package com.mahcrui.devicestool.romquery

import com.mahcrui.devicestool.logging.AppLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** 一个 XMS 安装包。 */
data class RomXmsApp(
    /** 展示名，如 `小爱同学-内测-OS3.1`。 */
    val name: String = "",
    /** 包名，如 `com.xiaomi.aicr`。 */
    val packageName: String = "",
    /** 目标版本号（服务端 `lastVerCode`），如 `2030036203`。 */
    val versionCode: String = "",
    val fileName: String = "",
    /** 人类可读大小（`62.15 MB`）。 */
    val fileSize: String = "",
    val md5: String = "",
    val downloadUrls: List<String> = emptyList(),
) {
    /** 列表里没名字时退到包名，再退到文件名——不允许出现一行空白。 */
    val displayName: String get() = name.ifEmpty { packageName.ifEmpty { fileName } }
}

/**
 * XMS（小米应用商店随系统推送的安装包集合）。
 *
 * 数据分两跳，和 Updater-KMP 的 `fetchXmsBlock` 完全一致：
 *
 *  1. **miotaV3 的响应里就带 `xmsUpdateInfo`**：`hasXmsUpdate` / `lstVer` / `pkgCnt` /
 *     `pkgs[]` / `prio` / `gentleNotice`。这一跳不需要额外请求，[RomApi] 解析时顺手带出来。
 *  2. `hasXmsUpdate == 1` 且 `pkgs` 非空时，再 POST 一次
 *     `https://update.miui.com/api/v3/xms/getXmsVer` 拿**逐个安装包**的
 *     名称 / 版本号 / 文件名 / 大小 / MD5 / 下载链接。
 *
 * 鉴权：**匿名可查**（`s=1` + 公开密钥 `miuiotavalided11`），登录态只是额外带上
 * `s=2` / `t=<serviceToken>` 与 `serviceToken`+`uid` Cookie，请求体密钥换成账号 `ssecurity`。
 * 真机验证（fuxi / OS3.0.310.0.WMCCNXM / 31 个包）：匿名就返回了 31 条 `apkLists`，
 * 所以没登录也能把这一块显示全。
 */
object RomXms {

    private const val TAG = "romquery"
    private const val CN_ENDPOINT = "https://update.miui.com/api/v3/xms/getXmsVer"
    private const val INTL_ENDPOINT = "https://update.intl.miui.com/api/v3/xms/getXmsVer"
    private const val USER_AGENT =
        "Dalvik/2.1.0 (Linux; U; Android 16; 2509FPN0BC Build/BP2A.250605.031.A3)"

    /**
     * 从 miotaV3 的 `xmsUpdateInfo` 节点解析出第一跳信息（**还没有**逐个安装包）。
     *
     * @return 节点不存在时返回 null（= 这次查询没有 XMS 区块，UI 不显示该区块）。
     */
    fun parseUpdateInfo(root: JSONObject?): RomXmsInfo? {
        val info = root?.optJSONObject("xmsUpdateInfo") ?: return null
        val packages = ArrayList<String>()
        val array = info.optJSONArray("pkgs")
        if (array != null) {
            for (i in 0 until array.length()) {
                val pkg = array.optString(i)
                if (pkg.isNotEmpty()) packages.add(pkg)
            }
        }
        return RomXmsInfo(
            hasUpdate = info.optInt("hasXmsUpdate", 0) == 1,
            curVer = info.optString("curVer"),
            lstVer = info.optString("lstVer"),
            pkgCnt = info.optInt("pkgCnt", packages.size),
            prio = info.optInt("prio", 0),
            packages = packages,
            gentleNotice = stripHtml(info.optJSONObject("gentleNotice")?.optString("text").orEmpty()),
            changelog = parseChangelog(info.optJSONObject("changeLog")),
        )
    }

    /**
     * 第二跳：POST `getXmsVer` 取逐个安装包。
     *
     * @param raw 第一跳拿到的信息（`lstVer` / `pkgs` 是必填参数）。
     * @return [RomXmsState.Ready]（附 apps）或 [RomXmsState.Failed]（带 HTTP 状态 / 服务端文案）。
     */
    fun fetch(
        codeNameExt: String,
        regionCode: String,
        androidVersion: String,
        romVersion: String,
        raw: RomXmsInfo,
        login: RomLoginData? = null,
    ): RomXmsState {
        val packages = raw.packages
        if (!raw.hasUpdate || raw.lstVer.isEmpty() || packages.isEmpty()) {
            // 没有可取的包：保留第一跳的字段（目标版本 / 包数 / 注意事项），不算失败
            return RomXmsState.Ready(raw)
        }
        val useLogin = useLoginQuery(login)
        val loginKey: String? = if (useLogin) login?.ssecurity else null
        val payload = buildRequestJson(
            codeNameExt = codeNameExt,
            regionCode = regionCode,
            androidVersion = androidVersion,
            romVersion = romVersion,
            lstVer = raw.lstVer,
            userId = if (useLogin) login?.userId.orEmpty() else "",
            packages = packages,
        )
        val request = try {
            RomCrypto.encryptRequestFor(payload, loginKey, useLogin)
        } catch (t: Throwable) {
            return RomXmsState.Failed("请求加密失败：" + (t.message ?: t.javaClass.simpleName))
        }
        val serviceToken = if (useLogin) login?.serviceToken.orEmpty() else ""
        val params = listOf(
            "n" to UUID.randomUUID().toString(),
            "q" to request.q,
            "s" to (if (useLogin) "2" else "1"),
            "t" to serviceToken,
            "ts" to System.currentTimeMillis().toString(),
        )
        val cookie = if (useLogin) {
            listOfNotNull(
                login?.serviceToken?.takeIf { it.isNotEmpty() }?.let { "serviceToken=" + it },
                login?.cUserId?.takeIf { it.isNotEmpty() }?.let { "uid=" + it },
                "s=1",
            ).joinToString("; ")
        } else {
            ""
        }
        val endpoint = if (regionCode == "CN") CN_ENDPOINT else INTL_ENDPOINT
        AppLog.info(TAG, "XMS 请求 " + endpoint + " s=" + (if (useLogin) "2" else "1") + " 包数=" + packages.size)

        val response = try {
            postForm(endpoint, params, cookie)
        } catch (e: IOException) {
            AppLog.error(TAG, "XMS 网络异常 " + (e.message ?: ""))
            return RomXmsState.Failed("网络不可达：" + (e.message ?: ""))
        } catch (t: Throwable) {
            AppLog.error(TAG, "XMS 请求异常 " + (t.message ?: ""))
            return RomXmsState.Failed("请求失败：" + (t.message ?: t.javaClass.simpleName))
        }
        if (response.isBlank()) return RomXmsState.Failed("服务端返回空响应")

        val decoded = RomCrypto.decodeResponse(response, loginKey)
        if (decoded == null || decoded.plain.isBlank()) {
            AppLog.error(TAG, "XMS 回包解码失败 " + RomCrypto.describeDecodeFailure(response, loginKey))
            return RomXmsState.Failed("回包解码失败：" + RomCrypto.describeDecodeFailure(response, loginKey))
        }
        return try {
            val dto = JSONObject(decoded.plain)
            val merged = mergeDto(raw, dto)
            AppLog.info(TAG, "XMS 解析完成 安装包=" + merged.apps.size + " 目标版本=" + merged.lstVer)
            RomXmsState.Ready(merged)
        } catch (t: Throwable) {
            AppLog.error(TAG, "XMS 响应解析失败 " + (t.message ?: ""))
            RomXmsState.Failed("响应解析失败：" + (t.message ?: t.javaClass.simpleName))
        }
    }

    /**
     * 把 getXmsVer 的响应合并进第一跳信息（纯函数，纯 JVM 单测直接钉住）。
     *
     * 单独拆出来是因为这一段最容易出错（链接要按 `mirrorList` 补全、大小要换算、
     * 名称要能退回包名），而它完全不需要网络。
     */
    internal fun mergeDto(raw: RomXmsInfo, dto: JSONObject): RomXmsInfo {
        val mirrors = ArrayList<String>()
        dto.optJSONArray("mirrorList")?.let { array ->
            for (i in 0 until array.length()) {
                val mirror = array.optString(i)
                if (mirror.isNotEmpty()) mirrors.add(mirror)
            }
        }
        val apps = ArrayList<RomXmsApp>()
        dto.optJSONArray("apkLists")?.let { array ->
            for (i in 0 until array.length()) {
                val apk = array.optJSONObject(i) ?: continue
                val urls = ArrayList<String>()
                apk.optJSONArray("downloadUrls")?.let { urlArray ->
                    for (j in 0 until urlArray.length()) {
                        resolveDownloadUrl(urlArray.optString(j), mirrors)?.let { urls.add(it) }
                    }
                }
                apps.add(
                    RomXmsApp(
                        name = apk.optString("name"),
                        packageName = apk.optString("packName"),
                        versionCode = apk.optString("lastVerCode").ifEmpty { apk.optString("curVerCode") },
                        fileName = apk.optString("fileName"),
                        fileSize = RomFormat.humanBytes(apk.optLong("size", 0L)),
                        md5 = RomFormat.md5Text(apk.optString("md5")),
                        downloadUrls = urls,
                    ),
                )
            }
        }
        val version = dto.optJSONObject("xmsVersion")
        val lastVer = version?.optString("lastVer").orEmpty()
        val curVer = version?.optString("curVer").orEmpty()
        val notice = stripHtml(dto.optJSONObject("gentleNotice")?.optString("text").orEmpty())
        return raw.copy(
            curVer = if (curVer.isNotEmpty() && curVer != "null") curVer else raw.curVer,
            lstVer = if (lastVer.isNotEmpty() && lastVer != "null") lastVer else raw.lstVer,
            apps = apps,
            pkgCnt = if (raw.pkgCnt > 0) raw.pkgCnt else apps.size,
            gentleNotice = notice.ifEmpty { raw.gentleNotice },
            changelog = raw.changelog.ifEmpty { parseChangelog(dto.optJSONObject("changeLog")) },
        )
    }

    /** getXmsVer 的请求体（与 Updater-KMP `RomInfoRepositoryImpl.getXmsVerInfo` 逐字段一致）。 */
    internal fun buildRequestJson(
        codeNameExt: String,
        regionCode: String,
        androidVersion: String,
        romVersion: String,
        lstVer: String,
        userId: String,
        packages: List<String>,
    ): String {
        val json = JSONObject()
        json.put("b", "F")
        // 上游是 androidVersion.removeSuffix(".0")：16.0 → 16
        json.put("c", androidVersion.removeSuffix(".0"))
        json.put("d", codeNameExt)
        if (romVersion.isNotEmpty()) json.put("rv", romVersion)
        json.put("f", "1")
        json.put("l", if (!codeNameExt.contains("_global")) "zh_CN" else "en_US")
        json.put("lsv", lstVer)
        json.put("r", regionCode)
        json.put("id", userId)
        val pkgs = JSONArray()
        packages.forEach { pkg ->
            pkgs.put(JSONObject().put("pkg", pkg).put("pkgVer", "1"))
        }
        json.put("pkgs", pkgs)
        return json.toString()
    }

    /** 相对链接按 `mirrorList` 的第一条补全（与上游 `resolveXmsDownloadUrl` 一致）。 */
    internal fun resolveDownloadUrl(raw: String, mirrors: List<String>): String? {
        if (raw.isEmpty()) return null
        if (raw.startsWith("http://") || raw.startsWith("https://")) return raw
        val mirror = mirrors.firstOrNull()?.trimEnd('/') ?: return null
        return mirror + (if (raw.startsWith("/")) raw else "/" + raw)
    }

    /** 小米温馨提示里的 HTML → 纯文本（与 miotaV3 那一侧同一套替换）。 */
    internal fun stripHtml(raw: String): String {
        if (raw.isEmpty()) return ""
        return raw
            .replace("<li>", "\n· ")
            .replace("</li>", "")
            .replace("<p>", "\n")
            .replace("</p>", "")
            .replace("&nbsp;", " ")
            .replace("&#160;", "")
            .replace(Regex("<[^>]*>"), "")
            .trim()
    }

    /** XMS 的 changeLog 与 ROM 的结构相同：`{ "分类": [ { "txt": "..." } ] }`。 */
    private fun parseChangelog(changelog: JSONObject?): List<String> {
        if (changelog == null) return emptyList()
        val out = ArrayList<String>()
        val keys = changelog.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            out.add(key)
            when (val value = changelog.opt(key)) {
                is JSONObject -> {
                    val txt = value.optJSONArray("txt")
                    if (txt != null) for (i in 0 until txt.length()) out.add("· " + txt.optString(i))
                }
                is JSONArray -> {
                    for (i in 0 until value.length()) {
                        val text = value.optJSONObject(i)?.optString("txt").orEmpty()
                        if (text.isNotEmpty()) out.add("· " + text)
                    }
                }
            }
        }
        return out
    }

    private fun postForm(url: String, params: List<Pair<String, String>>, cookie: String): String {
        val body = params.joinToString("&") { (key, value) ->
            urlEncode(key) + "=" + urlEncode(value)
        }.toByteArray(Charsets.UTF_8)
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        connection.setRequestProperty("User-Agent", USER_AGENT)
        if (cookie.isNotEmpty()) connection.setRequestProperty("Cookie", cookie)
        try {
            connection.outputStream.use { it.write(body) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            AppLog.info(TAG, "XMS HTTP " + code + " 响应长度=" + text.length)
            if (code !in 200..299) throw IOException("HTTP " + code)
            return text
        } finally {
            connection.disconnect()
        }
    }

    private fun urlEncode(value: String): String {
        val out = StringBuilder(value.length)
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val code = byte.toInt() and 0xFF
            val char = code.toChar()
            val plain = char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' ||
                char == '-' || char == '_' || char == '.' || char == '~'
            if (plain) out.append(char) else out.append('%').append(HEX[code ushr 4]).append(HEX[code and 0x0F])
        }
        return out.toString()
    }

    private const val HEX = "0123456789ABCDEF"
}
