package com.bistu.allthebistu.data.chaoxing

/**
 * 超星学习通的数据模型。
 *
 * 全部字段都来自网页端接口，**没有官方 API**，随时可能因改版失效。
 * 所以这里的原则是：字段尽量少、尽量宽容（解析不出来就当空），
 * 真正的容错逻辑放在 [ChaoxingApi] 里，解析规则集中一处，改版只改那边。
 */

/** 一门课（对应学习通的"课程 + 教学班"） */
data class ChaoxingCourse(
    val courseId: Long,
    val classId: Long,
    val cpi: Long,
    val name: String,
    val teacher: String = "",
    /** isretire：0 正常 / -1 已结课 / 1 已归档 */
    val retired: Boolean = false,
)

/**
 * 作业状态。列表页给的是中文文本，繁简混用，这里做一次归一。
 */
enum class WorkStatus(val label: String) {
    PENDING("未交"),
    PEER_REVIEW("待互评"),
    GRADING("待批阅"),
    DONE("已完成"),
    UNKNOWN("未知");

    companion object {
        fun of(raw: String): WorkStatus = when (raw.trim()) {
            "未交", "未提交", "待提交" -> PENDING
            "待互评", "待互評" -> PEER_REVIEW
            "待批阅", "待批閱", "待批改" -> GRADING
            "已完成", "已批改", "已互评", "已互評", "已提交" -> DONE
            else -> UNKNOWN
        }
    }
}

/** 一条作业 */
data class ChaoxingWork(
    val courseName: String,
    val title: String,
    val status: WorkStatus,
    /** 原始状态文本，诊断时看这个比看枚举有用 */
    val statusText: String,
    /** "剩余90小时37分钟"，已过期或拿不到时为空 */
    val remainText: String,
    /** 由「抓取时刻 + 剩余时长」反推的截止时间；推不出来为 null */
    val dueAt: Long?,
    /** 作业详情页直链（含 workId / answerId） */
    val detailUrl: String? = null,
) {
    /**
     * 「忽略这条作业」用的稳定键：课程名 + 标题。
     *
     * 不用 detailUrl：接口有时候不给链接（未开放、解析失败），而同一个 workId
     * 在列表页和详情页还可能不同。课程 + 标题跨多次同步是稳定的，
     * 老师重发同名作业时最坏情况是「两条一起被忽略」，比「忽略不生效」可接受。
     */
    val ignoreKey: String get() = courseName + '\u0001' + title
}

/** 单门课的同步结果；[error] 非空表示这门课失败了，但不影响其它课 */
data class CourseSyncResult(
    val course: ChaoxingCourse,
    val works: List<ChaoxingWork> = emptyList(),
    val error: String? = null,
)

/**
 * 一场考试。
 *
 * 和作业不同，考试的时间点是**绝对时间**（开始/结束），不是「剩余 X 小时」，
 * 所以能直接用来排提醒、算倒计时。拿不到时间就留 null，界面按「时间未知」处理。
 */
data class ChaoxingExam(
    val courseName: String,
    val title: String,
    /** 开考时刻；拿不到为 null */
    val startAt: Long? = null,
    /** 截止/收卷时刻 */
    val endAt: Long? = null,
    /** 原始状态文本（未开始 / 进行中 / 已结束 / 待批阅…） */
    val statusText: String = "",
    /** 考试入口直链 */
    val url: String? = null,
)

/**
 * 一条通知（学习通信箱）。
 *
 * 字段来源没有官方文档，是从列表 JSON 里按常见键名兜底取的；
 * 缺字段就留空，界面上不显示那一块，绝不能因为某个键名变了就整条丢掉。
 */
data class NoticeItem(
    val id: String = "",
    val title: String = "",
    /** 正文摘要（接口可能只给截断的正文，没有详情接口时不强求全文） */
    val summary: String = "",
    val sender: String = "",
    /** 发布时间的原始文本，如 "2026-11-28 10:30" 或毫秒时间戳字符串 */
    val timeText: String = "",
    /** 解析出来的时间戳；0 = 时间格式没认出来 */
    val publishedAt: Long = 0L,
    val unread: Boolean = false,
    /** 通知详情直链（有就用内置 WebView 打开，没有就只展示摘要） */
    val url: String? = null,
)

/** 通知列表的一页（学习通信箱 = 超星「通知中心」） */
data class NoticePage(
    /** 这一页拿到几条 */
    val count: Int,
    /** 其中未读几条 */
    val unread: Int,
    /** 翻下一页要带回去的游标 */
    val lastGetId: String = "",
    /** 这一页的通知条目（只数未读时不用，列表页要用） */
    val items: List<NoticeItem> = emptyList(),
)

/** 一次完整同步的结果，直接喂给学习页卡片 */
data class SyncReport(
    val startedAt: Long,
    val finishedAt: Long,
    val courses: List<CourseSyncResult> = emptyList(),
    val fatal: String? = null,
    val log: List<String> = emptyList(),
    /** 学习通信箱未读通知数；null = 没拉到（接口挂了 / 没登录），界面显示「—」 */
    val unreadNotices: Int? = null,
    /** 通知条目（最多 [ChaoxingApi.MAX_NOTICE_PAGES] 页），供通知列表页展示 */
    val notices: List<NoticeItem> = emptyList(),
    /** 通知拉取失败的简短原因，不含在 fatal 里——通知失败不该否定作业结果 */
    val noticeError: String? = null,
    /**
     * 通知列表是否只拿到一部分（后续页请求/解析失败）。
     *
     * 和 [noticeError] 分开：拿到第一页仍然有内容可看，不该整份作废；
     * 但它**不是完整快照**，不能直接覆盖上次更完整的缓存。
     */
    val noticeIncomplete: Boolean = false,
    /** 考试（单独一趟拉取，见 ChaoxingApi.fetchExamsFor） */
    val exams: List<ChaoxingExam> = emptyList(),
    /** 考试拉取失败原因；null 表示从没拉过 */
    val examError: String? = null,
) {
    val workCount: Int get() = courses.sumOf { it.works.size }

    val pendingCount: Int
        get() = courses.sumOf { r -> r.works.count { it.status == WorkStatus.PENDING } }

    val failedCourses: Int get() = courses.count { it.error != null }

    /** 最近一个还没截止的待交作业 */
    val nearestDue: ChaoxingWork?
        get() = courses.flatMap { it.works }
            .filter { it.status == WorkStatus.PENDING && it.dueAt != null }
            .minByOrNull { it.dueAt!! }

    /**
     * 全部待交作业，按截止时间升序，**没有截止时间的排最后**。
     *
     * 派生属性而不是另存一份：卡片、清单页、提醒三处都要按同一个顺序看，
     * 各写一遍迟早会不一致（卡片按一种排、清单按另一种排，用户会以为数据错了）。
     */
    val pendingWorks: List<ChaoxingWork>
        get() = courses.flatMap { it.works }
            .filter { it.status == WorkStatus.PENDING }
            .sortedWith(compareBy(nullsLast()) { it.dueAt })

    /** 全部作业（含已交），清单页「全部」页签用，同样按截止时间排 */
    val allWorks: List<ChaoxingWork>
        get() = courses.flatMap { it.works }
            .sortedWith(compareBy(nullsLast()) { it.dueAt })

    /** 已过截止时间但状态还是「未交」的条数 —— 只用于提示，不做强判断 */
    val overdueCount: Int
        get() {
            val now = System.currentTimeMillis()
            return pendingWorks.count { it.dueAt != null && it.dueAt < now }
        }

    /** 考试按开考时间升序，没时间的垫底 */
    val sortedExams: List<ChaoxingExam>
        get() = exams.sortedWith(compareBy(nullsLast()) { it.startAt })

    /**
     * 去掉用户手动忽略的作业，返回一份**新的报告**（不修改原对象）。
     *
     * 玩法是「展示层过滤」：同步、缓存、编解码都还按完整数据走，
     * 只有界面看的那份少几条。这样取消忽略（或换个账号）时数据还在，
     * 不需要重新同步一次 20 门课。
     */
    fun withoutIgnored(ignored: Set<String>): SyncReport {
        if (ignored.isEmpty()) return this
        val kept = courses.map { course ->
            val works = course.works.filterNot { it.ignoreKey in ignored }
            if (works.size == course.works.size) course else course.copy(works = works)
        }
        return copy(courses = kept)
    }
}
