package com.bistu.allthebistu.data.chaoxing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 同步缓存（JSON 编解码）的测试。
 *
 * 缓存坏掉的表现特别隐蔽：不崩溃、不报错，只是下次打开 App 卡片空了，
 * 或者显示上一周的数字。所以「写进去再读出来还是不是同一份数据」必须能自动验证。
 */
class ChaoxingReportCodecTest {

    private fun sampleReport(): SyncReport = SyncReport(
        startedAt = 1_700_000_000_000L,
        finishedAt = 1_700_000_025_000L,
        unreadNotices = 8,
        courses = listOf(
            CourseSyncResult(
                course = ChaoxingCourse(
                    courseId = 264356359L,
                    classId = 148246853L,
                    cpi = 509967218L,
                    name = "高等数学(2)",
                    teacher = "张三"
                ),
                works = listOf(
                    ChaoxingWork(
                        courseName = "高等数学(2)",
                        title = "第三章习题",
                        status = WorkStatus.PENDING,
                        statusText = "未交",
                        remainText = "剩余90小时",
                        dueAt = 1_700_324_000_000L,
                        detailUrl = "https://mooc1.chaoxing.com/work/doHomeWorkNew?workId=1"
                    ),
                    // 没有截止时间 / 没有详情链接的那条：nullable 字段最容易在编解码里丢失
                    ChaoxingWork(
                        courseName = "高等数学(2)",
                        title = "章节测验",
                        status = WorkStatus.DONE,
                        statusText = "已完成",
                        remainText = "",
                        dueAt = null
                    )
                )
            ),
            // 一门失败的课：error 也要能往返
            CourseSyncResult(
                course = ChaoxingCourse(1L, 2L, 3L, "基础英语"),
                error = "拿不到作业令牌 workEnc"
            )
        ),
        exams = listOf(
            ChaoxingExam(
                courseName = "高等数学(2)",
                title = "期末考试",
                startAt = 1_700_400_000_000L,
                endAt = 1_700_407_200_000L,
                statusText = "未开始",
                url = "https://mooc1.chaoxing.com/exam/1"
            )
        ),
        notices = listOf(
            NoticeItem(
                id = "n1",
                title = "作业提醒",
                summary = "请交高数作业",
                sender = "王老师",
                timeText = "2026-11-28 10:30",
                publishedAt = 1_700_000_000_000L,
                unread = true,
                url = "https://notice.chaoxing.com/x/1"
            ),
            // 没有 id / url 的条目：编解码不能把它变成 null 或丢字段
            NoticeItem(title = "系统通知", unread = false)
        ),
        log = listOf("课程：22 门")
    )

    @Test
    fun `写进去再读出来还是同一份数据`() {
        val original = sampleReport()
        val restored = ChaoxingReportCodec.decode(ChaoxingReportCodec.encode(original))!!

        assertEquals(original.startedAt, restored.startedAt)
        assertEquals(original.unreadNotices, restored.unreadNotices)
        assertEquals(2, restored.courses.size)

        val first = restored.courses[0]
        assertEquals("高等数学(2)", first.course.name)
        assertEquals(2, first.works.size)
        assertEquals(WorkStatus.PENDING, first.works[0].status)
        assertEquals(1_700_324_000_000L, first.works[0].dueAt)
        assertEquals("https://mooc1.chaoxing.com/work/doHomeWorkNew?workId=1", first.works[0].detailUrl)
        // 空的可空字段不能被写成 0 或者空串混过去
        assertNull(first.works[1].dueAt)
        assertNull(first.works[1].detailUrl)

        assertEquals("拿不到作业令牌 workEnc", restored.courses[1].error)
        assertEquals(1, restored.exams.size)
        assertEquals(1_700_407_200_000L, restored.exams[0].endAt)

        // 通知条目：字段多、可空项多，最容易在编解码里悄悄丢
        assertEquals(2, restored.notices.size)
        assertEquals("n1", restored.notices[0].id)
        assertEquals("请交高数作业", restored.notices[0].summary)
        assertEquals(1_700_000_000_000L, restored.notices[0].publishedAt)
        assertTrue(restored.notices[0].unread)
        assertEquals("https://notice.chaoxing.com/x/1", restored.notices[0].url)
        assertEquals("", restored.notices[1].id)
        assertNull(restored.notices[1].url)
    }

    @Test
    fun `派生计数在缓存还原后仍然正确`() {
        val restored = ChaoxingReportCodec.decode(ChaoxingReportCodec.encode(sampleReport()))!!
        // 卡片上的两个数字就是这两个，读错等于界面说假话
        assertEquals(2, restored.workCount)
        assertEquals(1, restored.pendingCount)
        assertEquals(1, restored.failedCourses)
        assertEquals(1, restored.sortedExams.size)
    }

    @Test
    fun `通知不完整标记能往返_老缓存默认视为完整`() {
        val partial = sampleReport().copy(noticeIncomplete = true)
        val restored = ChaoxingReportCodec.decode(ChaoxingReportCodec.encode(partial))!!
        assertTrue(restored.noticeIncomplete)

        // 老缓存没有这个字段：不能因为缺字段就当失败，否则每次升级都要重新同步
        val old = ChaoxingReportCodec.decode("""{"v":1,"startedAt":5,"notices":[]}""")!!
        assertEquals(false, old.noticeIncomplete)
    }

    @Test
    fun `坏数据不崩溃，返回 null 或空报告`() {
        assertNull(ChaoxingReportCodec.decode("不是 JSON"))
        assertNull(ChaoxingReportCodec.decode(""))
        // 版本比认识的更新 → 当作没有缓存，让它重新同步而不是猜字段
        assertNull(ChaoxingReportCodec.decode("""{"v":99,"startedAt":1}"""))

        // 缺字段的老缓存要能读出来（只是内容是空的）
        val sparse = ChaoxingReportCodec.decode("""{"v":1,"startedAt":5}""")!!
        assertEquals(5L, sparse.startedAt)
        assertTrue(sparse.courses.isEmpty())
        assertNull(sparse.unreadNotices)
    }
}
