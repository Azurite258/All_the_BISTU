package com.bistu.allthebistu.data.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.bistu.allthebistu.data.log.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 闹钟响了。
 *
 * 这里只做两件事：发通知、把下一批闹钟排上。
 * 第二件事其实是整个滚动窗口机制的核心 —— 忘了它，一周之后就再也不会有提醒，
 * 而且完全没有任何报错，属于「静默失效」里最难查的一类。
 */
class ReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        // 日程提醒和上课提醒共用一个 Receiver，靠 action 分流：
        // 两个功能的通知逻辑太像了，再写一个 Receiver 只会多一份要维护的 goAsync
        if (intent.action == EventReminderScheduler.ACTION_EVENT_REMINDER) {
            onEventAlarm(context, intent)
            return
        }
        // 作业截止提醒：第三条线，数据源是超星同步缓存
        if (intent.action == WorkReminderScheduler.ACTION_WORK_REMINDER) {
            onWorkAlarm(context, intent)
            return
        }
        if (intent.action != CourseReminderScheduler.ACTION_COURSE_REMINDER) return

        val plan = intent.toPlan() ?: run {
            AppLog.w(TAG, "闹钟广播缺少课程信息，忽略")
            return
        }
        val advance = intent.getIntExtra(
            CourseReminderScheduler.EXTRA_ADVANCE,
            ReminderPlanner.DEFAULT_ADVANCE
        )

        ReminderNotifier.show(context, plan, advance)
        AppLog.i(TAG, "提醒触发：${plan.courseName} @ ${plan.room}")

        // 广播接收器默认活不到协程跑完，必须 goAsync 把生命周期拖住（上限 10 秒，
        // 读一次 Room + 排十几个闹钟远远够用）
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                CourseReminderScheduler.reschedule(app)
            } catch (t: Throwable) {
                AppLog.w(TAG, "响铃后重排失败: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                pending.finish()
            }
        }
    }

    /**
     * 日程闹钟：发通知，然后把未来两周的日程重排一遍。
     *
     * 重排同样不能省：日程是滚动窗口排的，响过一次之后要补上后面的重复场次。
     */
    private fun onEventAlarm(context: Context, intent: Intent) {
        val title = intent.getStringExtra(EventReminderScheduler.EXTRA_TITLE).orEmpty()
        val start = intent.getLongExtra(EventReminderScheduler.EXTRA_START, 0L)
        if (start <= 0L) {
            AppLog.w(TAG, "日程闹钟缺少时间，忽略")
            return
        }
        val advance = intent.getIntExtra(
            EventReminderScheduler.EXTRA_ADVANCE,
            ReminderPlanner.DEFAULT_ADVANCE
        )
        ReminderNotifier.showEvent(
            context = context,
            title = title,
            startAt = start,
            advanceMinutes = advance,
            note = intent.getStringExtra(EventReminderScheduler.EXTRA_NOTE).orEmpty(),
            // 通知 id 结合标题与开始时刻，避免同一分钟开始的两条日程互相覆盖
            notificationId = 2_000_000 + (("$title@$start").hashCode() and 0x001F_FFFF)
        )
        AppLog.i(TAG, "日程提醒触发：$title")

        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                kotlinx.coroutines.withTimeout(8_000L) {
                    EventReminderScheduler.reschedule(app)
                }
            } catch (t: Throwable) {
                AppLog.w(TAG, "日程响铃后重排失败: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                pending.finish()
            }
        }
    }

    /**
     * 作业截止闹钟：发通知，然后把作业提醒重排一遍。
     *
     * 重排不是走过场：这条作业可能已经被交了，也可能同步到了新的作业；
     * 重排会按最新缓存重新算，已交的自然就不排了。
     */
    private fun onWorkAlarm(context: Context, intent: Intent) {
        val course = intent.getStringExtra(WorkReminderScheduler.EXTRA_COURSE).orEmpty()
        val title = intent.getStringExtra(WorkReminderScheduler.EXTRA_TITLE).orEmpty()
        val due = intent.getLongExtra(WorkReminderScheduler.EXTRA_DUE, 0L)
        if (due <= 0L) {
            AppLog.w(TAG, "作业闹钟缺少截止时间，忽略")
            return
        }
        val advance = intent.getIntExtra(
            WorkReminderScheduler.EXTRA_ADVANCE_HOURS,
            WorkReminderScheduler.ADVANCE_HOURS
        )
        ReminderNotifier.showWork(
            context = context,
            courseName = course,
            title = title,
            dueAt = due,
            advanceHours = advance,
            // 课程+标题+截止时刻：同一份作业重排后仍覆盖同一条通知，不会堆一串
            notificationId = (course + title + due).hashCode()
        )
        AppLog.i(TAG, "作业提醒触发：$course · $title")

        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                WorkReminderScheduler.reschedule(app)
            } catch (t: Throwable) {
                AppLog.w(TAG, "作业响铃后重排失败: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                pending.finish()
            }
        }
    }

    private fun Intent.toPlan(): ReminderPlan? {        val name = getStringExtra(CourseReminderScheduler.EXTRA_NAME) ?: return null
        val start = getLongExtra(CourseReminderScheduler.EXTRA_START, 0L)
        if (start <= 0L) return null

        return ReminderPlan(
            courseName = name,
            room = getStringExtra(CourseReminderScheduler.EXTRA_ROOM).orEmpty(),
            teacher = getStringExtra(CourseReminderScheduler.EXTRA_TEACHER).orEmpty(),
            weekNumber = getIntExtra(CourseReminderScheduler.EXTRA_WEEK, 0),
            startAt = start,
            endAt = getLongExtra(CourseReminderScheduler.EXTRA_END, start),
            triggerAt = getLongExtra(CourseReminderScheduler.EXTRA_TRIGGER, start),
            courseKey = getStringExtra(CourseReminderScheduler.EXTRA_KEY).orEmpty()
        )
    }

    private companion object {
        const val TAG = "ReminderReceiver"
    }
}
