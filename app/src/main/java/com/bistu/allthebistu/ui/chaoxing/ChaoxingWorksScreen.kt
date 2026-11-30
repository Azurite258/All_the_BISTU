package com.bistu.allthebistu.ui.chaoxing

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bistu.allthebistu.data.chaoxing.ChaoxingExam
import com.bistu.allthebistu.data.chaoxing.ChaoxingWork
import com.bistu.allthebistu.data.chaoxing.SyncReport
import com.bistu.allthebistu.data.chaoxing.WorkStatus
import com.bistu.allthebistu.ui.theme.LocalUiMetrics
import com.bistu.allthebistu.ui.theme.pageBackgroundColor
import com.bistu.allthebistu.ui.theme.styleCard
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * 学习通作业/考试清单。
 *
 * **为什么需要这一页**：学习页那张卡片顶多列 3 条待交，剩下的只能显示
 * 「还有 20 条待交…」——看得见数字、看不到内容，等于没给。23 条待交作业里
 * 知道自己还差哪些，才是这个 App 最该解决的问题。
 *
 * 按截止时间自动分组（已过截止 / 今天 / 明天 / 本周内 / 更晚 / 无截止），
 * 点一条直接在内置 WebView 里打开超星详情页，看到就去写，不用再去学习通里翻。
 */
@Composable
fun ChaoxingWorksScreen(
    report: SyncReport?,
    loggedIn: Boolean,
    syncing: Boolean,
    syncProgress: String,
    examSyncing: Boolean,
    onBack: () -> Unit,
    onSync: () -> Unit,
    onSyncExams: () -> Unit,
    onOpenWork: (ChaoxingWork) -> Unit,
    onOpenExam: (ChaoxingExam) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val metrics = LocalUiMetrics.current
    var tab by rememberSaveable { mutableStateOf(0) }
    var onlyPending by rememberSaveable { mutableStateOf(true) }
    val now = remember(report) { System.currentTimeMillis() }

    // 系统返回键 = 顶栏的「← 返回」。少了这一行，在清单页按返回会直接退出 App
    // （另外两个二级页 AiPlanScreen / TextbookLibraryScreen 也是这么处理的）
    BackHandler(onBack = onBack)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(pageBackgroundColor())
            .windowInsetsPadding(WindowInsets.statusBars)
    ) {
        // ── 顶栏 ──
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 4.dp)
        ) {
            Text(
                text = "← 返回",
                fontSize = 13.sp,
                color = colors.onBackground,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onBack)
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            )
            Text(
                text = "超星学习通",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onBackground,
                modifier = Modifier.align(Alignment.Center)
            )
            Text(
                text = if (syncing || examSyncing) "同步中…" else "同步",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = if (syncing || examSyncing) colors.onSurfaceVariant else colors.primary,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = !syncing && !examSyncing) {
                        if (tab == 0) onSync() else onSyncExams()
                    }
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            )
        }

        // 同步进度单独一行：只在同步时出现，不挤占列表
        if (syncing || examSyncing) {
            Text(
                text = syncProgress.ifBlank { "正在同步…" },
                fontSize = 11.sp,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = metrics.pagePadding, end = metrics.pagePadding, bottom = 6.dp)
            )
        }

        // ── 页签 ──
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = metrics.pagePadding),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TabChip(
                text = "作业 ${report?.pendingCount ?: 0}",
                selected = tab == 0,
                onClick = { tab = 0 }
            )
            Spacer(Modifier.width(8.dp))
            TabChip(
                text = "考试 ${report?.exams?.size ?: 0}",
                selected = tab == 1,
                onClick = { tab = 1 }
            )
        }

        Spacer(Modifier.height(10.dp))

        when {
            report == null || report.fatal != null -> EmptyState(
                title = if (!loggedIn) "还没登录学习通" else "还没有数据",
                body = report?.fatal ?: "点右上角「同步」拉一次，之后每次打开都会先显示上次结果",
                action = if (loggedIn) "立即同步" to onSync else null
            )

            tab == 0 -> WorksList(
                report = report,
                now = now,
                onlyPending = onlyPending,
                onTogglePending = { onlyPending = it },
                onOpenWork = onOpenWork
            )

            else -> ExamsList(
                report = report,
                examSyncing = examSyncing,
                onSyncExams = onSyncExams,
                onOpenExam = onOpenExam
            )
        }
    }
}

@Composable
private fun TabChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Text(
        text = text,
        fontSize = 13.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color = if (selected) colors.onPrimary else colors.onSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) colors.primary else colors.onSurface.copy(alpha = 0.06f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    )
}

// ────────────────────────────── 作业 ──────────────────────────────

@Composable
private fun WorksList(
    report: SyncReport,
    now: Long,
    onlyPending: Boolean,
    onTogglePending: (Boolean) -> Unit,
    onOpenWork: (ChaoxingWork) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val metrics = LocalUiMetrics.current
    val works = if (onlyPending) report.pendingWorks else report.allWorks

    // 分组：同一个桶连续排在一起，靠 [DueBucket.ordinal] 排序
    val grouped = remember(works, now) {
        works.groupBy { bucketOf(it.dueAt, now) }
            .toSortedMap(compareBy { it.ordinal })
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = metrics.pagePadding,
            end = metrics.pagePadding,
            bottom = 40.dp
        ),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            // 筛选：默认只看未交 —— 已交的作业对「我还有啥没写」这个问题是噪音
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(bottom = 4.dp)
            ) {
                FilterText("待交 ${report.pendingCount}", onlyPending) { onTogglePending(true) }
                Spacer(Modifier.width(10.dp))
                FilterText("全部 ${report.workCount}", !onlyPending) { onTogglePending(false) }
                Spacer(Modifier.weight(1f))
                if (report.overdueCount > 0) {
                    Text(
                        text = "${report.overdueCount} 条已逾期",
                        fontSize = 11.sp,
                        color = Color(0xFFC62828)
                    )
                }
            }
        }

        if (works.isEmpty()) {
            item {
                HintCard(
                    title = if (onlyPending) "没有待交作业" else "一条作业都没有",
                    body = if (onlyPending) "都交完了，或者这门课本来就没作业" else "同步一下试试"
                )
            }
        }

        grouped.forEach { (bucket, list) ->
            item(key = "header-${bucket.name}") {
                Text(
                    text = "${bucket.label} · ${list.size}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (bucket == DueBucket.OVERDUE) Color(0xFFC62828) else colors.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                )
            }
            // key 里必须带下标：同一门课的两条作业标题和截止时间完全可能一模一样
            // （老师重发、复制作业、或者两条都推不出截止时间 → dueAt 都是 null）。
            // 只按内容拼 key 会撞 key，LazyColumn 会直接抛 IllegalArgumentException 整页崩掉
            itemsIndexed(list, key = { index, _ -> "${bucket.name}#$index" }) { _, work ->
                WorkRow(work = work, now = now, onClick = { onOpenWork(work) })
            }
        }
    }
}

@Composable
private fun WorkRow(work: ChaoxingWork, now: Long, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val done = work.status == WorkStatus.DONE
    val overdue = !done && work.dueAt != null && work.dueAt < now

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .styleCard()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = work.courseName,
                fontSize = 11.sp,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Spacer(Modifier.width(8.dp))
            StatusChip(work.status)
            Spacer(Modifier.weight(1f))
            Text(
                text = "›",
                fontSize = 15.sp,
                color = colors.onSurfaceVariant.copy(alpha = 0.6f)
            )
        }
        Spacer(Modifier.height(3.dp))
        Text(
            text = work.title.ifBlank { "（无标题作业）" },
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = if (done) colors.onSurfaceVariant else colors.onSurface,
            textDecoration = if (done) TextDecoration.LineThrough else null,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = dueText(work.dueAt, now, work.remainText),
            fontSize = 11.sp,
            color = if (overdue) Color(0xFFC62828) else colors.onSurfaceVariant
        )
    }
}

@Composable
private fun StatusChip(status: WorkStatus) {
    val (text, color) = when (status) {
        WorkStatus.PENDING -> "未交" to Color(0xFFE65100)
        WorkStatus.PEER_REVIEW -> "待互评" to MaterialTheme.colorScheme.primary
        WorkStatus.GRADING -> "待批阅" to MaterialTheme.colorScheme.primary
        WorkStatus.DONE -> "已完成" to Color(0xFF2E7D32)
        WorkStatus.UNKNOWN -> "未知" to MaterialTheme.colorScheme.onSurfaceVariant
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

// ────────────────────────────── 考试 ──────────────────────────────

@Composable
private fun ExamsList(
    report: SyncReport,
    examSyncing: Boolean,
    onSyncExams: () -> Unit,
    onOpenExam: (ChaoxingExam) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val metrics = LocalUiMetrics.current
    val exams = report.sortedExams

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = metrics.pagePadding,
            end = metrics.pagePadding,
            bottom = 40.dp
        ),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (exams.isEmpty()) {
            item {
                HintCard(
                    title = if (examSyncing) "正在查考试…" else "还没有考试安排",
                    body = report.examError ?: "点这里查一次（逐门课问一遍，二十来秒）",
                    onClick = if (examSyncing) null else onSyncExams
                )
            }
        }
        // 同上：考试标题重复（同一门课两场「期末考试」）且 startAt 都可能为 null，key 里带下标
        itemsIndexed(exams, key = { index, _ -> "exam#$index" }) { _, exam ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .styleCard()
                    .clickable(enabled = exam.url != null) { onOpenExam(exam) }
                    .padding(horizontal = 14.dp, vertical = 12.dp)
            ) {
                Text(
                    text = exam.courseName,
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = exam.title.ifBlank { "（未命名考试）" },
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = examTimeText(exam),
                    fontSize = 11.sp,
                    color = if (exam.statusText.contains("进行中")) colors.primary else colors.onSurfaceVariant
                )
            }
        }
    }
}

// ────────────────────────────── 小件 ──────────────────────────────

@Composable
private fun FilterText(text: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Text(
        text = text,
        fontSize = 12.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color = if (selected) colors.primary else colors.onSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    )
}

@Composable
private fun HintCard(title: String, body: String, onClick: (() -> Unit)? = null) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .styleCard()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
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

@Composable
private fun EmptyState(title: String, body: String, action: Pair<String, () -> Unit>?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(LocalUiMetrics.current.pagePadding)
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
        if (action != null) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = action.first,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = action.second)
                    .padding(vertical = 4.dp)
            )
        }
    }
}

// ────────────────────────────── 时间 ──────────────────────────────

/** 作业按截止时间分到哪个桶里 */
internal enum class DueBucket(val label: String) {
    OVERDUE("已过截止"),
    TODAY("今天"),
    TOMORROW("明天"),
    WEEK("本周内"),
    LATER("更晚"),
    NONE("没有截止时间"),
}

/**
 * 判断一条作业落在哪个时间桶。
 *
 * 用「日历日相差」而不是「毫秒相差」：晚上 23:50 截止的作业，
 * 从现在算只有 10 分钟，但它仍然是「今天」，不是「本周内」——
 * 按毫秒算会把它分到下一个桶里，看着就错位了。
 */
internal fun bucketOf(dueAt: Long?, now: Long): DueBucket {
    if (dueAt == null) return DueBucket.NONE
    if (dueAt < now) return DueBucket.OVERDUE
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val due = Instant.ofEpochMilli(dueAt).atZone(zone).toLocalDate()
    val days = ChronoUnit.DAYS.between(today, due)
    return when {
        days <= 0L -> DueBucket.TODAY
        days == 1L -> DueBucket.TOMORROW
        days <= 7L -> DueBucket.WEEK
        else -> DueBucket.LATER
    }
}

private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")
private val DATE_CLOCK = DateTimeFormatter.ofPattern("MM-dd HH:mm")

/** 「今天 23:59」/「明天 08:00」/「12-05 23:59」；没有截止时间就退回去用接口给的相对时间 */
internal fun dueText(dueAt: Long?, now: Long, remainText: String): String {
    if (dueAt == null) return remainText.ifBlank { "没有截止时间" }
    val zone = ZoneId.systemDefault()
    val due = Instant.ofEpochMilli(dueAt).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val days = ChronoUnit.DAYS.between(today, due.toLocalDate())
    val body = if (days in 0L..1L) due.format(CLOCK) else due.format(DATE_CLOCK)
    // 已逾期要说「已于」，光写「今天 07:52 截止」会让人以为还来得及
    return when {
        dueAt < now -> "已于 $body 截止"
        days == 0L -> "今天 $body 截止"
        days == 1L -> "明天 $body 截止"
        else -> "$body 截止"
    }
}

private fun examTimeText(exam: ChaoxingExam): String {
    val start = exam.startAt ?: return exam.statusText.ifBlank { "时间未知" }
    val zone = ZoneId.systemDefault()
    val startText = Instant.ofEpochMilli(start).atZone(zone).format(DATE_CLOCK)
    val endText = exam.endAt?.let { Instant.ofEpochMilli(it).atZone(zone).format(CLOCK) }
    val range = if (endText != null) "$startText – $endText" else startText
    return if (exam.statusText.isBlank()) "考试时间 $range" else "$range · ${exam.statusText}"
}
