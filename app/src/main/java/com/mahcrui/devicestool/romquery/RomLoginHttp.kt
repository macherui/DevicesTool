package com.mahcrui.devicestool.romquery

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 登录流程的 HTTP 出口（**可注入**）。
 *
 * 为什么要把这一层单独抽出来：真机上「两步验证通过之后，到底有没有按官方顺序再跑一遍
 * serviceLoginAuth2、这一遍有没有带上 identity_session」只能靠应用内日志猜；而 ssecurity
 * 唯一的来源就是那一次 auth2 的响应（LoginServiceImpl.kt:139-141）。把 HTTP 抽成接口之后，
 * 纯 JVM 单测就能注入一串假响应，把「请求顺序 / Cookie / 取值来源」逐条钉死，不必等真机。
 *
 * 真机实现是 [RomLoginHttpTransport]（HttpURLConnection），与旧实现逐字节一致：
 * 只发**一跳**（不自动跟 302），于是每一跳的 Set-Cookie 都能被上层收进 cookie jar。
 */
internal interface RomLoginTransport {

    /**
     * 发一跳请求并返回现场。
     *
     * @param request 方法 / URL / urlencoded 正文 / 已经合并好的 Cookie 头（没有就是 null）
     */
    fun execute(request: RomLoginRequest): RomHttpHop
}

/** 一跳请求：GET 时 [formBody] 为 null。 */
internal data class RomLoginRequest(
    val method: String,
    val url: String,
    val formBody: String? = null,
    val cookie: String? = null,
)

/**
 * 一跳响应的现场：正文已按 Content-Type 的 charset 与 Content-Encoding 解好，
 * [setCookies] 是这一跳下发的 cookie（值只进 jar，**永远不写日志**）。
 */
internal data class RomHttpHop(
    val url: String,
    val status: Int,
    val contentType: String = "",
    val contentEncoding: String = "",
    val bodyBytes: Int = 0,
    val text: String = "",
    val charset: String = "",
    val note: String = "",
    val location: String = "",
    val setCookies: List<Pair<String, String>> = emptyList(),
)

/**
 * 真机实现：HttpURLConnection，**不自动跟随重定向**。
 *
 * 与旧实现（曾经内联在 RomLoginClient 里）逐项一致：
 *  1. 非 2xx 用 errorStream 读正文（passport 的错误 JSON 就在里面）；
 *  2. 拿不到流 / 读失败写进 [RomHttpHop.note]，不静默返回空串；
 *  3. 字符集 / 压缩统一交给 [RomPassport.decodeBody]。
 */
internal class RomLoginHttpTransport(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 25_000,
) : RomLoginTransport {

    override fun execute(request: RomLoginRequest): RomHttpHop {
        val conn = URL(request.url).openConnection() as HttpURLConnection
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        // 手动跟随 302：自动跳转只留最后一跳的响应头，中间跳的 Set-Cookie 全丢——
        // 而 serviceToken / identity_session 恰恰经常挂在中间那一跳上。
        conn.instanceFollowRedirects = false
        val isPost = request.method.equals("POST", ignoreCase = true)
        conn.requestMethod = if (isPost) "POST" else "GET"
        if (isPost) {
            conn.doOutput = true
            // passport 只认 application/x-www-form-urlencoded；正文按 UTF-8 编码
            // （hash 是纯 ASCII 十六进制，账号里的 @ / 中文走百分号编码）。
            // 不带 "; charset=UTF-8"：rna 的 _account_request 就是裸的 application/x-www-form-urlencoded。
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            conn.setRequestProperty("User-Agent", USER_AGENT)
            // passport 走 HTML 表单那一套（不是 REST）：显式声明「什么都能收、别压缩」。
            conn.setRequestProperty("Accept", "*/*")
        } else {
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "application/json, text/html;q=0.9, */*;q=0.8")
        }
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
        // 显式声明「别压缩」；但服务器仍可能压缩，所以正文读取里照样按 Content-Encoding 解。
        conn.setRequestProperty("Accept-Encoding", "identity")
        request.cookie?.takeIf { it.isNotEmpty() }?.let { conn.setRequestProperty("Cookie", it) }
        return try {
            if (isPost) {
                val body = (request.formBody ?: "").toByteArray(Charsets.UTF_8)
                conn.outputStream.use { it.write(body) }
            }
            val code = conn.responseCode
            val cookies = setCookies(conn)
            val raw = readBody(conn, code)
            val decoded = RomPassport.decodeBody(raw.bytes, raw.contentType, raw.contentEncoding)
            RomHttpHop(
                url = request.url,
                status = code,
                contentType = raw.contentType,
                contentEncoding = raw.contentEncoding,
                bodyBytes = raw.bytes.size,
                text = decoded.text,
                charset = decoded.charset,
                note = listOf(raw.readNote, decoded.note).filter { it.isNotBlank() }.joinToString(" · "),
                location = raw.location,
                setCookies = cookies,
            )
        } finally {
            conn.disconnect()
        }
    }

    /** 头 + 原始字节；读失败的原因写进 [RawHop.readNote]，不是静默空串。 */
    private class RawHop(
        val contentType: String,
        val contentEncoding: String,
        val location: String,
        val bytes: ByteArray,
        val readNote: String,
    )

    private fun readBody(conn: HttpURLConnection, code: Int): RawHop {
        val contentType = runCatching { conn.contentType.orEmpty() }.getOrDefault("")
        val contentEncoding = runCatching { conn.contentEncoding.orEmpty() }.getOrDefault("")
        val location = runCatching { conn.getHeaderField("Location").orEmpty() }.getOrDefault("")
        var openNote = ""
        val stream: InputStream? = try {
            if (code in 200..299) conn.inputStream else conn.errorStream
        } catch (e: IOException) {
            openNote = "open body stream failed: " + (e.message ?: e.javaClass.simpleName)
            null
        }
        if (stream == null) {
            return RawHop(
                contentType = contentType,
                contentEncoding = contentEncoding,
                location = location,
                bytes = ByteArray(0),
                readNote = openNote.ifEmpty { "no body stream for HTTP " + code },
            )
        }
        val read = runCatching { stream.use { it.readBytes() } }
        val bytes = read.getOrNull() ?: ByteArray(0)
        val readNote = read.exceptionOrNull()?.let {
            "read body failed: " + (it.message ?: it.javaClass.simpleName)
        }.orEmpty()
        return RawHop(
            contentType = contentType,
            contentEncoding = contentEncoding,
            location = location,
            bytes = bytes,
            readNote = listOf(openNote, readNote).filter { it.isNotBlank() }.joinToString(" · "),
        )
    }

    /** 这一跳的 Set-Cookie（名 → 值）；空名 / 空值直接丢。 */
    private fun setCookies(conn: HttpURLConnection): List<Pair<String, String>> {
        val fields = conn.headerFields ?: return emptyList()
        val out = ArrayList<Pair<String, String>>()
        for ((key, values) in fields) {
            if (key == null || !key.equals("Set-Cookie", ignoreCase = true)) continue
            for (value in values ?: emptyList()) {
                val pair = value.substringBefore(';').trim()
                val name = pair.substringBefore('=', "").trim()
                val v = pair.substringAfter('=', "").trim()
                if (name.isNotEmpty() && v.isNotEmpty()) out.add(name to v)
            }
        }
        return out
    }

    private companion object {
        /** 与上游一致：伪装成小米系统 WebView 的 UA，passport 对它更宽容。 */
        const val USER_AGENT = "Dalvik/2.1.0 (Linux; U; Android 16; 2509FPN0BC Build/BP2A.250605.031.A3)"
    }
}
