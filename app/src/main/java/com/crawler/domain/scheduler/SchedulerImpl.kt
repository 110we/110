package com.crawler.domain.scheduler

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.crawler.background.CrawlWorker
import com.crawler.domain.model.CrawlTask
import com.crawler.domain.model.ScheduleConfig
import com.crawler.domain.model.ScheduleInfo
import com.crawler.domain.model.ScheduleType
import com.crawler.domain.model.Scheduler
import kotlinx.datetime.Instant
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SchedulerImpl @Inject constructor(
    private val context: Context
) : Scheduler {

    private val workManager = WorkManager.getInstance(context)

    override suspend fun schedule(task: CrawlTask): Result<ScheduleInfo> {
        val scheduleConfig = task.scheduleConfig ?: return Result.failure(Exception("No schedule config"))
        if (!scheduleConfig.enabled) {
            cancel(task.id)
            return Result.success(ScheduleInfo(null, uniqueWorkName(task.id)))
        }

        val workName = uniqueWorkName(task.id)
        val workRequest = when (scheduleConfig.type) {
            ScheduleType.ONCE -> buildOneTimeWork(task, scheduleConfig)
            ScheduleType.DAILY -> buildPeriodicWork(task, 24, TimeUnit.HOURS)
            ScheduleType.WEEKLY -> buildPeriodicWork(task, 7, TimeUnit.DAYS)
            ScheduleType.MONTHLY -> buildPeriodicWork(task, 30, TimeUnit.DAYS)
            ScheduleType.CUSTOM -> buildCronWork(task, scheduleConfig)
        }

        return try {
            // 使用稳定的 task 维度唯一名，确保 cancel(taskId) 与 reschedule(task) 能准确替换/取消
            when (workRequest) {
                is OneTimeWorkRequest ->
                    workManager.enqueueUniqueWork(workName, ExistingWorkPolicy.REPLACE, workRequest)
                is PeriodicWorkRequest ->
                    workManager.enqueueUniquePeriodicWork(workName, ExistingPeriodicWorkPolicy.UPDATE, workRequest)
                else -> throw IllegalArgumentException("Unknown work request type")
            }
            val nextRun = CronScheduleCalculator.nextRun(scheduleConfig)
            Result.success(ScheduleInfo(nextRun, workName))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override fun cancel(taskId: String) {
        workManager.cancelUniqueWork(uniqueWorkName(taskId))
        workManager.cancelUniqueWork(taskId)
    }

    override suspend fun reschedule(task: CrawlTask) {
        cancel(task.id)
        schedule(task)
    }

    override suspend fun getNextRun(taskId: String): Instant? {
        return null
    }

    private fun buildOneTimeWork(task: CrawlTask, config: ScheduleConfig): OneTimeWorkRequest {
        val delay = CronScheduleCalculator.initialDelayMs(config)
        return OneTimeWorkRequestBuilder<CrawlWorker>()
            .setInputData(workDataOf("task_id" to task.id))
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setConstraints(buildConstraints())
            .build()
    }

    private fun buildPeriodicWork(
        task: CrawlTask,
        interval: Long,
        unit: TimeUnit
    ): PeriodicWorkRequest {
        return PeriodicWorkRequestBuilder<CrawlWorker>(interval, unit)
            .setInputData(workDataOf("task_id" to task.id))
            .setConstraints(buildConstraints())
            .build()
    }

    private fun buildCronWork(task: CrawlTask, config: ScheduleConfig): OneTimeWorkRequest {
        // Cron 通过一次性任务触发，并在 CrawlWorker 执行结束后按下次时间自动重调度
        val delay = CronScheduleCalculator.initialDelayMs(config)
        return OneTimeWorkRequestBuilder<CrawlWorker>()
            .setInputData(workDataOf("task_id" to task.id, "cron" to (config.cronExpression ?: "")))
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setConstraints(buildConstraints())
            .build()
    }

    private fun buildConstraints(): Constraints {
        return Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresCharging(false)
            .setRequiresBatteryNotLow(true)
            .build()
    }

    companion object {
        fun uniqueWorkName(taskId: String): String = "crawl_task_$taskId"
    }
}
