package com.bistu.allthebistu.data.auth

import com.bistu.allthebistu.data.CreditCategory
import com.bistu.allthebistu.data.ExamArrangement
import com.bistu.allthebistu.data.StudyReport
import com.bistu.allthebistu.data.chaoxing.ChaoxingCourse
import com.bistu.allthebistu.data.chaoxing.ChaoxingExam
import com.bistu.allthebistu.data.chaoxing.ChaoxingWork
import com.bistu.allthebistu.data.chaoxing.CourseSyncResult
import com.bistu.allthebistu.data.chaoxing.NoticeItem
import com.bistu.allthebistu.data.chaoxing.SyncReport
import com.bistu.allthebistu.data.chaoxing.WorkStatus
import com.bistu.allthebistu.data.card.PortalCardApi
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

/**
 * 本地测试账号（管理员演示用）。
 *
 * 这个账号**完全不触碰学校服务器**：不出网、不建 SSO 会话、不写 Cookie，
 * 登录后所有数据（昵称、学号、一卡通、学业报告）都是本地随机生成的，
 * 只为把界面点亮，方便在没有校园网 / 没有真实身份的时候走完整流程。
 *
 * 开关在 `app/build.gradle.kts` 里：默认**开着**（日常调试要用），
 * 发版给普通用户时加 `-PtestAccount=false` 打包即可，登录页会自动回落到真实 CAS。
 * 以前是这里的常量，改起来容易「打包时忘了改回来」，所以挪进了 BuildConfig。
 */
object TestAccount {

    /** 总开关，来自 BuildConfig（见 build.gradle.kts 的 `-PtestAccount`）。置 false 后 [matches] 恒为 false */
    val ENABLED: Boolean = com.bistu.allthebistu.BuildConfig.TEST_ACCOUNT_ENABLED

    const val ID = "00000000"
    const val PASSWORD = "00000000"

    /** 是否是测试账号的凭据（学号 + 密码都必须是 8 个 0） */
    fun matches(id: String, password: String): Boolean =
        ENABLED && id == ID && password == PASSWORD

    /** 随机出来的一套身份信息 */
    data class Profile(
        val nickname: String,
        val studentNo: String,
        val college: String,
        val major: String,
        val className: String,
    )

    // ────────────────────────────────────────────────────────────
    // 随机素材
    // ────────────────────────────────────────────────────────────

    /**
     * 测试账号的昵称是**固定**的，不再从姓名库里随机拼。
     *
     * 原因：随机拼出来的「张子墨」「王语嫣」这类名字，很容易跟学校里真人重名，
     * 截图发到公开仓库 / README 里会引起误会（2026-10-31 用户要求）。
     * 「雪霁」不是常见姓氏组合，一眼能看出是占位名。
     */
    const val NICKNAME = "雪霁"

    private val COLLEGES = listOf(
        "计算机学院", "信息与通信工程学院", "自动化学院", "机电工程学院",
        "经济管理学院", "理学院", "外国语学院"
    )

    private val MAJORS = listOf(
        "计算机科学与技术", "软件工程", "网络工程", "数据科学与大数据技术",
        "通信工程", "电子信息工程", "自动化", "人工智能"
    )

    private val MERCHANTS = listOf(
        "第一食堂", "第二食堂", "教工餐厅", "校园超市（东区）",
        "图书馆复印", "浴室热水", "水果店", "咖啡厅", "网络中心网费（微信）"
    )

    private fun pick(list: List<String>) = list[Random.nextInt(list.size)]

    // ────────────────────────────────────────────────────────────
    // 超星学习通的虚拟数据
    // ────────────────────────────────────────────────────────────

    /**
     * 造一份结构完整的超星同步结果（测试账号专用）。
     *
     * 为什么要给测试账号也造超星数据：作业列表页、通知列表、学习页那张卡的
     * 「待交 N 条」都要有内容才看得出来对不对。而测试账号没有超星会话，
     * 走真实链路必然拿不到数据，这几个页面就永远只有空态。
     *
     * 覆盖面是刻意配的：
     *  - 未交 3 条（一条今天到期、一条本周内、一条已过截止 → 逾期分组）
     *  - 待互评 / 待批阅各 1 条（验证它们算「未完成」而不是「已完成」）
     *  - 已完成 2 条
     *  - 通知 3 条（2 条未读）
     *  - 考试 2 场（一场未开始、一场已结束）
     *
     * 时间全按「现在」相对算，任何时候打开都合理；每次调用重新生成，
     * 效果等同于点了一次同步。
     */
    fun chaoxingReport(): SyncReport {
        val now = System.currentTimeMillis()
        val hour = 3_600_000L
        val day = 24 * hour
        fun work(course: String, title: String, status: WorkStatus, dueAt: Long?, remain: String) =
            ChaoxingWork(
                courseName = course,
                title = title,
                status = status,
                statusText = status.label,
                remainText = remain,
                dueAt = dueAt
            )
        fun course(id: Long, name: String, teacher: String, works: List<ChaoxingWork>) =
            CourseSyncResult(
                course = ChaoxingCourse(
                    courseId = id,
                    classId = id,
                    cpi = id,
                    name = name,
                    teacher = teacher,
                    retired = false
                ),
                works = works
            )

        val courses = listOf(
            course(
                1001L, "形势与政策(1)", "王老师", listOf(
                    work("形势与政策(1)", "专题四 学习心得", WorkStatus.PENDING, now + 3 * hour, "剩余3小时12分钟"),
                    work("形势与政策(1)", "第一章测验", WorkStatus.DONE, now - 6 * day, "")
                )
            ),
            course(
                1002L, "大学英语(3)", "李老师", listOf(
                    work("大学英语(3)", "Unit 5 词汇自测", WorkStatus.PENDING, now + 2 * day, "剩余2天4小时"),
                    work("大学英语(3)", "写作作业 · 校园生活", WorkStatus.PEER_REVIEW, now - day, ""),
                    work("大学英语(3)", "Unit 4 听力", WorkStatus.DONE, now - 9 * day, "")
                )
            ),
            course(
                1003L, "高等数学(2)", "张老师", listOf(
                    // 已过截止但仍是「未交」→ 列表里进「已过截止」分组，卡片上会提示逾期条数
                    work("高等数学(2)", "第七章 习题", WorkStatus.PENDING, now - day - 2 * hour, "")
                )
            ),
            course(
                1004L, "C语言编程实战A", "陈老师", listOf(
                    work("C语言编程实战A", "实验三 指针与数组", WorkStatus.GRADING, now - 3 * day, "")
                )
            )
        )

        val notices = listOf(
            NoticeItem(
                id = "n1",
                title = "关于本学期期末考试安排的通知",
                summary = "各学院：本学期期末考试将于第 17-18 周进行，具体安排请关注教务系统通知。",
                sender = "教务处",
                timeText = "今天 09:12",
                publishedAt = now - 4 * hour,
                unread = true,
                url = null
            ),
            NoticeItem(
                id = "n2",
                title = "形势与政策(1) 调课通知",
                summary = "本周四第 5-6 节调整到下周二第 3-4 节，教室不变。",
                sender = "王老师",
                timeText = "昨天 16:40",
                publishedAt = now - day,
                unread = true,
                url = null
            ),
            NoticeItem(
                id = "n3",
                title = "图书馆闭馆通知",
                summary = "本周六因设备检修闭馆一天。",
                sender = "图书馆",
                timeText = "11-28 10:30",
                publishedAt = now - 5 * day,
                unread = false,
                url = null
            )
        )

        val exams = listOf(
            ChaoxingExam(
                courseName = "大学英语(3)",
                title = "Unit 5 单元测试",
                startAt = now + 3 * day,
                endAt = now + 3 * day + 2 * hour,
                statusText = "未开始"
            ),
            ChaoxingExam(
                courseName = "高等数学(2)",
                title = "第七章 随堂测",
                startAt = now - 2 * day,
                endAt = now - 2 * day + hour,
                statusText = "已结束"
            )
        )

        return SyncReport(
            startedAt = now - 42_000L,
            finishedAt = now,
            courses = courses,
            unreadNotices = notices.count { it.unread },
            notices = notices,
            exams = exams
        )
    }

    /** 每次登录都换一套随机身份，方便反复测界面 */
    fun newProfile(): Profile {
        val no = buildString {
            append("2022")
            repeat(8) { append(Random.nextInt(0, 10)) }
        }
        return Profile(
            nickname = NICKNAME,
            studentNo = no,
            college = pick(COLLEGES),
            major = pick(MAJORS),
            className = "计科" + Random.nextInt(21, 26) + "-" + Random.nextInt(1, 5) + "班",
        )
    }

    // ────────────────────────────────────────────────────────────
    // 一卡通
    // ────────────────────────────────────────────────────────────

    /**
     * 测试账号的一卡通数据。
     *
     * 余额固定是**正无穷**（界面显示 ∞），其余（本月消费、流水、状态、有效期）
     * 每次打开生活页都重新随机，这样反复进出能看到不同的排版效果。
     */
    fun cardOverview(): PortalCardApi.Overview {
        val now = System.currentTimeMillis()
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)

        val records = (0 until Random.nextInt(6, 11)).map { i ->
            val merchant = pick(MERCHANTS)
            // 网费充值记成收入，其余记成支出
            val isTopUp = merchant.contains("网费")
            val amount: Double = if (isTopUp) {
                Random.nextInt(2, 6) * 20.0
            } else {
                val raw = Random.nextInt(5, 90) + Random.nextDouble()
                -(Math.round(raw * 100) / 100.0)
            }
            PortalCardApi.CardRecord(
                merchant = merchant,
                time = formatter.format(Date(now - i * Random.nextLong(3600_000L, 86_400_000L))),
                amount = amount,
                // 余额是无穷，流水里也保持一致，一眼能看出是测试账号
                balance = Double.POSITIVE_INFINITY,
                rawAmount = Math.abs(amount),
            )
        }

        val topUp = records.firstOrNull { it.amount > 0 }

        return PortalCardApi.Overview(
            balance = Double.POSITIVE_INFINITY,
            monthSpent = Math.round(Random.nextDouble(80.0, 460.0) * 100) / 100.0,
            records = records,
            totalPages = 1,
            log = "测试账号：本地模拟数据，未发起任何真实请求",
            status = "正常",
            expiry = "20" + Random.nextInt(30, 36) + "-0" + Random.nextInt(1, 9) + "-15",
            networkTopUp = topUp?.let {
                PortalCardApi.UtilityTopUp(
                    amount = it.amount,
                    lastTime = it.time,
                    merchant = it.merchant
                )
            },
        )
    }

    // ────────────────────────────────────────────────────────────
    // 学业完成情况
    // ────────────────────────────────────────────────────────────

    private fun round1(v: Double) = Math.round(v * 10) / 10.0

    /** 随机一份学业报告：要求学分固定，已修/已选随机浮动 */
    fun studyReport(): StudyReport {
        val required = 160.0
        val earned = round1(Random.nextDouble(78.0, 132.0))
        val selection = round1(Random.nextDouble(8.0, 26.0))

        val names = listOf("通识教育", "专业教育", "专业拓展", "实践教学", "素质拓展")
        val categories = names.map { name ->
            CreditCategory(
                name = name,
                required = round1(Random.nextDouble(10.0, 55.0)),
                earned = round1(Random.nextDouble(5.0, 40.0)),
                selection = round1(Random.nextDouble(0.0, 8.0)),
            )
        }

        return StudyReport(
            programCode = "2022" + Random.nextInt(100000, 999999),
            creditsRequired = required,
            creditsEarned = earned,
            creditsSelection = selection,
            categories = categories,
            fetchedAt = System.currentTimeMillis(),
        )
    }

    /**
     * 测试账号的假考试安排。
     *
     * 故意排成「还有几天 / 明天 / 今天 / 已考完」四种，截图时能一次看全倒计时的所有形态。
     * 时间按本机时区对齐到整点，不跟着 UTC 漂。
     */
    fun examArrangements(): List<ExamArrangement> {
        fun at(dayOffset: Long, hour: Int, minute: Int = 0): Long {
            val date = java.time.LocalDate.now().plusDays(dayOffset)
            return java.time.LocalDateTime.of(
                date,
                java.time.LocalTime.of(hour, minute)
            ).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        }

        return listOf(
            ExamArrangement(
                courseName = "高等数学(A)Ⅰ",
                examType = "期末考试",
                startAt = at(1, 9),
                endAt = at(1, 11),
                room = "教一楼 301",
                seatNo = "24",
                note = "闭卷，可带计算器",
            ),
            ExamArrangement(
                courseName = "大学英语(一)",
                examType = "期末考试",
                startAt = at(3, 14),
                endAt = at(3, 16),
                room = "教三楼 205",
                seatNo = "07",
                note = "含听力，需自备耳机",
            ),
            ExamArrangement(
                courseName = "程序设计基础",
                examType = "期末考试",
                startAt = at(6, 9, 30),
                endAt = at(6, 11, 30),
                room = "实验楼 B402",
                seatNo = "",
                note = "机考",
            ),
            ExamArrangement(
                courseName = "思想道德与法治",
                examType = "期末考试",
                startAt = at(-2, 15),
                endAt = at(-2, 17),
                room = "教二楼 108",
                seatNo = "31",
            ),
        )
    }
}
