package com.bistu.allthebistu.data.reminder

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.bistu.allthebistu.MainActivity
import com.bistu.allthebistu.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 上课提醒的通知。
 *
 * 和「系统日历同步」是两条独立的通道，不是替代关系：
 *  - 这里发的是 App 自己的通知，秒级准时、文案可控，但要求 App 被授权通知权限，
 *    并且闹钟得由我们自己的 AlarmManager 维护；
 *  - 系统日历那条走 CalendarContract，由系统日历 App 负责弹提醒，
 *    App 被杀掉也能响，代价是要多申请一个日历权限。
 *
 * 两条都开不冲突（会收到两次），所以设置页里写成「二选一或都开」，让用户自己决定。
 */
object ReminderNotifier {

    const val CHANNEL_ID = "course_reminder"

    /** 自定义日程用单独的渠道：设置页里可以把「日程提醒」单独静音，不影响上课提醒 */
    const val CHANNEL_ID_EVENT = "event_reminder"

    /** 作业截止提醒也单独一个渠道：作业和学习通绑在一起，想整体静音就静这条 */
    const val CHANNEL_ID_WORK = "work_reminder"

    private const val CHANNEL_NAME = "上课提醒"
    private const val CHANNEL_DESC = "上课前的提前提醒，时间由「我的 → 课程提醒」决定"

    /** 通知 id 用 requestCode：同一节课重排后仍然覆盖同一条，不会堆一串 */
    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID_EVENT) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID_EVENT,
                    "日程提醒",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "自定义日程开始前的提醒，提前量跟「课程提醒」一致"
                    enableVibration(true)
                    setShowBadge(true)
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                }
            )
        }
        if (manager.getNotificationChannel(CHANNEL_ID_WORK) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID_WORK,
                    "作业截止提醒",
                    // HIGH：作业容易一忘就忘到截止后，需要打断一下
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "超星作业截止前的提醒，提前 6 小时"
                    enableVibration(true)
                    setShowBadge(true)
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                }
            )
        }
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            // HIGH：要弹出横幅 + 响铃。上课提醒的价值全在「打断你一下」，
            // 用 DEFAULT 的话通知会安静地躺在通知栏里，等看到时课已经上完了
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = CHANNEL_DESC
            enableVibration(true)
            setShowBadge(true)
            // 锁屏上显示课程名，不显示具体内容之外的隐私信息（本来也没隐私）
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
    }

    /**
     * 发一条上课提醒。
     *
     * 没有通知权限时 [NotificationManagerCompat.notify] 会被系统静默丢弃
     * （不抛异常、不报错），所以这里不需要额外判断——权限没给就是收不到，
     * 界面上的开关旁会提示去授权。
     */
    fun show(context: Context, plan: ReminderPlan, advanceMinutes: Int) {
        ensureChannel(context)

        val timeText = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(plan.startAt))
        val minutesLeft = ((plan.startAt - System.currentTimeMillis()) / 60_000L)
            .coerceAtLeast(0L)
            .toInt()

        // 正文一行给全：几点上课、在哪、还有多久。
        // 老师名放在展开后的长文本里，因为一行塞不下，硬塞会被 ellipsis 切成半截
        val place = plan.room.ifBlank { "教室未知" }
        val shortText = if (minutesLeft > 0) {
            "$timeText · $place · 还有 $minutesLeft 分钟"
        } else {
            "$timeText · $place · 现在开始"
        }
        val longText = buildString {
            append("$timeText 开始")
            if (plan.room.isNotBlank()) append("，地点 $place")
            if (plan.teacher.isNotBlank()) append("，${plan.teacher}")
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_course)
            .setContentTitle(plan.courseName)
            .setContentText(shortText)
            .setSubText("第 ${plan.weekNumber} 周 · 提前 $advanceMinutes 分钟")
            .setStyle(NotificationCompat.BigTextStyle().bigText(longText))
            // 闹钟晚到（Doze / 精确闹钟被系统降级）时，标题上的时间仍然是对的
            .setWhen(plan.startAt)
            .setShowWhen(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context, notificationIdOf(plan)))
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notificationIdOf(plan), notification)
        }
    }

    /**
     * 发一条日程提醒。
     *
     * 和上课提醒的区别：没有「第几周」「教室」这些概念，正文给的是「几点开始、还有多久」，
     * 备注（如果有）放进展开后的长文本 —— 用户写备注就是为了到点能看见。
     */
    fun showEvent(
        context: Context,
        title: String,
        startAt: Long,
        advanceMinutes: Int,
        note: String,
        notificationId: Int
    ) {
        ensureChannel(context)

        val timeText = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(startAt))
        val minutesLeft = ((startAt - System.currentTimeMillis()) / 60_000L)
            .coerceAtLeast(0L)
            .toInt()
        val shortText = if (minutesLeft > 0) {
            "$timeText · 还有 $minutesLeft 分钟"
        } else {
            "$timeText · 现在开始"
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID_EVENT)
            .setSmallIcon(R.drawable.ic_notification_course)
            .setContentTitle(title.ifBlank { "日程提醒" })
            .setContentText(shortText)
            .setSubText("日程 · 提前 $advanceMinutes 分钟")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    buildString {
                        append("$timeText 开始")
                        if (note.isNotBlank()) append("：$note")
                    }
                )
            )
            .setWhen(startAt)
            .setShowWhen(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context, notificationId))
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        }
    }

    fun notificationIdOf(plan: ReminderPlan): Int = plan.requestCode

    /**
     * 发一条作业截止提醒。
     *
     * 正文要给全「哪门课、叫什么、几点交」——通知栏只看得到一行，
     * 少一样用户就得点进去确认，那就失去提醒的意义了。
     */
    fun showWork(
        context: Context,
        courseName: String,
        title: String,
        dueAt: Long,
        advanceHours: Int,
        notificationId: Int
    ) {
        ensureChannel(context)

        val dueText = SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(dueAt))
        val remainMs = (dueAt - System.currentTimeMillis()).coerceAtLeast(0L)
        val remainTitle = if (remainMs < 3_600_000L) {
            val mins = ((remainMs + 30_000L) / 60_000L).coerceAtLeast(1L)
            "作业还有 $mins 分钟截止"
        } else {
            val hours = ((remainMs + 1_800_000L) / 3_600_000L).coerceAtLeast(1L)
            "作业还有 $hours 小时截止"
        }
        val course = courseName.ifBlank { "学习通" }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID_WORK)
            .setSmallIcon(R.drawable.ic_notification_course)
            .setContentTitle(remainTitle)
            .setContentText("$course · ${title.ifBlank { "有一份作业没交" }}")
            .setSubText("$dueText 截止")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "$course · ${title.ifBlank { "有一份作业没交" }}" +
                        "\n$dueText 截止（提前 $advanceHours 小时提醒）"
                )
            )
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context, notificationId))
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        }
    }

    private fun openAppIntent(context: Context, notificationId: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            // 点通知进来不要重复建任务栈
            putExtra(EXTRA_FROM_REMINDER, true)
        }
        return PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** 通知里带的一个标记，MainActivity 目前不用，留给以后做「点进来定位到今天」 */
    const val EXTRA_FROM_REMINDER = "from_course_reminder"
}
