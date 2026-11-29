package com.bistu.allthebistu.data.chaoxing

import android.content.Context
import android.content.SharedPreferences
import android.webkit.CookieManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.bistu.allthebistu.data.log.AppLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * 超星学习通的登录态（Cookie）存储。
 *
 * 和教务的 [com.bistu.allthebistu.data.auth.SessionStore] 是同一思路，但**必须分开存**：
 * 两边 Cookie 的域名、数量、过期策略都不一样，混在一起会互相覆盖。
 *
 * 只存 Cookie，不存账号密码。存的是「按域名分组的 Cookie 串」而不是结构化 Cookie——
 * 因为超星的 Cookie 是登录后由 WebView 一次性写入 `.chaoxing.com` 的，
 * 我们只需要在发请求时把对应域名的那串原样拼进 `Cookie` 头。
 */
class ChaoxingSession(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _loggedIn = MutableStateFlow(hasKeyCookie())

    /** 界面观察这个：登录/退出后立刻变，不用手动刷新 */
    val loggedIn: StateFlow<Boolean> = _loggedIn.asStateFlow()

    /**
     * 监听落盘的 Cookie 变化。
     *
     * 进程里存在**多个** [ChaoxingSession] 实例：主页一个（`remember` 出来的）、登录页一个。
     * 它们共享同一份 SharedPreferences，但 `_loggedIn` 是各自的内存状态——
     * 登录页写盘后，主页那个实例的 StateFlow 仍然停在 false，
     * 于是「登录成功了，返回后还是显示未登录，重启 App 才正常」。
     * 加这个监听，任何实例写盘，其余实例的登录态立刻同步。
     */
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KEY_COOKIES) {
            val value = hasKeyCookie()
            if (value != _loggedIn.value) {
                _loggedIn.value = value
                AppLog.d(TAG, "登录态变化：$value")
            }
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
    }

    /** 登录后由 WebView 侧调用，把若干域名下的 Cookie 串一次性存下来 */
    fun save(map: Map<String, String>) {
        val cleaned = map.filterValues { it.isNotBlank() }
        if (cleaned.isEmpty()) {
            clear()
            return
        }
        val obj = JSONObject()
        cleaned.forEach { (host, header) -> obj.put(host, header) }
        prefs.edit().putString(KEY_COOKIES, obj.toString()).commit()
        _loggedIn.value = hasKeyCookie()
        AppLog.d(TAG, "save: 保存 ${cleaned.size} 个域名的 Cookie，登录态=${_loggedIn.value}")
    }

    /**
     * 拼出请求某个 URL 时该带的 Cookie 头。
     *
     * 匹配顺序：同域名 → 父域名（`.chaoxing.com` 这种通配）→ 空。
     * 学习通的业务域名都是 *.chaoxing.com，所以父域名兜底命中率很高。
     */
    fun cookieHeaderFor(host: String): String {
        val map = loadMap()
        map[host]?.let { return it }
        // 逐级往上找父域：mooc1-api.chaoxing.com -> chaoxing.com
        val parts = host.split('.')
        for (i in 1 until parts.size) {
            val parent = parts.drop(i).joinToString(".")
            map[parent]?.let { return it }
        }
        // 再退一步：任何以我们手里 key 结尾的域
        map.entries.firstOrNull { host.endsWith(it.key) }?.let { return it.value }
        return ""
    }

    fun clear() {
        prefs.edit().remove(KEY_COOKIES).commit()
        // WebView 的 Cookie 是**另一套存储**，只清 SharedPreferences 的话，
        // 「退出登录 → 重新登录」会带着旧会话直接进首页，连登录框都看不到。
        runCatching {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
        }
        _loggedIn.value = false
        AppLog.d(TAG, "clear: 已退出超星登录（含 WebView Cookie）")
    }

    private fun loadMap(): Map<String, String> {
        val raw = prefs.getString(KEY_COOKIES, null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            obj.keys().asSequence().associateWith { obj.optString(it, "") }
        }.getOrElse {
            AppLog.w(TAG, "loadMap 解析失败: ${it.message}")
            emptyMap()
        }
    }

    /** 关键 Cookie：学习通登录后一定有 _uid / UID，用来判断"是不是真的登录了" */
    private fun hasKeyCookie(): Boolean {
        val all = loadMap().values.joinToString(";")
        return all.contains("_uid=") || all.contains("UID=")
    }

    companion object {
        private const val TAG = "ChaoxingSession"
        private const val PREFS_NAME = "chaoxing_session"
        private const val KEY_COOKIES = "cookies_by_host"

        /** 登录后要从 WebView 里抓 Cookie 的域名清单 */
        val HOSTS = listOf(
            "passport2.chaoxing.com",
            "i.chaoxing.com",
            "i.mooc.chaoxing.com",
            "mooc1.chaoxing.com",
            "mooc1-api.chaoxing.com",
            "mooc2-ans.chaoxing.com",
            "notice.chaoxing.com",
            "chaoxing.com",
        )
    }
}
