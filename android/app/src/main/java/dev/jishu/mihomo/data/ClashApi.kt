package dev.jishu.mihomo.data

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.util.concurrent.TimeUnit

/**
 * mihomo 内置 RESTful API 的薄客户端。
 *
 * 所有业务数据都从这里来：/proxies 节点、/configs 模式、/connections 流量、
 * /logs 日志流。这样 UI 与内核之间不依赖 JNI 数据结构，内核单独升级零成本。
 */
class ClashApi(private val secret: String) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private val json = JsonHolder.json

    private fun request(path: String, method: String = "GET", body: String? = null): Request {
        val builder = Request.Builder().url(BASE + path)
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

    fun logs(level: String = "info"): Flow<LogLine> = callbackFlow {
        val listener = object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                val obj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return
                val flag = runCatching { obj["type"]?.jsonPrimitive?.content }.getOrNull() ?: "info"
                val payload = runCatching { obj["payload"]?.jsonPrimitive?.content }.getOrNull() ?: return
                trySend(LogLine(level = flag, message = payload, time = System.currentTimeMillis()))
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                close()
            }
        }
        val source = EventSources.createFactory(client).newEventSource(request("/logs?level=$level"), listener)
        awaitClose { source.cancel() }
    }

    companion object {
        const val BASE = "http://127.0.0.1:9090"
        private val JSON_MEDIA = "application/json".toMediaType()
    }
}

/* ---------- 解析辅助 ---------- */

internal fun JsonObject?.str(key: String): String? =
    runCatching { this?.get(key)?.jsonPrimitive?.content }.getOrNull()

internal fun JsonObject?.int(key: String): Int? =
    runCatching { this?.get(key)?.jsonPrimitive?.content?.toIntOrNull() }.getOrNull()

internal fun JsonObject?.long(key: String): Long? =
    runCatching { this?.get(key)?.jsonPrimitive?.content?.toLongOrNull() }.getOrNull()

internal fun JsonObject?.bool(key: String): Boolean? =
    runCatching { this?.get(key)?.jsonPrimitive?.content?.toBooleanStrictOrNull() }.getOrNull()

internal fun JsonObject?.obj(key: String): JsonObject? =
    runCatching { this?.get(key)?.jsonObject }.getOrNull()

internal fun JsonObject?.arr(key: String): JsonArray? =
    runCatching { this?.get(key)?.jsonArray }.getOrNull()
