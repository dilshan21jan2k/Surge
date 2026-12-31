package com.surge.dm.engine

import com.surge.dm.data.Prefs
import kotlinx.coroutines.delay
import kotlin.math.min

/** One shared token bucket, so the speed limit applies to all downloads together. */
object RateLimiter {
    private var tokens = 0.0
    private var last = System.nanoTime()

    suspend fun acquire(bytes: Int) {
        val limit = Prefs.speedLimitKb.value * 1024.0
        if (limit <= 0) return
        val waitMs = synchronized(this) {
            val now = System.nanoTime()
            tokens = min(limit / 2, tokens + (now - last) / 1e9 * limit)
            last = now
            tokens -= bytes
            if (tokens >= 0) 0L else (-tokens * 1000 / limit).toLong()
        }
        if (waitMs > 0) delay(waitMs)
    }
}
