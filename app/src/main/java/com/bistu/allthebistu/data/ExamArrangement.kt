package com.bistu.allthebistu.data

import android.content.Context
import com.bistu.allthebistu.data.log.AppLog
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * 一条考试安排（**教务系统的**，不是超星的）。
 *
 * 为什么单独一个模型、不并进超星那套 `ChaoxingExam`：
 *  - 来源不同：这个走教务 `wdkwapp/api/wdks/queryMyExamArrangeMent.do`，要教务登录态
 *  - 内容不同：教务给的是**真实考试**——哪天几点、哪个教室、几号座位，
 *    超星那边叫「考试」的东西本质是任务型作业，用户 2026-11-30 明确要求把两者分开
 *  - 生命周期不同：教务考试一学期就那几场，没必要跟着超星每次同步刷
 */
@Serializable
data class ExamArrangement(
    val courseName: String,
    /** 期末考试 / 补考 / 重修 / 阶段测验…，取不到就空 */
    val examType: String = "",
    /** 开考时刻（epoch ms）；解析不出来为 0 */
    val startAt: Long = 0L,
    /** 收卷时刻；拿不到为 0 */
    val endAt: Long = 0L,
    /** 考场，如「教三楼 305」 */
    val room: String = "",
    /** 座位号，如「12」或「12-3」 */
    val seatNo: String = "",
    /** 接口给的原始时间文本，时间解析失败时直接显示这个 */
    val timeText: String = "",
    /** 备注（有些接口给「开卷」「需带计算器」） */
    val note: String = "",
) {
    val hasTime: Boolean get() = startAt > 0L

    /**
     * 收卷时刻。
     *
     * 接口没给结束时间时按 **1 小时** 兜底 —— 必须和 [examCountdownText] 用同一个口径，
     * 否则会出现「倒计时写着正在进行、卡片却被折进『已考完』」这种自相矛盾的画面。
     */
    val finishAt: Long
        get() = when {
            endAt > 0L -> endAt
            startAt > 0L -> startAt + 3_600_000L
            else -> 0L
        }

    /** 是否已经考完（没时间的一律当没考完，别把数据不全的条目划掉） */
    fun isFinished(now: Long): Boolean = hasTime && now >= finishAt
}

/**
 * 解析教务「我的考试安排」返回的 JSON。
 *
 * **字段名全靠猜**：这个接口 2026-11-30 第一次接，没有真实报文可对。
 * 所以这里一律走「候选字段名 + 兜底」，三种常见形态都认：
 *  1. `datas.queryMyExamArrangeMent.rows[]`（金智最常见）
 *  2. `datas.rows[]`
 *  3. `datas` 下任意带 `rows` 的对象 / 任意数组
 *
 * 解析原则和超星那边一致：**一条脏数据只跳过它自己**，不整批失败。
 * 但「接口层报错」（`code != 0`）要抛出去 —— 那种情况得让上层转储原文来查。
 */
object ExamArrangementParser {

    private val DATE_PATTERN = Regex("""(\d{4})[-/.年](\d{1,2})[-/.月](\d{1,2})""")
    private val DATE_COMPACT = Regex("""(?:^|\D)(\d{4})(\d{2})(\d{2})(?:\D|$)""")
    private val CLOCK_PATTERN = Regex("""(\d{1,2})[:：](\d{2})""")

    fun parse(rawJson: String): List<ExamArrangement> {
        val root = runCatching { JSONObject(rawJson) }.getOrNull()
            ?: throw IllegalStateException("考试接口返回的不是 JSON 对象")

        val code = root.optString("code", "")
        if (code.isNotEmpty() && code != "0") {
            throw IllegalStateException("考试接口返回失败: code=$code, msg=${root.optString("msg")}")
        }

        val rows = findRows(root) ?: return emptyList()
        val out = ArrayList<ExamArrangement>(rows.length())
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            parseRow(row)?.let { out += it }
        }
        // 一条一行日志会把批量同步刷满，改成只报总数（原文另外存了 ExamDumps）
        val missingTime = out.count { !it.hasTime }
        if (missingTime > 0) {
            AppLog.w(TAG, "$missingTime/${out.size} 条考试没解析出时间 —— 多半是日期格式没覆盖到")
        }
        return out.sortedWith(compareBy(nullsLast()) { if (it.hasTime) it.startAt else null })
    }

    /** 从各种外壳里把 rows 数组抠出来 */
    private fun findRows(root: JSONObject): JSONArray? {
        val datas = root.optJSONObject("datas") ?: return root.optJSONArray("rows")
        return findRowsIn(datas)
    }

    /**
     * 「这段回包里到底有没有 rows」。
     *
     * 给上层判断**空回包**用：教务在参数不对时常常回 200 + `{"code":"0","datas":{}}`，
     * 这不是「没有考试」，是「你少给了参数」。要是拿它当成功，界面就显示「没有考试安排」，
     * 把真正的毛病藏起来，所以这种情况要接着试下一种调法。
     *
     * 合法的「这学期没考试」是 `datas.<模型>.rows: []` —— rows 在、数组为空，算成功。
     */
    sealed class ParseOutcome {
        data object MissingRows : ParseOutcome()
        data class AllRowsInvalid(val rawRowCount: Int) : ParseOutcome()
        data object ValidEmpty : ParseOutcome()
        data class Success(val items: List<ExamArrangement>) : ParseOutcome()
    }

    /** 区分「缺 rows」「全行脏数据」「合法空数组」与「正常结果」 */
    fun parseDetailed(rawJson: String): ParseOutcome {
        val root = JSONObject(rawJson)
        val code = root.optString("code", "")
        if (code.isNotEmpty() && code != "0") {
            val msg = root.optString("message", "").ifBlank { root.optString("msg", "") }
            throw IllegalStateException("教务返回错误 code=$code${if (msg.isNotBlank()) " ($msg)" else ""}")
        }
        val rows = findRows(root) ?: return ParseOutcome.MissingRows
        if (rows.length() == 0) return ParseOutcome.ValidEmpty
        val out = ArrayList<ExamArrangement>(rows.length())
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            parseRow(row)?.let { out += it }
        }
        if (out.isEmpty()) return ParseOutcome.AllRowsInvalid(rows.length())
        val missingTime = out.count { !it.hasTime }
        if (missingTime > 0) {
            AppLog.w(TAG, "$missingTime/${out.size} 条考试没解析出时间 —— 多半是日期格式没覆盖到")
        }
        return ParseOutcome.Success(
            out.sortedWith(compareBy(nullsLast()) { if (it.hasTime) it.startAt else null })
        )
    }

    fun hasRows(rawJson: String): Boolean {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return false
        val code = root.optString("code", "")
        if (code.isNotEmpty() && code != "0") return false
        return findRows(root) != null
    }

    private fun findRowsIn(datas: JSONObject): JSONArray? {
        // datas.<模型名>.rows
        for (key in datas.keys()) {
            val child = datas.optJSONObject(key) ?: continue
            child.optJSONArray("rows")?.let { return it }
        }
        datas.optJSONArray("rows")?.let { return it }
        // 最后兜一层：datas 下任意数组
        for (key in datas.keys()) {
            datas.optJSONArray(key)?.let { return it }
        }
        return null
    }

    private fun parseRow(row: JSONObject): ExamArrangement? {
        val course = pick(row, "KCMC", "KCM", "KCNAME", "courseName", "COURSE_NAME").trim()
        // 没有课程名的行基本是汇总行 / 表头，直接丢
        if (course.isEmpty()) return null

        val examType = pick(row, "KSLXMC", "KSLBMC", "KSLX", "examType").trim()
        val dateText = pick(
            row, "KSRQ", "KSRQ_STR", "examDate", "KSRQSTR", "KS_DATE", "RQ"
        ).trim()
        val timeRange = pick(
            row, "KSSJ", "KSSJ_STR", "examTime", "KSSJSTR", "KS_TIME", "SJ"
        ).trim()
        val endDateText = pick(row, "JSRQ", "JSRQ_STR", "endDate").trim()
        val endTimeText = pick(row, "JSSJ", "JSSJ_STR", "endTime").trim()

        // 有的接口把日期和时间揉在一起（"2026-01-05 09:00~11:00"），有的分两列
        val combined = "$dateText $timeRange"
        val date = extractDate(dateText) ?: extractDate(timeRange)
        val clocks = extractClocks(timeRange).ifEmpty { extractClocks(dateText) }

        var startAt = 0L
        var endAt = 0L
        if (date != null) {
            clocks.firstOrNull()?.let { (h, m) ->
                startAt = toEpoch(date, h, m)
                val endDate = extractDate(endDateText) ?: date
                val endClock = if (clocks.size >= 2) clocks[1] else extractClocks(endTimeText).firstOrNull()
                if (endClock != null) {
                    endAt = toEpoch(endDate, endClock.first, endClock.second)
                    // 跨零点的场次（极少，但夜考存在）：结束早于开始就顺延一天（按日历日，避免夏令时偏差）
                    if (endAt <= startAt) endAt = toEpoch(endDate.plusDays(1), endClock.first, endClock.second)
                }
            }
        }

        return ExamArrangement(
            courseName = course,
            examType = examType,
            startAt = startAt,
            endAt = endAt,
            room = pick(row, "CDMC", "JASMC", "JSMC", "KSDD", "examRoom", "CDM").trim(),
            seatNo = pick(row, "ZWH", "ZWHMC", "seatNo", "seat").trim(),
            // 原始时间文本只用来「解析不出时间时兜底显示」，所以别把结束时间重复拼两遍
            timeText = buildString {
                append(combined.trim())
                if (endTimeText.isNotBlank() && !combined.contains(endTimeText)) {
                    if (isNotEmpty()) append(' ')
                    append(endTimeText.trim())
                }
            },
            note = pick(row, "BZ", "MS", "note", "remark").trim(),
        )
    }

    /** 按候选 key 取第一个非空字符串 */
    private fun pick(obj: JSONObject, vararg keys: String): String {
        for (k in keys) {
            val v = obj.opt(k) ?: continue
            val s = v.toString()
            if (s.isNotBlank() && s != "null") return s
        }
        return ""
    }

    /** 从一段文字里抠日期（支持 2026-01-05 / 2026/1/5 / 2026.1.5 / 20260105） */
    fun extractDate(text: String): LocalDate? {
        if (text.isBlank()) return null
        DATE_PATTERN.find(text)?.let { m ->
            runCatching {
                LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
            }.getOrNull()?.let { return it }
        }
        DATE_COMPACT.find(text)?.let { m ->
            runCatching {
                LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
            }.getOrNull()?.let { return it }
        }
        return null
    }

    /** 从一段文字里抠出所有「时:分」，最多两段（开始 + 结束） */
    fun extractClocks(text: String): List<Pair<Int, Int>> {
        if (text.isBlank()) return emptyList()
        return CLOCK_PATTERN.findAll(text)
            .mapNotNull { m ->
                val h = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
                val min = m.groupValues[2].toIntOrNull() ?: return@mapNotNull null
                if (h in 0..23 && min in 0..59) h to min else null
            }
            .take(2)
            .toList()
    }

    private fun toEpoch(date: LocalDate, hour: Int, minute: Int): Long =
        runCatching {
            LocalDateTime.of(date, LocalTime.of(hour, minute))
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }.getOrDefault(0L)

    private const val TAG = "ExamParser"
}

// ────────────────────────────── 展示用文案（纯函数，有单测） ──────────────────────────────

private val HHMM = DateTimeFormatter.ofPattern("HH:mm")
private val MONTH_DAY = DateTimeFormatter.ofPattern("M月d日")
// 星期必须显式指定 Locale.CHINA：不指定就用系统默认语言，
// 英文系统的手机上会渲染成「12月1日 Tuesday」（2026-11-30 模拟器上实测到）
private val MONTH_DAY_WEEK = DateTimeFormatter.ofPattern("M月d日 EEEE", java.util.Locale.CHINA)

/**
 * 倒计时文案，就是用户要的「还有几天」。
 *
 * 用**日历日**差，不用毫秒差：明天早上 8 点考试，今晚 23 点看是「明天 08:00」，
 * 按毫秒算只会得到「还有 9 小时」，反而得自己在脑子里换算。
 */
fun examCountdownText(startAt: Long, endAt: Long, now: Long): String {
    if (startAt <= 0L) return "时间待定"
    val zone = ZoneId.systemDefault()
    val start = java.time.Instant.ofEpochMilli(startAt).atZone(zone)
    val finish = if (endAt > 0L) endAt else startAt + 3_600_000L
    if (now >= finish) return "已结束"
    if (now >= startAt) return "正在进行"

    val days = ChronoUnit.DAYS.between(
        java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate(),
        start.toLocalDate()
    )
    return when {
        days <= 0L -> "今天 ${start.format(HHMM)}"
        days == 1L -> "明天 ${start.format(HHMM)}"
        days <= 30L -> "还有 $days 天"
        else -> start.format(MONTH_DAY)
    }
}

/** 「1月8日 星期四 09:00–11:00」；解不出时间就退回接口原文 */
fun examWhenText(startAt: Long, endAt: Long, timeText: String): String {
    if (startAt <= 0L) return timeText.ifBlank { "时间待定" }
    val zone = ZoneId.systemDefault()
    val start = java.time.Instant.ofEpochMilli(startAt).atZone(zone)
    val head = start.format(MONTH_DAY_WEEK)
    val end = if (endAt > 0L) java.time.Instant.ofEpochMilli(endAt).atZone(zone) else null
    return if (end == null) "$head ${start.format(HHMM)}" else "$head ${start.format(HHMM)}–${end.format(HHMM)}"
}

/** 考场 + 座位拼成一行；都没有就空串，界面自己决定显不显示 */
fun examPlaceText(room: String, seatNo: String): String = when {
    room.isBlank() && seatNo.isBlank() -> ""
    seatNo.isBlank() -> room
    room.isBlank() -> "座位 $seatNo"
    else -> "$room · 座位 $seatNo"
}

// ────────────────────────────── 本地缓存 ──────────────────────────────

/** 一次考试安排的快照（带抓取时间，界面要显示「数据时间」） */
@Serializable
data class ExamSnapshot(
    val fetchedAt: Long = 0L,
    val items: List<ExamArrangement> = emptyList(),
)

/**
 * 考试安排的本地缓存。
 *
 * 和学业报告同样用文件 + JSON：一学期就几场考试，量小、结构简单，
 * 上 Room 反而要写迁移。退出登录时由 UserDataCleaner 清掉（考试时间地点算个人数据）。
 */
class ExamArrangementStore(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true }
    private val file: File get() = File(context.filesDir, FILE_NAME)
    private val prefs by lazy {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun save(snapshot: ExamSnapshot) = synchronized(ioLock) {
        var tmp: File? = null
        runCatching {
            val text = json.encodeToString(ExamSnapshot.serializer(), snapshot)
            tmp = File.createTempFile("exam_arr_", ".tmp", file.parentFile)
            java.io.FileOutputStream(tmp!!).use { fos ->
                fos.write(text.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            if (!tmp!!.renameTo(file)) {
                file.writeText(text)
            }
        }.onFailure { AppLog.w(TAG, "保存考试安排失败: ${it.message}") }
        tmp?.let { if (it.exists()) runCatching { it.delete() } }
        Unit
    }

    fun load(): ExamSnapshot? = synchronized(ioLock) {
        if (!file.exists()) return null
        runCatching {
            json.decodeFromString(ExamSnapshot.serializer(), file.readText())
        }.getOrElse {
            AppLog.w(TAG, "读取考试安排失败: ${it.message}")
            null
        }
    }

    fun clear() = synchronized(ioLock) {
        runCatching { if (file.exists()) file.delete() }
        Unit
    }

    /**
     * 上次成功的调用方式（`GET+XNXQDM` / `POST` …）。
     *
     * 接口参数还没定论，但「上次哪种调法通了」本身很稳定。记住它，日常刷新就只发 1 个请求，
     * 而不是每次都把四种试探一遍（最坏 4 个请求 + 4 次重试）。
     * 这里不跟着退出登录清 —— 它不是个人数据，是接口形状。
     */
    fun lastRoute(): String? = runCatching { prefs.getString(KEY_ROUTE, null) }.getOrNull()

    fun saveRoute(call: String) {
        runCatching { prefs.edit().putString(KEY_ROUTE, call).apply() }
    }

    private companion object {
        const val TAG = "ExamStore"
        const val FILE_NAME = "exam_arrangements.json"
        const val PREFS_NAME = "exam_api"
        const val KEY_ROUTE = "last_good_call"
        val ioLock = Any()
    }
}

/** 把接口原始报文存下来，留给下次联调（只在解析失败 / 结果为空时写，最多留 [MAX_FILES] 份） */
object ExamDump {

    private const val MAX_FILES = 5
    private const val DIR = "ExamDumps"

    /** 上一次写的内容指纹。同一份报文反复失败（比如自动刷新每 6 小时一次）不该重复落盘 */
    private val dumpLock = Any()
    @Volatile
    private var lastDigest: String? = null

    fun save(context: Context, tag: String, body: String): Unit = synchronized(dumpLock) {
        if (!com.bistu.allthebistu.BuildConfig.DEBUG) return
        val digest = "$tag:${body.length}:${body.hashCode()}"
        if (digest == lastDigest) return
        lastDigest = digest
        runCatching {
            val dir = File(context.filesDir, DIR).apply { mkdirs() }
            val name = "exam_${tag}_${System.currentTimeMillis()}.json"
            File(dir, name).writeText(body)
            // 只留最近几份，别把私有目录撑满
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(MAX_FILES)
                ?.forEach { it.delete() }
            AppLog.w("ExamDump", "原始报文已存: $DIR/$name (${body.length} 字节)")
        }.onFailure { AppLog.w("ExamDump", "存原始报文失败: ${it.message}") }
        Unit
    }
}
