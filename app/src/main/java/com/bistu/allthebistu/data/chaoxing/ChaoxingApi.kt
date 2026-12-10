package com.bistu.allthebistu.data.chaoxing

import com.bistu.allthebistu.data.log.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import java.util.concurrent.TimeUnit
import kotlin.math.max

/**
 * 超星学习通接口客户端（**非官方**，靠网页端行为逆向）。
 *
 * 三条铁律，改代码前先读：
 *  1. **限速**：平台有风控，请求密了会弹验证码甚至临时限制。
 *     这里单请求间隔 [REQUEST_GAP_MS]，逐门课串行，不并发。
 *  2. **双站兜底**：新版课挂 `mooc2-ans.chaoxing.com`，老版在 `mooc1.chaoxing.com`，
 *     路径还不一样。任何一步失败都要换站再试，否则会"某门课明明有作业却抓不到"。
 *  3. **解析容错**：解析逻辑全在 [ChaoxingParsers]（纯函数、有单测），
 *     这里只负责"取字节 + 兜底重试 + 汇总失败"，一门课挂了不影响别的课。
 */
class ChaoxingApi(
    private val session: ChaoxingSession,
    private val log: (String) -> Unit = { AppLog.d(TAG, it) },
    /**
     * 把解析不动的页面原文存下来（第一次遇到就存，不刷屏）。
     *
     * 只为「考试」这条未验证的链路服务：接口结构还没实测过，
     * 出问题时直接从 files/ChaoxingDumps 里捞一份来看，比让用户抓包快得多。
     */
    private val dumpHtml: ((name: String, html: String) -> Unit)? = null
) {

    /** 本次进程只转储一份考试页，避免 22 门课存 22 个文件 */
    private val examDumped = java.util.concurrent.atomic.AtomicBoolean(false)

    @Volatile
    private var lastSessionFingerprint: String = ""

    private fun ensureSessionIsolation() {
        val current = session.sessionFingerprint()
        if (current != lastSessionFingerprint) {
            runtimeCookies.clear()
            examDumped.set(false)
            lastSessionFingerprint = current
        }
    }

    /**
     * Cookie 罐子——**这个不能省**。
     *
     * `visit/stucoursemiddle` 不是直接给 HTML，而是 302 到 `mooc2-ans.chaoxing.com`，
     * 真正的 `workEnc` 在**跳转之后**那个页面上。如果只在请求头里手工塞 Cookie，
     * 跨域跳转后 OkHttp 不会带任何 Cookie，跳过去的页面就是未登录态（200 但没有令牌），
     * 表现成「每门课都拿不到 workEnc」，非常像「这门课没有作业」。
     *
     * 读取顺序：磁盘里按域名存的 Cookie 串 → 本次同步过程中服务端 Set-Cookie 的增量。
     */
    private val runtimeCookies = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.ConcurrentHashMap<String, String>>()

    private val cookieJar = object : CookieJar {
        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            ensureSessionIsolation()
            val host = url.host
            val merged = LinkedHashMap<String, String>()
            parseCookieHeader(session.cookieHeaderFor(host), merged)
            runtimeCookies[host]?.let { merged.putAll(it) }
            return merged.mapNotNull { (name, value) ->
                // 超星的 Cookie 值里有 %2F、base64 里的 / 和 =，交给 OkHttp 校验会抛异常，逐条兜住
                runCatching {
                    Cookie.Builder().name(name).value(value).hostOnlyDomain(host).path("/").build()
                }.getOrNull()
            }
        }

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            if (cookies.isEmpty()) return
            ensureSessionIsolation()
            val slot = runtimeCookies.computeIfAbsent(url.host) { java.util.concurrent.ConcurrentHashMap() }
            cookies.forEach { slot[it.name] = it.value }
        }
    }

    private fun parseCookieHeader(header: String, into: MutableMap<String, String>) {
        header.split(';').forEach { part ->
            val name = part.substringBefore('=', "").trim()
            val value = part.substringAfter('=', "").trim()
            if (name.isNotEmpty() && value.isNotEmpty()) into[name] = value
        }
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .cookieJar(cookieJar)
        .build()

    /** 单次同步的诊断日志（线程安全） */
    private val trace = java.util.Collections.synchronizedList(mutableListOf<String>())

    private fun note(line: String) {
        trace.add(line)
        log(line)
    }

    /**
     * 取当前日志快照。
     *
     * `Collections.synchronizedList` 只保证单次操作安全，`toList()` 是**遍历**，
     * 必须自己持锁，否则并发 `note()` 时可能抛 ConcurrentModificationException。
     */
    private fun traceSnapshot(): List<String> = synchronized(trace) { trace.toList() }

    // ────────────────────────────── 课程 ──────────────────────────────

    suspend fun fetchCourses(): List<ChaoxingCourse> = withContext(Dispatchers.IO) {
        val fromChannel = runCatching { fetchCoursesFromChannel() }
            .onFailure {
                if (it is CancellationException) throw it
                note("频道接口失败：${it.message}")
            }
            .getOrDefault(emptyList())

        delay(REQUEST_GAP_MS)
        val fromHtml = runCatching { fetchCoursesFromHtml() }
            .onFailure {
                if (it is CancellationException) throw it
                note("课程页接口失败：${it.message}")
            }
            .getOrDefault(emptyList())

        val merged = (fromChannel + fromHtml).distinctBy { it.courseId to it.classId }
        note("课程：频道 ${fromChannel.size} 门，课程页 ${fromHtml.size} 门，去重后 ${merged.size} 门")
        merged
    }

    private suspend fun fetchCoursesFromChannel(): List<ChaoxingCourse> {
        val body = get("$MOOC1_API/mycourse/backclazzdata?view=json&rss=1") ?: return emptyList()
        val list = ChaoxingParsers.parseCoursesFromChannel(body)
        if (list.isEmpty()) note("频道接口返回空（多半是登录态失效）")
        return list
    }

    private suspend fun fetchCoursesFromHtml(): List<ChaoxingCourse> {
        val body = postForm(
            "$MOOC1/visit/courselistdata",
            listOf(
                "courseType" to "1",
                "courseFolderId" to "0",
                "baseEducation" to "0",
                "superstarClass" to "0"
            )
        ) ?: return emptyList()
        return ChaoxingParsers.parseCoursesFromHtml(body)
    }

    // ────────────────────────────── 作业 ──────────────────────────────

    /**
     * 抓一门课的全部作业（含翻页）。
     *
     * 抛异常表示这门课整体失败，由 [syncAll] 包成 [CourseSyncResult.error]。
     */
    suspend fun fetchWorks(course: ChaoxingCourse): List<ChaoxingWork> = withContext(Dispatchers.IO) {
        val tokens = fetchTokens(course)
            ?: throw IllegalStateException("拿不到作业令牌 workEnc（课程中间页里没解析出来）")

        val works = mutableListOf<ChaoxingWork>()
        var page = 1
        var totalPages = 1
        while (page <= totalPages && page <= MAX_PAGES) {
            if (page > 1) delay(REQUEST_GAP_MS)
            val parsed = fetchWorkPage(course, tokens, page)
                ?: throw IllegalStateException("第 $page 页请求失败（两个站点都试过了）")
            works += parsed.first
            totalPages = max(totalPages, parsed.second)
            page++
        }
        note("作业：${course.name} 共 ${works.size} 条（$totalPages 页）")
        works
    }

    private data class Tokens(val enc: String, val stuenc: String)

    /** 先 mooc1、再 mooc2-ans——新版课只在后者上有数据 */
    private suspend fun fetchTokens(course: ChaoxingCourse): Tokens? {
        for (base in listOf(MOOC1, MOOC2_ANS)) {
            val url = "$base/visit/stucoursemiddle?courseid=${course.courseId}" +
                "&clazzid=${course.classId}&vc=1&cpi=${course.cpi}&ismooc2=1&v=2"
            val html = get(url) ?: continue
            ChaoxingParsers.parseTokens(html)?.let { (enc, stuenc) -> return Tokens(enc, stuenc) }
            note("令牌页打开了但没解析出 workEnc（${base.substringAfter("//")}，${html.length} 字节）")
        }
        return null
    }

    /** @return (这一页的作业, 总页数) */
    private suspend fun fetchWorkPage(
        course: ChaoxingCourse,
        tokens: Tokens,
        page: Int
    ): Pair<List<ChaoxingWork>, Int>? {
        val now = System.currentTimeMillis()
        // 三个候选地址（2026-11 实测）：作业入口在页面里写的是 `mooc1.chaoxing.com/mooc2/work/list`
        // （不带 mooc-ans），新版课挂在 mooc-ans 下；mooc2-ans 站点只认不带 mooc-ans 的路径。
        for (path in listOf(
            "$MOOC1/mooc-ans/mooc2/work/list",
            "$MOOC1/mooc2/work/list",
            "$MOOC2_ANS/mooc2/work/list"
        )) {
            // stuenc 不是必需项，本地课程页里就没有这个字段；空串时别拼进 URL（拼了会 403/无权限）
            val stu = if (tokens.stuenc.isBlank()) "" else "&stuenc=${tokens.stuenc}"
            val url = "$path?courseId=${course.courseId}&classId=${course.classId}&cpi=${course.cpi}" +
                "&ut=s&enc=${tokens.enc}&t=$now$stu" +
                "&isdisplaytable=2&pageNum=$page"
            val html = get(url) ?: continue
            val doc = runCatching { Jsoup.parse(html) }.getOrNull() ?: continue
            val items = ChaoxingParsers.parseWorks(doc, course.name, now)
            // 「暂无作业」是正常结果：直接当空的作业列表返回，不换站、也不算失败
            if (page == 1 && items.isEmpty() && ChaoxingParsers.isEmptyWorkList(doc)) {
                return emptyList<ChaoxingWork>() to 1
            }
            // 第一页就 0 条 → 换站重试
            if (items.isEmpty() && page == 1) continue
            return items to ChaoxingParsers.parseTotalPages(doc)
        }
        return null
    }

    // ────────────────────────────── 通知 ──────────────────────────────

    /**
     * 学习通信箱（超星「通知中心」）的通知列表。
     *
     * 没有单独的「未读数」接口，只能翻列表自己数：按时间倒序，未读通常聚在最新几页，
     * 所以翻到某页一条未读都没有就停，最多 [MAX_NOTICE_PAGES] 页，别把限速额度耗在这上面。
     *
     * @return 条目列表；第一页就拿不到返回 null（界面显示「—」），**不抛异常**——
     *         通知拉失败不该把整次同步判成失败。只拿到部分页时仍返回已有条目，
     *         完整性由 [fetchNoticeResult] 单独标记，**不要用这个入口判断是否完整**。
     */
    suspend fun fetchNotices(): List<NoticeItem>? = fetchNoticeResult()?.items

    /**
     * 带完整性标记的抓取，供 [syncAll] 决定能否覆盖上次缓存。
     *
     * 部分成功 ≠ 成功：第一页拿到了、第二页挂了，列表仍可展示，
     * 但这份结果不是完整快照，不能直接冲掉上次更完整的缓存。
     */
    private suspend fun fetchNoticeResult(): NoticeFetch? = withContext(Dispatchers.IO) {
        val all = ArrayList<NoticeItem>()
        var unread = 0
        var cursor = ""
        var complete = true
        for (page in 0 until MAX_NOTICE_PAGES) {
            if (page > 0) delay(REQUEST_GAP_MS)
            val body = getNoticePage(cursor)
            if (body == null) {
                // 第一页就失败 → 整体算没拿到；后续页失败 → 用已经拿到的，但标记不完整
                if (page == 0) return@withContext null
                complete = false
                break
            }
            val parsed = ChaoxingParsers.parseNoticePage(body)
            if (parsed == null) {
                if (page == 0) return@withContext null
                complete = false
                break
            }
            all.addAll(parsed.items)
            unread += parsed.unread
            // 空页 / 没有未读 / 游标没往前走 —— 没有下一页可翻，属于正常结束。
            // 注意：这本来是「数未读数」的提前退出条件；现在要列表了，
            // 遇到一整页已读就停会把更早的通知藏掉。但代价是多翻两页、多两秒，
            // 而未读通常都在最新几页 —— 列表页够用了，保持原策略
            if (parsed.count == 0 || parsed.unread == 0) break
            if (parsed.lastGetId.isBlank() || parsed.lastGetId == cursor) break
            cursor = parsed.lastGetId
        }
        note(
            "通知：未读 $unread 条 / 共翻 ${all.size} 条" +
                if (complete) "" else "（后续页失败，结果不完整）"
        )
        NoticeFetch(all, unread, complete)
    }

    /** [fetchNoticeResult] 的结果：条目 + 未读数 + 是否完整翻完 */
    private data class NoticeFetch(
        val items: List<NoticeItem>,
        val unread: Int,
        val complete: Boolean
    )

    /** 通知列表的一页 JSON；GET 接口不认就换 PC 站的 POST 表单 */
    private suspend fun getNoticePage(cursor: String): String? {
        val url = "$NOTICE/apis/other/getNoticeList".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("type", "2")
            .addQueryParameter("crossOrigin", "true")
            .addQueryParameter("pageSize", NOTICE_PAGE_SIZE.toString())
            .apply { if (cursor.isNotBlank()) addQueryParameter("lastGetId", cursor) }
            .build()
            .toString()
        get(url)?.let { if (it.trimStart().startsWith("{")) return it }

        val body = postForm(
            "$NOTICE/pc/notice/getNoticeList",
            listOf(
                "type" to "2",
                "notice_type" to "0",
                "lastValue" to cursor,
                "sort" to "0",
                "pageSize" to NOTICE_PAGE_SIZE.toString()
            )
        )
        if (body != null && body.trimStart().startsWith("{")) return body
        note("通知列表没拿到 JSON（${if (cursor.isBlank()) "第一页" else "游标 $cursor"}）")
        return null
    }

    // ────────────────────────────── 考试 ──────────────────────────────

    /**
     * 逐门课拉考试列表。
     *
     * **为什么单独一趟、不并进 [syncAll]**：每门课多一个请求，22 门就是 +10 秒，
     * 而考试列表一周看一次都嫌多。点「考试」页签时才拉，拉完并进同一份报告缓存。
     *
     * 失败不抛异常：某门课拿不到就跳过，最后只报「几门课失败」。
     */
    suspend fun fetchExamsFor(
        courses: List<ChaoxingCourse>,
        progress: (String) -> Unit = {}
    ): List<ChaoxingExam> = withContext(Dispatchers.IO) {
        val out = mutableListOf<ChaoxingExam>()
        var failed = 0
        courses.forEachIndexed { index, course ->
            progress("正在查考试 ${index + 1}/${courses.size}：${course.name}")
            delay(REQUEST_GAP_MS)
            runCatching { fetchExams(course) }.fold(
                onSuccess = { list ->
                    out += list
                    if (list.isNotEmpty()) note("考试：${course.name} ${list.size} 场")
                },
                onFailure = {
                    if (it is CancellationException) throw it
                    failed++
                    note("✗ 考试 ${course.name}：${it.message}")
                }
            )
        }
        note("考试：共 ${out.size} 场，$failed 门课失败")
        out
    }

    /**
     * 一门课的考试列表。
     *
     * 候选地址按「先 API 站、再老站、最后 mooc2 路径」的顺序试；
     * 第一个能解析出条目（或是明确的「暂无考试」页）就返回。
     */
    private suspend fun fetchExams(course: ChaoxingCourse): List<ChaoxingExam> {
        val now = System.currentTimeMillis()
        for (path in EXAM_PATHS) {
            val url = "$path?courseId=${course.courseId}&classId=${course.classId}" +
                "&cpi=${course.cpi}&ut=s&t=$now"
            val body = get(url) ?: continue
            if (body.trimStart().startsWith("{")) {
                note("考试：${path.substringAfter("chaoxing.com")} 返回 JSON（暂不解析）")
                continue
            }
            val doc = runCatching { Jsoup.parse(body) }.getOrNull() ?: continue
            val items = ChaoxingParsers.parseExams(doc, course.name, now)
            val emptyPage = ChaoxingParsers.isEmptyExamList(doc)
            if (items.isEmpty() && !emptyPage) {
                // 结构不认识的页面：存一份原文，等下次联调时直接看，不用再跑一遍抓包
                if (dumpHtml != null && examDumped.compareAndSet(false, true)) {
                    dumpHtml.invoke("exam_${course.courseId}", body)
                }
                note("考试：${path.substringAfter("chaoxing.com")} 没解析出条目（${body.length} 字节）")
                continue
            }
            return items
        }
        throw IllegalStateException("考试候选接口均未返回可识别页面")
    }

    // ────────────────────────────── 同步入口 ──────────────────────────────

    /**
     * 全量同步：课程 → 逐门课抓作业。
     *
     * 一门课失败只影响它自己；整体失败（未登录/Cookie 过期）才写 [SyncReport.fatal]。
     */
    suspend fun syncAll(progress: (String) -> Unit = {}): SyncReport {
        ensureSessionIsolation()
        trace.clear()
        val started = System.currentTimeMillis()

        if (!session.loggedIn.value) {
            return SyncReport(started, System.currentTimeMillis(), fatal = "还没登录超星")
        }

        val courses = runCatching { fetchCourses() }.getOrElse { e ->
            if (e is CancellationException) throw e
            return SyncReport(
                started, System.currentTimeMillis(),
                fatal = "拉课程列表失败：${e.message}",
                log = traceSnapshot()
            )
        }

        if (courses.isEmpty()) {
            return SyncReport(
                started, System.currentTimeMillis(),
                fatal = "课程列表为空——多半是 Cookie 失效了，重新登录一次",
                log = traceSnapshot()
            )
        }

        val results = mutableListOf<CourseSyncResult>()
        courses.forEachIndexed { index, course ->
            progress("正在同步 ${index + 1}/${courses.size}：${course.name}")
            delay(REQUEST_GAP_MS)
            results += runCatching { fetchWorks(course) }.fold(
                onSuccess = { CourseSyncResult(course, it) },
                onFailure = {
                    if (it is CancellationException) throw it
                    note("✗ ${course.name}：${it.message}")
                    CourseSyncResult(course, emptyList(), it.message ?: "未知错误")
                }
            )
        }

        // 通知和作业互不依赖：通知失败只是少一个数字，不能连累已经抓到的作业
        progress("正在读取未读通知…")
        delay(REQUEST_GAP_MS)
        val noticeFetch = runCatching { fetchNoticeResult() }
            .onFailure {
                if (it is CancellationException) throw it
                note("通知拉取异常：${it.message}")
            }
            .getOrNull()

        return SyncReport(
            started, System.currentTimeMillis(),
            courses = results,
            log = traceSnapshot(),
            unreadNotices = noticeFetch?.unread,
            notices = noticeFetch?.items.orEmpty(),
            noticeError = if (noticeFetch == null) "通知没拉下来" else null,
            noticeIncomplete = noticeFetch?.complete == false
        )
    }

    // ────────────────────────────── HTTP 基础 ──────────────────────────────

    private fun newRequest(url: String): Request {
        ensureSessionIsolation()
        val host = url.toHttpUrlOrNull()?.host.orEmpty()
        val cookie = session.cookieHeaderFor(host)
        // 手工塞的这份 Cookie 头平时会被 BridgeInterceptor 用 cookieJar 的结果覆盖掉，
        // 看着像多余 —— 但它兜的是「jar 一条都构造不出来」的情况：
        // cookieJar 里用 Cookie.Builder 逐条构造，超星某些值不合法（含花括号 / 空格）会被丢掉，
        // 全被丢时 jar 返回空列表，OkHttp 就不设 Cookie 头了，这里那份原文还能顶上。
        // 读它现在是纯内存查表（ChaoxingSession 有缓存），不再每个请求解析一次 JSON。
        return Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Accept", "text/html,application/json,*/*")
            .header("Referer", "https://i.chaoxing.com/")
            .apply { if (cookie.isNotBlank()) header("Cookie", cookie) }
            .build()
    }

    private suspend fun get(url: String): String? = runCatching {
        client.newCall(newRequest(url)).execute().use { resp -> handle(resp, url) }
    }.getOrElse {
        if (it is CancellationException) throw it
        note("请求异常 ${it.message}")
        null
    }

    private suspend fun postForm(url: String, fields: List<Pair<String, String>>): String? {
        val form = FormBody.Builder().apply { fields.forEach { add(it.first, it.second) } }.build()
        val req = newRequest(url).newBuilder().post(form).build()
        return runCatching {
            client.newCall(req).execute().use { resp -> handle(resp, url) }
        }.getOrElse {
            if (it is CancellationException) throw it
            note("请求异常 ${it.message}")
            null
        }
    }

    private fun handle(resp: Response, url: String): String? {
        // 带上域名：同一路径在 mooc1 / mooc2-ans 上表现不一样，排障时必须知道打的是哪台
        val shortUrl = url.substringAfter("://").take(80)
        if (resp.code !in 200..299) {
            note("HTTP ${resp.code}（${if (resp.code == 401 || resp.code == 403) "无权限/登录失效" else "请求失败"}）$shortUrl")
            return null
        }
        val body = resp.body?.string().orEmpty()
        // 被踢回登录页的典型特征
        if (body.contains("passport2.chaoxing.com") && body.contains("用户登录")) {
            note("被重定向到登录页 → Cookie 失效")
            return null
        }
        return body
    }

    companion object {
        private const val TAG = "ChaoxingApi"
        private const val MOOC1 = "https://mooc1.chaoxing.com"
        private const val MOOC1_API = "https://mooc1-api.chaoxing.com"
        private const val MOOC2_ANS = "https://mooc2-ans.chaoxing.com"

        /** 学习通信箱（通知中心）单独一台域名 */
        private const val NOTICE = "https://notice.chaoxing.com"

        /** 通知每页条数；未读数靠翻页累加，20 条一页够用又省请求 */
        private const val NOTICE_PAGE_SIZE = 20

        /** 最多翻几页通知：未读一般都在最新一页，多翻纯属浪费限速额度 */
        private const val MAX_NOTICE_PAGES = 3

        /**
         * 考试列表的候选地址。
         *
         * 第一版（2026-11-27）**没有真实账号验证过**，所以写成多点兜底：
         * 命中哪个用哪个，全不命中就转储原文等联调。改版时优先看这里的顺序。
         */
        private val EXAM_PATHS = listOf(
            "$MOOC1_API/exam-ans/exam/test/examcode/examlist",
            "$MOOC1/mooc-ans/exam-ans/exam/test/examcode/examlist",
            "$MOOC1/mooc2/exam/exam-list"
        )

        /** 请求间隔：平台有风控，别贪快 */
        private const val REQUEST_GAP_MS = 450L

        /** 单门课最多翻 50 页，防死循环 */
        private const val MAX_PAGES = 50

        private const val UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    }
}
