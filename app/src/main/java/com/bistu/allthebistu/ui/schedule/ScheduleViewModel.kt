package com.bistu.allthebistu.ui.schedule

import android.app.Application
import com.bistu.allthebistu.data.log.AppLog
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.bistu.allthebistu.data.LoadResult
import com.bistu.allthebistu.data.ExamArrangement
import com.bistu.allthebistu.data.ExamDump
import com.bistu.allthebistu.data.ExamArrangementParser
import com.bistu.allthebistu.data.ExamSnapshot
import com.bistu.allthebistu.data.ScheduleRepository
import com.bistu.allthebistu.data.Source
import com.bistu.allthebistu.data.Course
import com.bistu.allthebistu.data.patch.CourseClone
import com.bistu.allthebistu.data.patch.CoursePatchLogic
import com.bistu.allthebistu.data.patch.CoursePatches
import com.bistu.allthebistu.data.patch.CoursePatchStore
import com.bistu.allthebistu.data.patch.PatchScope
import com.bistu.allthebistu.data.auth.JwxtApi
import com.bistu.allthebistu.data.auth.TestAccount
import com.bistu.allthebistu.data.net.RetryPolicy
import com.bistu.allthebistu.data.privacy.UserDataCleaner
import com.bistu.allthebistu.ui.login.AuthHolder
import com.bistu.allthebistu.ui.login.AutoLoginResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.bistu.allthebistu.ui.theme.AppWallpaper

/**
 * 课表页的全部状态。
 *
 * 只放「跨重组需要活下来」的东西（数据、加载态、登录态），
 * 纯交互态（当前 Tab、是否展开设置页、Pager 页码）留在 Compose 里。
 */
data class ScheduleUiState(
    /** 课表数据 + 来源 + 时间戳；null 表示还没加载出结果 */
    val loadResult: LoadResult? = null,
    /** 首次加载中（整页转圈） */
    val isLoading: Boolean = true,
    /** 下拉刷新中（顶部指示器，不遮挡内容） */
    val isRefreshing: Boolean = false,
    /** 自动登录没成功的原因，展示在标题下方 */
    val autoLoginHint: String? = null,
    /** 是否展示底部登录引导条 */
    val showLoginPrompt: Boolean = false,
    /** 当前是否已登录（与 AuthHolder 同步） */
    val isLoggedIn: Boolean = false,
    /** 学业完成情况（要求学分/已修/已选），没拿到时为 null */
    val studyReport: com.bistu.allthebistu.data.StudyReport? = null,
    /** 学业报告是否正在刷新 */
    val reportLoading: Boolean = false,
    /**
     * 教务的考试安排（不是超星的）。
     *
     * 用户 2026-11-30 定的口径：**只有教务给的真实考试才叫「考试」**，
     * 超星那边叫考试的东西本质是任务型作业，仍走在超星那条线上。
     */
    val exams: List<com.bistu.allthebistu.data.ExamArrangement> = emptyList(),
    /** 考试安排是否正在拉取 */
    val examLoading: Boolean = false,
    /** 拉考试失败的原因；成功时清空 */
    val examError: String? = null,
    /** 考试数据的抓取时刻，界面显示「数据时间」用 */
    val examFetchedAt: Long = 0L,
    /**
     * 本机对课程的改动（备注 / 隐藏 / 编辑 / 复制）。
     *
     * [loadResult] 里的课程已经是套过这些改动之后的版本；这里再放一份原始集合，
     * 是因为详情页要判断「这门课现在有没有被改过」「本周备注是什么」。
     */
    val patches: CoursePatches = CoursePatches.EMPTY
)

/**
 * 课表 ViewModel。
 *
 * 从 MainActivity 里搬出来的那些状态与协程，现在都收在这里：
 *  - 自动登录 + 首次加载
 *  - 手动重新加载 / 下拉刷新（含最短展示时长）
 *  - 会话失效清理
 *  - 登录状态变化后的强制刷新
 *
 * Activity 只负责画界面和把点击事件转发过来。
 */
class ScheduleViewModel(app: Application) : AndroidViewModel(app) {

    private val repository = ScheduleRepository(app)

    /** 学业报告的本地缓存（文件 + JSON），退出登录时会被清掉 */
    private val reportStore = com.bistu.allthebistu.data.StudyReportStore(app)

    /** 考试安排的本地缓存（同上，退出登录清掉） */
    private val examStore = com.bistu.allthebistu.data.ExamArrangementStore(app)

    /**
     * 课程本地改动（备注 / 隐藏 / 编辑 / 复制）。
     *
     * 存在本机 JSON 里，不进教务系统；课表每次从网络或缓存拿到原始数据后，
     * 由 [CoursePatchLogic.applyPatches] 现场套一遍。
     */
    private val patchStore = CoursePatchStore(app)

    /** 教务系统给的**原始**结果（没套改动），改动变化时用它重算，避免叠加两次 */
    private var rawResult: LoadResult? = null

    private val _uiState = MutableStateFlow(ScheduleUiState())
    val uiState: StateFlow<ScheduleUiState> = _uiState.asStateFlow()

    /** 当前正在跑的加载任务；新的加载会取消旧的，避免两次结果互相覆盖 */
    private var loadJob: Job? = null
    private var reportJob: Job? = null
    private var examJob: Job? = null

    /** 上一次的登录状态，用于识别「刚登录成功」这个跳变 */
    private var lastKnownLoggedIn: Boolean? = null

    init {
        // 会话失效 → 清理持久化登录态（回调发生在 IO 线程，切回主线程再动 Compose 状态）
        repository.onSessionExpired = {
            viewModelScope.launch { handleSessionExpired() }
        }
        // 改动是另一条数据源：备注一保存就重算课表，不用等下一次同步
        viewModelScope.launch {
            patchStore.patches.collect { bundle -> publishPatches(bundle) }
        }
        bootstrap()
    }

    // ───────────────────────────────────────────────────────────
    // 启动：缓存秒开 → 恢复会话 → 后台静默刷新
    // ───────────────────────────────────────────────────────────
    private fun bootstrap() {
        viewModelScope.launch {
            // ① 先把上次同步的课表亮出来。
            // 这一步不碰网络：没网、教务系统宕机、机房断电，
            // 用户打开 App 也能立刻看到自己的课表，而不是转圈等待。
            val cached = repository.loadCached()
            if (cached != null) {
                publish(cached)
                _uiState.update {
                    it.copy(
                        // 有缓存时用顶部指示器表示「正在后台同步」，不再整页转圈
                        isLoading = false,
                        isRefreshing = true
                    )
                }
            }

            // 先显示上次抓到的学业报告（离线也能看）
            reportStore.load()?.let { cachedReport ->
                _uiState.update { it.copy(studyReport = cachedReport) }
            }

            // 考试安排同理：先把缓存亮出来，界面立刻有「还有几天」可看
            examStore.load()?.let { snapshot ->
                if (snapshot.items.isNotEmpty()) {
                    _uiState.update {
                        it.copy(exams = snapshot.items, examFetchedAt = snapshot.fetchedAt)
                    }
                }
            }

            // ② 恢复登录态
            val result = AuthHolder.autoLogin(getApplication())
            AppLog.d(TAG, "自动登录结果: $result")
            AuthHolder.auth?.let(repository::setAuth)
            lastKnownLoggedIn = AuthHolder.isLoggedIn

            when (result) {
                is AutoLoginResult.Success -> {
                    _uiState.update {
                        it.copy(
                            isLoggedIn = AuthHolder.isLoggedIn,
                            autoLoginHint = null,
                            // 没有缓存才整页 loading，有缓存就保持界面可见
                            isLoading = cached == null,
                            isRefreshing = cached != null
                        )
                    }
                    // 已登录 → 跳过缓存读，直接拉最新；失败会自动回退到刚显示的缓存
                    val loaded = loadWithRetry(forceRefresh = true)
                    // 这次同步可能刚用 TGC 换过新票（JwxtApi.ensureSession 会静默续期），
                    // 把新 Cookie 落盘，下次冷启动就不用再换一遍
                    if (loaded.source == Source.NETWORK) {
                        runCatching { AuthHolder.persist(getApplication()) }
                    }
                    publish(loaded)
                    _uiState.update { it.copy(isLoading = false, isRefreshing = false) }
                    refreshStudyReport()
                    // 考试安排一学期变不了几次，只在「刚登录/刚启动成功」时拉一次，
                    // 下拉刷新和打开页签另有触发（免得每次下拉都去打 4 次试探请求）
                    refreshExams()
                }

                is AutoLoginResult.NeedManual -> {
                    _uiState.update {
                        it.copy(
                            isLoggedIn = AuthHolder.isLoggedIn,
                            autoLoginHint = result.reason,
                            // 未登录 → 每次启动都提示一次（不记忆、不打扰已登录用户）
                            showLoginPrompt = true,
                            isLoading = cached == null,
                            isRefreshing = false
                        )
                    }
                    // 有缓存就先用缓存（说明是「会话过期」而不是「从没登录过」），
                    // 没有缓存才回落到示例数据
                    if (cached == null) {
                        val loaded = repository.loadSchedule()
                        publish(loaded)
                        _uiState.update { it.copy(isLoading = false) }
                    }
                }
            }
        }
    }

    // ───────────────────────────────────────────────────────────
    // 对外操作
    // ───────────────────────────────────────────────────────────

    /**
     * 加载课表，失败时补一次重试。
     *
     * 网络层（[JwxtApi]）已经按请求重试过抖动类失败；这一层管的是另一件事：
     * 「整次加载快速失败」往往是环境刚变化 —— 刚从 4G 切回校园 Wi-Fi、
     * 刚解锁、上网认证刚跳完。这种失败隔一两秒再来一次通常就好了，
     * 而直接弹「同步失败」会让用户以为得手动处理。
     *
     * 只补「快速失败」：慢失败说明网络真的不通，再等一轮只是把
     * 转圈时间翻倍（见 [RetryPolicy.shouldRetryUi]）。
     */
    private suspend fun loadWithRetry(forceRefresh: Boolean): LoadResult {
        val startedAt = System.currentTimeMillis()
        val first = repository.loadSchedule(forceRefresh = forceRefresh).asTestSession()
        val error = first.error ?: return first
        val elapsed = System.currentTimeMillis() - startedAt
        if (!RetryPolicy.shouldRetryUi(error, elapsed)) return first

        AppLog.d(
            TAG,
            "加载失败（${error.javaClass.simpleName}: ${error.message}，耗时 ${elapsed}ms），" +
                    "${UI_RETRY_DELAY_MS}ms 后自动重试一次"
        )
        delay(UI_RETRY_DELAY_MS)
        return repository.loadSchedule(forceRefresh = forceRefresh).asTestSession()
    }

    /**
     * 测试会话下把「示例数据」标成「已同步」。
     *
     * 测试账号没有真实会话，仓库拿不到网络课表，只能回落到 assets 示例；
     * 但界面上「示例数据 · 橙色」会让人以为没连上服务器。这里只改 [LoadResult] 的来源标签，
     * 不动课程内容，也不写入 Room。
     */
    private fun LoadResult.asTestSession(): LoadResult =
        if (AuthHolder.isTestSession && source == Source.ASSETS) {
            copy(source = Source.NETWORK, timestamp = System.currentTimeMillis(), error = null)
        } else {
            this
        }

    /**
     * 重新加载。
     *
     * @param forceRefresh true 时先清缓存再拉，用于「刚登录」「退出登录」这类数据源已变的场景
     */
    fun reload(forceRefresh: Boolean = false) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            AuthHolder.auth?.let(repository::setAuth)
            // 注意：这里**不再**先 clearCache 再拉。
            // 之前「登录后强制刷新」会先清空缓存，一旦这次网络请求失败，
            // 用户就从「有真实课表」直接掉到「示例数据」，看起来像数据丢了。
            // forceRefresh 的语义是「跳过缓存读」，而不是「删掉缓存」，
            // 拉取成功时 saveSchedule 会整学期覆盖，用不着提前清。
            val loaded = loadWithRetry(forceRefresh = forceRefresh)
            publish(loaded)
            _uiState.update { it.copy(isLoading = false) }
        }
    }

    /**
     * 下拉刷新：保留当前内容，只在顶部显示指示器。
     */
    fun refresh() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true) }
            val startedAt = System.currentTimeMillis()
            try {
                AuthHolder.auth?.let(repository::setAuth)
                // 下拉 = 强制从网络拉最新
                val loaded = loadWithRetry(forceRefresh = true)
                publish(loaded)
                refreshStudyReport()
            } finally {
                // 本地数据（如未登录读 assets）几毫秒就返回，
                // 指示器会一闪而过看不到动画。补足最短显示时长，
                // 让「出现 → 转一圈 → 回缩」完整播完。
                val remaining = MIN_REFRESH_MS - (System.currentTimeMillis() - startedAt)
                if (remaining > 0) delay(remaining)
                _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    /**
     * 登录状态变化（由界面观察到 AuthHolder 变化后转发进来）。
     *
     * 只在「未登录 → 已登录」这个跳变时强制刷新，避免每次重组都重复请求。
     */
    fun onAuthChanged(loggedIn: Boolean) {
        val previous = lastKnownLoggedIn
        lastKnownLoggedIn = loggedIn

        _uiState.update {
            it.copy(
                isLoggedIn = loggedIn,
                showLoginPrompt = if (loggedIn) false else it.showLoginPrompt
            )
        }

        if (previous == false && loggedIn) {
            _uiState.update { it.copy(autoLoginHint = null) }
            reload(forceRefresh = true)
        }
    }

    /**
     * 退出登录：清掉本机所有个人信息，回落到示例数据。
     *
     * 清除范围见 [UserDataCleaner]：登录凭据（Cookie / 记住的学号）、
     * 课表缓存（含学期信息里的姓名学号专业）、应用临时文件，
     * 以及各业务模块注册进来的扩展数据（后续的校园卡、学籍等）。
     *
     * 注意第一步先断内存里的登录态：即使后面的磁盘清理出问题，
     * 也不会出现「界面还显示登录中」的状态。
     */
    fun logout() {
        loadJob?.cancel()
        reportJob?.cancel()
        examJob?.cancel()
        viewModelScope.launch {
            AuthHolder.clear(getApplication())
            repository.clearAuth()
            lastKnownLoggedIn = false
            _uiState.update {
                it.copy(
                    isLoggedIn = false,
                    autoLoginHint = null,
                    showLoginPrompt = false,
                    isLoading = true
                )
            }

            val cleared = UserDataCleaner(getApplication()).wipeAll()
            // 清除器已经把磁盘上的改动删了，这里把内存态也归零，
            // 否则界面还拿着一份「上一个人的备注」继续渲染
            patchStore.clear()
            // 壁纸文件刚被清掉，同步内存里的那份状态，否则界面还铺着已删的图
            AppWallpaper.refresh(getApplication())
            AppLog.d(TAG, "退出登录已清除: ${cleared.joinToString("、")}")

            val loaded = repository.loadSchedule()
            publish(loaded)
            _uiState.update {
                it.copy(
                    isLoading = false,
                    studyReport = null,
                    // 考试时间地点也是个人数据，磁盘由 UserDataCleaner 清，内存这里也归零
                    exams = emptyList(),
                    examError = null,
                    examLoading = false,
                    examFetchedAt = 0L
                )
            }
        }
    }

    /**
     * 拉取学业完成情况（要求学分 / 已修 / 已选）。
     *
     * 失败只记日志，不弹错误——学业数据属于「锦上添花」，
     * 挂了不该影响课表本身的使用。
     */
    fun refreshStudyReport() {
        // 测试账号：本地随机一份报告，不走网络
        if (AuthHolder.isTestSession) {
            val report = TestAccount.studyReport()
            reportStore.save(report)
            _uiState.update { it.copy(studyReport = report, reportLoading = false) }
            return
        }
        val auth = AuthHolder.auth ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(reportLoading = true) }
            runCatching { JwxtApi(auth).fetchStudyReport() }
                .onSuccess { report ->
                    reportStore.save(report)
                    _uiState.update { it.copy(studyReport = report, reportLoading = false) }
                    AppLog.d(TAG, "学业报告: 已修 ${report.creditsEarned}/${report.creditsRequired}，" +
                            "已选 ${report.creditsSelection}")
                }
                .onFailure { e ->
                    AppLog.w(TAG, "学业报告获取失败: ${e.message}")
                    _uiState.update { it.copy(reportLoading = false) }
                }
        }
    }

    /**
     * 拉教务的「我的考试安排」。
     *
     * 三件事要记住：
     *  1. **失败不清旧数据**。接口没调通就继续显示上次那份缓存，
     *     总比让用户看着「没有考试」然后考试当天跑错教室强。
     *  2. **拉不到原文就转储**。这个接口是 2026-11-30 首次接的，参数和字段都没验证过，
     *     所以「解析失败 / 查到 0 条」都把原始报文写进 `files/ExamDumps/`，
     *     等真人登录跑一次，照着真报文改解析器就行。
     *  3. 只做「看」不做「提醒」——用户明确说了考试不用闹钟，页签里看到倒计时就够。
     */
    fun refreshExams() {
        if (_uiState.value.examLoading) return

        if (AuthHolder.isTestSession) {
            applyTestExams()
            return
        }

        val auth = AuthHolder.auth
        if (auth == null) {
            _uiState.update { it.copy(examError = "还没登录教务，考试安排要用教务账号才看得到") }
            return
        }

        examJob?.cancel()
        examJob = viewModelScope.launch {
            _uiState.update { it.copy(examLoading = true, examError = null) }
            val api = JwxtApi(auth)
            val termCode = resolveTermCode(api)
            runCatching { api.fetchExamArrangementRaw(termCode, examStore.lastRoute()) }
                .onSuccess { raw ->
                    if (AuthHolder.auth === auth) applyExamRaw(raw)
                }
                .onFailure { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    _uiState.update {
                        it.copy(examLoading = false, examError = e.message ?: "考试安排没拉下来")
                    }
                }
        }
    }

    /** 测试账号：本地造几场，把界面点亮（不触网） */
    private fun applyTestExams() {
        val fake = TestAccount.examArrangements()
        val now = System.currentTimeMillis()
        examStore.save(ExamSnapshot(now, fake))
        _uiState.update {
            it.copy(exams = fake, examLoading = false, examError = null, examFetchedAt = now)
        }
    }

    /**
     * 学期代码优先从课表结果里拿，拿不到才去问一次接口。
     *
     * 课表刚同步完 `loadResult.data.termCode` 就在手上，再调 `getCurrentTerm()`
     * 等于白多一个 POST（三个表单参数、一两百毫秒）。
     */
    private suspend fun resolveTermCode(api: JwxtApi): String {
        _uiState.value.loadResult?.data?.termCode?.takeIf { it.isNotBlank() }?.let { return it }
        return runCatching { api.getCurrentTerm().first }
            .onFailure { AppLog.w(TAG, "取当前学期失败（考试接口仍会试无参调用）: ${it.message}") }
            .getOrDefault("")
    }

    /** 一次接口返回 → 界面状态：调用方式、原始报文、缓存三件事都收口在这 */
    private fun applyExamRaw(raw: JwxtApi.ExamRaw) {
        AppLog.d(TAG, "考试安排 ${JwxtApi.API_EXAM}：${raw.call}；尝试 ${raw.attempts.joinToString(" | ")}")

        if (raw.call == "none") {
            if (raw.body.isNotBlank()) ExamDump.save(getApplication(), "nobody", raw.body)
            _uiState.update {
                it.copy(
                    examLoading = false,
                    examError = "考试接口四种调法都没返回数据（${raw.attempts.joinToString("；")}）"
                )
            }
            return
        }

        // 记住这次成功的那一路，下次刷新只发一个请求
        examStore.saveRoute(raw.call)

        runCatching { ExamArrangementParser.parseDetailed(raw.body) }.fold(
            onSuccess = { outcome -> applyExamOutcome(outcome, raw.body) },
            onFailure = { e ->
                ExamDump.save(getApplication(), "parse_fail", raw.body)
                AppLog.w(TAG, "考试数据解析失败 (${JwxtApi.API_EXAM})：${e.javaClass.simpleName}")
                _uiState.update {
                    it.copy(
                        examLoading = false,
                        examError = "考试数据解析失败，请稍后重试"
                    )
                }
            }
        )
    }

    /** 区分缺少列表、全行脏数据、合法空数组与正常结果，避免异常报文误覆盖旧缓存 */
    private fun applyExamOutcome(outcome: ExamArrangementParser.ParseOutcome, rawBody: String) {
        val now = System.currentTimeMillis()
        when (outcome) {
            is ExamArrangementParser.ParseOutcome.MissingRows -> {
                ExamDump.save(getApplication(), "missing_rows", rawBody)
                AppLog.w(TAG, "考试响应缺少列表字段 (${JwxtApi.API_EXAM})")
                _uiState.update {
                    it.copy(
                        examLoading = false,
                        examError = "考试响应缺少列表字段"
                    )
                }
            }
            is ExamArrangementParser.ParseOutcome.AllRowsInvalid -> {
                ExamDump.save(getApplication(), "dirty_rows", rawBody)
                AppLog.w(TAG, "考试响应字段无法识别 (${JwxtApi.API_EXAM})：${outcome.rawRowCount} 行")
                _uiState.update {
                    it.copy(
                        examLoading = false,
                        examError = "返回了 ${outcome.rawRowCount} 行但字段无法识别"
                    )
                }
            }
            is ExamArrangementParser.ParseOutcome.ValidEmpty -> {
                ExamDump.save(getApplication(), "empty", rawBody)
                examStore.save(ExamSnapshot(now, emptyList()))
                _uiState.update {
                    it.copy(
                        exams = emptyList(),
                        examLoading = false,
                        examFetchedAt = now,
                        examError = null
                    )
                }
                AppLog.d(TAG, "考试安排: 本学期暂无考试（已落盘空快照）")
            }
            is ExamArrangementParser.ParseOutcome.Success -> {
                val items = outcome.items
                examStore.save(ExamSnapshot(now, items))
                _uiState.update {
                    it.copy(exams = items, examLoading = false, examError = null, examFetchedAt = now)
                }
                AppLog.d(TAG, "考试安排: ${items.size} 场，最近 ${items.firstOrNull()?.courseName}")
            }
        }
    }

    /** 用户关掉底部登录引导条，或已经点了「去登录」 */
    fun dismissLoginPrompt() {
        _uiState.update { it.copy(showLoginPrompt = false) }
    }

    // ───────────────────────────────────────────────────────────
    // 课程改动：备注 / 删除 / 编辑 / 复制
    //
    // 全部只写本机（教务系统那边动不了），写完立刻重算课表：
    // patch 一变，[publishPatches] 就用原始数据重算，网格与详情页同步刷新。
    // ───────────────────────────────────────────────────────────

    /** 保存备注。[scope] 取 [PatchScope.WEEK] / [PatchScope.ALL]，[week] 只在按周时有效 */
    fun saveNote(course: Course, scope: Int, week: Int, text: String) {
        val key = CoursePatchLogic.keyOf(course)
        viewModelScope.launch {
            patchStore.update { CoursePatchLogic.withNote(it, key, scope, week, text) }
        }
    }

    /** 删除：从课表上隐藏（整门或某一周），原始数据不动，随时可以撤销 */
    fun hideCourse(course: Course, scope: Int, week: Int) {
        if (course.isClone && scope == PatchScope.ALL) {
            // 克隆体本来就是本机造出来的，直接删记录，不用留「隐藏」标记
            removeClone(course)
            return
        }
        val key = CoursePatchLogic.keyOf(course)
        viewModelScope.launch {
            patchStore.update { CoursePatchLogic.withHidden(it, key, scope, week, true) }
        }
    }

    /** 撤销隐藏（详情页的「恢复」） */
    fun restoreCourse(course: Course, scope: Int, week: Int) {
        val key = CoursePatchLogic.keyOf(course)
        viewModelScope.launch {
            patchStore.update { CoursePatchLogic.withHidden(it, key, scope, week, false) }
        }
    }

    /**
     * 编辑时间、教室、教师。
     *
     * [room] / [teacher] 传空串表示「清空」——与传 null（沿用原值）区分，
     * 否则用户把教室删掉之后永远改不回来。
     */
    fun editCourse(
        course: Course,
        dayOfWeek: Int,
        beginSection: Int,
        endSection: Int,
        room: String,
        teacher: String
    ) {
        val key = CoursePatchLogic.keyOf(course)
        viewModelScope.launch {
            patchStore.update {
                CoursePatchLogic.withEdit(
                    bundle = it,
                    key = key,
                    dayOfWeek = dayOfWeek,
                    beginSection = beginSection,
                    endSection = endSection,
                    room = room.trim(),
                    teacher = teacher.trim()
                )
            }
        }
    }

    /** 复制到别的时段（周次沿用它自己那份） */
    fun cloneCourse(course: Course, dayOfWeek: Int, beginSection: Int) {
        val endSection = beginSection + course.sectionCount - 1
        val id = java.util.UUID.randomUUID().toString().replace("-", "").take(10)
        val clone = CoursePatchLogic.cloneOf(course, id, dayOfWeek, beginSection, endSection)
        val note = patchStore.current.patchOf(CoursePatchLogic.keyOf(course))?.note.orEmpty()
        viewModelScope.launch {
            patchStore.update { CoursePatchLogic.withClone(it, clone, note) }
        }
    }

    /** 删掉一条克隆课程 */
    fun removeClone(course: Course) {
        val key = CoursePatchLogic.keyOf(course)
        viewModelScope.launch {
            patchStore.update { CoursePatchLogic.withoutClone(it, key) }
        }
    }

    /** 撤销这门课的全部本地改动（详情页的「恢复原样」） */
    fun resetCourse(course: Course) {
        val key = CoursePatchLogic.keyOf(course)
        viewModelScope.launch {
            patchStore.update { CoursePatchLogic.withoutPatch(it, key) }
        }
    }

    // ───────────────────────────────────────────────────────────
    // 内部
    // ───────────────────────────────────────────────────────────

    /**
     * 发布课表：记住原始数据，界面只看到套过改动的结果。
     *
     * 记住原始的这份很重要：改动一变就要重算，如果拿已经套过补丁的数据再套一次，
     * 「本周隐藏」会被反复摘周次、编辑过的课程 key 也会漂移。
     */
    private fun publish(result: LoadResult?) {
        rawResult = result
        _uiState.update { state ->
            state.copy(
                loadResult = result?.let { raw -> raw.patchedWith(patchStore.current) }
            )
        }
    }

    /** 改动集合变了：重算课表 + 把新集合推给界面 */
    private fun publishPatches(bundle: CoursePatches) {
        _uiState.update { state ->
            state.copy(
                patches = bundle,
                loadResult = rawResult?.let { raw -> raw.patchedWith(bundle) }
            )
        }
    }

    /** 给结果套上本地改动；没有数据（未登录/加载失败）时原样返回 */
    private fun LoadResult.patchedWith(bundle: CoursePatches): LoadResult {
        val raw = data ?: return this
        return copy(data = CoursePatchLogic.applyPatches(raw, bundle))
    }
    private suspend fun handleSessionExpired() {
        loadJob?.cancel()
        reportJob?.cancel()
        examJob?.cancel()
        // ① 先断内存登录态：后面清理磁盘即使出问题，界面也不会停留在「已登录」
        AuthHolder.clear(getApplication())
        repository.clearAuth()
        lastKnownLoggedIn = false

        // ② 个人信息必须和登录态一起清。
        //    以前这里只清了 Cookie，头像 / 昵称 / 学业报告 / 课表缓存全留在磁盘上，
        //    于是界面变成「已经退出登录，头像还是本人的照片」——看起来像没退干净。
        //    手动点「退出登录」走 UserDataCleaner 是干净的，自动过期这条路径漏了。
        //    ⚠️ 但**课表缓存要留**：自动过期不是用户主动退出，账号还是他本人的。
        //    清掉的话，重登之前连自己哪天有课都看不到 —— 和「断网也显示缓存」的约定正好相反。
        runCatching { UserDataCleaner(getApplication()).wipeAll(keepSchedule = true) }
            .onSuccess { AppLog.d(TAG, "会话过期：已清理 ${it.joinToString("、")}（保留课表）") }
            .onFailure { AppLog.w(TAG, "会话过期：清理个人数据失败 ${it.message}") }

        // ③ 把课表缓存原样亮出来，再告诉用户「为什么掉线」——
        //    而不是静默变成一张空课表
        val cached = runCatching { repository.loadCached() }.getOrNull()
        publish(cached)
        _uiState.update {
            it.copy(
                isLoggedIn = false,
                studyReport = null,
                reportLoading = false,
                exams = emptyList(),
                examError = null,
                examLoading = false,
                examFetchedAt = 0L,
                autoLoginHint = if (cached?.data != null) {
                    "登录已过期，当前显示的是上次同步的课表"
                } else {
                    "登录已过期，请重新登录"
                },
                showLoginPrompt = true,
                isLoading = false,
                isRefreshing = false
            )
        }
    }

    companion object {
        private const val TAG = "ScheduleViewModel"

        /**
         * 下拉刷新指示器的最短显示时长（毫秒）。
         *
         * 800ms 是 Material Design 建议的「既能感知到、又不觉得卡」的时长。
         */
        private const val MIN_REFRESH_MS = 800L

        /** 整次加载失败后自动重试前的等待（毫秒） */
        private const val UI_RETRY_DELAY_MS = 2_000L
    }
}
