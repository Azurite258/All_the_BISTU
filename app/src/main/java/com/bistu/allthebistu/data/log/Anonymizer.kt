package com.bistu.allthebistu.data.log

/**
 * 分享前的脱敏。
 *
 * 为什么要做：诊断信息里既有我们自己打的日志，也有服务端返回的原文。原文里
 * 学号、姓名、手机号、Cookie / 令牌都是实打实的身份凭证，而这个文件是**要发出去**的
 * （发到群里、发给别人、发给 AI 让它改字段名）。26.58 只给「接口原始报文」加了确认框，
 * 但「诊断日志」同样带着课表原始 JSON，等于从后门漏。
 *
 * 原则：
 * 1. **只换值，不换字段名**。联调要看的正是字段名与结构，值几乎从不重要。
 * 2. **保留排障必须的东西**：课程名、考试科目、教室、时间、错误码、URL 路径、状态码。
 *    把课程名也糊掉，「课表少一门课」就再也复现不了。
 * 3. **不猜**：学号只在明确带键名（`XH` / `学号`）或明确上下文时替换，
 *    避免把时间戳、课程代码、考试 id 一起干掉。
 *
 * 纯函数，可单测；不依赖 Android。
 */
internal object Anonymizer {

    /** 替换后的占位符 */
    private const val MASK = "<已隐藏>"

    /**
     * 敏感键名（小写比较）。
     *
     * 刻意**不**收 `id` / `t` 这类过短的通用键：`id` 在报文里常是课程 id、考试 id，
     * 糊掉就没法对着报文核对了。`ut` 例外——它是超星的会话令牌。
     */
    private val SENSITIVE_KEYS = setOf(
        // 姓名 / 昵称
        "name", "xm", "xingming", "realname", "real_name", "username", "user_name",
        "nickname", "nick_name", "displayname", "display_name", "姓名",
        // 学号 / 账号
        "xh", "xh_id", "sno", "stuno", "studentno", "student_no", "studentid",
        "student_id", "userid", "user_id", "account", "loginname", "login_name", "学号",
        // 手机 / 邮箱 / 证件
        "sjh", "sjhm", "phone", "mobile", "tel", "phonenumber", "phone_number", "手机号", "手机",
        "email", "mail", "yx", "邮箱",
        "sfzh", "sfz", "idcard", "id_card", "idno", "id_no", "身份证",
        // 凭证
        "cookie", "setcookie", "set_cookie", "authorization", "token", "access_token",
        "accesstoken", "refreshtoken", "refresh_token", "jsessionid", "sessionid",
        "session_id", "password", "pwd", "passwd", "secret", "密码",
        // 超星令牌（附录 B.1：workEnc / examEnc / enc / openc / bbsid / oldenc / ut）
        "enc", "workenc", "examenc", "openc", "bbsid", "oldenc", "ut"
    )

    /** `"key": "value"` —— JSON 与 JSONP 外壳 */
    private val JSON_STRING = Regex("""(["'])([^"'\n]{1,40})\1(\s*:\s*)(["'])([^"'\n]*)\4""")

    /** `"key": 12345` —— 数值型字段（学号、手机号常是数字而非字符串） */
    private val JSON_SCALAR = Regex("""(["'])([^"'\n]{1,40})\1(\s*:\s*)(-?\d[\d.]*)""")

    /** `key=value` —— 表单、URL query、`Set-Cookie` 片段 */
    private val FORM_PAIR = Regex("""(?<![A-Za-z0-9_])([A-Za-z_][A-Za-z0-9_]{1,30})=([^&\s;"'<>]*)""")

    /** 整行 `Cookie: ...`（请求头原样落盘时会出现） */
    private val COOKIE_HEADER = Regex("""(?im)^(\s*(?:cookie|set-cookie)\s*:\s*).*$""")

    /** 18 位身份证 */
    private val ID_CARD = Regex("""(?<![0-9])[1-9]\d{16}[0-9Xx](?![0-9Xx])""")

    /** 中国大陆手机号 */
    private val PHONE = Regex("""(?<![0-9])1[3-9]\d{9}(?![0-9])""")

    private val EMAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")

    /** 32 位以上的十六进制串：会话令牌、`flow.xxx`、enc 的常见形态 */
    private val LONG_HEX = Regex("""(?<![0-9A-Za-z])[0-9a-fA-F]{32,}(?![0-9A-Za-z])""")

    /** 纯文本里的「学号：20230101」 */
    private val STUDENT_NO_TEXT = Regex("""(学号|学籍号)(\s*[:：=]\s*)([0-9]{4,})""")

    /** 纯文本里的「姓名：张三」 */
    private val NAME_TEXT = Regex("""(姓名)(\s*[:：=]\s*)([\u4e00-\u9fa5]{2,4})""")

    fun anonymize(text: String): String = anonymizeWithStats(text).first

    /**
     * 脱敏，返回 (结果, 替换处数)。
     *
     * 幂等：已经换成 [MASK] 的位置不含数字、`@`，也不匹配任何键名规则，
     * 所以重复调用结果不变。
     */
    fun anonymizeWithStats(text: String): Pair<String, Int> {
        if (text.isEmpty()) return text to 0
        var body = text
        var hits = 0

        /** [replacement] 返回 null 表示「这处不动」，不计入替换数 */
        fun step(pattern: Regex, replacement: (MatchResult) -> String?) {
            body = pattern.replace(body) { m ->
                val replaced = replacement(m)
                if (replaced == null) {
                    m.value
                } else {
                    hits++
                    replaced
                }
            }
        }

        // ① 键值对：值整段换掉，键名与引号原样保留
        step(JSON_STRING) { m ->
            val quote = m.groupValues[1]
            val key = m.groupValues[2]
            val sep = m.groupValues[3]
            val value = m.groupValues[5]
            if (key.trim().lowercase() in SENSITIVE_KEYS && value != MASK) {
                "$quote$key$quote$sep$quote$MASK$quote"
            } else {
                null
            }
        }

        step(JSON_SCALAR) { m ->
            val quote = m.groupValues[1]
            val key = m.groupValues[2]
            val sep = m.groupValues[3]
            if (key.trim().lowercase() in SENSITIVE_KEYS) {
                "$quote$key$quote$sep$MASK"
            } else {
                null
            }
        }

        step(FORM_PAIR) { m ->
            val key = m.groupValues[1]
            val value = m.groupValues[2]
            if (key.lowercase() in SENSITIVE_KEYS && value != MASK) {
                "$key=$MASK"
            } else {
                null
            }
        }

        // ② 整行 Cookie
        step(COOKIE_HEADER) { m -> m.groupValues[1] + MASK }

        // ③ 有固定形态的标识
        step(ID_CARD) { "<身份证>" }
        step(PHONE) { "<手机号>" }
        step(EMAIL) { "<邮箱>" }
        step(LONG_HEX) { "<令牌>" }

        // ④ 中文上下文里没有键名的写法
        step(STUDENT_NO_TEXT) { m -> m.groupValues[1] + m.groupValues[2] + "<学号>" }
        step(NAME_TEXT) { m -> m.groupValues[1] + m.groupValues[2] + "<姓名>" }

        return body to hits
    }
}
