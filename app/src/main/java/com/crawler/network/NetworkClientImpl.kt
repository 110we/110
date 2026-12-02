package com.crawler.network

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.crawler.domain.model.BodyType
import com.crawler.domain.model.HttpMethod
import com.crawler.domain.model.JsRenderingConfig
import com.crawler.domain.model.RequestConfig
import com.crawler.domain.model.WaitCondition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import timber.log.Timber
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.random.Random

@Singleton
class NetworkClientImpl @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: Context
) : NetworkClient {

    private val okHttpClient: OkHttpClient = buildOkHttpClient()
    private val jsRenderStrategy: JsRenderStrategy = JsRenderStrategy(context)
    private val domainRateLimiters = ConcurrentHashMap<String, RateLimiter>()
    override val dispatcher: CoroutineDispatcher = Dispatchers.IO

    override fun getStandardStrategy(): FetchStrategy {
        return StandardFetchStrategy(okHttpClient, this::getDomainRateLimiter)
    }

    override fun getJsRenderStrategy(config: JsRenderingConfig): FetchStrategy {
        return jsRenderStrategy.configure(config)
    }

    private fun getDomainRateLimiter(url: String): RateLimiter {
        val domain = try { java.net.URL(url).host } catch (_: Exception) { "default" }
        return domainRateLimiters.getOrPut(domain) { RateLimiter(DEFAULT_REQUESTS_PER_SECOND) }
    }

    private fun buildOkHttpClient(): OkHttpClient {
        val cookieJar = PersistentCookieJar()
        return OkHttpClient.Builder()
            .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .cookieJar(cookieJar)
            .addNetworkInterceptor(LoggingInterceptor())
            .addInterceptor { chain ->
                // 仅在请求未显式设置时才补默认头，避免覆盖任务里自定义的 User-Agent / Accept。
                val original = chain.request()
                val builder = original.newBuilder()
                if (original.header("Accept") == null) {
                    builder.header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                }
                if (original.header("Accept-Language") == null) {
                    builder.header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                }
                if (original.header("User-Agent") == null) {
                    builder.header("User-Agent", DEFAULT_USER_AGENT)
                }
                chain.proceed(builder.build())
            }
            .build()
    }

    private class LoggingInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            Timber.d("→ %s %s", request.method, request.url)
            val start = System.nanoTime()
            val response = chain.proceed(request)
            val elapsed = (System.nanoTime() - start) / 1_000_000
            Timber.d("← %d %s (%dms)", response.code, response.request.url, elapsed)
            return response
        }
    }

    private class PersistentCookieJar : CookieJar {
        private val cookieManager = CookieManager.getInstance()

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            // CookieManager.setCookie 一次只接受一条 Set-Cookie，必须逐条写入。
            cookies.forEach { cookieManager.setCookie(url.toString(), it.toString()) }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val cookieHeader = cookieManager.getCookie(url.toString()) ?: return emptyList()
            return cookieHeader.split("; ").mapNotNull { pair ->
                val parts = pair.split("=", limit = 2)
                if (parts.size == 2) {
                    Cookie.Builder()
                        .name(parts[0].trim())
                        .value(parts[1].trim())
                        .domain(url.host)
                        .path("/")
                        .build()
                } else null
            }
        }
    }

    private companion object {
        const val DEFAULT_REQUESTS_PER_SECOND = 2.0
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
    }
}

/** 挂起等待 OkHttp 调用完成；协程被取消时同步取消底层请求。 */
private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { runCatching { cancel() } }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            cont.resume(response) { response.close() }
        }
    })
}

private val RETRYABLE_STATUS = setOf(429, 500, 502, 503, 504)
private val EMPTY_BODY: RequestBody = ByteArray(0).toRequestBody(null)

class StandardFetchStrategy(
    private val client: OkHttpClient,
    private val getRateLimiter: (String) -> RateLimiter,
    private val maxRetries: Int = DEFAULT_MAX_RETRIES,
    private val jitterMaxMs: Long = DEFAULT_JITTER_MS
) : FetchStrategy {

    override suspend fun fetch(url: String, config: RequestConfig): FetchResponse {
        val request = try {
            buildRequest(url, config)
        } catch (e: IllegalArgumentException) {
            return FetchResponse.error(0, "Invalid request: ${e.message}", url)
        }

        // 尊重任务里的超时与重定向设置（newBuilder 共享连接池，开销很小）。
        val callClient = client.newBuilder()
            .callTimeout(config.timeoutSeconds.coerceIn(1, 300).toLong(), TimeUnit.SECONDS)
            .followRedirects(config.followRedirects)
            .followSslRedirects(config.followRedirects)
            .build()

        // 只对幂等的 GET 重试，避免重复提交 POST 等有副作用的请求。
        val canRetry = config.method == HttpMethod.GET

        for (attempt in 0..maxRetries) {
            getRateLimiter(url).acquire()
            if (jitterMaxMs > 0) delay(Random.nextLong(jitterMaxMs + 1))

            var retryDelayMs: Long? = null
            try {
                callClient.newCall(request).await().use { response ->
                    val finalUrl = response.request.url.toString()
                    if (response.isSuccessful) {
                        // peekBody 最多读取 MAX_BODY_BYTES，防止超大响应撑爆内存。
                        val body = response.peekBody(MAX_BODY_BYTES).string()
                        return FetchResponse.success(response.code, body, response.header("Content-Type"), finalUrl)
                    }
                    if (canRetry && attempt < maxRetries && response.code in RETRYABLE_STATUS) {
                        retryDelayMs = retryDelay(attempt, response.header("Retry-After"))
                    } else {
                        return FetchResponse.error(response.code, "HTTP ${response.code}", finalUrl)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (canRetry && attempt < maxRetries) {
                    retryDelayMs = retryDelay(attempt, null)
                } else {
                    Timber.e(e, "Fetch error for $url")
                    return FetchResponse.error(0, e.message ?: "Network error", url)
                }
            } catch (e: Exception) {
                Timber.e(e, "Fetch error for $url")
                return FetchResponse.error(0, e.message ?: "Unknown error", url)
            }

            retryDelayMs?.let {
                Timber.d("Retrying %s in %dms (attempt %d/%d)", url, it, attempt + 1, maxRetries)
                delay(it)
            }
        }
        return FetchResponse.error(0, "Unknown error", url)
    }

    /** 优先遵守服务端的 Retry-After（秒，封顶 30s），否则指数退避 1s / 2s / 4s…… */
    private fun retryDelay(attempt: Int, retryAfter: String?): Long {
        val fromHeader = retryAfter?.trim()?.toLongOrNull()?.let { (it * 1000).coerceIn(0, MAX_RETRY_DELAY_MS) }
        return fromHeader ?: (1000L shl attempt.coerceAtMost(5)).coerceAtMost(MAX_RETRY_DELAY_MS)
    }

    private fun buildRequest(url: String, config: RequestConfig): Request {
        val builder = Request.Builder().url(url)

        config.headers.forEach { (k, v) -> builder.header(k, v) }
        // 多个 Cookie 必须合并为一个请求头，逐个 addHeader 会发出多个 Cookie 头。
        if (config.cookies.isNotEmpty()) {
            builder.header("Cookie", config.cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
        }

        val body = createRequestBody(config)
        when (config.method) {
            HttpMethod.GET -> builder.get()
            HttpMethod.POST -> builder.post(body ?: EMPTY_BODY)
            HttpMethod.PUT -> builder.put(body ?: EMPTY_BODY)
            HttpMethod.PATCH -> builder.patch(body ?: EMPTY_BODY)
            HttpMethod.DELETE -> builder.delete(body)
        }

        // 仅当配置了自定义 UA 时才覆盖默认 UA
        config.userAgent?.let { builder.header("User-Agent", it) }
        return builder.build()
    }

    private fun createRequestBody(config: RequestConfig): RequestBody? {
        return when (config.bodyType) {
            BodyType.JSON -> config.body?.toRequestBody("application/json; charset=utf-8".toMediaType())
            BodyType.FORM -> config.body?.toRequestBody("application/x-www-form-urlencoded; charset=utf-8".toMediaType())
            BodyType.MULTIPART -> null // 需要特殊处理
            else -> null
        }
    }

    companion object {
        const val DEFAULT_MAX_RETRIES = 2
        const val DEFAULT_JITTER_MS = 700L
        private const val MAX_BODY_BYTES = 10L * 1024 * 1024
        private const val MAX_RETRY_DELAY_MS = 30_000L
    }
}

/**
 * 用 WebView 渲染页面后取回 DOM。
 *
 * [configure] 每次返回一个携带该次配置的新实例，但共享同一个并发闸门，
 * 避免旧实现里不同任务并发调用时互相覆盖同一份配置。
 */
class JsRenderStrategy private constructor(
    private val context: Context,
    private val config: JsRenderingConfig?,
    private val gate: Semaphore
) : FetchStrategy {

    constructor(context: Context) : this(context.applicationContext, null, Semaphore(MAX_CONCURRENT_RENDERS))

    fun configure(jsConfig: JsRenderingConfig): JsRenderStrategy = JsRenderStrategy(context, jsConfig, gate)

    override suspend fun fetch(url: String, requestConfig: RequestConfig): FetchResponse {
        val jsConfig = config ?: JsRenderingConfig(enabled = true)
        return gate.withPermit {
            // WebView 只能在主线程创建和使用。
            withContext(Dispatchers.Main.immediate) {
                val webView = JsRenderWebView(context)
                try {
                    webView.render(url, jsConfig, requestConfig)
                } finally {
                    webView.destroy()
                }
            }
        }
    }

    private companion object {
        const val MAX_CONCURRENT_RENDERS = 2
    }
}

class JsRenderWebView(context: Context) : WebView(context) {

    private var jsConfig: JsRenderingConfig = JsRenderingConfig(enabled = true)
    private var deferred: CompletableDeferred<FetchResponse>? = null
    private var finished = false
    private var requestedUrl: String = ""

    suspend fun render(url: String, jsConfig: JsRenderingConfig, requestConfig: RequestConfig): FetchResponse {
        this.jsConfig = jsConfig
        this.requestedUrl = url
        val result = CompletableDeferred<FetchResponse>()
        deferred = result
        setUp(jsConfig, requestConfig)

        if (requestConfig.headers.isEmpty()) loadUrl(url) else loadUrl(url, requestConfig.headers)

        val timeoutMs = jsConfig.timeoutSeconds.coerceIn(1, 120) * 1000L
        val response = withTimeoutOrNull(timeoutMs) { result.await() }
        if (response != null) return response

        // 超时：返回当前已渲染出的 DOM，而不是丢弃整次抓取。
        finished = true
        return FetchResponse.success(200, captureHtml(), "text/html", currentUrl())
    }

    private fun setUp(jsConfig: JsRenderingConfig, reqConfig: RequestConfig) {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.userAgentString = reqConfig.userAgent ?: "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36"

        // 阻塞资源加载
        if (jsConfig.blockResources.contains("image")) {
            settings.blockNetworkImage = true
        }

        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                startWaiting()
            }

            // 只有主文档失败才算整页失败；图片、脚本等子资源出错很常见，不应让整次抓取失败。
            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    fail(FetchResponse.error(0, "WebView error: ${error.description}", requestedUrl))
                }
            }

            override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (request?.isForMainFrame == true && errorResponse != null) {
                    val code = errorResponse.statusCode
                    fail(FetchResponse.error(code, "HTTP $code", requestedUrl))
                }
            }
        }

        webChromeClient = object : android.webkit.WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: android.webkit.ConsoleMessage): Boolean {
                Timber.d("WebView Console: ${consoleMessage.message()}")
                return super.onConsoleMessage(consoleMessage)
            }
        }
    }

    private fun startWaiting() {
        if (finished) return
        when (jsConfig.waitCondition) {
            // 简单等待一小段时间后认为网络空闲
            WaitCondition.NETWORK_IDLE -> postDelayed({ capture() }, NETWORK_IDLE_DELAY_MS)
            WaitCondition.SELECTOR -> {
                val selector = jsConfig.waitSelector
                if (selector.isNullOrBlank()) {
                    capture()
                } else {
                    // 用 JSON 编码防止选择器含单引号/特殊字符时注入任意 JS
                    poll("document.querySelector(${Json.encodeToString(selector)}) !== null")
                }
            }
            WaitCondition.SCRIPT -> {
                val script = jsConfig.waitScript
                if (script.isNullOrBlank()) capture() else poll(script)
            }
            // 等满超时时间，由 render() 的超时分支取回 DOM。
            WaitCondition.TIMEOUT -> Unit
        }
    }

    /** 轮询等待条件成立；整体超时由 render() 兜底。 */
    private fun poll(script: String) {
        if (finished) return
        evaluateJavascript(script) { value ->
            if (finished) return@evaluateJavascript
            if (value == "true") capture() else postDelayed({ poll(script) }, POLL_INTERVAL_MS)
        }
    }

    private fun capture() {
        if (finished) return
        finished = true
        evaluateJavascript(OUTER_HTML_SCRIPT) { value ->
            deferred?.complete(FetchResponse.success(200, decodeJsString(value), "text/html", currentUrl()))
        }
    }

    private fun fail(response: FetchResponse) {
        if (finished) return
        finished = true
        deferred?.complete(response)
    }

    private suspend fun captureHtml(): String = suspendCancellableCoroutine { cont ->
        evaluateJavascript(OUTER_HTML_SCRIPT) { value ->
            if (cont.isActive) cont.resume(decodeJsString(value))
        }
    }

    private fun currentUrl(): String = url ?: requestedUrl

    /** evaluateJavascript 返回的是 JSON 字符串字面量，必须按 JSON 解码（含 \uXXXX 转义）。 */
    private fun decodeJsString(value: String?): String {
        if (value.isNullOrEmpty() || value == "null") return ""
        return try {
            Json.decodeFromString<String>(value)
        } catch (_: Exception) {
            value
        }
    }

    private companion object {
        const val OUTER_HTML_SCRIPT = "document.documentElement.outerHTML"
        const val NETWORK_IDLE_DELAY_MS = 2000L
        const val POLL_INTERVAL_MS = 250L
    }
}
