package dev.jishu.mihomo.data

/**
 * 健康检查失败后自动重建隧道的退避间隔。
 *
 * 第一次重建不等（最后探测刚失败，立刻试一次自愈）；之后重建间隔按
 * 3 → 6 → 12 → 30 分钟递增，封顶 30 分钟。
 *
 * 为什么需要退避：节点自己挂了（或者机场大半夜抽风）时，重建隧道并不能让它通，
 * 但原来写死的 3 分钟冷却会让它「每 3 分钟重建一次」——一晚上来回重建几十次，
 * 白耗电、日志刷屏、通知栏反复闪「重连中」，而问题一点没解决。
 * 退避之后前几次还算积极（真有偶发问题能自愈），连败就沉到 30 分钟一次。
 *
 * 只要任意一次探测成功，调用方就把重建计数归零（见 MihomoVpnService.chargeHealthCheck）。
 *
 * @param rebuildsDone 已经连续自动重建过的次数（0 = 还没重建过）
 */
fun autoRebuildDelayMs(rebuildsDone: Int): Long = when {
    // 0 / 1：还没重建过，或只重建过 1 次 → 下一轮等 3 分钟
    rebuildsDone <= 1 -> 3 * 60_000L
    rebuildsDone == 2 -> 6 * 60_000L
    rebuildsDone == 3 -> 12 * 60_000L
    else -> 30 * 60_000L
}
