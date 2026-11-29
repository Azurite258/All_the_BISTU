package com.bistu.allthebistu.data.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.bistu.allthebistu.data.chaoxing.ChaoxingStore
import com.bistu.allthebistu.data.chaoxing.ChaoxingWork
import com.bistu.allthebistu.data.log.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 作业截止提醒。
 *
 * 和课程提醒、日程提醒是**第三条独立管线**：`requestCode` 起点不同，互不覆盖；
 * 数据源也不同 —— 这里读的是超星同步缓存（[ChaoxingStore]），不是课表也不是日程。
 *
 * 规则很简单：**截止前 [ADVANCE_HOURS] 小时提醒一次**，只排未来 [WINDOW_DAYS] 天内、
 * 而且还没过截止的作业。已经进入提醒窗口（比如 6 小时后就要交）的不补提醒 ——
 * 同步时立刻弹一条「还剩 5 小时」，用户正在看作业列表，纯属打扰。
 */
object WorkReminderScheduler {

    const val ACTION_WORK_REMINDER = "com.bistu.allthebistu.action.WORK_REMINDER"

    const val EXTRA_COURSE = "extra_work_course"
    const val EXTRA_TITLE = "extra_work_title"
    const val EXTRA_DUE = "extra_work_due"
    const val EXTRA_ADVANCE_HOURS = "extra_work_advance_hours"

    /**
     * 提前量：6 小时。
     *
     * 作业不像上课，提前 15 分钟才提醒等于没提醒（人已经在床上）；
     * 也不能提前一天 —— 那样每一条都变成「昨天就提醒过」，很快被无视。
     * 6 小时正好覆盖「下午交的作业中午能看见、晚上交的作业睡前能看见」。
     */
    const val ADVANCE_HOURS = 6

    private const val TAG = "WorkReminder"

    /** 只排未来 30 天：超星作业一般不会挂更远，排太多也会被系统清理 */
    private const val WINDOW_DAYS = 30

    /** requestCode 起点，避开课程（小数字）和日程（2_000_000） */
    private const val CODE_BASE = 4_000_000

    private const val PREFS = "work_reminder_alarms"
    private const val KEY_CODES = "codes"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    fun rescheduleAsync(context: Context) {
        val app = context.applicationContext
        scope.launch {
            runCatching { reschedule(app) }
                .onFailure { AppLog.w(TAG, "重排失败: ${it.javaClass.simpleName}: ${it.message}") }
        }
    }

    /**
     * 按缓存里的待交作业重排全部闹钟。幂等（先撤销自己那批，再重排）。
     *
     * 同步成功后要调一次（作业列表变了），开机后也要调一次（闹钟不跨重启存活）。
     */
    suspend fun reschedule(context: Context) = mutex.withLock {
        val app = context.applicationContext
        val alarmManager = app.getSystemService(AlarmManager::class.java)
        if (alarmManager == null) {
            AppLog.w(TAG, "取不到 AlarmManager，跳过")
            return@withLock
        }

        // ① 撤销上一批
        cancelAllLocked(app, alarmManager)

        // ② 数据源是同步缓存：没同步过就没有作业，不用提醒
        val report = ChaoxingStore(app).load()
        val pending = report?.pendingWorks.orEmpty()
        if (pending.isEmpty()) return@withLock

        val now = System.currentTimeMillis()
        val windowEnd = now + WINDOW_DAYS * 86_400_000L
        val advanceMs = ADVANCE_HOURS * 3_600_000L
        val exact = canScheduleExact(alarmManager)

        val codes = ArrayList<Int>()
        pending.forEach { work ->
            val due = work.dueAt ?: return@forEach      // 不知道截止时间就没法提醒
            if (due <= now || due > windowEnd) return@forEach
            val triggerAt = due - advanceMs
            // 已经在窗口内（快到点了才同步到）→ 不补提醒，免得一同步就弹一堆
            if (triggerAt <= now) return@forEach

            val code = CODE_BASE + codes.size
            val pi = pendingIntentFor(app, code, work, due)
            if (exact) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
            }
            codes += code
        }
        saveCodes(app, codes)
        if (codes.isNotEmpty()) AppLog.i(TAG, "已排 ${codes.size} 个作业提醒（精确=$exact）")
    }

    /** 退出登录 / 清空缓存时撤销 */
    fun cancelAll(context: Context) {
        val app = context.applicationContext
        val alarmManager = app.getSystemService(AlarmManager::class.java) ?: return
        cancelAllLocked(app, alarmManager)
    }

    private fun cancelAllLocked(context: Context, alarmManager: AlarmManager) {
        loadCodes(context).forEach { code ->
            pendingIntentOf(context, code, create = false)?.let {
                alarmManager.cancel(it)
                it.cancel()
            }
        }
        saveCodes(context, emptyList())
    }

    private fun canScheduleExact(alarmManager: AlarmManager): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { alarmManager.canScheduleExactAlarms() }.getOrDefault(false)
        } else {
            true
        }

    private fun pendingIntentOf(context: Context, code: Int, create: Boolean): PendingIntent? {
        val flags = if (create) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        }
        return PendingIntent.getBroadcast(context, code, baseIntent(context), flags)
    }

    private fun pendingIntentFor(
        context: Context,
        code: Int,
        work: ChaoxingWork,
        dueAt: Long
    ): PendingIntent {
        val intent = baseIntent(context).apply {
            putExtra(EXTRA_COURSE, work.courseName)
            putExtra(EXTRA_TITLE, work.title)
            putExtra(EXTRA_DUE, dueAt)
            putExtra(EXTRA_ADVANCE_HOURS, ADVANCE_HOURS)
        }
        return PendingIntent.getBroadcast(
            context,
            code,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun baseIntent(context: Context): Intent =
        Intent(context, ReminderReceiver::class.java).setAction(ACTION_WORK_REMINDER)

    private fun loadCodes(context: Context): List<Int> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CODES, "")
            .orEmpty()
            .split(',')
            .mapNotNull { it.trim().toIntOrNull() }

    private fun saveCodes(context: Context, codes: List<Int>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CODES, codes.joinToString(","))
            .apply()
    }
}
