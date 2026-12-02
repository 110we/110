package com.crawler.background

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.crawler.data.history.CrawlHistoryEntity
import com.crawler.data.repository.ResultRepository
import com.crawler.data.repository.TaskRepository
import com.crawler.domain.model.CrawlEngine
import com.crawler.domain.model.CrawlProgress
import com.crawler.domain.model.CrawlStatus
import com.crawler.domain.model.Scheduler
import com.crawler.domain.repository.AdbRepository
import com.crawler.domain.repository.HistoryRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import timber.log.Timber

@HiltWorker
class CrawlWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val taskRepository: TaskRepository,
    private val resultRepository: ResultRepository,
    private val crawlEngine: CrawlEngine,
    private val adbRepository: AdbRepository,
    private val historyRepository: HistoryRepository,
    private val scheduler: Scheduler
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val taskId = inputData.getString("task_id") ?: return Result.failure()
        val cronExpression = inputData.getString("cron") ?: ""

        val task = taskRepository.getById(taskId)?.toDomain()
            ?: return Result.failure()

        // 若任务需要读取受保护数据目录，则通过 ADB 前置检查授权状态
        val adbReady = adbRepository.isShizukuAuthorized || adbRepository.isRootAvailable

        // 记录执行历史（开始）
        val historyId = historyRepository.recordStart(
            taskId = task.id,
            taskName = task.name,
            triggerType = if (cronExpression.isNotBlank()) "SCHEDULED" else "MANUAL"
        )

        val summary = try {
            crawlEngine.execute(task) { progress ->
                // 上报进度到 WorkManager
                setProgressAsync(workDataOf(
                    "pages" to progress.pagesCrawled,
                    "items" to progress.itemsExtracted,
                    "errors" to progress.errors,
                    "adb_ready" to adbReady
                ))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "CrawlWorker failed for task ${task.id}")
            historyRepository.recordCompletion(
                historyId = historyId,
                status = CrawlHistoryEntity.STATUS_FAILED,
                pagesCrawled = 0,
                itemsExtracted = 0,
                errors = 1
            )
            if (cronExpression.isNotBlank()) {
                rescheduleCron(task)
            }
            return Result.retry()
        }

        // 记录执行历史（完成）
        val finalStatus = when (summary.status) {
            CrawlStatus.COMPLETED -> CrawlHistoryEntity.STATUS_COMPLETED
            CrawlStatus.FAILED -> CrawlHistoryEntity.STATUS_FAILED
            else -> CrawlHistoryEntity.STATUS_STOPPED
        }
        historyRepository.recordCompletion(
            historyId = historyId,
            status = finalStatus,
            pagesCrawled = summary.totalPages,
            itemsExtracted = summary.totalItems,
            errors = summary.totalErrors
        )

        // 爬取完成且开启了自动同步时，触发后台同步任务
        if (summary.status == CrawlStatus.COMPLETED &&
            task.syncConfig?.enabled == true &&
            task.syncConfig.syncOnComplete
        ) {
            SyncWorker.enqueue(applicationContext, task.id)
        }

        // 如果是 cron 任务且仍启用，按表达式自动调度下一次执行
        if (cronExpression.isNotBlank()) {
            rescheduleCron(task)
        }

        return if (summary.status == CrawlStatus.COMPLETED) {
            Result.success()
        } else {
            Result.retry()
        }
    }

    private suspend fun rescheduleCron(task: com.crawler.domain.model.CrawlTask) {
        val schedule = task.scheduleConfig ?: return
        if (!schedule.enabled || schedule.cronExpression.isNullOrBlank()) return
        scheduler.schedule(task).onFailure { err ->
            Timber.w(err, "Failed to reschedule cron task ${task.id}")
        }
    }
}

// TaskEntity 扩展函数
internal fun com.crawler.data.entity.CrawlTaskEntity.toDomain(): com.crawler.domain.model.CrawlTask {
    return com.crawler.domain.model.CrawlTask(
        id = id,
        name = name,
        baseUrls = baseUrls,
        urlPatterns = com.crawler.domain.model.UrlPatterns(
            includePatterns = urlPatterns.includePatterns,
            excludePatterns = urlPatterns.excludePatterns,
            maxDepth = urlPatterns.maxDepth,
            maxPages = urlPatterns.maxPages
        ),
        extractionRules = extractionRules.map { it.toDomain() },
        requestConfig = requestConfig.toDomain(),
        scheduleConfig = scheduleConfig?.toDomain(),
        jsRenderingConfig = jsRenderingConfig?.toDomain(),
        syncConfig = syncConfig?.toDomain(),
        createdAt = kotlinx.datetime.Instant.fromEpochMilliseconds(createdAt),
        updatedAt = kotlinx.datetime.Instant.fromEpochMilliseconds(updatedAt)
    )
}

internal fun com.crawler.data.entity.ExtractionRuleEntity.toDomain(): com.crawler.domain.model.ExtractionRule {
    return com.crawler.domain.model.ExtractionRule(
        fieldName = fieldName,
        selectorType = com.crawler.domain.model.SelectorType.valueOf(selectorType.name),
        expression = expression,
        attribute = attribute,
        multiple = com.crawler.domain.model.MultipleStrategy.valueOf(multiple.name),
        joinDelimiter = joinDelimiter,
        postProcessors = postProcessors.map { it.toDomain() }
    )
}

internal fun com.crawler.data.entity.PostProcessorEntity.toDomain(): com.crawler.domain.model.PostProcessor {
    return when (this) {
        is com.crawler.data.entity.PostProcessorEntity.Trim -> com.crawler.domain.model.PostProcessor.Trim(enabled)
        is com.crawler.data.entity.PostProcessorEntity.RegexReplace -> com.crawler.domain.model.PostProcessor.RegexReplace(pattern, replacement)
        is com.crawler.data.entity.PostProcessorEntity.TypeConversion -> com.crawler.domain.model.PostProcessor.TypeConversion(
            com.crawler.domain.model.PostProcessor.DataType.valueOf(targetType.name)
        )
    }
}

internal fun com.crawler.data.entity.RequestConfigEntity.toDomain(): com.crawler.domain.model.RequestConfig {
    return com.crawler.domain.model.RequestConfig(
        method = com.crawler.domain.model.HttpMethod.valueOf(method.name),
        headers = headers,
        cookies = cookies,
        body = body,
        bodyType = com.crawler.domain.model.BodyType.valueOf(bodyType.name),
        timeoutSeconds = timeoutSeconds,
        followRedirects = followRedirects,
        maxRedirects = maxRedirects,
        userAgent = userAgent
    )
}

internal fun com.crawler.data.entity.ScheduleConfigEntity.toDomain(): com.crawler.domain.model.ScheduleConfig {
    return com.crawler.domain.model.ScheduleConfig(
        type = com.crawler.domain.model.ScheduleType.valueOf(type.name),
        cronExpression = cronExpression,
        timeOfDay = timeOfDay,
        dayOfWeek = dayOfWeek,
        dayOfMonth = dayOfMonth,
        enabled = enabled
    )
}

internal fun com.crawler.data.entity.JsRenderingConfigEntity.toDomain(): com.crawler.domain.model.JsRenderingConfig {
    return com.crawler.domain.model.JsRenderingConfig(
        enabled = enabled,
        waitCondition = com.crawler.domain.model.WaitCondition.valueOf(waitCondition.name),
        waitSelector = waitSelector,
        waitScript = waitScript,
        timeoutSeconds = timeoutSeconds,
        blockResources = blockResources
    )
}

internal fun com.crawler.data.entity.SyncConfigEntity.toDomain(): com.crawler.domain.model.SyncConfig {
    return com.crawler.domain.model.SyncConfig(
        enabled = enabled,
        endpoint = endpoint,
        authType = com.crawler.domain.model.AuthType.valueOf(authType.name),
        credentials = com.crawler.domain.model.EncryptedCredentials(credentials.username, credentials.password),
        payloadFormat = com.crawler.domain.model.PayloadFormat.valueOf(payloadFormat.name),
        syncOnComplete = syncOnComplete
    )
}