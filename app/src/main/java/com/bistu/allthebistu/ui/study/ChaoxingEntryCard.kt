package com.bistu.allthebistu.ui.study

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bistu.allthebistu.data.chaoxing.SyncReport
import com.bistu.allthebistu.data.chaoxing.WorkStatus
import com.bistu.allthebistu.ui.theme.styleCard

/**
 * 学习页上的「超星学习通」卡片。
 *
 * 这里**就是**超星的唯一入口，没有中间页：
 * 没登录 → 点一下直接进网页登录；登录过 → 点一下就地同步，
 * 同步结果（待交作业、剩余时间）直接长在这张卡上。
 *
 * 之前中间那页「诊断页」已经删掉了 —— 多了那一跳，用户还得再点一次才能登录，
 * 而诊断信息本来就是给我们排障用的，写进 AppLog 就够了。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChaoxingEntryCard(
    loggedIn: Boolean,
    syncing: Boolean,
    progress: String,
    report: SyncReport?,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    /** 点「查看全部」→ 打开作业清单页 */
    onOpenWorks: () -> Unit = {},
    /** 未登录那张卡上的「考试」→ 直接落在考试页签（教务的数据，和超星登录无关） */
    onOpenExams: () -> Unit = onOpenWorks,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val pending = remember(report) { report?.pendingWorks.orEmpty() }

    // ── 未登录：整张卡只有一行，点哪儿都是去登录 ──
    //
    // 以前是「标题行 + 副标题 + 查看全部」三层叠在一张卡里：未登录时那个入口点进去一片空白，
    // 副标题还可能挂着上一次同步残留的进度（"正在同步 4/24…"），看着像坏了。
    // 现在只有一行；「考试」是教务的数据，跟超星登不登录无关，单独留了个右手边的小入口。
    if (!loggedIn) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .styleCard()
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "超星学习通",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface
            )
            Spacer(Modifier.width(7.dp))
            Text(
                text = "测试中",
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onPrimary,
                modifier = Modifier
                    .background(colors.primary.copy(alpha = 0.62f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 5.dp, vertical = 1.dp)
            )
            Spacer(Modifier.weight(1f))
            // 教务考试的唯一入口，别因为超星没登录就把这条路掐了
            Text(
                text = "考试",
                fontSize = 12.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onOpenExams)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
            Spacer(Modifier.width(2.dp))
            Text(
                text = "点一下登录",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = colors.primary
            )
            Spacer(Modifier.width(2.dp))
            Text(text = "›", fontSize = 16.sp, color = colors.primary)
        }
        return
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .styleCard()
            .combinedClickable(
                enabled = !syncing,
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = 16.dp, vertical = 13.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "超星学习通",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface
            )
            Spacer(Modifier.width(7.dp))
            Text(
                text = "测试中",
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onPrimary,
                modifier = Modifier
                    .background(colors.primary.copy(alpha = 0.62f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 5.dp, vertical = 1.dp)
            )
            Spacer(Modifier.weight(1f))
            if (!syncing) {
                Text(
                    text = "›",
                    fontSize = 16.sp,
                    color = colors.onSurfaceVariant.copy(alpha = 0.7f)
                )
            }
        }
        Spacer(Modifier.height(3.dp))
        Text(
            text = subtitle(syncing, progress, report, pending.size),
            fontSize = 12.sp,
            color = if (report?.fatal != null && !syncing) colors.error else colors.onSurfaceVariant
        )

        // 待交作业直接列在这张卡上，最多 3 条（再多就不该塞在卡片里了）
        if (!syncing && pending.isNotEmpty()) {
            Spacer(Modifier.height(9.dp))
            pending.take(3).forEach { work ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${work.courseName} · ${work.title}",
                        fontSize = 11.5.sp,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = shortRemain(work.remainText),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.primary
                    )
                }
            }
            if (pending.size > 3) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "还有 ${pending.size - 3} 条待交…",
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant
                )
            }
        }

        // 卡片上最多只能列 3 条，剩下的必须有个去处 —— 否则 20 条待交作业
        // 在界面上等于不存在。这一行是整张卡里唯一能进清单页的入口。
        //
        // 2026-11-30 起这一行**常驻**（以前要求 report 非空且没 fatal 才显示）：
        // 清单页的「考试」页签放的是**教务**的考试安排，跟超星登不登录没关系，
        // 超星没同步过也得能进去看考试。
        if (!syncing) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onOpenWorks)
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (pending.isEmpty()) "查看全部作业和考试" else "查看全部 ${pending.size} 条待交",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.primary
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "›",
                    fontSize = 15.sp,
                    color = colors.primary
                )
            }
        }
    }
}

private fun subtitle(
    syncing: Boolean,
    progress: String,
    report: SyncReport?,
    pendingCount: Int,
): String = when {
    syncing -> progress.ifBlank { "正在同步作业…" }
    report == null -> "已登录 · 点一下同步作业"
    report.fatal != null -> "同步没成功：${report.fatal}（点一下重新登录）"
    pendingCount > 0 -> "待交 $pendingCount 条 · 共 ${report.workCount} 条作业"
    else -> "共 ${report.workCount} 条作业，都交了"
}

/** "剩余90小时37分钟" → "90小时37分钟"，卡片上省两个字的宽度 */
private fun shortRemain(raw: String): String = raw.removePrefix("剩余").trim()
