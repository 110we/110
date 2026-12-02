package com.crawler.data.service

import com.crawler.data.entity.CrawlResultEntity
import com.crawler.data.entity.CrawlTaskEntity
import com.crawler.data.repository.ResultRepository
import com.crawler.data.repository.TaskRepository
import com.crawler.data.security.ArchiveCrypto
import com.crawler.domain.service.FullBackupData
import com.crawler.domain.service.TaskBackupService
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
private data class BackupArchivePayload(
    val version: Int = 1,
    val createdAt: Long = System.currentTimeMillis(),
    val tasks: List<CrawlTaskEntity> = emptyList(),
    val results: List<CrawlResultEntity> = emptyList()
)

@Singleton
class TaskBackupServiceImpl constructor(
    private val taskRepository: TaskRepository,
    private val resultRepository: ResultRepository,
    private val encryptor: (String) -> String = ArchiveCrypto::encrypt,
    private val decryptor: (String) -> String = ArchiveCrypto::decrypt
) : TaskBackupService {

    @Inject
    constructor(
        taskRepository: TaskRepository,
        resultRepository: ResultRepository
    ) : this(taskRepository, resultRepository, ArchiveCrypto::encrypt, ArchiveCrypto::decrypt)

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override suspend fun exportTasks(): Result<String> {
        return try {
            val entities = taskRepository.exportTasks()
            val jsonStr = json.encodeToString(entities)
            Result.success(jsonStr)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun importTasks(jsonContent: String): Result<Int> {
        return try {
            val tasks = json.decodeFromString<List<CrawlTaskEntity>>(jsonContent)
            val newIds = taskRepository.importTasks(tasks)
            Result.success(newIds.size)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun exportFullBackup(includeResults: Boolean): Result<FullBackupData> {
        return try {
            val tasks = taskRepository.exportTasks()
            val results = if (includeResults) {
                resultRepository.getTotal()
            } else {
                emptyList()
            }
            val now = System.currentTimeMillis()
            val payload = json.encodeToString(
                BackupArchivePayload(
                    version = 1,
                    createdAt = now,
                    tasks = tasks,
                    results = results
                )
            )
            val encrypted = encryptor(payload)
            Result.success(
                FullBackupData(
                    createdAt = now,
                    encryptedPayload = encrypted,
                    tasksCount = tasks.size,
                    resultsCount = results.size
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun restoreFullBackup(data: FullBackupData): Result<Int> {
        return try {
            val payloadStr = decryptor(data.encryptedPayload)
            val archive = json.decodeFromString<BackupArchivePayload>(payloadStr)
            val newIds = taskRepository.importTasks(archive.tasks)
            // 将旧 taskId 映射到导入后生成的新 UUID，避免恢复结果成为孤立记录
            val idMapping = archive.tasks.zip(newIds).associate { (oldTask, newId) -> oldTask.id to newId }
            val remappedResults = archive.results.mapNotNull { result ->
                val mappedTaskId = idMapping[result.taskId] ?: return@mapNotNull null
                result.copy(
                    id = UUID.randomUUID().toString(),
                    taskId = mappedTaskId
                )
            }
            if (remappedResults.isNotEmpty()) {
                resultRepository.insertAll(remappedResults)
            }
            Result.success(newIds.size)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
