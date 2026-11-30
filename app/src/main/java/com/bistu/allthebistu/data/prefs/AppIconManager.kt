package com.bistu.allthebistu.data.prefs

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.bistu.allthebistu.data.log.AppLog

/**
 * 应用图标（桌面 launcher 图标）。
 *
 * ## 原理
 * 真正的入口不是 `MainActivity`，而是 5 个 `activity-alias`（见 Manifest）：
 * `.LauncherDefault` / `.LauncherBook` / `.LauncherCap` / `.LauncherGrid` / `.LauncherStar`。
 * 同一时刻只让一个 alias 处于 enabled，桌面就显示它的 icon。
 * MainActivity 本身始终 enabled —— 万一所有 alias 都被系统搞成 disabled，
 * 至少显式启动还能进得去，不会出现「桌面图标点了没反应」。
 *
 * ## 为什么要「读取当前」而不是只写 SettingsStore
 * 图标的 enabled 状态是**系统**持有的，用户也可能在别处改（恢复出厂、装旧版等）。
 * 以系统状态为准，设置页才不会显示成和桌面不一致。
 */
object AppIconManager {

    /** alias 的相对类名（拼到 packageName 后面就是完整 ComponentName） */
    enum class Icon(val aliasName: String, val label: String) {
        DEFAULT(".LauncherDefault", "经典"),
        BOOK(".LauncherBook", "书本"),
        CAP(".LauncherCap", "学士帽"),
        GRID(".LauncherGrid", "课表"),
        STAR(".LauncherStar", "星芒");

        companion object {
            /** 按 alias 类名反查；认不出来一律回默认 */
            fun fromAlias(simpleName: String?): Icon =
                entries.firstOrNull { it.aliasName.substringAfter('.') == simpleName } ?: DEFAULT
        }
    }

    private const val TAG = "AppIcon"

    /**
     * 读当前生效的图标（**纯读，不写系统状态**）。
     *
     * 这里必须在组合期安全调用（MainActivity 用 `remember { current() }`），
     * 绝不能反过来设置组件状态 —— 那会重建桌面图标、甚至触发 launcher 重启。
     *
     * 关键点：`getComponentEnabledSetting` 对「从未被显式设置过」的组件返回
     * [PackageManager.COMPONENT_ENABLED_STATE_DEFAULT]，而不是 Manifest 里写的 enabled 值。
     * 首次安装时 5 个 alias 全是 DEFAULT，其中只有 [Icon.DEFAULT] 在 Manifest 里是
     * `android:enabled="true"`，其余 4 个是 false —— 所以 DEFAULT 状态只在 default 这一项上
     * 算「生效」。切换过之后系统会记住显式值（目标 ENABLED、其余 DISABLED），正常命中即可。
     */
    fun current(context: Context): Icon {
        val pm = context.packageManager
        for (icon in Icon.entries) {
            val cn = ComponentName(context.packageName, context.packageName + icon.aliasName)
            val state = runCatching { pm.getComponentEnabledSetting(cn) }
                .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
            when {
                state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> return icon
                // 首装：没显式设过 + Manifest 里默认启用 = 当前就是经典图标
                state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && icon == Icon.DEFAULT -> return Icon.DEFAULT
            }
        }
        // 异常态：所有 alias 都被禁掉了（不该发生）。只在内存里兜底显示经典，
        // 不在这里写系统 —— 真要修复交给 apply()，由用户主动触发
        return Icon.DEFAULT
    }

    /**
     * 切换图标。
     *
     * 顺序很关键：**先 enable 目标，再 disable 其余**。
     * 反过来的话，中间会有一瞬间桌面一个 launcher 都没有，部分桌面会趁机把
     * 图标从桌面上删掉（表现为「切换后图标消失，得重新从抽屉拖出来」）。
     *
     * @return true 成功；false 系统拒绝了（极少数定制 ROM）
     */
    fun apply(context: Context, icon: Icon): Boolean {
        val ok = runCatching { enableOnly(context, icon) }
            .onFailure { AppLog.w(TAG, "切换图标失败: ${it.message}") }
            .getOrDefault(false)
        if (!ok) return false
        AppLog.d(TAG, "图标已切换到 ${icon.label}")
        return true
    }

    /** 返回是否至少成功启用了目标 alias（其余 disable 失败不影响主流程） */
    private fun enableOnly(context: Context, target: Icon): Boolean {
        val pm = context.packageManager
        val cn = ComponentName(context.packageName, context.packageName + target.aliasName)
        var enabledOk = false
        runCatching {
            pm.setComponentEnabledSetting(
                cn,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
            enabledOk = true
        }.onFailure { AppLog.w(TAG, "启用 ${target.aliasName} 失败: ${it.message}") }

        // 再关掉其余的。DONT_KILL_APP：切桌面图标不该把用户正在用的 App 杀掉
        for (icon in Icon.entries) {
            if (icon == target) continue
            val other = ComponentName(context.packageName, context.packageName + icon.aliasName)
            runCatching {
                pm.setComponentEnabledSetting(
                    other,
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP
                )
            }.onFailure { AppLog.w(TAG, "禁用 ${icon.aliasName} 失败: ${it.message}") }
        }
        return enabledOk
    }
}
