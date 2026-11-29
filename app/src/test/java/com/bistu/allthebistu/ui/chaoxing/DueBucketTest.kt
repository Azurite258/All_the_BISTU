package com.bistu.allthebistu.ui.chaoxing

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 作业按截止时间分组的测试。
 *
 * 这个分组看着简单，但它是「今天要交什么」的第一印象：
 * 分错一档（比如把今晚 23:50 截止的丢进「本周内」），用户就会以为还有几天。
 * 所以用日历日相差而不是毫秒相差，并且把它钉在测试里。
 */
class DueBucketTest {

    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int): Long =
        LocalDateTime.of(y, m, d, h, min).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private val now = at(2026, 11, 27, 10, 0)

    @Test
    fun `当晚很晚截止的仍然算今天`() {
        assertEquals(DueBucket.TODAY, bucketOf(at(2026, 11, 27, 23, 59), now))
    }

    @Test
    fun `明天的是明天不算今天`() {
        assertEquals(DueBucket.TOMORROW, bucketOf(at(2026, 11, 28, 0, 5), now))
    }

    @Test
    fun `一周内落到本周内`() {
        assertEquals(DueBucket.WEEK, bucketOf(at(2026, 12, 1, 8, 0), now))
        assertEquals(DueBucket.WEEK, bucketOf(at(2026, 12, 4, 8, 0), now))
    }

    @Test
    fun `再远的就是更晚`() {
        assertEquals(DueBucket.LATER, bucketOf(at(2026, 12, 20, 8, 0), now))
    }

    @Test
    fun `已经过掉的是已过截止`() {
        assertEquals(DueBucket.OVERDUE, bucketOf(at(2026, 11, 26, 8, 0), now))
        // 精确到毫秒的「刚刚过」
        assertEquals(DueBucket.OVERDUE, bucketOf(now - 1, now))
    }

    @Test
    fun `没有截止时间是单独一档`() {
        assertEquals(DueBucket.NONE, bucketOf(null, now))
    }

    @Test
    fun `截止文案带今天明天前缀`() {
        assertEquals("今天 23:59 截止", dueText(at(2026, 11, 27, 23, 59), now, ""))
        assertEquals("明天 08:00 截止", dueText(at(2026, 11, 28, 8, 0), now, ""))
        // 更远的用月-日，避免「还有 18 天」这种要心算的说法
        assertEquals("12-05 12:30 截止", dueText(at(2026, 12, 5, 12, 30), now, ""))
    }

    @Test
    fun `过掉的截止要说已于，不能只写今天几点`() {
        assertEquals("已于 09:00 截止", dueText(at(2026, 11, 27, 9, 0), now, ""))
        assertEquals("已于 11-26 08:00 截止", dueText(at(2026, 11, 26, 8, 0), now, ""))
    }

    @Test
    fun `没有截止时间时退回接口给的相对文案`() {
        assertEquals("剩余90小时37分钟", dueText(null, now, "剩余90小时37分钟"))
        assertEquals("没有截止时间", dueText(null, now, ""))
    }
}
