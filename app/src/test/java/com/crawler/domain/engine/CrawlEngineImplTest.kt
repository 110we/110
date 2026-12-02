package com.crawler.domain.engine

import com.crawler.data.entity.toDomain
import com.crawler.data.entity.toEntity
import com.crawler.domain.model.CrawlStatus
import com.crawler.domain.model.CrawlTask
import com.crawler.domain.model.ExtractedData
import com.crawler.domain.model.ExtractionRule
import com.crawler.domain.model.JsRenderingConfig
import com.crawler.domain.model.RequestConfig
import com.crawler.domain.model.ResultStatus
import com.crawler.domain.model.SelectorType
import com.crawler.domain.model.UrlPatterns
import com.crawler.network.FetchResponse
import com.crawler.network.FetchStrategy
import com.crawler.network.NetworkClient
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class CrawlEngineImplTest {

    private class FakeNetworkClient(
        private val pages: Map<String, FetchResponse>
    ) : NetworkClient {
        val fetchedUrls = mutableListOf<String>()

        private val strategy = object : FetchStrategy {
            override suspend fun fetch(url: String, config: RequestConfig): FetchResponse {
                synchronized(fetchedUrls) { fetchedUrls.add(url) }
                return pages[url] ?: FetchResponse.error(404, "HTTP 404", url)
            }
        }

        override fun getStandardStrategy(): FetchStrategy = strategy
        override fun getJsRenderStrategy(config: JsRenderingConfig): FetchStrategy = strategy
        override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
    }

    private fun htmlPage(url: String, body: String): FetchResponse =
        FetchResponse.success(200, body, "text/html; charset=utf-8", url)

    private fun sampleTask(
        baseUrls: List<String>,
        urlPatterns: UrlPatterns = UrlPatterns(maxDepth = 1, maxPages = 10)
    ): CrawlTask = CrawlTask(
        id = "task-1",
        name = "Test Task",
        baseUrls = baseUrls,
        urlPatterns = urlPatterns,
        extractionRules = listOf(ExtractionRule("title", SelectorType.CSS, "h1")),
        requestConfig = RequestConfig(),
        scheduleConfig = null,
        jsRenderingConfig = null,
        syncConfig = null
    )

    @Test
    fun `discovers same-host links within maxDepth and persists all results`() = runTest {
        val network = FakeNetworkClient(
            mapOf(
                "https://example.com/" to htmlPage(
                    "https://example.com/",
                    """
                    <html><body>
                        <h1>Home</h1>
                        <a href="/a">A</a>
                        <a href="/skip">Skip</a>
                        <a href="https://other.com/ext">External</a>
                    </body></html>
                    """.trimIndent()
                ),
                "https://example.com/a" to htmlPage(
                    "https://example.com/a",
                    """<html><body><h1>Page A</h1><a href="/deep">Deep</a></body></html>"""
                ),
                "https://example.com/deep" to htmlPage(
                    "https://example.com/deep",
                    """<html><body><h1>Deep</h1></body></html>"""
                )
            )
        )
        val saved = mutableListOf<ExtractedData>()
        val sink = object : ResultSink {
            override suspend fun save(taskId: String, result: ExtractedData) {
                synchronized(saved) { saved.add(result) }
            }
        }
        val engine = CrawlEngineImpl(ExtractionEngineImpl(), network, sink, maxConcurrency = 2)
        val task = sampleTask(
            baseUrls = listOf("https://example.com/"),
            urlPatterns = UrlPatterns(
                excludePatterns = listOf("/skip$"),
                maxDepth = 1,
                maxPages = 10
            )
        )

        val summary = engine.execute(task) {}

        assertThat(summary.status).isEqualTo(CrawlStatus.COMPLETED)
        assertThat(summary.totalPages).isEqualTo(2)
        assertThat(summary.totalItems).isEqualTo(2L)
        assertThat(summary.totalErrors).isEqualTo(0)
        assertThat(network.fetchedUrls).containsExactly(
            "https://example.com/",
            "https://example.com/a"
        )
        assertThat(saved.map { it.url }).containsExactly(
            "https://example.com/",
            "https://example.com/a"
        )
    }

    @Test
    fun `respects maxPages limit across discovered links`() = runTest {
        val network = FakeNetworkClient(
            mapOf(
                "https://example.com/" to htmlPage(
                    "https://example.com/",
                    """<html><body><h1>Root</h1><a href="/1">1</a><a href="/2">2</a><a href="/3">3</a></body></html>"""
                ),
                "https://example.com/1" to htmlPage("https://example.com/1", "<h1>One</h1>"),
                "https://example.com/2" to htmlPage("https://example.com/2", "<h1>Two</h1>"),
                "https://example.com/3" to htmlPage("https://example.com/3", "<h1>Three</h1>")
            )
        )
        val engine = CrawlEngineImpl(ExtractionEngineImpl(), network, maxConcurrency = 2)
        val task = sampleTask(
            baseUrls = listOf("https://example.com/"),
            urlPatterns = UrlPatterns(maxDepth = 2, maxPages = 2)
        )

        val summary = engine.execute(task) {}

        assertThat(summary.totalPages).isEqualTo(2)
        assertThat(network.fetchedUrls).hasSize(2)
    }

    @Test
    fun `returns FAILED when every attempted page fails`() = runTest {
        val network = FakeNetworkClient(emptyMap())
        val saved = mutableListOf<ExtractedData>()
        val sink = object : ResultSink {
            override suspend fun save(taskId: String, result: ExtractedData) {
                saved.add(result)
            }
        }
        val engine = CrawlEngineImpl(ExtractionEngineImpl(), network, sink)
        val task = sampleTask(baseUrls = listOf("https://example.com/missing"))

        val summary = engine.execute(task) {}

        assertThat(summary.status).isEqualTo(CrawlStatus.FAILED)
        assertThat(summary.totalPages).isEqualTo(0)
        assertThat(summary.totalErrors).isEqualTo(1)
        assertThat(saved).hasSize(1)
        assertThat(saved.first().status).isEqualTo(ResultStatus.ERROR)
    }

    @Test
    fun `ExtractedData entity round trip preserves unquoted strings`() {
        val extracted = ExtractedData(
            url = "https://example.com/",
            data = mapOf("title" to "Hello", "count" to 3, "tags" to listOf("a", "b")),
            status = ResultStatus.SUCCESS,
            errorMessage = null
        )

        val domain = extracted.toEntity("task-1").toDomain()

        assertThat(domain.taskId).isEqualTo("task-1")
        assertThat(domain.data["title"]).isEqualTo("Hello")
        assertThat(domain.data["count"]).isEqualTo("3")
    }
}
