package com.machrui.devicestool.romquery

import com.machrui.devicestool.logging.AppLog

/**
 * `ssecurity` 到底来自取值链的哪一级。日志里就写这个标签（`ssecurity 来源=auth2#2 长度=16`），
 * 用户从「设置 → 日志 → 查看日志 → 复制全部」复制那一行回来就能定位断在哪一级。
 */
internal enum class RomSsecuritySource(val label: String) {
    /** 首次 `serviceLoginAuth2` 的响应（正常登录唯一的来源）。 */
    Auth2First("auth2#1"),

    /** 两步验证通过之后**按官方顺序重跑**的那一遍 `serviceLoginAuth2`（带 identity_session）。 */
    Auth2Second("auth2#2"),

    /** 两步验证 verifyPhone / verifyEmail 的响应（少数环境下会顺带回 ssecurity）。 */
    Verify("verify"),

    /** 本轮早先某一跳下发过、暂时存在内存里的值。 */
    Cached("缓存"),

    /** 三级补救：拿 serviceToken / passToken 再问一次 `/pass/serviceLogin`。 */
    ServiceLogin("serviceLogin"),

    /** 一条都没拿到。 */
    None("无"),
    ;

    companion object {
        /** `login(auth2Round = N)`：1 → auth2#1；2 及以上 → auth2#2。 */
        fun auth2(round: Int): RomSsecuritySource = if (round >= 2) Auth2Second else Auth2First
    }
}

/** 取值链的答案：值 + 来源（值只算长度进日志，永远不写明文）。 */
internal data class RomSsecurityPick(val value: String, val source: RomSsecuritySource) {
    val length: Int get() = RomSsecurity.lengthOf(value)
}

/**
 * 登录态 `ssecurity` 的「取值链」与日志。
 *
 * 为什么单独一个文件：`ssecurity` 是登录态查询唯一缺不得的东西——它同时是
 *
 *  1. **请求体 `q` 的 AES 密钥**：RNA `_xiaomi_request()` 的 docstring 原文
 *     「构造并发送一次 miotaV3 查询。请求体 JSON 经 AES-CBC 加密后 Base64URL 提交, 回包同样解密还原。
 *     **已登录时改用账号 ssecurity 作为密钥、s=2 + Cookie 走登录态查询**。」；
 *  2. **响应解码候选 #6/#7/#8 的密钥**（[RomCrypto.Candidate]）。
 *
 * 一旦它在登录链路里丢成空串，真机现场就是那行错误日志：
 * `响应解码失败…；已尝试 9 个候选（编号 1,2,3,4,5,9,10,11,12）`——候选 6/7/8 被
 * [RomCrypto.candidatesToTry] 整组跳过，登录态密文永远解不开。
 *
 * 丢值的**具体位置**：两步验证路径（`verifyPhone` / `verifyEmail` → `finishServiceLogin`）的
 * 响应只下发 `location` / `passToken`，**不带** `ssecurity`；旧实现在那里直接
 * `ssecurity = verdict.ssecurity`，于是把空串存进了会话（之后持久化、复用一路都是空）。
 * 现在那条赋值改走 [resolve]：响应里的值 → 缓存里已有的值 → 现场补救（[RomLoginClient] 拿已经
 * 到手的 serviceToken / passToken 再问一次 passport 的 `/pass/serviceLogin`）。三条都空才承认没有。
 *
 * 全部是纯函数（不联网、不碰 android.*），纯 JVM 单测可以直接覆盖。
 */
internal object RomSsecurity {

    /** 日志 tag：与 RomApi / RomCrypto 同一个，`adb logcat -d | grep AppLog` 里一行就能筛到。 */
    const val TAG: String = "romquery"

    /** `ssecurity` 的有效长度（null / 空白都算 0）。 */
    fun lengthOf(ssecurity: String?): Int = ssecurity?.trim()?.length ?: 0

    /**
     * 取值链：**主值 → 缓存值 → 现场补救**，第一个非空即赢。
     *
     * [recover] 只在前面两条都为空时才调用——补救要发一次网络请求，不能白花一个往返。
     */
    fun resolve(primary: String?, cached: String?, recover: () -> String): String =
        pick(primary, cached) { RomSsecurityPick(recover().trim(), RomSsecuritySource.ServiceLogin) }.value

    /**
     * 与 [resolve] 同一条取值链，但**记住值是从哪一级来的**。
     *
     * 真机排查的第一步就是问「这次 ssecurity 到底来自哪」：认证通过之后重跑 auth2（`auth2#2`）
     * 拿到，就说明官方顺序生效了；只有 `serviceLogin` 给出来，说明 auth2 那一跳仍然缺；
     * 全部为空才是真的拿不到。
     *
     * @param primarySource 主值的来源（`auth2#1` / `auth2#2` / `verify`）
     * @param recover 前两级都空时才执行；它自己带回来源（通常是 `serviceLogin`）
     */
    fun pick(
        primary: String?,
        cached: String?,
        primarySource: RomSsecuritySource = RomSsecuritySource.Auth2First,
        recover: () -> RomSsecurityPick,
    ): RomSsecurityPick {
        primary?.trim()?.takeIf { it.isNotEmpty() }?.let { return RomSsecurityPick(it, primarySource) }
        cached?.trim()?.takeIf { it.isNotEmpty() }?.let {
            return RomSsecurityPick(it, RomSsecuritySource.Cached)
        }
        val recovered = recover()
        return if (recovered.length == 0) RomSsecurityPick("", RomSsecuritySource.None) else recovered
    }

    /**
     * 从 passport 响应正文里取 `ssecurity`。
     *
     * 三种形态都收（都是真机上见过的）：
     *
     *  1. `&&&START&&&{"code":0,"ssecurity":"9K3jBnU0AAAA",...}`（auth2 / serviceLogin 的标配包装）；
     *  2. 裸 JSON；
     *  3. query / 表单形态 `...&ssecurity=9K3jBnU0AAAA&...`（token 那一跳偶尔这么给）。
     */
    fun fromResponse(text: String?): String {
        val body = text?.trim().orEmpty()
        if (body.isEmpty()) return ""
        JSON_FIELD.find(body)?.groupValues?.getOrNull(1)?.takeIf { it.isNotEmpty() }?.let { return it }
        FORM_FIELD.find(body)?.groupValues?.getOrNull(1)?.takeIf { it.isNotEmpty() }?.let { return it }
        return ""
    }

    /** `登录态 ssecurity 长度=N`（值永不出现在日志里，只留长度）。 */
    fun describe(ssecurity: String?, scene: String = ""): String {
        val prefix = if (scene.isBlank()) "" else scene + "："
        return prefix + "登录态 ssecurity 长度=" + lengthOf(ssecurity)
    }

    /**
     * 写一行 `登录态 ssecurity 长度=N`：有值走 Info，为 0 时显式 Error。
     *
     * 0 的那一行必须把**后果**写出来（请求体退回匿名密钥、解码跳过候选 #6/#7/#8），
     * 否则日志里只剩一句「长度=0」，排查的人还得自己把它和「已尝试 9 个候选」对上。
     */
    fun log(scene: String, ssecurity: String?) {
        val length = lengthOf(ssecurity)
        if (length > 0) {
            AppLog.info(TAG, describe(ssecurity, scene))
        } else {
            AppLog.error(
                TAG,
                describe(ssecurity, scene) +
                    "（登录态缺 ssecurity：请求体退回匿名密钥、响应解码会跳过候选 #6/#7/#8，" +
                    "登录态密文将解不开）",
            )
        }
    }
    /**
     * 一行「来源 + 长度」：有值走 Info，全失败走 Error（**带后果**，不是只报长度=0）。
     *
     * 真机排查只需要这三行之一：
     *  1. `ssecurity 来源=auth2#2 长度=16`：两步验证后重跑的 auth2 给了它，链路正常；
     *  2. `ssecurity 来源=serviceLogin 长度=16`：auth2 那一跳仍缺，只有三级补救给出来；
     *  3. `ssecurity 来源=无 长度=0 ... 全部失败`：三级补救全空，本次不给登录态。
     */
    fun logPick(scene: String, pick: RomSsecurityPick) {
        val prefix = if (scene.isBlank()) "" else scene + "："
        if (pick.length > 0) {
            AppLog.info(TAG, prefix + "ssecurity 来源=" + pick.source.label + " 长度=" + pick.length)
        } else {
            AppLog.error(
                TAG,
                prefix + "ssecurity 来源=无 长度=0 —— 全部失败（响应值 / 缓存 / serviceLogin 都没给）：" +
                    "本次不给登录态（请求体退回匿名密钥、解码跳过候选 #6/#7/#8），" +
                    "请把这一行连同 auth2#2 的 HTTP 状态与响应片段一起回传",
            )
        }
    }

    // JSON 字段：\"ssecurity\":\"xxxx\"（允许冒号两侧空白）
    private val JSON_FIELD = Regex("\"ssecurity\"\\s*:\\s*\"([^\"]*)\"")

    // query / 表单形态：&ssecurity=xxxx（到 & ; , 空白 引号 为止）
    private val FORM_FIELD = Regex("(?:^|[&?;,\\s])ssecurity=([^&;,\\s\"'}]+)")
}
