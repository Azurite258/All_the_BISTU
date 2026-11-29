package com.bistu.allthebistu

import com.bistu.allthebistu.data.auth.BistuAuth
import com.bistu.allthebistu.data.auth.LoginResult
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「账号被学校侧临时锁定」的识别。
 *
 * 学校这套统一身份认证**没有给锁定场景的错误码**，返回的 `msg` 就是中文原话
 * （实测收到「短期锁定中」），所以只能按文案认。认错的两个方向都有代价：
 *
 * - 漏判：用户以为只是密码错，接着连点，把临时锁定越拖越久
 * - 误判：明明只是服务端繁忙，却让人白等半小时
 *
 * 所以两头都要有用例钉住，尤其是「系统繁忙 / 请稍后再试」这类通用措辞**不能**算锁定。
 */
class LoginResultLockTest {

    private fun result(
        message: String,
        code: Int = -1,
        local: Boolean = false
    ) = LoginResult(code = code, message = message, rawJson = JSONObject(), local = local)

    @Test
    fun `学校返回的短期锁定要认出来`() {
        // 这条是真实收到过的原文，最不能漏
        assertTrue(result("短期锁定中").isLocked)
    }

    @Test
    fun `锁定和冻结的同义写法都认`() {
        assertTrue(result("账号已被锁定，请稍后再试").isLocked)
        assertTrue(result("该账号已被冻结").isLocked)
        assertTrue(result("密码错误次数过多").isLocked)
        assertTrue(result("禁止登录").isLocked)
    }

    @Test
    fun `普通密码错误不算锁定`() {
        val r = result("学号或密码错误", code = BistuAuth.CODE_WRONG_PASSWORD)
        assertFalse(r.isLocked)
    }

    @Test
    fun `服务端繁忙这类通用措辞不能被误判成锁定`() {
        // 误判的代价是让人白等半小时，所以「稍后再试」「繁忙」都不收
        assertFalse(result("系统繁忙，请稍后再试").isLocked)
        assertFalse(result("服务暂时不可用").isLocked)
        assertFalse(result("").isLocked)
    }

    @Test
    fun `会话问题不算锁定`() {
        val r = result("Flowkey未找到", code = BistuAuth.CODE_FLOWKEY_MISSING)
        assertFalse(r.isLocked)
        assertTrue(r.isSessionIssue)
    }

    @Test
    fun `本机 flowKey 为空导致的本地失败不算锁定`() {
        // 请求根本没发出去，服务端没参与，谈不上锁定
        val r = result("", code = BistuAuth.CODE_FLOWKEY_MISSING, local = true)
        assertFalse(r.isLocked)
    }
}
