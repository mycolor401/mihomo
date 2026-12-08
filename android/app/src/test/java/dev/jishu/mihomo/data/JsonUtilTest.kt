package dev.jishu.mihomo.data

import org.junit.Assert.assertEquals
import org.junit.Test

class JsonUtilTest {

    @Test
    fun `中文组名必须被 URL 编码`() {
        // gin 路由按原始字节匹配，不编码会 404
        val encoded = urlPathEncode("节点选择")
        assertEquals("%E8%8A%82%E7%82%B9%E9%80%89%E6%8B%A9", encoded)
    }

    @Test
    fun `空格与斜杠要被编码`() {
        val encoded = urlPathEncode("HK 01/xx")
        assertEquals("HK+01%2Fxx", encoded)
    }

    @Test
    fun `名字里的引号被转义`() {
        assertEquals("\"a\\\"b\"", jsonQuote("a\"b"))
    }

    @Test
    fun `反斜杠被转义`() {
        assertEquals("\"a\\\\b\"", jsonQuote("a\\b"))
    }

    @Test
    fun `换行不会破坏 JSON`() {
        val body = selectBody("a\nb")
        assertEquals("{\"name\":\"a\\nb\"}", body)
    }

    @Test
    fun `选择与模式请求体结构`() {
        assertEquals("""{"name":"香港 01"}""", selectBody("香港 01"))
        assertEquals("""{"mode":"global"}""", modeBody("global"))
    }
}
