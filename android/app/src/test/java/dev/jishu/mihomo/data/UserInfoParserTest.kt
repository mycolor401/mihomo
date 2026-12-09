package dev.jishu.mihomo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 机场用量头解析的回归测试。 */
class UserInfoParserTest {

    @Test
    fun `完整头部能解析`() {
        val info = UserInfoParser.parse(
            "upload=1048576; download=2097152; total=107374182400; expire=1767225600",
        )
        assertTrue(info != null)
        assertEquals(107374182400L, info!!.trafficTotal)
        assertEquals(1048576L + 2097152L, info.trafficUsed)
        // 秒 → 毫秒
        assertEquals(1767225600000L, info.expireAt)
        assertTrue(info.hasTraffic)
        assertTrue(info.hasExpire)
    }

    @Test
    fun `没有 total 时表示不限流量`() {
        val info = UserInfoParser.parse("upload=100; download=200; expire=1767225600")
        assertTrue(info != null)
        assertEquals(0L, info!!.trafficTotal)
        assertFalse(info.hasTraffic)
        assertTrue(info.hasExpire)
    }

    @Test
    fun `expire 为 0 表示不限时`() {
        val info = UserInfoParser.parse("upload=1; download=2; total=1000; expire=0")
        assertTrue(info != null)
        assertFalse(info!!.hasExpire)
        assertEquals(0L, info.expireAt)
    }

    @Test
    fun `剩余量与使用比例`() {
        val info = UserInfoParser.parse("upload=0; download=250; total=1000")!!
        assertEquals(750L, info.remaining)
        assertEquals(0.25f, info.usedRatio, 0.001f)
    }

    @Test
    fun `用量超额时剩余为 0 而非负数`() {
        val info = UserInfoParser.parse("upload=500; download=600; total=1000")!!
        assertEquals(0L, info.remaining)
        assertEquals(1.0f, info.usedRatio, 0.001f)
    }

    @Test
    fun `空值与乱码返回 null`() {
        assertNull(UserInfoParser.parse(null))
        assertNull(UserInfoParser.parse(""))
        assertNull(UserInfoParser.parse("   "))
        assertNull(UserInfoParser.parse("garbage"))
        assertNull(UserInfoParser.parse("foo=bar;baz=qux"))
    }

    @Test
    fun `容忍空格与大小写`() {
        val info = UserInfoParser.parse(" Upload = 10 ; DOWNLOAD = 20 ; Total = 100 ; EXPire = 100 ")
        assertTrue(info != null)
        assertEquals(100L, info!!.trafficTotal)
        assertEquals(30L, info.trafficUsed)
        assertEquals(100000L, info.expireAt)
    }

    @Test
    fun `只有部分字段也能用`() {
        val info = UserInfoParser.parse("total=5000")!!
        assertEquals(5000L, info.trafficTotal)
        assertEquals(0L, info.trafficUsed)
        assertFalse(info.hasExpire)
        assertFalse(info.isEmpty)
    }
}