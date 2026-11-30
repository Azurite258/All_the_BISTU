package com.bistu.allthebistu.ui.study

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bistu.allthebistu.data.Course
import com.bistu.allthebistu.data.Source
import com.bistu.allthebistu.data.chaoxing.SyncReport
import com.bistu.allthebistu.data.event.EventTag
import com.bistu.allthebistu.data.event.UserEvent
import com.bistu.allthebistu.ui.ai.AiPlanEntryCard
import com.bistu.allthebistu.ui.event.EventTags
import com.bistu.allthebistu.ui.schedule.CourseColors
import com.bistu.allthebistu.ui.schedule.DateUtils
import com.bistu.allthebistu.ui.schedule.ScheduleUiState
import com.bistu.allthebistu.ui.schedule.TERM_START_DATE as TERM_START_OF_TERM
import com.bistu.allthebistu.ui.theme.HyperSpacing
import com.bistu.allthebistu.ui.theme.LocalUiMetrics
import com.bistu.allthebistu.ui.theme.styleCard
import com.bistu.allthebistu.ui.theme.pageBackgroundColor
import java.util.Calendar

/**
 * 学习板块。
 *
 * 这里承接「和学业有关、但不属于课表页面」的东西。
 * 第一版先做最实用的：**今日日程 + 时间线**——
 * 早上打开就能看到今天几点有课、现在上到哪一节、下一节还有多久，
 * 不用再去课表页里找今天那一列。
 *
 * 自定义日程（#9）落地后，会和时间线并排出现在「今日日程」里。
 */
@Composable
fun StudyScreen(
    uiState: ScheduleUiState,
    colorScheme: Int,
    isDark: Boolean,
    /** 用户自己加的日程（本地存储，见 EventStore） */
    events: List<UserEvent> = emptyList(),
    /** 点某条日程 → 打开编辑面板 */
    onEventClick: (UserEvent) -> Unit = {},
    /** 点「AI 学习计划」小卡片 → 进二级页 */
    onOpenAiPlan: () -> Unit = {},
    /** 点「电子课本」小卡片 → 进教材库 */
    onOpenTextbooks: () -> Unit = {},
    /** 教材库里有几本，用来在入口卡上显示 */
    textbookCount: Int = 0,
    /** 点「超星学习通」卡片 → 没登录就进登录页，登录过就就地同步 */
    onOpenChaoxing: () -> Unit = {},
    /** 长按卡片 → 重新登录（换号 / 重新登一次） */
    onReloginChaoxing: () -> Unit = {},
    /** 点卡片上的「查看全部」→ 打开作业/考试/通知清单页 */
    onOpenWorks: () -> Unit = {},
    /** 点「通知未读」数字 → 打开清单页的通知页签 */
    onOpenNotices: () -> Unit = {},
    /** 超星是否已登录（决定卡片副标题） */
    chaoxingLoggedIn: Boolean = false,
    /** 正在同步（卡片显示进度、点不动） */
    chaoxingSyncing: Boolean = false,
    /** 同步进度文案，如「作业：高等数学(2)」 */
    chaoxingProgress: String = "",
    /** 上次同步结果，用来在卡片上列待交作业 */
    chaoxingReport: SyncReport? = null,
    modifier: Modifier = Modifier
) {
    val data = uiState.loadResult?.data
    val source = uiState.loadResult?.source

    // 今天是第几周：和课表页用同一套兜底逻辑，否则两边会显示出不同的周次
    val week = remember(data) {
        data?.let {
            DateUtils.displayWeek(
                termWeeks = it.termWeeks,
                termStartDate = TERM_START_OF_TERM,
                weekRange = it.displayWeekRange
            )
        } ?: 1
    }
    val todayDow = DateUtils.todayDayOfWeek()

    val todayCourses = remember(data, week) {
        data?.courses
            ?.filter { it.isInWeek(week) && it.dayOfWeek == todayDow }
            ?.sortedBy { it.beginSection }
            .orEmpty()
    }

    // 今天命中的自定义日程（重复规则按天展开，见 UserEvent.occursOn）
    val todayEvents = remember(events) {
        val now = System.currentTimeMillis()
        events.filter { it.occursOn(now) }.sortedBy { it.startMinutes }
    }

    // 课程和日程混在同一根时间轴上，按开始时间排；课程用节次换算成分钟
    val agenda = remember(todayCourses, todayEvents) {
        buildList {
            todayCourses.forEach { add(AgendaSlot.CourseSlot(it)) }
            todayEvents.forEach { add(AgendaSlot.EventSlot(it)) }
        }.sortedBy { it.minutes }
    }

    // 学期总周数：教学周给多少算多少，没有教学周就用课程覆盖的最后一周
    val totalWeeks = remember(data) { data?.displayWeekRange?.last ?: 20 }

    // 和课表页共用同一套「课程名 → 色板索引」，两边的颜色才对得上
    val paletteIndex = remember(data) {
        CourseColors.paletteIndexFor(data?.courses?.map { it.name }.orEmpty())
    }

    val nowMinutes = remember { nowMinutes() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(pageBackgroundColor())
            .windowInsetsPadding(WindowInsets.statusBars)
            .verticalScroll(rememberScrollState())
            .padding(
                start = LocalUiMetrics.current.pagePadding,
                end = LocalUiMetrics.current.pagePadding,
                top = 16.dp
            )
    ) {
        Text(
            text = "学习",
            fontSize = LocalUiMetrics.current.titleSize,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = "第 $week 周 · ${weekdayLabel(todayDow)} ${todayLabel()}",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(16.dp))

        when {
            data == null -> HintCard(
                title = "课表还没加载出来",
                body = "去「课表」下拉刷新一下，今日日程会跟着出现"
            )

            else -> {
                // 学期进度 + 学习通数据合成一张卡：两个内容都只有一两行，
                // 各自占一张卡上下堆着看很松散，合并后省一截高度
                SemesterOverviewCard(
                    week = week,
                    totalWeeks = totalWeeks,
                    loggedIn = chaoxingLoggedIn,
                    syncing = chaoxingSyncing,
                    syncProgress = chaoxingProgress,
                    chaoxing = chaoxingReport,
                    onClick = onOpenChaoxing,
                    onOpenNotices = onOpenNotices
                )

                Spacer(Modifier.height(LocalUiMetrics.current.cardGap))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "今日日程",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    if (source == Source.ASSETS) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "示例数据",
                            fontSize = 10.sp,
                            color = Color(0xFFE65100),
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0x1FE65100))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))

                if (agenda.isEmpty()) {
                    // 文案保持 0.20-c 原样：之前改成「今天没有安排…」之后，
                    // 文字变长把这张卡撑得又宽又胖，用户明确说要回原来的说法
                    HintCard(
                        title = "今天没有课",
                        body = "第 $week 周今天是空的，可以安排点自己的事"
                    )
                } else {
                    Column {
                        agenda.forEachIndexed { i, slot ->
                            val isLast = i == agenda.lastIndex
                            when (slot) {
                                is AgendaSlot.CourseSlot -> {
                                    val course = slot.course
                                    TimelineRow(
                                        course = course,
                                        state = stateOf(course, todayCourses, nowMinutes),
                                        colorHex = course.colorHex,
                                        paletteIndex = paletteIndex[course.name],
                                        colorScheme = colorScheme,
                                        isDark = isDark,
                                        isLast = isLast,
                                        nowMinutes = nowMinutes
                                    )
                                }
                                is AgendaSlot.EventSlot -> EventTimelineRow(
                                    event = slot.event,
                                    isLast = isLast,
                                    onClick = { onEventClick(slot.event) }
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(LocalUiMetrics.current.cardGap))

                // 超星学习通：卡片本身就是入口，登录/同步都不再有中间页。
                // 放在 AI 学习计划之上——它是「今天要交什么」的硬信息，优先级高于计划建议
                ChaoxingEntryCard(
                    loggedIn = chaoxingLoggedIn,
                    syncing = chaoxingSyncing,
                    progress = chaoxingProgress,
                    report = chaoxingReport,
                    onClick = onOpenChaoxing,
                    onLongClick = onReloginChaoxing,
                    onOpenWorks = onOpenWorks
                )

                Spacer(Modifier.height(LocalUiMetrics.current.cardGap))

                // AI 学习计划：这里只放一张两行的小入口卡，输入和结果都在二级页。
                // 上一版把键盘、按钮、结果列表全塞进来，把学习页撑得老长，
                // 还和「学期进度」「今日日程」抢注意力（2026-11-04 用户改稿）。
                AiPlanEntryCard(onClick = onOpenAiPlan)

                Spacer(Modifier.height(LocalUiMetrics.current.cardGap))

                // 电子课本：教材是"上课忘带书"的兜底，也放在学习页
                TextbookEntryCard(count = textbookCount, onClick = onOpenTextbooks)
            }
        }

        Spacer(Modifier.height(LocalUiMetrics.current.cardGap))

        // 底部留白要同时躲开「悬浮导航栏」和「未登录提示条」，
        // 只留 100dp 时最后一张卡会被提示条盖住
        Spacer(Modifier.height(180.dp))
    }
}

/**
 * 学习页顶部那张卡：学期进度 + 学习通数据（作业未写 / 通知未读）。
 *
 * 2026-11-26 合并：原来「学期进度」「今天几节课」「作业/通知」三张卡各占一块，
 * 每张都只有一两行内容，上下堆着看很松散。现在**一张卡两段**：
 * 上面一条进度，下面两个数字。学分那三个数字去掉了 —— 那是偶尔查一次的信息，
 * 天天盯着学习页看不值得占位置。
 *
 * 整张卡可点：等同点下面的超星卡（没登录进登录页，登录过就地同步）。
 */
@Composable
private fun SemesterOverviewCard(
    week: Int,
    totalWeeks: Int,
    loggedIn: Boolean,
    syncing: Boolean,
    syncProgress: String,
    chaoxing: SyncReport?,
    onClick: () -> Unit,
    onOpenNotices: () -> Unit = {}
) {
    val colors = MaterialTheme.colorScheme
    val barProgress = (week.toFloat() / totalWeeks.coerceAtLeast(1)).coerceIn(0f, 1f)
    val pending = chaoxing?.pendingCount
    val unread = chaoxing?.unreadNotices

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .styleCard()
            .clickable(enabled = !syncing, onClick = onClick)
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "学期进度",
                fontSize = 13.sp,
                color = colors.onSurfaceVariant
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "第 $week / $totalWeeks 周",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface
            )
        }

        Spacer(Modifier.height(10.dp))

        // 进度条
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(colors.outline.copy(alpha = 0.35f))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(barProgress)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(3.dp))
                    .background(colors.primary)
            )
        }

        Spacer(Modifier.height(16.dp))

        // 两个数字之间用一条竖线分隔，避免并排看不出边界
        Row(verticalAlignment = Alignment.Top) {
            StatBlock(
                value = statText(syncing, pending),
                unit = if (pending == null || syncing) "" else "条",
                label = "作业未写",
                modifier = Modifier.weight(1f)
            )
            StatBlock(
                value = statText(syncing, unread),
                unit = if (unread == null || syncing) "" else "条",
                label = "通知未读",
                // 整张卡是 clickable 的，这里嵌套一层：子级 clickable 先消费事件，
                // 点数字进通知列表，点卡片其他地方还是原来的同步
                modifier = Modifier.weight(1f).clickable(enabled = !syncing, onClick = onOpenNotices)
            )
        }

        Spacer(Modifier.height(10.dp))

        Text(
            text = statsSubtitle(loggedIn, syncing, syncProgress, chaoxing),
            fontSize = 11.sp,
            color = if (chaoxing?.fatal != null && !syncing) colors.error else colors.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** 同步中不显示旧数字（会让人以为已经更新了），用省略号顶住位置别让卡片跳动 */
private fun statText(syncing: Boolean, value: Int?): String = when {
    syncing -> "…"
    value == null -> "—"
    else -> value.toString()
}

private fun statsSubtitle(
    loggedIn: Boolean,
    syncing: Boolean,
    progress: String,
    report: SyncReport?
): String {
    val nearest = report?.nearestDue
    return when {
        syncing -> progress.ifBlank { "正在同步学习通…" }
        // 有缓存就先报数据，别因为「没登录」把已有的数字说成没有
        report == null -> if (loggedIn) "点一下同步学习通" else "登录学习通后自动统计"
        report.fatal != null -> report.fatal
        nearest != null ->
            "最近截止：${nearest.courseName} · ${nearest.remainText.ifBlank { nearest.title }}"
        report.noticeError != null -> "${report.noticeError}，点一下重试"
        else -> "作业都交了"
    }
}

@Composable
private fun StatBlock(
    value: String,
    unit: String,
    label: String,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = value,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = " $unit",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 3.dp)
            )
        }
        Text(
            text = label,
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * 本学期已选学分。
 *
 * 课表里同一门课可能被拆成多个课块（换教室、换周次），
 * 所以先按课程码去重再累加，否则学分会被重复计算。
 * 学分字段是字符串且可能为空，解析不出来就按 0 处理。
 *
 * 2026-11-26 起学习页不再显示学分（用户嫌占地方），这两个函数暂时没了界面调用方，
 * 但单测还在守着它们 —— 之后「我的」页或成绩模块要用就直接接。
 */
internal fun semesterCreditOf(courses: List<Course>): Double =
    courses.distinctBy { it.code.ifBlank { it.name } }
        .sumOf { it.credit.toDoubleOrNull() ?: 0.0 }

/** 去重后的课程门数 */
internal fun distinctCourseCount(courses: List<Course>): Int =
    courses.distinctBy { it.code.ifBlank { it.name } }.size

/** 时间线的一行：左边时间，中间圆点与竖线，右边课程 */
@Composable
private fun TimelineRow(
    course: Course,
    state: ClassState,
    colorHex: String,
    paletteIndex: Int?,
    colorScheme: Int,
    isDark: Boolean,
    isLast: Boolean,
    nowMinutes: Int
) {
    // 时间线上那个小圆点表达的是「这节课现在什么状态」，不是「哪门课」，
    // 所以按状态上色，并且和右侧标签用同一个色源（见 stateColor 里的注释）：
    // 进行中绿、即将开始主题色、已结束灰。还没轮到的课保留课程本色，
    // 否则今天后面几节课全成了灰点，反而分不清是「已结束」还是「还没上」。
    val courseTint = remember(colorHex, course.name, colorScheme, isDark, paletteIndex) {
        CourseColors.backgroundOf(
            originalHex = colorHex,
            courseName = course.name,
            scheme = colorScheme,
            isDark = isDark,
            paletteIndex = paletteIndex
        )
    }
    val dotColor = when (state) {
        ClassState.UPCOMING -> courseTint
        else -> state.stateColor()
    }
    val dimmed = state == ClassState.DONE

    // IntrinsicSize.Min 让轨道列和右侧内容一样高，
    // 竖线用 weight 撑满剩余空间，才不会在两行之间断开一截
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
    ) {
        // 时间列
        Column(
            modifier = Modifier
                .width(52.dp)
                .padding(top = 2.dp)
        ) {
            Text(
                text = course.beginTime,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = if (dimmed) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = "第${course.beginSection}节",
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // 轨道：圆点 + 竖线
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .width(20.dp)
                .fillMaxHeight()
                .padding(top = 6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(if (state == ClassState.RUNNING) 12.dp else 9.dp)
                    .clip(RoundedCornerShape(50))
                    // 不再对「已结束」额外压 alpha：它本来就是灰的，
                    // 再乘 0.35 就淡到看不见，和右侧「已结束」标签也对不上色
                    .background(dotColor)
            )
            if (!isLast) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .weight(1f)
                        .padding(top = 3.dp)
                        .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                )
            }
        }

        Spacer(Modifier.width(10.dp))

        // 课程信息
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = 12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = course.name,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (dimmed) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.onBackground
                )
                Spacer(Modifier.width(8.dp))
                StateChip(state = state, course = course, nowMinutes = nowMinutes)
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = buildString {
                    append("${course.beginTime} – ${course.endTime}")
                    if (course.room.isNotBlank()) append(" · ${course.room}")
                    append(" · ${course.sectionCount} 节")
                },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * 课程状态的强调色。**时间线上的小圆点和右侧状态标签必须共用这一个色源**，
 * 否则两处各写一遍迟早会分叉（改一处忘另一处，颜色就对不上）。
 *
 *  - RUNNING 用固定绿 #2E7D32：主题色里没有「绿」，而「进行中」在中文语境里
 *    默认就该是绿，用主题蓝会跟「即将开始」撞车；
 *  - NEXT 用主题色（默认是蓝），和顶栏按钮、进度条同一套强调色；
 *  - DONE 用 onSurfaceVariant，即次要文字灰。
 *
 * UPCOMING（今天还没轮到、且不是下一节）不走这里——它保留课程本色，
 * 所以调用方要先判掉它。
 */
@Composable
private fun ClassState.stateColor(): Color = when (this) {
    ClassState.RUNNING -> Color(0xFF2E7D32)
    ClassState.NEXT -> MaterialTheme.colorScheme.primary
    ClassState.DONE -> MaterialTheme.colorScheme.onSurfaceVariant
    ClassState.UPCOMING -> MaterialTheme.colorScheme.outline
}

@Composable
private fun StateChip(state: ClassState, course: Course, nowMinutes: Int) {
    val (text, color) = when (state) {
        ClassState.RUNNING -> {
            val left = (minutesOf(course.endTime) ?: nowMinutes) - nowMinutes
            "进行中 · 还剩 ${durationText(left)}" to state.stateColor()
        }
        ClassState.NEXT -> "即将开始" to state.stateColor()
        ClassState.DONE -> "已结束" to state.stateColor()
        ClassState.UPCOMING -> return
    }
    Text(
        text = text,
        fontSize = 10.sp,
        fontWeight = FontWeight.Medium,
        color = color,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

/** 空态 / 提示卡片 */
@Composable
private fun HintCard(title: String, body: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .styleCard()
            .padding(16.dp)
    ) {
        Text(
            text = title,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = body,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// ───────────────────────────────────────────────────────────
// 状态判定
// ───────────────────────────────────────────────────────────

enum class ClassState { DONE, RUNNING, NEXT, UPCOMING }

/**
 * 一节课的当前状态。
 *
 * NEXT 指「今天最近的一节还没开始的课」，只标一节，
 * 否则后面所有课都会挂上「即将开始」，反而看不出重点。
 */
internal fun stateOf(course: Course, todays: List<Course>, nowMinutes: Int): ClassState {
    val start = minutesOf(course.beginTime) ?: return ClassState.UPCOMING
    val end = minutesOf(course.endTime) ?: (start + 45)
    return when {
        nowMinutes > end -> ClassState.DONE
        nowMinutes >= start -> ClassState.RUNNING
        else -> {
            val next = todays
                .filter { (minutesOf(it.beginTime) ?: Int.MAX_VALUE) > nowMinutes }
                .minByOrNull { minutesOf(it.beginTime) ?: Int.MAX_VALUE }
            if (next?.name == course.name && next.beginSection == course.beginSection) {
                ClassState.NEXT
            } else {
                ClassState.UPCOMING
            }
        }
    }
}

/** "08:00" → 480 */
internal fun minutesOf(hhmm: String): Int? {
    val parts = hhmm.split(":")
    if (parts.size != 2) return null
    val h = parts[0].trim().toIntOrNull() ?: return null
    val m = parts[1].trim().toIntOrNull() ?: return null
    if (h !in 0..23 || m !in 0..59) return null
    return h * 60 + m
}

/** 把分钟数说成人话：75 → "1 小时 15 分钟" */
internal fun durationText(minutes: Int): String {
    if (minutes <= 0) return "马上就要"
    return if (minutes >= 60) {
        val h = minutes / 60
        val m = minutes % 60
        if (m == 0) "$h 小时" else "$h 小时 $m 分钟"
    } else {
        "$minutes 分钟"
    }
}

private fun nowMinutes(): Int {
    val c = Calendar.getInstance()
    return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
}

internal fun weekdayLabel(dow: Int): String =
    listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
        .getOrElse(dow - 1) { "周一" }

/** "2026-10-23" → "10-23" */
private fun todayLabel(): String = DateUtils.todayIso().takeLast(5)

// ══════════════════════════════════════════════════════════════
// 自定义日程
// ══════════════════════════════════════════════════════════════

/**
 * 今日时间轴上的一项：课程或自定义日程。
 *
 * [minutes] 只为排序服务——课程是「第几节」，换算出分钟才能和日程混在同一根轴上。
 * 课前那条空档（比如第 5 节到第 6 节之间有午休）不影响排序，因为两边都用开始时刻比。
 */
private sealed class AgendaSlot(val minutes: Int) {
    class CourseSlot(val course: Course) : AgendaSlot(minutesOf(course.beginTime) ?: 0)
    class EventSlot(val event: UserEvent) : AgendaSlot(event.startMinutes)
}

/**
 * 自定义日程在时间线上的样子。
 *
 * 和 [TimelineRow] 共用同一套骨架（52dp 时间列 + 圆点轨道 + 右侧内容），
 * 区别只有两处：圆点用**标签色**（课程那条线表达的是「上没上课」的状态，日程没有状态），
 * 副标题给的是时间区间和标签，且整行可点进编辑。
 */
@Composable
private fun EventTimelineRow(
    event: UserEvent,
    isLast: Boolean,
    onClick: () -> Unit
) {
    val tint = EventTags.colorOf(event.tag)
    // 标签名已经在左边时间列的副行里了，这里不重复，只补时间和重复方式
    val subtitle = buildString {
        append("${event.startClock} – ${event.endClock}")
        if (event.repeat != 0) {
            append(" · ")
            append(com.bistu.allthebistu.data.event.Repeat.nameOf(event.repeat))
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
    ) {
        // 时间列：和课程行同宽同字号，两行并排时左边是对齐的
        Column(
            modifier = Modifier
                .width(52.dp)
                .padding(top = 2.dp)
        ) {
            Text(
                text = event.startClock,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = EventTag.nameOf(event.tag),
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // 轨道
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .width(20.dp)
                .fillMaxHeight()
                .padding(top = 6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(RoundedCornerShape(50))
                    .background(tint)
            )
            if (!isLast) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .weight(1f)
                        .padding(top = 3.dp)
                        .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                )
            }
        }

        Spacer(Modifier.width(10.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = 12.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onClick)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = event.title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(8.dp))
                // 用标签色的小胶囊把它和课程区分开：课程行这里是「进行中 / 已结束」状态
                Text(
                    text = "日程",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = tint,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(tint.copy(alpha = 0.14f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = if (event.note.isBlank()) subtitle else "$subtitle · ${event.note}",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
