package com.bistu.allthebistu.ui.chaoxing

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bistu.allthebistu.data.ExamArrangement
import com.bistu.allthebistu.data.chaoxing.ChaoxingExam
import com.bistu.allthebistu.data.chaoxing.ChaoxingWork
import com.bistu.allthebistu.data.chaoxing.NoticeItem
import com.bistu.allthebistu.data.chaoxing.SyncReport
import com.bistu.allthebistu.data.chaoxing.WorkStatus
import com.bistu.allthebistu.data.examCountdownText
import com.bistu.allthebistu.data.examPlaceText
import com.bistu.allthebistu.data.examWhenText
import com.bistu.allthebistu.ui.theme.CardChevron
import com.bistu.allthebistu.ui.theme.CardSpec
import com.bistu.allthebistu.ui.theme.LocalUiMetrics
import com.bistu.allthebistu.ui.theme.cardPadding
import com.bistu.allthebistu.ui.theme.pageBackgroundColor
import com.bistu.allthebistu.ui.theme.styleCard
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * 学习通作业 / 考试清单。
 *
 * **为什么需要这一页**：学习页那张卡片顶多列 3 条待交，剩下的只能显示
 * 「还有 20 条待交…」——看得见数字、看不到内容，等于没给。23 条待交作业里
 * 知道自己还差哪些，才是这个 App 最该解决的问题。
 *
 * 两个页签的数据源是**两套**（2026-11-30 用户定的口径）：
 *  - 「作业」= 超星（含它那个叫「考试」的任务型条目），按截止时间分组
 *  - 「考试」= **教务系统的真实考试安排**（哪天几点、哪个教室、几号座位、还有几天），
 *    超星那几场考试作为第二段挂在下面，因为它本质还是作业
 */
@Composable
fun ChaoxingWorksScreen(
    report: SyncReport?,
    loggedIn: Boolean,
    syncing: Boolean,
    syncProgress: String,
    examSyncing: Boolean,
    /** 教务考试安排 */
    jwxtExams: List<ExamArrangement>,
    jwxtExamsLoading: Boolean,
    jwxtExamsError: String?,
    jwxtExamsFetchedAt: Long,
    /** 教务是否已登录（没登录时只提示去登录，不显示「没有考试」） */
    jwxtLoggedIn: Boolean,
    onBack: () -> Unit,
    onSync: () -> Unit,
    onSyncExams: () -> Unit,
    onRefreshJwxtExams: () -> Unit,
    onOpenWork: (ChaoxingWork) -> Unit,
    onOpenExam: (ChaoxingExam) -> Unit,
    /** 点通知 → 有链接就开内置 WebView */
    onOpenNotice: (NoticeItem) -> Unit = {},
    /** 已忽略的作业条数（只在筛选行上显示一个「恢复」入口） */
    ignoredCount: Int = 0,
    /** 长按确认后忽略这条作业 */
    onIgnoreWork: (ChaoxingWork) -> Unit = {},
    /** 一次性恢复所有被忽略的作业 */
    onRestoreIgnored: () -> Unit = {},
    /** 进页面时定位到哪个页签：0 作业 / 1 考试 / 2 通知（学习页「通知未读」点进来用 2） */
    initialTab: Int = 0,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val metrics = LocalUiMetrics.current
    var tab by rememberSaveable(initialTab) { mutableStateOf(initialTab.coerceIn(0, 2)) }
    // 三档筛选：全部 / 未完成 / 已完成。默认「未完成」——
    // 用户点进作业列表就是为了看「还有啥要交」，已交的对他只是噪音
    var workFilter by rememberSaveable { mutableStateOf(WorkFilter.PENDING) }
    // 倒计时按分钟走：打开着这一页跨过零点时，「明天」要自己变成「今天」
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            now = System.currentTimeMillis()
        }
    }
    val busy = when (tab) {
        0 -> syncing
        1 -> jwxtExamsLoading
        else -> syncing // 通知跟着超星同步一起刷新
    }

    // 第一次切到「考试」页签时自动拉一次；缓存超过 6 小时也重拉。
    // 不做成「每次进页面都拉」：这个接口要 1~4 个试探请求，没必要每次都打。
    // 上一次失败就不自动重试 —— 接口坏了的时候每次进页面都发 4 个请求纯属浪费，
    // 这种情况让用户点提示卡里的「再查一次」。
    LaunchedEffect(tab, jwxtExamsFetchedAt) {
        val stale = jwxtExamsFetchedAt <= 0L ||
            System.currentTimeMillis() - jwxtExamsFetchedAt > 6 * 3_600_000L
        if (tab == 1 && jwxtLoggedIn && stale && !jwxtExamsLoading && jwxtExamsError == null) {
            onRefreshJwxtExams()
        }
    }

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
                text = "作业与考试",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onBackground,
                modifier = Modifier.align(Alignment.Center)
            )
            Text(
                text = if (busy) "同步中…" else "同步",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = if (busy) colors.onSurfaceVariant else colors.primary,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .clip(RoundedCornerShape(10.dp))
                    // 「作业/通知」刷超星，「考试」刷教务（超星考试另有小按钮）
                    .clickable(enabled = !busy) {
                        if (tab == 1) onRefreshJwxtExams() else onSync()
                    }
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            )
        }

        // 同步进度单独一行：只在同步时出现，不挤占列表
        if (syncing || examSyncing || jwxtExamsLoading) {
            Text(
                // 教务考试和超星各走一条线，进度文案别串味儿
                text = if (jwxtExamsLoading && !syncing && !examSyncing) {
                    "正在拉考试安排…"
                } else {
                    syncProgress.ifBlank { "正在同步…" }
                },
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
                // 考试 = 教务的场次 + 超星那几场，两个来源都是用户眼里的「要考试了」
                text = "考试 ${jwxtExams.size + (report?.exams?.size ?: 0)}",
                selected = tab == 1,
                onClick = { tab = 1 }
            )
            Spacer(Modifier.width(8.dp))
            TabChip(
                text = "通知 ${report?.unreadNotices ?: 0}",
                selected = tab == 2,
                onClick = { tab = 2 }
            )
        }

        Spacer(Modifier.height(10.dp))

        when {
            // 作业页签才受超星同步状态约束；考试页签主体是教务数据，
            // 超星没登录也不该把它挡掉
            tab == 0 && (report == null || report.fatal != null) -> EmptyState(
                title = if (!loggedIn) "还没登录学习通" else "还没有数据",
                body = report?.fatal ?: "点右上角「同步」拉一次，之后每次打开都会先显示上次结果",
                action = if (loggedIn) "立即同步" to onSync else null,
                // 这个空态直接挂在 Box 里（不在 LazyColumn 的 contentPadding 里），得自己补页面留白
                modifier = Modifier.padding(metrics.pagePadding)
            )

            tab == 0 -> WorksList(
                report = requireNotNull(report),
                now = now,
                filter = workFilter,
                onFilterChange = { workFilter = it },
                onOpenWork = onOpenWork,
                ignoredCount = ignoredCount,
                onIgnore = onIgnoreWork,
                onRestoreIgnored = onRestoreIgnored
            )

            tab == 1 -> ExamsList(
                report = report,
                now = now,
                exams = jwxtExams,
                loading = jwxtExamsLoading,
                error = jwxtExamsError,
                fetchedAt = jwxtExamsFetchedAt,
                jwxtLoggedIn = jwxtLoggedIn,
                chaoxingExamSyncing = examSyncing,
                onRefreshJwxt = onRefreshJwxtExams,
                onSyncChaoxing = onSyncExams,
                onOpenExam = onOpenExam
            )

            else -> NoticesList(
                notices = report?.notices.orEmpty(),
                error = report?.noticeError,
                loggedIn = loggedIn,
                syncing = syncing,
                onSync = onSync,
                onOpenNotice = onOpenNotice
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
    filter: WorkFilter,
    onFilterChange: (WorkFilter) -> Unit,
    onOpenWork: (ChaoxingWork) -> Unit,
    ignoredCount: Int,
    onIgnore: (ChaoxingWork) -> Unit,
    onRestoreIgnored: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val metrics = LocalUiMetrics.current
    // 长按弹出的「忽略这条作业？」——只在这一页里待着，不动全局状态
    var confirmIgnore by remember { mutableStateOf<ChaoxingWork?>(null) }
    val all = report.allWorks
    // 「已完成」只认 DONE；待互评 / 待批阅 / 未知都还算没结束
    val done = all.filter { it.status == WorkStatus.DONE }
    val pending = all.filter { it.status != WorkStatus.DONE }
    val works = when (filter) {
        WorkFilter.PENDING -> pending
        WorkFilter.DONE -> done
        WorkFilter.ALL -> all
    }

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
                FilterText("未完成 ${pending.size}", filter == WorkFilter.PENDING) { onFilterChange(WorkFilter.PENDING) }
                Spacer(Modifier.width(8.dp))
                FilterText("已完成 ${done.size}", filter == WorkFilter.DONE) { onFilterChange(WorkFilter.DONE) }
                Spacer(Modifier.width(8.dp))
                FilterText("全部 ${all.size}", filter == WorkFilter.ALL) { onFilterChange(WorkFilter.ALL) }
                Spacer(Modifier.weight(1f))
                if (report.overdueCount > 0) {
                    Text(
                        text = "${report.overdueCount} 条已逾期",
                        fontSize = CardSpec.metaSize,
                        color = Color(0xFFC62828)
                    )
                }
                // 忽略是不可见的操作，必须留一条「找回来」的路，否则用户误触就再也看不到那条作业
                if (ignoredCount > 0) {
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "已忽略 $ignoredCount · 恢复",
                        fontSize = CardSpec.metaSize,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onRestoreIgnored)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }

        if (works.isEmpty()) {
            item {
                HintCard(
                    title = when (filter) {
                        WorkFilter.PENDING -> "没有未完成的作业"
                        WorkFilter.DONE -> "还没有已完成的作业"
                        WorkFilter.ALL -> "一条作业都没有"
                    },
                    body = when (filter) {
                        WorkFilter.PENDING -> "都交完了，或者这门课本来就没作业"
                        WorkFilter.DONE -> "交过之后会自动出现在这里"
                        WorkFilter.ALL -> "点右上角「同步」拉一次"
                    }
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
                WorkRow(
                    work = work,
                    now = now,
                    onClick = { onOpenWork(work) },
                    onLongClick = { confirmIgnore = work }
                )
            }
        }
    }

    // 长按 → 确认是否忽略。用系统对话框而不是底部弹层：这里只有一个二选一，
    // 弹层反而要用户再滑一下，反而更慢
    confirmIgnore?.let { work ->
        AlertDialog(
            onDismissRequest = { confirmIgnore = null },
            title = {
                Text(
                    text = "忽略这条作业？",
                    fontSize = CardSpec.titleSize,
                    fontWeight = FontWeight.SemiBold
                )
            },
            text = {
                Text(
                    text = "「${work.title.ifBlank { work.courseName }}」会从列表和待交数量里隐藏。\n" +
                        "同步回来的数据本身不受影响，筛选行右边的「已忽略」可以随时恢复。",
                    fontSize = CardSpec.bodySize,
                    lineHeight = 20.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onIgnore(work)
                    confirmIgnore = null
                }) { Text("忽略") }
            },
            dismissButton = {
                TextButton(onClick = { confirmIgnore = null }) { Text("取消") }
            }
        )
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun WorkRow(
    work: ChaoxingWork,
    now: Long,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {}
) {
    val colors = MaterialTheme.colorScheme
    val done = work.status == WorkStatus.DONE
    val overdue = !done && work.dueAt != null && work.dueAt < now

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .styleCard()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .cardPadding()
    ) {
        // 课程名必须 weight(1f) 吃掉剩余宽度，箭头才会被顶到最右边。
        // 之前写的是 weight(1f, fill = false) 再加一个 Spacer(weight(1f))，
        // 两个 weight 抢剩余空间，课程名一长箭头就跟着往左缩。
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = work.courseName,
                fontSize = CardSpec.metaSize,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Spacer(Modifier.width(8.dp))
            StatusChip(work.status)
            Spacer(Modifier.weight(1f))
            CardChevron()
        }
        Spacer(Modifier.height(3.dp))
        Text(
            text = work.title.ifBlank { "（无标题作业）" },
            fontSize = CardSpec.titleSize,
            fontWeight = FontWeight.Medium,
            color = if (done) colors.onSurfaceVariant else colors.onSurface,
            textDecoration = if (done) TextDecoration.LineThrough else null,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = dueText(work.dueAt, now, work.remainText),
            fontSize = CardSpec.metaSize,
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

// ────────────────────────────── 通知 ──────────────────────────────

/**
 * 学习通信箱的通知列表。
 *
 * 未读排前面、同组按发布时间倒序。点一条：有直链就开内置 WebView 看原文，
 * 没直链就把摘要展开（接口只给截断正文，没有详情接口，不强求全文）。
 */
@Composable
private fun NoticesList(
    notices: List<NoticeItem>,
    error: String?,
    loggedIn: Boolean,
    syncing: Boolean,
    onSync: () -> Unit,
    onOpenNotice: (NoticeItem) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val metrics = LocalUiMetrics.current
    // 未读优先，其次按时间倒序（没解析出时间的排最后）
    val sorted = remember(notices) {
        notices.sortedWith(compareByDescending<NoticeItem> { it.unread }
            .thenByDescending { it.publishedAt })
    }
    // 展开标识用「稳定身份」而不是排序下标：同步后新通知插到前面，下标会指向另一条通知，
    // 出现「展开 A 却展开了新来的 N」。id 可能为空或重复，所以缺失时退化成内容指纹；
    // 列表 key 仍用 index，保证重复 id 也不会产生重复 key 崩溃
    var expandedKey by rememberSaveable { mutableStateOf("") }

    if (sorted.isEmpty()) {
        HintCard(
            title = when {
                syncing -> "正在读通知…"
                !loggedIn -> "还没登录学习通"
                error != null -> "通知没拉下来"
                else -> "没有通知"
            },
            body = error ?: if (!loggedIn) "登录学习通后，同步时会一起把通知读进来" else "点右上角「同步」拉一次",
            onClick = if (syncing || !loggedIn) null else onSync,
            // LazyColumn 有 contentPadding，这里的空态是直接返回的，得自己补页面留白，
            // 否则会贴着屏幕边 —— 和作业页那种「卡在列表里」的宽度对不上
            modifier = Modifier.padding(LocalUiMetrics.current.pagePadding)
        )
        return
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
        // 有缓存但本次没拉到 / 只拉到一部分时，列表照常展示，但必须让用户知道
        // 看到的可能不是最新数据（以前只有空列表才显示 error）
        if (error != null) {
            item(key = "notice-error") {
                Text(
                    text = error,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = colors.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .styleCard()
                        .cardPadding()
                )
            }
        }
        itemsIndexed(sorted, key = { index, _ -> "notice#$index" }) { _, notice ->
            val expanded = expandedKey.isNotEmpty() && expandedKey == notice.stableKey()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .styleCard()
                    .clickable {
                        if (notice.url != null) onOpenNotice(notice)
                        else expandedKey = if (expanded) "" else notice.stableKey()
                    }
                    .cardPadding()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (notice.unread) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(colors.primary)
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = notice.title.ifBlank { "（无标题通知）" },
                        fontSize = CardSpec.titleSize,
                        fontWeight = if (notice.unread) FontWeight.SemiBold else FontWeight.Medium,
                        color = colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
                val meta = listOfNotNull(
                    notice.sender.takeIf { it.isNotBlank() },
                    notice.timeText.takeIf { it.isNotBlank() }
                ).joinToString(" · ")
                if (meta.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = meta,
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (notice.summary.isNotBlank()) {
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = notice.summary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = colors.onSurfaceVariant,
                        maxLines = if (expanded) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (notice.url != null) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "点开看原文 →",
                        fontSize = 11.sp,
                        color = colors.primary
                    )
                }
            }
        }
    }
}

/**
 * 通知的稳定身份：优先用接口 id；id 缺失时退化为「标题 + 发送人 + 发布时间」指纹。
 *
 * 不能用排序下标：同步后列表顺序会变，同一个下标可能指向另一条通知。
 * 指纹理论上可能撞（两条内容完全相同的通知），但最坏只是同时展开，不会崩溃。
 */
private fun NoticeItem.stableKey(): String =
    if (id.isNotBlank()) {
        "id:$id"
    } else {
        "c:${title.hashCode()}:${sender.hashCode()}:$publishedAt"
    }

// ────────────────────────────── 考试 ──────────────────────────────

/**
 * 考试页签。
 *
 * 第一段是**教务的真实考试安排**（主体，按开考时间排，带考场/座位/倒计时），
 * 第二段是**超星那几场「考试」**（本质是任务型作业，所以放在下面，还可以点进详情）。
 */
@Composable
private fun ExamsList(
    report: SyncReport?,
    now: Long,
    exams: List<ExamArrangement>,
    loading: Boolean,
    error: String?,
    fetchedAt: Long,
    jwxtLoggedIn: Boolean,
    chaoxingExamSyncing: Boolean,
    onRefreshJwxt: () -> Unit,
    onSyncChaoxing: () -> Unit,
    onOpenExam: (ChaoxingExam) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val metrics = LocalUiMetrics.current
    val chaoxingExams = report?.sortedExams.orEmpty()

    // 已考完的排到最后：考试周里最有用的信息是「下一场是什么」。
    // remember 按 (exams, now) 缓存：同一次数据 + 同一个 30 秒时间片内重组（如切页签、
    // 通知展开）不再重复 filter+sort；now 一变（跨过收卷时刻）才重算
    val upcoming = remember(exams, now) {
        exams.filterNot { it.isFinished(now) }.sortedWith(compareBy { it.startAt })
    }
    val finished = remember(exams, now) {
        exams.filter { it.isFinished(now) }.sortedByDescending { it.startAt }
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
        // ── 教务考试 ──
        item(key = "jwxt-header") {
            SectionHeader(
                title = "教务考试安排",
                count = exams.size,
                trailing = when {
                    loading -> "拉取中…"
                    fetchedAt > 0L -> "更新于 ${shortTime(fetchedAt)}"
                    else -> null
                }
            )
        }

        if (exams.isEmpty()) {
            item(key = "jwxt-empty") {
                HintCard(
                    title = when {
                        loading -> "正在拉考试安排…"
                        !jwxtLoggedIn -> "还没登录教务"
                        error != null -> "考试安排没拉下来"
                        else -> "这学期没有排考试"
                    },
                    body = when {
                        loading -> "一般一两秒"
                        !jwxtLoggedIn -> "考试时间地点是教务系统的数据，登录后才有"
                        // 以前这里直接把 error 原文贴上来（"四种调法都没返回数据（GET+XNXQDM → 12566 字节…）"），
                        // 那是给我们排障看的，用户只会觉得它坏了。原文仍然写进诊断日志
                        error != null -> "教务接口这次没返回数据，点这里再查一次；详细原因在「我的 → 诊断日志」"
                        else -> "等教务排考后会出现在这里；也可以点这里再查一次"
                    },
                    onClick = if (loading) null else onRefreshJwxt
                )
            }
        }

        itemsIndexed(upcoming, key = { index, _ -> "jwxt#$index" }) { _, exam ->
            ExamCard(exam = exam, now = now)
        }
        if (finished.isNotEmpty()) {
            item(key = "jwxt-finished-header") {
                SectionHeader(title = "已考完", count = finished.size, trailing = null, dim = true)
            }
            itemsIndexed(finished, key = { index, _ -> "jwxt-done#$index" }) { _, exam ->
                ExamCard(exam = exam, now = now)
            }
        }

        // ── 超星考试（第二段）──
        // 表头和上面「教务考试安排」用同一个 SectionHeader：以前这里手写了一个
        // 「学习通考试 · N」+ 蓝色「查一次」，字号、内边距、颜色都和上面那行不一样，
        // 两段并排看着像两个不同模块拼起来的
        item(key = "cx-header") {
            SectionHeader(
                title = "学习通考试",
                count = chaoxingExams.size,
                trailing = if (chaoxingExamSyncing) "查取中…" else "查一次",
                onTrailingClick = if (chaoxingExamSyncing) null else onSyncChaoxing
            )
        }
        if (chaoxingExams.isEmpty()) {
            item(key = "cx-empty") {
                HintCard(
                    title = "学习通里没有查到考试",
                    // 接口的原始错误（含字节数、URL）只进日志，界面上给一句人话
                    body = if (report?.examError != null) {
                        "学习通这次没返回考试数据，点这里再查一次；详细原因在「我的 → 诊断日志」"
                    } else {
                        "学习通的「考试」本质是任务型作业，有截止时间；这里列出来只是方便查看"
                    },
                    onClick = if (chaoxingExamSyncing) null else onSyncChaoxing
                )
            }
        }
        itemsIndexed(chaoxingExams, key = { index, _ -> "cx#$index" }) { _, exam ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .styleCard()
                    .clickable(enabled = exam.url != null) { onOpenExam(exam) }
                    .cardPadding()
            ) {
                Text(
                    text = exam.courseName,
                    fontSize = CardSpec.metaSize,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = exam.title.ifBlank { "（未命名考试）" },
                    fontSize = CardSpec.titleSize,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = examTimeText(exam),
                    fontSize = CardSpec.metaSize,
                    color = if (exam.statusText.contains("进行中")) colors.primary else colors.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * 一张教务考试卡：课程 + 类型 + 倒计时 + 时间 + 考场座位 + 备注。
 *
 * 交互：点一下复制「课程·时间·考场座位」（群里发/记备忘最常用），
 * 长按复制整条（含备注）。日历、复习资料都用得上。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ExamCard(exam: ExamArrangement, now: Long) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    // 倒计时文案算一次复用：soon 判定和正文各算一遍是纯浪费（每 30 秒全列表重算）
    val countdown = examCountdownText(exam.startAt, exam.endAt, now)
    val finished = exam.isFinished(now)
    val soon = exam.hasTime && !finished && countdown.startsWith("今天")
    val place = examPlaceText(exam.room, exam.seatNo)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .styleCard()
            .combinedClickable(
                onClick = {
                    val text = listOfNotNull(
                        exam.courseName,
                        examWhenText(exam.startAt, exam.endAt, exam.timeText).takeIf { it.isNotBlank() },
                        place.takeIf { it.isNotBlank() }
                    ).joinToString(" · ")
                    copyText(context, text, "已复制考试信息")
                },
                onLongClick = {
                    val text = listOfNotNull(
                        exam.courseName,
                        exam.examType.takeIf { it.isNotBlank() },
                        examWhenText(exam.startAt, exam.endAt, exam.timeText).takeIf { it.isNotBlank() },
                        place.takeIf { it.isNotBlank() },
                        exam.note.takeIf { it.isNotBlank() }
                    ).joinToString("\n")
                    copyText(context, text, "已复制完整考试信息")
                }
            )
            .cardPadding()
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = exam.courseName,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (finished) colors.onSurfaceVariant else colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (exam.examType.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = exam.examType,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (finished) colors.onSurfaceVariant else colors.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(
                            (if (finished) colors.onSurfaceVariant else colors.primary).copy(alpha = 0.12f)
                        )
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

        Spacer(Modifier.height(6.dp))

        // 倒计时单独一行，字号最大 —— 用户就是要一眼看到「还有几天」
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = countdown,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = when {
                    finished -> colors.onSurfaceVariant
                    soon -> Color(0xFFC62828)
                    else -> colors.primary
                }
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = examWhenText(exam.startAt, exam.endAt, exam.timeText),
                fontSize = CardSpec.metaSize,
                color = colors.onSurfaceVariant
            )
        }

        if (place.isNotBlank()) {
            Spacer(Modifier.height(5.dp))
            Text(
                text = place,
                fontSize = CardSpec.bodySize,
                color = if (finished) colors.onSurfaceVariant else colors.onSurface
            )
        }
        if (exam.note.isNotBlank()) {
            Spacer(Modifier.height(3.dp))
            Text(
                text = exam.note,
                fontSize = CardSpec.metaSize,
                color = colors.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SectionHeader(
    title: String,
    count: Int,
    trailing: String?,
    dim: Boolean = false,
    onTrailingClick: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "$title · $count",
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = if (dim) colors.onSurfaceVariant.copy(alpha = 0.7f) else colors.onSurfaceVariant
        )
        if (trailing != null) {
            Spacer(Modifier.weight(1f))
            Text(
                text = trailing,
                fontSize = CardSpec.metaSize,
                color = if (onTrailingClick != null) colors.primary else colors.onSurfaceVariant,
                modifier = if (onTrailingClick != null) {
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onTrailingClick)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                } else {
                    Modifier
                }
            )
        }
    }
}

/** 只给「更新于」用：今天显示时分，跨天显示月日 */
private fun shortTime(at: Long): String {
    val zone = ZoneId.systemDefault()
    val t = Instant.ofEpochMilli(at).atZone(zone)
    val today = Instant.ofEpochMilli(System.currentTimeMillis()).atZone(zone).toLocalDate()
    return if (t.toLocalDate() == today) t.format(CLOCK) else t.format(DATE_CLOCK)
}

/** 复制文本到剪贴板并给个 Toast；Android 13+ 系统自己也会弹「已复制」气泡 */
private fun copyText(context: Context, text: String, message: String) {
    if (text.isBlank()) return
    runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("exam", text))
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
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
private fun HintCard(
    title: String,
    body: String,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) = EmptyState(title = title, body = body, action = null, onClick = onClick, modifier = modifier)

@Composable
private fun EmptyState(
    title: String,
    body: String,
    action: Pair<String, () -> Unit>?,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .styleCard()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .cardPadding()
    ) {
        Text(
            text = title,
            fontSize = CardSpec.titleSize,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = body,
            fontSize = CardSpec.bodySize,
            lineHeight = 20.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// ────────────────────────────── 时间 ──────────────────────────────

/** 作业列表的筛选档位：默认「未完成」，因为用户点进来就是想知道「还有啥要交」 */
internal enum class WorkFilter { PENDING, DONE, ALL }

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
