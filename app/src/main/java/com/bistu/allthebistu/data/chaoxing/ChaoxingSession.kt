package com.bistu.allthebistu.data.chaoxing

import android.content.Context
import android.content.SharedPreferences
import android.webkit.CookieManager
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

    /**
     * 按域名拆好的 Cookie 缓存。
     *
     * 一次同步要发几十上百个请求，每个请求都会问一次 "这个域名带什么 Cookie"，
     * 不缓存就等于每次都在解析同一份 JSON。写盘（[save] / [clear]）和外部改动
     * （[prefListener]）都会把它置空，所以不会读到旧 Cookie。
     *
     * 必须声明在 [_loggedIn] 之前：后者初始化时就会读 Cookie，缓存字段得先就位。
     */
    private val cacheLock = Any()

    @Volatile
    private var cookieCache: Map<String, String>? = null

    private val _loggedIn = MutableStateFlow(hasKeyCookie())

    /** 界面观察这个：登录/退出后立刻变，不用手动刷新 */
    val loggedIn: StateFlow<Boolean> = _loggedIn.asStateFlow()

    private val _accountId = MutableStateFlow(extractUid(loadMap()))

    /** 当前登录的超星账号标识（来自 _uid / UID），用于区分换号 */
    val accountId: StateFlow<String?> = _accountId.asStateFlow()

    /** 会话快照指纹：每次重新登录或清空都会变化，供同步协程核对是否已换号 */
    fun sessionFingerprint(): String {
        val map = loadMap()
        if (!hasKeyCookie(map)) return ""
        val uid = extractUid(map).orEmpty()
        val digest = map.entries.sortedBy { it.key }.joinToString("|") { "${it.key}=${it.value.hashCode()}" }
        return "$uid:${digest.hashCode()}"
    }

    /**
     * 监听落盘的 Cookie 变化。
     */
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KEY_COOKIES) {
            synchronized(cacheLock) { cookieCache = null }
            val map = loadMap()
            val value = hasKeyCookie(map)
            val uid = extractUid(map)
            if (uid != _accountId.value) _accountId.value = uid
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
        val normalized = cleaned.entries.associate { (k, v) -> k.trim().lowercase() to v }
        prefs.edit().putString(KEY_COOKIES, obj.toString()).commit()
        synchronized(cacheLock) { cookieCache = normalized }
        _accountId.value = extractUid(normalized)
        _loggedIn.value = hasKeyCookie(normalized)
        AppLog.d(TAG, "save: 保存 ${cleaned.size} 个域名的 Cookie，登录态=${_loggedIn.value}")
    }

    /**
     * 拼出请求某个 URL 时该带的 Cookie 头。
     *
     * 匹配顺序：同域名 → 父域名（`.chaoxing.com` 这种通配）→ 空。
     * 学习通的业务域名都是 *.chaoxing.com，所以父域名兜底命中率很高。
     */
    fun cookieHeaderFor(host: String): String = matchCookieHeader(loadMap(), host)

    fun clear() {
        prefs.edit().remove(KEY_COOKIES).commit()
        synchronized(cacheLock) { cookieCache = emptyMap() }
        // WebView 的 Cookie 是**另一套存储**，只清 SharedPreferences 的话，
        // 「退出登录 → 重新登录」会带着旧会话直接进首页，连登录框都看不到。
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies { runCatching { cm.flush() } }
            cm.flush()
        }
        _accountId.value = null
        _loggedIn.value = false
        AppLog.d(TAG, "clear: 已退出超星登录（含 WebView Cookie）")
    }

    fun close() {
        runCatching { prefs.unregisterOnSharedPreferenceChangeListener(prefListener) }
    }

    private fun loadMap(): Map<String, String> {
        cookieCache?.let { return it }
        synchronized(cacheLock) {
            cookieCache?.let { return it }
            val raw = prefs.getString(KEY_COOKIES, null)
            val parsed = if (raw == null) {
                emptyMap()
            } else {
                runCatching {
                    val obj = JSONObject(raw)
                    obj.keys().asSequence().associate { it.trim().lowercase() to obj.optString(it, "") }
                }.getOrElse {
                    AppLog.w(TAG, "loadMap 解析失败: ${it.message}")
                    emptyMap()
                }
            }
            cookieCache = parsed
            return parsed
        }
    }

    /** 关键 Cookie：学习通登录后一定有非空 _uid / UID */
    private fun hasKeyCookie(): Boolean = hasKeyCookie(loadMap())

    companion object {
        private const val TAG = "ChaoxingSession"
        private const val PREFS_NAME = "chaoxing_session"
        private const val KEY_COOKIES = "cookies_by_host"

        /**
         * 严格按完整域名标签匹配 Cookie 头：
         * 同域名 → 合法父域名（带 `.` 边界），绝不把 `evilchaoxing.com` 误匹配到 `chaoxing.com`。
         */
        fun matchCookieHeader(map: Map<String, String>, host: String): String {
            val normalizedHost = host.trim().lowercase().trimEnd('.')
            if (normalizedHost.isEmpty() || map.isEmpty()) return ""
            val normalizedMap = map.entries.associate { (k, v) -> k.trim().lowercase().trimStart('.') to v }
            normalizedMap[normalizedHost]?.let { return it }
            val parts = normalizedHost.split('.')
            for (i in 1 until parts.size) {
                val parent = parts.drop(i).joinToString(".")
                if (parent.contains('.')) {
                    normalizedMap[parent]?.let { return it }
                }
            }
            return ""
        }

        /** 从按域名分组的 Cookie 中提取当前超星账号 ID（_uid / UID） */
        fun extractUid(map: Map<String, String>): String? {
            for (header in map.values) {
                for (part in header.split(';')) {
                    val eq = part.indexOf('=')
                    if (eq <= 0) continue
                    val name = part.substring(0, eq).trim()
                    val value = part.substring(eq + 1).trim()
                    if ((name == "_uid" || name == "UID") && value.isNotEmpty()) {
                        return value
                    }
                }
            }
            return null
        }

        fun hasKeyCookie(map: Map<String, String>): Boolean = extractUid(map) != null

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
