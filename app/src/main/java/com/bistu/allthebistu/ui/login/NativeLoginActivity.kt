package com.bistu.allthebistu.ui.login

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.bistu.allthebistu.data.log.AppLog
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bistu.allthebistu.data.auth.BistuAuth
import com.bistu.allthebistu.data.auth.JwxtApi
import com.bistu.allthebistu.data.auth.LoginResult
import com.bistu.allthebistu.data.auth.SessionStore
import com.bistu.allthebistu.data.auth.TestAccount
import com.bistu.allthebistu.data.prefs.AppSettings
import com.bistu.allthebistu.data.prefs.SettingsStore
import com.bistu.allthebistu.ui.schedule.LoadErrorText
import com.bistu.allthebistu.ui.theme.Study1Theme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 全局登录状态持有者。
 *
 * 用 mutableStateOf 让 Compose 能观察到变化，登录成功后主界面自动刷新。
 *
 * 会话持久化：
 *  - 登录成功后把 Cookie 写入 [SessionStore]，冷启动时由 [restore] 还原。
 *  - 退出登录时同时清空内存与磁盘。
 */
object AuthHolder {
    var auth: BistuAuth? = null
        private set

    /** Compose 可观察的登录状态 */
    var isLoggedIn by mutableStateOf(false)
        private set

    /**
     * 当前是否是[TestAccount]的本地测试会话。
     *
     * 测试会话没有 [auth]（不出网、没有 Cookie），但 [isLoggedIn] 为 true，
     * 界面按「已登录」渲染；各业务模块看到这个标记就走本地随机数据。
     */
    var isTestSession by mutableStateOf(false)
        private set

    /** 会话是否已从磁盘恢复过（避免重复恢复） */
    private var restored = false

    /** 当前会话是否来自持久化恢复（用于区分「刚登录」和「启动恢复」） */
    var restoredFromDisk: Boolean = false
        private set

    /**
     * 登录成功后调用：更新内存状态并落盘。
     */
    fun setAuth(newAuth: BistuAuth, context: Context? = null) {
        auth = newAuth
        attachPersistence(newAuth)
        isLoggedIn = newAuth.isLoggedIn()
        restoredFromDisk = false
        // 记下 Context：Cookie 变更回调是异步触发的，那时拿不到调用方的 context
        if (context != null) appContext = context.applicationContext
        // 落盘：保存 Cookie 供下次冷启动使用
        val ctx = context ?: appContext
        if (ctx != null && isLoggedIn) {
            val count = newAuth.exportCookies().size
            SessionStore(ctx).save(newAuth.exportCookies())
            AppLog.d("AuthHolder", "setAuth: 已持久化 $count 个 Cookie")
        }
    }

    /**
     * 测试账号登录：只记状态，不建真实会话。
     *
     * 刻意把 [auth] 置空 —— 业务层凡是 `auth ?: return` 的地方都会自动跳过网络，
     * 这样「模拟登录」不可能因为某个漏改的分支真的去请求学校服务器。
     */
    fun setTestSession(context: Context, profile: TestAccount.Profile) {
        auth?.onCookiesChanged = null
        auth = null
        isTestSession = true
        isLoggedIn = true
        restoredFromDisk = false
        restored = true
        appContext = context.applicationContext
        // 「我的」页的学号读的是 SessionStore，这里存一份随机学号
        SessionStore(context).saveUsername(profile.studentNo)
        context.getSharedPreferences(TEST_PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(TEST_ACTIVE, true).apply()
        AppLog.d("AuthHolder", "setTestSession: 测试账号 ${profile.studentNo} 已启用")
    }

    /**
     * App 启动时调用：从磁盘恢复会话。
     *
     * @return 恢复成功返回 true（此时 isLoggedIn 已为 true）
     */
    fun restore(context: Context): Boolean {
        if (restored) return isLoggedIn
        restored = true
        appContext = context.applicationContext

        if (restoreTestSession(context)) return true

        val stored = SessionStore(context).load()
        if (stored.isEmpty()) {
            AppLog.d("AuthHolder", "restore: 没有可恢复的会话")
            return false
        }

        val newAuth = BistuAuth()
        val count = newAuth.restoreCookies(stored)
        if (count == 0) {
            AppLog.d("AuthHolder", "restore: Cookie 全部还原失败，清理存储")
            SessionStore(context).clear()
            return false
        }

        auth = newAuth
        attachPersistence(newAuth)
        isLoggedIn = newAuth.isLoggedIn()
        restoredFromDisk = isLoggedIn
        AppLog.d("AuthHolder", "restore: 还原 $count 个 Cookie, isLoggedIn=$isLoggedIn")
        return isLoggedIn
    }

    /**
     * 重新把当前 Cookie 落盘（例如同步成功后刷新有效期）。
     */
    fun persist(context: Context? = null) {
        val ctx = context ?: appContext ?: return
        val a = auth ?: return
        if (a.isLoggedIn()) {
            SessionStore(ctx).save(a.exportCookies())
        }
    }

    // ── Cookie 变更自动落盘 ──
    //
    // 为什么需要：换票会从 Set-Cookie 拿到**新的**教务会话，但在加上这段之前，
    // 新会话只存在于内存，要等「同步成功」才跟着 persist() 一起落盘。
    // 于是「强杀」就成了一个丢失窗口：
    //   冷启动恢复旧 Cookie → 探活失败 → 换票成功 → 用户这时杀进程
    //   → 新会话没落盘 → 下次又是同一套旧 Cookie，再探活、再换票。
    // 看着像「用一会儿就变慢/刷不出来」，实际是每次都在重走一遍换票链。

    private val persistHandler by lazy { Handler(Looper.getMainLooper()) }
    private val persistExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var persistScheduled = false

    /** 给 [BistuAuth] 挂上「Cookie 一变就落盘」的监听 */
    private fun attachPersistence(a: BistuAuth) {
        a.onCookiesChanged = { schedulePersist() }
    }

    /**
     * 合并短时间内的多次变更，只写一次盘。
     *
     * 一次换票会连跳好几跳（sso → cas → jwxt），每跳都可能带 Set-Cookie，
     * 逐个写盘没必要；合并成一次既不会漏（真要杀进程时通常早已落盘），
     * 也不会把磁盘 IO 打满。
     */
    private fun schedulePersist() {
        synchronized(this) {
            if (persistScheduled) return
            persistScheduled = true
        }
        persistHandler.postDelayed({
            synchronized(this) { persistScheduled = false }
            persistExecutor.execute { persist() }
        }, PERSIST_DEBOUNCE_MS)
    }

    /**
     * 自动登录：尝试用已持久化的 Cookie 静默恢复登录态。
     *
     * 与 [restore] 的区别：
     *  - [restore] 只在 App 启动时调一次，用于还原内存中的 BistuAuth
     *  - [autoLogin] 是「确保登录可用」的入口
     *
     * **不做网络校验**（刻意的）：校验会产生一次请求，
     * 网络差时（连接超时 20s）会把首屏卡住。这里只负责把 Cookie 装回内存，
     * 真正的有效性由随后的 [ScheduleRepository.loadSchedule] 判定——
     * 它失败时会触发 onSessionExpired 回调清理会话。
     *
     * 注意：**不会重新输入账号密码**。不保存密码是刻意设计（安全优先）。
     */
    fun autoLogin(context: Context): AutoLoginResult {
        appContext = context.applicationContext

        // ⓪ 测试账号：冷启动时按磁盘里的标记直接恢复，不再走 Cookie 那一套
        if (isTestSession) {
            AppLog.d("AuthHolder", "autoLogin: 测试会话可用，直接复用")
            return AutoLoginResult.Success(reusedFromMemory = true)
        }
        if (restoreTestSession(context)) {
            AppLog.d("AuthHolder", "autoLogin: 已从磁盘恢复测试会话")
            return AutoLoginResult.Success(reusedFromMemory = true)
        }

        // ① 内存里已经有可用会话 → 直接复用
        val existing = auth
        if (existing != null && existing.isLoggedIn()) {
            AppLog.d("AuthHolder", "autoLogin: 内存会话可用，直接复用")
            return AutoLoginResult.Success(reusedFromMemory = true)
        }

        // ② 尝试从磁盘恢复
        val stored = SessionStore(context).load()
        if (stored.isEmpty()) {
            AppLog.d("AuthHolder", "autoLogin: 没有持久化会话，需要手动登录")
            return AutoLoginResult.NeedManual(reason = "没有保存的登录状态")
        }

        val newAuth = BistuAuth()
        val count = newAuth.restoreCookies(stored)
        if (count == 0) {
            AppLog.d("AuthHolder", "autoLogin: Cookie 还原失败，需要手动登录")
            SessionStore(context).clear()
            return AutoLoginResult.NeedManual(reason = "登录状态已损坏")
        }

        // ③ 装上即可，不阻塞首屏。有效性交给后续请求判定。
        auth = newAuth
        attachPersistence(newAuth)
        isLoggedIn = newAuth.isLoggedIn()
        restoredFromDisk = isLoggedIn
        AppLog.d("AuthHolder", "autoLogin: 恢复 $count 个 Cookie，isLoggedIn=$isLoggedIn")
        return if (isLoggedIn) {
            AutoLoginResult.Success(reusedFromMemory = false)
        } else {
            AutoLoginResult.NeedManual(reason = "登录状态不完整")
        }
    }

    /** 退出登录：清内存 + 清磁盘 */
    fun clear(context: Context? = null) {
        // 先取消未执行的防抖落盘，防止退出瞬间又把旧会话写回磁盘
        synchronized(this) {
            persistHandler.removeCallbacksAndMessages(null)
            persistScheduled = false
        }
        // 先摘掉监听：否则 clearCookies() 会触发一次「变更落盘」，
        // 在退出流程里多写一遍盘（而且是在会话刚被清空之后）
        auth?.onCookiesChanged = null
        auth?.clearCookies()
        auth = null
        isTestSession = false
        isLoggedIn = false
        restoredFromDisk = false
        // 复位恢复标记：退出后若用户重新登录并重启，仍应能正常恢复
        restored = false
        val ctx = context ?: appContext
        if (ctx != null) {
            SessionStore(ctx).clearAll()
            ctx.getSharedPreferences(TEST_PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        }
        AppLog.d("AuthHolder", "clear: 已退出登录")
    }

    /**
     * 磁盘上是否存着「测试会话」标记。
     *
     * 单独用 SharedPreferences 而不是复用 [SessionStore]：
     * SessionStore 存的是 Cookie JSON，往里塞一个布尔会污染它的格式。
     */
    private fun restoreTestSession(context: Context): Boolean {
        if (!TestAccount.ENABLED) return false
        val active = context.getSharedPreferences(TEST_PREFS, Context.MODE_PRIVATE)
            .getBoolean(TEST_ACTIVE, false)
        if (!active) return false
        isTestSession = true
        isLoggedIn = true
        restored = true
        return true
    }

    /** Application Context（由 restore / setAuth 注入） */
    private var appContext: Context? = null

    /** Cookie 变更后延迟多久落盘（合并一次换票里的多跳 Set-Cookie） */
    private const val PERSIST_DEBOUNCE_MS = 400L

    /** 测试会话标记（不放 DataStore：启动时要同步读，不能等 Flow） */
    private const val TEST_PREFS = "test_session"
    private const val TEST_ACTIVE = "active"
}

/** 自动登录结果 */
sealed interface AutoLoginResult {
    /** 登录可用 */
    data class Success(
        /** true 表示直接复用了内存中的会话，没有走磁盘 */
        val reusedFromMemory: Boolean
    ) : AutoLoginResult

    /** 需要用户手动登录 */
    data class NeedManual(val reason: String) : AutoLoginResult
}

/**
 * 原生登录页（CAS + SM2）。
 *
 * 登录成功后把 BistuAuth 存到 AuthHolder，主界面刷新即可拉真实课表。
 */
class NativeLoginActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            // 同超星登录页：主题/风格要按用户在「我的 → 外观」里的选择来，
            // 走 Study1Theme 默认值会跟随系统，系统深色时会出现白字压浅底
            val context = LocalContext.current
            val settingsStore = remember { SettingsStore(context) }
            val settings by settingsStore.settings.collectAsState(initial = AppSettings())
            Study1Theme(themeMode = settings.themeMode, uiStyle = settings.uiStyle) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    NativeLoginScreen(
                        onClose = { finish() },
                        onSuccess = { finish() }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NativeLoginScreen(
    onClose: () -> Unit,
    onSuccess: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val auth = remember { BistuAuth() }

    // 预填上次登录的学号（只记学号，不保存密码）
    var username by remember { mutableStateOf(SessionStore(context).loadUsername()) }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var logs by remember { mutableStateOf<List<String>>(emptyList()) }
    var success by remember { mutableStateOf(false) }

    // 登录失败后的强制冷却（秒）。一次失败就锁 10 秒 —— 学校 SSO 是
    // 「同账号连续失败 N 次 → 临时锁定 M 分钟」，失败后立刻连点只会把自己锁在外面，
    // 所以这里替用户强制停一下手。
    var cooldown by remember { mutableStateOf(0) }
    // 非空就弹窗：把「为什么失败 + 该核对什么」摆到眼前。
    // 以前只往日志里塞一行，用户根本不看，只会接着点登录
    var failDialog by remember { mutableStateOf<LoginFailDialog?>(null) }

    // 倒计时：cooldown 每次变化就延时 1 秒再减 1，链式递减到 0
    LaunchedEffect(cooldown) {
        if (cooldown > 0) {
            delay(1000)
            cooldown -= 1
        }
    }

    fun addLog(msg: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(Date())
        logs = (logs + "[$time] $msg").takeLast(40)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("登录教务系统") },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // ── 学号 ──
            Text("学号", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                enabled = !loading && !success,
                placeholder = { Text("请输入学号") },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Next
                )
            )

            // ── 密码 ──
            Text("密码", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                enabled = !loading && !success,
                placeholder = { Text("请输入密码") },
                visualTransformation = if (showPassword) VisualTransformation.None
                else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done
                ),
                trailingIcon = {
                    IconButton(onClick = { showPassword = !showPassword }) {
                        Text(
                            if (showPassword) "隐藏" else "显示",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            )

            // ── 登录按钮 ──
            Button(
                onClick = {
                    if (username.isBlank() || password.isBlank()) {
                        addLog("学号和密码不能为空")
                        return@Button
                    }
                    // ── 测试账号：整套流程本地模拟，一个请求都不发 ──
                    if (TestAccount.matches(username.trim(), password)) {
                        loading = true
                        logs = emptyList()
                        scope.launch {
                            val profile = TestAccount.newProfile()
                            addLog("正在连接服务器…")
                            delay(450)
                            addLog("TLS 握手完成，SSO 会话已建立")
                            delay(350)
                            addLog("正在同步教务 / 一卡通 / 学业数据…")
                            AuthHolder.setTestSession(context, profile)
                            SettingsStore(context).setNickname(profile.nickname)
                            delay(400)
                            addLog("✅ 登录成功（本地测试会话）")
                            addLog("服务器: info.bistu.edu.cn · 已连接")
                            addLog("学号 ${profile.studentNo}")
                            addLog("${profile.college} · ${profile.major} · ${profile.className}")
                            addLog("一卡通余额: ∞")
                            success = true
                            loading = false
                            delay(450)
                            onSuccess()
                        }
                        return@Button
                    }
                    loading = true
                    logs = emptyList()
                    scope.launch {
                        try {
                            addLog("正在建立 SSO 会话…")
                            // 学号去掉首尾空白（复制粘贴常带空格）；
                            // 密码不能 trim —— 有的密码本身就以空格开头/结尾，
                            // 一 trim 就变成「密码错误」，而用户看不出问题在哪
                            val result = auth.fullLogin(username.trim(), password)
                            // 只取第一行：完整说明紧接着会在 ❌ 那行和弹窗里各出现一次，
                            // 三处都贴全文只会把日志刷满
                            addLog(
                                "登录返回: code=${result.code} " +
                                        result.message.lineSequence().first().take(40)
                            )
                            // 只在「会话没建立」这一种失败下才值得看 flowKey。
                            // 服务端 500 时 flowKey 照样是几十个字符，打出来只会让人以为会话有问题
                            if (result.code == BistuAuth.CODE_FLOWKEY_MISSING) {
                                addLog(
                                    "会话状态: flowKey " +
                                            auth.getFlowKey().let {
                                                if (it.isBlank()) "缺失" else "${it.length} 字符"
                                            }
                                )
                            }

                            if (result.isSuccess) {
                                addLog("✅ 统一身份认证登录成功！")

                                // 立即验证能否拉课表。
                                // 注意：这一步失败**不能**让整次登录算失败 ——
                                // 校外连不上教务是常态（教务只对校园网开放），
                                // 但 SSO 会话是有效的，存下来，连上校园网后能自动同步。
                                if (result.jwxtReady) {
                                    addLog("教务系统会话已建立，正在获取课表…")
                                    runCatching { JwxtApi(auth).fetchSchedule() }
                                        .onSuccess { schedule ->
                                            addLog("✅ 课表获取成功！")
                                            addLog("共 ${schedule.courses.size} 条课程")
                                            addLog("学生: ${schedule.studentName}")
                                            addLog("班级: ${schedule.className}")
                                            addLog("学期: ${schedule.termCode}")
                                        }
                                        .onFailure { e ->
                                            addLog("⚠️ 课表暂时没拉到：${LoadErrorText.describe(e)}")
                                        }
                                } else {
                                    addLog("⚠️ 已登录，但教务系统没连上")
                                    addLog("提示: 教务系统只对校园网开放，校外请先连校园网或学校 VPN。")
                                    addLog("登录状态已保存，连上校园网后打开 App 会自动同步。")
                                }

                                // 保存到全局并持久化，供主界面使用 & 下次免登录
                                AuthHolder.setAuth(auth, context)
                                // 记住学号（只记学号，不保存密码）
                                SessionStore(context).saveUsername(username.trim())
                                addLog("✅ 会话已保存，下次启动免登录")
                                success = true
                            } else {
                                addLog("❌ ${result.friendlyMessage}")
                                when {
                                    // 学校那边挂了：网络类建议全是误导，直接说清楚
                                    result.code == BistuAuth.CODE_SSO_UNAVAILABLE ->
                                        addLog("提示: 这不是你的账号被限制，也和校园网/VPN 无关；过几分钟再试即可")
                                    result.isSessionIssue ->
                                        addLog("提示: 若连校园网，请先在浏览器完成上网认证；关闭 VPN/代理后再试")
                                }
                                // 任何一次失败都强制停手 10 秒，并弹窗说清该核对什么；
                                // 但学校服务端故障时凭证压根没发出去，没必要罚等
                                cooldown = if (result.code == BistuAuth.CODE_SSO_UNAVAILABLE) 0
                                else LOGIN_COOLDOWN_SECONDS
                                failDialog = if (result.isLocked) {
                                    addLog("⚠️ 账号可能已被学校侧临时锁定，先别重试")
                                    LoginFailDialog(
                                        title = "账号可能已被临时锁定",
                                        body = lockedHint(result)
                                    )
                                } else {
                                    LoginFailDialog(
                                        title = "登录失败",
                                        body = failHint(result)
                                    )
                                }
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            addLog("❌ 异常: ${e.javaClass.simpleName}: ${e.message}")
                            AppLog.e("NativeLogin", "登录异常", e)
                            // 异常也算一次失败：同样停 10 秒，避免手快一直戳
                            cooldown = LOGIN_COOLDOWN_SECONDS
                            failDialog = LoginFailDialog(
                                title = "登录出错",
                                body = "请求过程中出错：${e.javaClass.simpleName}\n\n" +
                                        "已暂停登录 $LOGIN_COOLDOWN_SECONDS 秒。\n" +
                                        "连着校园网的话，请先在浏览器完成上网认证；" +
                                        "挂了 VPN/代理请先关闭。"
                            )
                        } finally {
                            loading = false
                        }
                    }
                },
                enabled = !loading && !success && cooldown == 0,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("登录中…")
                } else if (cooldown > 0) {
                    // 冷却期间按钮不可点，把剩余秒数直接写在按钮上
                    Text("请先核对信息（${cooldown}s）")
                } else {
                    Text("登录")
                }
            }

            // ── 成功后按钮 ──
            if (success) {
                Button(
                    onClick = onSuccess,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("进入课表")
                }
            }

            // ── 日志 ──
            if (logs.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("执行日志", fontSize = 13.sp)
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        logs.forEach { line ->
                            Text(
                                text = line,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                lineHeight = 14.sp
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
            Text(
                text = "说明：密码只在本机内存中用于 SM2 加密，不会保存、不会上传。",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    // 失败弹窗。按钮那边已经在倒计时锁着，这里讲清「为什么失败、下一步核对什么」，
    // 而不是让人对着日志里一行 ❌ 猜
    failDialog?.let { dialog ->
        AlertDialog(
            onDismissRequest = { failDialog = null },
            title = { Text(dialog.title) },
            text = {
                Text(
                    text = dialog.body,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(onClick = { failDialog = null }) { Text("知道了") }
            }
        )
    }
}

/** 一次登录失败后强制冷却的秒数 */
private const val LOGIN_COOLDOWN_SECONDS = 10

/** 失败弹窗的内容 */
private data class LoginFailDialog(val title: String, val body: String)

/**
 * 普通失败的提示：先说服务端给了什么，再列出该核对的三件事。
 *
 * 刻意把「会累积错误次数」写出来 —— 很多人不知道连点会触发学校侧的临时锁定，
 * 以为只是自己手气不好。
 */
private fun failHint(result: LoginResult): String = buildString {
    appendLine(result.friendlyMessage)
    if (result.code == BistuAuth.CODE_SSO_UNAVAILABLE) {
        // 学校侧 500：密码根本没发出去，让他去核对学号密码、警告「输错会被锁」全是误导
        appendLine()
        append("这种情况重试也不会变好，等学校修好即可；本机不用做任何设置改动。")
        return@buildString
    }
    appendLine()
    appendLine("已暂停登录 $LOGIN_COOLDOWN_SECONDS 秒，请先核对：")
    appendLine("· 学号是不是本人的（不是工号，也不是手机号）")
    appendLine("· 密码有没有多余空格、大小写是否对")
    appendLine("· 连着校园网的话，先在浏览器完成上网认证")
    appendLine()
    append("连续输错会累积到学校侧的错误次数里，多了会被临时锁定，别急着连点。")
}

/**
 * 「被锁定」的提示：把责任归属讲明白（是学校锁的），并给出可执行的下一步。
 *
 * 关键是那句「先停手」—— 锁定期间每一次重试都可能让计时重新开始。
 */
private fun lockedHint(result: LoginResult): String {
    val reason = result.message.ifBlank { "账号被锁定" }
    return buildString {
        appendLine("学校统一身份认证返回：$reason")
        appendLine()
        appendLine("这是学校侧的风控，不是本 App 的判断：同一账号连续输错密码会触发临时锁定。")
        appendLine()
        appendLine("现在该做的：")
        appendLine("1. 先停手，通常 15–30 分钟自动解除")
        appendLine("2. 用手机浏览器打开学校统一身份认证，确认账号到底能不能登")
        appendLine("3. 浏览器能登、只有这里不行，再回来反馈")
        appendLine()
        append("锁定期间重试无效，反而可能让计时重新开始。")
    }
}
