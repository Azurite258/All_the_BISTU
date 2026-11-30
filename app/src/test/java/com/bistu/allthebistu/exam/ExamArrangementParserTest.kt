package com.bistu.allthebistu.exam

import com.bistu.allthebistu.data.ExamArrangementParser
import com.bistu.allthebistu.data.examCountdownText
import com.bistu.allthebistu.data.examPlaceText
import com.bistu.allthebistu.data.examWhenText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * 教务「我的考试安排」的解析。
 *
 * 这个接口 2026-11-30 第一次接，**没有真实报文**，所以这些用例是按「金智 jwapp
 * 常见的几种形状」写出来的契约：字段名怎么变、日期怎么写、时间怎么拼，都得认。
 * 真报文回来之后，把真实样本加成一条用例，别改断言去迁就它。
 */
class ExamArrangementParserTest {

    private fun at(date: String, hour: Int, minute: Int = 0): Long {
        val d = LocalDate.parse(date)
        return LocalDateTime.of(d, LocalTime.of(hour, minute))
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    private fun now(date: String, hour: Int, minute: Int = 0): Long = at(date, hour, minute)

    // ────────────────────────── 结构 ──────────────────────────

    @Test
    fun `标准 datas 外壳能解析出考试`() {
        val json = """
            {"code":"0","datas":{"queryMyExamArrangeMent":{"rows":[
              {"KCMC":"高等数学(A)Ⅰ","KSLXMC":"期末考试","KSRQ":"2026-01-08","KSSJ":"09:00-11:00",
               "CDMC":"教一楼 301","ZWH":"24","BZ":"闭卷"}
            ],"totalSize":1}}}
        """.trimIndent()

        val list = ExamArrangementParser.parse(json)

        assertEquals(1, list.size)
        val e = list[0]
        assertEquals("高等数学(A)Ⅰ", e.courseName)
        assertEquals("期末考试", e.examType)
        assertEquals(at("2026-01-08", 9), e.startAt)
        assertEquals(at("2026-01-08", 11), e.endAt)
        assertEquals("教一楼 301", e.room)
        assertEquals("24", e.seatNo)
        assertEquals("闭卷", e.note)
    }

    @Test
    fun `datas 下面直接挂 rows 也认`() {
        val json = """{"code":"0","datas":{"rows":[{"KCMC":"大学英语","KSRQ":"2026-01-09","KSSJ":"14:00"}]}}"""
        val list = ExamArrangementParser.parse(json)
        assertEquals(1, list.size)
        assertEquals(at("2026-01-09", 14), list[0].startAt)
        assertEquals(0L, list[0].endAt)   // 只给了开始时间
    }

    @Test
    fun `字段别名（KCM_CDM_ZWH）也能取到`() {
        val json = """{"datas":{"rows":[{"KCM":"物理","KSRQ":"2026-01-10","KSSJ":"08:30-10:30",
            "CDM":"教二楼 108","ZWHMC":"31","MS":"开卷"}]}}"""
        val e = ExamArrangementParser.parse(json).single()
        assertEquals("物理", e.courseName)
        assertEquals("教二楼 108", e.room)
        assertEquals("31", e.seatNo)
        assertEquals("开卷", e.note)
    }

    @Test
    fun `日期和时间揉在一列里也能拆开`() {
        val json = """{"datas":{"rows":[{"KCMC":"数据结构","KSSJ":"2026-01-11 09:00~11:00"}]}}"""
        val e = ExamArrangementParser.parse(json).single()
        assertEquals(at("2026-01-11", 9), e.startAt)
        assertEquals(at("2026-01-11", 11), e.endAt)
    }

    @Test
    fun `紧凑日期 20260112 也认`() {
        val json = """{"datas":{"rows":[{"KCMC":"线性代数","KSRQ":"20260112","KSSJ":"10:00-12:00"}]}}"""
        val e = ExamArrangementParser.parse(json).single()
        assertEquals(at("2026-01-12", 10), e.startAt)
    }

    @Test
    fun `结束日期跨天时用结束日期`() {
        val json = """{"datas":{"rows":[{"KCMC":"夜考","KSRQ":"2026-01-13","KSSJ":"23:00",
            "JSRQ":"2026-01-14","JSSJ":"01:00"}]}}"""
        val e = ExamArrangementParser.parse(json).single()
        assertEquals(at("2026-01-13", 23), e.startAt)
        assertEquals(at("2026-01-14", 1), e.endAt)
    }

    // ────────────────────────── 脏数据 ──────────────────────────

    @Test
    fun `没有时间不算失败，只是 startAt 为 0`() {
        val json = """{"datas":{"rows":[{"KCMC":"待定考试","KSRQ":"另行通知"}]}}"""
        val e = ExamArrangementParser.parse(json).single()
        assertTrue(e.hasTime.not())
        assertEquals(0L, e.startAt)
        assertEquals("另行通知", e.timeText)
    }

    @Test
    fun `没有课程名的行被跳过`() {
        val json = """{"datas":{"rows":[
            {"KSRQ":"2026-01-08","KSSJ":"09:00"},
            {"KCMC":"有名字的","KSRQ":"2026-01-09","KSSJ":"09:00"}
        ]}}"""
        val list = ExamArrangementParser.parse(json)
        assertEquals(1, list.size)
        assertEquals("有名字的", list[0].courseName)
    }

    @Test
    fun `code 非 0 要抛异常（让上层转储原文）`() {
        val json = """{"code":"-1","msg":"未登录"}"""
        val error = runCatching { ExamArrangementParser.parse(json) }.exceptionOrNull()
        assertTrue("应该抛异常，实际 $error", error is IllegalStateException)
        assertTrue(error!!.message!!.contains("未登录"))
    }

    @Test
    fun `不是 JSON 要抛异常`() {
        val error = runCatching { ExamArrangementParser.parse("<html>登录</html>") }
            .exceptionOrNull()
        assertTrue(error is IllegalStateException)
    }

    @Test
    fun `空 rows 返回空列表而不是崩溃`() {
        val json = """{"code":"0","datas":{"queryMyExamArrangeMent":{"rows":[]}}}"""
        assertTrue(ExamArrangementParser.parse(json).isEmpty())
    }

    // ────────────────────────── 排序 ──────────────────────────

    @Test
    fun `按开考时间升序，没时间的排最后`() {
        val json = """{"datas":{"rows":[
            {"KCMC":"C","KSRQ":"2026-01-20","KSSJ":"09:00"},
            {"KCMC":"待定"},
            {"KCMC":"A","KSRQ":"2026-01-08","KSSJ":"09:00"},
            {"KCMC":"B","KSRQ":"2026-01-12","KSSJ":"09:00"}
        ]}}"""
        val names = ExamArrangementParser.parse(json).map { it.courseName }
        assertEquals(listOf("A", "B", "C", "待定"), names)
    }

    // ────────────────────────── 展示文案 ──────────────────────────

    @Test
    fun `倒计时_按日历日算`() {
        val n = now("2026-01-05", 8, 0)
        assertEquals("今天 09:00", examCountdownText(at("2026-01-05", 9), at("2026-01-05", 11), n))
        assertEquals("明天 09:00", examCountdownText(at("2026-01-06", 9), at("2026-01-06", 11), n))
        assertEquals("还有 3 天", examCountdownText(at("2026-01-08", 9), at("2026-01-08", 11), n))
        // 前一天深夜看第二天早上的考试，仍是「明天 09:00」，不该变成「还有 0 天」
        assertEquals(
            "明天 09:00",
            examCountdownText(at("2026-01-06", 9), at("2026-01-06", 11), now("2026-01-05", 23, 30))
        )
    }

    @Test
    fun `倒计时_进行中与已结束`() {
        val start = at("2026-01-05", 9)
        val end = at("2026-01-05", 11)
        assertEquals("正在进行", examCountdownText(start, end, at("2026-01-05", 10)))
        assertEquals("已结束", examCountdownText(start, end, at("2026-01-05", 11, 1)))
    }

    @Test
    fun `倒计时_没时间就是时间待定`() {
        assertEquals("时间待定", examCountdownText(0L, 0L, now("2026-01-05", 10)))
    }

    @Test
    fun `时间文案带星期与时段`() {
        val text = examWhenText(at("2026-01-08", 9), at("2026-01-08", 11), "")
        assertTrue("实际: $text", text.startsWith("1月8日"))
        assertTrue("实际: $text", text.contains("09:00–11:00"))
        // 星期必须跟着中文走：英文系统的手机上曾渲染成「12月1日 Tuesday」
        assertTrue("实际: $text", text.contains("星期"))
    }

    @Test
    fun `时间解不出就退回接口原文`() {
        assertEquals("另行通知", examWhenText(0L, 0L, "另行通知"))
        assertEquals("时间待定", examWhenText(0L, 0L, ""))
    }

    @Test
    fun `考场与座位拼接`() {
        assertEquals("教一楼 301 · 座位 24", examPlaceText("教一楼 301", "24"))
        assertEquals("教一楼 301", examPlaceText("教一楼 301", ""))
        assertEquals("座位 24", examPlaceText("", "24"))
        assertEquals("", examPlaceText("", ""))
    }

    @Test
    fun `日期提取_支持三种分隔符`() {
        assertEquals(LocalDate.of(2026, 1, 5), ExamArrangementParser.extractDate("2026-01-05"))
        assertEquals(LocalDate.of(2026, 1, 5), ExamArrangementParser.extractDate("2026/1/5"))
        assertEquals(LocalDate.of(2026, 1, 5), ExamArrangementParser.extractDate("2026.1.5"))
        assertEquals(LocalDate.of(2026, 1, 5), ExamArrangementParser.extractDate("20260105"))
        assertNull(ExamArrangementParser.extractDate("另行通知"))
    }

    // ────────────────────────── 空回包识别 ──────────────────────────

    @Test
    fun `datas 是空对象不算拿到数据`() {
        // 教务参数不对时的典型回包：200 + code 0 + datas 空。不能当「没有考试」
        assertTrue(ExamArrangementParser.hasRows("""{"code":"0","datas":{}}""").not())
        assertTrue(ExamArrangementParser.hasRows("""{"code":"0","datas":{"totalSize":0}}""").not())
    }

    @Test
    fun `rows 为空数组算拿到数据`() {
        // 合法的「这学期没排考」：rows 在、数组为空
        assertTrue(ExamArrangementParser.hasRows("""{"code":"0","datas":{"x":{"rows":[]}}}"""))
    }

    @Test
    fun `HTML 和错误码都不算拿到数据`() {
        assertTrue(ExamArrangementParser.hasRows("<html>登录</html>").not())
        assertTrue(ExamArrangementParser.hasRows("""{"code":"-1","datas":{"x":{"rows":[]}}}""").not())
    }

    // ────────────────────────── 已考完的判定 ──────────────────────────

    @Test
    fun `没有结束时间时按一小时兜底，且和倒计时口径一致`() {
        // 只给了开考时间：09:00 开考、接口没给收卷时间
        val json = """{"datas":{"rows":[{"KCMC":"只给开始","KSRQ":"2026-01-05","KSSJ":"09:00"}]}}"""
        val e = ExamArrangementParser.parse(json).single()

        assertEquals(at("2026-01-05", 10), e.finishAt)
        // 09:30 —— 倒计时说「正在进行」，就不能被折进「已考完」
        assertTrue(e.isFinished(at("2026-01-05", 9, 30)).not())
        assertEquals("正在进行", examCountdownText(e.startAt, e.endAt, at("2026-01-05", 9, 30)))
        // 10:01 —— 两边都翻成「结束」
        assertTrue(e.isFinished(at("2026-01-05", 10, 1)))
        assertEquals("已结束", examCountdownText(e.startAt, e.endAt, at("2026-01-05", 10, 1)))
    }
}
