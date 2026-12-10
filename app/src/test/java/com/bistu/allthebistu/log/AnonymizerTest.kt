package com.bistu.allthebistu.log

import com.bistu.allthebistu.data.log.Anonymizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分享前脱敏。
 *
 * 这里钉的是两件相反的事：
 * 1. **该藏的必须藏干净** —— 学号、姓名、手机号、证件、Cookie、令牌；
 * 2. **该留的一个字都不能少** —— 字段名、课程名、教室、时间、错误码。
 *    第 2 条比第 1 条更容易被后来的「加固」破坏，所以单独有用例。
 */
class AnonymizerTest {

    @Test
    fun `JSON 里的姓名与学号被替换而键名保留`() {
        val raw = """{"XM":"张三","XH":"20230101","KCMC":"高等数学(2)"}"""
        val out = Anonymizer.anonymize(raw)
        assertEquals("""{"XM":"<已隐藏>","XH":"<已隐藏>","KCMC":"高等数学(2)"}""", out)
    }

    @Test
    fun `数值型学号同样被替换`() {
        val out = Anonymizer.anonymize("""{"xh":20230101,"code":0}""")
        assertEquals("""{"xh":<已隐藏>,"code":0}""", out)
    }

    @Test
    fun `表单与 URL query 里的令牌被替换而课程 id 保留`() {
        val raw = "ut=s&enc=abc123&courseid=123456&clazzid=99"
        val out = Anonymizer.anonymize(raw)
        assertTrue(out.contains("ut=<已隐藏>"))
        assertTrue(out.contains("enc=<已隐藏>"))
        assertTrue(out.contains("courseid=123456"))
        assertTrue(out.contains("clazzid=99"))
    }

    @Test
    fun `手机号与身份证按形态替换`() {
        val out = Anonymizer.anonymize("联系 13800138000，证件 110101199003071234")
        assertTrue(out.contains("<手机号>"))
        assertTrue(out.contains("<身份证>"))
        assertFalse(out.contains("13800138000"))
        assertFalse(out.contains("110101199003071234"))
    }

    @Test
    fun `邮箱被替换`() {
        val out = Anonymizer.anonymize("报障邮箱 zhangsan@bistu.edu.cn 已记录")
        assertTrue(out.contains("<邮箱>"))
        assertFalse(out.contains("zhangsan@bistu.edu.cn"))
    }

    @Test
    fun `整行 Cookie 被替换`() {
        val out = Anonymizer.anonymize("Cookie: JSESSIONID=ABCDEF; ut=s")
        assertTrue(out.startsWith("Cookie: "))
        assertFalse(out.contains("JSESSIONID=ABCDEF"))
        assertFalse(out.contains("ut=s"))
    }

    @Test
    fun `三十二位以上的十六进制令牌被替换`() {
        val raw = "flowKey = flow.0123456789abcdef0123456789abcdef"
        val out = Anonymizer.anonymize(raw)
        assertTrue(out.contains("<令牌>"))
        assertFalse(out.contains("0123456789abcdef"))
    }

    @Test
    fun `纯文本里的学号写法被替换`() {
        val out = Anonymizer.anonymize("学号：20230101 已登录")
        assertTrue(out.contains("学号：<学号>"))
        assertFalse(out.contains("20230101"))
    }

    @Test
    fun `课程名教室与错误码不被误伤`() {
        val raw = """{"KCMC":"信号与系统","CDMC":"教三楼302","KSSJ":"09:00-11:00","code":"0"}"""
        assertEquals(raw, Anonymizer.anonymize(raw))
    }

    @Test
    fun `时间戳与课程代码不被误伤`() {
        val raw = "sync at 1765296000, courseid 20250101, term 2025-2026-1"
        assertEquals(raw, Anonymizer.anonymize(raw))
    }

    @Test
    fun `没有敏感内容时原样返回且替换数为零`() {
        val raw = """{"code":0,"msg":"ok"}"""
        val (out, hits) = Anonymizer.anonymizeWithStats(raw)
        assertEquals(raw, out)
        assertEquals(0, hits)
    }

    @Test
    fun `空串安全`() {
        val (out, hits) = Anonymizer.anonymizeWithStats("")
        assertEquals("", out)
        assertEquals(0, hits)
    }

    @Test
    fun `换行与行结构保持不变`() {
        val raw = "行一 XM=张三\n行二 KCMC=高等数学\n行三"
        val out = Anonymizer.anonymize(raw)
        assertEquals(3, out.split("\n").size)
        assertTrue(out.startsWith("行一 "))
    }

    @Test
    fun `重复脱敏结果不变`() {
        val raw = """{"XM":"张三","XH":"20230101","KCMC":"高等数学"}"""
        val once = Anonymizer.anonymize(raw)
        val twice = Anonymizer.anonymize(once)
        assertEquals(once, twice)
    }
}
