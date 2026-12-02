package com.bistu.allthebistu.ui.schedule

import com.bistu.allthebistu.data.TermWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * 日期工具：计算第 N 周对应的具体日期（基于线程安全的 java.time.LocalDate）。
 *
 * 教务系统的教学周是按「周一」开始算的。
 */
object DateUtils {

    private val isoFormat: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    /** 教务历史数据里出现过不补零的「2026-9-1」和斜杠写法，ISO 严格解析会直接失败 */
    private val lenientFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-M-d", java.util.Locale.CHINA)

    private fun parseLocalDate(isoDate: String): LocalDate? {
        val text = isoDate.trim().replace('/', '-')
        if (text.isEmpty()) return null
        return runCatching { LocalDate.parse(text, isoFormat) }
            .recoverCatching { LocalDate.parse(text, lenientFormat) }
            .getOrNull()
    }

    fun weekDates(termStartDate: String, weekNumber: Int): List<String> {
        val start = parseLocalDate(termStartDate) ?: return emptyList()
        val weekStart = start.plusWeeks((weekNumber - 1).toLong())
        return (0L..6L).map { offset -> weekStart.plusDays(offset).format(isoFormat) }
    }

    /** 从 "yyyy-MM-dd" 取「日」，如 "2026-10-21" → "21" */
    fun dayOfMonth(isoDate: String): String? =
        parseLocalDate(isoDate)?.dayOfMonth?.toString()

    /** 从 "yyyy-MM-dd" 取「月」，如 "2026-10-21" → "10" */
    fun monthOf(isoDate: String): String? =
        parseLocalDate(isoDate)?.monthValue?.toString()

    /** 今天是星期几：1=周一 ... 7=周日 */
    fun todayDayOfWeek(): Int = LocalDate.now().dayOfWeek.value

    /** 今天是否在学期内（用于判断"今天高亮"是否该显示） */
    fun todayIso(): String = LocalDate.now().format(isoFormat)

    /**
     * 根据教学周列表 + 今天日期，算出当前是第几周。
     */
    fun currentWeekOfTermWeeks(termWeeks: List<TermWeek>, today: String = todayIso()): Int? {
        if (termWeeks.isEmpty()) return null
        val todayDate = parseLocalDate(today) ?: return null

        termWeeks.forEach { w ->
            val start = parseLocalDate(w.startDate)
            val end = parseLocalDate(w.endDate)
            if (start != null && end != null && !todayDate.isBefore(start) && !todayDate.isAfter(end)) {
                return w.weekNumber
            }
        }

        val firstStart = parseLocalDate(termWeeks.first().startDate)
        if (firstStart != null && todayDate.isBefore(firstStart)) return termWeeks.first().weekNumber
        return termWeeks.lastOrNull()?.weekNumber
    }

    /**
     * 显示用的「当前周次」，三级兜底。
     */
    fun displayWeek(
        termWeeks: List<TermWeek>,
        termStartDate: String?,
        weekRange: IntRange,
        today: String = todayIso()
    ): Int = currentWeekOfTermWeeks(termWeeks, today)
        ?: termStartDate?.let { currentWeekOf(it) }?.takeIf { it in weekRange }
        ?: weekRange.first

    /**
     * 根据当前日期反推是第几周。
     */
    fun currentWeekOf(termStartDate: String): Int? {
        val start = parseLocalDate(termStartDate) ?: return null
        val today = LocalDate.now()
        val days = ChronoUnit.DAYS.between(start, today)
        if (days < 0) return null
        return (days / 7L).toInt() + 1
    }
}
