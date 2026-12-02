package com.crawler.domain.service

import com.crawler.domain.model.AuthType
import com.crawler.domain.model.CrawlResult
import com.crawler.domain.model.EncryptedCredentials
import com.crawler.domain.model.PayloadFormat
import com.crawler.domain.model.ResultStatus
import com.crawler.domain.model.SyncConfig
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Instant
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SyncServiceImplTest {

    private fun sampleResult(id: String = "r1") = CrawlResult(
        id = id,
        taskId = "t1",
        url = "https://example.com/item/1",
        data = mapOf("title" to "Hello", "count" to 42, "tags" to listOf("a", "b")),
        status = ResultStatus.SUCCESS,
        errorMessage = null,
        crawledAt = Instant.fromEpochMilliseconds(1_700_000_000_000L)
    )

    private fun mockClient(handler: (okhttp3.Request, String) -> Pair<Int, String>): OkHttpClient {
        val interceptor = Interceptor { chain ->
            val req = chain.request()
            val buf = Buffer()
            req.body?.writeTo(buf)
            val bodyStr = buf.readUtf8()
            val (code, respBody) = handler(req, bodyStr)
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message(if (code in 200..299) "OK" else "Error")
                .body(respBody.toResponseBody("application/json".toMediaType()))
                .build()
        }
        return OkHttpClient.Builder().addInterceptor(interceptor).build()
    }

    @Test
    fun `disabled config returns failure without network call`() = runTest {
        val service = SyncServiceImpl(networkClient = null, delayProvider = {})
        val config = SyncConfig(
            enabled = false,
            endpoint = "https://api.example.com/ingest",
            credentials = EncryptedCredentials("", "tok")
        )
        val res = service.sync(listOf(sampleResult()), config)
        assertFalse(res.success)
        assertEquals(0, res.syncedCount)
    }

    @Test
    fun `invalid endpoint URL returns descriptive error`() = runTest {
        val service = SyncServiceImpl(networkClient = null, delayProvider = {})
        val config = SyncConfig(
            enabled = true,
            endpoint = "not-a-valid-url",
            credentials = EncryptedCredentials("", "tok")
        )
        val res = service.sync(listOf(sampleResult()), config)
        assertFalse(res.success)
        assertTrue(res.errorMessage?.contains("Invalid sync endpoint URL") == true)
    }

    @Test
    fun `sync posts JSON payload to endpoint without trailing slash and sends Bearer header`() = runTest {
        var capturedUrl = ""
        var capturedAuth = ""
        var capturedBody = ""

        val client = mockClient { req, body ->
            capturedUrl = req.url.toString()
            capturedAuth = req.header("Authorization") ?: ""
            capturedBody = body
            200 to """{"ok":true}"""
        }

        val service = SyncServiceImpl(networkClient = null, httpClient = client, delayProvider = {})
        val config = SyncConfig(
            enabled = true,
            endpoint = "https://api.example.com/v1/ingest",
            authType = AuthType.BEARER,
            credentials = EncryptedCredentials("", "secret-token"),
            payloadFormat = PayloadFormat.JSON
        )

        val res = service.sync(listOf(sampleResult()), config)
        assertTrue(res.success)
        assertEquals(1, res.syncedCount)
        assertNull(res.errorMessage)
        assertEquals("https://api.example.com/v1/ingest", capturedUrl)
        assertEquals("Bearer secret-token", capturedAuth)
        assertTrue(capturedBody.contains("\"task_id\":\"t1\""))
        assertTrue(capturedBody.contains("\"title\":\"Hello\""))
        assertTrue(capturedBody.contains("\"count\":42"))
    }

    @Test
    fun `sync supports Basic auth and FORM payload`() = runTest {
        var capturedAuth = ""
        var capturedBody = ""

        val client = mockClient { req, body ->
            capturedAuth = req.header("Authorization") ?: ""
            capturedBody = body
            201 to ""
        }

        val service = SyncServiceImpl(networkClient = null, httpClient = client, delayProvider = {})
        val config = SyncConfig(
            enabled = true,
            endpoint = "https://api.example.com/form",
            authType = AuthType.BASIC,
            credentials = EncryptedCredentials("alice", "s3cr3t"),
            payloadFormat = PayloadFormat.FORM
        )

        val res = service.sync(listOf(sampleResult()), config)
        assertTrue(res.success)
        assertEquals("Basic YWxpY2U6czNjcjN0", capturedAuth)
        assertTrue(capturedBody.contains("task_id=t1"))
    }

    @Test
    fun `retries with exponential backoff and does not sleep after final failure`() = runTest {
        var attempts = 0
        val recordedDelays = mutableListOf<Long>()

        val client = mockClient { _, _ ->
            attempts++
            503 to "unavailable"
        }

        val service = SyncServiceImpl(
            networkClient = null,
            httpClient = client,
            delayProvider = { recordedDelays.add(it) },
            maxRetries = 3
        )
        val config = SyncConfig(
            enabled = true,
            endpoint = "https://api.example.com/ingest",
            authType = AuthType.API_KEY,
            credentials = EncryptedCredentials("", "k1")
        )

        val res = service.sync(listOf(sampleResult()), config)
        assertFalse(res.success)
        assertEquals(0, res.syncedCount)
        assertEquals(3, attempts)
        // 3 attempts -> 2 backoff delays (2s, 4s), no sleep after final attempt
        assertEquals(listOf(2000L, 4000L), recordedDelays)
    }
}
