package dev.jishu.mihomo.data

import org.junit.Assert.assertEquals
import org.junit.Test

class FormatTest {

    @Test
    fun `小于 1KB 按字节显示`() {
        assertEquals("0 B", formatBytes(0))
        assertEquals("1023 B", formatBytes(1023))
    }

    @Test
    fun `按 1024 进制逐级进位`() {
        assertEquals("1.0 KB", formatBytes(1024))
        assertEquals("1.5 KB", formatBytes(1536))
        assertEquals("1.0 MB", formatBytes(1024L * 1024))
        assertEquals("2.5 GB", formatBytes((2.5 * 1024 * 1024 * 1024).toLong()))
    }

    @Test
    fun `最大单位不会越界`() {
        val huge = 5L * 1024 * 1024 * 1024 * 1024
        assertEquals("5.0 TB", formatBytes(huge))
    }

    @Test
    fun `时长按秒分时天逐级显示`() {
        assertEquals("45秒", formatDuration(45_000))
        assertEquals("2分5秒", formatDuration(125_000))
        assertEquals("3小时7分", formatDuration((3 * 3600 + 7 * 60 + 30) * 1000L))
        assertEquals("1天2小时", formatDuration((24 * 3600 + 2 * 3600 + 59 * 60) * 1000L))
    }

    @Test
    fun `时长为零或负数显示占位`() {
        assertEquals("-", formatDuration(0))
        assertEquals("-", formatDuration(-1000))
    }
}
