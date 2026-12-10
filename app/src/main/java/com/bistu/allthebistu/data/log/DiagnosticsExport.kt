package com.bistu.allthebistu.data.log

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.content.FileProvider
import com.bistu.allthebistu.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 诊断信息的唯一导出入口。
 *
 * 以前是**两个**入口：「诊断日志」（滚动日志 + 课表原始 JSON）和「接口原始报文」
 * （教务考试 JSON + 超星页面 HTML）。两者 trailing 文案一模一样，用户不知道该点哪个，
 * 实际报障时通常两个都点、发两个文件过来；更要紧的是保护不对称 —— 报文有确认框，
 * 日志里那份课表原文却是点一下就分享出去。
 *
 * 现在合成一条链路：**一次打包、统一匿名化、一次分享**。
 *
 * - 内容：滚动日志 → 日志目录里的附加 dump → （仅 Debug）接口原始报文。
 * - 匿名化：整个 payload 过一遍 [Anonymizer]，学号/姓名/手机号/证件/Cookie/令牌全部隐藏，
 *   字段名、课程名、考场、时间、错误码保留（否则没法排障）。
 * - Release：不收集报文（那三处转储本身也不落盘），只有日志，仍然脱敏后导出。
 *
 * 打包在单线程后台执行；写盘走 cacheDir/diagnostics（FileProvider 只开放这一处）。
 */
object DiagnosticsExport {

    private const val TAG = "DiagnosticsExport"

    /** 导出文件名前缀；同目录下旧的会被先删掉，避免一次发出好几份历史包 */
    private const val FILE_PREFIX = "all-the-bistu-diag-"

    /** 合并前两个入口留下的文件名前缀，一并清掉 */
    private val LEGACY_PREFIXES = listOf("api-dumps-", "all-the-bistu-log-")

    /** 单个附加文件最多读多少**字节**（不是字符：一个汉字占 3 字节） */
    private const val MAX_FILE_BYTES = 200_000

    /** 整份导出最多多少字节，防止积累很多份时把内存和分享文件撑大 */
    private const val MAX_TOTAL_BYTES = 3_000_000

    /** 一次最多打包多少份附加文件 */
    private const val MAX_EXTRA_FILES = 20

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "diag-export").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())

    /** 触发一次导出。返回的是「是否已开始打包」，不代表分享面板已弹出。 */
    fun share(context: Context): Boolean {
        val app = context.applicationContext
        return runCatching {
            worker.execute { packageAndShare(app) }
            true
        }.onFailure { AppLog.w(TAG, "导出任务启动失败: ${it.message}") }
            .getOrDefault(false)
    }

    private fun packageAndShare(context: Context) {
        AppLog.flush()
        val logDir = AppLog.logDir()
        if (logDir == null) {
            toastOnMain(context, "日志还没就绪，稍后再试")
            return
        }

        val budget = Budget(MAX_TOTAL_BYTES)
        val body = StringBuilder()
        var extraFiles = 0

        // ① 滚动日志：先老的、后新的，顺时间线读
        for (name in listOf("app.log.1", "app.log")) {
            val f = File(logDir, name)
            if (!f.exists()) continue
            body.appendSection("运行日志 · $name", f, budget)
        }

        // ② 日志目录里的附加 dump（课表原始 JSON、学期周历等）
        logDir.listFiles()
            ?.filter { it.isFile && it.extension == "txt" && !it.name.startsWith("app.log") }
            ?.sortedBy { it.name }
            ?.forEach { f ->
                if (extraFiles >= MAX_EXTRA_FILES) return@forEach
                if (budget.exhausted()) return@forEach
                body.appendSection("附加数据 · ${f.name}", f, budget)
                extraFiles++
            }

        // ③ 接口原始报文：只有 Debug 才有，Release 里既不生成也不打包
        var dumpFiles = 0
        if (BuildConfig.DEBUG) {
            outer@ for ((dirName, title) in DumpFiles.SOURCES) {
                val dir = File(context.filesDir, dirName)
                val files = dir.listFiles()
                    ?.filter { it.isFile }
                    ?.sortedByDescending { it.lastModified() }
                    .orEmpty()
                if (files.isEmpty()) continue
                body.appendLine()
                body.appendLine("──── $title（$dirName，${files.size} 份）────")
                for (f in files) {
                    if (dumpFiles >= MAX_EXTRA_FILES || budget.exhausted()) break@outer
                    body.appendSection(">>> ${f.name}", f, budget)
                    dumpFiles++
                }
            }
        }

        val raw = buildString {
            appendLine("All the BISTU · 诊断信息")
            appendLine("版本：${versionName(context)}（${if (BuildConfig.DEBUG) "debug" else "release"}）")
            appendLine("设备：${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("导出时间：${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}")
            appendLine("接口原文：${if (BuildConfig.DEBUG) "已包含 $dumpFiles 份" else "未包含（release 不生成）"}")
            appendLine("脱敏：学号 / 姓名 / 手机号 / 证件 / 邮箱 / Cookie / 令牌已替换为 <已隐藏>")
            appendLine("      字段名、课程名、考场、时间、错误码均保留，便于定位问题")
            appendLine("=".repeat(60))
            append(body)
            if (budget.truncated) {
                appendLine()
                appendLine("…（已达到单次导出上限 ${MAX_TOTAL_BYTES / 1000}KB，其余内容未包含）")
            }
        }

        val (clean, hits) = Anonymizer.anonymizeWithStats(raw)

        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val outDir = File(context.cacheDir, "diagnostics").apply { mkdirs() }
        // 清掉旧的：本入口的历史包，以及合并前那两个入口留下的包
        outDir.listFiles()
            ?.filter { it.name.startsWith(FILE_PREFIX) || it.name.startsWith(LEGACY_PREFIXES[0]) || it.name.startsWith(LEGACY_PREFIXES[1]) }
            ?.forEach { it.delete() }
        val target = File(outDir, "$FILE_PREFIX$stamp.txt")

        val ok = runCatching { target.writeText(clean) }.isSuccess
        if (!ok) {
            target.delete()
            toastOnMain(context, "打包失败，稍后再试")
            return
        }
        AppLog.d(TAG, "诊断信息已导出：${clean.length} 字符，脱敏 $hits 处")
        main.post { startShare(context, target) }
    }

    private fun StringBuilder.appendSection(title: String, file: File, budget: Budget) {
        val allowed = minOf(MAX_FILE_BYTES, budget.remaining())
        if (allowed <= 0) {
            budget.markTruncated()
            return
        }
        val result = runCatching { BoundedTextReader.read(file, allowed) }.getOrNull()
        appendLine()
        appendLine("──── $title（${file.length()} 字节）────")
        if (result == null) {
            appendLine("（读取失败，文件可能已被清理）")
            return
        }
        append(result.text)
        budget.spend(result.bytesRead)
        if (result.truncated || result.bytesRead >= allowed) {
            appendLine()
            appendLine("…（已按 ${allowed / 1000}KB 截断）")
            budget.markTruncated()
        }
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
                putExtra(Intent.EXTRA_SUBJECT, "All the BISTU 诊断信息")
                clipData = ClipData.newRawUri("diagnostics", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(
                Intent.createChooser(send, "导出诊断信息")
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

    private fun versionName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
    }.getOrDefault("?")

    /** 字节预算：超了就停，并在文末说明「还有没装下的」 */
    private class Budget(private var remaining: Int) {
        var truncated = false
            private set

        fun remaining(): Int = remaining.coerceAtLeast(0)
        fun exhausted(): Boolean = remaining <= 0
        fun spend(n: Int) { remaining -= n }
        fun markTruncated() { truncated = true }
    }
}
