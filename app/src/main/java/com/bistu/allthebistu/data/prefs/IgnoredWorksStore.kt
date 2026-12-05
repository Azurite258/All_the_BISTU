package com.bistu.allthebistu.data.prefs

import android.content.Context

/**
 * 忽略作业的本地存储。
 *
 * 只存「键」，不存整条作业：同步回来的数据才是唯一事实来源，
 * 这里只记「用户不想再看到哪几条」。所以：
 *  - 换账号 / 清缓存后自动失效，不会把 A 账号的忽略带到 B 账号；
 *  - 作业交掉、老师撤掉之后，残留的键也不会造成任何影响（匹配不到就不生效）。
 */
object IgnoredWorksStore {

    private const val PREFS_NAME = "ignored_works"
    private const val KEY_KEYS = "keys"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun keys(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_KEYS, emptySet())?.toSet().orEmpty()

    fun save(context: Context, keys: Set<String>) {
        prefs(context).edit().putStringSet(KEY_KEYS, keys).apply()
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY_KEYS).apply()
    }
}
