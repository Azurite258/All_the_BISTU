package com.bistu.allthebistu

import com.bistu.allthebistu.data.auth.BistuAuth
import com.bistu.allthebistu.data.auth.CasResult
import com.bistu.allthebistu.data.auth.decideCasResult
import com.bistu.allthebistu.data.auth.resolveCasLanding
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「换票落点」判定。
 *
 * 这里有个很贵的教训：**落在 SSO 域 ≠ 票过期**。
 * 学校 SSO 自己坏掉时（2026-12-07 实测公钥接口 500），我们照样会被踢回 sso 域，
 * 旧逻辑据此判「没票」→ 清登录态 → 连课表缓存一起删 → 用户打开 App 只剩一个登录页。
 * 用户预期是「服务端有问题就显示缓存课表」，所以这两种情况必须分开。
 */
class CasLandingTest {

    @Test
    fun `落在教务并探活成功 才算换票成功`() {
        assertEquals(
            CasResult.Ok,
            decideCasResult(BistuAuth.JWXT_HOST, probeOk = true, ssoHealthy = true)
        )
    }

    @Test
    fun `落在教务但探活失败 是连不上 不是没票`() {
        assertEquals(
            CasResult.Unreachable,
            decideCasResult(BistuAuth.JWXT_HOST, probeOk = false, ssoHealthy = true)
        )
    }

    @Test
    fun `落在 SSO 域且 SSO 正常 才是真的没票 该请用户重登`() {
        assertEquals(
            CasResult.NoTicket,
            decideCasResult("sso.bistu.edu.cn", probeOk = false, ssoHealthy = true)
        )
    }

    @Test
    fun `落在 SSO 域但 SSO 自己挂了 按连不上处理 不许清登录态`() {
        // 这条就是本次线上问题的回归：SSO 500 被误判成「会话过期」，
        // 于是踢下线 + 删课表缓存
        assertEquals(
            CasResult.Unreachable,
            decideCasResult("sso.bistu.edu.cn", probeOk = false, ssoHealthy = false)
        )
    }

    @Test
    fun `落在奇怪域名 一律按连不上处理`() {
        assertEquals(
            CasResult.Unreachable,
            decideCasResult("example.com", probeOk = true, ssoHealthy = true)
        )
        assertEquals(
            CasResult.Unreachable,
            resolveCasLanding("example.com", probeOk = true)
        )
    }
}
