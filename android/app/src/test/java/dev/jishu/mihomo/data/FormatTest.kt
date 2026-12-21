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

    /* ---------------- splitSummary：配置页「按应用分流」行的副标题 ---------------- */

    @Test
    fun `全量代理时不提应用个数`() {
        assertEquals("全部应用走代理", splitSummary("off", ""))
        // 即使名单里还留着上次选的应用，off 模式下也不该显示「只代理 N 个」
        assertEquals("全部应用走代理", splitSummary("off", "com.a,com.b"))
    }

    @Test
    fun `include 与 exclude 各自数出应用个数`() {
        assertEquals("只代理 2 个应用", splitSummary("include", "com.a,com.b"))
        assertEquals("排除 1 个应用", splitSummary("exclude", "com.a"))
    }

    @Test
    fun `名单为空时提示还没选`() {
        assertEquals("只代理选中的应用（未选）", splitSummary("include", ""))
        assertEquals("排除选中的应用（未选）", splitSummary("exclude", ""))
    }

    @Test
    fun `多余逗号与空白不算应用`() {
        // 「已选 1 个」不能因为结尾多打了个逗号就变成 2 个
        assertEquals("只代理 1 个应用", splitSummary("include", "com.a,"))
        assertEquals("只代理 2 个应用", splitSummary("include", "com.a, com.b"))
        // 全是分隔符、没有实际包名时，等于没选
        assertEquals("只代理选中的应用（未选）", splitSummary("include", " , , "))
    }
}
