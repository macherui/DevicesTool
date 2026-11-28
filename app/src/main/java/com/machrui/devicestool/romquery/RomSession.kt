package com.machrui.devicestool.romquery

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 小米账号登录态，字段与上游 DataHelper.LoginData / SessionRepositoryImpl 一一对应。
 *
 * authResult：`1` = 有效，`3` = 已过期（上游用它区分 LoginState.LoggedIn / Expired）。
 */
data class RomLoginData(
    val accountType: String? = null,
    val authResult: String? = null,
    val ssecurity: String? = null,
    val serviceToken: String? = null,
    val userId: String? = null,
    val cUserId: String? = null,
    val passToken: String? = null,
) {
    /** 可否用于带登录态的查询：未过期且拿到过 serviceToken。 */
    val usableForQuery: Boolean
        get() = authResult != "3" && !serviceToken.isNullOrEmpty()

    fun toJson(): String = JSONObject().apply {
        put("accountType", accountType ?: "")
        put("authResult", authResult ?: "")
        put("ssecurity", ssecurity ?: "")
        put("serviceToken", serviceToken ?: "")
        put("userId", userId ?: "")
        put("cUserId", cUserId ?: "")
        put("passToken", passToken ?: "")
    }.toString()

    companion object {
        fun fromJson(text: String): RomLoginData? = runCatching {
            val o = JSONObject(text)
            RomLoginData(
                accountType = o.optString("accountType").ifEmpty { null },
                authResult = o.optString("authResult").ifEmpty { null },
                ssecurity = o.optString("ssecurity").ifEmpty { null },
                serviceToken = o.optString("serviceToken").ifEmpty { null },
                userId = o.optString("userId").ifEmpty { null },
                cUserId = o.optString("cUserId").ifEmpty { null },
                passToken = o.optString("passToken").ifEmpty { null },
            )
        }.getOrNull()
    }
}

/** 登录态三态（对齐上游 LoginState）。 */
sealed interface RomLoginState {
    data object NotLoggedIn : RomLoginState
    data class LoggedIn(val data: RomLoginData) : RomLoginState
    data class Expired(val data: RomLoginData) : RomLoginState
}

/**
 * 登录态持久化（对齐上游 SessionRepositoryImpl：单 key 存整份 JSON，load/save/clear）。
 *
 * 用独立 SharedPreferences 文件，不碰 data/ 里已有的 SettingsStore。
 */
class RomSessionStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(): RomLoginState {
        val text = prefs.getString(KEY_LOGIN, null) ?: return RomLoginState.NotLoggedIn
        val data = RomLoginData.fromJson(text) ?: return RomLoginState.NotLoggedIn
        return when (data.authResult) {
            "1" -> RomLoginState.LoggedIn(data)
            "3" -> RomLoginState.Expired(data)
            else -> RomLoginState.NotLoggedIn
        }
    }

    fun save(data: RomLoginData) {
        prefs.edit().putString(KEY_LOGIN, data.toJson()).apply()
    }

    fun clear() {
        prefs.edit().remove(KEY_LOGIN).apply()
    }

    private companion object {
        const val PREFS = "rom_query_session"
        const val KEY_LOGIN = "loginInfo"
    }
}

/**
 * 「保存密码」用的凭据存储：AndroidKeyStore 里的 AES/GCM 密钥加密账号与密码。
 *
 * 与上游 CredentialsStorage + KeyStoreUtils 同一套做法（别名不同、只在一次 write 里
 * 带上 IV），不引入 EncryptedSharedPreferences 之类的额外依赖。
 */
class RomCredentialStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    data class Credentials(val account: String, val password: String) {
        companion object {
            val Empty = Credentials("", "")
        }
    }

    fun isSaveEnabled(): Boolean = prefs.getBoolean(KEY_SAVE, false)

    fun save(account: String, password: String) {
        runCatching {
            ensureKey()
            val a = encrypt(account)
            val p = encrypt(password)
            prefs.edit()
                .putBoolean(KEY_SAVE, true)
                .putString(KEY_ACCOUNT, a.first)
                .putString(KEY_ACCOUNT_IV, a.second)
                .putString(KEY_PASSWORD, p.first)
                .putString(KEY_PASSWORD_IV, p.second)
                .apply()
        }
    }

    fun delete() {
        prefs.edit().clear().apply()
    }

    /** 登录失败时只清密码（与上游 deleteOnlyPassword 一致）。 */
    fun deleteOnlyPassword() {
        prefs.edit().remove(KEY_PASSWORD).remove(KEY_PASSWORD_IV).apply()
    }

    fun load(): Credentials {
        val account = prefs.getString(KEY_ACCOUNT, null) ?: return Credentials.Empty
        val accountIv = prefs.getString(KEY_ACCOUNT_IV, null) ?: return Credentials.Empty
        val password = prefs.getString(KEY_PASSWORD, null) ?: return Credentials.Empty
        val passwordIv = prefs.getString(KEY_PASSWORD_IV, null) ?: return Credentials.Empty
        return runCatching {
            Credentials(decrypt(account, accountIv), decrypt(password, passwordIv))
        }.getOrDefault(Credentials.Empty)
    }

    // —— KeyStore + AES/GCM ——

    private fun ensureKey() {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        if (keyStore.containsAlias(KEY_ALIAS)) return
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(false)
                .build(),
        )
        generator.generateKey()
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        return keyStore.getKey(KEY_ALIAS, null) as SecretKey
    }

    private fun encrypt(value: String): Pair<String, String> {
        val cipher = Cipher.getInstance(AES_MODE)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(encrypted, Base64.NO_WRAP) to
            Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String, encodedIv: String): String {
        val cipher = Cipher.getInstance(AES_MODE)
        cipher.init(
            Cipher.DECRYPT_MODE,
            secretKey(),
            GCMParameterSpec(128, Base64.decode(encodedIv, Base64.NO_WRAP)),
        )
        return String(cipher.doFinal(Base64.decode(encoded, Base64.NO_WRAP)), Charsets.UTF_8)
    }

    private companion object {
        const val PREFS = "rom_query_credentials"
        const val KEY_SAVE = "savePassword"
        const val KEY_ACCOUNT = "account"
        const val KEY_ACCOUNT_IV = "accountIv"
        const val KEY_PASSWORD = "password"
        const val KEY_PASSWORD_IV = "passwordIv"
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val KEY_ALIAS = "devicestool_rom_query_alias"
        const val AES_MODE = "AES/GCM/NoPadding"
    }
}

/**
 * 登录结果。
 *
 * 上游 LoginResult 到这里只有七个分支，其中 LoginFailed 是个「什么都装」的兜底；本项目
 * 当初照抄的结果是：UI 只能把 LoginFailed 一律渲染成「账号或密码不正确」。于是只要服务端
 * 不是 result=ok——要图形验证码（result=captcha / code=70022）、账号被锁、两步验证拿不到
 * 可选项——用户看到的都是「密码不正确」，明明密码是对的。
 *
 * 现在按服务端语义拆开，每个分支都带 [serverMessage]（服务端 desc / tips 原话，不做改写），
 * UI 直接把它显示在登录对话框里，同时用分类文案说明「到底哪一步不对」。
 */
sealed interface RomLoginResult {
    data class Success(val data: RomLoginData) : RomLoginResult
    data class TwoFactorRequired(val options: List<Int>) : RomLoginResult
    data object EmptyCredentials : RomLoginResult
    data object NetworkError : RomLoginResult

    /** 服务端明确说账号或密码不正确（code 70016 一类）。 */
    data class WrongPassword(val serverMessage: String = "") : RomLoginResult

    /** 服务端要求**图形验证码**（result=captcha / code=70022）：这不是密码错。 */
    data class CaptchaRequired(val serverMessage: String = "", val captchaUrl: String = "") : RomLoginResult

    /** 账号被锁 / 冻结 / 禁用，需要走申诉通道。 */
    data class AccountLocked(val serverMessage: String = "") : RomLoginResult

    /** 账号不存在 / 未注册：手机号或邮箱写错了。 */
    data class AccountNotFound(val serverMessage: String = "") : RomLoginResult

    /** 操作太频繁被限流：稍后再试即可。 */
    data class RateLimited(val serverMessage: String = "") : RomLoginResult

    /** 服务端繁忙 / 临时不可用（已自动重试过一次仍失败）。 */
    data class ServerBusy(val serverMessage: String = "") : RomLoginResult

    /** 其它服务端拒绝：把 code 与原文原样透传，绝不改写成「密码不正确」。 */
    data class ServerRejected(val code: Int?, val serverMessage: String = "") : RomLoginResult

    data object SecurityError : RomLoginResult
    data object TwoFactorUnsupported : RomLoginResult
    data object VerificationCodeError : RomLoginResult
}


/**
 * 一次登录尝试的「现场」，供三处使用（同一份内容，绝不各说各话）：
 *
 *  1. 弹窗里的 `Server said: …` 一行（[serverSaid]，含 HTTP 状态码与响应原文片段）；
 *  2. 「复制诊断信息」按钮复制出去的全文（[report]，完整 URL / 请求字段名 / 状态 / Content-Type / 响应前 1KB）；
 *  3. logcat 里的一条 `LoginDiag` 日志（同样的 [report]）。
 *
 * 之所以要把它从 [RomLoginResult] 里单独拎出来：失败分类（密码错 / 验证码 / 锁号 …）说的是
 * 「哪一步不对」，而这里记的是「服务端到底回了什么」——两者缺一，用户就只能看到一句
 * 「服务端拒绝了这次登录，但没有返回原因」。
 *
 * [report] 里**不含**密码、hash、cookie、serviceToken 等任何凭据：只列字段名，账号掩码到后 4 位。
 */
data class RomLoginDiag(
    /** HTTP 状态码（没到服务端就是 0）。 */
    val status: Int = 0,
    /** 响应 Content-Type（含 charset）。 */
    val contentType: String = "",
    /** `HTTP 200 · text/html; charset=GBK · <原文片段>` 这一行。 */
    val serverSaid: String = "",
    /** 可复制的完整诊断报告（已脱敏）。 */
    val report: String = "",
    /** 响应体为空 / 只有空白：UI 要给「服务端返回空响应（HTTP xxx）」。 */
    val emptyBody: Boolean = false,
)

/**
 * 登录结果 + 现场。
 *
 * 分类结果与现场强绑定在一起返回，避免「结果传上去了、原因在路上丢了」——这正是
 * `ServerRejected(null, "")` 那一类兜底文案的来源。
 */
data class RomLoginOutcome(
    val result: RomLoginResult,
    val diag: RomLoginDiag = RomLoginDiag(),
)

/**
 * 把后续步骤的现场追加到诊断报告末尾（`extra:` 一行）。
 *
 * 两步验证是「验证码 → 换 serviceToken」两跳：失败时两跳的现场都要在报告里，否则又只剩一句
 * 「登录失败」。报告为空白时补一个最小骨架，保证复制出来仍然可读。
 */
fun RomLoginDiag.withExtra(extra: String): RomLoginDiag {
    if (extra.isBlank()) return this
    val body = if (report.isBlank()) {
        "=== LoginDiag ===\nextra: " + extra
    } else {
        report + "\nextra: " + extra
    }
    return copy(report = body)
}

