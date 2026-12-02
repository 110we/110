package com.crawler.domain.engine

import com.crawler.domain.model.*
import com.crawler.network.FetchStrategy
import com.crawler.network.NetworkClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.jsoup.Jsoup
import timber.log.Timber
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * 爬取引擎。
 *
 * - 从 `baseUrls` 出发做按层（BFS）的链接发现，遵守 `UrlPatterns` 的 `maxDepth` / `maxPages` /
 *   包含与排除正则。种子 URL 总是会被抓取，模式只作用于新发现的链接。
 * - 未配置包含模式时，只跟进与种子同主机的链接，避免无意中爬到全网。
 * - 同一层内的页面最多并发 [maxConcurrency] 个；按域名的限速在网络层完成。
 * - 每个 URL 处理完后（成功或失败）都会交给 [resultSink] 落地。
 */
class CrawlEngineImpl(
    private val extractionEngine: ExtractionEngine,
    private val networkClient: NetworkClient,
    private val resultSink: ResultSink? = null,
    private val maxConcurrency: Int = DEFAULT_CONCURRENCY
) : CrawlEngine {

    override suspend fun execute(
        task: CrawlTask,
        progressListener: (CrawlProgress) -> Unit
    ): CrawlResultSummary = coroutineScope {
        val startTime = System.currentTimeMillis()
        val pagesCrawled = AtomicInteger()
        val itemsExtracted = AtomicLong()
        val errors = AtomicInteger()
        val attempted = AtomicInteger()

        val patterns = task.urlPatterns
        val maxPages = patterns.maxPages.coerceAtLeast(1)
        val maxDepth = patterns.maxDepth.coerceAtLeast(0)
        val includes = compilePatterns(patterns.includePatterns)
        val excludes = compilePatterns(patterns.excludePatterns)

        val seeds = task.baseUrls.map { stripFragment(it.trim()) }.filter { it.isNotEmpty() }.distinct()
        val allowedHosts = seeds.mapNotNull { hostOf(it) }.toSet()
        val visited: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val fetchStrategy = getFetchStrategy(task.jsRenderingConfig)
        val gate = Semaphore(maxConcurrency.coerceAtLeast(1))

        fun progress(url: String, status: CrawlStatus) = CrawlProgress(
            taskId = task.id,
            currentUrl = url,
            pagesCrawled = pagesCrawled.get(),
            itemsExtracted = itemsExtracted.get(),
            errors = errors.get(),
            elapsedMs = System.currentTimeMillis() - startTime,
            status = status
        )

        fun isAllowed(link: String): Boolean {
            val scheme = link.substringBefore(':', "").lowercase()
            if (scheme != "http" && scheme != "https") return false
            if (excludes.any { it.containsMatchIn(link) }) return false
            return if (includes.isNotEmpty()) {
                includes.any { it.containsMatchIn(link) }
            } else {
                hostOf(link)?.let { it in allowedHosts } == true
            }
        }

        var frontier = ArrayList<String>()
        for (seed in seeds) {
            if (frontier.size >= maxPages) break
            if (visited.add(seed)) frontier.add(seed)
        }

        var depth = 0
        while (frontier.isNotEmpty()) {
            val discoverLinks = depth < maxDepth
            val discovered = frontier.map { url ->
                async {
                    gate.withPermit {
                        attempted.incrementAndGet()
                        progressListener(progress(url, CrawlStatus.RUNNING))
                        val outcome = crawlOne(task, url, fetchStrategy, discoverLinks)
                        if (outcome.data.status == ResultStatus.ERROR) {
                            errors.incrementAndGet()
                        } else {
                            pagesCrawled.incrementAndGet()
                            if (outcome.data.data.isNotEmpty()) itemsExtracted.incrementAndGet()
                        }
                        persist(task.id, outcome.data)
                        outcome.links
                    }
                }
            }.awaitAll().flatten()

            if (!discoverLinks) break
            val remaining = maxPages - visited.size
            if (remaining <= 0) break

            val next = ArrayList<String>()
            for (link in discovered) {
                if (next.size >= remaining) break
                if (isAllowed(link) && visited.add(link)) next.add(link)
            }
            frontier = next
            depth++
        }

        val attemptedCount = attempted.get()
        val status = if (attemptedCount > 0 && pagesCrawled.get() == 0) {
            CrawlStatus.FAILED
        } else {
            CrawlStatus.COMPLETED
        }
        progressListener(progress("", status))

        CrawlResultSummary(
            totalPages = pagesCrawled.get(),
            totalItems = itemsExtracted.get(),
            totalErrors = errors.get(),
            status = status
        )
    }

    override suspend fun executeSingle(url: String, rules: List<ExtractionRule>): ExtractedData {
        val response = getFetchStrategy(null).fetch(url, RequestConfig())
        return if (response.isSuccess) {
            val extracted = extractFrom(response.contentType, response.body, rules)
            ExtractedData(
                url = url,
                data = extracted,
                status = if (extracted.isNotEmpty()) ResultStatus.SUCCESS else ResultStatus.PARTIAL,
                errorMessage = if (extracted.isEmpty()) "No data extracted" else null
            )
        } else {
            ExtractedData(
                url = url,
                data = emptyMap(),
                status = ResultStatus.ERROR,
                errorMessage = response.errorMessage
            )
        }
    }

    private class PageOutcome(val data: ExtractedData, val links: List<String>)

    private suspend fun crawlOne(
        task: CrawlTask,
        url: String,
        strategy: FetchStrategy,
        discoverLinks: Boolean
    ): PageOutcome {
        return try {
            val response = strategy.fetch(url, task.requestConfig)
            if (!response.isSuccess) {
                return PageOutcome(
                    ExtractedData(url, emptyMap(), ResultStatus.ERROR, response.errorMessage),
                    emptyList()
                )
            }
            val extracted = extractFrom(response.contentType, response.body, task.extractionRules)
            val links = if (discoverLinks && !isJson(response.contentType)) {
                extractLinks(response.body, response.finalUrl.ifBlank { url })
            } else {
                emptyList()
            }
            val data = ExtractedData(
                url = url,
                data = extracted,
                status = if (extracted.isNotEmpty()) ResultStatus.SUCCESS else ResultStatus.PARTIAL,
                errorMessage = if (extracted.isEmpty()) "No data extracted" else null
            )
            PageOutcome(data, links)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Error crawling $url")
            PageOutcome(ExtractedData(url, emptyMap(), ResultStatus.ERROR, e.message), emptyList())
        }
    }

    private fun extractFrom(contentType: String?, body: String, rules: List<ExtractionRule>): Map<String, Any> =
        if (isJson(contentType)) extractionEngine.extractJson(body, rules) else extractionEngine.extract(body, rules)

    private fun isJson(contentType: String?): Boolean = contentType?.contains("application/json") == true

    private fun extractLinks(html: String, baseUrl: String): List<String> =
        Jsoup.parse(html, baseUrl)
            .select("a[href]")
            .asSequence()
            .map { stripFragment(it.attr("abs:href").trim()) }
            .filter { it.isNotEmpty() }
            .take(MAX_LINKS_PER_PAGE)
            .toList()

    private suspend fun persist(taskId: String, data: ExtractedData) {
        val sink = resultSink ?: return
        try {
            sink.save(taskId, data)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "Failed to persist result for ${data.url}")
        }
    }

    private fun getFetchStrategy(jsConfig: JsRenderingConfig?): FetchStrategy =
        if (jsConfig?.enabled == true) {
            networkClient.getJsRenderStrategy(jsConfig)
        } else {
            networkClient.getStandardStrategy()
        }

    private fun compilePatterns(patterns: List<String>): List<Regex> =
        patterns.map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull {
            try {
                Regex(it)
            } catch (e: Exception) {
                Timber.w("Ignoring invalid URL pattern: $it")
                null
            }
        }

    private fun stripFragment(url: String): String = url.substringBefore('#')

    private fun hostOf(url: String): String? =
        try {
            URI(url).host?.lowercase()
        } catch (e: Exception) {
            null
        }

    companion object {
        const val DEFAULT_CONCURRENCY = 3
        private const val MAX_LINKS_PER_PAGE = 2000
    }
}
