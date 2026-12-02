package com.bistu.allthebistu.data.log

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 把「联调原始报文」打包分享出去。
 *
 * 为什么单独做而不是塞进诊断日志：教务考试、超星作业/考试接口都是**逆向**的，
 * 字段全靠猜。出问题时最值钱的是服务端那一手原文（JSON/HTML），
 * 而滚动日志里只有我们记的摘要。用户连不上电脑时，点一下这里把原文发出来，
 * 我照着改字段名就行，不用重新抓包。
 *
 * 只碰 filesDir 下几个明确的私有子目录，打包到 cacheDir/diagnostics
 * （FileProvider 只开放了这一处，见 res/xml/file_paths.xml）。
 *
 * 打包在单线程后台执行：目录扫描、读取、写文件都不该占主线程；
 * 完成后回主线程弹分享面板。
 */
object DumpExporter {

    private const val TAG = "DumpExporter"

    /** 单份文件最多导出多少**字节**（不是字符：一个汉字占 3 字节） */
    private const val MAX_FILE_BYTES = 200_000

    /** 整个压缩包最多多少字节，防止积累很多份时把内存和分享文件撑大 */
    private const val MAX_TOTAL_BYTES = 2_000_000

    /** 一次最多打包多少份，避免目录异常时遍历过久 */
    private const val MAX_FILES = 20

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "dump-export").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())

    /**
     * 触发一次导出。
     *
     * 打包改到后台线程后，这里返回的是「是否已开始导出」，不再代表分享面板已弹出；
     * 现有调用方都不使用返回值，接口保持不变。
     */
    fun share(context: Context): Boolean {
        val app = context.applicationContext
        return runCatching {
            worker.execute { packageAndShare(app) }
            true
        }.onFailure { AppLog.w(TAG, "导出任务启动失败: ${it.message}") }
            .getOrDefault(false)
    }

    private fun packageAndShare(context: Context) {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val outDir = File(context.cacheDir, "diagnostics").apply { mkdirs() }
        // 和 AppLog.share 共用目录，先清掉旧的，避免一次发出好几份历史包
        outDir.listFiles()?.filter { it.name.startsWith("api-dumps-") }?.forEach { it.delete() }
        val target = File(outDir, "api-dumps-$stamp.txt")

        var any = false
        var total = 0
        var written = 0
        var hitLimit = false

        try {
            target.bufferedWriter().use { out ->
                out.appendLine("All the BISTU · 接口原始报文")
                out.appendLine("导出时间：${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}")
                out.appendLine("=".repeat(60))
                outer@ for ((dirName, title) in DumpFiles.SOURCES) {
                    val dir = File(context.filesDir, dirName)
                    val files = dir.listFiles()
                        ?.filter { it.isFile }
                        ?.sortedByDescending { it.lastModified() }
                        .orEmpty()
                    if (files.isEmpty()) continue
                    any = true
                    out.appendLine()
                    out.appendLine("──── $title（$dirName，${files.size} 份）────")
                    for (f in files) {
                        if (written >= MAX_FILES || total >= MAX_TOTAL_BYTES) {
                            hitLimit = true
                            break@outer
                        }
                        val budget = minOf(MAX_FILE_BYTES.toLong(), (MAX_TOTAL_BYTES - total).toLong()).toInt()
                        if (budget <= 0) {
                            hitLimit = true
                            break@outer
                        }
                        val result = runCatching { BoundedTextReader.read(f, budget) }.getOrNull()
                        if (result == null) {
                            out.appendLine()
                            out.appendLine(">>> ${f.name}（读取失败，文件可能已被清理）")
                            continue
                        }
                        out.appendLine()
                        out.appendLine(">>> ${f.name}（${f.length()} 字节）")
                        out.appendLine(result.text)
                        if (result.truncated) {
                            out.appendLine("…（已截断，完整文件在 $dirName/${f.name}）")
                        }
                        total += result.bytesRead
                        written++
                    }
                }
                if (hitLimit) {
                    out.appendLine()
                    out.appendLine("…（已达到单次导出上限：$MAX_FILES 份 / ${MAX_TOTAL_BYTES / 1000}KB，其余未包含）")
                }
            }
        } catch (t: Throwable) {
            AppLog.w(TAG, "打包失败: ${t.message}")
            target.delete()
            toastOnMain(context, "报文打包失败，稍后再试")
            return
        }

        if (!any) {
            target.delete()
            toastOnMain(context, "还没有原始报文，等接口出错后再导出")
            return
        }

        main.post { startShare(context, target) }
    }

    private fun startShare(context: Context, target: File) {
        runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                target
            )
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "All the BISTU 接口原始报文")
                clipData = android.content.ClipData.newRawUri("dumps", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(
                Intent.createChooser(send, "导出接口原始报文")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            AppLog.w(TAG, "分享失败: ${it.message}")
            toastOnMain(context, "分享面板打不开，请稍后再试")
        }
    }

    private fun toastOnMain(context: Context, text: String) {
        main.post { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }
    }
}

/**
 * 原始报文目录的唯一来源：导出器按它收集，退出登录按它清理。
 *
 * 以前这两处各写各的，结果是导出加进来了、清理没跟上，
 * 换账号后仍能把上一个人的报文导出去。
 */
object DumpFiles {

    val SOURCES = listOf(
        "ExamDumps" to "教务考试接口原始报文",
        "ChaoxingDumps" to "超星页面转储",
    )

    fun dirs(context: Context): List<File> =
        SOURCES.map { File(context.filesDir, it.first) }

    /** 删除全部转储目录（退出登录时调用） */
    fun clear(context: Context) {
        dirs(context).forEach { dir ->
            runCatching { if (dir.exists()) dir.deleteRecursively() }
                .onFailure { AppLog.w("DumpFiles", "清理 ${dir.name} 失败: ${it.message}") }
        }
    }
}
