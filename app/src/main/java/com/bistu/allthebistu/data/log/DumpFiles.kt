package com.bistu.allthebistu.data.log

import android.content.Context
import java.io.File

/**
 * 原始报文目录的唯一来源：导出器按它收集，退出登录按它清理。
 *
 * 以前这两处各写各的，结果是导出加进来了、清理没跟上，
 * 换账号后仍能把上一个人的报文导出去。
 *
 * 现在只有 [DiagnosticsExport] 会读它；写入方是 `ExamDump.save()`
 * 与 `ChaoxingApi.dumpHtml()`（两者都只在 Debug 生效）。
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
