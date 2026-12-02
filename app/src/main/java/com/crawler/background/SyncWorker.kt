package com.crawler.background

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.crawler.data.entity.toDomain
import com.crawler.data.repository.ResultRepository
import com.crawler.data.repository.TaskRepository
import com.crawler.domain.model.SyncService
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import timber.log.Timber
import java.util.concurrent.TimeUnit

@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val taskRepository: TaskRepository,
    private val resultRepository: ResultRepository,
    private val syncService: SyncService
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val taskId = inputData.getString(KEY_TASK_ID) ?: return Result.failure()

        val task = taskRepository.getById(taskId)?.toDomain()
            ?: return Result.failure()

        val syncConfig = task.syncConfig ?: return Result.success()
        if (!syncConfig.enabled || syncConfig.endpoint.isBlank()) return Result.success()

        val unsynced = resultRepository.getUnsyncedByTaskId(taskId, limit = 1000)
        if (unsynced.isEmpty()) return Result.success()

        val domainResults = unsynced.map { it.toDomain() }
        val syncResult = syncService.sync(domainResults, syncConfig)

        if (syncResult.success) {
            val now = System.currentTimeMillis()
            for (entity in unsynced) {
                resultRepository.update(entity.copy(syncedAt = now))
            }
            return Result.success()
        }

        Timber.w("SyncWorker failed for task $taskId: ${syncResult.errorMessage}")
        return if (runAttemptCount < 3) Result.retry() else Result.failure()
    }

    companion object {
        const val KEY_TASK_ID = "task_id"

        fun enqueue(context: Context, taskId: String) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(constraints)
                .setInputData(workDataOf(KEY_TASK_ID to taskId))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag("sync_$taskId")
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "sync_task_$taskId",
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
