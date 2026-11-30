package com.bistu.allthebistu.data.chaoxing

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 超星网页解析的单元测试。
 *
 * 这些用例的 HTML/JSON 都是照着真实接口结构手写的（见交接文档 26.37 的字段说明）。
 * **平台一改版，先跑这个测试**：红了说明解析规则要动，不用一上来就连真机试错。
 */
class ChaoxingParsersTest {

    // ────────────────── 课程 ──────────────────

    @Test
    fun `频道接口能解析出多门课，且一个频道挂多门课不丢`() {
        val json = """
            {
              "result": 1,
              "channelList": [
                {
                  "content": {
                    "id": 143971539,
                    "cpi": 354331126,
                    "isretire": 0,
                    "course": {
                      "data": [
                        { "id": 262350078, "name": "形势与政策", "teacherfactor": "张三" },
                        { "id": 262350079, "name": "大学物理", "teacherfactor": "李四" }
                      ]
                    }
                  }
                },
                {
                  "content": {
                    "id": 143971540,
                    "cpi": 354331127,
                    "isretire": -1,
                    "course": {
                      "data": [ { "id": 262350080, "name": "大学英语", "teacherfactor": "王五" } ]
                    }
                  }
                }
              ]
            }
        """.trimIndent()

        val courses = ChaoxingParsers.parseCoursesFromChannel(json)
        assertEquals(3, courses.size)
        assertEquals("形势与政策", courses[0].name)
        assertEquals(143971539L, courses[0].classId)
        assertEquals(262350078L, courses[0].courseId)
        assertEquals(354331126L, courses[0].cpi)
        assertTrue(courses[2].retired) // isretire = -1 已结课
    }

    @Test
    fun `频道接口未登录（result 不是 1）返回空`() {
        assertEquals(0, ChaoxingParsers.parseCoursesFromChannel("""{"result":0}""").size)
        assertEquals(0, ChaoxingParsers.parseCoursesFromChannel("<html>login</html>").size)
    }

    @Test
    fun `课程页 HTML 能解析出课程链接参数`() {
        val html = """
            <div class="course-list">
              <a href="/visit/stucoursemiddle?courseid=262350078&clazzid=143971539&cpi=354331126&vc=1">形势与政策</a>
              <a href="/visit/stucoursemiddle?courseId=262350079&classId=143971540&cpi=354331127">大学物理</a>
            </div>
        """.trimIndent()

        val courses = ChaoxingParsers.parseCoursesFromHtml(html)
        assertEquals(2, courses.size)
        assertEquals(262350078L, courses[0].courseId)
        assertEquals(143971539L, courses[0].classId)
        assertEquals("形势与政策", courses[0].name)
        // 大小写两种写法都要兼容
        assertEquals(262350079L, courses[1].courseId)
    }

    // ────────────────── 令牌 ──────────────────

    @Test
    fun `课程中间页能抠出 workEnc 和 stuenc`() {
        val html = """
            <input type="hidden" id="workEnc" value="0123456789abcdef0123456789abcdef"/>
            <script>var stuenc = 'fedcba9876543210fedcba9876543210';</script>
        """.trimIndent()

        val tokens = ChaoxingParsers.parseTokens(html)
        assertEquals("0123456789abcdef0123456789abcdef", tokens?.first)
        assertEquals("fedcba9876543210fedcba9876543210", tokens?.second)
    }

    @Test
    fun `没有令牌时返回 null`() {
        assertNull(ChaoxingParsers.parseTokens("<html><body>无权限</body></html>"))
    }

    @Test
    fun `页面里没有 stuenc 时也能拿到 workEnc`() {
        // 2026-11 实测：本校课程中间页只有 workEnc，没有 stuenc。
        // 早先要求两个都在，导致 22 门课全部「拿不到令牌」。
        val html = """
            <input type="hidden" id="workEnc" name="workEnc" value="d4191a49ac8c2b70bacb26c5b8bc9744"/>
            <input type="hidden" id="enc" name="enc" value="776f2d527298de3da315035143db20ad"/>
        """.trimIndent()

        val tokens = ChaoxingParsers.parseTokens(html)
        assertEquals("d4191a49ac8c2b70bacb26c5b8bc9744", tokens?.first)
        assertEquals("", tokens?.second)
    }

    @Test
    fun `跨行的两个 input 不会互相串味`() {
        // 正则里的 [^>] 会吃换行，如果不排除 \n，workEnc 那行没写 value 时
        // 会把下一行 enc 的 value 当成 workEnc —— 实测踩过一次
        val html = """
            <input id="workEnc" name="workEnc"
            <input id="enc" name="enc" value="776f2d527298de3da315035143db20ad"/>
        """.trimIndent()
        assertNull(ChaoxingParsers.parseTokens(html))
    }

    @Test
    fun `暂无作业的列表页要认成空列表而不是失败`() {        val empty = Jsoup.parse("<div>作业列表<span>0/0</span><p>暂无作业</p></div>")
        assertTrue(ChaoxingParsers.isEmptyWorkList(empty))
        assertEquals(0, ChaoxingParsers.parseWorks(empty, "军事理论", 0L).size)

        val normal = Jsoup.parse("<ul><li data=\"?\"><p class=\"overHidden2\">作业一</p></li></ul>")
        assertFalse(ChaoxingParsers.isEmptyWorkList(normal))
    }

    // ────────────────── 作业 ──────────────────

    @Test
    fun `作业列表能解析标题、状态、剩余时间`() {
        val html = """
            <ul class="work-list">
              <li data="https://mooc1.chaoxing.com/mooc-ans/mooc2/work/task?workId=1&answerId=2">
                <div class="tag icon-zy"></div>
                <div class="right-content">
                  <p class="overHidden2 fl">第一次作业：极限与连续</p>
                  <p class="status fl">未交</p>
                </div>
                <div class="time notOver"><img src="endTime.png">剩余90小时37分钟</div>
              </li>
              <li data="https://mooc1.chaoxing.com/mooc-ans/mooc2/work/task?workId=3&answerId=4">
                <div class="right-content">
                  <p class="overHidden2 fl">第二次作业：导数</p>
                  <p class="status fl">待批阅</p>
                </div>
              </li>
            </ul>
        """.trimIndent()

        val now = 1_700_000_000_000L
        val works = ChaoxingParsers.parseWorks(Jsoup.parse(html), "高等数学(2)", now)

        assertEquals(2, works.size)
        // 第一条：未交 + 剩余时间能反推出截止点
        assertEquals("第一次作业：极限与连续", works[0].title)
        assertEquals(WorkStatus.PENDING, works[0].status)
        assertEquals(now + 90 * 3_600_000L + 37 * 60_000L, works[0].dueAt)
        // 第二条：已过期的作业页面会把 .time 整块删掉 → 时间为空
        assertEquals(WorkStatus.GRADING, works[1].status)
        assertEquals("", works[1].remainText)
        assertNull(works[1].dueAt)
        // 课程名要带上，后面按课程分组靠它
        assertEquals("高等数学(2)", works[0].courseName)
    }

    @Test
    fun `状态文本繁简混用都能归一`() {
        assertEquals(WorkStatus.PENDING, WorkStatus.of("未交"))
        assertEquals(WorkStatus.PENDING, WorkStatus.of("未提交"))
        assertEquals(WorkStatus.PEER_REVIEW, WorkStatus.of("待互評"))
        assertEquals(WorkStatus.GRADING, WorkStatus.of("待批阅"))
        assertEquals(WorkStatus.DONE, WorkStatus.of("已批改"))
        assertEquals(WorkStatus.DONE, WorkStatus.of("已互評"))
        assertEquals(WorkStatus.UNKNOWN, WorkStatus.of(""))
        assertEquals(WorkStatus.UNKNOWN, WorkStatus.of("奇怪的文案"))
    }

    @Test
    fun `分页取最大页码`() {
        val html = """
            <div id="page">
              <ul><li>1</li><li>2</li><li>3</li><li class="next"><a href="?pageNum=2">下一页</a></li></ul>
            </div>
        """.trimIndent()
        assertEquals(3, ChaoxingParsers.parseTotalPages(Jsoup.parse(html)))
        assertEquals(1, ChaoxingParsers.parseTotalPages(Jsoup.parse("<div>没有分页</div>")))
    }

    // ────────────────── 时间反推 ──────────────────

    @Test
    fun `相对剩余时间能反推成绝对时间`() {
        val now = 1_700_000_000_000L
        assertEquals(now + 59 * 60_000L, ChaoxingParsers.parseRemainToDue("剩余59分钟", now))
        assertEquals(
            now + 2 * 86_400_000L + 3 * 3_600_000L,
            ChaoxingParsers.parseRemainToDue("剩余2天3小时", now)
        )
        assertEquals(now + 30 * 1_000L, ChaoxingParsers.parseRemainToDue("剩余30秒", now))
    }

    @Test
    fun `没有剩余时间的返回 null`() {
        val now = 1_700_000_000_000L
        assertNull(ChaoxingParsers.parseRemainToDue("", now))
        assertNull(ChaoxingParsers.parseRemainToDue("已截止", now))
        assertNull(ChaoxingParsers.parseRemainToDue("剩余", now))
    }

    // ────────────────── 通知 ──────────────────

    @Test
    fun `通知列表能数出未读条数并拿到翻页游标`() {
        val json = """
            {
              "result": 1,
              "data": {
                "notices": {
                  "list": [
                    { "id": 1, "title": "作业提醒", "isread": 0 },
                    { "id": 2, "title": "课程通知", "isread": "0" },
                    { "id": 3, "title": "已看过", "isread": 1 },
                    { "id": 4, "title": "布尔写法", "isRead": false }
                  ],
                  "lastGetId": 98765
                }
              }
            }
        """.trimIndent()
        val page = ChaoxingParsers.parseNoticePage(json)!!
        assertEquals(4, page.count)
        assertEquals(3, page.unread)
        assertEquals("98765", page.lastGetId)
    }

    @Test
    fun `通知外壳换一种写法也认`() {
        val json = """{"data":{"list":[{"title":"a","isread":0},{"title":"b","isread":1}]}}"""
        val page = ChaoxingParsers.parseNoticePage(json)!!
        assertEquals(2, page.count)
        assertEquals(1, page.unread)
        assertEquals("", page.lastGetId)
    }

    @Test
    fun `通知接口报错或不是 JSON 时返回 null`() {
        assertNull(ChaoxingParsers.parseNoticePage("""{"result":0,"msg":"未登录"}"""))
        assertNull(ChaoxingParsers.parseNoticePage("""{"result":-1}"""))
        assertNull(ChaoxingParsers.parseNoticePage("""{"data":{}}"""))
        assertNull(ChaoxingParsers.parseNoticePage("<html>login</html>"))
    }

    @Test
    fun `通知条目字段能提出来_正文去掉HTML标签`() {
        val json = """{"data":{"notices":{"list":[
            {"id":"n1","title":"作业提醒","content":"<p>请交<b>高数</b>作业</p>","publisher":"王老师",
             "createTime":"2026-11-28 10:30","isread":0,"url":"https://notice.chaoxing.com/x/1"},
            {"noticeId":"n2","subject":"已读通知","summary":"纯文本","sender":"李老师",
             "time":1764300000000,"isRead":1}
        ]}}}"""
        val page = ChaoxingParsers.parseNoticePage(json)!!
        assertEquals(2, page.items.size)
        assertEquals(1, page.unread)
        with(page.items[0]) {
            assertEquals("n1", id)
            assertEquals("作业提醒", title)
            assertEquals("请交高数作业", summary)
            assertEquals("王老师", sender)
            assertTrue(unread)
            assertTrue(publishedAt > 0L)
            assertEquals("https://notice.chaoxing.com/x/1", url)
        }
        with(page.items[1]) {
            assertEquals("n2", id)
            assertEquals("已读通知", title)
            assertFalse(unread)
            assertTrue(publishedAt > 0L)
        }
    }

    @Test
    fun `通知时间支持秒_ms_日期_认不出来归零`() {
        val json = """{"data":{"list":[
            {"title":"a","createTime":"1764300000","isread":1},
            {"title":"b","createTime":"1764300000000","isread":1},
            {"title":"c","createTime":"2026/11/28 10:30","isread":1},
            {"title":"d","createTime":"另行通知","isread":1}
        ]}}"""
        val page = ChaoxingParsers.parseNoticePage(json)!!
        assertTrue(page.items[0].publishedAt in 1764300000000L..1764300000999L)
        assertTrue(page.items[1].publishedAt > 1_000_000_000_000L)
        assertTrue(page.items[2].publishedAt > 0L)
        assertEquals(0L, page.items[3].publishedAt)
    }
    // ────────────────── 考试 ──────────────────

    @Test
    fun `考试时间能解析出开始和结束`() {
        val zone = ZoneId.systemDefault()
        val (start, end) = ChaoxingParsers.parseExamTime("2026-12-20 09:00~11:00")!!
        assertEquals(LocalDateTime.of(2026, 12, 20, 9, 0).atZone(zone).toInstant().toEpochMilli(), start)
        assertEquals(LocalDateTime.of(2026, 12, 20, 11, 0).atZone(zone).toInstant().toEpochMilli(), end)
    }

    @Test
    fun `跨天的考试用结束时间自带的日期`() {
        val zone = ZoneId.systemDefault()
        val (start, end) = ChaoxingParsers.parseExamTime("考试时间：2026-12-20 22:00 - 2026-12-21 01:30")!!
        assertEquals(LocalDateTime.of(2026, 12, 20, 22, 0).atZone(zone).toInstant().toEpochMilli(), start)
        assertEquals(LocalDateTime.of(2026, 12, 21, 1, 30).atZone(zone).toInstant().toEpochMilli(), end)
    }

    @Test
    fun `斜杠日期也认，只有开考时间时结束为 null`() {
        val zone = ZoneId.systemDefault()
        val (start, end) = ChaoxingParsers.parseExamTime("2026/12/20 09:00")!!
        assertEquals(LocalDateTime.of(2026, 12, 20, 9, 0).atZone(zone).toInstant().toEpochMilli(), start)
        assertNull(end)
    }

    @Test
    fun `没有日期的时间文本返回 null`() {
        assertNull(ChaoxingParsers.parseExamTime("09:00~11:00"))
        assertNull(ChaoxingParsers.parseExamTime(""))
        // 日期非法（13 月）不能抛异常，只能是 null
        assertNull(ChaoxingParsers.parseExamTime("2026-13-45 09:00"))
    }

    @Test
    fun `考试列表页能解析出课程名、时间和状态`() {
        val html = """
            <ul>
              <li data="https://mooc1.chaoxing.com/exam/1">
                <p class="overHidden2">高等数学(2) 期末考试</p>
                <p class="status">未开始</p>
                <p class="time">2026-12-20 09:00~11:00</p>
              </li>
              <li data="/exam/2">
                <p class="overHidden2">大学物理 期中测验</p>
                <p class="status">进行中</p>
                <p class="time">2026-11-20 14:00~15:30</p>
              </li>
            </ul>
        """.trimIndent()
        val exams = ChaoxingParsers.parseExams(Jsoup.parse(html), "高等数学(2)", 1_700_000_000_000L)
        assertEquals(2, exams.size)
        assertEquals("高等数学(2) 期末考试", exams[0].title)
        assertEquals("未开始", exams[0].statusText)
        assertEquals("https://mooc1.chaoxing.com/exam/1", exams[0].url)
        // 第二行是相对路径，原样保留，由 UI 层补全主机
        assertEquals("/exam/2", exams[1].url)
    }
}
