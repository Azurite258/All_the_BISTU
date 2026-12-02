package com.bistu.allthebistu.data.chaoxing

import org.json.JSONArray
import org.json.JSONObject

/**
 * [SyncReport] 与 JSON 的互转。
 *
 * 单独抽成纯函数（不碰文件、不碰 Context）只为一个原因：**它有单测**。
 * 缓存的失败方式很讨厌——写坏了不会崩，只会让下次启动显示空卡片或者脏数据，
 * 用户根本说不清发生了什么。所以格式转换必须能离线验证。
 *
 * 原则：字段只增不减，缺字段按默认值兜；老版本写下的缓存读出来缺什么就是什么，
 * 不要因为多了一个字段就让整份缓存作废（那等于每次升级都要重新等 25 秒同步）。
 */
object ChaoxingReportCodec {

    /** 格式版本。以后结构大改时用它判断能不能读，小改直接兼容 */
    private const val VERSION = 1

    fun encode(report: SyncReport): String {
        val root = JSONObject()
        root.put("v", VERSION)
        root.put("startedAt", report.startedAt)
        root.put("finishedAt", report.finishedAt)
        report.fatal?.let { root.put("fatal", it) }
        report.unreadNotices?.let { root.put("unreadNotices", it) }
        report.noticeError?.let { root.put("noticeError", it) }
        // 只写 true：老缓存里没有这个字段，读出来默认 false（完整），保持兼容
        if (report.noticeIncomplete) root.put("noticeIncomplete", true)
        report.examError?.let { root.put("examError", it) }

        // 通知条目：老缓存没有这个字段，读出来就是空列表，界面显示「点同步看通知」
        val notices = JSONArray()
        report.notices.forEach { n ->
            notices.put(
                JSONObject().apply {
                    put("id", n.id)
                    put("title", n.title)
                    put("summary", n.summary)
                    put("sender", n.sender)
                    put("timeText", n.timeText)
                    put("publishedAt", n.publishedAt)
                    put("unread", n.unread)
                    n.url?.let { put("url", it) }
                }
            )
        }
        root.put("notices", notices)

        val courses = JSONArray()
        report.courses.forEach { result ->
            val c = JSONObject()
            c.put("courseId", result.course.courseId)
            c.put("classId", result.course.classId)
            c.put("cpi", result.course.cpi)
            c.put("name", result.course.name)
            c.put("teacher", result.course.teacher)
            c.put("retired", result.course.retired)
            result.error?.let { c.put("error", it) }

            val works = JSONArray()
            result.works.forEach { w ->
                works.put(
                    JSONObject().apply {
                        put("courseName", w.courseName)
                        put("title", w.title)
                        put("status", w.status.name)
                        put("statusText", w.statusText)
                        put("remainText", w.remainText)
                        w.dueAt?.let { put("dueAt", it) }
                        w.detailUrl?.let { put("detailUrl", it) }
                    }
                )
            }
            c.put("works", works)
            courses.put(c)
        }
        root.put("courses", courses)

        val exams = JSONArray()
        report.exams.forEach { e ->
            exams.put(
                JSONObject().apply {
                    put("courseName", e.courseName)
                    put("title", e.title)
                    put("statusText", e.statusText)
                    e.startAt?.let { put("startAt", it) }
                    e.endAt?.let { put("endAt", it) }
                    e.url?.let { put("url", it) }
                }
            )
        }
        root.put("exams", exams)

        return root.toString()
    }

    fun decode(json: String): SyncReport? {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        // 校验版本范围与必要字段，防止把空对象 `{}` 或负版本误当有效空报告
        val version = root.optInt("v", -1)
        if (version !in 1..VERSION && !root.has("courses") && !root.has("startedAt")) return null
        if (root.has("v") && version !in 1..VERSION) return null

        val courses = ArrayList<CourseSyncResult>()
        val courseArray = root.optJSONArray("courses") ?: JSONArray()
        for (i in 0 until courseArray.length()) {
            val c = courseArray.optJSONObject(i) ?: continue
            val works = ArrayList<ChaoxingWork>()
            val workArray = c.optJSONArray("works") ?: JSONArray()
            for (j in 0 until workArray.length()) {
                val w = workArray.optJSONObject(j) ?: continue
                works += ChaoxingWork(
                    courseName = w.optString("courseName", c.optString("name", "")),
                    title = w.optString("title", ""),
                    status = runCatching { WorkStatus.valueOf(w.optString("status", "")) }
                        .getOrDefault(WorkStatus.UNKNOWN),
                    statusText = w.optString("statusText", ""),
                    remainText = w.optString("remainText", ""),
                    // 注意用 isNull 判：JSON 里写成 null 的字段 `has()` 也是 true，
                    // 直接 optLong 会得到 0 —— 表现出来就是「1970 年截止」
                    dueAt = w.optNullableLong("dueAt"),
                    detailUrl = w.optNullableString("detailUrl")
                )
            }
            courses += CourseSyncResult(
                course = ChaoxingCourse(
                    courseId = c.optLong("courseId", 0L),
                    classId = c.optLong("classId", 0L),
                    cpi = c.optLong("cpi", 0L),
                    name = c.optString("name", ""),
                    teacher = c.optString("teacher", ""),
                    retired = c.optBoolean("retired", false)
                ),
                works = works,
                error = c.optNullableString("error")
            )
        }

        val exams = ArrayList<ChaoxingExam>()
        val examArray = root.optJSONArray("exams") ?: JSONArray()
        for (i in 0 until examArray.length()) {
            val e = examArray.optJSONObject(i) ?: continue
            exams += ChaoxingExam(
                courseName = e.optString("courseName", ""),
                title = e.optString("title", ""),
                startAt = e.optNullableLong("startAt"),
                endAt = e.optNullableLong("endAt"),
                statusText = e.optString("statusText", ""),
                url = e.optNullableString("url")
            )
        }

        val notices = ArrayList<NoticeItem>()
        val noticeArray = root.optJSONArray("notices") ?: JSONArray()
        for (i in 0 until noticeArray.length()) {
            val n = noticeArray.optJSONObject(i) ?: continue
            notices += NoticeItem(
                id = n.optString("id", ""),
                title = n.optString("title", ""),
                summary = n.optString("summary", ""),
                sender = n.optString("sender", ""),
                timeText = n.optString("timeText", ""),
                publishedAt = n.optLong("publishedAt", 0L),
                unread = n.optBoolean("unread", false),
                url = n.optNullableString("url")
            )
        }

        return SyncReport(
            startedAt = root.optLong("startedAt", 0L),
            finishedAt = root.optLong("finishedAt", 0L),
            courses = courses,
            fatal = root.optNullableString("fatal"),
            unreadNotices = root.optNullableInt("unreadNotices"),
            notices = notices,
            noticeError = root.optNullableString("noticeError"),
            noticeIncomplete = root.optBoolean("noticeIncomplete", false),
            exams = exams,
            examError = root.optNullableString("examError")
        )
    }

    /** 字段存在且非 JSON null / 非空白时才取值，避免 org.json 把 null 转成字面量 "null" */
    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key, "").takeIf { it.isNotBlank() }
    }

    /** 字段存在且为合法数字才取值；JSON 的 null 或非数字串不能被当成 0 */
    private fun JSONObject.optNullableLong(key: String): Long? {
        if (!has(key) || isNull(key)) return null
        return when (val v = opt(key)) {
            is Number -> v.toLong()
            is String -> v.trim().toLongOrNull()
            else -> null
        }
    }

    private fun JSONObject.optNullableInt(key: String): Int? {
        if (!has(key) || isNull(key)) return null
        return when (val v = opt(key)) {
            is Number -> v.toInt()
            is String -> v.trim().toIntOrNull()
            else -> null
        }
    }
}
