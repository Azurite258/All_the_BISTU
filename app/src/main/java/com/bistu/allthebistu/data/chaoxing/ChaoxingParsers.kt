package com.bistu.allthebistu.data.chaoxing

import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * 超星网页的解析逻辑，全部是**纯函数**（输入 HTML/JSON 字符串，输出数据）。
 *
 * 单独抽出来只为一个原因：**这层最容易因平台改版而坏**，而它又是纯字符串处理，
 * 非常适合用单元测试钉住。改版时先改这里、跑测试，不用连真机。
 *
 * 所有函数的原则：解析不出来就返回空/跳过这条，绝不抛异常——
 * 一条脏数据不该让整次同步失败。
 */
object ChaoxingParsers {

    /**
     * 考试时间文本的通用形状：`年-月-日 时:分 [~ 结束时间]`。
     *
     * 结束时间可能自带日期，也可能只有时分（跟开始同一天），所以整段是可选的。
     * 用 `\D{0,8}` 吞掉中间的「考试时间：」「~」「至」这类杂字。
     */
    private val EXAM_TIME = Regex(
        """(\d{4})[-/.](\d{1,2})[-/.](\d{1,2})\D{0,8}(\d{1,2}):(\d{2})""" +
            """(?:\D{0,8}(?:(\d{4})[-/.](\d{1,2})[-/.](\d{1,2})\D{0,8})?(\d{1,2}):(\d{2}))?"""
    )

    // ────────────────────────── 课程 ──────────────────────────

    /** 频道接口（JSON）：`mycourse/backclazzdata` */
    fun parseCoursesFromChannel(json: String): List<ChaoxingCourse> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        if (root.optInt("result", -1) != 1) return emptyList()
        val channels = root.optJSONArray("channelList") ?: return emptyList()

        val out = mutableListOf<ChaoxingCourse>()
        for (i in 0 until channels.length()) {
            val content = channels.optJSONObject(i)?.optJSONObject("content") ?: continue
            val classId = content.optLong("id", 0L)
            if (classId == 0L) continue
            val cpi = content.optLong("cpi", 0L)
            val retired = content.optInt("isretire", 0) != 0
            // 一个频道可能挂多门课，只取 data[0] 会让整门课消失
            val data = content.optJSONObject("course")?.optJSONArray("data") ?: continue
            for (j in 0 until data.length()) {
                val course = data.optJSONObject(j) ?: continue
                val courseId = course.optLong("id", 0L)
                if (courseId == 0L) continue
                val name = course.optString("name", "").trim()
                if (name.isEmpty()) continue
                out += ChaoxingCourse(
                    courseId = courseId,
                    classId = classId,
                    cpi = cpi,
                    name = name,
                    teacher = course.optString("teacherfactor", "").trim(),
                    retired = retired
                )
            }
        }
        return out
    }

    /** 课程页 HTML：从 `a[href*=stucoursemiddle]` 里取参数 */
    fun parseCoursesFromHtml(html: String): List<ChaoxingCourse> {
        val doc = Jsoup.parse(html)
        return doc.select("a[href*=stucoursemiddle]").mapNotNull { a ->
            val href = a.attr("href")
            val courseId = href.longParam("courseid") ?: return@mapNotNull null
            // 教学班 id 有两种拼写：clazzid 和 classId，都要认
            val classId = href.longParam("clazzid") ?: href.longParam("classid") ?: return@mapNotNull null
            if (courseId == 0L || classId == 0L) return@mapNotNull null
            ChaoxingCourse(
                courseId = courseId,
                classId = classId,
                cpi = href.longParam("cpi") ?: 0L,
                name = a.text().trim()
            )
        }
    }

    // ────────────────────────── 令牌 ──────────────────────────

    /**
     * 从课程中间页拿 workEnc / stuenc。
     *
     * 三种写法都要试（页面模板不统一，实测同一份 HTML 里同一个值可能以
     * `<input value=...>`、`id="workEnc"`、`var workEnc = '...'` 三种形式出现）：
     *  1. `id="workEnc" ... value="<32hex>"`
     *  2. `value="<32hex>" ... id="workEnc"`
     *  3. `workEnc = "<32hex>"`
     *
     * `workEnc` 是必需的（没有它一定拿不到作业列表）；`stuenc` **不是**——
     * 2026-11 实测：本校账号的课程中间页里压根没有 stuenc 字段，
     * 但作业列表接口只带 `enc + t` 就能正常返回，带上空的 stuenc 反而可能被拒。
     * 所以 stuenc 解析不到时返回空串，由调用方决定要不要拼进 URL。
     */
    fun parseTokens(html: String): Pair<String, String>? {
        val encCandidates = listOf(
            Regex("""id=["']workEnc["'][^>\n]*value=["']([a-f0-9]{32})["']""", RegexOption.IGNORE_CASE),
            Regex("""value=["']([a-f0-9]{32})["'][^>\n]*id=["']workEnc["']""", RegexOption.IGNORE_CASE),
            Regex("""workEnc\s*[:=]\s*["']([a-f0-9]{32})["']""", RegexOption.IGNORE_CASE)
        )
        val enc = encCandidates.firstNotNullOfOrNull { it.find(html)?.groupValues?.get(1) } ?: return null

        val stuenc = listOf(
            Regex("""id=["']stuenc["'][^>\n]*value=["']([a-f0-9]{32})["']""", RegexOption.IGNORE_CASE),
            Regex("""stuenc\s*[:=]\s*["']([a-f0-9]{32})["']""", RegexOption.IGNORE_CASE),
            Regex("""[?&]stuenc=([a-f0-9]{32})""", RegexOption.IGNORE_CASE)
        ).firstNotNullOfOrNull { it.find(html)?.groupValues?.get(1) } ?: ""

        return enc to stuenc
    }

    // ────────────────────────── 通知 ──────────────────────────

    /**
     * 解析「学习通信箱 / 通知中心」一页 JSON。
     *
     * 两种响应外壳都见过，取字段时逐层兜：
     *  - `{"result":1,"data":{"notices":{"list":[...],"lastGetId":123}}}`
     *  - `{"data":{"list":[...]}}`
     *
     * 未读标记的写法也不统一（`isread: 0` / `isRead: false` / `"0"`），
     * 统一交给 [isUnread] 判断。返回 null 表示「这不是一页通知数据」，
     * 由调用方按失败处理。
     */
    fun parseNoticePage(json: String): NoticePage? {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        // 带 result 字段的响应，非 1 就是接口层报错（未登录会返回 -1 之类）
        if (root.has("result") && root.optInt("result", -1) != 1) return null

        val data = root.optJSONObject("data") ?: root
        val notices = data.optJSONObject("notices") ?: data
        val list = notices.optJSONArray("list") ?: return null

        var unread = 0
        val items = ArrayList<NoticeItem>(list.length())
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            val isUnread = isUnread(item)
            if (isUnread) unread++
            items += parseNoticeItem(item, isUnread)
        }
        return NoticePage(
            count = list.length(),
            unread = unread,
            lastGetId = notices.optString("lastGetId", ""),
            items = items
        )
    }

    /**
     * 单条通知→[NoticeItem]。键名按学习通各端常见写法兜底：
     * 标题 `title/subject/name`、正文 `content/body/summary/description`、
     * 发布人 `publisher/sender/teacherName/createUserName`、
     * 时间 `createTime/createdAt/publishTime/time/date`（字符串或毫秒时间戳）、
     * 链接 `url/link/detailUrl`。
     *
     * 没验证过真实报文，所以一条都别丢：字段认不出来就留空，界面自己兜底显示。
     */
    private fun parseNoticeItem(o: JSONObject, unread: Boolean): NoticeItem {
        val rawTime = pickString(o, "createTime", "createdAt", "publishTime", "publishedAt", "time", "date", "createTimeStr")
        return NoticeItem(
            id = pickString(o, "id", "noticeId", "nid"),
            title = pickString(o, "title", "subject", "name", "noticeTitle"),
            summary = pickString(o, "content", "body", "summary", "description", "abstract", "intro")
                .let { runCatching { Jsoup.parse(it).text() }.getOrDefault(it) }, // 正文常带 HTML 标签
            sender = pickString(o, "publisher", "sender", "teacherName", "createUserName", "userName", "fromName"),
            timeText = rawTime,
            publishedAt = parseNoticeTime(rawTime),
            unread = unread,
            url = pickString(o, "url", "link", "detailUrl", "jumpUrl").takeIf { it.isNotBlank() }
        )
    }

    /** 从几个候选键里取第一个非空字符串（数字/布尔也转字符串） */
    private fun pickString(o: JSONObject, vararg keys: String): String {
        for (key in keys) {
            val raw = o.opt(key) ?: continue
            val s = raw.toString().trim()
            if (s.isNotBlank() && s != "null") return s
        }
        return ""
    }

    /** 通知时间：毫秒时间戳 / 秒时间戳 / `yyyy-MM-dd HH:mm[:ss]` / `yyyy/MM/dd` */
    private fun parseNoticeTime(raw: String): Long {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return 0L
        if (trimmed.all { it.isDigit() } && (trimmed.length == 10 || trimmed.length == 13)) {
            val n = trimmed.toLongOrNull() ?: return 0L
            return if (trimmed.length == 10) n * 1000L else n
        }
        val normalized = trimmed.replace('/', '-').replace('T', ' ').substringBefore('.')
        val dateTime = runCatching {
            when {
                normalized.contains(' ') && normalized.count { it == ':' } >= 2 ->
                    LocalDateTime.parse(normalized, java.time.format.DateTimeFormatter.ofPattern("yyyy-M-d H:mm:ss"))
                normalized.contains(' ') ->
                    LocalDateTime.parse(normalized, java.time.format.DateTimeFormatter.ofPattern("yyyy-M-d H:mm"))
                else ->
                    LocalDateTime.parse("$normalized 00:00", java.time.format.DateTimeFormatter.ofPattern("yyyy-M-d H:mm"))
            }
        }.getOrNull()
        return dateTime?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli() ?: 0L
    }

    /**
     * 单条通知算不算未读。
     *
     * 取值按国内系统通行的 `isread` 语义：**0 = 未读、1 = 已读**。
     * 这个字段超星没有文档，只靠抓包看形状，所以三种写法都认（数字/字符串/布尔），
     * 认不出来就当已读——宁可少报，也别把整个列表都算成未读吓人。
     */
    private fun isUnread(item: JSONObject): Boolean {
        val raw = item.opt("isread") ?: item.opt("isRead") ?: item.opt("unread") ?: return false
        return when (raw) {
            is Boolean -> !raw
            is Number -> raw.toInt() == 0
            else -> raw.toString().trim().let { it == "0" || it.equals("false", true) }
        }
    }

    // ────────────────────────── 考试 ──────────────────────────

    /**
     * 解析课程「考试」列表页。
     *
     * 结构上和作业列表是同一套模板（`li[data]` + `.overHidden2` 标题 + `.status` 状态），
     * 所以选择器直接复用；但考试页多了一样东西：**绝对时间**（`2026-12-20 09:00~11:00`），
     * 那是作业页给不出的，也是考试能排提醒的前提。
     *
     * 注意：这个页面的真实结构**还没有用真实账号验证过**（2026-11-27 写的时候没有登录态），
     * 解析不出来就返回空列表，由上层决定是「真没考试」还是「页面变了」。
     */
    fun parseExams(doc: Document, courseName: String, now: Long): List<ChaoxingExam> {
        val rows = doc.select("li[data]")
        if (rows.isEmpty()) return emptyList()

        return rows.mapNotNull { li ->
            val text = li.text()
            // 考试条目里一定有「考试」或时间，否则很可能是别的列表混进来
            val title = li.selectFirst(".overHidden2")?.text()?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: li.selectFirst(".right-content p")?.text()?.trim()?.takeIf { it.isNotEmpty() }
                ?: li.attr("aria-label").substringBefore(';').trim().takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null

            val statusText = li.selectFirst(".status")?.text()?.trim().orEmpty()
            val timeText = li.selectFirst(".time")?.text()?.trim()
                ?: li.selectFirst(".examTime")?.text()?.trim()
                ?: ""
            val (start, end) = parseExamTime(timeText.ifBlank { text })
                ?: (null to null)

            ChaoxingExam(
                courseName = courseName,
                title = title,
                startAt = start,
                endAt = end,
                statusText = statusText,
                url = li.attr("data").takeIf { it.isNotBlank() }
            )
        }
    }

    /**
     * 从一段文字里抠出考试的开始/结束时刻。
     *
     * 见过的写法（页面上就这几种，所以够用）：
     *  - `2026-12-20 09:00~11:00`
     *  - `2026-12-20 09:00 - 2026-12-20 11:00`
     *  - `考试时间：2026/12/20 09:00～11:00`
     *
     * 返回 (开始, 结束)，拿不到的那端为 null；整段没有日期就返回 null。
     * 用系统时区解释 —— 教务/超星都按本地时间显示，不做时区换算反而不会错。
     */
    fun parseExamTime(text: String): Pair<Long?, Long?>? {
        if (text.isBlank()) return null
        val match = EXAM_TIME.find(text) ?: return null
        val g = match.groupValues
        val startDate = runCatching { LocalDate.of(g[1].toInt(), g[2].toInt(), g[3].toInt()) }.getOrNull()
            ?: return null
        val start = runCatching {
            LocalDateTime.of(startDate, LocalTime.of(g[4].toInt(), g[5].toInt()))
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }.getOrNull() ?: return null

        // 结束时间：可能带自己的日期，也可能只给时分（跟开始同一天）
        val endTime = g[9].toIntOrNull()?.let { h -> g[10].toIntOrNull()?.let { m -> h to m } }
        val end = if (endTime == null) {
            null
        } else {
            val endDate = if (g[6].isNotBlank() && g[7].isNotBlank() && g[8].isNotBlank()) {
                runCatching { LocalDate.of(g[6].toInt(), g[7].toInt(), g[8].toInt()) }.getOrNull() ?: startDate
            } else {
                startDate
            }
            runCatching {
                LocalDateTime.of(endDate, LocalTime.of(endTime.first, endTime.second))
                    .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            }.getOrNull()
        }
        return start to end
    }

    // ────────────────────────── 作业 ──────────────────────────

    /**
     * 解析作业列表页。
     *
     * @param now 抓取时刻，用于把"剩余90小时37分钟"反推成绝对时间
     */
    fun parseWorks(doc: Document, courseName: String, now: Long): List<ChaoxingWork> {
        return doc.select("li[data]").mapNotNull { li ->
            val title = li.selectFirst(".overHidden2")?.text()?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: li.selectFirst(".right-content p")?.text()?.trim()?.takeIf { it.isNotEmpty() }
                ?: li.attr("aria-label").substringBefore(';').trim().takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null

            val statusText = li.selectFirst(".status")?.text()?.trim().orEmpty()
            val remainText = li.selectFirst(".time")?.text()?.trim().orEmpty()

            ChaoxingWork(
                courseName = courseName,
                title = title,
                status = WorkStatus.of(statusText),
                statusText = statusText,
                remainText = remainText,
                dueAt = parseRemainToDue(remainText, now),
                detailUrl = li.attr("data").takeIf { it.isNotBlank() }
            )
        }
    }

    /** 列表页底部分页：取最大的页码 */
    fun parseTotalPages(doc: Document): Int =
        doc.select("#page li").mapNotNull { it.text().trim().toIntOrNull() }.maxOrNull() ?: 1

    /**
     * 这一页是「暂无作业」的空白列表吗？
     *
     * 必须和「请求失败」区分开：没有作业的课（纯章节测验型课程）返回的就是一个
     * 正常 200 的列表页，页面上只有「暂无作业」四个字，一条 `li[data]` 也没有。
     * 如果把它当失败，会换站重试、最后在诊断页标红「失败」——22 门课里一半都会红，
     * 看起来像接口坏了。
     */
    fun isEmptyWorkList(doc: Document): Boolean =
        doc.text().contains("暂无作业") || doc.text().contains("暂无内容")

    /**
     * 这一页是「暂无考试」的空白页吗？
     *
     * 和 [isEmptyWorkList] 同一个道理：没安排考试的课，考试页会正常返回一个 200 的空页。
     * 不区分开的话，每门没考试的课都会被当成「解析失败」，日志里一片红。
     */
    fun isEmptyExamList(doc: Document): Boolean =
        doc.text().contains("暂无考试") || doc.text().contains("没有考试")

    /**
     * "剩余90小时37分钟" → 绝对截止时间。
     *
     * 列表页只给相对时间，只能"抓取时刻 + 剩余时长"反推，误差秒级。
     * 拿不到（已过期/文案变了）返回 null，由上层当作"时间未知"处理。
     */
    fun parseRemainToDue(remainText: String, now: Long): Long? {
        if (remainText.isBlank() || !remainText.contains("剩余")) return null
        var ms = 0L
        var matched = false
        fun addUnit(raw: String, factor: Long): Boolean {
            val v = raw.toLongOrNull() ?: return false
            val part = runCatching { Math.multiplyExact(v, factor) }.getOrNull() ?: return false
            ms = runCatching { Math.addExact(ms, part) }.getOrNull() ?: return false
            matched = true
            return true
        }
        Regex("""(\d+)\s*天""").find(remainText)?.let {
            if (!addUnit(it.groupValues[1], 86_400_000L)) return null
        }
        Regex("""(\d+)\s*小时""").find(remainText)?.let {
            if (!addUnit(it.groupValues[1], 3_600_000L)) return null
        }
        Regex("""(\d+)\s*分钟""").find(remainText)?.let {
            if (!addUnit(it.groupValues[1], 60_000L)) return null
        }
        Regex("""(\d+)\s*秒""").find(remainText)?.let {
            if (!addUnit(it.groupValues[1], 1_000L)) return null
        }
        return if (matched && ms > 0) runCatching { Math.addExact(now, ms) }.getOrNull() else null
    }
}

/** 从 URL 里取整型 query 参数（大小写都兼容） */
private fun String.longParam(key: String): Long? =
    Regex("""[?&]$key=(\d+)""", RegexOption.IGNORE_CASE)
        .find(this)?.groupValues?.get(1)?.toLongOrNull()
