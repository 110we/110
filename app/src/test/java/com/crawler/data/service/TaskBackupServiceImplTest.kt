package com.crawler.data.service

import com.crawler.data.entity.CrawlResultEntity
import com.crawler.data.entity.CrawlTaskEntity
import com.crawler.data.entity.ExtractionRuleEntity
import com.crawler.data.entity.MultipleStrategy
import com.crawler.data.entity.PostProcessorEntity
import com.crawler.data.entity.RequestConfigEntity
import com.crawler.data.entity.ResultStatus
import com.crawler.data.entity.ScheduleConfigEntity
import com.crawler.data.entity.ScheduleType
import com.crawler.data.entity.SelectorType
import com.crawler.data.entity.UrlPatternsEntity
import com.crawler.data.repository.ResultRepository
import com.crawler.data.repository.TaskRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TaskBackupServiceImplTest {

    private fun sampleTask(id: String = "old-task-1") = CrawlTaskEntity(
        id = id,
        name = "News Task",
        baseUrls = listOf("https://example.com"),
        urlPatterns = UrlPatternsEntity(maxDepth = 2, maxPages = 50),
        extractionRules = listOf(
            ExtractionRuleEntity(
                fieldName = "title",
                selectorType = SelectorType.CSS,
                expression = "h1",
                multiple = MultipleStrategy.FIRST,
                postProcessors = listOf(PostProcessorEntity.Trim(true))
            )
        ),
        requestConfig = RequestConfigEntity(timeoutSeconds = 20),
        scheduleConfig = ScheduleConfigEntity(
            type = ScheduleType.WEEKLY,
            timeOfDay = LocalTime(8, 30),
            dayOfWeek = DayOfWeek.MONDAY,
            enabled = true
        ),
        jsRenderingConfig = null,
        syncConfig = null
    )

    @Test
    fun `exportTasks and importTasks round-trip serialized entities including LocalTime and DayOfWeek`() = runTest {
        val taskRepo = mockk<TaskRepository>()
        val resultRepo = mockk<ResultRepository>(relaxed = true)
        val original = listOf(sampleTask())
        val importedSlot = slot<List<CrawlTaskEntity>>()

        coEvery { taskRepo.exportTasks() } returns original
        coEvery { taskRepo.importTasks(capture(importedSlot)) } returns listOf("new-task-1")

        val service = TaskBackupServiceImpl(
            taskRepository = taskRepo,
            resultRepository = resultRepo,
            encryptor = { it },
            decryptor = { it }
        )

        val exported = service.exportTasks().getOrThrow()
        assertTrue(exported.contains("News Task"))
        assertTrue(exported.contains("MONDAY"))

        val count = service.importTasks(exported).getOrThrow()
        assertEquals(1, count)
        assertEquals("News Task", importedSlot.captured.single().name)
        assertEquals(DayOfWeek.MONDAY, importedSlot.captured.single().scheduleConfig?.dayOfWeek)
        assertEquals(LocalTime(8, 30), importedSlot.captured.single().scheduleConfig?.timeOfDay)
    }

    @Test
    fun `restoreFullBackup remaps result taskIds to newly generated task UUIDs`() = runTest {
        val taskRepo = mockk<TaskRepository>()
        val resultRepo = mockk<ResultRepository>()
        val oldTask = sampleTask(id = "old-task-1")
        val oldResult = CrawlResultEntity(
            id = "old-result-1",
            taskId = "old-task-1",
            url = "https://example.com/a",
            extractedData = """{"title":"Hello"}""",
            status = ResultStatus.SUCCESS,
            errorMessage = null
        )

        coEvery { taskRepo.exportTasks() } returns listOf(oldTask)
        coEvery { resultRepo.getTotal() } returns listOf(oldResult)
        coEvery { taskRepo.importTasks(any()) } returns listOf("remapped-task-uuid")
        val insertedResultsSlot = slot<List<CrawlResultEntity>>()
        coEvery { resultRepo.insertAll(capture(insertedResultsSlot)) } returns Unit

        val service = TaskBackupServiceImpl(
            taskRepository = taskRepo,
            resultRepository = resultRepo,
            encryptor = { "ENC:$it" },
            decryptor = { it.removePrefix("ENC:") }
        )

        val backup = service.exportFullBackup(includeResults = true).getOrThrow()
        assertEquals(1, backup.tasksCount)
        assertEquals(1, backup.resultsCount)

        val restoredCount = service.restoreFullBackup(backup).getOrThrow()
        assertEquals(1, restoredCount)

        coVerify(exactly = 1) { resultRepo.insertAll(any()) }
        val restoredResult = insertedResultsSlot.captured.single()
        assertEquals("remapped-task-uuid", restoredResult.taskId)
        assertNotEquals("old-result-1", restoredResult.id)
        assertEquals("https://example.com/a", restoredResult.url)
    }
}
