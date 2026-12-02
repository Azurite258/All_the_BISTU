package com.bistu.allthebistu.data.prefs

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.bistu.allthebistu.data.log.AppLog
import java.io.File
import java.util.UUID

/**
 * 自定义桌面图标的图片仓库。
 *
 * ## 为什么不是「换 alias 的图标」
 * `activity-alias` 的 icon 是编进 APK 的资源，运行期改不了（重启 App 也不行，
 * 读的还是同一份 APK）。所以用户自选的图片只能以**桌面快捷方式**的形式出现，
 * 见 [LauncherShortcut]；本类只负责「存图 + 记顺序」。
 *
 * ## 保存策略
 * 最多 [MAX_ITEMS] 张 = 当前在用的 1 张 + 之前用过的 2 张，超出丢最旧的。
 * 图片按 [MASTER_SIZE] 的正方形存 PNG（压过一次，既够图标用也不至于占几百 KB）。
 */
class CustomIconStore(context: Context) {

    private val app = context.applicationContext
    private val dir = File(app.filesDir, DIR_NAME)
    private val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    data class Item(val id: String, val file: File, val addedAt: Long)

    /** 新的在前（最近添加/使用过的靠前） */
    fun list(): List<Item> = readOrder().mapNotNull { id ->
        fileOf(id)?.let { Item(id, it, it.lastModified()) }
    }

    fun currentId(): String? =
        prefs.getString(KEY_CURRENT, null)?.takeIf { fileOf(it) != null }

    /**
     * 把用户选中的图片导进来，成为新的「当前使用」。
     *
     * @return 导入结果；读不出图（损坏 / 不是图片）时返回 null
     */
    fun add(uri: Uri): Item? {
        val source = runCatching {
            decodeCropped(uri, MASTER_SIZE)
        }.onFailure {
            AppLog.w(TAG, "解码所选图片失败: ${it.message}")
        }.getOrNull() ?: return null

        if (!dir.exists() && !dir.mkdirs()) {
            AppLog.w(TAG, "自定义图标目录建不出来")
            return null
        }

        val id = UUID.randomUUID().toString().replace("-", "").take(12)
        val target = File(dir, "$id.png")
        val tmp = File(dir, "$id.tmp")
        val ok = runCatching {
            java.io.FileOutputStream(tmp).use { out ->
                source.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.flush()
            }
            tmp.renameTo(target)
        }.onFailure { AppLog.w(TAG, "写自定义图标失败: ${it.message}") }.getOrDefault(false)

        source.recycle()
        if (!ok) {
            runCatching { tmp.delete() }
            return null
        }

        // 新图排最前，超出上限的连文件一起删
        val order = (listOf(id) + readOrder().filter { it != id }).distinct()
        val kept = order.take(MAX_ITEMS)
        order.drop(MAX_ITEMS).forEach { stale ->
            runCatching { fileOf(stale)?.delete() }
        }
        writeOrder(kept)
        prefs.edit().putString(KEY_CURRENT, id).apply()
        AppLog.d(TAG, "自定义图标已导入 $id（保留 ${kept.size} 张）")
        return Item(id, target, target.lastModified())
    }

    /** 标记为「当前在用」（不改变排序） */
    fun markUsed(id: String) {
        if (fileOf(id) == null) return
        prefs.edit().putString(KEY_CURRENT, id).apply()
    }

    fun remove(id: String) {
        runCatching { fileOf(id)?.delete() }
        val kept = readOrder().filter { it != id }
        writeOrder(kept)
        if (prefs.getString(KEY_CURRENT, null) == id) {
            prefs.edit().putString(KEY_CURRENT, kept.firstOrNull()).apply()
        }
    }

    fun clear() {
        runCatching { dir.listFiles()?.forEach { it.delete() } }
        prefs.edit().clear().apply()
    }

    /** 读一张图给快捷方式用（[maxSize] 是长边上限，快捷方式 192~288 足够） */
    fun loadBitmap(item: Item, maxSize: Int = 288): Bitmap? =
        runCatching { decodeCropped(item.file, maxSize) }
            .onFailure { AppLog.w(TAG, "读自定义图标失败: ${it.message}") }
            .getOrNull()

    // ────────────────────────────── 内部 ──────────────────────────────

    private fun fileOf(id: String): File? =
        File(dir, "$id.png").takeIf { it.isFile && it.length() > 0 }

    private fun readOrder(): List<String> =
        prefs.getString(KEY_ORDER, "").orEmpty()
            .split('|')
            .filter { it.isNotBlank() }

    private fun writeOrder(ids: List<String>) {
        prefs.edit().putString(KEY_ORDER, ids.joinToString("|")).apply()
    }

    /** 解码 + 居中裁成正方形 + 缩放到 [size] */
    private fun decodeCropped(source: Any, size: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        when (source) {
            is File -> BitmapFactory.decodeFile(source.path, bounds)
            is Uri -> app.contentResolver.openInputStream(source)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= size) sample *= 2

        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val raw = when (source) {
            is File -> BitmapFactory.decodeFile(source.path, opts)
            is Uri -> app.contentResolver.openInputStream(source)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
            else -> null
        } ?: return null
        return cropSquare(raw, size)
    }

    companion object {
        private const val TAG = "CustomIconStore"
        private const val DIR_NAME = "custom_icons"
        private const val PREFS_NAME = "custom_icons"
        private const val KEY_ORDER = "order"
        private const val KEY_CURRENT = "current"

        /** 当前 1 张 + 之前 2 张 */
        const val MAX_ITEMS = 3

        /** 主图边长：够 108dp 图标在 xxxhdpi 上用，又不至于太大 */
        const val MASTER_SIZE = 432

        /**
         * 给界面读缩略图用（纯 File，不需要 Context）。
         * 设置页在 IO 线程调它，解 128px 的小图。
         */
        fun decodeSquareFile(file: File, size: Int): Bitmap? = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= size) sample *= 2
            val raw = BitmapFactory.decodeFile(
                file.path,
                BitmapFactory.Options().apply { inSampleSize = sample }
            ) ?: return null
            cropSquare(raw, size)
        }.getOrNull()

        /** 居中裁成正方形再缩放到 [size]；返回的位图归调用方，原图会被回收 */
        private fun cropSquare(raw: Bitmap, size: Int): Bitmap {
            val side = minOf(raw.width, raw.height)
            val square = Bitmap.createBitmap(
                raw,
                (raw.width - side) / 2,
                (raw.height - side) / 2,
                side,
                side
            )
            val scaled = if (side == size) square else Bitmap.createScaledBitmap(square, size, size, true)
            if (square !== raw) raw.recycle()
            if (scaled !== square) square.recycle()
            return scaled
        }
    }
}
