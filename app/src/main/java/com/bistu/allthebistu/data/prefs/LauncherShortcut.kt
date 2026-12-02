package com.bistu.allthebistu.data.prefs

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.bistu.allthebistu.MainActivity
import com.bistu.allthebistu.data.log.AppLog

/**
 * 「自定义图标」唯一的落地方式：往桌面钉一个带该图标的快捷方式。
 *
 * ## 为什么不换 alias
 * `activity-alias` 的 icon 只能是编译期资源，运行期无法替换（重启无效）。
 * 快捷方式的图标是运行期传进去的 Bitmap，这是 Android 上第三方 App
 * 让「任意图片变成桌面图标」的唯一公开能力。
 *
 * ## 代价
 * 原图标仍在，桌面上会多一个入口。这是刻意的选择：
 * 如果反过来把原 alias 关掉只留快捷方式，用户一旦误删快捷方式，App 就从桌面消失了。
 *
 * ## 重复应用
 * 固定用同一个 shortcut id，并且**已钉过只更新、不再 pin**：
 * `requestPinShortcut` 每调一次桌面上就多一个条目（Pixel 桌面实测），
 * 换三次图会攒出三个快捷方式。
 */
object LauncherShortcut {

    private const val TAG = "LauncherShortcut"

    /** 固定 id：换图只更新这一条，绝不新钉 */
    private const val SHORTCUT_ID = "custom-launcher-icon"

    private const val LABEL = "All the BISTU"

    /** 这台设备的桌面是否支持「App 请求固定快捷方式」 */
    fun isSupported(context: Context): Boolean =
        runCatching { ShortcutManagerCompat.isRequestPinShortcutSupported(context) }
            .getOrDefault(false)

    /** 桌面上是否已经有这条图标快捷方式 */
    fun isPinned(context: Context): Boolean = runCatching {
        ShortcutManagerCompat
            .getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED)
            .any { it.id == SHORTCUT_ID }
    }.getOrDefault(false)

    /**
     * 应用一张自定义图标。
     *
     * 只在**第一次**钉到桌面，之后一律走 updateShortcuts 原地换图 ——
     * `requestPinShortcut` 每调一次桌面就多一个条目（Pixel 桌面实测）。
     *
     * @param iconId 只是给日志用的图片标识
     * @return true 表示图标已交更（或首次已请求钉到桌面）
     */
    fun apply(context: Context, bitmap: Bitmap, iconId: String): Boolean {
        if (!isSupported(context)) {
            AppLog.w(TAG, "当前桌面不支持固定快捷方式")
            return false
        }
        val shortcut = build(context, bitmap)
        if (isPinned(context)) {
            return runCatching {
                ShortcutManagerCompat.updateShortcuts(context, listOf(shortcut))
                AppLog.d(TAG, "已原地更新桌面图标（$iconId）")
                true
            }.onFailure { AppLog.w(TAG, "更新快捷方式失败: ${it.message}") }.getOrDefault(false)
        }
        return runCatching {
            ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
            AppLog.d(TAG, "首次钉桌面图标（$iconId）")
            true
        }.onFailure { AppLog.w(TAG, "固定快捷方式失败: ${it.message}") }.getOrDefault(false)
    }

    private fun build(context: Context, bitmap: Bitmap): ShortcutInfoCompat {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        }
        return ShortcutInfoCompat.Builder(context, SHORTCUT_ID)
            .setShortLabel(LABEL)
            .setLongLabel(LABEL)
            // 用 adaptive 图标：系统会按桌面形状裁切，和原生图标观感一致
            .setIcon(IconCompat.createWithAdaptiveBitmap(bitmap))
            .setIntent(intent)
            .setLongLived(true)
            .build()
    }
}
