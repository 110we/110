package com.crawler.domain.service

import android.content.Context
import com.crawler.domain.model.CrawlResult
import com.crawler.domain.model.ExportConfig
import com.crawler.domain.model.ExportFormat
import com.crawler.domain.model.ResultStatus
import com.crawler.util.PermissionHelper
import io.mockk.mockk
import kotlinx.datetime.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

class ExportServiceImplTest {

    private val service = ExportServiceImpl(
        context = mockk<Context>(relaxed = true),
        permissionHelper = mockk<PermissionHelper>(relaxed = true)
    )

    private val sampleResults = listOf(
        CrawlResult(
            id = "1",
            taskId = "t1",
            url = "https://example.com/1",
            data = mapOf(
                "title" to "Normal, \"Quoted\"",
                "formula" to "=SUM(A1:A2)",
                "price" to 99.5,
                "api_key" to "secret-123"
            ),
            status = ResultStatus.SUCCESS,
            errorMessage = null,
            crawledAt = Instant.fromEpochMilliseconds(1_700_000_000_000L)
        )
    )

    @Test
    fun `writeCsvTo writes BOM, escapes quotes, neutralizes formulas, and filters sensitive fields`() {
        val out = ByteArrayOutputStream()
        val config = ExportConfig(
            format = ExportFormat.CSV,
            excludeSensitiveFields = true
        )

        service.writeCsvTo(out, sampleResults, config)
        val csv = out.toString(StandardCharsets.UTF_8.name())

        assertTrue(csv.startsWith("\uFEFF"))
        assertFalse(csv.contains("api_key"))
        assertFalse(csv.contains("secret-123"))
        assertTrue(csv.contains("'=SUM(A1:A2)"))
        assertTrue(csv.contains("\"Normal, \"\"Quoted\"\"\""))
    }

    @Test
    fun `writeJsonTo serializes mixed Any values cleanly without SerializationException`() {
        val out = ByteArrayOutputStream()
        val config = ExportConfig(
            format = ExportFormat.JSON,
            excludeSensitiveFields = true
        )

        service.writeJsonTo(out, sampleResults, config)
        val raw = out.toString(StandardCharsets.UTF_8.name())
        val parsed = Json.parseToJsonElement(raw).jsonArray

        assertEquals(1, parsed.size)
        val obj = parsed[0].jsonObject
        assertFalse(obj.containsKey("api_key"))
        assertEquals("Normal, \"Quoted\"", obj["title"]?.jsonPrimitive?.content)
        assertEquals("99.5", obj["price"]?.jsonPrimitive?.content)
    }

    @Test
    fun `writeExcelTo produces valid XLSX workbook without AWT autoSizeColumn crash`() {
        val out = ByteArrayOutputStream()
        val config = ExportConfig(
            format = ExportFormat.EXCEL,
            excludeSensitiveFields = true
        )

        service.writeExcelTo(out, sampleResults, config)
        val bytes = out.toByteArray()
        assertTrue(bytes.isNotEmpty())

        XSSFWorkbook(ByteArrayInputStream(bytes)).use { wb ->
            val sheet = wb.getSheet("Crawl Results")
            assertEquals("formula", sheet.getRow(0).getCell(0).stringCellValue)
            assertEquals("price", sheet.getRow(0).getCell(1).stringCellValue)
            assertEquals("title", sheet.getRow(0).getCell(2).stringCellValue)
            assertEquals("=SUM(A1:A2)", sheet.getRow(1).getCell(0).stringCellValue)
            assertEquals("99.5", sheet.getRow(1).getCell(1).stringCellValue)
        }
    }

    @Test
    fun `countSensitiveFieldsRemoved only counts sensitive fields, not includeFields exclusions`() {
        val config = ExportConfig(
            format = ExportFormat.CSV,
            includeFields = setOf("title", "api_key"),
            excludeSensitiveFields = true
        )

        // All fields = [api_key, formula, price, title]
        // includeFields selects [api_key, title]; only api_key is removed as sensitive
        assertEquals(1, service.countSensitiveFieldsRemoved(sampleResults, config))
    }
}
