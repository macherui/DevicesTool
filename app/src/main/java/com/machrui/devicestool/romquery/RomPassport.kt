package com.machrui.devicestool.romquery

import java.io.ByteArrayInputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * 小米 passport `serviceLoginAuth2` 的**纯逻辑**部分：参数拼装 + 响应判定。
 *
 * 之所以把这一层从 [RomLoginClient] 里剥出来，是因为它是「密码到底错在哪」的唯一事实现场——
 * 它不碰网络、不碰 `android.util.Base64`、不碰 `org.json`，因此可以在**纯 JVM 单测**里钉住
 * （见 `app/src/test/.../RomPassportTest.kt`）：
 *
 *  - [md5HexUpper]：`hash` = MD5(密码的 **UTF-8 字节**) 的**大写十六进制**，32 个字符；
 *  - [auth2Form]：表单字段与顺序，逐项对齐上游 YuKongA/Updater-KMP 的
 *    `data/.../repository/LoginServiceImpl.kt`（`parameters { append("sid"); append("hash");
 *    append("user"); append("_json"); append("_locale"); if (captcha) append("captCode") }`）；
 *  - [parseAuth2]：服务端 `result` / `code` / `desc` / `tips` 的语义分类。
 *
 * 上游里 `hash` 的写法是 `md5Hash(password).uppercase()`（`md5()` 返回小写 hex，再整体转大写），
 * 这里直接产出大写 hex，结果逐字符相同。
 */
internal object RomPassport {

    /** 国行 sid：只对 `update.miui.com` 那套查询服务签发 token。 */
    const val SID_CN = "miuiromota"

    /** 国际版 sid：对应 `update.intl.miui.com`。 */
    const val SID_GLOBAL = "miuiota_intl"

    /** passport 成功时 `result` 的取值（另外 code == 0 也视作成功）。 */
    const val RESULT_OK = "ok"

    /** `result` 的验证码取值：服务端要求图形验证码，**不是**密码错。 */
    const val RESULT_CAPTCHA = "captcha"

    /** 服务端「用户名或密码不正确」的错误码。 */
    const val CODE_WRONG_PASSWORD = 70016

    /** 服务端「需要人机校验（图形验证码）」的错误码。 */
    const val CODE_CAPTCHA = 70022

    /** 两步验证码错误的错误码（手机 / 邮箱验证码，不是图形验证码）。 */
    const val CODE_VERIFICATION_CODE = 70014

    /** 邮箱两步验证码错误的错误码。 */
    const val CODE_VERIFICATION_CODE_EMAIL = 87001

    private const val HEX = "0123456789ABCDEF"

    /** passport 防 JSON 劫持的前缀 / 后缀标记（服务端可能前后带空白，甚至只给前缀不给 JSON）。 */
    const val START_MARK = "&&&START&&&"
    const val END_MARK = "&&&END&&&"

    /** 消息里响应原文片段的最大长度（压成一行后截断）。 */
    const val RAW_SNIPPET_MAX = 220

    /** 诊断报告里响应正文的预览长度（「响应前 1KB」）。 */
    const val BODY_PREVIEW_MAX = 1024

    /** 诊断报告里绝不出现的请求字段名（凭据 / 摘要一律只字不提）。 */
    private val SENSITIVE_FIELDS = setOf(
        "hash", "password", "passwd", "passtoken", "servicetoken",
        "captcode", "ticket", "cookie", "code", "_sign", "qs", "callback",
    )

    private val WHITESPACE = Regex("\\s+")
    private val LINE_BREAKS = Regex("[\\r\\n\\t]+")

    /**
     * 编译一个「可选」正则：编不过就返回 null，绝不把整个 [RomPassport] 的类初始化带崩。
     *
     * 血的教训（真机）：Android 的 `java.util.regex` 是 **ICU** 实现，字符类里写成 `[:=]`
     * 会被当成 POSIX 字符类 `[:name:]` 的开头 → `PatternSyntaxException: Incorrect Unicode
     * property`。这个异常发生在 `<clinit>` 里，会变成 `ExceptionInInitializerError` +
     * 之后的 `NoClassDefFoundError`，登录点一下就直接把进程带走。JVM 单测发现不了
     * （OpenJDK 把 `[:` 当字面量），所以这里既改写法，也加兜底：
     * 这些正则只是「锦上添花」的启发式，编不过就少一条启发式，不影响登录主流程。
     */
    private fun compileOrNull(source: String, ignoreCase: Boolean = false): Regex? =
        runCatching {
            if (ignoreCase) Regex(source, RegexOption.IGNORE_CASE) else Regex(source)
        }.getOrNull()

    /** sid 必须和目标域名一致：国行 `miuiromota` ↔ update.miui.com，国际 `miuiota_intl` ↔ update.intl.miui.com。 */
    fun sidFor(global: Boolean): String = if (global) SID_GLOBAL else SID_CN

    /** 与 sid 配套的 locale（上游同样按 global 切 en_US / zh_CN）。 */
    fun localeFor(global: Boolean): String = if (global) "en_US" else "zh_CN"

    /**
     * `hash` 字段：MD5(密码按 **UTF-8** 编码得到的字节) 的**大写十六进制**。
     *
     * 不是 SHA、不是二次 MD5、不是 Base64；含非 ASCII 字符（中文密码）时 UTF-8 与 UTF-16 /
     * GBK 的结果完全不同，所以编码必须写死 UTF-8——这正是这条函数被单测钉住的原因。
     */
    fun md5HexUpper(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        val out = StringBuilder(digest.size * 2)
        for (byte in digest) {
            val value = byte.toInt() and 0xFF
            out.append(HEX[value ushr 4]).append(HEX[value and 0x0F])
        }
        return out.toString()
    }

    /**
     * `POST /pass/serviceLoginAuth2` 的表单字段（**顺序固定**，单测钉住）。
     *
     * `user` 直接放用户输入的手机号 / 邮箱：passport 自己按内容判断账号类型，
     * 不需要额外的 `email` 字段，也不要改写（不能 trim 成空、不能补国际区号）。
     */
    fun auth2Form(
        account: String,
        password: String,
        global: Boolean,
        captcha: String = "",
    ): List<Pair<String, String>> = buildList {
        add("sid" to sidFor(global))
        add("hash" to md5HexUpper(password))
        add("user" to account)
        add("_json" to "true")
        add("_locale" to localeFor(global))
        if (captcha.isNotEmpty()) add("captCode" to captcha)
    }

    /** `application/x-www-form-urlencoded`（UTF-8）：与 Ktor `submitForm` 生成的正文等价。 */
    fun encodeForm(form: List<Pair<String, String>>): String =
        form.joinToString("&") { (key, value) -> encode(key) + "=" + encode(value) }

    /** 单个值做 URL 编码（UTF-8，空格编成 `+`，与 java.net.URLEncoder 一致）。 */
    fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    /**
     * 第二步换 serviceToken 时的 `clientSign` 查询参数值。
     *
     * `clientSign = Base64(SHA-1("nonce=<nonce>&<ssecurity>"))`，标准 Base64 字母表、带 `=` 填充。
     *
     * 证据：rna.bin 里 `_xiaomi_service_token` 的常量表是
     * `hashlib / sha1 / "nonce={}&{}" / "&clientSign=" / quote / "{}{}&_userIdNeedEncrypt=true"`
     * （见 `out/scan_login_out.txt` 偏移 10211882 附近的字符串窗口），即
     * `digest = hashlib.sha1("nonce={}&{}".format(nonce, ssecurity).encode()).digest()` 后
     * 直接 `base64.b64encode(digest)`——先 SHA-1 再 Base64，**不是** HMAC，也**不是** MD5。
     */
    fun clientSign(nonce: String, ssecurity: String): String = base64(
        MessageDigest.getInstance("SHA-1")
            .digest(("nonce=" + nonce + "&" + ssecurity).toByteArray(Charsets.UTF_8)),
    )

    /**
     * 第二步的完整 URL：`<location>&clientSign=<urlencode(sign)>&_userIdNeedEncrypt=true`。
     *
     * 逐字节对齐 rna 的 `"{}{}{}&_userIdNeedEncrypt=true".format(location, "&clientSign=", _quote(sign))`：
     * `_userIdNeedEncrypt=true` **永远带上**（服务端据此决定是否加密回包里的 userId）。
     * 缺 nonce / ssecurity 时降级为「不带 clientSign 也要试一次」——rna 此时会发一个空签名的
     * clientSign，服务端大概率忽略；本实现对空值直接不发，语义更明确。
     */
    fun signedLocation(location: String, nonce: String, ssecurity: String): String = when {
        nonce.isEmpty() || ssecurity.isEmpty() -> location + "&_userIdNeedEncrypt=true"
        else -> location +
            "&clientSign=" + encode(clientSign(nonce, ssecurity)) +
            "&_userIdNeedEncrypt=true"
    }

    private const val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    /**
     * 手写标准 Base64（含 `=` 填充）。
     *
     * 不用 `android.util.Base64`：那是 android.jar 里的桩，在**纯 JVM 单测**里调用即抛
     * `RuntimeException: not mocked`，clientSign 就没法被单测钉住；也不用
     * `java.util.Base64`：API 26 才有，本项目 minSdk = 24。
     */
    fun base64(bytes: ByteArray): String {
        val out = StringBuilder((bytes.size + 2) / 3 * 4)
        var index = 0
        while (index + 2 < bytes.size) {
            val n = ((bytes[index].toInt() and 0xFF) shl 16) or
                ((bytes[index + 1].toInt() and 0xFF) shl 8) or
                (bytes[index + 2].toInt() and 0xFF)
            out.append(B64[(n ushr 18) and 0x3F])
            out.append(B64[(n ushr 12) and 0x3F])
            out.append(B64[(n ushr 6) and 0x3F])
            out.append(B64[n and 0x3F])
            index += 3
        }
        when (bytes.size - index) {
            1 -> {
                val n = (bytes[index].toInt() and 0xFF) shl 16
                out.append(B64[(n ushr 18) and 0x3F])
                out.append(B64[(n ushr 12) and 0x3F])
                out.append("==")
            }
            2 -> {
                val n = ((bytes[index].toInt() and 0xFF) shl 16) or
                    ((bytes[index + 1].toInt() and 0xFF) shl 8)
                out.append(B64[(n ushr 18) and 0x3F])
                out.append(B64[(n ushr 12) and 0x3F])
                out.append(B64[(n ushr 6) and 0x3F])
                out.append('=')
            }
        }
        return out.toString()
    }

    /**
     * 去掉 passport 响应体的 `&&&START&&&` 前缀（服务端为了防 JSON 劫持加的）。
     *
     * 旧实现是 `body.trim().removePrefix("&&&START&&&")`，只处理了「恰好以该串开头」这一种：
     * 响应带 BOM、前缀后跟换行再跟 JSON、或者网关追了 `&&&END&&&` 后缀时，剩下的字符串
     * 就不是 JSON，[RomJson.parseObject] 解析失败，分类器拿不到 desc/tips，消息只能落空。
     * 这里把三种脏数据都吃掉，并且对「只有前缀、没有 JSON」的响应返回空串（由上层说明原因）。
     */
    fun stripPrefix(body: String): String {
        var text = body.removePrefix("\uFEFF").trim()
        if (text.startsWith(START_MARK)) text = text.substring(START_MARK.length).trimStart()
        if (text.endsWith(END_MARK)) text = text.removeSuffix(END_MARK).trimEnd()
        return text
    }

    // ———— 正文解码：字符集 / 压缩 / 诊断 ————

    /**
     * 一次 HTTP 响应在「失败原因」这条链路上的现场记录。
     *
     * 存在的唯一理由：**登录失败时必须永远说得出原因**。原实现把正文一律按 UTF-8 解
     * （passport 的网关 / 风控错误页常常是 `text/html; charset=GBK` 或 GB18030），
     * 解不开就只剩一个空串，分类器拿不到任何字段，UI 只能显示
     * 「服务端拒绝了这次登录，但没有返回原因」。
     */
    internal data class RomHttpMeta(
        val url: String = "",
        val status: Int = 0,
        val contentType: String = "",
        val contentEncoding: String = "",
        val bodyBytes: Int = 0,
        val bodyLooksEmpty: Boolean = false,
        val redirects: Int = 0,
        val decodeNote: String = "",
        val requestFields: List<String> = emptyList(),
    )

    /** 正文解码结果：文本 + 实际使用的字符集 + 备注（压缩 / 回退 / 失败原因）。 */
    internal data class DecodedBody(
        val text: String,
        val charset: String,
        val note: String,
        val bytes: Int,
    )

    /** 压成单行（连续空白折叠为一个空格）。 */
    fun collapse(text: String): String = text.replace(WHITESPACE, " ").trim()

    /** 单行片段：压成一行后截断到 [max] 个字符。 */
    fun snippet(text: String, max: Int = RAW_SNIPPET_MAX): String = collapse(text).take(max)

    /**
     * 从 Content-Type 里取 charset：`text/html; charset=GBK` → `GBK`。
     *
     * 大小写不敏感、允许引号与空格；没有就返回 null（调用方按 UTF-8 处理）。
     */
    fun charsetOf(contentType: String?): String? {
        val ct = contentType.orEmpty()
        val index = ct.indexOf("charset", ignoreCase = true)
        if (index < 0) return null
        val after = ct.substring(index + "charset".length).trimStart()
        if (!after.startsWith("=")) return null
        val value = after.substring(1).trimStart().substringBefore(';').trim().trim('"', '\'')
        return value.ifBlank { null }
    }

    /**
     * 把响应字节解成文本，**绝不吞掉失败原因**。
     *
     * 顺序：
     *  1. `Content-Encoding` 是 gzip / deflate 就先解压（解不开也继续，但把原因写进 note）；
     *  2. 按 Content-Type 的 charset 解码，**缺省 UTF-8**；
     *  3. 声明的 charset 解不开（或没声明且不是合法 UTF-8）→ 用 **GB18030 再试一次**；
     *  4. 两条路都不行才用替字符兜底，并把原因写进 note。
     */
    fun decodeBody(raw: ByteArray, contentType: String?, contentEncoding: String?): DecodedBody {
        if (raw.isEmpty()) return DecodedBody("", "", "empty body (0 B)", 0)
        val notes = ArrayList<String>()
        var bytes = raw
        val encoding = contentEncoding.orEmpty().trim().lowercase()
        if (encoding.isNotEmpty() && encoding != "identity") {
            val inflated = inflate(bytes, encoding)
            if (inflated == null) {
                notes.add("content-encoding=" + encoding + " 解压失败（按原文解码）")
            } else {
                bytes = inflated
                notes.add("content-encoding=" + encoding + " → " + raw.size + " B 解开为 " + bytes.size + " B")
            }
        }
        val declared = charsetOf(contentType)
        val (text, charset) = decodeWithCharset(bytes, declared, notes)
        return DecodedBody(text, charset, notes.joinToString(" · "), raw.size)
    }

    private fun inflate(raw: ByteArray, encoding: String): ByteArray? {
        val gzip = encoding.contains("gzip", ignoreCase = true)
        val deflate = encoding.contains("deflate", ignoreCase = true)
        if (!gzip && !deflate) return null
        runCatching {
            val stream = if (gzip) {
                GZIPInputStream(ByteArrayInputStream(raw))
            } else {
                InflaterInputStream(ByteArrayInputStream(raw))
            }
            stream.use { it.readBytes() }
        }.getOrNull()?.let { return it }
        if (deflate) {
            // 有些网关发的是 raw deflate（没有 zlib 头），再试一次 nowrap
            runCatching {
                InflaterInputStream(ByteArrayInputStream(raw), Inflater(true)).use { it.readBytes() }
            }.getOrNull()?.let { return it }
        }
        return null
    }

    private fun decodeWithCharset(
        bytes: ByteArray,
        declared: String?,
        notes: MutableList<String>,
    ): Pair<String, String> {
        val body = if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) {
            bytes.copyOfRange(3, bytes.size)
        } else {
            bytes
        }
        if (body.isEmpty()) return "" to (declared ?: "UTF-8")
        val first = declared?.takeIf { it.isNotBlank() } ?: "UTF-8"
        val decoded = strictDecode(body, first)
        if (decoded != null) {
            notes.add(
                if (declared == null) {
                    "charset 未声明 → 按 UTF-8 解码"
                } else {
                    "charset=" + first + " 解码成功"
                },
            )
            return decoded to first
        }
        if (!first.equals("GB18030", ignoreCase = true)) {
            val retry = strictDecode(body, "GB18030")
            if (retry != null) {
                notes.add("charset=" + first + " 解码失败 → 回退 GB18030")
                return retry to "GB18030"
            }
        }
        notes.add("charset=" + first + " 解码失败 → 用 U+FFFD 兜底")
        val lenient = runCatching { String(body, Charset.forName(first)) }
            .getOrElse { String(body, Charsets.UTF_8) }
        return lenient to first
    }

    /** 严格解码：遇到非法字节返回 null（而不是静默塞 U+FFFD）。 */
    private fun strictDecode(bytes: ByteArray, charsetName: String): String? = runCatching {
        Charset.forName(charsetName).newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    }.getOrNull()

    /** 账号掩码：只留后 4 位（`13800138000` → `****8000`）。 */
    fun maskAccount(account: String): String {
        val trimmed = account.trim()
        if (trimmed.length <= 4) return "****"
        return "****" + trimmed.takeLast(4)
    }

    /** 会话 / 签名这类长 token 的正则：24 个以上的字母数字连排（含 base64 的 + / =）。 */
    private val LONG_TOKEN = Regex("[A-Za-z0-9_\\-+/]{24,}=*")

    /**
     * 把长 token 打码（`identity_session` / `context=...` / `clientSign=...` 这类）。
     *
     * 诊断信息要能贴到公开的地方：正文片段里不能带着会话凭据。24 字符以上的连续字母数字
     * 一律换成 `<redacted>`，短词（code / desc / 中文文案 / HTML 标签）原样保留。
     */
    fun redactLongTokens(text: String): String =
        if (text.isEmpty()) text else LONG_TOKEN.replace(text, "<redacted>")

    /**
     * 从 authStart 页面里兜底找 `identity_session`。
     *
     * 正常路径是服务端用 `Set-Cookie` 下发；真机实测出现过「页面 200、24KB、但没有下发」的情况，
     * 此时页面里若把会话写在隐藏字段 / JS 变量里，就先拿出来用（拿不到再走 identity/list 兜底）。
     */
    fun extractIdentitySession(body: String): String? {
        if (body.isBlank()) return null
        for (pattern in IDENTITY_SESSION_PATTERNS) {
            val value = pattern.find(body)?.groupValues?.get(1)?.trim()
            if (!value.isNullOrEmpty()) return value
        }
        return null
    }

    private val IDENTITY_SESSION =
        compileOrNull("""identity_session["'=:\s]+([A-Za-z0-9_.\-]{8,})""")

    /**
     * 页面里可能出现的几种写法（服务端换一版就换一种，所以几种都要认）：
     *  - `identity_session=VALUE` / `"identity_session": "VALUE"`（query / JSON / JS 字符串）
     *  - `<input type="hidden" name="identity_session" value="VALUE">`（表单隐藏字段）
     *  - `identitySession = "VALUE"`（驼峰 JS 变量）
     */
    private val IDENTITY_SESSION_PATTERNS = listOfNotNull(
        IDENTITY_SESSION,
        compileOrNull("""name=["']identity_session["'][^>]{0,200}?value=["']([^"'<>]{8,})""", ignoreCase = true),
        compileOrNull("""value=["']([^"'<>]{8,})["'][^>]{0,200}?name=["']identity_session["']""", ignoreCase = true),
        compileOrNull("""identitySession["']?\s*(?:=|:)\s*["']([^"'<>]{8,})""", ignoreCase = true),
    )

    /** 取 query 参数并按 URL 解码（location 里的 callback 被二次编码过）。 */
    fun decodeQueryParam(url: String, key: String): String? {
        val query = url.substringAfter('?', "")
        if (query.isEmpty()) return null
        for (pair in query.split('&')) {
            val index = pair.indexOf('=')
            if (index <= 0) continue
            if (!pair.substring(0, index).equals(key, ignoreCase = true)) continue
            val raw = pair.substring(index + 1)
            return runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        }
        return null
    }

    /**
     * 从响应正文里找 `serviceToken`。
     *
     * 两步验证之后的最后一跳（`pass/serviceLoginAuth2/end`）真机实测是 **HTTP 200 + 1189 B**，
     * 既没有 Set-Cookie 也没有 302：token 可能就写在正文里（JSON 字段 / query / JS 变量），
     * 只盯 cookie 会白等一场。
     */
    fun extractServiceToken(body: String): String? {
        if (body.isBlank()) return null
        for (pattern in SERVICE_TOKEN_PATTERNS) {
            val raw = pattern.find(body)?.groupValues?.get(1)?.trim()
            if (raw.isNullOrEmpty()) continue
            // query 形态是百分号编码的，JSON 形态不是：带 % 才解码
            return if (raw.contains('%')) {
                runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
            } else {
                raw
            }
        }
        return null
    }

    private val SERVICE_TOKEN_PATTERNS = listOfNotNull(
        // 别写成 [:=\s] 这种形式：ICU 会把 "[:” 当 POSIX 字符类的开头（见 [compileOrNull] 的说明），
        // 用 (?:=|:) 表达同样的含义，JVM 与 ICU 都能编译。
        compileOrNull("""serviceToken["']?\s*(?:=|:)\s*["']?([A-Za-z0-9_\-+/=.%:]{16,}=*)""", ignoreCase = true),
        compileOrNull("""service_token["']?\s*(?:=|:)\s*["']?([A-Za-z0-9_\-+/=.%:]{16,}=*)""", ignoreCase = true),
    )

    /**
     * 从 HTML 正文里找前端跳转目标（服务端不再 302，而是回一个 200 的跳转页）。
     *
     * 只认三种「确定是跳转」的写法（meta refresh / location.href / location.replace），
     * 不去抓页面里随便一个 `<a href>`——登录页上全是链接，跟错了更糟。
     * 这里只提取，不在这里发请求：相对路径由调用方用 [java.net.URL] 解析。
     */
    fun extractRedirectTarget(body: String): String? {
        if (body.isBlank()) return null
        for (pattern in REDIRECT_PATTERNS) {
            val raw = pattern.find(body)?.groupValues?.get(1)?.trim()
            if (raw.isNullOrEmpty()) continue
            val decoded = raw.replace("&amp;", "&")
            if (decoded.startsWith("http://") || decoded.startsWith("https://") || decoded.startsWith("/")) {
                return decoded
            }
        }
        return null
    }

    private val REDIRECT_PATTERNS = listOfNotNull(
        compileOrNull("""http-equiv=["']refresh["'][^>]*content=["'][^"']*url=([^"'>\s]+)""", ignoreCase = true),
        compileOrNull("""location\.(?:href|replace)\s*(?:=|\(\s*)\s*["']([^"']+)["']""", ignoreCase = true),
        compileOrNull("""window\.location\s*=\s*["']([^"']+)["']""", ignoreCase = true),
    )

    /**
     * 一句话描述一个响应页面：**是哪种页面**（登录页 / 两步验证页 / 风控页 / JSON）+ 长度 + 开头片段。
     *
     * 真机上「没有 identity_session」时，唯一能判断发生了什么的就是这一页到底是什么：
     * 如果它是登录页，说明服务端根本没接受这个 context；如果是验证页，说明走了另一条风控分支。
     */
    fun describePage(body: String, max: Int = 200): String {
        if (body.isBlank()) return "empty page"
        val kind = when {
            body.contains("identity/list", ignoreCase = true) ||
                body.contains("identity/auth", ignoreCase = true) -> "2FA page"
            body.contains("captcha", ignoreCase = true) || body.contains("验证码") -> "challenge page"
            body.contains("serviceLogin", ignoreCase = true) || body.contains("password", ignoreCase = true) ->
                "login page"
            body.trimStart().startsWith("{") || body.trimStart().startsWith("&&&START&&&") -> "json"
            else -> "html/other"
        }
        return kind + " · " + body.length + " chars · " + redactLongTokens(snippet(body, max))
    }

    /**
     * 可复制的诊断报告（**已脱敏**）。
     *
     * 只写白名单字段：完整 URL、请求字段**名**、掩码后的账号、HTTP 状态、Content-Type、
     * Content-Encoding、**cookie 名（只有名字）**、正文字节数、解码备注、重定向跳数、
     * `Server said` 一行、响应前 1KB（长 token 已打码）。
     * 密码 / hash / cookie 值 / serviceToken / passToken 既不进字段列表，也不进正文
     * （正文是服务端说的，但请求侧的值一个都不会被拼进来）。
     */
    fun buildDiagReport(
        url: String,
        requestFields: List<String>,
        account: String,
        meta: RomHttpMeta?,
        rawBody: String,
        extra: String = "",
        serverSaidLine: String = "",
        cookieNames: List<String> = emptyList(),
    ): String {
        val safeFields = requestFields
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filter { it.lowercase() !in SENSITIVE_FIELDS }
            .distinct()
        val status = meta?.status?.takeIf { it > 0 } ?: 0
        val out = StringBuilder()
        out.appendLine("=== LoginDiag ===")
        out.appendLine("url: " + url)
        out.appendLine("fields: " + safeFields.joinToString(", "))
        out.appendLine("user: " + maskAccount(account))
        out.appendLine("status: " + status)
        out.appendLine("content-type: " + (meta?.contentType?.ifBlank { "(none)" } ?: "(none)"))
        out.appendLine("content-encoding: " + (meta?.contentEncoding?.ifBlank { "(none)" } ?: "(none)"))
        // 只写 cookie **名**（值永不出现）：排查「identity_session 有没有下发」靠名字就够了
        out.appendLine(
            "cookie-names: " + cookieNames.distinct().joinToString(", ").ifBlank { "(none)" },
        )
        out.appendLine("body-bytes: " + (meta?.bodyBytes ?: rawBody.toByteArray(Charsets.UTF_8).size))
        meta?.decodeNote?.takeIf { it.isNotBlank() }?.let { out.appendLine("decode: " + it) }
        if ((meta?.redirects ?: 0) > 0) out.appendLine("redirects: " + meta?.redirects)
        if (extra.isNotBlank()) out.appendLine("extra: " + extra)
        // 有现成的「Server said」一行就用它（含 HTTP 状态码；空响应时写的是 empty body），
        // 否则退回响应原文片段——粘贴出去的诊断信息里绝不能是空的这一行。
        out.appendLine(
            "server-said: " + redactLongTokens(serverSaidLine.ifBlank { snippet(rawBody, RAW_SNIPPET_MAX) }),
        )
        out.appendLine("body[0.." + BODY_PREVIEW_MAX + "]:")
        out.append(redactLongTokens(preview(rawBody)))
        return out.toString()
    }

    /** 正文预览：取前 1KB，换行/制表符压成空格（一行到底，方便直接粘贴）。 */
    private fun preview(text: String): String = text.take(BODY_PREVIEW_MAX).replace(LINE_BREAKS, " ").trim()

    /**
     * 解析并分类 `serviceLoginAuth2` 的响应。
     *
     * 分类顺序（后面的判断都不会覆盖前面的命中）：
     *  1. 带 `notificationUrl` → 两步验证（[RomAuth2Kind.TwoFactor]）；
     *  2. 70014 / 87001 → 两步验证码错误（[RomAuth2Kind.VerificationCode]）；
     *  3. `result=ok` 或 `code=0` → 成功（缺 ssecurity 时退化成 [RomAuth2Kind.SecurityError]）；
     *  4. `result=captcha` / 70022 / 文案提到验证码 → 需要图形验证码（[RomAuth2Kind.CaptchaRequired]）；
     *  5. 70016 / 文案提到用户名或密码 → 密码错（[RomAuth2Kind.WrongPassword]）；
     *  6. 文案提到锁定 / 冻结 / 禁用 → 账号被锁（[RomAuth2Kind.AccountLocked]）；
     *  7. 其余 → [RomAuth2Kind.ServerError]，原文照抄给 UI，绝不谎报成密码错。
     */
    fun parseAuth2(body: String, meta: RomHttpMeta? = null): RomAuth2Verdict {
        val raw = stripPrefix(body)
        val map = RomJson.parseObject(raw)
            ?: return RomAuth2Verdict(
                // 不是 JSON：可能是风控 / 验证页（`<html>`），也可能是网关错误页。
                // 内容里提到验证码就按「需要验证」处理，其余原样透传原文，绝不猜成密码错。
                kind = if (mentionsCaptcha(raw, "") && raw.contains('<')) {
                    RomAuth2Kind.CaptchaRequired
                } else {
                    RomAuth2Kind.ServerError
                },
                raw = raw,
                meta = meta,
            )
        val code = map["code"].asIntOrNull()
        val result = map["result"].asText()
        val desc = map["desc"].asText()
        val tips = map["tips"].asText()
        val description = map["description"].asText()
        val message = map["message"].asText()
        val notificationUrl = map["notificationUrl"].asText()
        val verdict = RomAuth2Verdict(
            kind = RomAuth2Kind.ServerError,
            raw = raw,
            code = code,
            result = result,
            desc = desc,
            tips = tips,
            description = description,
            message = message,
            captchaUrl = map["captchaUrl"].asText(),
            ssecurity = map["ssecurity"].asText(),
            passToken = map["passToken"].asText(),
            nonce = map["nonce"].asText(),
            location = map["location"].asText(),
            userId = map["userId"].asText(),
            cUserId = map["cUserId"].asText(),
            notificationUrl = notificationUrl,
        )
        // description / message 只在 desc / tips 缺位时才有意义，但不合并成一个字段，
        // 这样 serverMessage 的优先级仍然能把「服务端到底说了哪一句」按原文分好层。
        val alterText = if (description.isEmpty() && message.isEmpty()) "" else {
            (description + " " + message).trim()
        }
        val kind = when {
            notificationUrl.isNotEmpty() && notificationUrl != "null" -> RomAuth2Kind.TwoFactor
            code == CODE_VERIFICATION_CODE || code == CODE_VERIFICATION_CODE_EMAIL ->
                RomAuth2Kind.VerificationCode
            code == 0 || result == RESULT_OK ->
                if (verdict.ssecurity.isEmpty()) RomAuth2Kind.SecurityError else RomAuth2Kind.Success
            result == RESULT_CAPTCHA || code == CODE_CAPTCHA ||
                mentionsCaptcha(desc, tips, alterText) -> RomAuth2Kind.CaptchaRequired
            code == CODE_WRONG_PASSWORD || mentionsPassword(desc, tips, alterText) ->
                RomAuth2Kind.WrongPassword
            mentionsLock(desc, tips, alterText) -> RomAuth2Kind.AccountLocked
            mentionsNotFound(desc, tips, alterText) -> RomAuth2Kind.AccountNotFound
            mentionsRateLimit(desc, tips, alterText) -> RomAuth2Kind.RateLimited
            mentionsBusy(desc, tips, alterText) -> RomAuth2Kind.ServerBusy
            else -> RomAuth2Kind.ServerError
        }
        return verdict.copy(kind = kind, meta = meta)
    }

    /** 两步验证的 `identity/list` 响应：`options`（4 手机 / 8 邮箱）+ `twoFactorAuth`。 */
    fun parseTwoFactorOptions(body: String): TwoFactorOptions {
        val map = RomJson.parseObject(stripPrefix(body)) ?: return TwoFactorOptions()
        val authenticator = when (val value = map["twoFactorAuth"]) {
            is Boolean -> value
            else -> value.asText().equals("true", ignoreCase = true)
        }
        val options = (map["options"] as? List<*>)
            ?.mapNotNull { (it as? Number)?.toInt() }
            ?.filter { it > 0 }
            .orEmpty()
        return TwoFactorOptions(authenticator = authenticator, options = options)
    }

    private fun mentionsCaptcha(desc: String, tips: String, alter: String = ""): Boolean {
        val text = desc + " " + tips + " " + alter
        return text.contains("验证码") || text.contains("人机", ignoreCase = true) ||
            text.contains("captcha", ignoreCase = true)
    }

    private fun mentionsPassword(desc: String, tips: String, alter: String = ""): Boolean {
        val text = desc + " " + tips + " " + alter
        return text.contains("密码") || text.contains("password", ignoreCase = true) ||
            text.contains("账号或密码", ignoreCase = true)
    }

    private fun mentionsLock(desc: String, tips: String, alter: String = ""): Boolean {
        val text = desc + " " + tips + " " + alter
        return text.contains("锁定") || text.contains("冻结") || text.contains("禁用") ||
            text.contains("申诉") || text.contains("locked", ignoreCase = true) ||
            text.contains("frozen", ignoreCase = true) || text.contains("banned", ignoreCase = true)
    }

    /** 账号不存在 / 未注册：手机号或邮箱写错了，和密码对不对无关。 */
    private fun mentionsNotFound(desc: String, tips: String, alter: String = ""): Boolean {
        val text = desc + " " + tips + " " + alter
        return text.contains("不存在") || text.contains("未注册") || text.contains("无此账号") ||
            text.contains("未找到") || text.contains("not exist", ignoreCase = true) ||
            text.contains("not found", ignoreCase = true) || text.contains("no such", ignoreCase = true) ||
            text.contains("unregistered", ignoreCase = true)
    }

    /** 操作太频繁 / 被限流：等一会儿再试。 */
    private fun mentionsRateLimit(desc: String, tips: String, alter: String = ""): Boolean {
        val text = desc + " " + tips + " " + alter
        return text.contains("频繁") || text.contains("太快") || text.contains("操作过快") ||
            text.contains("稍后再试") && text.contains("次数") ||
            text.contains("too many", ignoreCase = true) ||
            text.contains("rate limit", ignoreCase = true) ||
            text.contains("throttl", ignoreCase = true)
    }

    /** 服务端繁忙 / 临时不可用：可以直接重试。 */
    private fun mentionsBusy(desc: String, tips: String, alter: String = ""): Boolean {
        val text = desc + " " + tips + " " + alter
        return text.contains("繁忙") || text.contains("服务不可用") || text.contains("请稍后") ||
            text.contains("稍后重试") || text.contains("系统错误") || text.contains("内部错误") ||
            text.contains("busy", ignoreCase = true) ||
            text.contains("unavailable", ignoreCase = true) ||
            text.contains("try again", ignoreCase = true) ||
            text.contains("internal error", ignoreCase = true) ||
            text.contains("timeout", ignoreCase = true)
    }
}

/** serviceLoginAuth2 响应的判定类别。 */
internal enum class RomAuth2Kind {
    /** 认证通过，可以拿 location 换 serviceToken。 */
    Success,

    /** 需要两步验证（手机 / 邮箱 / 验证器）。 */
    TwoFactor,

    /** 需要图形验证码：服务端明确要求人机校验，**不是**密码错。 */
    CaptchaRequired,

    /** 服务端说账号或密码不正确（70016 一类）。 */
    WrongPassword,

    /** 账号被锁 / 冻结 / 禁用，需要走申诉通道。 */
    AccountLocked,

    /** 账号不存在 / 未注册（手机号或邮箱打错了）。 */
    AccountNotFound,

    /** 操作太频繁被限流：等一会儿再试即可，不是密码错。 */
    RateLimited,

    /** 服务端繁忙 / 临时不可用：可以直接重试。 */
    ServerBusy,

    /** 两步验证码（手机 / 邮箱验证码）错误。 */
    VerificationCode,

    /** 认证通过但缺 ssecurity —— 拿不到 clientSign，换不了 serviceToken。 */
    SecurityError,

    /** 其它服务端拒绝：文案原样透传给 UI。 */
    ServerError,
}

/** 一次 `serviceLoginAuth2` 响应的完整解读。 */
internal data class RomAuth2Verdict(
    val kind: RomAuth2Kind,
    val raw: String = "",
    val code: Int? = null,
    val result: String = "",
    val desc: String = "",
    val tips: String = "",

    /**
     * 服务端另一套错误字段：rna 的 `xiaomi_login` 就是优先读 `description` → `message`
     * →「未知错误」（见 `out/doc_windows.txt` 第 170 行的常量窗口），小米 passport 在不同
     * 网关/风控路径下会在 `desc`+`tips` 与 `description`+`message` 之间二选一。
     * 两套都收，绝不能让其中一套落空后只剩一句「登录失败」。
     */
    val description: String = "",
    val message: String = "",
    val captchaUrl: String = "",
    val ssecurity: String = "",
    val passToken: String = "",
    val nonce: String = "",
    val location: String = "",
    val userId: String = "",
    val cUserId: String = "",
    val notificationUrl: String = "",

    /**
     * 这次响应的 HTTP 现场（状态码 / Content-Type / 正文字节数 / 解码备注）。
     *
     * 为 null 表示「只拿到一段文本，不知道它是怎么来的」（纯 JVM 单测直接喂字符串时的形态）。
     */
    val meta: RomPassport.RomHttpMeta? = null,
) {
    /**
     * 给用户看的服务端原话：`desc` → `tips` → `code`/`result` → **响应原文片段** 兜底。
     *
     * 一层都不改写。最后那层兜底很关键：有些响应既没有 desc 也没有 tips（甚至根本不是 JSON），
     * 旧实现此时会显示一条空消息，用户只能看到「登录失败」四个字，无从判断到底是账号不存在、
     * 被限流、还是服务端换了个错误码。把原文片段带上，问题就能自己说明自己。
     */
    val serverMessage: String
        get() {
            val primary = when {
                desc.isNotEmpty() && tips.isNotEmpty() -> desc + " (" + tips + ")"
                desc.isNotEmpty() -> desc
                tips.isNotEmpty() -> tips
                description.isNotEmpty() && message.isNotEmpty() -> description + " (" + message + ")"
                description.isNotEmpty() -> description
                message.isNotEmpty() -> message
                code != null && result.isNotEmpty() -> "code=" + code + " result=" + result
                code != null -> "code=" + code
                result.isNotEmpty() -> "result=" + result
                else -> ""
            }
            if (primary.isNotEmpty()) return primary
            // 一个描述字段都没有：先退回响应原文片段（单行、截 220 字符）
            if (rawSnippet.isNotEmpty()) return rawSnippet
            // 连原文都没有（空 body / 整个响应丢了）：至少把 HTTP 现场说清楚，
            // 绝不再交出一个空串让 UI 去显示「但没有返回原因」
            return httpLine()
        }

    /** 响应原文的单行片段（压成一行，最长 220 字符）。 */
    val rawSnippet: String
        get() = RomPassport.snippet(raw)

    /**
     * `Server said:` 后面那一行的正式内容：**HTTP 状态码 + Content-Type + 原文片段**。
     *
     * 与 [serverMessage] 的区别：serverMessage 是「服务端说了什么」（分类器会给它加前缀或直接
     * 当主文案），这里固定以 HTTP 现场开头，方便用户截图 / 复制时一眼看到是 200 还是 4xx、
     * 是不是被网关换成了 HTML。
     */
    val serverSaid: String
        get() {
            val status = meta?.status?.takeIf { it > 0 }
            if (status == null) return rawSnippet.ifEmpty { serverMessage }
            // status 非空即蕴含 meta 非空（status 就是 meta.status），这里直接取字段；
            // contentType 的 ifBlank 已经兜住空串，不再叠一层 ?:。
            val head = "HTTP " + status + " · " +
                meta.contentType.ifBlank { "unknown content-type" }
            // 长 token（context / identity_session 一类）在弹窗与报告里一律打码
            val tail = RomPassport.redactLongTokens(rawSnippet).ifEmpty { bodyState() }
            return if (tail.isEmpty()) head else head + " · " + tail
        }

    /**
     * 拿不到任何描述字段时的兜底行：`HTTP <status> · <Content-Type> · <body 是否为空>`。
     *
     * meta 为 null（纯 JVM 单测直接喂字符串）时返回空串，保持旧行为；
     * 真机上 meta 永远非空，所以这条兜底保证「永远能看见原因」。
     */
    private fun httpLine(): String {
        val info = meta ?: return ""
        val status = info.status.takeIf { it > 0 }?.toString() ?: "?"
        val ct = info.contentType.ifBlank { "unknown content-type" }
        return "HTTP " + status + " · " + ct + " · " + bodyState()
    }

    /** 正文状态：空 / 只有空白 / 有内容但不是 JSON。 */
    private fun bodyState(): String {
        val info = meta ?: return ""
        return when {
            info.bodyBytes == 0 -> "empty body (0 B)"
            info.bodyLooksEmpty -> "blank body (" + info.bodyBytes + " B)"
            raw.isBlank() -> "no payload after " + RomPassport.START_MARK + " (" + info.bodyBytes + " B)"
            else -> RomPassport.snippet(raw)
        }
    }
}

/** `identity/list` 的结果。 */
internal data class TwoFactorOptions(
    val authenticator: Boolean = false,
    val options: List<Int> = emptyList(),
)

/**
 * 极简 JSON 读取器：只解析 passport 响应里会出现的类型。
 *
 * 存在的理由：`org.json` 在**纯 JVM 单测**里是 android.jar 的空壳（调用即抛
 * `RuntimeException: not mocked`），而登录响应分类必须能在单测里跑真实 JSON 片段。
 * 这里只做「够用」的解析：对象 / 数组 / 字符串（含转义）/ 数字 / 布尔 / null。
 */
internal object RomJson {

    // 解析结果的静态类型是 Any?（对象 / 数组 / 标量都可能），这里按调用契约把它当对象用。
    // Map 的泛型参数在运行时被擦除，Kotlin 检查不了键值类型，只能显式抑制这条告警。
    @Suppress("UNCHECKED_CAST")
    fun parseObject(text: String): Map<String, Any?>? = parse(text) as? Map<String, Any?>

    fun parse(text: String): Any? = runCatching { Parser(text).readTop() }.getOrNull()

    private class Parser(private val text: String) {
        private var index = 0

        fun readTop(): Any? {
            skipWhitespace()
            return readValue()
        }

        private fun skipWhitespace() {
            while (index < text.length && text[index].isWhitespace()) index++
        }

        private fun readValue(): Any? {
            skipWhitespace()
            if (index >= text.length) return null
            return when (text[index]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> if (consume("true")) true else null
                'f' -> if (consume("false")) false else null
                'n' -> if (consume("null")) null else null
                else -> readNumber()
            }
        }

        private fun consume(literal: String): Boolean {
            if (!text.startsWith(literal, index)) return false
            index += literal.length
            return true
        }

        private fun readObject(): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            index++
            skipWhitespace()
            if (index < text.length && text[index] == '}') {
                index++
                return map
            }
            while (index < text.length) {
                skipWhitespace()
                if (index >= text.length || text[index] != '"') break
                val key = readString()
                skipWhitespace()
                if (index < text.length && text[index] == ':') index++
                map[key] = readValue()
                skipWhitespace()
                if (index >= text.length) break
                when (text[index]) {
                    ',' -> index++
                    '}' -> { index++; return map }
                    else -> return map
                }
            }
            return map
        }

        private fun readArray(): List<Any?> {
            val list = ArrayList<Any?>()
            index++
            skipWhitespace()
            if (index < text.length && text[index] == ']') {
                index++
                return list
            }
            while (index < text.length) {
                list.add(readValue())
                skipWhitespace()
                if (index >= text.length) break
                when (text[index]) {
                    ',' -> index++
                    ']' -> { index++; return list }
                    else -> return list
                }
            }
            return list
        }

        private fun readString(): String {
            val sb = StringBuilder()
            index++
            while (index < text.length) {
                val ch = text[index++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (index >= text.length) return sb.toString()
                        when (val escaped = text[index++]) {
                            'n' -> sb.append('\n')
                            't' -> sb.append('\t')
                            'r' -> sb.append('\r')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            '/' -> sb.append('/')
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            'u' -> {
                                val hex = text.substring(index, (index + 4).coerceAtMost(text.length))
                                index += hex.length
                                sb.append(hex.toIntOrNull(16)?.toChar() ?: ' ')
                            }
                            else -> sb.append(escaped)
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            return sb.toString()
        }

        private fun readNumber(): Any? {
            val start = index
            if (index < text.length && (text[index] == '-' || text[index] == '+')) index++
            while (index < text.length && (text[index].isDigit() || text[index] == '.' ||
                    text[index] == 'e' || text[index] == 'E' || text[index] == '-' || text[index] == '+')
            ) {
                index++
            }
            val slice = text.substring(start, index)
            return slice.toDoubleOrNull()
        }
    }
}

/** JSON 标量 → 字符串（数字不带 `.0` 尾巴，null → 空串）。 */
internal fun Any?.asText(): String = when (this) {
    null -> ""
    is String -> this
    is Double -> if (this == Math.floor(this) && !isInfinite()) toLong().toString() else toString()
    is Number -> toString()
    is Boolean -> toString()
    else -> ""
}

/** JSON 标量 → Int（数字或数字字符串）。 */
internal fun Any?.asIntOrNull(): Int? = when (this) {
    null -> null
    is Int -> this
    is Number -> toInt()
    is String -> toIntOrNull()
    else -> null
}
