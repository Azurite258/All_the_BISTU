package com.bistu.allthebistu.data.chaoxing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 同步缓存的合并规则。
 *
 * 这些分支都不崩、不报错，只表现为「数据看起来不对」，所以必须用单测钉住：
 *  - 通知失败 / 只拿到一部分 → 不能把上次更完整的缓存冲掉
 *  - 通知成功且确实为空 → 必须显示空，不能一直挂着旧数据
 *  - 考试是另一条链路，作业同步不能把它清掉
 */
class SyncReportMergeTest {

    private fun report(
        notices: List<NoticeItem> = emptyList(),
        noticeError: String? = null,
        noticeIncomplete: Boolean = false,
        exams: List<ChaoxingExam> = emptyList(),
        unreadNotices: Int? = null
    ) = SyncReport(
        startedAt = 1,
        finishedAt = 2,
        notices = notices,
        noticeError = noticeError,
        noticeIncomplete = noticeIncomplete,
        exams = exams,
        unreadNotices = unreadNotices
    )

    private val oldNotices = (1..5).map { NoticeItem(id = "old$it", unread = true) }
    private val previous = report(notices = oldNotices, unreadNotices = 5)

    @Test
    fun `通知整体失败时保留上次缓存并说明原因`() {
        val merged = SyncReportMerge.merge(report(noticeError = "通知没拉下来"), previous)
        assertEquals(oldNotices, merged.notices)
        assertEquals(5, merged.unreadNotices)
        assertEquals("通知这次没拉到，显示上次结果", merged.noticeError)
    }

    @Test
    fun `通知只拉到一部分且更少时保留上次缓存`() {
        val fresh = report(
            notices = listOf(NoticeItem(id = "new1")),
            noticeIncomplete = true,
            unreadNotices = 0
        )
        val merged = SyncReportMerge.merge(fresh, previous)
        assertEquals(oldNotices, merged.notices)
        assertEquals(5, merged.unreadNotices)
        assertEquals("通知这次只拉到一部分，显示上次结果", merged.noticeError)
        // 不完整标记要保留下来，界面才能提示「看到的可能不是最新」
        assertTrue(merged.noticeIncomplete)
    }

    @Test
    fun `部分成功但比旧缓存多时用新结果并提示不完整`() {
        val fresh = report(
            notices = (1..8).map { NoticeItem(id = "new$it") },
            noticeIncomplete = true
        )
        val merged = SyncReportMerge.merge(fresh, previous)
        assertEquals(8, merged.notices.size)
        assertEquals("通知这次只拉到一部分", merged.noticeError)
    }

    @Test
    fun `确实没有通知时必须清空而不是保留旧数据`() {
        val merged = SyncReportMerge.merge(report(unreadNotices = 0), previous)
        assertTrue(merged.notices.isEmpty())
        assertEquals(0, merged.unreadNotices)
        assertNull(merged.noticeError)
    }

    @Test
    fun `作业同步不会清掉单独拉取的考试`() {
        val oldExam = ChaoxingExam(courseName = "高数", title = "期末")
        val merged = SyncReportMerge.merge(
            report(),
            report(exams = listOf(oldExam), noticeError = "上次的通知错误")
        )
        assertEquals(listOf(oldExam), merged.exams)
        assertNull("上次的考试错误不该一直挂着", merged.examError)
    }

    @Test
    fun `首次同步没有缓存时直接使用本次结果`() {
        val fresh = report(notices = listOf(NoticeItem(id = "n1")))
        assertEquals(fresh, SyncReportMerge.merge(fresh, null))
    }
}
