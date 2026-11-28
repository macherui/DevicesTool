package com.mahcrui.devicestool.romquery

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 登录态**持久化 / 复用**时的 ssecurity 回归测试（Robolectric：org.json 与 SharedPreferences 都要真的）。
 *
 * 为什么单独一类：`RomLoginData.toJson() / fromJson()` 用的是 `org.json`，纯 JVM 单测里它是空壳
 * （RomJson 就是为此才手写的）；而「登录态丢了 ssecurity」最容易发生在**重启后复用缓存**这一步：
 * 存的时候是空，读出来还是空，查询就又是「已尝试 9 个候选」。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RomSessionSsecurityTest {

    private val ssecurity = "9K3jBnU0AAAA"

    private fun sample() = RomLoginData(
        accountType = "CN",
        authResult = "1",
        ssecurity = ssecurity,
        serviceToken = "token-abc",
        userId = "12345",
        cUserId = "c-1",
        passToken = "V1:pt",
    )

    @Test
    fun sessionJsonRoundTripKeepsSsecurity() {
        val restored = RomLoginData.fromJson(sample().toJson())
        assertEquals(ssecurity, restored?.ssecurity)
        assertEquals(ssecurity.length, RomSsecurity.lengthOf(restored?.ssecurity))
        assertTrue("复用缓存时必须仍然可用于查询", restored!!.usableForQuery)
    }

    @Test
    fun sessionStoreKeepsSsecurityAcrossReload() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val store = RomSessionStore(context)
        store.clear()
        store.save(sample())
        val state = store.load()
        assertTrue("存进去的登录态要能读回来：$state", state is RomLoginState.LoggedIn)
        val restored = (state as RomLoginState.LoggedIn).data
        assertEquals("缓存里的 ssecurity 不能被读丢", ssecurity, restored.ssecurity)
        store.clear()
    }

    @Test
    fun olderCachedSessionWithoutSsecurityIsRefilledBeforeQuery() {
        // 老版本存下来的会话（字段还没打通）里没有 ssecurity
        val legacy = RomLoginData.fromJson(
            "{\"accountType\":\"CN\",\"authResult\":\"1\",\"serviceToken\":\"token-abc\"," +
                "\"userId\":\"12345\",\"cUserId\":\"c-1\",\"passToken\":\"V1:pt\"}",
        )!!
        assertEquals(0, RomSsecurity.lengthOf(legacy.ssecurity))
        assertTrue("老会话照样会被当成已登录", legacy.usableForQuery)

        // RomQueryViewModel.restoreSsecurity + assembleLoginData 的口径：缓存里没有就用刷新补回来
        val refilled = assembleLoginData(
            global = false,
            serviceToken = legacy.serviceToken.orEmpty(),
            userId = legacy.userId.orEmpty(),
            cUserId = legacy.cUserId.orEmpty(),
            passToken = legacy.passToken.orEmpty(),
            verdictSsecurity = "",
            cachedSsecurity = legacy.ssecurity,
            recover = { ssecurity },
        )
        assertEquals(ssecurity, refilled.ssecurity)
        assertTrue(
            "补回 ssecurity 后候选 #6/#7/#8 必须重新可试",
            RomCrypto.candidatesToTry(refilled.ssecurity).map { it.id }.containsAll(listOf(6, 7, 8)),
        )
    }
}
