package com.bistu.allthebistu.data.prefs

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.bistu.allthebistu.data.log.AppLog

/**
 * 应用图标（桌面 launcher 图标）。
 *
 * ## 原理
 * 真正的入口不是 `MainActivity`，而是若干 `activity-alias`（见 Manifest）：
 * `.LauncherDefault`（安卓）与 `.LauncherBistu`（北信科校徽）。
 * 同一时刻只让一个 alias 处于 enabled，桌面就显示它的 icon。
 * MainActivity 本身始终 enabled —— 万一所有 alias 都被系统搞成 disabled，
 * 至少显式启动还能进得去，不会出现「桌面图标点了没反应」。
 *
 * ## 这里为什么没有「自定义图片」
 * alias 的图标是**编译进 APK 的资源**，运行期无法替换——重启 App、重启手机都不行，
 * 因为读的还是同一份 APK。用户自选的图片只能走桌面快捷方式（见 `LauncherShortcut`）。
 *
 * ## 为什么要「读取当前」而不是只写 SettingsStore
 * 图标的 enabled 状态是**系统**持有的，用户也可能在别处改（恢复出厂、装旧版等）。
 * 以系统状态为准，设置页才不会显示成和桌面不一致。
 */
object AppIconManager {

    /** alias 的相对类名（拼到 packageName 后面就是完整 ComponentName） */
    enum class Icon(val aliasName: String, val label: String) {
        ANDROID(".LauncherDefault", "安卓"),
        BISTU(".LauncherBistu", "北信科");

        companion object {
            /** 按 alias 类名反查；认不出来一律回默认 */
            fun fromAlias(simpleName: String?): Icon =
                entries.firstOrNull { it.aliasName.substringAfter('.') == simpleName } ?: ANDROID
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
     * 首次安装时所有 alias 都是 DEFAULT 状态，其中只有 [Icon.ANDROID] 在 Manifest 里是
     * `android:enabled="true"`，其余是 false —— 所以 DEFAULT 状态只在安卓这一项上
     * 算「生效」。切换过之后系统会记住显式值（目标 ENABLED、其余 DISABLED），正常命中即可。
     */
    fun current(context: Context): Icon {
        // 多入口同时生效属于异常态，界面只能显示一个：按枚举顺序取第一个，
        // 具体异常由 isHealthy() 报告，交给界面决定是否允许用户重新点一次修复
        return Icon.entries.firstOrNull { isEffectivelyEnabled(context, it) } ?: Icon.ANDROID
    }

    /**
     * 当前是否「恰好一个入口生效」。
     *
     * 与 [current] 分开是因为 `Icon` 表达不了「没有入口 / 多个入口」：
     * 全部被禁用时 [current] 会兜底显示经典，界面若只比较图标值，就会认为
     * 「已经是经典了」而跳过修复。这个函数给调用方一个显式的异常判据。
     */
    fun isHealthy(context: Context): Boolean =
        Icon.entries.count { isEffectivelyEnabled(context, it) } == 1

    /** 系统状态换算成「实际是否生效」：未显式设置时以 Manifest 为准（只有 DEFAULT 是 enabled） */
    private fun isEffectivelyEnabled(context: Context, icon: Icon): Boolean {
        val state = componentState(context, icon)
        return state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
            (state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && icon == Icon.ANDROID)
    }

    private fun componentState(context: Context, icon: Icon): Int {
        val pm = context.packageManager
        val cn = ComponentName(context.packageName, context.packageName + icon.aliasName)
        return runCatching { pm.getComponentEnabledSetting(cn) }
            .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
    }

    /**
     * 切换图标。
     *
     * 顺序很关键：**先 enable 目标，再 disable 其余**。
     * 反过来的话，中间会有一瞬间桌面一个 launcher 都没有，部分桌面会趁机把
     * 图标从桌面上删掉（表现为「切换后图标消失，得重新从抽屉拖出来」）。
     *
     * 失败处理同样是「先保入口、再谈切换」：
     *  - 目标启用失败 → 立刻返回，**不动**当前入口；
     *  - 其余入口禁用失败 → 把全部 alias 恢复到切换前的状态再返回 false，
     *    避免留下「两个图标」或「一个都没有」的半成品状态。
     *
     * @return true 成功且最终恰好一个入口生效；false 系统拒绝，已尽量回滚
     */
    fun apply(context: Context, icon: Icon): Boolean {
        val previous = Icon.entries.filter { isEffectivelyEnabled(context, it) }
        val ok = runCatching { enableOnly(context, icon, previous) }
            .onFailure { AppLog.w(TAG, "切换图标失败: ${it.message}") }
            .getOrDefault(false)
        if (!ok) return false
        AppLog.d(TAG, "图标已切换到 ${icon.label}")
        return true
    }

    /**
     * @return 是否切换成功（目标已启用，且最终恰好一个入口生效）
     */
    private fun enableOnly(context: Context, target: Icon, previous: List<Icon>): Boolean {
        // ① 先启用目标。失败就退出，绝不继续禁用旧入口 ——
        //    否则会出现「目标没起来、旧入口又被关掉」= 桌面一个图标都没有
        if (!setState(context, target, PackageManager.COMPONENT_ENABLED_STATE_ENABLED)) {
            AppLog.w(TAG, "启用 ${target.aliasName} 失败，保留原入口")
            return false
        }

        // ② 再关掉其余的。DONT_KILL_APP：切桌面图标不该把用户正在用的 App 杀掉
        for (icon in Icon.entries) {
            if (icon == target) continue
            if (!setState(context, icon, PackageManager.COMPONENT_ENABLED_STATE_DISABLED)) {
                AppLog.w(TAG, "禁用 ${icon.aliasName} 失败，回滚到切换前状态")
                restore(context, previous)
                return false
            }
        }

        // ③ 以系统最终状态为准再核验一次：部分 ROM 会静默忽略设置，
        //    只看调用有没有抛异常不足以保证「恰好一个入口」
        if (!isHealthy(context) || !isEffectivelyEnabled(context, target)) {
            AppLog.w(TAG, "切换后入口状态异常，回滚")
            restore(context, previous)
            return false
        }
        return true
    }

    /** 把 alias 恢复到 [previous] 描述的状态；尽力而为，单项失败只记日志 */
    private fun restore(context: Context, previous: List<Icon>) {
        // 先启用要保留的入口（若异常态下为空则回退启用默认入口），再禁用其余，避免瞬间零入口
        val toEnable = previous.ifEmpty { listOf(Icon.ANDROID) }
        for (icon in toEnable) {
            setState(context, icon, PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
        }
        for (icon in Icon.entries) {
            if (icon !in toEnable) {
                setState(context, icon, PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
            }
        }
    }

    /** @return 系统调用是否成功（异常/被拒绝返回 false） */
    private fun setState(context: Context, icon: Icon, state: Int): Boolean {
        val pm = context.packageManager
        val cn = ComponentName(context.packageName, context.packageName + icon.aliasName)
        return runCatching {
            pm.setComponentEnabledSetting(cn, state, PackageManager.DONT_KILL_APP)
        }.onFailure {
            AppLog.w(TAG, "设置 ${icon.aliasName} 状态失败: ${it.message}")
        }.isSuccess
    }
}
