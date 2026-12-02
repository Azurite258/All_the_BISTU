package com.bistu.allthebistu.data.chaoxing

import android.content.Context
import com.bistu.allthebistu.data.log.AppLog
import java.io.File

/**
 * 上次同步结果的本地缓存。
 *
 * **为什么要它**：`SyncReport` 原来是纯内存状态（`remember { mutableStateOf(null) }`），
 * 进程一死 —— 系统回收、用户从最近任务划掉、手机重启 —— 卡片上的
 * 「作业未写 / 通知未读」立刻退回「—」，想看又得点一次、等二三十秒。
 * 缓存后启动即可先显示上次结果，再在需要时刷新。
 *
 * 存的是文件不是 SharedPreferences：一份 22 门课 × 若干作业的 JSON 有几十 KB，
 * SharedPreferences 会在启动时全量读进内存，不值当。
 */
class ChaoxingStore(context: Context) {

    private val file = File(context.applicationContext.filesDir, FILE_NAME)

    fun load(): SyncReport? = synchronized(ioLock) {
        if (!file.exists()) return null
        runCatching {
            val text = file.readText()
            ChaoxingReportCodec.decode(text).also { report ->
                if (report == null) AppLog.w(TAG, "缓存解析不出来，忽略（下次同步会覆盖）")
            }
        }.getOrElse {
            AppLog.w(TAG, "读缓存失败：${it.javaClass.simpleName}: ${it.message}")
            null
        }
    }

    fun save(report: SyncReport) = synchronized(ioLock) {
        var tmp: File? = null
        runCatching {
            val payload = ChaoxingReportCodec.encode(report)
            tmp = File.createTempFile("chaoxing_report_", ".tmp", file.parentFile)
            java.io.FileOutputStream(tmp!!).use { fos ->
                fos.write(payload.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            if (!tmp!!.renameTo(file)) {
                file.writeText(payload)
            }
        }.onFailure {
            AppLog.w(TAG, "写缓存失败：${it.javaClass.simpleName}: ${it.message}")
        }
        tmp?.let { if (it.exists()) runCatching { it.delete() } }
        Unit
    }

    fun clear() = synchronized(ioLock) {
        runCatching { file.delete() }
        Unit
    }

    private companion object {
        const val TAG = "ChaoxingStore"
        const val FILE_NAME = "chaoxing_report.json"
        val ioLock = Any()
    }
}
