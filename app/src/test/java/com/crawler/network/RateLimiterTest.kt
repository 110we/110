package com.crawler.network

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class RateLimiterTest {

    @Test
    fun `spaces consecutive acquisitions by expected interval`() = runTest {
        val limiter = RateLimiter(maxPerSecond = 2.0, nowMs = { currentTime })

        limiter.acquire()
        val first = currentTime
        limiter.acquire()
        val second = currentTime
        limiter.acquire()
        val third = currentTime

        assertThat(first).isEqualTo(0L)
        assertThat(second - first).isEqualTo(500L)
        assertThat(third - second).isEqualTo(500L)
    }

    @Test
    fun `non-positive rate disables throttling`() = runTest {
        val limiter = RateLimiter(maxPerSecond = 0.0, nowMs = { currentTime })

        limiter.acquire()
        limiter.acquire()
        limiter.acquire()

        assertThat(currentTime).isEqualTo(0L)
    }
}
