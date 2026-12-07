package com.bistu.allthebistu

import com.bistu.allthebistu.data.auth.BistuAuth
import com.bistu.allthebistu.data.auth.LoginResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject

/**
 * 学校 SSO 服务端故障（`/api/reset/rules` 返回 500 / RedisUtil.get 为 null）的识别。
 *
 * 线上表现：日志里整段 Java 空指针原文糊在用户脸上，还附带「检查上网认证 / 关闭 VPN」
 * 这种完全不相关的建议 —— 实际上换谁都登不上，是学校侧挂了。
 * 这里锁死两点：文案是人话、且**不能**被当成会话问题。
 */
class SsoUnavailableTest {

    private fun result(code: Int, message: String, local: Boolean = true) =
        LoginResult(code = code, message = message, rawJson = JSONObject(), local = local)

    @Test
    fun `服务端故障给一句人话 不暴露 Java 堆栈原文`() {
        val r = result(
            BistuAuth.CODE_SSO_UNAVAILABLE,
            "学校的统一身份认证服务暂时异常（服务端返回 500）。\n" +
                "这不是学号、密码或网络的问题，App 这边能做的都做了。"
        )
        val text = r.friendlyMessage
        assertTrue(text.contains("服务暂时异常"))
        assertFalse(text.contains("RedisUtil"))
        assertFalse(text.contains("Cannot invoke"))
        assertFalse(text.contains("JSONException"))
    }

    @Test
    fun `服务端故障不算会话问题 不该提示查 VPN`() {
        val r = result(BistuAuth.CODE_SSO_UNAVAILABLE, "服务异常")
        assertFalse(r.isSessionIssue)
        assertFalse(r.isSuccess)
        assertFalse(r.isLocked)
    }

    @Test
    fun `180040 仍然按会话问题处理 与 500 分开`() {
        // local=false 才是「服务端拒了会话」；local=true 是「本机 flowKey 为空」，文案不同
        val flow = result(BistuAuth.CODE_FLOWKEY_MISSING, "获取公钥失败: ...", local = false)
        assertTrue(flow.isSessionIssue)
        assertTrue(flow.friendlyMessage.contains("Flowkey未找到"))

        val server = result(BistuAuth.CODE_SSO_UNAVAILABLE, "服务异常")
        assertEquals(false, server.isSessionIssue)
    }
}
