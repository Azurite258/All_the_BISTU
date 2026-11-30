package com.bistu.allthebistu.data.log

import java.io.File

/**
 * 按**字节**上限读取文本文件。
 *
 * 不能用 `readText().take(n)`：`take` 按字符截断，一个汉字占 3 个 UTF-8 字节，
 * 字符上限远大于字节上限；而且 readText 会先完整读入，内存和 IO 都不受控。
 */
internal object BoundedTextReader {

    data class Result(
        val text: String,
        val bytesRead: Int,
        val truncated: Boolean
    )

    fun read(file: File, maxBytes: Int): Result {
        require(maxBytes > 0) { "maxBytes must be positive" }
        val length = file.length().coerceAtLeast(0L)
        val limit = minOf(maxBytes.toLong(), length).toInt()
        val buffer = ByteArray(limit)
        var read = 0
        file.inputStream().use { input ->
            while (read < limit) {
                val n = input.read(buffer, read, limit - read)
                if (n <= 0) break
                read += n
            }
        }
        // 截断点可能落在多字节字符中间：UTF-8 解码用替换符收尾，不会抛异常
        val text = String(buffer, 0, read, Charsets.UTF_8)
        return Result(text, read, truncated = read.toLong() < length)
    }
}
