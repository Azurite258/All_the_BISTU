package com.bistu.allthebistu.data.chaoxing

/**
 * 一次作业同步（[fresh]）与上次缓存（[previous]）的合并规则。
 *
 * 抽成纯函数只为一个原因：这里的判断错一次，用户就会看到
 * 「通知从 20 条变 3 条」或者「明明没通知却一直显示旧数据」，而且不崩、不报错。
 * 放在界面层只能靠人眼复核，放这里可以单测。
 *
 * 考试和通知都是独立于作业单独拉的，所以不能被这次同步的空值冲掉；
 * 但「确实没有」和「没拉到」必须分开。
 */
object SyncReportMerge {

    fun merge(fresh: SyncReport, previous: SyncReport?): SyncReport {
        val previousExams = previous?.exams.orEmpty()
        val previousNotices = previous?.notices.orEmpty()

        // 通知失败：本次一条都没拿到；通知不完整：拿到前几页，但不是完整快照
        val noticeFailed = fresh.noticeError != null
        val noticePartial = fresh.noticeIncomplete
        // 不完整且比旧缓存还少时保留旧的，避免「原来 20 条变 3 条」；
        // 空列表 + 无错误 = 真没通知，必须显示空，不能保留旧数据
        val keepPreviousNotices = previousNotices.isNotEmpty() &&
            (noticeFailed || (noticePartial && fresh.notices.size < previousNotices.size))

        return fresh.copy(
            exams = if (fresh.exams.isEmpty()) previousExams else fresh.exams,
            examError = if (fresh.exams.isEmpty()) previous?.examError else fresh.examError,
            notices = if (keepPreviousNotices) previousNotices else fresh.notices,
            unreadNotices = if (keepPreviousNotices) previous?.unreadNotices else fresh.unreadNotices,
            noticeError = when {
                keepPreviousNotices && noticeFailed -> "通知这次没拉到，显示上次结果"
                keepPreviousNotices -> "通知这次只拉到一部分，显示上次结果"
                noticePartial -> "通知这次只拉到一部分"
                else -> fresh.noticeError
            },
        )
    }
}
