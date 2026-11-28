package com.mahcrui.devicestool.romquery

import com.mahcrui.devicestool.logging.AppLog
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * miotaV3 的报文加解密 + 响应解码的「候选表」。
 *
 * 移植自上游 `data/src/commonMain/kotlin/platform/Crypto.kt` 与 `platform/crypto/Aes.kt`：
 *
 *  - 请求体 JSON 先做 **AES-CBC/PKCS#7**（密钥是 `miuiotavalided11` 这 16 个 ASCII 字节），
 *    再编成 **URL-Safe Base64 且不带 `=` 填充**，作为表单参数 `q`；
 *  - 匿名查询（`s=1`）的响应体是 **MIME Base64**（标准字母表、可能含换行）的密文，用同一把钥匙解回 JSON；
 *  - **登录态（`s=2` + `t=<serviceToken>`）的响应体同样不是明文**：真机日志显示是
 *    `Content-Type: text/plain`、256 字符 Base64（= 192 字节 = 12 个 16 字节块，块长合法），
 *    用匿名那对 KEY/IV 解会 BAD_DECRYPT ⇒ **它确实是 AES 密文，只是 key/iv/mode 与匿名分支不同**。
 *
 * RNA 逆向结论（`_re/RNA-ROM`，证据见 `out/` 下的窗口与两份 md）：
 *  - 整个 `rna_inner.elf` 里只有 2 颗 16 字节常量：`miuiotavalided11`、`0102030405060708`；
 *  - `_xiaomi_request()` 只用一把 `XIAOMI_KEY`/`XIAOMI_IV`，**没有第二套常量**；
 *  - 但它的 docstring 写明：**「已登录时改用账号 ssecurity 作为密钥、s=2 + Cookie 走登录态查询」**
 *    ⇒ 登录态的 AES 密钥来自**账号的 `ssecurity`**（不是常量），这就是「另一套 key」的出处。
 *
 * 因此登录态响应只能靠候选法：按 [Candidate] 的顺序逐个试，命中项编号写进 AppLog（Info），
 * 真机日志里看到「命中候选 #N」就知道真正的算法是哪个（N=1 说明还是匿名那套）。
 *
 * 上游手写了一份 AES（为了桌面 / 原生平台不链 OpenSSL）；Android 上直接用 JCA 的
 * `AES/CBC/PKCS5Padding` 即可（PKCS#5 与 PKCS#7 在 16 字节分组下等价），
 * 因此这里不新增任何依赖，也不移植那 200 行查表实现。
 */
internal object RomCrypto {

    /** AppLog 的 tag：与 RomApi 用同一个，日志页里筛 `romquery` 就能看到候选命中行。 */
    private const val TAG = "romquery"

    /** 固定 IV："0102030405060708" 这 16 个 ASCII 字节（不是 0x01..0x08）。 */
    private val IV: ByteArray = "0102030405060708".toByteArray(Charsets.US_ASCII)

    /** 全零 IV：有的服务端实现直接 `iv = b"\0" * 16`（候选 #2 / #5 / #7）。 */
    private val ZERO_IV: ByteArray = ByteArray(16)

    /** 未登录时使用的公开密钥（RNA 的 `XIAOMI_KEY`）。 */
    private val ANON_KEY: ByteArray = "miuiotavalided11".toByteArray(Charsets.US_ASCII)

    /**
     * RNA 常量表里与 [ANON_KEY] 并列的**另一颗** 16 字节常量。
     *
     * `_re/RNA-ROM/RNA-ROM_逆向分析报告.md` 第 176 行把它读成「密钥」、把 [ANON_KEY] 读成「IV」，
     * 与 App 里匿名分支（KEY=[ANON_KEY] / IV=[IV]）正好相反。匿名分支实测可用，说明报告的
     * 角色标注不可靠；但既然是唯一另一颗常量，就把「角色互换」作为候选 #9 / #10 一起试。
     */
    private val ALT_KEY: ByteArray = "0102030405060708".toByteArray(Charsets.US_ASCII)

    private const val CBC_PKCS5 = "AES/CBC/PKCS5Padding"
    private const val CBC_NO_PAD = "AES/CBC/NoPadding"
    private const val ECB_PKCS5 = "AES/ECB/PKCS5Padding"
    private const val BLOCK_SIZE = 16

    private const val URL_SAFE_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    /**
     * 加密请求 JSON → **URL-Safe Base64（无 `=` 填充）**。
     *
     * 编码为什么定这一种（真机证据优先，别轻易改）：
     *  - 官方 Updater-KMP 用的是 `Base64.UrlSafe.encode`（**带** `=` 填充）；
     *  - 但本应用的**匿名分支**（`s=1`）一直用无填充编码、真机实测可用 ⇒ 服务端两种都收；
     *  - 既然两种都收，就只保留一种：两个分支（匿名 / 登录态）同一个编码，避免
     *    「请求发得出去、回包解不开」这类只在某一分支出现的偏差；
     *  - 带填充的官方形态保留成 [base64UrlSafe]：登录态 q 的主用形态就是它，
     *    匿名分支则把它当**重发兜底**（[EncryptedRequest.qFallback]）——
     *    真出现「编码挑剔」时不至于被当成解码失败。
     */
    fun encryptRequest(json: String, key: ByteArray = ANON_KEY): String =
        base64UrlSafeNoPadding(aes(encrypt = true, key = key, data = json.toByteArray(Charsets.UTF_8)))

    /** 日志里「用了哪套钥匙」的三个取值（只记钥匙来源，不记任何密文）。 */
    const val KEY_SOURCE_ANON: String = "anon:miuiotavalided11"
    const val KEY_SOURCE_LOGIN: String = "login:ssecurity"
    const val KEY_SOURCE_LOGIN_FALLBACK: String = "login→anon:缺 ssecurity"

    /** `ssecurity` → AES 密钥的两种派生方式（只进日志，用来判断走的是不是官方那条）。 */
    const val KEY_NOTE_BASE64: String = "base64"
    const val KEY_NOTE_UTF8: String = "utf8-兜底"

    /**
     * 登录态（`s=2`）请求体的加密：**key 由 `ssecurity` 派生**（官方做法，见 [loginKeyBytes]），
     * IV 仍是固定的 `0102030405060708`，AES-CBC/PKCS#7 → URL-Safe Base64（无填充，与 [encryptRequest] 一致）。
     *
     * 请求侧与响应侧必须是同一把钥匙：官方在 `RomInfoRepositoryImpl.getRecoveryRomInfo()` 里
     * 只算一次 `securityKey`，加密 `q` 与解密回包都用它。
     */
    fun encryptRequestWithLoginKey(json: String, loginKey: ByteArray): String =
        base64UrlSafeNoPadding(aes(encrypt = true, key = loginKey, data = json.toByteArray(Charsets.UTF_8)))

    /**
     * 一次请求体加密的结果。
     *
     * @param q 表单参数 `q` 的值。**两条分支的编码不同，这是有意的**：
     *   - 匿名（`s=1`）：URL-Safe Base64 **无** `=` 填充——历史形态，真机实测可用，不动；
     *   - 登录态（`s=2`）：URL-Safe Base64 **带** `=` 填充——官方 `Base64.UrlSafe` 的
     *     `PaddingOption.PRESENT` 形态（Updater-KMP `platform/Crypto.kt`）。
     * @param keySource 用了哪套钥匙（只进日志）
     * @param keyNote `ssecurity` 的派生方式（[KEY_NOTE_BASE64] 官方 / [KEY_NOTE_UTF8] 兜底）
     * @param keySize AES 密钥字节数（16/24/32，只进日志）
     * @param qFallback 同一段密文的**另一种** Base64 填充形态：`q` 那一跳解不出回包时用它重发一次，
     *   专门排除「服务端对填充挑剔」这一种可能（两种形态只差末尾几个 `=`，密文本身完全相同）
     */
    data class EncryptedRequest(
        val q: String,
        val keySource: String,
        val keyNote: String = "",
        val keySize: Int = 0,
        val qFallback: String = "",
    )

    /**
     * 请求体加密的统一入口（按 RNA docstring 分两条路）：
     *
     *  - **登录态 + 拿得到 `ssecurity`** → [KEY_SOURCE_LOGIN]：`AES-CBC(ssecurity)`；
     *  - **匿名（`s=1`）** → [KEY_SOURCE_ANON]：公开密钥 `miuiotavalided11`，与旧行为逐字节一致；
     *  - **登录态但 `ssecurity` 为空** → 退回公开密钥（[KEY_SOURCE_LOGIN_FALLBACK]）并在日志里说明：
     *    这是「登录态丢 ssecurity」时的保底路径，服务端很可能回登录态密文，解码照样要跳过 #6/#7/#8。
     *
     * @param loggedIn 本次是不是登录态查询（`s=2`）；它决定「空 ssecurity」是正常（匿名）还是异常（回退）。
     */
    fun encryptRequestFor(payload: String, ssecurity: String?, loggedIn: Boolean): EncryptedRequest {
        val key = loginKeyBytes(ssecurity)
        if (!loggedIn || key == null) {
            // 匿名（或登录态拿不到 ssecurity）：**保持历史形态**——URL-Safe Base64 无填充。
            // 这条分支在真机上实测可用；在拿到「服务端只收带填充形态」的证据之前不动它。
            val cipher = aes(encrypt = true, key = ANON_KEY, data = payload.toByteArray(Charsets.UTF_8))
            return EncryptedRequest(
                q = base64UrlSafeNoPadding(cipher),
                keySource = if (loggedIn) KEY_SOURCE_LOGIN_FALLBACK else KEY_SOURCE_ANON,
                keySize = ANON_KEY.size,
                qFallback = base64UrlSafe(cipher),
            )
        }
        // 登录态：官方形态——q 用 URL-Safe Base64 **带 `=` 填充**（Kotlin `Base64.UrlSafe` =
        // PaddingOption.PRESENT），密钥由 ssecurity 派生（官方优先 base64，兜底 UTF-8 截断/补零）。
        val cipher = aes(encrypt = true, key = key, data = payload.toByteArray(Charsets.UTF_8))
        return EncryptedRequest(
            q = base64UrlSafe(cipher),
            keySource = KEY_SOURCE_LOGIN,
            keyNote = if (officialLoginKeyBytes(ssecurity) != null) KEY_NOTE_BASE64 else KEY_NOTE_UTF8,
            keySize = key.size,
            qFallback = base64UrlSafeNoPadding(cipher),
        )
    }

    /** 解密响应文本（MIME Base64）→ JSON；解不开时抛异常（容错入口见 [decodeResponse]）。 */
    fun decryptResponse(text: String, key: ByteArray = ANON_KEY): String =
        String(aes(encrypt = false, key = key, data = base64MimeDecode(text)), Charsets.UTF_8)

    /**
     * **官方**的解码路径，一步不差（Updater-KMP `platform/Crypto.kt` 的 `miuiDecrypt` +
     * `RomInfoRepositoryImpl` 的 `Json.decodeFromString`）：
     *
     * ```
     * Base64.Mime.decode(响应体) → AES/CBC/PKCS5Padding(key = Base64(ssecurity), iv = 0102030405060708)
     *   → UTF-8 字符串 → 去掉 &&&START&&& 前缀 → 是不是 JSON
     * ```
     *
     * @return 解出来的明文 JSON；ssecurity 造不出密钥 / 解不开 / 不像 JSON 时为 null
     */
    fun decryptOfficialResponse(text: String, ssecurity: String?): String? {
        val key = officialLoginKeyBytes(ssecurity) ?: return null
        if (text.isBlank()) return null
        val plain = runCatching { String(aes(encrypt = false, key = key, data = base64MimeDecode(text)), Charsets.UTF_8) }
            .getOrNull() ?: return null
        val normalized = stripStartMark(plain)
        return normalized.takeIf { looksLikeJson(it) }
    }

    /**
     * 登录态响应的**候选解密路径**；**声明顺序 = 尝试顺序**，[id] 就是日志里的「候选 #N」。
     *
     * 顺序依据：
     *  1. 先复用匿名分支已实测可用的一对 KEY/IV（**与旧行为完全一致**，命中即 #1）；
     *  2. 再试 IV 变体（全零）、模式变体（ECB）、填充变体（NoPadding + 手工剥填充）；
     *  3. 再试 **RNA docstring 明写的登录态密钥 `ssecurity`**（截断/补零到 16 字节）的三种 IV/模式组合；
     *  4. 再试 RNA 另一颗常量的「角色互换」；
     *  5. 最后是两条非 AES 兜底（Base64 → zlib / gzip → 明文 JSON），只在字节头确实像压缩流时才尝试。
     */
    enum class Candidate(val id: Int, val label: String, val needsLoginKey: Boolean = false) {
        /** ① 现有匿名分支的一对 KEY/IV（PKCS5）。 */
        AesCbcAnonKey(1, "AES/CBC/PKCS5 key=miuiotavalided11 iv=0102030405060708"),

        /** ② 同一把钥匙 + 全零 IV。 */
        AesCbcZeroIv(2, "AES/CBC/PKCS5 key=miuiotavalided11 iv=0"),

        /** ③ ECB（无 IV）。 */
        AesEcbAnonKey(3, "AES/ECB/PKCS5 key=miuiotavalided11"),

        /** ④ CBC/NoPadding + 手工剥尾部填充。 */
        AesCbcNoPad(4, "AES/CBC/NoPadding+剥填充 key=miuiotavalided11 iv=0102030405060708"),

        /** ④' CBC/NoPadding + 全零 IV。 */
        AesCbcNoPadZeroIv(5, "AES/CBC/NoPadding+剥填充 key=miuiotavalided11 iv=0"),

        /** ⑥ RNA：登录态用账号 `ssecurity` 当密钥（CBC + 固定 IV）。 */
        AesCbcSsecurity(6, "AES/CBC/PKCS5 key=ssecurity iv=0102030405060708", needsLoginKey = true),

        /** ⑥' 同上 + 全零 IV。 */
        AesCbcSsecurityZeroIv(7, "AES/CBC/PKCS5 key=ssecurity iv=0", needsLoginKey = true),

        /** ⑥'' 同上 + ECB。 */
        AesEcbSsecurity(8, "AES/ECB/PKCS5 key=ssecurity", needsLoginKey = true),

        /** ⑨ RNA 另一颗常量当 KEY、`miuiotavalided11` 当 IV（报告里的角色标注）。 */
        AesCbcSwapped(9, "AES/CBC/PKCS5 key=0102030405060708 iv=miuiotavalided11"),

        /** ⑩ 另一颗常量 + ECB。 */
        AesEcbAltKey(10, "AES/ECB/PKCS5 key=0102030405060708"),

        /** ⑪ Base64 → zlib 解压 → 明文 JSON（字节头 0x78 才试）。 */
        ZlibPlain(11, "Base64 → zlib → 明文 JSON"),

        /** ⑫ Base64 → gzip 解压 → 明文 JSON（字节头 1F 8B 才试）。 */
        GzipPlain(12, "Base64 → gzip → 明文 JSON"),
    }

    /** 响应解码策略；**声明顺序 = 尝试顺序**。 */
    enum class DecodeStrategy(val label: String) {
        /** ① AES 候选表（匿名查询的常规形态 = 候选 #1）。 */
        AesCbc("AES/CBC/PKCS5"),

        /** ② 原样当明文。 */
        PlainJson("明文 JSON"),

        /** ② 去掉 &&&START&&& 防劫持前缀后当明文。 */
        PlainWithStartMark("&&&START&&& + 明文 JSON"),

        /** ③ Base64 解一层后当明文。 */
        Base64Plain("Base64 → 明文 JSON"),

        /** ③' Base64 解一层后是压缩流（zlib / gzip），解压后才是明文 JSON。 */
        Base64Inflated("Base64 → zlib/gzip → 明文 JSON"),
    }

    /**
     * 一次成功解码的结果：明文 + 命中的策略（策略要写进日志，便于以后定位）。
     *
     * [candidate] 只在 [DecodeStrategy.AesCbc] / [DecodeStrategy.Base64Inflated] 里非空：
     * 它就是「候选 #N」，0 表示走的不是候选表（明文直通 / Base64 直通）。
     */
    data class Decoded(
        val plain: String,
        val strategy: DecodeStrategy,
        val candidate: Candidate? = null,
        /** 非候选路径的说明（例如「官方 ssecurity」）：只进日志，不影响判定。 */
        val note: String = "",
    ) {
        /** 日志 / 诊断里用的完整名字：候选命中时带上编号与参数，官方路径写自己的说明。 */
        val label: String
            get() = candidate?.let { "候选 #" + it.id + " · " + it.label }
                ?: note.ifEmpty { strategy.label }

        /** 命中的候选编号；非候选策略（明文直通等）为 0。 */
        val candidateId: Int get() = candidate?.id ?: 0
    }

    /** 全部策略的展示文案，全失败时直接拼进错误信息。 */
    val STRATEGY_LABELS: String = DecodeStrategy.entries.joinToString(" → ") { it.label }

    /**
     * 本次**实际会试**的候选（[Candidate.needsLoginKey] 的候选在拿不到 ssecurity 时跳过）。
     *
     * 单独抽出来是为了让错误文案里的「已尝试 N 个候选（编号…）」与真实尝试列表一致
     * （登录态 12 个、匿名 9 个），单测也能直接断言这张表。
     */
    fun candidatesToTry(loginKey: String?): List<Candidate> {
        val key = loginKeyBytes(loginKey)
        // 顺序 = 声明顺序（#1..#12）。「官方优先」由 [decodeResponse] 的**官方路径**那一步保证：
        // 它排在候选表之前，命中即返回；候选表只是兜底，所以这里不需要为「ssecurity 优先」重排——
        // 重排反而会让「已尝试 12 个候选（编号 1,2,…,12）」这句历史和真机日志对不上。
        return Candidate.entries.filter { !it.needsLoginKey || key != null }
    }

    /**
     * **官方**的 `ssecurity` → AES 密钥派生，逐字节照抄 Updater-KMP
     * `RomInfoRepositoryImpl.getRecoveryRomInfo()`：
     *
     * ```kotlin
     * securityKey = Base64.Mime.decode(loginData.ssecurity.orEmpty())
     * ```
     *
     * 也就是**把 ssecurity 当 Base64 解出原始字节**当密钥，**不补零、不截断**：
     * AES 只认 16 / 24 / 32 字节密钥（上游 `AesCbc.RoundKeys` 里 `require(key.size in 16/24/32)`），
     * 长度不合适在上游就是直接抛异常。所以这里长度不合就返回 null（= 官方规则下不可用）。
     *
     * @return Base64 解码后的密钥字节；空串 / 解码长度不是 16/24/32 时返回 null
     */
    fun officialLoginKeyBytes(loginKey: String?): ByteArray? {
        val text = loginKey?.trim().orEmpty()
        if (text.isEmpty()) return null
        val decoded = base64MimeDecode(text)
        return decoded.takeIf { it.size == BLOCK_SIZE || it.size == 24 || it.size == 32 }
    }

    /**
     * RNA 时代的派生：**UTF-8 字节 → 超长截断、不足补 0x00 到 16 字节**。
     *
     * 官方没有这一步（见 [officialLoginKeyBytes]）；这里只当**兜底**留着：
     * 服务端下发的 ssecurity 若不是合法的 Base64(16/24/32 字节)（真机上见过 12 字符带 `=` 的形态），
     * 按官方规则连密钥都造不出来，与其直接放弃，不如按旧规则再试一次。
     */
    fun legacyLoginKeyBytes(loginKey: String?): ByteArray? {
        val text = loginKey?.trim().orEmpty()
        if (text.isEmpty()) return null
        val raw = text.toByteArray(Charsets.UTF_8)
        return when {
            raw.size == BLOCK_SIZE -> raw
            raw.size > BLOCK_SIZE -> raw.copyOf(BLOCK_SIZE)
            else -> raw + ByteArray(BLOCK_SIZE - raw.size)
        }
    }

    /**
     * `ssecurity` → AES 密钥：**官方规则优先**（[officialLoginKeyBytes]），
     * 造不出来时退回 RNA 的 UTF-8 截断/补零（[legacyLoginKeyBytes]）。
     *
     * 真实账号的 ssecurity 是 24 字符的 Base64（解码 16 字节），所以真机上永远走官方那条；
     * 兜底那条只在「服务端下发了奇怪长度」时用上，且 [encryptRequestFor] 会把派生方式
     * 写进日志（[KEY_NOTE_UTF8]），不会让人误以为走的是官方路径。
     */
    fun loginKeyBytes(loginKey: String?): ByteArray? =
        officialLoginKeyBytes(loginKey) ?: legacyLoginKeyBytes(loginKey)

    /** 本次会不会按官方规则派生密钥（日志 / 单测用）。 */
    fun usesOfficialKey(loginKey: String?): Boolean = officialLoginKeyBytes(loginKey) != null

    /**
     * 全部策略都失败时的错误文案：**试过哪些策略** + 试过几个候选 + 响应前 120 字符（长 token 已脱敏）。
     *
     * 放在这里而不是 RomApi：这是「解码」的一部分，纯 JVM 单测能直接断言文案
     * （RomCryptoStrategyTest / RomCryptoLoginCandidateTest），不用为了一句话去联网或 mock HTTP。
     */
    fun describeDecodeFailure(raw: String, loginKey: String? = null): String {
        val tried = candidatesToTry(loginKey)
        return "响应解码失败（已尝试：" + STRATEGY_LABELS + "）；响应前 120 字符：" +
            AppLog.preview(raw, 120) +
            "；已尝试 " + tried.size + " 个候选（编号 " +
            tried.joinToString(",") { it.id.toString() } + "）"
    }

    /** 防 JSON 劫持前缀 / 后缀（passport 与 miotaV3 都这么包）。 */
    const val START_MARK: String = "&&&START&&&"
    const val END_MARK: String = "&&&END&&&"

    /**
     * 登录态（`s=2`）响应的**候选解密**：按 [Candidate] 的声明顺序逐个试，
     * 命中「解出来像 JSON」即返回，并把**候选编号**写进 AppLog（Info 级）。
     *
     * 每个候选都试两种 Base64 字母表：标准 MIME（`+ /`）与 URL-Safe（`- _`）。
     * 两种解码结果相同时只试一次，避免重复做 AES。
     *
     * @param loginKey 登录态下的 `ssecurity`；为空时跳过依赖它的候选（#6/#7/#8）。
     * @return 命中的候选与明文；全失败返回 null（调用方拼 [describeDecodeFailure]）。
     */
    fun decodeLoggedInResponse(text: String, loginKey: String? = null): Decoded? {
        if (text.isBlank()) return null
        val variants = base64Variants(text)
        if (variants.isEmpty()) return null
        val loginKeyData = loginKeyBytes(loginKey)
        for (candidate in candidatesToTry(loginKey)) {
            for (variant in variants) {
                val plain = runCatching { decryptCandidate(candidate, variant.second, loginKeyData) }
                    .getOrNull() ?: continue
                val normalized = stripStartMark(plain)
                if (!looksLikeJson(normalized)) continue
                AppLog.info(
                    TAG,
                    "登录态响应命中候选 #" + candidate.id + "（" + candidate.label + "）Base64=" + variant.first,
                )
                return Decoded(normalized, strategyOf(candidate), candidate)
            }
        }
        return null
    }

    /**
     * 容错的多策略解码：**顺序执行，命中即返回**；全失败返回 null。
     *
     * 线上真实故障（两次）：登录态（表单带 `s=2` 与 `t=serviceToken`）下，响应先被当成明文 JSON，
     * 后来被证实是「另一套 AES 参数」的密文；旧实现只会「Base64 + AES(KEY/IV) 固定一对」，
     * `Cipher.doFinal` 抛 BadPaddingException（底层 OPENSSL_internal:BAD_DECRYPT），
     * 查询被误报成「响应解析失败，接口可能已改版」。
     *
     * 策略顺序：
     *  1. 候选表 [decodeLoggedInResponse]（#1 就是旧的 AES/CBC/PKCS5，先试，行为不变）；
     *  2. 原样当明文（`{` / `[` 开头；或剥掉 &&&START&&& 后是 JSON）；
     *  3. MIME / URL-Safe Base64 解一层后再当明文。
     *
     * 命中判据统一是「看起来像 JSON」（[looksLikeJson]），**不做完整 org.json 解析**：
     * 这样本对象不依赖 Android，纯 JVM 单测能直接覆盖。
     *
     * @param loginKey 登录态下的 `ssecurity`（匿名查询传 null）。
     */
    fun decodeResponse(text: String, loginKey: String? = null): Decoded? {
        if (text.isBlank()) return null

        // ⓪ **官方路径优先**（登录态）：key = Base64(ssecurity) 的字节、iv = 0102030405060708、
        //    AES/CBC/PKCS5。这正是 [encryptRequestFor] 加密 q 用的那把钥匙——官方在
        //    RomInfoRepositoryImpl.getRecoveryRomInfo() 里只算一次 securityKey，请求与回包共用。
        //    正常账号一定命中这一条；只有它解不开（ssecurity 不是合法 Base64(16/24/32B)，
        //    或服务端换了参数）才落到下面的候选表兜底。
        if (!loginKey.isNullOrBlank()) {
            decryptOfficialResponse(text, loginKey)?.let { plain ->
                return Decoded(
                    plain = plain,
                    strategy = DecodeStrategy.AesCbc,
                    note = "官方 ssecurity（AES/CBC/PKCS5 key=Base64(ssecurity) iv=0102030405060708）",
                )
            }
        }

        // ① 候选表：AES 候选 #1..#10 + 压缩兜底 #11/#12，命中即返回（#1 与旧行为逐字节一致）
        decodeLoggedInResponse(text, loginKey)?.let { return it }

        // ② 明文直通：服务端回的就是 application/json（可能带 &&&START&&& 前缀）
        if (looksLikeJson(text)) return Decoded(text.trim(), DecodeStrategy.PlainJson)
        val stripped = stripStartMark(text)
        if (stripped != text && looksLikeJson(stripped)) {
            return Decoded(stripped, DecodeStrategy.PlainWithStartMark)
        }

        // ③ Base64 解一层再当明文：纯 Base64 的明文 JSON
        runCatching { String(base64MimeDecode(text), Charsets.UTF_8) }.getOrNull()?.let { plain ->
            if (looksLikeJson(plain)) return Decoded(plain.trim(), DecodeStrategy.Base64Plain)
            val inner = stripStartMark(plain)
            if (inner != plain && looksLikeJson(inner)) return Decoded(inner, DecodeStrategy.Base64Plain)
        }
        return null
    }

    /** 看起来像 JSON 对象 / 数组（去掉首尾空白后以 {} / [] 包住）。 */
    fun looksLikeJson(text: String?): Boolean {
        val t = text?.trim() ?: return false
        if (t.length < 2) return false
        return (t.startsWith("{") && t.endsWith("}")) || (t.startsWith("[") && t.endsWith("]"))
    }

    /**
     * 剥掉防 JSON 劫持前缀 &&&START&&& 与 BOM / 空白 / &&&END&&& 后缀。
     *
     * 与 RomPassport.stripPrefix 同一套判据，但这里不引用那个类：RomCrypto 只负责加解密，
     * 保持可以单独做纯 JVM 单测。
     */
    fun stripStartMark(text: String): String {
        var t = text.trim().removePrefix("\uFEFF").trim()
        if (t.startsWith(START_MARK)) t = t.removePrefix(START_MARK).trim()
        if (t.endsWith(END_MARK)) t = t.removeSuffix(END_MARK).trim()
        return t
    }

    // ———— 候选实现 ————

    private fun strategyOf(candidate: Candidate): DecodeStrategy =
        if (candidate == Candidate.ZlibPlain || candidate == Candidate.GzipPlain) {
            DecodeStrategy.Base64Inflated
        } else {
            DecodeStrategy.AesCbc
        }

    /** 单个候选：已经拿到 Base64 解码后的字节，返回「解出来的明文」；失败就是 null。 */
    private fun decryptCandidate(candidate: Candidate, data: ByteArray, loginKey: ByteArray?): String? =
        when (candidate) {
            Candidate.AesCbcAnonKey -> decryptText(CBC_PKCS5, ANON_KEY, IV, data)
            Candidate.AesCbcZeroIv -> decryptText(CBC_PKCS5, ANON_KEY, ZERO_IV, data)
            Candidate.AesEcbAnonKey -> decryptText(ECB_PKCS5, ANON_KEY, null, data)
            Candidate.AesCbcNoPad ->
                decryptBytes(CBC_NO_PAD, ANON_KEY, IV, data)?.let { String(stripPadding(it), Charsets.UTF_8) }

            Candidate.AesCbcNoPadZeroIv ->
                decryptBytes(CBC_NO_PAD, ANON_KEY, ZERO_IV, data)?.let { String(stripPadding(it), Charsets.UTF_8) }

            Candidate.AesCbcSsecurity ->
                loginKey?.let { decryptText(CBC_PKCS5, it, IV, data) }

            Candidate.AesCbcSsecurityZeroIv ->
                loginKey?.let { decryptText(CBC_PKCS5, it, ZERO_IV, data) }

            Candidate.AesEcbSsecurity -> loginKey?.let { decryptText(ECB_PKCS5, it, null, data) }
            Candidate.AesCbcSwapped -> decryptText(CBC_PKCS5, ALT_KEY, ANON_KEY, data)
            Candidate.AesEcbAltKey -> decryptText(ECB_PKCS5, ALT_KEY, null, data)
            Candidate.ZlibPlain -> if (isZlib(data)) inflateText(data) else null
            Candidate.GzipPlain -> if (isGzip(data)) gunzipText(data) else null
        }

    private fun decryptText(mode: String, key: ByteArray, iv: ByteArray?, data: ByteArray): String? =
        decryptBytes(mode, key, iv, data)?.let { String(it, Charsets.UTF_8) }

    /** AES 解密：块长不合法（不是 16 的整数倍）直接返回 null，不抛异常。 */
    private fun decryptBytes(mode: String, key: ByteArray, iv: ByteArray?, data: ByteArray): ByteArray? {
        if (data.isEmpty() || data.size % BLOCK_SIZE != 0) return null
        val cipher = Cipher.getInstance(mode)
        val spec = SecretKeySpec(key, "AES")
        if (iv == null) {
            cipher.init(Cipher.DECRYPT_MODE, spec)
        } else {
            cipher.init(Cipher.DECRYPT_MODE, spec, IvParameterSpec(iv))
        }
        return cipher.doFinal(data)
    }

    /**
     * 去掉 NoPadding 解出来时残留的尾部填充：先剥尾部 0x00（零填充），再剥 PKCS#7 风格填充。
     */
    fun stripPadding(bytes: ByteArray): ByteArray {
        var end = bytes.size
        while (end > 0 && bytes[end - 1].toInt() == 0) end--
        if (end == 0) return bytes
        val pad = bytes[end - 1].toInt() and 0xFF
        if (pad in 1..BLOCK_SIZE && end - pad >= 0) {
            var ok = true
            for (i in end - pad until end) {
                if ((bytes[i].toInt() and 0xFF) != pad) {
                    ok = false
                    break
                }
            }
            if (ok) end -= pad
        }
        return if (end == bytes.size) bytes else bytes.copyOf(end)
    }

    /** zlib 的 CMF 首字节固定是 0x78（压缩级别不同 FLG 会变，所以只认首个字节）。 */
    private fun isZlib(data: ByteArray): Boolean =
        data.size > 2 && (data[0].toInt() and 0xFF) == 0x78

    private fun isGzip(data: ByteArray): Boolean =
        data.size > 2 && data[0] == 0x1F.toByte() && data[1] == 0x8B.toByte()

    private fun inflateText(data: ByteArray): String? {
        val inflater = Inflater()
        try {
            inflater.setInput(data)
            val out = ByteArrayOutputStream(data.size * 4)
            val buffer = ByteArray(4096)
            var chunks = 0
            while (!inflater.finished() && chunks < 1024) {
                val n = inflater.inflate(buffer)
                if (n == 0) break
                out.write(buffer, 0, n)
                chunks++
            }
            val bytes = out.toByteArray()
            return if (bytes.isEmpty()) null else String(bytes, Charsets.UTF_8)
        } finally {
            inflater.end()
        }
    }

    private fun gunzipText(data: ByteArray): String? {
        GZIPInputStream(data.inputStream()).use { input ->
            val out = ByteArrayOutputStream(data.size * 4)
            val buffer = ByteArray(4096)
            var n = input.read(buffer)
            while (n > 0) {
                out.write(buffer, 0, n)
                n = input.read(buffer)
            }
            val bytes = out.toByteArray()
            return if (bytes.isEmpty()) null else String(bytes, Charsets.UTF_8)
        }
    }

    // ———— Base64 ————

    /**
     * 两种 Base64 字母表各解一次：先标准 MIME（`+ /`），再 URL-Safe（`- _`）。
     *
     * **严格**：MIME 解码不认 `-`/`_`，URL-Safe 解码不认 `+`/`/`——否则两种字母表解出同样的字节，
     * 「两种都试」就没有意义了。结果相同的（输入里没有这两种字符）只留一份。
     */
    fun base64Variants(text: String): List<Pair<String, ByteArray>> {
        val mime = decodeBase64(text, urlSafe = false)
        val url = decodeBase64(text, urlSafe = true)
        val out = ArrayList<Pair<String, ByteArray>>(2)
        out.add("MIME" to mime)
        if (!url.contentEquals(mime)) out.add("URL-Safe" to url)
        return out
    }

    private fun decodeBase64(text: String, urlSafe: Boolean): ByteArray {
        val out = ByteArrayOutputStream(text.length * 3 / 4 + 3)
        var buffer = 0
        var bits = 0
        for (ch in text) {
            val v = base64Value(ch, urlSafe)
            if (v < 0) continue
            buffer = (buffer shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buffer ushr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    /** 严格字母表：`+`/`/` 与 `-`/`_` 分属两种，互不兼容；填充与空白忽略。 */
    private fun base64Value(ch: Char, urlSafe: Boolean): Int = when (ch) {
        in 'A'..'Z' -> ch - 'A'
        in 'a'..'z' -> ch - 'a' + 26
        in '0'..'9' -> ch - '0' + 52
        else -> when {
            urlSafe && (ch == '-' || ch == '_') -> if (ch == '-') 62 else 63
            !urlSafe && (ch == '+' || ch == '/') -> if (ch == '+') 62 else 63
            else -> -1
        }
    }

    /**
     * URL-Safe Base64，**带** 尾部 `=` 填充 —— 与官方 `Base64.UrlSafe.encode` 逐字节一致
     * （Kotlin 的 `Base64.UrlSafe` 是 `Base64(pad = true, urlSafe = true)`）。
     */
    fun base64UrlSafe(data: ByteArray): String {
        val body = base64UrlSafeNoPadding(data)
        if (body.isEmpty()) return ""
        val rem = body.length % 4
        return if (rem == 0) body else body + "=".repeat(4 - rem)
    }

    /** URL-Safe Base64，**不带** 尾部 `=`（兜底变体，官方不用）。 */
    fun base64UrlSafeNoPadding(data: ByteArray): String {
        if (data.isEmpty()) return ""
        val sb = StringBuilder((data.size + 2) / 3 * 4)
        var i = 0
        while (i + 2 < data.size) {
            val n = ((data[i].toInt() and 0xFF) shl 16) or
                ((data[i + 1].toInt() and 0xFF) shl 8) or
                (data[i + 2].toInt() and 0xFF)
            sb.append(URL_SAFE_ALPHABET[(n ushr 18) and 0x3F])
            sb.append(URL_SAFE_ALPHABET[(n ushr 12) and 0x3F])
            sb.append(URL_SAFE_ALPHABET[(n ushr 6) and 0x3F])
            sb.append(URL_SAFE_ALPHABET[n and 0x3F])
            i += 3
        }
        when (data.size - i) {
            1 -> {
                val n = (data[i].toInt() and 0xFF) shl 16
                sb.append(URL_SAFE_ALPHABET[(n ushr 18) and 0x3F])
                sb.append(URL_SAFE_ALPHABET[(n ushr 12) and 0x3F])
            }

            2 -> {
                val n = ((data[i].toInt() and 0xFF) shl 16) or ((data[i + 1].toInt() and 0xFF) shl 8)
                sb.append(URL_SAFE_ALPHABET[(n ushr 18) and 0x3F])
                sb.append(URL_SAFE_ALPHABET[(n ushr 12) and 0x3F])
                sb.append(URL_SAFE_ALPHABET[(n ushr 6) and 0x3F])
            }
        }
        return sb.toString()
    }

    /**
     * 解码 Base64（容忍换行 / 空格 / 缺失填充，兼容 `+``/` 与 `-``_` 两种字母表）。
     *
     * 上游用的是 Kotlin 的 `Base64.Mime.decode`（标准字母表 + 忽略换行），
     * 这里两种字母表都接受，避免服务端换实现时无谓失败。候选表另用严格版 [base64Variants]。
     */
    fun base64MimeDecode(text: String): ByteArray {
        val out = ByteArrayOutputStream(text.length * 3 / 4 + 3)
        var buffer = 0
        var bits = 0
        for (ch in text) {
            val v = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in 'a'..'z' -> ch - 'a' + 26
                in '0'..'9' -> ch - '0' + 52
                '+', '-' -> 62
                '/', '_' -> 63
                else -> -1
            }
            if (v < 0) continue
            buffer = (buffer shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buffer ushr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    private fun aes(encrypt: Boolean, key: ByteArray, data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(CBC_PKCS5)
        cipher.init(
            if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            IvParameterSpec(IV),
        )
        return cipher.doFinal(data)
    }
}
