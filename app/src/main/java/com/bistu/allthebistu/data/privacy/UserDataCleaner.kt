package com.bistu.allthebistu.data.privacy

import android.content.Context
import com.bistu.allthebistu.data.log.AppLog
import com.bistu.allthebistu.data.log.DumpFiles
import com.bistu.allthebistu.data.ScheduleRepository
import com.bistu.allthebistu.data.auth.SessionStore
import com.bistu.allthebistu.data.prefs.AvatarStore
import com.bistu.allthebistu.data.prefs.WallpaperStore
import com.bistu.allthebistu.data.prefs.SettingsStore
import com.bistu.allthebistu.data.reminder.CourseCalendarSync
import com.bistu.allthebistu.data.reminder.CourseReminderScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 可扩展的「用户数据清除器」注册表。
 *
 * 退出登录要清的东西会越来越多（课表、校园卡、学籍信息、缴费记录…），
 * 如果每次都去改 UserDataCleaner，迟早会漏。所以这里留一个注册点：
 * 新模块只要在初始化时 `UserDataWipers.register("校园卡") { ... }`，
 * 退出登录时就会被自动清掉。
 *
 * 约定：wipe 里不要抛异常，抛了也不会影响其他模块（这里会兜住并记录）。
 */
object UserDataWipers {

    data class Entry(val name: String, val wipe: suspend () -> Unit)

    private val entries = CopyOnWriteArrayList<Entry>()

    /** 注册一个清除器；同一个 name 重复注册会覆盖旧的 */
    fun register(name: String, wipe: suspend () -> Unit) {
        entries.removeAll { it.name == name }
        entries.add(Entry(name, wipe))
    }

    /** 当前注册了哪些 */
    fun names(): List<String> = entries.map { it.name }

    /** 单个模块的清除结果 */
    data class Result(
        val cleared: List<String> = emptyList(),
        /** 失败项：名字 → 原因 */
        val failed: Map<String, String> = emptyMap()
    )

    /**
     * 依次执行所有注册的清除器。
     *
     * 单个模块失败不会中断其余模块——清除个人信息这件事，
     * 「清掉一部分」远好过「因为某个模块报错就全都留着」。
     */
    suspend fun runAll(): Result {
        val cleared = mutableListOf<String>()
        val failed = mutableMapOf<String, String>()
        entries.forEach { entry ->
            runCatching { entry.wipe() }
                .onSuccess { cleared += entry.name }
                .onFailure { failed[entry.name] = it.message ?: it.javaClass.simpleName }
        }
        return Result(cleared, failed)
    }

    /** 仅测试用：清空注册表 */
    fun resetForTest() = entries.clear()
}

/**
 * 退出登录时的「一键清除」。
 *
 * 覆盖三类东西：
 *  1. 登录凭据：Cookie 快照、记住的学号（SessionStore）
 *  2. 业务数据：课表缓存（课程 / 学期元信息里的姓名学号专业 / 教学周）
 *  3. 临时文件：应用缓存目录（图片、临时下载等）
 *
 * 另外会执行 [UserDataWipers] 里注册的扩展清除器（校园卡等）。
 *
 * 注意：**不碰** app_settings（主题、字体、配色）——这些是设备偏好，
 * 不是个人信息，退出登录后还应该保留，否则用户每次登录都要重设一遍。
 */
class UserDataCleaner(private val context: Context) {

    private val repository = ScheduleRepository(context)

    /**
     * 执行清除。
     *
     * @param keepSchedule 保留课表缓存（含由它派生的课程提醒）。
     *   只给「**会话自动过期**」这条路径用：那不是用户主动退出，账号还是他本人的，
     *   把课表删掉会让他重登之前连自己的课都看不到 —— 而断网时我们本来就会显示缓存，
     *   服务端故障时反而清空，是自相矛盾的。
     *   手动点「退出登录」仍然全清（那种场景可能是换人用这台设备）。
     * @return 实际清除成功的项目名，用于界面提示
     */
    suspend fun wipeAll(keepSchedule: Boolean = false): List<String> = withContext(Dispatchers.IO) {
        val done = mutableListOf<String>()

        // ① 登录凭据：Cookie + 记住的学号
        runCatching { SessionStore(context).clearAll() }
            .onSuccess { done += "登录状态" }
            .onFailure { AppLog.w(TAG, "清除登录状态失败: ${it.message}") }

        // ② 课表缓存（顺带清掉学期元信息里的姓名 / 学号 / 专业 / 班级）
        //    自动过期时跳过：这条路径要留着课表给人看（见 keepSchedule 的说明）
        if (!keepSchedule) {
            runCatching { repository.clearCache() }
                .onSuccess { done += "课表缓存" }
                .onFailure { AppLog.w(TAG, "清除课表缓存失败: ${it.message}") }
        }

        // ②' 学业报告（含要求/已修学分，属于个人学籍数据）
        runCatching { com.bistu.allthebistu.data.StudyReportStore(context).clear() }
            .onSuccess { done += "学业报告" }
            .onFailure { AppLog.w(TAG, "清除学业报告失败: ${it.message}") }

        // ②'-b 考试安排（哪天在哪考哪一科，属于个人数据，也属于「上一个人的行踪」）
        runCatching { com.bistu.allthebistu.data.ExamArrangementStore(context).clear() }
            .onSuccess { done += "考试安排" }
            .onFailure { AppLog.w(TAG, "清除考试安排失败: ${it.message}") }

        // ②'-c 接口原始报文（教务考试 / 超星的原始响应）。
        // 里面有姓名、学号、课程、通知正文，属于上一个账号的数据；
        // 新增的「导出并分享」入口能直接把它发出去，所以必须跟着退出一起清。
        runCatching { DumpFiles.clear(context) }
            .onSuccess { done += "接口原始报文" }
            .onFailure { AppLog.w(TAG, "清除接口原始报文失败: ${it.message}") }

        // ②''0 自建头像与昵称。
        // 头像可能是真人照片、昵称可能是真名，都算个人信息，跟着登录态一起清。
        // 注意头像在 filesDir 而不是 cacheDir：③ 那个 wipeCacheDirs 清不到它。
        runCatching { AvatarStore.clear(context) }
            .onSuccess { done += "头像" }
            .onFailure { AppLog.w(TAG, "清除头像失败: ${it.message}") }

        // 壁纸：图上可能就是本人照片，或宿舍/工位这种能定位到人的画面，
        // 跟头像一样当个人信息清掉；主题/字体/底栏这些纯偏好不动。
        runCatching {
            WallpaperStore.clear(context)
            com.bistu.allthebistu.ui.theme.AppWallpaper.refresh(context)
        }
            .onSuccess { done += "壁纸" }
            .onFailure { AppLog.w(TAG, "清除壁纸失败: ${it.message}") }

        runCatching {
            val settingsStore = SettingsStore(context)
            settingsStore.clearNickname()
            settingsStore.clearAiKey()
            settingsStore.setAiStudyNote("")
        }
            .onSuccess { done += "昵称与 AI 设置" }
            .onFailure { AppLog.w(TAG, "清除昵称与 AI 设置失败: ${it.message}") }

        // ②''' 课程提醒。
        // 课表本身就是个人数据（什么时候在哪上课 = 行踪），所以退出登录时
        // 不仅要撤销闹钟，系统日历里那份也要一起清掉，否则日历里还留着
        // 一份「已退出账号的课表」。开关本身属于设备偏好，保留不动。
        // 提醒是从课表派生的：课表留着，提醒也留着，否则「看得见课但没有提醒」更怪
        if (!keepSchedule) {
            runCatching {
                CourseReminderScheduler.cancelAll(context)
                CourseCalendarSync.clear(context)
            }
                .onSuccess { done += "课程提醒" }
                .onFailure { AppLog.w(TAG, "清除课程提醒失败: ${it.message}") }
        }

        // ③ 应用缓存目录：头像、临时图片、网络缓存等
        runCatching { wipeCacheDirs() }
            .onSuccess { done += "临时文件" }
            .onFailure { AppLog.w(TAG, "清除临时文件失败: ${it.message}") }

        // ④ 扩展模块（校园卡 / 学籍 / 缴费…）
        val extra = UserDataWipers.runAll()
        done += extra.cleared
        if (extra.failed.isNotEmpty()) {
            AppLog.w(TAG, "部分模块清除失败: ${extra.failed}")
        }

        // 清掉包含旧账号课表/学业信息的滚动日志与附加转储
        runCatching { AppLog.clear() }
            .onSuccess { done += "诊断日志" }

        AppLog.d(TAG, "退出登录已清除: ${done.joinToString("、")}")
        done.distinct()
    }

    private fun wipeCacheDirs() {
        listOfNotNull(context.cacheDir, context.codeCacheDir).forEach { dir ->
            dir.listFiles()?.forEach { file ->
                runCatching { file.deleteRecursively() }
            }
        }
    }

    companion object {
        private const val TAG = "UserDataCleaner"
    }
}
