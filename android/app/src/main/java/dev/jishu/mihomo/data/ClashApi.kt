package dev.jishu.mihomo.data

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/**
 * mihomo 内置 RESTful API 的薄客户端。
 *
 * 端口由调用方传入（见 PortPicker）—— 不用固定 9090，避免和 Clash Meta 等
 * 占着默认端口的客户端冲突。
 */
class ClashApi(private val secret: String, private val port: Int) {

    private val base = "http://127.0.0.1:$port"

    private val client = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private val json = JsonHolder.json

    private fun request(path: String, method: String = "GET", body: String? = null): Request {
        val builder = Request.Builder().url(base + path)
        if (secret.isNotEmpty()) builder.header("Authorization", "Bearer $secret")
        when (method) {
            "GET" -> Unit
            "DELETE" -> builder.delete()
            else -> builder.method(method, (body ?: "{}").toRequestBody(JSON_MEDIA))
        }
        return builder.build()
    }

    /** 同步调用，调用方负责放到 IO 线程。失败返回 null。 */
    fun call(path: String, method: String = "GET", body: String? = null): JsonElement? = runCatching {
        client.newCall(request(path, method, body)).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val text = resp.body?.string() ?: return@use null
            if (text.isBlank()) null else json.parseToJsonElement(text)
        }
    }.getOrNull()

    /**
     * 内核日志流。mihomo 的 /logs 是 WebSocket（hub/route getLogs），
     * 不是 SSE —— 之前用 EventSource 连，握手永远失败，运行日志恒空。
     * 鉴权照搬 request() 的 Authorization: Bearer 头（内核 auth 中间件
     * 对 WebSocket 同样认这个头，也认 ?token=，用头不用把 secret 写进 URL）。
     */
    fun logs(level: String = "info"): Flow<LogLine> = callbackFlow {
        val listener = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                val flag = runCatching { obj["type"]?.jsonPrimitive?.content }.getOrNull() ?: "info"
                val payload = runCatching { obj["payload"]?.jsonPrimitive?.content }.getOrNull() ?: return
                trySend(LogLine(level = flag, message = payload, time = System.currentTimeMillis()))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                // 断了就关 flow；重连（含退避）由 AppViewModel.logLoop 负责，
                // 它在 coreUp 仍为 true 时会重新订阅，不必等内核重启的边沿
                close()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                close()
            }
        }
        val builder = Request.Builder().url("ws://127.0.0.1:$port/logs?level=$level")
        if (secret.isNotEmpty()) builder.header("Authorization", "Bearer $secret")
        // 长连接单独一个 client：不能复用上面 readTimeout=10s 的 client 语义。
        // 故意不设 pingInterval：这是 127.0.0.1 本机连接，中间没有会掐空闲
        // 连接的代理/NAT，保活 ping 纯属多余；而且内核的 WebSocket 实现
        // 不回 pong 时 OkHttp 会判定连接已死、主动断开 —— 表现就是日志流
        // 每 20 秒断一次。断流后的重连交给 logLoop 的退避逻辑。
        val wsClient = client.newBuilder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
        val socket = wsClient.newWebSocket(builder.build(), listener)
        awaitClose { socket.cancel() }
    }

    companion object {
        private val JSON_MEDIA = "application/json".toMediaType()
    }
}