package com.bistu.allthebistu.data.log

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
 */
object DumpExporter {

    /** 要收的目录 → 说明；只列白名单，不整个 filesDir 打包（里面有 Cookie/账号） */
    private val SOURCES = listOf(
        "ExamDumps" to "教务考试接口原始报文",
        "ChaoxingDumps" to "超星页面转储",
    )

    /**
     * @return 打包到的文件；目录里一份报文都没有时返回 null（别弹个空分享）
     */
    fun share(context: Context): Boolean {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val outDir = File(context.cacheDir, "diagnostics").apply { mkdirs() }
        // 和 AppLog.share 共用目录，先清掉旧的，避免一次发出好几份历史包
        outDir.listFiles()?.filter { it.name.startsWith("api-dumps-") }?.forEach { it.delete() }
        val target = File(outDir, "api-dumps-$stamp.txt")

        var any = false
        runCatching {
            target.bufferedWriter().use { out ->
                out.appendLine("All the BISTU · 接口原始报文")
                out.appendLine("导出时间：${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}")
                out.appendLine("=".repeat(60))
                SOURCES.forEach { (dirName, title) ->
                    val dir = File(context.filesDir, dirName)
                    val files = dir.listFiles()
                        ?.filter { it.isFile }
                        ?.sortedByDescending { it.lastModified() }
                        .orEmpty()
                    if (files.isEmpty()) return@forEach
                    any = true
                    out.appendLine()
                    out.appendLine("──── $title（$dirName，${files.size} 份）────")
                    files.forEach { f ->
                        out.appendLine()
                        out.appendLine(">>> ${f.name}（${f.length()} 字节）")
                        // 单份上限 200KB：超星整页 HTML 可能很大，全塞进去会撑爆 Intent
                        val text = if (f.length() > 200_000) {
                            f.readText().take(200_000) + "\n…（已截断，完整文件在 $dirName/${f.name}）"
                        } else {
                            f.readText()
                        }
                        out.appendLine(text)
                    }
                }
            }
        }.onFailure {
            AppLog.w("DumpExporter", "打包失败: ${it.message}")
            return false
        }

        if (!any) {
            target.delete()
            Toast.makeText(context, "还没有原始报文，等接口出错后再导出", Toast.LENGTH_SHORT).show()
            return false
        }

        return runCatching {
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
            true
        }.onFailure { AppLog.w("DumpExporter", "分享失败: ${it.message}") }
            .getOrDefault(false)
    }
}
