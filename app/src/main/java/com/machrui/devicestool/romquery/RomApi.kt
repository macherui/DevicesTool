package com.machrui.devicestool.romquery

import com.machrui.devicestool.logging.AppLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 澎湃 / 小米官方 ROM 信息查询（miotaV3 协议），支持匿名与登录两种查询。
 *
 * 协议来源：YuKongA/Updater-KMP 的
 *  - data/src/commonMain/kotlin/data/repository/RomInfoRepositoryImpl.kt（端点 / 参数 / 加解密 / 登录态参数）
 *  - domain/src/commonMain/kotlin/data/usecase/FetchRomInfoUseCase.kt（codeNameExt / AUTO 补全 / branch / 过期重试）
 *  - domain/src/commonMain/kotlin/data/mapper/RomInfoMapper.kt（下载线路拼接 / 大版本名）
 *
 * RNA-ROM（`com.rna.tools`）的 `rna getrom xiaomi` 走的是同一套协议（rna.bin 里 getrom.py 的常量
 * 表逐条比对过：同一个 miotaV3 端点、同一把 AES 密钥/IV、同样的 `q`/`s` 参数与 Cookie、同样的请求
 * JSON 字段、同样四条线路），所以那部分是重复实现，没有搬第二份。这里只增量补了两处它独有的行为：
 *
 *  1. `_xiaomi_official()`：CurrentRom 与 LatestRom 的 md5 不一致时，**再发一次不带分支（不带 `b`）**
 *     的请求去取 LatestRom；仍然取不到可下载的文件名，就判定官方直链不可用，只给两条 CDN 线路。
 *  2. 机型库取用顺序里的 GitHub 加速镜像（gh-proxy.com）、以及 device.json 的尾逗号容错解析。
 *
 * 细节见 [RomRnaExtras]。
 *
 * 只用 HttpURLConnection + org.json：不新增 OkHttp / Ktor / kotlinx-serialization。
 */
object RomApi {

    /** 国行（CN）查询端点。 */
    private const val CN_ENDPOINT = "https://update.miui.com/updates/miotaV3.php"

    /** 国际版（GL / EEA / IN …）查询端点。 */
    private const val INTL_ENDPOINT = "https://update.intl.miui.com/updates/miotaV3.php"

    /** 设备表（上游 device-list 分支），用于刷新内置的 RomDevices.embedded。 */
    private const val DEVICE_LIST_RAW =
        "https://raw.githubusercontent.com/YuKongA/Updater-KMP/device-list/device.json"

    /**
     * 官方直链，对应 RNA 的 `XIAOMI_OFFICIAL` / `XIAOMI_OFFICIAL2`。
     *
     * RNA 只在拿到可下载文件名时才打印这两条（见 [RomEntry.officialAvailable]）。
     */
    private val OFFICIAL_HOSTS = listOf(
        "官方线路 1" to "https://ultimateota.d.miui.com",
        "官方线路 2" to "https://superota.d.miui.com",
    )

    /** CDN 线路，对应 RNA 的 `XIAOMI_CDN1` / `XIAOMI_CDN2`；这两条一直给。 */
    private val CDN_HOSTS = listOf(
        "CDN 线路 1" to "https://bkt-sgp-miui-ota-update-alisgp.oss-ap-southeast-1.aliyuncs.com",
        "CDN 线路 2" to "https://cdnorg.d.miui.com",
    )

    /** 远端设备表（version + 设备列表）。 */
    data class RemoteDeviceList(val version: String, val devices: List<RomDevice>)

    /**
     * 一次查询的结果。
     *
     * [authResult] 是服务端下发的 AuthResult：匿名查询通常是 0，登录态有效是 1，
     * 登录态失效是 3（上游 FetchRomInfoUseCase 用它决定「要不要刷新 serviceToken 再重试」）。
     */
    data class RomApiResult(
        val state: RomQueryState,
        val authResult: Int,
        /**
         * 同一次响应里的 `xmsUpdateInfo`（XMS 安装包集合的第一跳）。
         *
         * 它跟 ROM 节点在**同一个响应**里，所以不额外发请求；为 null 表示这次响应没有 XMS 内容。
         * 第二跳（逐个安装包的名称 / 版本 / 下载链接）由 [RomXms.fetch] 单独发。
         */
        val xms: RomXmsInfo? = null,
        /**
         * 本次请求实际用的查询参数（区域 / 设备代号扩展 / 系统版本号扩展）。
         *
         * 结果卡片之外的后续请求（XMS 的 `getXmsVer`）必须用**同一套**参数，
         * 所以由 RomApi 直接带出来，不在 ViewModel 里重算一遍——重算一旦跟 query() 的
         * 规范化（AUTO 补全 / demo 后缀 / _global 拼接）出现偏差，XMS 就会静默查空。
         */
        val codeNameExt: String = "",
        val regionCode: String = "",
        val systemVersionExt: String = "",
    )

    /** 一次网络往返的结局：成功给解密后的明文，失败给错误类别。 */
    private sealed interface Fetch {
        data class Ok(val plain: String) : Fetch

        data class Failed(val kind: RomErrorKind, val detail: String) : Fetch
    }

    /**
     * 执行一次查询（阻塞，必须在 IO 线程调用）。
     *
     * 流程与上游一致：
     *  1. 区域 / 渠道 → r 参数与设备代号后缀；
     *  2. 系统版本号里的 OS1 → V816、结尾 AUTO → 设备码（需要设备表）；
     *  3. 结尾 .DEV → branch=X（开发版），否则 F（稳定版）；
     *  4. 拼 JSON（登录时带 id/security/token）→ AES-CBC → URL-Safe Base64 → POST 表单 q/t/s；
     *  5. 响应 MIME Base64 → AES 解密 → org.json 解析成 RomEntry 列表。
     *
     * RNA 加的一步在 4 与 5 之间：CurrentRom 与 LatestRom 的 md5 不一致时，去掉 `b` 再飞一次
     * （`_xiaomi_official`），只取它的 LatestRom 用来补官方直链。
     *
     * @param login 已登录的会话；null 或 authResult=="3" 时走匿名查询（s=1、公开密钥）。
     */
    fun query(
        form: RomQueryForm,
        devices: List<RomDevice>,
        login: RomLoginData? = null,
    ): RomApiResult {
        val typed = form.codeName.trim()
        if (typed.isEmpty()) return fail(RomErrorKind.BadInput)
        val rawVersion = form.systemVersion.trim().uppercase()
        if (rawVersion.isEmpty()) return fail(RomErrorKind.BadInput)

        val region = RomCatalog.regionOf(form.regionLabel) ?: return fail(RomErrorKind.BadInput)
        val carrier = RomCatalog.carrierOf(form.carrierLabel) ?: return fail(RomErrorKind.BadInput)

        // RNA query_xiaomi()：--android 15 与 15.0 等价（纯数字补 .0）
        val android = RomRnaExtras.normalizeAndroid(form.androidVersion)

        // RNA find_xiaomi()：「按代号或名称查找小米机型」——--device 也收机型名
        val device = resolveDevice(typed, devices)
        val codeName = (device?.codeName ?: typed).lowercase()
        val deviceCode = deviceCodeOf(android, device, region, carrier)

        // AUTO 补全：结尾是 AUTO 但没有设备表信息 → 明确报错，而不是发一个必然查不到的请求
        val wantsAuto = Regex("AUTO$").containsMatchIn(rawVersion)
        if (wantsAuto && deviceCode.isEmpty()) {
            return fail(RomErrorKind.UnknownDevice, codeName)
        }
        val versionExt = rawVersion
            .replace(Regex("^OS1"), "V816")
            .replace(Regex("AUTO$"), deviceCode)

        val branch = if (rawVersion.endsWith(".DEV")) "X" else "F"
        val codeNameExt = codeNameExtOf(codeName, region, carrier)

        AppLog.info(
            TAG,
            "查询开始 codeName=" + codeNameExt + " region=" + region.regionCode +
                " android=" + android + " version=" + versionExt + " branch=" + branch +
                " login=" + useLoginQuery(login),
        )
        // 登录态查询的第一现场：ssecurity 长度。为 0 时这一行是 Error（并说明候选 #6/#7/#8 会被跳过），
        // 以后一次 adb logcat 就能判断「是不是又丢在登录链路里了」。
        if (login != null && login.usableForQuery) RomSsecurity.log("查询", login.ssecurity)

        val first = fetchPlain(branch, android, codeNameExt, region.regionCode, versionExt, login)
        if (first is Fetch.Failed) {
            AppLog.error(TAG, "查询失败 kind=" + first.kind + " detail=" + first.detail)
            return RomApiResult(RomQueryState.Error(first.kind, first.detail), 0)
        }
        val plain = (first as Fetch.Ok).plain
        val root = try {
            JSONObject(plain)
        } catch (t: Throwable) {
            AppLog.error(TAG, "响应 JSON 解析失败 err=" + (t.message ?: ""))
            return RomApiResult(RomQueryState.Error(RomErrorKind.Parse, detail = t.message.orEmpty()), 0)
        }

        // RNA `_xiaomi_official()`：只有 md5 不一致才补这一次（不带分支 = 不带 b）。
        // 补查失败不影响主流程：官方直链退回第一次响应里的 LatestRom。
        val retryRoot = if (RomRnaExtras.needsBranchlessRetry(root)) {
            val retry = fetchPlain(null, android, codeNameExt, region.regionCode, versionExt, login)
            if (retry is Fetch.Ok) {
                try {
                    JSONObject(retry.plain)
                } catch (t: Throwable) {
                    null
                }
            } else {
                null
            }
        } else {
            null
        }

        return try {
            parseResponse(root, retryRoot).copy(
                codeNameExt = codeNameExt,
                regionCode = region.regionCode,
                systemVersionExt = versionExt,
            )
        } catch (t: Throwable) {
            RomApiResult(RomQueryState.Error(RomErrorKind.Parse, detail = t.message.orEmpty()), 0)
        }
    }

    private fun fail(kind: RomErrorKind, detail: String = ""): RomApiResult =
        RomApiResult(RomQueryState.Error(kind, detail), 0)

    /**
     * 全部策略都失败时的错误文案：带上「试过哪些策略」+ 响应前 120 字符（长 token 已脱敏）。
     *
     * 只靠一句「解析失败」定位不了问题——用户截图回来就能看出服务端到底回了什么
     * （HTML 错误页 / 明文 JSON 的变体 / 空 body），而这正是本次 BAD_DECRYPT 排查最缺的信息。
     */
    private fun decodeFailureDetail(response: String, loginKey: String?): String =
        RomCrypto.describeDecodeFailure(response, loginKey)

    /** AppLog 的 tag：romquery 链路的日志都挂这个，日志页里一眼能筛出来。 */
    private const val TAG = "romquery"

    /**
     * 拉取远端设备表；所有线路（gh-proxy 镜像 / GitHub raw / jsDelivr）都失败时返回 null
     * （调用方继续用内置表）。
     */
    fun fetchDeviceList(): RemoteDeviceList? {
        for (url in RomRnaExtras.mirrorCandidates(DEVICE_LIST_RAW)) {
            val text = try {
                httpGet(url)
            } catch (t: Throwable) {
                continue
            }
            val parsed = try {
                parseDeviceList(text)
            } catch (t: Throwable) {
                null
            }
            if (parsed != null && parsed.devices.isNotEmpty()) return parsed
        }
        return null
    }

    /**
     * 拉取 RNA 的 MobileModels 机型库（`brands/xiaomi.md`，退 `xiaomi_cn.md`），
     * 解析成「代号 → 中文机型名」。全部线路失败返回 null。
     *
     * RNA 用这套 Markdown 当机型库（`update_mobilemodels` + `parse_mm`）；现有 App 的
     * device.json 只有英文名，且比这里少很多老机型，所以只借它的「名字」补展示，不改设备码。
     */
    fun fetchMobileModels(): Map<String, String>? {
        for (file in RomRnaExtras.MOBILE_MODELS_FILES) {
            for (url in RomRnaExtras.mirrorCandidates(RomRnaExtras.mobileModelsUrl(file))) {
                val text = try {
                    httpGet(url, accept = "text/plain")
                } catch (t: Throwable) {
                    continue
                }
                val pairs = try {
                    RomRnaExtras.parseMobileModels(text)
                } catch (t: Throwable) {
                    emptyList()
                }
                if (pairs.isNotEmpty()) return RomRnaExtras.aliasMap(pairs)
            }
        }
        return null
    }

    private fun parseDeviceList(text: String): RemoteDeviceList? {
        // RNA load_xiaomi_devices()：先按原样解析，失败再修尾逗号重试（`,\s*([}\]]) ` → `\1`）
        val root = parseObjectTolerant(text) ?: return null
        val array = root.optJSONArray("devices") ?: return null
        val devices = ArrayList<RomDevice>(array.length())
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val name = o.optString("deviceName")
            val codeName = o.optString("deviceCodeName")
            val code = o.optString("deviceCode")
            if (codeName.isNotEmpty()) devices.add(RomDevice(name, codeName, code))
        }
        return RemoteDeviceList(root.optString("version"), devices)
    }

    private fun parseObjectTolerant(text: String): JSONObject? {
        try {
            return JSONObject(text)
        } catch (t: Throwable) {
            // 落到容错分支
        }
        return try {
            JSONObject(RomRnaExtras.repairTrailingCommas(text))
        } catch (t: Throwable) {
            null
        }
    }

    /**
     * RNA `find_xiaomi()`：按「设备代号」或「机型名」查设备表（都不分大小写）。
     *
     * 现有页面只按代号查（表单字段就叫设备代号），移植后用户把机型名粘进来也能查得动，
     * 这跟 RNA `--device` 同时收 `umi` 与 `Xiaomi 10` 的行为一致。
     */
    fun resolveDevice(typed: String, devices: List<RomDevice>): RomDevice? {
        val needle = typed.trim()
        if (needle.isEmpty()) return null
        return devices.firstOrNull { it.codeName.equals(needle, ignoreCase = true) }
            ?: devices.firstOrNull { it.name.equals(needle, ignoreCase = true) }
    }

    /** 设备码：安卓版本首字母 + 设备码 + 区域码 + 渠道码（如 WGHCNXM）。 */
    fun deviceCodeOf(
        androidVersion: String,
        device: RomDevice?,
        region: RomRegion,
        carrier: RomCarrier,
    ): String {
        val letter = RomCatalog.androidLetterOf(androidVersion) ?: return ""
        if (device == null || device.deviceCode.isEmpty()) return ""
        return letter + device.deviceCode + region.regionCode + carrier.code
    }

    /** 拼 codeNameExt：国行直接是代号（demo 机型例外），国际版补 _global 后缀。 */
    fun codeNameExtOf(codeName: String, region: RomRegion, carrier: RomCarrier): String {
        return if (region.append.isNotEmpty()) {
            codeName + region.append.replace("_global", "") + carrier.append + "_global"
        } else {
            if (region.regionCode == "CN" && carrier.code == "DM") {
                codeName + "_demo"
            } else {
                codeName + carrier.append
            }
        }
    }

    private fun buildRequestJson(
        branch: String?,
        androidVersion: String,
        codeNameExt: String,
        regionCode: String,
        romVersion: String,
        login: RomLoginData?,
    ): String {
        val json = JSONObject()
        // branch 为 null = RNA 的「不带分支」请求：整个 b 字段都不出现
        if (!branch.isNullOrEmpty()) json.put("b", branch)
        json.put("c", androidVersion)
        json.put("d", codeNameExt)
        json.put("f", "1")
        json.put("id", login?.userId.orEmpty())
        json.put("l", if (!codeNameExt.contains("_global")) "zh_CN" else "en_US")
        json.put("ov", romVersion)
        json.put("p", codeNameExt)
        json.put("pn", codeNameExt)
        json.put("r", regionCode)
        // 登录态下 security = ssecurity、token = serviceToken（与上游 generateJson 一致）
        json.put("security", login?.ssecurity.orEmpty())
        json.put("token", login?.serviceToken.orEmpty())
        json.put("unlock", "0")
        json.put("v", "MIUI-" + romVersion)
        if ((androidVersion.toFloatOrNull() ?: 0f) >= 15f) {
            json.put("options", JSONObject().put("av", "9.3.7"))
        }
        return json.toString()
    }

    /** 一次「加密 → POST → 解密」往返；[branch] 为 null 时发的是不带分支的补查。 */
    private fun fetchPlain(
        branch: String?,
        androidVersion: String,
        codeNameExt: String,
        regionCode: String,
        romVersion: String,
        login: RomLoginData?,
    ): Fetch {
        // 登录态可用 = 未过期 + 有 serviceToken + **ssecurity 非空**（见 [useLoginQuery]）。
        // 少了 ssecurity 就没法按登录态发：请求体只能用匿名密钥，服务端按 ssecurity 解不开 q，
        // 真机现场就是「HTTP 200 · 256 B · 已尝试 9 个候选（编号 1,2,3,4,5,9,10,11,12）」——
        // 候选 #6/#7/#8 被整组跳过。这种请求发出去注定解不开，所以这次**不再声称登录态可用**，
        // 直接退回匿名查询（s=1、公开密钥 miuiotavalided11）：真机上匿名分支是好的（entries=2）。
        val useLogin = useLoginQuery(login)
        if (login != null && login.usableForQuery && !useLogin) {
            AppLog.warn(
                TAG,
                "登录态缺 ssecurity（长度=0）：本次退回匿名查询（s=1、公开密钥）——" +
                    "不再发注定解不开的 s=2 请求，也不再声称登录态可用",
            )
        }
        // 登录态只有一把钥匙：账号的 ssecurity。它同时给**请求体加密**（RNA docstring 明写
        // 「已登录时改用账号 ssecurity 作为密钥」）与**响应解码候选 #6/#7/#8** 用，
        // 所以这里算一次、两处共用——以前请求侧只用匿名密钥、ssecurity 只喂了解码，
        // 服务端按 ssecurity 解不出 q，等于自断一半链路。
        val loginKey: String? = if (useLogin) login?.ssecurity else null
        val payload = buildRequestJson(
            branch = branch,
            androidVersion = androidVersion,
            codeNameExt = codeNameExt,
            regionCode = regionCode,
            romVersion = romVersion,
            login = if (useLogin) login else null,
        )

        val request = try {
            RomCrypto.encryptRequestFor(payload, loginKey, useLogin)
        } catch (t: Throwable) {
            return Fetch.Failed(RomErrorKind.Parse, t.message.orEmpty())
        }
        val encrypted = request.q

        // 登录态 q 走官方（带 `=` 填充）、匿名 q 走历史形态（无填充）；两种编码只差末尾几个 `=`，
        // 同一段密文换一种重发不改变语义——所以回包解不开时用另一种再发一次，
        // 专门排掉「服务端对填充挑剔」这一种可能。
        val paramsFor: (String) -> MutableList<Pair<String, String>> = { q ->
            mutableListOf(
                "q" to q,
                "t" to (if (useLogin) login?.serviceToken.orEmpty() else ""),
                "s" to (if (useLogin) "2" else "1"),
            )
        }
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
        // 只记「用哪一套钥匙」与参数形状，不记 token / 密文本身（AppLog 还会兜一层脱敏）
        AppLog.debug(
            TAG,
            "请求 " + endpoint + " s=" + (if (useLogin) "2" else "1") +
                " keySet=" + request.keySource +
                (if (request.keyNote.isEmpty()) "" else "(" + request.keyNote + ")") +
                " keyBytes=" + request.keySize +
                " qLen=" + encrypted.length + " tokenLen=" + (login?.serviceToken?.length ?: 0) +
                " branch=" + (branch ?: "(无)"),
        )
        if (request.keySource == RomCrypto.KEY_SOURCE_LOGIN_FALLBACK) {
            // 退回行为必须留下「为什么退」：不然下次还是只看到「已尝试 9 个候选」
            AppLog.warn(
                TAG,
                "登录态缺 ssecurity（长度=0）：请求体退回匿名密钥 miuiotavalided11，" +
                    "响应解码会跳过候选 #6/#7/#8",
            )
        }
        var response = try {
            postForm(endpoint, paramsFor(request.q), cookie)
        } catch (e: IOException) {
            AppLog.error(TAG, "网络异常 " + (e.message ?: ""))
            return Fetch.Failed(RomErrorKind.Network, e.message.orEmpty())
        } catch (t: Throwable) {
            AppLog.error(TAG, "请求异常 " + (t.message ?: ""))
            return Fetch.Failed(RomErrorKind.Network, t.message.orEmpty())
        }

        if (response.isBlank()) {
            AppLog.warn(TAG, "响应为空（HTTP 200 但 body 为空白）")
            return Fetch.Failed(RomErrorKind.EmptyResponse, "")
        }

        // 多策略解码：登录态下服务端可能直接回明文 JSON，不能再无脑「Base64 + AES 解密」
        // 登录态把 ssecurity 传进去：RNA 的 _xiaomi_request() docstring 写明「已登录时改用账号 ssecurity 作为密钥」，
        // 候选 #6/#7/#8 就是用它当 AES 密钥；匿名分支传 null，行为与以前完全一致。
        if (useLogin) RomSsecurity.log("登录态解码", loginKey)
        var decoded = RomCrypto.decodeResponse(response, loginKey)
        if (decoded == null && request.qFallback.isNotEmpty() && request.qFallback != request.q) {
            // 换一种 Base64 填充形态重发一次：能排掉「q 编码」这一种失败原因，
            // 剩下的才是真的「key / 模式不对」。
            AppLog.warn(TAG, "q 那一跳解不出回包：改用另一种 Base64 填充形态重发一次")
            val retry = try {
                postForm(endpoint, paramsFor(request.qFallback), cookie)
            } catch (t: Throwable) {
                AppLog.error(TAG, "重发异常 " + (t.message ?: ""))
                ""
            }
            if (retry.isNotBlank()) {
                response = retry
                decoded = RomCrypto.decodeResponse(retry, loginKey)
            }
        }
        if (decoded == null) {
            val detail = decodeFailureDetail(response, loginKey)
            AppLog.error(TAG, detail)
            return Fetch.Failed(RomErrorKind.Parse, detail)
        }
        // 命中候选编号必须进日志：`候选 #N` 是用户回传一行就能定位「登录态到底用哪套 AES 参数」的关键
        AppLog.info(
            TAG,
            "解码策略=" + decoded.label + " 命中候选 #" + decoded.candidateId +
                " 明文长度=" + decoded.plain.length,
        )
        if (decoded.plain.isBlank()) return Fetch.Failed(RomErrorKind.EmptyResponse, "")
        return Fetch.Ok(decoded.plain)
    }

    /**
     * @param retryRoot RNA 那次「不带分支」补查的响应；没补查或补查失败时为 null。
     */
    private fun parseResponse(root: JSONObject, retryRoot: JSONObject?): RomApiResult {
        val authResult = root.optInt("AuthResult", 0)
        val latest = root.optJSONObject("LatestRom")
        val current = root.optJSONObject("CurrentRom")
        val increment = root.optJSONObject("IncrementRom")
        val cross = root.optJSONObject("CrossRom")

        // RNA `_xiaomi_official()`：官方直链用哪一套 (版本, 文件名)、以及能不能用
        val plan = RomRnaExtras.officialPlan(root, retryRoot)

        val entries = ArrayList<RomEntry>(4)
        if (current != null && current.optString("version").isNotEmpty()) {
            // CurrentRom 通常不带 filename / filesize / md5。与上游 FetchRomInfoUseCase 的条件一致：
            // 只有当前包与最新包 md5 相同（= 已经是最新）时，才借用 LatestRom 的文件名拼下载链接；
            // 否则这条就是「本机当前版本」，没有可下载的包（不要拼出必然 404 的链接）。
            val samePackage = current.optString("md5").isNotEmpty() &&
                current.optString("md5") == latest?.optString("md5")
            entries.add(toEntry(RomEntryKind.Current, current, if (samePackage) latest else null, plan))
        }
        if (latest != null && latest.optString("version").isNotEmpty()) {
            entries.add(toEntry(RomEntryKind.Latest, latest, latest, plan))
        }
        if (increment != null && increment.optString("version").isNotEmpty()) {
            entries.add(toEntry(RomEntryKind.Incremental, increment, increment, plan))
        }
        if (cross != null && cross.optString("version").isNotEmpty()) {
            entries.add(toEntry(RomEntryKind.Cross, cross, cross, plan))
        }
        if (entries.isEmpty()) {
            AppLog.warn(TAG, "解析完成但没有任何版本条目 authResult=" + authResult)
            return RomApiResult(RomQueryState.Empty, authResult)
        }
        AppLog.info(TAG, "解析完成 entries=" + entries.size + " authResult=" + authResult)

        val notice = stripHtml(root.optJSONObject("gentleNotice")?.optString("text").orEmpty())
        return RomApiResult(
            state = RomQueryState.Success(entries, notice),
            authResult = authResult,
            xms = RomXms.parseUpdateInfo(root),
        )
    }

    private fun toEntry(
        kind: RomEntryKind,
        rom: JSONObject,
        fileSource: JSONObject?,
        plan: RomRnaExtras.OfficialPlan,
    ): RomEntry {
        val version = rom.optString("version")
        var rawFilename = fileSource?.optString("filename").orEmpty()
        var fileVersion = version
        // LatestRom 自己没下发文件名时，用「不带分支」补查到的 LatestRom 那一套（版本 + 文件名）。
        if (rawFilename.isEmpty() && kind == RomEntryKind.Latest && plan.available) {
            rawFilename = plan.fileName
            fileVersion = plan.version.ifEmpty { version }
        }
        val fileName = if (rawFilename.isEmpty()) "" else rawFilename.substringBefore(".zip") + ".zip"
        val officialAvailable = when (kind) {
            // 这两条的「可下载性」就是 RNA 那个 official 元组说了算
            RomEntryKind.Latest, RomEntryKind.Current -> plan.available
            // 增量包 / 跨版本包自带文件名，RNA 在这两处其实复用了同一个 official 元组（会把官方
            // 直链指到整包上）；这里按「各自文件 + 官方直链照给」处理，不复制那处串味。
            RomEntryKind.Incremental, RomEntryKind.Cross -> true
        }
        val downloads = downloadUrlsOf(
            version = fileVersion.ifEmpty { version },
            rawFilename = rawFilename,
            officialAvailable = officialAvailable,
        )
        return RomEntry(
            kind = kind,
            version = version,
            bigVersion = bigVersionOf(rom),
            androidBase = rom.optString("codebase"),
            branch = rom.optString("branch"),
            packageType = rom.optString("type"),
            device = rom.optString("device"),
            fileName = fileName,
            fileSize = rom.optString("filesize"),
            md5 = rom.optString("md5"),
            isBeta = rom.optInt("isBeta", 0) == 1,
            isGov = rom.optInt("isGov", 0) == 1,
            officialAvailable = officialAvailable,
            downloads = downloads,
            changelog = parseChangelog(rom.optJSONObject("changelog")),
        )
    }

    /**
     * 四条下载线路的 URL 构造：**官方直链 2 条 + CDN 2 条**。
     *
     * [rawFilename] 直接用服务端下发的那一份——它带签名查询串（`...zip?t=...&s=...`），
     * 拼进 URL 才是可下载的完整链接；结果卡片上显示的文件名是去掉签名后的裸文件名。
     * 官方直链不可用（[officialAvailable] = false）时只给 CDN 两条。
     *
     * 单独拆成函数是为了能纯 JVM 单测直接钉住「四条链接长什么样」（RomFormatTest）。
     */
    internal fun downloadUrlsOf(
        version: String,
        rawFilename: String,
        officialAvailable: Boolean,
    ): List<RomDownload> {
        if (rawFilename.isEmpty()) return emptyList()
        val base = version + "/" + rawFilename
        val out = ArrayList<RomDownload>(OFFICIAL_HOSTS.size + CDN_HOSTS.size)
        if (officialAvailable) {
            OFFICIAL_HOSTS.forEach { (label, host) -> out.add(RomDownload(label, host + "/" + base)) }
        }
        CDN_HOSTS.forEach { (label, host) -> out.add(RomDownload(label, host + "/" + base)) }
        return out
    }

    /** 与上游 RomInfoMapper 完全一致的大版本推导：HyperOS x.y → 含 816 的 MIUI → MIUI 大版本。 */
    private fun bigVersionOf(rom: JSONObject): String {
        val osBig = rom.optString("osbigversion")
        val big = rom.optString("bigversion")
        return when {
            osBig.isNotEmpty() && osBig != ".0" && osBig != "0.0" -> "HyperOS " + osBig
            big.contains("816") -> big.replace("816", "HyperOS 1.0")
            else -> "MIUI " + big
        }
    }

    private fun parseChangelog(changelog: JSONObject?): List<String> {
        if (changelog == null) return emptyList()
        val out = ArrayList<String>()
        val keys = changelog.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            out.add(key)
            val value = changelog.opt(key)
            if (value is JSONObject) {
                // 分品类写法：{ "category": { "txt": ["...", "..."] } }
                val txt = value.optJSONArray("txt")
                if (txt != null) for (i in 0 until txt.length()) out.add("· " + txt.optString(i))
            } else if (value is JSONArray) {
                // 新版写法：[ { "txt": "..." }, ... ]
                for (i in 0 until value.length()) {
                    val item = value.optJSONObject(i) ?: continue
                    val t = item.optString("txt")
                    if (t.isNotEmpty()) out.add("· " + t)
                }
            }
        }
        return out
    }

    /** 去掉小米温馨提示里的 HTML 标签（与上游同一套替换）。 */
    private fun stripHtml(raw: String): String {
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

    // —— HTTP ——

    private fun httpGet(url: String, accept: String = "application/json"): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 12_000
        conn.readTimeout = 20_000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Accept", accept)
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            if (code !in 200..299) throw IOException("HTTP " + code)
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun postForm(url: String, params: List<Pair<String, String>>, cookie: String): String {
        val body = params.joinToString("&") { (k, v) -> urlEncode(k) + "=" + urlEncode(v) }
            .toByteArray(Charsets.UTF_8)
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 15_000
        conn.readTimeout = 25_000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        conn.setRequestProperty("User-Agent", USER_AGENT)
        if (cookie.isNotEmpty()) conn.setRequestProperty("Cookie", cookie)
        try {
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            AppLog.info(TAG, "HTTP " + code + " 响应长度=" + text.length + " contentType=" + conn.contentType)
            if (code !in 200..299) throw IOException("HTTP " + code)
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun urlEncode(value: String): String {
        val sb = StringBuilder(value.length)
        for (b in value.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            val plain = ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' ||
                ch == '-' || ch == '_' || ch == '.' || ch == '~'
            if (plain) {
                sb.append(ch)
            } else {
                sb.append('%').append(HEX[c ushr 4]).append(HEX[c and 0x0F])
            }
        }
        return sb.toString()
    }

    private const val HEX = "0123456789ABCDEF"

    /** 与上游 LoginServiceImpl 的 UA 对齐（小米系统 WebView 风格），查询接口对聚合 UA 也接受。 */
    private const val USER_AGENT = "Dalvik/2.1.0 (Linux; U; Android 16; 2509FPN0BC Build/BP2A.250605.031.A3)"
}

/**
 * 这次查询能不能真的走登录态（`s=2` + ssecurity 加密）。
 *
 * 三个条件缺一不可：会话未过期（authResult != "3"）、拿到过 serviceToken、**ssecurity 非空**。
 * 最后一个以前没判：会话里 ssecurity 是空串时照样发 `s=2`，而请求体只能退回匿名密钥，
 * 服务端按 ssecurity 解不开 q，回包自然解不开（真机：HTTP 200 · 256 B · 9 个候选全失败）。
 * 现在这种会话**不再声称登录态可用**：退回匿名查询，至少能拿到结果。
 *
 * 纯函数，纯 JVM 单测直接钉住（RomLoginTwoFactorAuth2Test）。
 */
internal fun useLoginQuery(login: RomLoginData?): Boolean =
    login != null && login.usableForQuery && RomSsecurity.lengthOf(login.ssecurity) > 0
