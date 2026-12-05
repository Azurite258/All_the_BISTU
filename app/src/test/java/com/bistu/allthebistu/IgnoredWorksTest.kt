package com.bistu.allthebistu

import com.bistu.allthebistu.data.chaoxing.ChaoxingCourse
import com.bistu.allthebistu.data.chaoxing.ChaoxingWork
import com.bistu.allthebistu.data.chaoxing.CourseSyncResult
import com.bistu.allthebistu.data.chaoxing.SyncReport
import com.bistu.allthebistu.data.chaoxing.WorkStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「长按忽略作业」的展示层过滤。
 *
 * 这一层最容易出的错是**误删**：把没被忽略的作业一起干掉，
 * 或者忽略之后「未完成」的条数没跟着变，界面和数字对不上。
 */
class IgnoredWorksTest {

    private fun work(course: String, title: String) = ChaoxingWork(
        courseName = course,
        title = title,
        status = WorkStatus.PENDING,
        statusText = "未交",
        remainText = "剩余 1 天",
        dueAt = 1_800_000_000_000L
    )

    private fun report(vararg works: ChaoxingWork): SyncReport {
        val course = ChaoxingCourse(courseId = 1, classId = 2, cpi = 3, name = "线代")
        return SyncReport(
            startedAt = 1,
            finishedAt = 2,
            courses = listOf(CourseSyncResult(course, works.toList()))
        )
    }

    @Test
    fun `忽略键是课程名加标题且能区分同名不同课`() {
        assertEquals(work("线代", "第一章").ignoreKey, work("线代", "第一章").ignoreKey)
        assertNotEquals(work("线代", "第一章").ignoreKey, work("高数", "第一章").ignoreKey)
        assertNotEquals(work("线代", "第一章").ignoreKey, work("线代", "第二章").ignoreKey)
    }

    @Test
    fun `空忽略集合返回同一份报告 不做无谓拷贝`() {
        val r = report(work("线代", "第一章"))
        assertTrue(r.withoutIgnored(emptySet()) === r)
    }

    @Test
    fun `只过滤被忽略的那条 其它作业与课程都保留`() {
        val a = work("线代", "第一章")
        val b = work("线代", "第二章")
        val r = report(a, b)

        val kept = r.withoutIgnored(setOf(a.ignoreKey))

        assertEquals(listOf(b), kept.courses.first().works)
        assertEquals(1, kept.pendingCount)
        assertEquals(1, kept.workCount)
        // 原报告不能被就地改动：缓存与提醒还要用完整数据
        assertEquals(2, r.courses.first().works.size)
    }

    @Test
    fun `全部被忽略时课程还在 只是没有作业`() {
        val a = work("线代", "第一章")
        val kept = report(a).withoutIgnored(setOf(a.ignoreKey))

        assertEquals(1, kept.courses.size)
        assertTrue(kept.courses.first().works.isEmpty())
        assertEquals(0, kept.pendingCount)
        assertEquals(0, kept.workCount)
    }
}
