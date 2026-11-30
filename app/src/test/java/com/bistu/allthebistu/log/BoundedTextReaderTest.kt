package com.bistu.allthebistu.log

import com.bistu.allthebistu.data.log.BoundedTextReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 报文导出的字节上限。
 *
 * 这里钉的是一个很容易回归的点：`readText().take(n)` 是**字符**截断，
 * 汉字按 UTF-8 占 3 字节，看起来限制了 200KB，实际可能导出 600KB。
 */
class BoundedTextReaderTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun fileOf(text: String): File =
        temp.newFile().apply { writeText(text) }

    @Test
    fun `小文件完整读出且不标记截断`() {
        val f = fileOf("hello 超星")
        val r = BoundedTextReader.read(f, 200_000)
        assertEquals("hello 超星", r.text)
        assertEquals(f.length().toInt(), r.bytesRead)
        assertFalse(r.truncated)
    }

    @Test
    fun `汉字按字节截断而不是按字符`() {
        // 9 万个汉字 = 270,000 字节；字符数只有 90,000，字符截断根本不会触发
        val f = fileOf("汉".repeat(90_000))
        val r = BoundedTextReader.read(f, 200_000)
        assertEquals(200_000, r.bytesRead)
        assertTrue(r.truncated)
        // 200,000 / 3 = 66,666 个完整汉字（余 2 字节在末尾被替换符吸收）
        assertTrue(r.text.length in 66_666..66_668)
        assertTrue(r.text.toByteArray(Charsets.UTF_8).size <= 200_003)
    }

    @Test
    fun `空文件返回空串`() {
        val r = BoundedTextReader.read(fileOf(""), 100)
        assertEquals("", r.text)
        assertEquals(0, r.bytesRead)
        assertFalse(r.truncated)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `非法上限直接拒绝`() {
        BoundedTextReader.read(fileOf("x"), 0)
    }
}
