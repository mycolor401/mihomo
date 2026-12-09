package dev.jishu.mihomo.core

import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * 控制端口的挑选与探活。
 *
 * 为什么不用固定 9090：那是 Clash 系的默认控制端口。用户同时装着 Clash Meta 时，
 * 它的进程已经占住 9090，我们的核心绑不上 —— 而 executor.ApplyConfig 不会因此
 * 报错，结果是界面显示「内核就绪」但 /proxies 全是空，看起来就是「导入成功没节点」。
 *
 * 参考 Clash Meta：启动前挑一个确定空闲的端口，启动后再探活确认真的在听。
 */
object PortPicker {

    private const val PORT_START = 19090
    private const val PORT_END = 19190

    /** 从私有段里找一个能绑的端口。 */
    fun pick(): Int {
        for (port in PORT_START..PORT_END) {
            if (isFree(port)) return port
        }
        return runCatching {
            ServerSocket(0).use { it.localPort }
        }.getOrDefault(PORT_START)
    }

    private fun isFree(port: Int): Boolean = runCatching {
        ServerSocket().use { s ->
            s.reuseAddress = false
            s.bind(InetSocketAddress("127.0.0.1", port))
            true
        }
    }.getOrDefault(false)

    /** 端口是否已经在监听（用来确认核心真的起来了）。 */
    fun isListening(port: Int, timeoutMs: Int = 300): Boolean = runCatching {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
            true
        }
    }.getOrDefault(false)
}