package com.bistu.allthebistu

import com.bistu.allthebistu.data.Course
import com.bistu.allthebistu.data.ExamArrangementParser
import com.bistu.allthebistu.data.ScheduleData
import com.bistu.allthebistu.data.TermWeek
import com.bistu.allthebistu.data.ai.StudyPlanner
import com.bistu.allthebistu.data.auth.BistuAuth
import com.bistu.allthebistu.data.auth.StoredCookie
import com.bistu.allthebistu.data.chaoxing.ChaoxingCourse
import com.bistu.allthebistu.data.chaoxing.ChaoxingParsers
import com.bistu.allthebistu.data.chaoxing.ChaoxingReportCodec
import com.bistu.allthebistu.data.chaoxing.ChaoxingSession
import com.bistu.allthebistu.data.chaoxing.ChaoxingWork
import com.bistu.allthebistu.data.chaoxing.CourseSyncResult
import com.bistu.allthebistu.data.chaoxing.SyncReport
import com.bistu.allthebistu.data.chaoxing.SyncReportMerge
import com.bistu.allthebistu.data.chaoxing.WorkStatus
import com.bistu.allthebistu.data.reminder.ReminderPlanner
import okhttp3.Cookie
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/**
 * 本轮安全、隐私、缓存合并、解析与时间计算修复的回归单测。
 */
class AuditRegressionTest {

    private fun testCourse(
        name: String,
        weeks: Set<Int>,
        dayOfWeek: Int,
        beginSection: Int,
        endSection: Int,
        beginTime: String,
        endTime: String
    ) = Course(
        name = name,
        code = "C001",
        credit = "2.0",
        teacher = "张老师",
        room = "教1-101",
        campus = "沙河",
        weeks = weeks,
        dayOfWeek = dayOfWeek,
        beginSection = beginSection,
        endSection = endSection,
        beginTime = beginTime,
        endTime = endTime,
        colorHex = "#336699"
    )

    @Test
    fun `会话 Cookie 往返后保持非持久属性`() {
        val sessionCookie = Cookie.Builder()
            .name("JSESSIONID")
            .value("SESSION_VAL_123")
            .domain("jwxt.bistu.edu.cn")
            .path("/")
            .build()
        assertFalse(sessionCookie.persistent)

        val stored = StoredCookie.from(sessionCookie)
        assertEquals(Long.MIN_VALUE, stored.expiresAt)

        val restored = stored.toCookie()
        assertNotNull(restored)
        assertFalse("会话 Cookie 往返后不应变成持久 Cookie", restored!!.persistent)
    }

    @Test
    fun `BistuAuth dumpCookies 不泄露 Cookie 明文值`() {
        val auth = BistuAuth()
        val secret = "TGT-SUPER-SECRET-VALUE-99999"
        val cookie = StoredCookie(
            name = "TGC",
            value = secret,
            domain = "sso.bistu.edu.cn",
            path = "/cas",
            expiresAt = Long.MIN_VALUE,
            secure = true,
            httpOnly = true,
            hostOnly = false
        )
        auth.restoreCookies(listOf(cookie))
        val dump = auth.dumpCookies()
        assertTrue(dump.contains("TGC"))
        assertTrue(dump.contains("len=${secret.length}"))
        assertFalse("dumpCookies 不得包含明文 Cookie 值", dump.contains(secret))
    }

    @Test
    fun `超星 Cookie 域名匹配要求完整标签且拒绝相似外域`() {
        val map = mapOf(
            "chaoxing.com" to "_uid=100; fid=1",
            "mooc1.chaoxing.com" to "_uid=100; extra=2"
        )
        assertEquals("_uid=100; extra=2", ChaoxingSession.matchCookieHeader(map, "mooc1.chaoxing.com"))
        assertEquals("_uid=100; fid=1", ChaoxingSession.matchCookieHeader(map, "mooc1-api.chaoxing.com"))
        assertEquals("_uid=100; fid=1", ChaoxingSession.matchCookieHeader(map, "MOOC2-ANS.CHAOXING.COM"))
        assertEquals("", ChaoxingSession.matchCookieHeader(map, "evilchaoxing.com"))
        assertEquals("", ChaoxingSession.matchCookieHeader(map, "fake-chaoxing.com"))
    }

    @Test
    fun `超星账号身份识别区分不同账号并拒绝空值与子串误判`() {
        assertEquals("12345", ChaoxingSession.extractUid(mapOf("i.chaoxing.com" to "fid=1; _uid=12345; x=1")))
        assertEquals("67890", ChaoxingSession.extractUid(mapOf("i.chaoxing.com" to "UID=67890")))
        assertNull(ChaoxingSession.extractUid(mapOf("i.chaoxing.com" to "_uid=; fake_uid=999")))
        assertFalse(ChaoxingSession.hasKeyCookie(mapOf("i.chaoxing.com" to "_uid=; fake_uid=999")))
    }

    @Test
    fun `超星剩余时间解析遇到超长溢出数字不抛异常`() {
        val due = ChaoxingParsers.parseRemainToDue("剩余 99999999999999999999999 天", 1_700_000_000_000L)
        assertNull(due)
    }

    @Test
    fun `超星缓存解码不把 JSON null 当字面量也不把脏数字变 0`() {
        val raw = """
            {
              "v": 1,
              "startedAt": 100,
              "finishedAt": 200,
              "fatal": null,
              "unreadNotices": "not_a_number",
              "noticeError": null,
              "examError": null,
              "courses": [
                {
                  "courseId": 1, "classId": 2, "cpi": 3, "name": "高数", "teacher": "张", "retired": false,
                  "error": null,
                  "works": [
                    {"courseName": "高数", "title": "作业1", "status": "PENDING", "dueAt": "bad_long", "detailUrl": null}
                  ]
                }
              ]
            }
        """.trimIndent()
        val decoded = ChaoxingReportCodec.decode(raw)
        assertNotNull(decoded)
        assertNull(decoded!!.fatal)
        assertNull(decoded.unreadNotices)
        assertNull(decoded.noticeError)
        assertNull(decoded.examError)
        assertNull(decoded.courses.first().error)
        assertNull(decoded.courses.first().works.first().dueAt)
        assertNull(decoded.courses.first().works.first().detailUrl)
        assertNull("空对象不应被当成有效缓存", ChaoxingReportCodec.decode("{}"))
    }

    @Test
    fun `单门课同步失败时按课程与教学班保留旧作业且 fatal 不冲掉旧缓存`() {
        val course = ChaoxingCourse(courseId = 10, classId = 20, cpi = 1, name = "线代")
        val oldWork = ChaoxingWork(
            courseName = "线代",
            title = "第一章",
            status = WorkStatus.PENDING,
            statusText = "未交",
            remainText = "剩余 2 天",
            dueAt = 1_800_000_000_000L
        )
        val prev = SyncReport(
            startedAt = 1, finishedAt = 2,
            courses = listOf(CourseSyncResult(course, listOf(oldWork)))
        )
        val freshWithCourseErr = SyncReport(
            startedAt = 3, finishedAt = 4,
            courses = listOf(CourseSyncResult(course, emptyList(), error = "超时"))
        )
        val merged = SyncReportMerge.merge(freshWithCourseErr, prev)
        assertEquals(listOf(oldWork), merged.courses.first().works)
        assertEquals("超时", merged.courses.first().error)

        val fatalFresh = SyncReport(startedAt = 5, finishedAt = 6, fatal = "Cookie 失效")
        val fatalMerged = SyncReportMerge.merge(fatalFresh, prev)
        assertEquals(listOf(oldWork), fatalMerged.courses.first().works)
        assertEquals("Cookie 失效", fatalMerged.fatal)
    }

    @Test
    fun `教务考试 parseDetailed 区分缺 rows、全行脏数据与合法空数组`() {
        val missing = ExamArrangementParser.parseDetailed("""{"code":"0","datas":{}}""")
        assertTrue(missing is ExamArrangementParser.ParseOutcome.MissingRows)

        val validEmpty = ExamArrangementParser.parseDetailed("""{"code":"0","datas":{"wdks":{"rows":[]}}}""")
        assertTrue(validEmpty is ExamArrangementParser.ParseOutcome.ValidEmpty)

        val dirty = ExamArrangementParser.parseDetailed("""{"code":"0","datas":{"wdks":{"rows":[{"ZWH":"12"}]}}}""")
        assertTrue(dirty is ExamArrangementParser.ParseOutcome.AllRowsInvalid)
        assertEquals(1, (dirty as ExamArrangementParser.ParseOutcome.AllRowsInvalid).rawRowCount)
    }

    @Test
    fun `AI 学习计划支持第 8 到 14 天且跨周按目标周次过滤课表`() {
        val today = 1_760_000_000_000L
        val json = """{"items":[{"day":10,"start":"14:00","end":"15:30","title":"复习线代"}]}"""
        val parsed = StudyPlanner.parse(json, today, maxDays = 14)
        assertEquals(1, parsed.size)
        assertEquals("复习线代", parsed.first().title)

        // 周日（todayDow=7）向后看 2 天：offset=0 是第 1 周周日，offset=1 是第 2 周周一
        val week2OnlyCourse = testCourse(
            name = "第2周实验",
            weeks = setOf(2),
            dayOfWeek = 1,
            beginSection = 1,
            endSection = 2,
            beginTime = "08:00",
            endTime = "09:35"
        )
        val slots = StudyPlanner.freeSlots(
            courses = listOf(week2OnlyCourse),
            week = 1,
            todayDow = 7,
            nowMinutes = 12 * 60,
            horizonDays = 2
        )
        val mondaySlots = slots.filter { it.dayOffset == 1 }
        // 第 2 周周一 08:00-09:35 有课，不应出现从 08:00 开始的空闲时段
        assertTrue(mondaySlots.none { it.startMinutes < 9 * 60 + 35 })
    }

    @Test
    fun `跨零点课程提醒的结束时间顺延至次日`() {
        val course = testCourse(
            name = "夜课",
            weeks = setOf(1),
            dayOfWeek = 1,
            beginSection = 14,
            endSection = 15,
            beginTime = "23:30",
            endTime = "00:15"
        )
        val weeks = listOf(TermWeek(weekNumber = 1, startDate = "2026-09-07", endDate = "2026-09-13"))
        val data = ScheduleData(
            termCode = "2026-2027-1",
            termName = "2026秋",
            studentName = "",
            studentId = "",
            major = "",
            className = "",
            campus = "",
            courses = listOf(course),
            termWeeks = weeks
        )
        val zone = ZoneId.of("Asia/Shanghai")
        val plans = ReminderPlanner.plan(
            data = data,
            advanceMinutes = 15,
            fromMs = 0L,
            windowDays = 36500,
            zone = zone
        )
        assertEquals(1, plans.size)
        assertTrue("跨零点课程 endAt 必须大于 startAt", plans.first().endAt > plans.first().startAt)
    }
}
