package dev.jishu.mihomo.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * 并发 map，但同时执行的 [block] 不超过 [limit] 个；结果顺序与输入一致。
 *
 * 测速专用：一个分组几十上百个节点，无限制 async 会同时向内核打几十个
 * /delay 请求，内核侧每个请求都要拨号 + 等响应，瞬时把连接数和 CPU 顶满，
 * 量出来的延迟也被自己制造的拥塞污染。Semaphore 限流后排队的请求
 * 等有空位再发，延迟数字才可信。
 *
 * 抽成纯函数是为了能单测限流语义（见 ConcurrencyTest），
 * 不必为了测并发去起整个 ViewModel。
 */
internal suspend fun <T, R> List<T>.mapConcurrentLimited(
    limit: Int,
    block: suspend (T) -> R,
): List<R> = coroutineScope {
    val semaphore = Semaphore(limit.coerceAtLeast(1))
    map { item -> async { semaphore.withPermit { block(item) } } }.awaitAll()
}
