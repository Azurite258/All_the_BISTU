package com.bistu.allthebistu.ui.profile

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import com.bistu.allthebistu.R
import com.bistu.allthebistu.data.log.DiagnosticsExport
import com.bistu.allthebistu.data.prefs.AppIconManager
import com.bistu.allthebistu.data.prefs.CustomIconStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.CompositionLocalProvider
import com.bistu.allthebistu.data.prefs.AppSettings
import com.bistu.allthebistu.data.prefs.AvatarStore
import com.bistu.allthebistu.data.prefs.CourseColorScheme
import com.bistu.allthebistu.data.prefs.FontLevel
import com.bistu.allthebistu.data.prefs.SettingsStore
import com.bistu.allthebistu.data.prefs.ThemeMode
import com.bistu.allthebistu.ui.components.DiscreteSlider
import com.bistu.allthebistu.ui.schedule.CourseColors
import com.bistu.allthebistu.ui.schedule.CourseTypography
import com.bistu.allthebistu.ui.theme.AppWallpaper
import com.bistu.allthebistu.ui.theme.HyperSpacing
import com.bistu.allthebistu.ui.theme.LocalUiMetrics
import com.bistu.allthebistu.ui.theme.defaultCardSurfaceColor
import com.bistu.allthebistu.ui.theme.LocalUiStyle
import com.bistu.allthebistu.ui.theme.styleCard
import com.bistu.allthebistu.ui.theme.UiStyle
import com.bistu.allthebistu.ui.theme.rememberWallpaperPreview
import com.bistu.allthebistu.ui.theme.pageBackgroundColor
import com.bistu.allthebistu.ui.theme.opaqueSurface
import com.bistu.allthebistu.ui.theme.insetCornerRadius
import androidx.compose.ui.viewinterop.AndroidView
import android.widget.ImageView
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 「我的」页。
 *
 * 这里同时承担两件事：
 *  1. 账号身份（头像、昵称、学号脱敏）——原来四个 Tab 里唯一没有内容的页面
 *  2. **全局设置入口**——顶栏那个齿轮已经拿掉了，主题/配色/字体都收在这里
 *
 * 字体档位在这里是全局的：除了课表（它按列宽反算字号，见 ScheduleGrid 的说明），
 * 整个 App 的文字都会跟着缩放，具体倍率见 [com.bistu.allthebistu.data.prefs.AppFontScale]。
 *
 * 头像和昵称**只存本机**，退出登录时由 UserDataCleaner 一并清掉。
 */
@Composable
fun ProfileScreen(
    settings: AppSettings,
    isLoggedIn: Boolean,
    onUiStyleChange: (Int) -> Unit,
    onThemeModeChange: (Int) -> Unit,
    onColorSchemeChange: (Int) -> Unit,
    onFontLevelChange: (Int) -> Unit,
    onNicknameChange: (String) -> Unit,
    onWallpaperScrimChange: (Int) -> Unit,
    /** 当前生效的桌面图标（以系统 alias 状态为准，由 MainActivity 读） */
    currentAppIcon: AppIconManager.Icon = AppIconManager.Icon.ANDROID,
    /** 切换桌面图标 */
    onAppIconChange: (AppIconManager.Icon) -> Unit = {},
    /** 自定义图标的图库（当前 1 张 + 之前最多 2 张） */
    customIcons: List<CustomIconStore.Item> = emptyList(),
    /** 正在使用的自定义图标 id；为空表示当前用的是预设 */
    currentCustomId: String? = null,
    onPickCustomIcon: (Uri) -> Unit = {},
    onUseCustomIcon: (String) -> Unit = {},
    onRemoveCustomIcon: (String) -> Unit = {},
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    /** 打开 API Key 设置抽屉（学习页那张 AI 卡片的「去设置」也走这里） */
    onOpenAiSettings: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

    var showAccountSheet by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var showLogoutConfirm by remember { mutableStateOf(false) }
    // 导出前先问一句：虽然是脱敏过的，仍只该发给可信的人
    var showExportConfirm by remember { mutableStateOf(false) }
    /** 外观成了二级页：一层列表里铺四组设置太挤，点进去单独改 */
    var showAppearance by remember { mutableStateOf(false) }
    /** 界面风格和外观是**平级**的两个入口，不是外观里的子项 */
    var showUiStyle by remember { mutableStateOf(false) }

    // 换完头像文件已变，靠这个版本号把「重新解码」这件事推给重组
    var avatarVersion by remember { mutableIntStateOf(0) }
    // 未登录时**不读**头像：会话过期后个人资料会被一起清掉，
    // 但万一清理中途失败，也不能让「已退出登录」的界面还顶着本人的照片
    val avatar = remember(avatarVersion, isLoggedIn) {
        if (isLoggedIn) AvatarStore.load(context) else null
    }

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f

    // 外观二级页：整页覆盖，返回回到这里
    if (showAppearance) {
        AppearanceScreen(
            settings = settings,
            isDark = isDark,
            onThemeModeChange = onThemeModeChange,
            onColorSchemeChange = onColorSchemeChange,
            onFontLevelChange = onFontLevelChange,
            onWallpaperScrimChange = onWallpaperScrimChange,
            currentAppIcon = currentAppIcon,
            onAppIconChange = onAppIconChange,
            customIcons = customIcons,
            currentCustomId = currentCustomId,
            onPickCustomIcon = onPickCustomIcon,
            onUseCustomIcon = onUseCustomIcon,
            onRemoveCustomIcon = onRemoveCustomIcon,
            onBack = { showAppearance = false },
            modifier = modifier
        )
        return
    }

    // 界面风格二级页：和外观平级，同样整页覆盖
    if (showUiStyle) {
        UiStyleScreen(
            current = settings.uiStyle,
            isDark = isDark,
            onSelect = onUiStyleChange,
            onBack = { showUiStyle = false },
            modifier = modifier
        )
        return
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(pageBackgroundColor())
            .windowInsetsPadding(WindowInsets.statusBars)
            .verticalScroll(rememberScrollState())
            .padding(
                start = LocalUiMetrics.current.pagePadding,
                end = LocalUiMetrics.current.pagePadding,
                top = 14.dp
            ),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "我的",
            fontSize = LocalUiMetrics.current.titleSize,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(bottom = 2.dp)
        )

        AccountCard(
            avatar = avatar,
            nickname = settings.nickname,
            isLoggedIn = isLoggedIn,
            onClick = {
                if (isLoggedIn) showAccountSheet = true else onLogin()
            }
        )

        // ══════ 外观 / 界面风格：平级两个入口，同一张卡里并列 ══════
        SurfaceCard {
            ActionRow(
                title = "外观",
                trailing = "壁纸 · 字体",
                onClick = { showAppearance = true }
            )
            UiStyleEntryRow(
                style = settings.uiStyle,
                isDark = isDark,
                onClick = { showUiStyle = true }
            )
        }

        // ══════ 其他 ══════
        SectionLabel("其他")

        SurfaceCard {
            ActionRow(
                title = "关于与致谢",
                trailing = versionName(context),
                onClick = { showAbout = true }
            )
            // 以前这里是一行灰掉的「AI 学习助手 · 后续开放」，点了没反应。
            // 现在 AI 学习计划已经能用了，这一行改成**密钥入口**：
            // 开启状态（文字用 onSurface，浅色下就是黑色）+ 右侧显示配没配。
            ActionRow(
                title = "API Key 设置",
                trailing = if (settings.hasAiKey) "已配置" else "未配置",
                onClick = onOpenAiSettings
            )
            // 登录出问题时不用连电脑：日志和（Debug 下的）接口原文一次打包，
            // 分享前统一脱敏，直接发给我就能定位
            ActionRow(
                title = "导出诊断信息",
                trailing = "日志 + 报文 · 自动脱敏",
                onClick = { showExportConfirm = true }
            )
            // 占位入口：里面暂时没有任何功能，先别往这里写东西
            ActionRow(
                title = "开发者模式",
                trailing = "暂未开放",
                onClick = {
                    Toast.makeText(context, "开发者模式还没做", Toast.LENGTH_SHORT).show()
                }
            )
        }

        if (isLoggedIn) {
            Spacer(Modifier.height(2.dp))
            SurfaceCard {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { showLogoutConfirm = true }
                        .height(LocalUiMetrics.current.rowHeight),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "退出登录",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        // 底部留白要按「有没有那两条东西」分情况：
        // 未登录时除了悬浮导航栏，还有一条登录引导条压在上面（MainActivity 里那条，
        // 高度约 60dp + contentBottom），只按导航栏留白的话滚到底也还是被它盖住。
        Spacer(Modifier.height(if (isLoggedIn) 104.dp else 200.dp))
    }

    if (showAccountSheet) {
        AccountSheet(
            nickname = settings.nickname,
            avatar = avatar,
            onPickAvatar = { avatarVersion++ },
            onDismiss = { showAccountSheet = false },
            onSave = { newNickname ->
                onNicknameChange(newNickname)
                showAccountSheet = false
            }
        )
    }

    if (showAbout) {
        AboutDialog(onDismiss = { showAbout = false })
    }

    if (showExportConfirm) {
        AlertDialog(
            onDismissRequest = { showExportConfirm = false },
            title = { Text("导出诊断信息") },
            text = {
                Text(
                    "会打包最近的运行日志，加上接口原始响应（原始响应只在调试版才有）。\n\n" +
                        "分享前会自动隐藏学号、姓名、手机号、证件、邮箱、Cookie 和令牌，" +
                        "统一替换成 <已隐藏>；字段名、课程名、考场、时间和错误码保留，" +
                        "否则没法定位问题。\n\n" +
                        "脱敏不能保证万无一失（比如课程备注里自己写了名字），" +
                        "所以仍然只发给可信的人，别发到群里或公开仓库。",
                    fontSize = 13.sp,
                    lineHeight = 20.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showExportConfirm = false
                    DiagnosticsExport.share(context)
                }) { Text("导出并分享") }
            },
            dismissButton = {
                TextButton(onClick = { showExportConfirm = false }) { Text("取消") }
            }
        )
    }

    if (showLogoutConfirm) {
        AlertDialog(
            onDismissRequest = { showLogoutConfirm = false },
            title = { Text("退出登录") },
            text = {
                Text(
                    "退出会清除本机保存的全部个人信息：登录状态、记住的学号、课表缓存、" +
                        "一卡通数据、自建头像和昵称。\n\n" +
                        "清除后需要重新登录才能同步，确定退出吗？",
                    fontSize = 13.sp,
                    lineHeight = 20.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showLogoutConfirm = false
                    onLogout()
                }) { Text("退出并清除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutConfirm = false }) { Text("取消") }
            }
        )
    }
}

// ══════════════════════════════════════════════════════════════
// 账号卡
// ══════════════════════════════════════════════════════════════

/**
 * 账号卡。
 *
 * 用主色蓝而不是校园卡的橙金：校园卡是**身份凭证**（模仿实体卡），
 * 这张是**账号状态**，两者混在一起会看不出区别。
 *
 * 学号只显示中间脱敏的 4 位。看全号没什么必要——真要填学号的时候，
 * 学生自己记得住；把全号常年摆在首页反而容易被截图带出去。
 */
@Composable
private fun AccountCard(
    avatar: android.graphics.Bitmap?,
    nickname: String,
    isLoggedIn: Boolean,
    onClick: () -> Unit,
) {
    val primary = MaterialTheme.colorScheme.primary
    val studentNo = if (isLoggedIn) rememberStudentNo() else ""
    val metrics = LocalUiMetrics.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            // 和其它卡片走同一套材质（底色 + 环境渐变 + 发丝描边 + 上沿内高光 + 阴影）。
            // 以前这里只做 clip + background，少了上沿那条高光，和下面的卡片并排时一眼就能看出「这张是平的」
            .styleCard(
                shape = RoundedCornerShape(metrics.cardRadius),
                color = if (isLoggedIn) primary else defaultCardSurfaceColor()
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 头像：有自定义图就用图，没有就退回「北」字
        Box(
            modifier = Modifier.size(44.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(
                        if (isLoggedIn) Color.White.copy(alpha = 0.24f)
                        else MaterialTheme.colorScheme.surface
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (avatar != null) {
                    Image(
                        bitmap = avatar.asImageBitmap(),
                        contentDescription = "头像",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                    )
                } else {
                    Text(
                        text = "北",
                        fontSize = 16.sp,
                        color = if (isLoggedIn) Color.White
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // 编辑角标：只在登录态显示，暗示「点头像可以换」
            if (isLoggedIn) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, primary, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(RoundedCornerShape(1.dp))
                            .background(primary)
                    )
                }
            }
        }

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            if (isLoggedIn) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "已登录",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White
                    )
                    // 昵称和「点击设置昵称」共用同一个位置：设了显示昵称，没设显示引导语
                    Text(
                        text = if (nickname.isBlank()) " · 点击设置昵称" else " · $nickname",
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.75f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (studentNo.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = maskStudentNo(studentNo),
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.8f)
                    )
                }
            } else {
                Text(
                    text = "未登录",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "点此登录，同步真实课表",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Text(
            text = "›",
            fontSize = 18.sp,
            color = if (isLoggedIn) Color.White.copy(alpha = 0.85f)
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 学号只在内存里读一次，登录状态变了才重读 */
@Composable
private fun rememberStudentNo(): String {
    val context = LocalContext.current
    val isLoggedIn = com.bistu.allthebistu.ui.login.AuthHolder.isLoggedIn
    return remember(isLoggedIn) {
        if (isLoggedIn) com.bistu.allthebistu.data.auth.SessionStore(context).loadUsername() else ""
    }
}

/** `202211258027` → `2022****8027`。太短的原样返回，避免遮成全星号 */
private fun maskStudentNo(raw: String): String {
    if (raw.length <= 6) return raw
    return raw.take(4) + "****" + raw.takeLast(4)
}

// ══════════════════════════════════════════════════════════════
// 账号设置弹层（头像 + 昵称）
// ══════════════════════════════════════════════════════════════

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccountSheet(
    nickname: String,
    avatar: android.graphics.Bitmap?,
    onPickAvatar: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState()

    var input by remember { mutableStateOf(nickname) }
    var noNickname by remember { mutableStateOf(nickname.isBlank()) }
    var pickFailed by remember { mutableStateOf(false) }

    // Photo Picker：不需要任何存储权限，选完由 AvatarStore 复制进私有目录
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (AvatarStore.save(context, uri)) onPickAvatar() else pickFailed = true
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = opaqueSurface(MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LocalUiMetrics.current.pagePadding)
                .padding(bottom = 28.dp)
        ) {
            Text(
                text = "账号设置",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "头像和昵称只存在本机，不会同步到学校系统",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(Modifier.height(16.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .clickable {
                            picker.launch(
                                PickVisualMediaRequest(
                                    ActivityResultContracts.PickVisualMedia.ImageOnly
                                )
                            )
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (avatar != null) {
                        Image(
                            bitmap = avatar.asImageBitmap(),
                            contentDescription = "头像",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                        )
                    } else {
                        Text("北", fontSize = 20.sp, color = Color.White)
                    }
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(
                        text = "更换头像",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable {
                            picker.launch(
                                PickVisualMediaRequest(
                                    ActivityResultContracts.PickVisualMedia.ImageOnly
                                )
                            )
                        }
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (pickFailed) "这张图读不出来，换一张试试"
                        else "从相册选，自动裁成圆形",
                        fontSize = 11.sp,
                        color = if (pickFailed) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(18.dp))

            Text(
                text = "昵称",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 2.dp, bottom = 6.dp)
            )

            NicknameField(
                value = input,
                dimmed = noNickname,
                onValueChange = {
                    // 一开始打字就说明用户想设昵称，自动把「不设置昵称」取消掉。
                    // 反过来如果把它做成「禁用输入框」，用户得先点一下那个选项才能打字，
                    // 多一步纯属添堵。
                    noNickname = false
                    input = it.take(SettingsStore.NICKNAME_MAX_LENGTH)
                }
            )

            Spacer(Modifier.height(12.dp))

            // 「不设置昵称」是一个正式选项，不是清空输入框的副作用
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable {
                        noNickname = !noNickname
                        if (noNickname) input = ""
                    }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "不设置昵称",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "卡片上只显示「已登录」",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                RadioDot(selected = noNickname)
            }

            Spacer(Modifier.height(20.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.primary)
                    .clickable {
                        onSave(if (noNickname) "" else input.trim())
                    }
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "保存",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onPrimary
                )
            }
        }
    }
}

/**
 * 昵称输入框。
 *
 * 用 [OutlinedTextField] 而不是手搓 BasicTextField：在 ModalBottomSheet 里
 * BasicTextField 拿不到焦点（点上去只出现 sheet 的 Drag handle 提示，键盘不起），
 * 换成 M3 的输入框后它自己处理焦点与 IME，行为才正常。
 * 外观靠 colors 调成「无边框 + 浅底」，和周围的圆角卡片一致。
 */
@Composable
private fun NicknameField(
    value: String,
    dimmed: Boolean,
    onValueChange: (String) -> Unit,
) {
    val textColor = if (dimmed) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
    else MaterialTheme.colorScheme.onSurface

    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        placeholder = {
            Text(
                text = "例如：小林",
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
            )
        },
        textStyle = TextStyle(fontSize = 14.sp, color = textColor),
        trailingIcon = {
            Text(
                text = "${value.length}/${SettingsStore.NICKNAME_MAX_LENGTH}",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = Color.Transparent,
            cursorColor = MaterialTheme.colorScheme.primary
        ),
        modifier = Modifier.fillMaxWidth()
    )
}

/** 单选圆点（和 RadioButton 视觉一致，但不用占 48dp 的最小点击区） */
@Composable
private fun RadioDot(selected: Boolean) {
    val color = if (selected) MaterialTheme.colorScheme.primary
    else MaterialTheme.colorScheme.outline
    Box(
        modifier = Modifier
            .size(18.dp)
            .clip(CircleShape)
            .border(1.5.dp, color, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        if (selected) {
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(color)
            )
        }
    }
}

// ══════════════════════════════════════════════════════════════
// 界面风格
// ══════════════════════════════════════════════════════════════

/** 「我的」一级列表里的界面风格入口：标题 + 三色点 + 当前风格名 + › */
@Composable
private fun UiStyleEntryRow(
    style: Int,
    isDark: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .height(LocalUiMetrics.current.rowHeight),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "界面风格",
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        StyleDots(style = style, isDark = isDark)
        Spacer(Modifier.width(6.dp))
        Text(
            text = UiStyle.label(style),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = " ›",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * 三色点：底色 / 强调 / 正文。
 *
 * 只写风格名，用户看不出三套差别在哪；颜色比文字快。
 * 描边是必需的——深色风格下深色点会彻底融进背景。
 */
@Composable
private fun StyleDots(style: Int, isDark: Boolean) {
    val colors = remember(style, isDark) { UiStyle.swatch(style, isDark) }
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        colors.forEach { c ->
            Box(
                modifier = Modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(c)
                    .border(
                        0.5.dp,
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f),
                        CircleShape
                    )
            )
        }
    }
}

/**
 * 界面风格二级页。
 *
 * 和「外观」是平级入口，不是外观里的子项：外观管壁纸/字体，
 * 界面风格管配色/圆角/层次，两件事各改各的。
 *
 * 选中即生效（回调直接写 SettingsStore），没有「保存」按钮。
 */
@Composable
private fun UiStyleScreen(
    current: Int,
    isDark: Boolean,
    onSelect: (Int) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(pageBackgroundColor())
            .windowInsetsPadding(WindowInsets.statusBars)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.Default.ArrowBack,
                    contentDescription = "返回",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
            Text(
                text = "界面风格",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(
                    // 这里是「边切边比」的页面：左右留白也锁死，
                    // 否则 18/20dp 两档会让整张卡横向跳 2dp
                    start = STYLE_PAGE_PADDING,
                    end = STYLE_PAGE_PADDING,
                    top = 6.dp,
                    bottom = 24.dp
                ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val optionInset = 8.dp
            SurfaceCard(fixedPadding = PaddingValues(optionInset)) {
                UiStyle.all.forEach { style ->
                    UiStyleOptionRow(
                        style = style,
                        selected = current == style,
                        isDark = isDark,
                        optionShape = RoundedCornerShape(insetCornerRadius(LocalUiMetrics.current.cardRadius, optionInset)),
                        onClick = { onSelect(style) }
                    )
                }
            }

            Text(
                text = "切换后立刻生效，课块颜色也跟着换成这套风格配好的那份；" +
                    "如果你在「外观 → 课程配色」里自己改过，那套选择会按风格记住，切回来还在。",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun UiStyleOptionRow(
    style: Int,
    selected: Boolean,
    isDark: Boolean,
    optionShape: RoundedCornerShape,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // 固定行高，避免选中字重变化推动下面的行。
            .height(STYLE_ROW_HEIGHT)
            .clip(optionShape)
            // 选中底色由这里画，不再靠点击水波纹：
            // 水波纹是「按下出现、松手淡出」的一闪，和真正选中态看起来一样，
            // 每次点都会闪一块灰，还会按点击位置变形 —— 就是用户说的「一直在动」。
            .background(
                if (selected) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
                else Color.Transparent
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StyleDots(style = style, isDark = isDark)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = UiStyle.label(style),
                fontSize = 14.sp,
                lineHeight = 18.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = UiStyle.tagline(style),
                fontSize = 11.sp,
                lineHeight = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = "已选中",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

// ══════════════════════════════════════════════════════════════
// 外观设置
// ══════════════════════════════════════════════════════════════

/**
 * 外观二级页。
 *
 * 四组设置（主题 / 配色 / 字体 / 底栏）原来平铺在「我的」里，一屏被它们占掉大半，
 * 而且每改一项都要在长列表里找位置。收进二级页后一级列表只剩一行摘要。
 *
 * 改动**即时生效**（回调直接写 SettingsStore），所以没有「保存」按钮，
 * 看完返回即可；顶栏返回和系统返回键都走 [onBack]。
 */
@Composable
private fun AppearanceScreen(
    settings: AppSettings,
    isDark: Boolean,
    onThemeModeChange: (Int) -> Unit,
    onColorSchemeChange: (Int) -> Unit,
    onFontLevelChange: (Int) -> Unit,
    onWallpaperScrimChange: (Int) -> Unit,
    currentAppIcon: AppIconManager.Icon,
    onAppIconChange: (AppIconManager.Icon) -> Unit,
    customIcons: List<CustomIconStore.Item>,
    currentCustomId: String?,
    onPickCustomIcon: (Uri) -> Unit,
    onUseCustomIcon: (String) -> Unit,
    onRemoveCustomIcon: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(pageBackgroundColor())
            .windowInsetsPadding(WindowInsets.statusBars)
    ) {
        // 顶栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.Default.ArrowBack,
                    contentDescription = "返回",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
            Text(
                text = "外观",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(
                    start = LocalUiMetrics.current.pagePadding,
                    end = LocalUiMetrics.current.pagePadding,
                    top = 6.dp,
                    bottom = 24.dp
                ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // ── 壁纸：选一张铺在整个 App 底层，各页面背景自动透明 ──
            WallpaperBlock(
                scrim = settings.wallpaperScrim,
                onScrimChange = onWallpaperScrimChange
            )

            // ── 应用图标：切的是 launcher alias，不是重画一张图 ──
            SurfaceCard {
                SettingRowTitle("应用图标")
                Spacer(Modifier.height(12.dp))
                AppIconSection(
                    current = currentAppIcon,
                    onSelect = onAppIconChange,
                    customIcons = customIcons,
                    currentCustomId = currentCustomId,
                    onPickCustom = onPickCustomIcon,
                    onUseCustom = onUseCustomIcon,
                    onRemoveCustom = onRemoveCustomIcon
                )
            }

            SurfaceCard {
                SettingRowTitle("主题模式")
                Spacer(Modifier.height(8.dp))
                ThemeSegmented(
                    current = settings.themeMode,
                    onChange = onThemeModeChange
                )

                Spacer(Modifier.height(18.dp))

                SettingRowTitle("课程配色")
                Spacer(Modifier.height(8.dp))
                ColorSchemeRow(
                    current = settings.colorScheme,
                    isDark = isDark,
                    onChange = onColorSchemeChange
                )

                Spacer(Modifier.height(18.dp))

                FontLevelBlock(
                    level = settings.fontLevel,
                    onChange = onFontLevelChange
                )
            }

            Text(
                text = "改动立刻生效，不用保存，直接返回就行。",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}


/**
 * 应用图标：一行 5 个圆 —— 安卓 / 北信科 / 自定义 / 用过的两张。
 *
 * 「自定义」那格没选过图时显示灰色加号，选过之后显示当前在用的那张，
 * 点它随时可以换一张；右边两格是之前用过的，点一下切回去。
 *
 * 预设走 launcher alias（编译期资源），自定义走桌面快捷方式 ——
 * 因为 alias 的图标运行期改不了，详见 [CustomIconStore] / [LauncherShortcut]。
 */
@Composable
private fun AppIconSection(
    current: AppIconManager.Icon,
    onSelect: (AppIconManager.Icon) -> Unit,
    customIcons: List<CustomIconStore.Item>,
    currentCustomId: String?,
    onPickCustom: (Uri) -> Unit,
    onUseCustom: (String) -> Unit,
    onRemoveCustom: (String) -> Unit,
) {
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri -> if (uri != null) onPickCustom(uri) }
    val pickRequest = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)

    // 当前在用的那张进第 3 格，其余按时间倒序占后两格
    val currentItem = customIcons.firstOrNull { it.id == currentCustomId }
    val history = customIcons.filter { it.id != currentCustomId }.take(2)

    // 固定 5 等分列，左对齐：3 个时右边正好空出两格，加满历史也不会挤动前面的圆
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        IconCell {
            PresetIconSlot(
                label = AppIconManager.Icon.ANDROID.label,
                resId = R.mipmap.ic_launcher,
                selected = current == AppIconManager.Icon.ANDROID,
                onClick = { onSelect(AppIconManager.Icon.ANDROID) }
            )
        }
        IconCell {
            PresetIconSlot(
                label = AppIconManager.Icon.BISTU.label,
                resId = R.mipmap.ic_launcher_bistu,
                selected = current == AppIconManager.Icon.BISTU,
                onClick = { onSelect(AppIconManager.Icon.BISTU) }
            )
        }
        IconCell {
            CustomIconSlot(
                item = currentItem,
                label = "自定义",
                selected = false,
                onClick = { picker.launch(pickRequest) },
                onRemove = null
            )
        }
        IconCell {
            history.getOrNull(0)?.let { item ->
                CustomIconSlot(
                    item = item,
                    label = "用过",
                    selected = false,
                    onClick = { onUseCustom(item.id) },
                    onRemove = { onRemoveCustom(item.id) }
                )
            }
        }
        IconCell {
            history.getOrNull(1)?.let { item ->
                CustomIconSlot(
                    item = item,
                    label = "用过",
                    selected = false,
                    onClick = { onUseCustom(item.id) },
                    onRemove = { onRemoveCustom(item.id) }
                )
            }
        }
    }
}

private val ICON_SLOT_SIZE = 52.dp

/** 一行 5 等分格：内容居中，空格就留白 */
@Composable
private fun RowScope.IconCell(content: @Composable () -> Unit) {
    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
        content()
    }
}

/** 预设图标：真实 mipmap + 选中描边 */
@Composable
private fun PresetIconSlot(label: String, resId: Int, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(ICON_SLOT_SIZE)
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .size(ICON_SLOT_SIZE)
                .clip(CircleShape)
                .then(
                    if (selected) Modifier.border(2.dp, colors.primary, CircleShape) else Modifier
                ),
            contentAlignment = Alignment.Center
        ) {
            AndroidView(
                factory = { ctx ->
                    ImageView(ctx).apply {
                        setImageResource(resId)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    }
                },
                modifier = Modifier
                    .size(if (selected) 44.dp else 48.dp)
                    .clip(CircleShape)
            )
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            maxLines = 1,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) colors.primary else colors.onSurfaceVariant
        )
    }
}

/**
 * 自定义图标格：没图时是灰色加号，有图时显示那张图。
 *
 * @param onRemove 非空时右上角出现 ×（历史那两格才给删，当前这格点一下是换图）
 */
@Composable
private fun CustomIconSlot(
    item: CustomIconStore.Item?,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    onRemove: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    var thumb by remember(item?.file?.path) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(item?.file?.path) {
        val file = item?.file ?: return@LaunchedEffect
        thumb = withContext(Dispatchers.IO) {
            CustomIconStore.decodeSquareFile(file, 128)?.asImageBitmap()
        }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(ICON_SLOT_SIZE)) {
        Box(modifier = Modifier.size(ICON_SLOT_SIZE)) {
            Box(
                modifier = Modifier
                    .size(ICON_SLOT_SIZE)
                    .clip(CircleShape)
                    .then(
                        if (selected) Modifier.border(2.dp, colors.primary, CircleShape) else Modifier
                    )
                    .clickable(onClick = onClick),
                contentAlignment = Alignment.Center
            ) {
                val bmp = thumb
                when {
                    bmp != null -> Image(
                        bitmap = bmp,
                        contentDescription = label,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(ICON_SLOT_SIZE)
                            .clip(CircleShape)
                    )
                    item == null -> {
                        // 灰加号
                        Box(
                            modifier = Modifier
                                .size(ICON_SLOT_SIZE)
                                .clip(CircleShape)
                                .background(colors.onSurface.copy(alpha = 0.06f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = "选一张图做图标",
                                tint = colors.onSurfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                    else -> Box(
                        modifier = Modifier
                            .size(ICON_SLOT_SIZE)
                            .clip(CircleShape)
                            .background(colors.onSurface.copy(alpha = 0.08f))
                    )
                }
            }
            if (onRemove != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(colors.surface)
                        .border(1.dp, colors.outline.copy(alpha = 0.4f), CircleShape)
                        .clickable(onClick = onRemove),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "删除这张图标",
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(11.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            maxLines = 1,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) colors.primary else colors.onSurfaceVariant
        )
    }
}

/** 主题三段选择。比三个 RadioButton 占的纵向空间少一半 */
@Composable
private fun ThemeSegmented(current: Int, onChange: (Int) -> Unit) {
    val options = listOf(
        ThemeMode.SYSTEM to "跟随系统",
        ThemeMode.LIGHT to "浅色",
        ThemeMode.DARK to "深色"
    )
    val colors = MaterialTheme.colorScheme
    val isDark = colors.background.luminance() < 0.5f
    // 轨道用 onSurface 的极淡实色，**不能**用 surfaceVariant：
    // iOS 的 surfaceVariant 是「白 38%」、卡片是「白 55%」，两者叠起来只差两个色阶，
    // 整条控件等于「三个灰字直接浮在白卡上」——既看不出哪项被选中，字也发灰。
    // 用户反馈的就是这个：对比度太低。
    val track = colors.onSurface.copy(alpha = if (isDark) 0.07f else 0.12f)
    // 选中块：浅色是纯白（靠一层薄影与轨道分开），深色比轨道亮一档
    val thumb = if (isDark) colors.onSurface.copy(alpha = 0.13f) else Color.White
    val metrics = LocalUiMetrics.current
    val trackRadius = insetCornerRadius(metrics.cardRadius, metrics.cardPadding)
    val trackInset = 3.dp
    val thumbShape = RoundedCornerShape(insetCornerRadius(trackRadius, trackInset))

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(trackRadius))
            .background(track)
            .padding(trackInset),
        horizontalArrangement = Arrangement.spacedBy(trackInset)
    ) {
        options.forEach { (mode, label) ->
            val selected = current == mode
            Box(
                modifier = Modifier
                    .weight(1f)
                    // 阴影必须画在 clip 外面，写在 clip 之后会被裁掉
                    .then(
                        if (selected) {
                            Modifier.shadow(
                                elevation = 3.dp,
                                shape = thumbShape,
                                clip = false,
                                ambientColor = Color(0x14000000),
                                spotColor = Color(0x26000000)
                            )
                        } else {
                            Modifier
                        }
                    )
                    .clip(thumbShape)
                    .background(if (selected) thumb else Color.Transparent)
                    .clickable { onChange(mode) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    fontSize = 12.sp,
                    // 选中项再加一档字重：只靠颜色区分，缩到 12sp 后很难一眼看出来
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) colors.onSurface
                    else colors.onSurface.copy(alpha = 0.78f)
                )
            }
        }
    }
}

/**
 * 课程配色：默认「跟随」界面风格，另外三套是显式覆盖。
 *
 * 「跟随」放第一位，因为它是默认值，也是与方向稿一比一的那一档。
 */
@Composable
private fun ColorSchemeRow(current: Int, isDark: Boolean, onChange: (Int) -> Unit) {
    val style = LocalUiStyle.current
    val metrics = LocalUiMetrics.current
    val optionShape = RoundedCornerShape(insetCornerRadius(metrics.cardRadius, metrics.cardPadding))
    val options = listOf(
        CourseColorScheme.FOLLOW_STYLE to "跟随",
        CourseColorScheme.SCHOOL to "学校",
        CourseColorScheme.MORANDI to "莫兰迪",
        CourseColorScheme.DOPAMINE to "多巴胺"
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        options.forEach { (scheme, label) ->
            val selected = current == scheme
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(optionShape)
                    .background(
                        if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                        else MaterialTheme.colorScheme.surfaceVariant
                    )
                    .border(
                        width = if (selected) 1.dp else 0.dp,
                        color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                        shape = optionShape
                    )
                    .clickable { onChange(scheme) }
                    .padding(vertical = 9.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    CourseColors.sampleSwatches(scheme, isDark, style = style).take(4).forEach { c ->
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(c)
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (selected) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(11.dp)
                        )
                        Spacer(Modifier.width(2.dp))
                    }
                    Text(
                        text = label,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                        color = if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/**
 * 字体档位。
 *
 * 标题写「全局字体大小」而不是「课表字体」——它现在真的影响整个 App。
 * 下面的预览块仍然是课表样张（因为课表是最容易看出差别的界面），
 * 但要包一层 fontScale=1，否则预览会比课表里实际渲染的大一圈。
 */
@Composable
private fun FontLevelBlock(level: Int, onChange: (Int) -> Unit) {
    val safe = FontLevel.sanitize(level)

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "字体大小",
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = "${FontLevel.label(safe)} · 课名 ${CourseTypography.charsPerLine(safe)} 字/行",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.primary
        )
    }

    DiscreteSlider(
        value = safe,
        onValueChange = onChange,
        steps = 3,
        modifier = Modifier.padding(top = 4.dp)
    )

    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        listOf("小", "中", "大").forEachIndexed { index, label ->
            Text(
                text = label,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = when (index) {
                    0 -> TextAlign.Start
                    1 -> TextAlign.Center
                    else -> TextAlign.End
                },
                modifier = Modifier.weight(1f)
            )
        }
    }

    Spacer(Modifier.height(10.dp))

    // 课表样张：必须关掉全局 fontScale，否则「大」档下预览比实际课表还大
    val base = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(density = base.density, fontScale = 1f)
    ) {
        FontPreview(level = safe)
    }
}

/**
 * 课表样张：按真实列宽渲染一个「2 节课」的课块，和课表里看到的完全同构。
 *
 * 不做「1 节课」的预览，是因为那种课块在课表里本来就不显示时间和教室
 * （56dp 放不下三行），预览要能代表实际效果才不会误导。
 */
@Composable
private fun FontPreview(level: Int) {
    val screenWidthDp = LocalConfiguration.current.screenWidthDp.toFloat()
    val columnWidth = CourseTypography.columnWidthDp(screenWidthDp)
    val chars = CourseTypography.charsPerLine(level)
    val titleSp = CourseTypography.titleSizeSp(columnWidth, chars)

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val sample = "现代前沿传感技术"
    val previewStyle = LocalUiStyle.current
    val bg = CourseColors.backgroundOf(
        originalHex = "#D3EAFD",
        courseName = sample,
        scheme = CourseColorScheme.FOLLOW_STYLE,
        isDark = isDark,
        style = previewStyle
    )
    // 预览卡要和真实课块长得一样，所以文字也走同一套
    val (fg, sub) = CourseColors.textPairStyle(
        index = CourseColors.indexOf(sample),
        tone = UiStyle.courseTone(previewStyle, isDark),
        background = bg,
        isDark = isDark
    )

    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .width(columnWidth.dp)
                .height(112.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(bg)
                .padding(1.5.dp)
        ) {
            Column(modifier = Modifier.padding(2.dp)) {
                Text(
                    text = sample,
                    fontSize = titleSp.sp,
                    lineHeight = (titleSp * 1.3f).sp,
                    fontWeight = FontWeight.Medium,
                    color = fg,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(1.dp))
                Text(
                    text = "09:50",
                    fontSize = (titleSp * 0.8f).sp,
                    lineHeight = (titleSp * 0.8f * 1.25f).sp,
                    color = sub.copy(alpha = 0.8f),
                    maxLines = 1
                )
                Text(
                    text = "@教室1",
                    fontSize = (titleSp * 0.9f).sp,
                    lineHeight = (titleSp * 0.9f * 1.25f).sp,
                    color = sub,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(Modifier.width(12.dp))

        Text(
            text = "样张按手机真实列宽渲染，和课表里一模一样",
            fontSize = 11.sp,
            lineHeight = 15.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
    }
}

// ══════════════════════════════════════════════════════════════
// 通用小组件
// ══════════════════════════════════════════════════════════════

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        fontSize = 11.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp)
    )
}

/**
 * 列表行统一高度。
 *
 * 外观（单行卡）、其他（多行卡）、退出登录（单行卡）三块原来高度各不相同：
 * 外观 48dp、其他每行 24dp、退出登录 68dp，摞在一起很参差。
 * 统一成 44dp 后：单行卡都是 12+44+12=68dp，多行卡里每一行也是 44dp。
 */

/** 蒙层滑块的步长（百分比）：0/10/…/100 共 11 档，太细反而是折磨 */
private const val SCRIM_STEP = 10

/**
 * 「界面风格」页的固定几何。
 *
 * 这一页是拿来**对照**三套风格的：卡片内边距、行高、左右留白只要跟着风格变，
 * 每切一次列表就整体挪一下，看起来像一直在动。所以留白与行高锁死一套数值，
 * 与当前选中的风格无关。
 *
 * 例外是圆角：行内高亮块读的仍是 `LocalUiMetrics.current.cardRadius`（当前三套都是 22dp），
 * 因为外层卡片的圆角跟着风格走，内层只有同样读风格值才能保持同心；
 * 锁成常量会在某套半径被改动时让内外圆角错开。要真正锁死，得连卡片的圆角一起锁。
 */
private val STYLE_PAGE_PADDING = 20.dp
private val STYLE_ROW_HEIGHT = 52.dp

@Composable
private fun SurfaceCard(
    /**
     * 固定内边距。
     *
     * 各风格自己的 cardPadding 是 13~16dp 不等，普通设置页跟着走没关系；
     * 但「界面风格」这种**一边切风格一边对照**的页面，卡片内边距一变，
     * 六行的位置就整体上下跳 3dp，看着像一直在动。传了它就锁死。
     */
    fixedPadding: PaddingValues? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val m = LocalUiMetrics.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .styleCard()
            // 上下留白比卡片内边距再收 6dp：一行 38dp 撑起厚厚的上下留白，
            // 整张卡看着就是「一栏占了一大片」，用户明确嫌高
            .padding(
                fixedPadding ?: PaddingValues(
                    horizontal = m.cardPadding,
                    vertical = m.cardPadding - 6.dp
                )
            ),
        content = content
    )
}

@Composable
private fun SettingRowTitle(text: String) {
    Text(
        text = text,
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurface
    )
}

@Composable
private fun ActionRow(
    title: String,
    trailing: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .height(LocalUiMetrics.current.rowHeight),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            fontSize = 14.sp,
            color = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
            modifier = Modifier.weight(1f)
        )
        trailing?.let {
            Text(
                text = it,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                    alpha = if (enabled) 1f else 0.55f
                )
            )
        }
        if (enabled) {
            Text(
                text = " ›",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * 壁纸块：预览 + 选择 / 更换 / 移除。
 *
 * 选图走系统相册（PickVisualMedia），选完 [AppWallpaper] 会把图复制到私有目录并 +1 版本，
 * 底层的 [com.bistu.allthebistu.ui.theme.WallpaperBackdrop] 看到版本变化会自动重解，
 * 所以这里不需要把 Bitmap 往上层传。
 */
@Composable
private fun WallpaperBlock(scrim: Int, onScrimChange: (Int) -> Unit) {
    val context = LocalContext.current
    var error by remember { mutableStateOf<String?>(null) }
    // 滑块用本地状态跟手；值本身仍写回 SettingsStore
    var localScrim by remember { mutableIntStateOf(scrim) }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        error = if (AppWallpaper.set(context, uri)) null else "这张图读不出来，换一张试试"
    }

    val preview = rememberWallpaperPreview()

    SurfaceCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                if (preview != null) {
                    Image(
                        bitmap = preview,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Text(
                        text = "无",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "壁纸",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (AppWallpaper.enabled) {
                        "已开启，所有页面生效"
                    } else {
                        "从相册选一张，铺满整个 App"
                    },
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            TextButton(
                onClick = {
                    picker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                }
            ) {
                Text(if (AppWallpaper.enabled) "更换" else "选择", fontSize = 13.sp)
            }

            if (AppWallpaper.enabled) {
                TextButton(onClick = { AppWallpaper.clear(context) }) {
                    Text(
                        text = "移除",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        // 蒙层强度：拖到「透」照片更明显但字会发灰，拖到「遮」更清楚但图几乎看不见。
        // 用本地状态跟手，避免读 DataStore 回到界面时把滑块弹回去。
        if (AppWallpaper.enabled) {
            Spacer(Modifier.height(6.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "蒙层",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "$localScrim%",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            DiscreteSlider(
                value = localScrim / SCRIM_STEP,
                onValueChange = { index ->
                    val v = (index * SCRIM_STEP).coerceIn(0, 100)
                    if (v != localScrim) {
                        localScrim = v
                        onScrimChange(v)
                    }
                },
                steps = 100 / SCRIM_STEP + 1,
                showTicks = false,
                modifier = Modifier.padding(top = 2.dp)
            )

            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                Text(
                    text = "透",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "遮",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        error?.let {
            Spacer(Modifier.height(4.dp))
            Text(
                text = it,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun AboutDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("关于", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column {
                Text(
                    text = "All the BISTU · v${versionName(context)}",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "北京信息科技大学学生自制的课程表 App。" +
                        "课表、成绩、一卡通数据都直接来自学校系统，不经过任何第三方服务器。",
                    fontSize = 12.sp,
                    lineHeight = 19.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "登录使用学校统一身份认证（CAS + 国密 SM2），" +
                        "密码只在登录那一瞬使用，不会被保存。",
                    fontSize = 12.sp,
                    lineHeight = 19.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "Powered by Azurite & 待雪晴季\n" +
                        "同时感谢所有为本项目做出贡献的同学们！！",
                    fontSize = 12.sp,
                    lineHeight = 19.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

/** 读安装包的 versionName，不在代码里硬编码版本号 */
private fun versionName(context: Context): String = runCatching {
    context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "—"
}.getOrDefault("—")
