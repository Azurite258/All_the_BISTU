package com.bistu.allthebistu.ui.theme

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 全 App 卡片的统一规格。
 *
 * 为什么要有这个文件：以前每个页面各写一套内边距与字号（学习页 16/13、作业卡 14/12、
 * 空态卡 16/16、通知卡 14/12），单看都还行，并排一对比就出现「字大卡片小」「这张比那张宽」。
 * 现在所有卡片都从 [CardSpec] 取值，改一处就全变。
 */
object CardSpec {

    /** 左右内边距 */
    val paddingH = 16.dp

    /** 上下内边距 */
    val paddingV = 14.dp

    /** 卡片主标题（作业名、通知标题、空态标题） */
    val titleSize = 15.sp

    /** 卡片内正文（次要说明、考场、备注） */
    val bodySize = 13.sp

    /** 辅助信息（课程名、截止时间、来源） */
    val metaSize = 11.5.sp

    /** 右侧箭头字号。比正文大一圈且加粗，远看也能看出「这条可以点」 */
    val chevronSize = 20.sp
}

/** 卡片正文内边距：统一 16 × 14 */
fun Modifier.cardPadding(): Modifier =
    padding(horizontal = CardSpec.paddingH, vertical = CardSpec.paddingV)

/**
 * 卡片右侧的「›」。
 *
 * 三个硬要求：**贴最右**（调用方把它放在 Row 末尾，前面用 weight 吃掉剩余宽度）、
 * **尺寸统一**、**不能太细**（SemiBold，20sp）。
 * 以前每张卡自己写 15/16sp、透明度 0.6/0.7 混着来，扫一眼就参差不齐。
 */
@Composable
fun CardChevron(modifier: Modifier = Modifier, enabled: Boolean = true) {
    Text(
        text = "›",
        fontSize = CardSpec.chevronSize,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant
            .copy(alpha = if (enabled) 0.62f else 0.28f),
        modifier = modifier
    )
}
