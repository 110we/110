package com.crawler.network

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 线程安全的间隔式限流器。
 *
 * 保证相邻两次放行至少相隔 `1000 / maxPerSecond` 毫秒；并发调用者会按顺序领取各自的时间片，
 * 因此不会出现旧实现里多个协程同时刷新计数而超速的问题。
 *
 * @param maxPerSecond 每秒最大放行次数；`<= 0` 表示不限流。
 * @param nowMs 单调时钟（毫秒），仅用于测试注入。
 */
class RateLimiter(
    maxPerSecond: Double,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    private val intervalMs: Long =
        if (maxPerSecond.isNaN() || maxPerSecond <= 0.0) 0L else (1000.0 / maxPerSecond).toLong()

    private val mutex = Mutex()
    private var nextSlotMs: Long? = null

    suspend fun acquire() {
        if (intervalMs <= 0L) return
        val waitMs = mutex.withLock {
            val now = nowMs()
            val slot = maxOf(now, nextSlotMs ?: now)
            nextSlotMs = slot + intervalMs
            slot - now
        }
        if (waitMs > 0L) delay(waitMs)
    }
}
