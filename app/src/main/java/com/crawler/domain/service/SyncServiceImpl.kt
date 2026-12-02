package com.crawler.domain.service

import com.crawler.data.entity.toJsonElement
import com.crawler.domain.model.AuthType
import com.crawler.domain.model.CrawlResult
import com.crawler.domain.model.PayloadFormat
import com.crawler.domain.model.SyncConfig
import com.crawler.domain.model.SyncResult
import com.crawler.domain.model.SyncService
import com.crawler.network.NetworkClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SyncServiceImpl constructor(
    @Suppress("UNUSED_PARAMETER") private val networkClient: NetworkClient?,
    private val httpClient: OkHttpClient = defaultOkHttpClient(),
    private val delayProvider: suspend (Long) -> Unit = { ms -> delay(ms) },
    private val maxRetries: Int = DEFAULT_MAX_RETRIES
) : SyncService {

    @Inject
    constructor(networkClient: NetworkClient) : this(
        networkClient = networkClient,
        httpClient = defaultOkHttpClient(),
        delayProvider = { ms -> delay(ms) },
        maxRetries = DEFAULT_MAX_RETRIES
    )

    private val json = Json { encodeDefaults = true }

    override suspend fun sync(results: List<CrawlResult>, config: SyncConfig): SyncResult {
        if (!config.enabled || config.endpoint.isBlank()) {
            return SyncResult(false, 0, "Sync not configured")
        }
        val parsedUrl = config.endpoint.trim().toHttpUrlOrNull()
            ?: return SyncResult(false, 0, "Invalid sync endpoint URL: ${config.endpoint}")

        if (results.isEmpty()) {
            return SyncResult(true, 0, null)
        }

        var syncedCount = 0
        var lastError: String? = null

        for (result in results) {
            var attempt = 0
            var success = false

            while (attempt < maxRetries && !success) {
                attempt++
                val outcome = try {
                    sendToServer(parsedUrl.toString(), result, config)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }

                if (outcome.isSuccess) {
                    syncedCount++
                    success = true
                } else {
                    lastError = outcome.exceptionOrNull()?.message ?: "Sync failed"
                    if (attempt < maxRetries) {
                        // Exponential backoff: 2s, 4s, 8s, 16s
                        val backoffMs = (2000L) shl (attempt - 1).coerceAtMost(4)
                        delayProvider(backoffMs)
                    }
                }
            }

            if (!success) {
                lastError = "Failed after $maxRetries retries: $lastError"
            }
        }

        return SyncResult(syncedCount == results.size, syncedCount, if (syncedCount == results.size) null else lastError)
    }

    private suspend fun sendToServer(
        endpoint: String,
        result: CrawlResult,
        config: SyncConfig
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val authHeader = buildAuthHeader(config)
        val requestBody = when (config.payloadFormat) {
            PayloadFormat.JSON -> {
                val payloadJson = json.encodeToString(buildJsonPayload(result))
                payloadJson.toRequestBody(JSON_MEDIA_TYPE)
            }
            PayloadFormat.FORM -> {
                val dataJson = json.encodeToString(result.data.toJsonElement())
                FormBody.Builder()
                    .add("task_id", result.taskId)
                    .add("url", result.url)
                    .add("data", dataJson)
                    .add("status", result.status.name)
                    .add("crawled_at", result.crawledAt.toString())
                    .add("error_message", result.errorMessage ?: "")
                    .build()
            }
        }

        val requestBuilder = Request.Builder()
            .url(endpoint)
            .post(requestBody)

        if (authHeader.isNotBlank()) {
            requestBuilder.header("Authorization", authHeader)
        }

        httpClient.newCall(requestBuilder.build()).execute().use { response ->
            if (response.isSuccessful) {
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException("HTTP ${response.code}: ${response.message}"))
            }
        }
    }

    internal fun buildAuthHeader(config: SyncConfig): String {
        return when (config.authType) {
            AuthType.BEARER -> {
                val token = config.credentials.password
                if (token.isBlank()) "" else "Bearer $token"
            }
            AuthType.API_KEY -> {
                val key = config.credentials.password
                if (key.isBlank()) "" else "ApiKey $key"
            }
            AuthType.BASIC -> {
                val credentials = "${config.credentials.username}:${config.credentials.password}"
                val encoded = Base64.getEncoder().encodeToString(credentials.toByteArray(StandardCharsets.UTF_8))
                "Basic $encoded"
            }
        }
    }

    internal fun buildJsonPayload(result: CrawlResult): JsonObject {
        return JsonObject(
            mapOf(
                "task_id" to JsonPrimitive(result.taskId),
                "url" to JsonPrimitive(result.url),
                "data" to result.data.toJsonElement(),
                "status" to JsonPrimitive(result.status.name),
                "crawled_at" to JsonPrimitive(result.crawledAt.toString()),
                "error_message" to JsonPrimitive(result.errorMessage ?: "")
            )
        )
    }

    companion object {
        private const val DEFAULT_MAX_RETRIES = 5
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private fun defaultOkHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build()
        }
    }
}
