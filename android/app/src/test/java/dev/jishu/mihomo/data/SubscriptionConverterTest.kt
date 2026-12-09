package dev.jishu.mihomo.data

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** 订阅转换的回归测试：确保常见订阅形态都能变成可用的 Clash 配置。 */
class SubscriptionConverterTest {

    private fun b64(s: String): String = Base64.getEncoder().encodeToString(s.toByteArray())

    @Test
    fun `Clash 配置原样放过`() {
        val yaml = """
            mixed-port: 7890
            proxies:
              - name: A
                type: ss
                server: 1.1.1.1
                port: 443
                cipher: aes-128-gcm
                password: p
            rules:
              - MATCH,A
        """.trimIndent()

        assertTrue(SubscriptionConverter.looksLikeClash(yaml))
        assertNull(SubscriptionConverter.toClash(yaml))
    }

    @Test
    fun `base64 订阅能解出节点`() {
        val links = """
            ss://${b64("aes-256-gcm:pass123")}@1.2.3.4:8388#HK%2001
            trojan://secret@5.6.7.8:443?sni=example.com#JP%2002
        """.trimIndent()

        val out = SubscriptionConverter.toClash(b64(links))
        assertNotNull(out)
        assertTrue(out!!.contains("type: ss"))
        assertTrue(out.contains("type: trojan"))
        assertTrue(out.contains("HK 01"))
        assertTrue(out.contains("JP 02"))
        assertTrue(out.contains("proxy-groups:"))
        assertTrue(out.contains("GEOIP,CN,DIRECT"))
    }

    @Test
    fun `纯文本链接列表也能转换`() {
        val json = """{"ps":"节点A","add":"1.1.1.1","port":"443","id":"uuid-x","aid":"0","net":"ws","path":"/ray","host":"h.com","tls":"tls"}"""
        val text = "vmess://${b64(json)}"
        val out = SubscriptionConverter.toClash(text)

        assertNotNull(out)
        assertTrue(out!!.contains("type: vmess"))
        assertTrue(out.contains("uuid: \"uuid-x\""))
        assertTrue(out.contains("network: \"ws\""))
        assertTrue(out.contains("path: \"/ray\""))
        assertTrue(out.contains("节点A"))
    }

    @Test
    fun `ss 旧式整体 base64 也能解析`() {
        val inner = "chacha20-ietf-poly1305:pw@9.9.9.9:8443"
        val link = "ss://${b64(inner)}#Legacy"
        val out = SubscriptionConverter.toClash(link)

        assertNotNull(out)
        assertTrue(out!!.contains("server: \"9.9.9.9\""))
        assertTrue(out.contains("port: 8443"))
        assertTrue(out.contains("cipher: \"chacha20-ietf-poly1305\""))
    }

    @Test
    fun `vless reality 参数能带上`() {
        val link = "vless://uuid-1@2.2.2.2:443?encryption=none&security=reality&sni=a.com&pbk=PUBKEY&sid=abcd&type=tcp&fp=chrome#R1"
        val out = SubscriptionConverter.toClash(link)

        assertNotNull(out)
        assertTrue(out!!.contains("type: vless"))
        assertTrue(out.contains("reality-opts:"))
        assertTrue(out.contains("public-key: \"PUBKEY\""))
        assertTrue(out.contains("short-id: \"abcd\""))
    }

    @Test
    fun `hysteria2 参数能带上`() {
        val link = "hysteria2://pw@3.3.3.3:8443?sni=b.com&insecure=1&obfs=salamander&obfs-password=op#H2"
        val out = SubscriptionConverter.toClash(link)

        assertNotNull(out)
        assertTrue(out!!.contains("type: hysteria2"))
        assertTrue(out.contains("skip-cert-verify: true"))
        assertTrue(out.contains("obfs: \"salamander\""))
    }

    @Test
    fun `认不出的内容返回 null`() {
        assertNull(SubscriptionConverter.toClash(""))
        assertNull(SubscriptionConverter.toClash("hello world"))
        assertNull(SubscriptionConverter.toClash("https://example.com/not-a-sub"))
    }

    @Test
    fun `名字里的特殊字符不会破坏 YAML`() {
        val link = "trojan://p@4.4.4.4:443#a%22b%3Ac"
        val out = SubscriptionConverter.toClash(link)

        assertNotNull(out)
        assertTrue(out!!.contains("name: \"a\\\"b:c\""))
    }
}
