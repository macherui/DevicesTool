package com.machrui.devicestool.romquery

import android.util.Log
import java.io.IOException
import java.net.URL

/**
 * 小米账号登录（passport）+ serviceToken 刷新 + 两步验证票据。
 *
 * 逐段移植自 YuKongA/Updater-KMP 的 `data/src/commonMain/kotlin/data/repository/LoginServiceImpl.kt`：
 *
 *  1. `POST /pass/serviceLoginAuth2`（表单 sid/hash/user/_json/_locale）→ 响应体带 `&&&START&&&`
 *     前缀的 JSON：ssecurity / passToken / nonce / location / userId / cUserId / result；
 *  2. 有 `notificationUrl` 说明要两步验证：再取 `identity/list` 判断是「验证器（不支持）」
 *     还是「手机 / 邮箱验证码（支持）」；
 *  3. 正常路径：`GET <location>&clientSign=<base64(sha1("nonce=<nonce>&<ssecurity>"))>&_userIdNeedEncrypt=true`，
 *     从响应的 Set-Cookie 里取 `serviceToken`；
 *  4. 过期后用 `passToken` 走 `/pass/serviceLogin` 静默换新 serviceToken（上游 refreshServiceToken）。
 *
 * **「读结果」这条链路曾经是「登录失败但没有任何原因」的现场**，这次逐条修掉：
 *
 *  1. **字符集**：正文不再一律按 UTF-8 解。passport 的网关 / 风控错误页常常是
 *     `text/html; charset=GBK`（甚至 GB18030），硬按 UTF-8 解会得到一串乱码，JSON 解析失败，
 *     `desc`/`tips` 全空。现在从 `Content-Type` 取 charset（缺省 UTF-8，解不开再退回 GB18030
 *     重试一次），见 [RomPassport.decodeBody]；
 *  2. **压缩**：gzip / deflate 都解，解压失败把原因写进诊断备注（旧实现用
 *     `runCatching{...}.getOrDefault(raw)` 静默吞掉）；
 *  3. **正文被丢弃**：非 2xx 的 body 照样交给分类器；302 → 200 的重定向链逐跳跟随，
 *     取**最后一跳**的 body，并且每一跳都收 Set-Cookie；
 *  4. **`&&&START&&&` 前缀**：BOM / 空白 / `&&&END&&&` 后缀都能剥（[RomPassport.stripPrefix]）；
 *  5. **消息拼装**：desc → tips → description → message → code → 响应原文片段（单行、截 220 字符），
 *     一条都空时至少给 `HTTP <status> · <Content-Type> · <body 是否为空>`；
 *  6. **空响应**：`HTTP 200` 但 body 为空 / 只有空白时，消息里明确写出 `empty body (0 B)`，
 *     UI 另外显示「服务端返回空响应（HTTP 200）」。
 *
 * 失败时同时打一条 `LoginDiag` logcat 日志（与弹窗里「复制诊断信息」的内容一致），便于真机抓取。
 *
 * 用 HttpURLConnection + 自带 cookie jar（Ktor 的 AcceptAllCookiesStorage 的等价物），
 * 不新增任何依赖。
 */
class RomLoginClient internal constructor(
    /** HTTP 出口：真机走 [RomLoginHttpTransport]，纯 JVM 单测注入假实现（RomLoginTwoFactorAuth2Test）。 */
    private val transport: RomLoginTransport,
) {

    /** 真机默认实现：HttpURLConnection + 手写 cookie jar。 */
    constructor() : this(RomLoginHttpTransport())

    /** 极简 cookie jar：登录流程里要靠它把 identity_session / serviceToken 串起来。 */
    private class CookieJar {
        private val cookies = LinkedHashMap<String, String>()

        fun header(): String = cookies.entries.joinToString("; ") { it.key + "=" + it.value }

        /** 大小写不敏感地取名字：服务端偶尔把 cookie 名的大小写写错，不能让会话因此丢掉。 */
        fun get(name: String): String? =
            cookies[name] ?: cookies.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

        /** 已经收下的 cookie **名**（只有名字，值永远不外传）。 */
        fun names(): List<String> = cookies.keys.toList()

        /** 收下这一跳的 Set-Cookie（名/值），返回**这一跳新写入的 cookie 名**——诊断里就靠它回答「到底下发了什么」。 */
        fun absorb(pairs: List<Pair<String, String>>): List<String> {
            if (pairs.isEmpty()) return emptyList()
            val stored = ArrayList<String>(pairs.size)
            for ((name, value) in pairs) {
                if (name.isEmpty() || value.isEmpty()) continue
                // 同一个 cookie 名的大小写变体只留一份（identity_session / Identity_Session）
                cookies.keys.firstOrNull { it.equals(name, ignoreCase = true) }?.let { cookies.remove(it) }
                cookies[name] = value
                stored.add(name)
            }
            return stored
        }

        fun clear() = cookies.clear()
    }

    private val jar = CookieJar()
    private var identitySession: String? = null

    /**
     * 本轮登录里 passport **已经下发过**的 `ssecurity`（可能来自 `serviceLoginAuth2`，
     * 包括「这次要两步验证」的那一次响应）。
     *
     * 两步验证是两跳：第一跳 auth2 的响应里经常就带着 ssecurity，第二跳（verifyPhone /
     * verifyEmail → location → serviceToken）不带。旧实现把第一跳的 ssecurity 直接丢了，
     * 第二跳再赋值一次空串，于是会话里就是空的。这里把它记下来，[finishServiceLogin]
     * 装配会话时当作「缓存值」使用——省一次补救请求，也避免补救失败时彻底丢值。
     */
    private var pendingSsecurity: String = ""

    /** 每次打开登录弹窗时重置，避免上一轮的 2FA 会话串进来。 */
    fun reset() {
        jar.clear()
        identitySession = null
        pendingSsecurity = ""
    }

    // ———— 登录 ————

    /**
     * @param sendJar 是否带上 cookie jar。初始登录必须 false（无状态 POST，见 [postBodyRaw] 的说明）；
     *   两步验证**通过之后**重跑 auth2 必须是 true——那时 jar 里已经有这一轮的 identity_session，
     *   带上去服务端才会认「已验证过的设备」，才会回 `result=ok` + ssecurity
     *   （官方 LoginServiceImpl.kt:139-141 就是这么取的）。
     * @param auth2Round 第几遍 auth2：1 = 首次；2 = 两步验证通过后按官方顺序重跑的那一遍
     *   （日志里标 `auth2#2`，便于从「设置 → 日志」一眼定位 ssecurity 的来源）。
     */
    fun login(
        account: String,
        password: String,
        global: Boolean,
        captcha: String = "",
        sendJar: Boolean = false,
        auth2Round: Int = 1,
    ): RomLoginOutcome {
        // 账号/密码原样进表单（只判空，不做 trim / 大小写 / 全角转换：改了就不再是用户那个密码）。
        if (account.isEmpty() || password.isEmpty()) {
            return RomLoginOutcome(RomLoginResult.EmptyCredentials, RomLoginDiag())
        }
        return try {
            serviceLoginAuth2(account, password, global, captcha, sendJar, auth2Round)
        } catch (e: IOException) {
            failed(RomLoginResult.NetworkError, transportDiag(account, e))
        } catch (t: Throwable) {
            failed(RomLoginResult.NetworkError, transportDiag(account, t))
        }
    }

    /** 两步验证：选验证方式（4 = 手机，8 = 邮箱）后发送验证码。 */
    fun sendTicket(flag: Int): Boolean {
        val cookie = identityCookie() ?: return false
        val apiPath = if (flag == 4) "/identity/auth/sendPhoneTicket" else "/identity/auth/sendEmailTicket"
        val url = ACCOUNT_URL + apiPath + "?_dc=" + System.currentTimeMillis()
        val body = listOf(
            "_json" to "true",
            "retry" to "0",
            "icode" to "",
        )
        return try {
            val result = postFormRaw(url, body, cookie = cookie)
            result.code in 200..299
        } catch (t: Throwable) {
            false
        }
    }

    /**
     * 提交两步验证码时带的 Cookie。
     *
     * 优先 `identity_session=<值>`；这一轮始终没拿到它时（真机实测过 authStart 200 / 24KB 但不下发
     * 这个 cookie），退回 jar 里现有的全部 cookie——有的环境会话挂在别的 cookie 上，服务端认就能继续，
     * 总比「验证码发送失败」四个字强。
     */
    private fun identityCookie(): String? =
        identitySession?.let { "identity_session=" + it }?.ifEmpty { null }
            ?: jar.header().ifEmpty { null }

    /**
     * 提交两步验证码。
     *
     * 正确链路是「`verifyPhone/verifyEmail` 返回 location → 用 clientSign 签名后 GET 它 → 拿 serviceToken」。
     * 旧实现写成「换 location 之后**重新跑一遍 serviceLoginAuth2**」：该账号本来就要两步验证，
     * 服务端于是再回一个 notificationUrl，界面退回「发送验证码」——用户输对验证码也永远进不去。
     *
     * @return 验证码错误 → [RomLoginResult.VerificationCodeError]；验证通过 → 直接完成登录的结果。
     */
    fun submitTicket(account: String, password: String, global: Boolean, flag: Int, ticket: String): RomLoginOutcome {
        val cookie = identityCookie()
        if (cookie.isNullOrEmpty()) {
            // 旧实现直接回 ServerRejected(null, "") —— UI 只能显示「但没有返回原因」。
            // 现在必须说清是哪一步丢了：两步验证的 identity_session 根本没建立起来。
            val report = RomPassport.buildDiagReport(
                url = ACCOUNT_URL + "/identity/auth/verifyTicket",
                requestFields = emptyList(),
                account = account,
                meta = null,
                rawBody = "",
                extra = "identity_session=null（两步验证会话没有建立，无法提交验证码）",
            )
            val said = "identity_session 丢失：两步验证会话没有建立"
            return failed(
                RomLoginResult.ServerRejected(null, said),
                RomLoginDiag(status = 0, contentType = "", serverSaid = said, report = report, emptyBody = true),
            )
        }
        val outcome = try {
            verifyTicket(flag, ticket, cookie)
        } catch (t: Throwable) {
            return failed(RomLoginResult.NetworkError, transportDiag(account, t))
        }
        if (outcome.code == RomPassport.CODE_VERIFICATION_CODE) {
            return failed(RomLoginResult.VerificationCodeError, outcome.diag)
        }
        if (outcome.code != 0) {
            return failed(RomLoginResult.ServerRejected(outcome.code, outcome.message), outcome.diag)
        }

        val extra = StringBuilder("verifyTicket ok")

        // ———— 与官方（LoginServiceImpl.kt:66-92、190-213）**逐跳一致**的三步 ————
        //   1. verify 通过（code==0）→ GET(location)：带 identity_session，逐跳吸收 Set-Cookie；
        //   2. **重新整跑一遍 serviceLoginAuth2**（带 cookie jar）：服务端这才回 result=ok + ssecurity，
        //      这一遍的响应才是 ssecurity / passToken / userId / cUserId 的**唯一**来源；
        //   3. 这一遍仍没有 ssecurity，才落三级补救（响应值 → 缓存 → /pass/serviceLogin）。
        val verifyLocation = outcome.verdict.location
        if (verifyLocation.isNotEmpty()) {
            val hop = runCatching { get(verifyLocation, cookie = cookie) }.getOrNull()
            if (hop == null) {
                extra.append(" · verify location 请求异常")
            } else {
                // trace 里只有状态码 / 字节数 / cookie **名**（值永远不进日志）
                extra.append(" · verify location ").append(hop.trace)
            }
        } else {
            extra.append(" · verify 响应里没有 location")
        }

        // 关键：这一遍 **必须带 jar**（sendJar = true）。jar 里已经有 identity_session / pass_ptd，
        // 服务端认「已验证过的设备」，才会回 result=ok + ssecurity。
        // 旧实现在这里先换一次 serviceToken、只在不成功时才带 jar 重跑 auth2——顺序与官方相反，
        // 于是 ssecurity 只能指望三级补救，真机就出现了「长度=0」。
        extra.append(" · 2FA 通过后重跑 auth2#2（cookie jar: ")
            .append(jar.names().joinToString(",").ifBlank { "(empty)" })
            .append("）")
        val second = login(account, password, global, sendJar = true, auth2Round = 2)
        if (second.result is RomLoginResult.Success) {
            return RomLoginOutcome(second.result, second.diag.withExtra(extra.toString()))
        }
        extra.append(" · auth2#2 未拿下：")
            .append(second.diag.serverSaid.ifBlank { second.result.javaClass.simpleName })

        // 兜底：auth2#2 没成功时，拿 verify 那一跳的 location 直接换 serviceToken（旧路径）。
        // ssecurity 仍走三级补救——本轮早先某一跳下发过的话（pendingSsecurity）这里还能捡回来。
        // 但**绝不**把「再次要求两步验证」当成成功状态退回验证码界面，那正是上一版的原地打转。
        val finished = finishServiceLogin(
            verdict = outcome.verdict,
            global = global,
            extra = extra,
            cookie = cookie,
            source = RomSsecuritySource.Verify,
        )
        if (finished is RomLoginResult.Success) {
            return RomLoginOutcome(finished, outcome.diag.withExtra(extra.toString()))
        }
        val said = if (second.result is RomLoginResult.TwoFactorRequired) {
            "验证码已通过，但服务端没有签发 serviceToken，并再次要求两步验证"
        } else {
            "验证码已通过，但换 serviceToken 失败：" +
                second.diag.serverSaid.ifBlank { "auth2#2 与 verify location 都没换来 token" }
        }
        return failed(
            RomLoginResult.ServerRejected(null, said),
            outcome.diag.withExtra(extra.toString()).copy(serverSaid = said, emptyBody = false),
        )
    }

    private data class TicketOutcome(
        val code: Int,
        val message: String,
        val diag: RomLoginDiag,
        /** verifyPhone / verifyEmail 的响应（含 location / nonce / ssecurity / passToken / userId）。 */
        val verdict: RomAuth2Verdict,
    )

    private fun verifyTicket(flag: Int, ticket: String, cookie: String): TicketOutcome {
        val apiPath = if (flag == 4) "/identity/auth/verifyPhone" else "/identity/auth/verifyEmail"
        val url = ACCOUNT_URL + apiPath + "?_dc=" + System.currentTimeMillis()
        val fields = listOf("_flag", "ticket", "trust", "_json")
        val body = listOf(
            "_flag" to flag.toString(),
            "ticket" to ticket,
            "trust" to "true",
            "_json" to "true",
        )
        val response = postFormRaw(url, body, cookie = cookie)
        // 与 auth2 同一套解析：验证通过的响应里带着 location / nonce / ssecurity / passToken，
        // 正是换 serviceToken 需要的字段。旧实现只 `get(location)` 一下就把结果扔掉，
        // 然后在外面重跑 auth2，于是又回到两步验证。
        val verdict = RomPassport.parseAuth2(response.text, response.meta(fields))
        val json = RomJson.parseObject(RomPassport.stripPrefix(response.text))
        val code = json?.get("code").asIntOrNull() ?: verdict.code ?: -1
        val message = (json?.get("desc").asText().orEmpty())
            .ifEmpty { json?.get("tips").asText().orEmpty() }
            .ifEmpty { verdict.serverMessage }
            // 连 desc/tips 都没有：把状态码与正文片段带出来，不再吞成空串
            .ifEmpty { "HTTP " + response.code + " · " + RomPassport.snippet(response.text) }
        val diag = RomLoginDiag(
            status = response.code,
            contentType = response.contentType,
            serverSaid = response.saidLine(),
            report = RomPassport.buildDiagReport(
                url = url,
                requestFields = fields,
                account = "",
                meta = response.meta(fields),
                rawBody = response.text,
                extra = "verifyTicket " + response.trace + " · code=" + code,
                cookieNames = jar.names(),
            ),
            emptyBody = response.bodyBytes == 0 || response.text.isBlank(),
        )
        return TicketOutcome(code, message, diag, verdict)
    }

    private fun serviceLoginAuth2(
        account: String,
        password: String,
        global: Boolean,
        captcha: String,
        sendJar: Boolean,
        auth2Round: Int = 1,
    ): RomLoginOutcome {
        // 这一跳的 ssecurity 来源标签（auth2#1 / auth2#2）：成功日志里就写它
        val source = RomSsecuritySource.auth2(auth2Round)
        val first = requestAuth2(account, password, global, captcha, sendJar)
        // 区域 / sid 与账号不匹配时，passport 会回一个「归不了类」的拒绝（70001 一类）。
        // 上游把 sid 交给用户手勾的「国际版账号」；本应用在拿到未知拒绝时自动换另一个 sid
        // 再试一次，成功就以成功那次为准——用户不必先猜对这个开关。
        val crossed = if (first.verdict.kind == RomAuth2Kind.ServerError) {
            requestAuth2(account, password, !global, captcha, sendJar)
        } else {
            null
        }
        // 换 sid 的那一跳只在 first 是「服务端拒绝」时才有值；它的结局决定要不要采用它。
        // 不要写成 `retryWon && crossed != null`：retryWon 本身已蕴含 crossed != null，
        // 编译器会把后半段判成恒真（旧写法就是那条 w: Condition is always 'true'）。
        val used = crossed?.takeIf { retry ->
            retry.verdict.kind == RomAuth2Kind.Success || retry.verdict.kind == RomAuth2Kind.TwoFactor
        } ?: first
        // 采用的就是换 sid 那次（不是 first 这个对象）时，说明这次重试赢了
        val retryWon = used !== first
        val usedGlobal = if (retryWon) !global else global
        val verdict = used.verdict
        // 这一跳（哪怕结局是「要两步验证」）下发的 ssecurity 先收好：两跳之间不能把值丢掉
        if (verdict.ssecurity.isNotEmpty()) pendingSsecurity = verdict.ssecurity
        // 后续步骤（2FA / 换 serviceToken）的现场：追进诊断报告，别让「最后一步失败」变成空原因
        val extra = StringBuilder()
        val result: RomLoginResult = when (verdict.kind) {
            RomAuth2Kind.TwoFactor -> twoFactorResult(verdict, extra)

            RomAuth2Kind.VerificationCode -> RomLoginResult.VerificationCodeError

            // 服务端要图形验证码 —— 本轮不接验证码图片，但必须说清原因，绝不能谎报密码错。
            RomAuth2Kind.CaptchaRequired ->
                RomLoginResult.CaptchaRequired(verdict.serverMessage, verdict.captchaUrl)

            RomAuth2Kind.WrongPassword -> RomLoginResult.WrongPassword(verdict.serverMessage)

            RomAuth2Kind.AccountLocked -> RomLoginResult.AccountLocked(verdict.serverMessage)

            RomAuth2Kind.AccountNotFound -> RomLoginResult.AccountNotFound(verdict.serverMessage)

            RomAuth2Kind.RateLimited -> RomLoginResult.RateLimited(verdict.serverMessage)

            RomAuth2Kind.ServerBusy -> RomLoginResult.ServerBusy(verdict.serverMessage)

            // 缺 ssecurity 只是拿不到 clientSign，不代表登录失败：rna 的 _xiaomi_service_token
            // 在 ssecurity 为空时照样去打 location（它的调用方并不预检 ssecurity）。
            // 这里也试一次，拿到 serviceToken 就算成功，拿不到才回 SecurityError。
            RomAuth2Kind.SecurityError -> {
                val attempt = finishServiceLogin(verdict, usedGlobal, extra, null, source)
                if (attempt is RomLoginResult.Success) attempt else RomLoginResult.SecurityError
            }

            RomAuth2Kind.ServerError -> RomLoginResult.ServerRejected(verdict.code, verdict.serverMessage)

            RomAuth2Kind.Success -> finishServiceLogin(verdict, usedGlobal, extra, null, source)
        }
        return outcome(result, diagOf(account, used, extra.toString()))
    }

    /**
     * 发一次 serviceLoginAuth2 并分类。
     *
     * - 表单字段与顺序由 [RomPassport.auth2Form] 统一产出（纯 JVM 单测钉住）；
     * - 非 2xx 但**有正文**时照样交给分类器（passport 的错误 JSON 经常随 4xx 返回）；
     * - 非 2xx 且正文为空时，消息里必须带出状态码与「empty body」，不能成为空串；
     * - 「服务端繁忙 / 临时不可用」退避 700ms 自动重试一次（风控与网关抖动很常见），
     *   只重试这一类：密码错 / 验证码 / 锁号重试没有意义。
     */
    private fun requestAuth2(
        account: String,
        password: String,
        global: Boolean,
        captcha: String,
        sendJar: Boolean,
    ): Auth2Attempt {
        val form = RomPassport.auth2Form(account, password, global, captcha)
        val fields = form.map { it.first }
        // 初始登录 sendJar = false：serviceLoginAuth2 必须是干净的 POST（见 postBodyRaw 的说明）。
        var response = postBodyRaw(AUTH2_URL, RomPassport.encodeForm(form), cookie = null, sendJar = sendJar)
        var verdict = verdictOf(response, fields)
        if (verdict.kind == RomAuth2Kind.ServerBusy) {
            runCatching { Thread.sleep(RETRY_DELAY_MS) }
            val retry = postBodyRaw(AUTH2_URL, RomPassport.encodeForm(form), cookie = null, sendJar = sendJar)
            if (retry.text.isNotBlank()) {
                response = retry
                verdict = verdictOf(retry, fields)
            }
        }
        return Auth2Attempt(verdict = verdict, meta = response.meta(fields), url = AUTH2_URL, fields = fields)
    }

    /** 正文 + HTTP 现场一起进分类器；非 2xx 空正文归「服务端繁忙」（消息里仍带状态码）。 */
    private fun verdictOf(response: HttpResult, fields: List<String>): RomAuth2Verdict {
        val meta = response.meta(fields)
        if (response.code !in 200..299 && response.text.isBlank()) {
            return RomAuth2Verdict(kind = RomAuth2Kind.ServerBusy, raw = "", meta = meta)
        }
        return RomPassport.parseAuth2(response.text, meta)
    }

    /**
     * 用 location 换 serviceToken；四种来源都试过还拿不到就返回 null。
     *
     * 真机实测（两步验证通过之后）：location 是 `pass/serviceLoginAuth2/end?...&identityToken=...&_sign=...`，
     * GET 回来是 **HTTP 200 + 1189 B**，既没有 302、也没有 `Set-Cookie: serviceToken`。所以这里不能只盯 cookie：
     *
     *  1. `Set-Cookie`（正常路径，serviceToken 在 302 上下发）；
     *  2. 响应**正文**里的 token（JSON 字段 / query / JS 变量 —— STS 那一跳常常就写在正文里）；
     *  3. 正文是前端跳转页时（meta refresh / location.href）跟一跳再找；
     *  4. location 里的 `callback`（解码后）——有的环境 token 只在 callback 这一跳下发。
     *
     * 候选 URL 也有两个：**原样 location**（`end` 这类自带 `_sign` 的地址再追加
     * `_userIdNeedEncrypt=true` 有可能让签名失效）与 rna 那套 [RomPassport.signedLocation]。
     */
    private fun serviceTokenFromLocation(
        location: String,
        verdict: RomAuth2Verdict,
        cookie: String?,
        extra: StringBuilder,
    ): String? {
        val candidates = LinkedHashSet<String>()
        if (location.contains("_sign=") || location.contains("identityToken=")) candidates.add(location)
        candidates.add(RomPassport.signedLocation(location, verdict.nonce, verdict.ssecurity))
        for (url in candidates) {
            val step = get(url, cookie = cookie)
            extra.append(" · ").append(step.trace)
            extra.append(" · page: ").append(RomPassport.describePage(step.text, 200))
            val fromCookie = jar.get("serviceToken")
            if (!fromCookie.isNullOrEmpty()) return fromCookie
            val fromBody = RomPassport.extractServiceToken(step.text)
            if (!fromBody.isNullOrEmpty()) {
                extra.append(" · serviceToken 取自正文")
                return fromBody
            }
            val target = RomPassport.extractRedirectTarget(step.text)
            if (!target.isNullOrEmpty()) {
                val resolved = runCatching { URL(URL(url), target).toString() }.getOrNull()
                if (!resolved.isNullOrEmpty()) {
                    val hop = get(resolved, cookie = cookie)
                    extra.append(" · follow ").append(hop.trace)
                    val token = jar.get("serviceToken") ?: RomPassport.extractServiceToken(hop.text)
                    if (!token.isNullOrEmpty()) return token
                }
            }
        }
        val callback = RomPassport.decodeQueryParam(location, "callback")
        if (!callback.isNullOrEmpty() && callback != location) {
            val hop = get(callback, cookie = cookie)
            extra.append(" · callback ").append(hop.trace)
            val token = jar.get("serviceToken") ?: RomPassport.extractServiceToken(hop.text)
            if (!token.isNullOrEmpty()) return token
        }
        return null
    }

    /** 认证通过之后：location + clientSign 换 serviceToken，取出 userId / cUserId。 */
    private fun finishServiceLogin(
        verdict: RomAuth2Verdict,
        global: Boolean,
        extra: StringBuilder,
        /** 两步验证之后换 token 时要把 identity_session 带上；普通登录传 null（jar 里的照样会带上）。 */
        cookie: String? = null,
        /** 这一跳的 ssecurity 来自哪（auth2#1 / auth2#2 / verify）：只用于取值链标签与日志。 */
        source: RomSsecuritySource = RomSsecuritySource.Auth2First,
    ): RomLoginResult {
        val location = verdict.location
        if (location.isEmpty()) {
            extra.append("location 为空，无法换 serviceToken")
            return RomLoginResult.ServerRejected(verdict.code, verdict.serverMessage)
        }
        // URL 拼装统一由 RomPassport.signedLocation 产出（纯 JVM 单测钉住），等价于 rna 的
        // "{}{}{}&_userIdNeedEncrypt=true".format(location, "&clientSign=", quote(sign))。
        // 只记 path（不记 userId / query），够判断是 pass/serviceLogin 还是 .../serviceLoginAuth2/end
        extra.append("serviceLogin path=")
            .append(location.substringAfter("//", "").substringBefore('?').ifEmpty { "(none)" })
        val serviceToken = serviceTokenFromLocation(location, verdict, cookie, extra)

        // userId 有三个来源：响应体 → Set-Cookie(userId) → 响应体的 cUserId。
        // rna 只读响应体的 info.get("userId")，也不会因为它为空就判失败；这里多兜两层，
        // 免得出现「密码明明对了，只因为 userId 走了 cookie 就被当成服务端拒绝」。
        val userId = verdict.userId
            .ifEmpty { jar.get("userId").orEmpty() }
            .ifEmpty { verdict.cUserId }
        if (serviceToken.isNullOrEmpty()) {
            extra.append(" · cookie 与正文里都没有 serviceToken")
            return RomLoginResult.SecurityError
        }
        if (userId.isEmpty()) {
            extra.append(" · 没拿到 userId（响应体与 Set-Cookie 都没有）")
            return RomLoginResult.ServerRejected(verdict.code, verdict.serverMessage)
        }

        // ssecurity 是登录态查询**唯一**的 AES 密钥：请求体的 `q` 用它加密，响应解码的候选
        // #6/#7/#8 也用它当密钥。两步验证路径（verify 的响应只给 location / passToken）曾经在
        // 这里直接 `ssecurity = verdict.ssecurity` 把空串存进会话，于是查询侧 loginKey 为空 →
        // 候选 #6/#7/#8 整组被跳过 → 真机日志里「已尝试 9 个候选（编号 1,2,3,4,5,9,10,11,12）」。
        //
        // 现在的取值链：**本次响应里的值 → 本轮缓存（auth2#1 下发过的话）→ 现场补救（serviceLogin）**。
        // 每一级都带来源标签，成功时只打一行 `ssecurity 来源=auth2#2 长度=N`（值本身不进日志）：
        // 下次真机上拿不到 ssecurity，用户从日志页复制这一行就能看出断在哪一级。
        val pick = RomSsecurity.pick(
            primary = verdict.ssecurity,
            cached = pendingSsecurity,
            primarySource = source,
        ) {
            RomSsecurityPick(
                recoverSsecurity(global, verdict.passToken, userId, extra),
                RomSsecuritySource.ServiceLogin,
            )
        }
        RomSsecurity.logPick("登录成功", pick)

        // 官方口径（LoginServiceImpl.kt:139-141）：`result=="ok"` **且 ssecurity 非空**才算登录成功。
        // 三级补救全空时**不再**把一份没有 ssecurity 的会话当成「登录态可用」——那正是
        // 「登录成功、查询却永远解不开（跳过候选 #6/#7/#8）」的来源。
        if (pick.length == 0) {
            extra.append(" · ssecurity 三级补救全部失败（响应值 / 缓存 / serviceLogin 都没给）")
            return RomLoginResult.SecurityError
        }

        return RomLoginResult.Success(
            loginDataWith(
                global = global,
                serviceToken = serviceToken,
                userId = userId,
                cUserId = verdict.cUserId,
                passToken = verdict.passToken,
                ssecurity = pick.value,
            ),
        )
    }

    /**
     * 现场补救 `ssecurity`：登录链路里它有两个会丢的位置。
     *
     *  1. **两步验证路径**（`verifyPhone` / `verifyEmail` → [finishServiceLogin]）：响应只有
     *     location / passToken，不下发 ssecurity —— 这就是「登录成功、查询却解不开」的根因；
     *  2. 个别环境下的 `serviceLoginAuth2` 成功响应也不带它（只给 location + passToken）。
     *
     * 补救端点与上游 `refreshServiceToken` 同一个：拿这一轮**已经到手**的
     * serviceToken / passToken / userId 再问一次 `/pass/serviceLogin?_json=true`，
     * 它回的就是带 ssecurity 的 JSON。三套 cookie 依次试，谁先给就用谁。
     *
     * 只有确实缺 ssecurity 时才会走到这里（见 [RomSsecurity.resolve]）；失败也不改变登录结果，
     * 只是把「补救失败」写进诊断报告的 extra 里。
     */
    private fun recoverSsecurity(
        global: Boolean,
        passToken: String,
        userId: String,
        extra: StringBuilder,
    ): String {
        val url = ACCOUNT_URL + "/pass/serviceLogin?sid=" + RomPassport.sidFor(global) + "&_json=true"
        val serviceToken = jar.get("serviceToken").orEmpty()
        val pass = passToken.ifEmpty { jar.get("passToken").orEmpty() }
        val userIdPart = if (userId.isEmpty()) "" else "; userId=" + userId
        val cookies = LinkedHashSet<String>()
        if (serviceToken.isNotEmpty()) cookies.add("serviceToken=" + serviceToken + userIdPart)
        if (pass.isNotEmpty()) cookies.add("passToken=" + pass + userIdPart)
        jar.header().takeIf { it.isNotEmpty() }?.let { cookies.add(it) }
        if (cookies.isEmpty()) {
            extra.append(" · ssecurity 补救：没有可用 cookie（serviceToken / passToken 都是空）")
            return ""
        }
        for (cookie in cookies) {
            val response = runCatching { get(url, cookie = cookie, target = CookieJar()) }.getOrNull()
            if (response == null) {
                extra.append(" · ssecurity 补救请求异常")
                continue
            }
            // 只记 HTTP 现场（状态码 / 字节数 / 下了哪些 cookie 名），正文不进诊断报告
            extra.append(" · ssecurity 补救 ").append(response.trace)
            val recovered = RomSsecurity.fromResponse(response.text)
            if (recovered.isNotEmpty()) return recovered
        }
        extra.append(" · ssecurity 补救失败：serviceLogin 三套 cookie 都没有下发 ssecurity")
        return ""
    }

    /**
     * 两步验证：判断「验证器」还是「验证码」，后者把 options 交给 UI 选择。
     *
     * 旧实现在这里有三条 `ServerRejected(null, "")`（缺 context / 缺 identity_session /
     * 没有可选项），三条都把已经拿到的服务端事实全扔掉，UI 只能显示「没有返回原因」。
     * 现在每一条都把「卡在哪一步、那一跳的 HTTP 状态与正文」写进 [extra] → 诊断报告。
     */
    private fun twoFactorResult(verdict: RomAuth2Verdict, extra: StringBuilder): RomLoginResult {
        val notificationUrl = verdict.notificationUrl
        val context = queryParam(notificationUrl, "context")
        if (context.isNullOrEmpty()) {
            extra.append("notificationUrl 缺 context 参数：").append(RomPassport.snippet(notificationUrl, 120))
            return RomLoginResult.ServerRejected(verdict.code, verdict.serverMessage)
        }
        // 1) 打开 authStart：正常路径就在这里用 Set-Cookie 下发 identity_session
        val page = get(notificationUrl, cookie = null)
        extra.append("authStart ").append(page.trace)
        var session = jar.get("identity_session")
        if (session.isNullOrEmpty()) {
            // 2) 没下发就先从页面里兜底找（隐藏字段 / JS 变量），再不行也照样试 identity/list
            val fromPage = RomPassport.extractIdentitySession(page.text)
            if (!fromPage.isNullOrEmpty()) {
                session = fromPage
                extra.append(" · identity_session 取自 authStart 页面（cookie 未下发）")
            } else {
                extra.append(" · 没有 identity_session（jar: ")
                    .append(jar.names().joinToString(",").ifBlank { "(empty)" })
                    .append("）")
            }
        }
        // 3) 这一页到底是什么？登录页 / 验证页 / 风控页 / JSON —— 真机排障的第一现场
        extra.append(" · page: ").append(RomPassport.describePage(page.text))

        val listUrl = notificationUrl.replace("fe/service/identity/authStart", "identity/list")
        // 没有 identity_session 也照样打一次 identity/list：有的环境会话走别的 cookie，服务端认就继续
        val list = get(listUrl, cookie = session?.let { "identity_session=" + it })
        extra.append(" · identity/list ").append(list.trace)
        if (session.isNullOrEmpty()) {
            // identity/list 这一跳可能才把会话种下来
            session = jar.get("identity_session") ?: RomPassport.extractIdentitySession(list.text)
        }
        val parsed = RomPassport.parseTwoFactorOptions(list.text)
        if (parsed.authenticator) return RomLoginResult.TwoFactorUnsupported
        if (parsed.options.isEmpty()) {
            extra.append(" 没有可用验证方式：").append(RomPassport.snippet(list.text, 120))
            return RomLoginResult.ServerRejected(verdict.code, verdict.serverMessage)
        }
        if (!session.isNullOrEmpty()) {
            identitySession = session
        } else {
            extra.append(" · 仍没有 identity_session，提交验证码可能失败")
        }
        return RomLoginResult.TwoFactorRequired(parsed.options)
    }

    // ———— serviceToken 刷新 ————

    /** 与上游 refreshServiceToken 等价：passToken 静默换新 token；失败返回 null。 */
    fun refresh(data: RomLoginData): RomLoginData? {
        val passToken = data.passToken ?: return null
        val userId = data.userId ?: return null
        val sid = RomPassport.sidFor(data.accountType == "GL")
        return try {
            val freshJar = CookieJar()
            val url = ACCOUNT_URL + "/pass/serviceLogin?sid=" + sid + "&_json=true"
            val response = get(url, cookie = "passToken=" + passToken + ";userId=" + userId, target = freshJar)
            val json = RomJson.parseObject(RomPassport.stripPrefix(response.text)) ?: return null
            // 换 token 的响应偶尔不含 ssecurity：这时沿用会话里已有的那一份（缓存复用不能把值洗成空）
            val ssecurity = RomSsecurity.resolve(json["ssecurity"].asText(), data.ssecurity) { "" }
            val location = json["location"].asText()
            if (ssecurity.isEmpty() || location.isEmpty()) return null
            val nonce = json["nonce"].asText()
            val newPassToken = json["passToken"].asText()
            get(
                RomPassport.signedLocation(location, nonce, ssecurity),
                cookie = null,
                target = freshJar,
            )
            val serviceToken = freshJar.get("serviceToken") ?: return null
            RomSsecurity.log("刷新", ssecurity)
            data.copy(
                authResult = "1",
                ssecurity = ssecurity,
                serviceToken = serviceToken,
                cUserId = json["cUserId"].asText().ifEmpty { data.cUserId },
                passToken = newPassToken.ifEmpty { passToken },
            )
        } catch (t: Throwable) {
            null
        }
    }

    // ———— 诊断 ————

    /** 一次 302 → 200 重定向链的现场（最后一跳的正文 + 跳数）。 */
    private data class HttpResult(
        val url: String,
        val code: Int,
        val contentType: String,
        val contentEncoding: String,
        val bodyBytes: Int,
        val text: String,
        val charset: String,
        val note: String,
        val location: String,
        val redirects: Int,
        /** 这一跳 Set-Cookie 里的 cookie **名**（值不记录）。 */
        val cookieNames: List<String> = emptyList(),
        /** 一跳或多跳的现场：`HTTP 200 · 24579 B · cookies: (none)`（多跳用 → 连起来）。 */
        val trace: String = "",
    ) {
        fun meta(fields: List<String>): RomPassport.RomHttpMeta = RomPassport.RomHttpMeta(
            url = url,
            status = code,
            contentType = contentType,
            contentEncoding = contentEncoding,
            bodyBytes = bodyBytes,
            bodyLooksEmpty = text.isBlank(),
            redirects = redirects,
            decodeNote = note,
            requestFields = fields,
        )

        /** `HTTP 200 · text/html; charset=GBK · <原文片段>`（弹窗里「Server said:」那一行）。 */
        fun saidLine(): String {
            val ct = contentType.ifBlank { "unknown content-type" }
            val head = "HTTP " + code + " · " + ct
            val tail = when {
                bodyBytes == 0 -> "empty body (0 B)"
                text.isBlank() -> "blank body (" + bodyBytes + " B)"
                else -> RomPassport.snippet(text)
            }
            return head + " · " + tail
        }
    }

    private class Auth2Attempt(
        val verdict: RomAuth2Verdict,
        val meta: RomPassport.RomHttpMeta,
        val url: String,
        val fields: List<String>,
    )


    private fun diagOf(account: String, attempt: Auth2Attempt, extra: String): RomLoginDiag {
        val verdict = attempt.verdict
        val meta = attempt.meta
        val said = listOf(verdict.serverSaid, extra)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        val report = RomPassport.buildDiagReport(
            url = attempt.url,
            requestFields = attempt.fields,
            account = account,
            meta = meta,
            rawBody = verdict.raw,
            extra = extra,
            serverSaidLine = verdict.serverSaid,
            cookieNames = jar.names(),
        )
        return RomLoginDiag(
            status = meta.status,
            contentType = meta.contentType,
            serverSaid = said,
            report = report,
            emptyBody = meta.bodyBytes == 0 || meta.bodyLooksEmpty,
        )
    }

    /** 连一个字节都没拿到服务端（DNS / TLS / 超时）：也要留下原因，而不是「网络异常」四个字。 */
    private fun transportDiag(account: String, error: Throwable): RomLoginDiag {
        val detail = error.javaClass.simpleName + ": " + (error.message ?: "")
        val report = RomPassport.buildDiagReport(
            url = AUTH2_URL,
            requestFields = listOf("sid", "user", "_json", "_locale"),
            account = account,
            meta = null,
            rawBody = "",
            extra = "transport: " + detail,
        )
        return RomLoginDiag(
            status = 0,
            contentType = "",
            serverSaid = "transport: " + detail,
            report = report,
            emptyBody = true,
        )
    }

    /** cookie 名列表的一行文本（空就是 `(none)`）；**值永远不会出现在任何日志里**。 */
    private fun cookieNamesText(names: List<String>): String =
        if (names.isEmpty()) "(none)" else names.distinct().joinToString(", ")

    private fun outcome(result: RomLoginResult, diag: RomLoginDiag): RomLoginOutcome {
        val ok = result is RomLoginResult.Success || result is RomLoginResult.TwoFactorRequired
        if (!ok) logDiag(diag)
        return RomLoginOutcome(result, diag)
    }

    private fun failed(result: RomLoginResult, diag: RomLoginDiag): RomLoginOutcome = outcome(result, diag)

    /** logcat：一行「Server said」+ 一份完整诊断报告（与弹窗里复制的内容一致）。 */
    private fun logDiag(diag: RomLoginDiag) {
        if (diag.report.isEmpty() && diag.serverSaid.isEmpty()) return
        runCatching {
            Log.i(LOG_TAG, "server-said: " + diag.serverSaid)
            Log.i(LOG_TAG, diag.report)
        }
    }

    // ———— 底层 HTTP ————

    /**
     * GET，**手动跟随 302**，每一跳都把 Set-Cookie 收进 cookie jar，并返回**最后一跳**的正文。
     *
     * 为什么不用 HttpURLConnection 的自动跳转：自动跳转只把**最后一跳**的响应头留在
     * conn.headerFields 上，中间 302 上的 Set-Cookie 全部丢掉。而 passport 换 serviceToken
     * 时恰恰是「location → 302(Set-Cookie: serviceToken=...) → callback」，丢了中间跳就永远
     * 拿不到 serviceToken，登录会在最后一步莫名其妙失败。
     *
     * 与旧实现的另一个区别：**非 2xx 不再抛 IOException 把正文丢掉**。调用方拿到完整
     * [HttpResult]（状态码 / Content-Type / 正文 / 解码备注），失败时才有话可说。
     */
    private fun get(url: String, cookie: String?, target: CookieJar = jar): HttpResult {
        var current = url
        var hops = 0
        val trail = StringBuilder()
        while (true) {
            val hop = getOnce(current, cookie, target)
            if (trail.isNotEmpty()) trail.append(" → ")
            trail.append(hop.trace)
            val next = hop.location
            if (hop.code in 300..399 && next.isNotBlank() && hops < MAX_REDIRECTS) {
                current = URL(URL(current), next).toString()
                hops++
                continue
            }
            return hop.copy(url = current, redirects = hops, trace = trail.toString())
        }
    }

    private fun getOnce(url: String, cookie: String?, target: CookieJar = jar): HttpResult {
        val hop = transport.execute(
            RomLoginRequest(method = "GET", url = url, cookie = mergeCookie(cookie, target)),
        )
        // 关键：每一跳都收 cookie（serviceToken / identity_session 就出现在 302 上），并记下名字
        val stored = target.absorb(hop.setCookies)
        return hop.toResult(stored)
    }

    /** 一跳响应 → 登录流程内部使用的 [HttpResult]（cookie 名与 trace 一起带上）。 */
    private fun RomHttpHop.toResult(storedCookies: List<String>): HttpResult = HttpResult(
        url = url,
        code = status,
        contentType = contentType,
        contentEncoding = contentEncoding,
        bodyBytes = bodyBytes,
        text = text,
        charset = charset,
        note = note,
        location = location,
        redirects = 0,
        cookieNames = storedCookies,
        trace = "HTTP " + status + " · " + bodyBytes + " B · cookies: " + cookieNamesText(storedCookies),
    )

    /** Cookie 头 = 显式传入的那一份 + jar 里已有的（jar 在后：服务端按名去重）。 */
    private fun mergeCookie(cookie: String?, target: CookieJar): String? =
        listOfNotNull(cookie, target.header().ifEmpty { null }).joinToString("; ").ifEmpty { null }

    private fun postFormRaw(
        url: String,
        form: List<Pair<String, String>>,
        cookie: String?,
        sendJar: Boolean = true,
    ): HttpResult = postBodyRaw(url, RomPassport.encodeForm(form), cookie, sendJar)

    /**
     * POST 表单，**不因非 2xx 丢正文**，并跟随重定向。
     *
     * passport 的错误信息（`code`/`desc`/`tips`）经常随 4xx 一起返回；旧实现直接把正文丢掉、
     * 抛 `IOException("HTTP 401")`，UI 只能显示「网络异常」，用户永远看不到服务端到底说了什么。
     * 登录成功后 passport 也可能用 302 把 POST 引到 `fe/service/identity/authStart`：
     * 301/302/303 按规范改成 GET 继续跟随，307/308 保持原方法重发，取最后一跳的 body。
     */
    private fun postBodyRaw(
        url: String,
        formBody: String,
        cookie: String?,
        sendJar: Boolean = true,
    ): HttpResult {
        var current = url
        var hops = 0
        var asPost = true
        val trail = StringBuilder()
        while (true) {
            val hop = if (asPost) postOnce(current, formBody, cookie, sendJar) else getOnce(current, cookie)
            if (trail.isNotEmpty()) trail.append(" → ")
            trail.append(hop.trace)
            val next = hop.location
            if (hop.code in 300..399 && next.isNotBlank() && hops < MAX_REDIRECTS) {
                current = URL(URL(current), next).toString()
                asPost = hop.code == 307 || hop.code == 308
                hops++
                continue
            }
            return hop.copy(url = current, redirects = hops, trace = trail.toString())
        }
    }

    private fun postOnce(url: String, formBody: String, cookie: String?, sendJar: Boolean): HttpResult {
        // sendJar = false 时不带任何历史 cookie：rna 的登录 POST 完全无状态
        // （_account_request(XIAOMI_LOGIN_URL, body=form, timeout=30) 没有 cookie 参数）。
        // 上一轮失败留下的 passToken / cUserId / identity_session 会让 passport 直接判成
        // 账号异常或「用户名或密码不正确」，正确密码也会被拒。
        // 但两步验证通过之后**重跑的那一遍 auth2 必须带 jar**——它要认 identity_session。
        val cookieHeader = listOfNotNull(cookie, if (sendJar) jar.header().ifEmpty { null } else null)
            .joinToString("; ")
            .ifEmpty { null }
        val hop = transport.execute(
            RomLoginRequest(method = "POST", url = url, formBody = formBody, cookie = cookieHeader),
        )
        val result = hop.toResult(jar.absorb(hop.setCookies))
        return result.copy(trace = "POST " + result.trace)
    }


    private fun queryParam(url: String, key: String): String? {
        val query = url.substringAfter('?', "")
        return query.split('&')
            .map { it.split('=') }
            .firstOrNull { it.size == 2 && it[0] == key }
            ?.get(1)
    }

    /** 登录成功时装配的会话必须带上非空 ssecurity；装配规则见 [assembleLoginData]。 */
    private companion object {
        const val ACCOUNT_URL = "https://account.xiaomi.com"
        const val AUTH2_URL = ACCOUNT_URL + "/pass/serviceLoginAuth2"

        /** logcat 里抓这一条就能看到完整的登录现场。 */
        const val LOG_TAG = "LoginDiag"


        /** 「服务端繁忙」自动重试前的退避时间。 */
        const val RETRY_DELAY_MS = 700L

        /** location → 302 → callback 的最大跳数（与 rna curl 兜底的 -L 行为一致）。 */
        const val MAX_REDIRECTS = 5
    }
}

/**
 * 登录成功时装配会话数据（**纯函数**，纯 JVM 单测直接钉住：「登录成功后 ssecurity 必定非空」）。
 *
 * 三段取值链（[RomSsecurity.pick]）：验证码 / auth2 响应里的 ssecurity（[source] 标注它来自哪一跳）
 * → 缓存里已有的 ssecurity → [recover]（现场补救，见 RomLoginClient.recoverSsecurity）。
 *
 * 为什么要有这个函数：装配逻辑原本内联在 `finishServiceLogin()` 里，一行
 * `ssecurity = verdict.ssecurity` 就把两步验证路径（响应不带 ssecurity）的空串写进了会话，
 * 而单测既够不到私有方法、也发不了网络请求，于是这个断链一直没被测出来。
 */
internal fun assembleLoginData(
    global: Boolean,
    serviceToken: String,
    userId: String,
    cUserId: String,
    passToken: String,
    verdictSsecurity: String,
    cachedSsecurity: String? = null,
    source: RomSsecuritySource = RomSsecuritySource.Auth2First,
    recover: () -> String = { "" },
): RomLoginData = loginDataWith(
    global = global,
    serviceToken = serviceToken,
    userId = userId,
    cUserId = cUserId,
    passToken = passToken,
    ssecurity = RomSsecurity.pick(verdictSsecurity, cachedSsecurity, source) {
        RomSsecurityPick(recover(), RomSsecuritySource.ServiceLogin)
    }.value,
)

/**
 * 会话装配（ssecurity 由调用方按取值链算好后传进来）。
 *
 * 与 [assembleLoginData] 分开是为了让「取值」与「装配」各自可测：取值链要区分来源（日志里写
 * `ssecurity 来源=auth2#2`），装配只管把 7 个字段摆好。
 */
internal fun loginDataWith(
    global: Boolean,
    serviceToken: String,
    userId: String,
    cUserId: String,
    passToken: String,
    ssecurity: String,
): RomLoginData = RomLoginData(
    accountType = if (global) "GL" else "CN",
    authResult = "1",
    ssecurity = ssecurity,
    serviceToken = serviceToken,
    userId = userId,
    cUserId = cUserId,
    passToken = passToken,
)

