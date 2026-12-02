package com.crawler.domain.service

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.crawler.data.entity.toJsonElement
import com.crawler.domain.model.CrawlResult
import com.crawler.domain.model.ExportConfig
import com.crawler.domain.model.ExportResult
import com.crawler.domain.model.ExportService
import com.crawler.domain.model.resolveFields
import com.crawler.util.PermissionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.apache.poi.xssf.streaming.SXSSFWorkbook
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ExportServiceImpl @Inject constructor(
    private val context: Context,
    private val permissionHelper: PermissionHelper
) : ExportService {

    private val json = Json { prettyPrint = true }

    override suspend fun exportCsv(results: List<CrawlResult>, config: ExportConfig): ExportResult =
        withContext(Dispatchers.IO) {
            val fileName = buildFileName("csv")
            val uri = createExportUri(fileName, "text/csv")
                ?: throw IOException("无法创建 CSV 导出文件: $fileName")
            val sensitiveRemoved = countSensitiveFieldsRemoved(results, config)
            val bytesWritten = openCountingOutputStream(uri) { out ->
                writeCsvTo(out, results, config)
            }
            ExportResult(uri, results.size, bytesWritten, sensitiveRemoved)
        }

    override suspend fun exportJson(results: List<CrawlResult>, config: ExportConfig): ExportResult =
        withContext(Dispatchers.IO) {
            val fileName = buildFileName("json")
            val uri = createExportUri(fileName, "application/json")
                ?: throw IOException("无法创建 JSON 导出文件: $fileName")
            val sensitiveRemoved = countSensitiveFieldsRemoved(results, config)
            val bytesWritten = openCountingOutputStream(uri) { out ->
                writeJsonTo(out, results, config)
            }
            ExportResult(uri, results.size, bytesWritten, sensitiveRemoved)
        }

    override suspend fun exportExcel(results: List<CrawlResult>, config: ExportConfig): ExportResult =
        withContext(Dispatchers.IO) {
            val fileName = buildFileName("xlsx")
            val uri = createExportUri(
                fileName,
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            ) ?: throw IOException("无法创建 Excel 导出文件: $fileName")
            val sensitiveRemoved = countSensitiveFieldsRemoved(results, config)
            val bytesWritten = openCountingOutputStream(uri) { out ->
                writeExcelTo(out, results, config)
            }
            ExportResult(uri, results.size, bytesWritten, sensitiveRemoved)
        }

    private fun buildFileName(ext: String): String {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return "crawler_export_$ts.$ext"
    }

    private fun createExportUri(fileName: String, mimeType: String): Uri? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val contentValues = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
        } else {
            val downloadsDir = if (permissionHelper.checkManageStorage()) {
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            } else {
                context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            }
            downloadsDir.mkdirs()
            Uri.fromFile(File(downloadsDir, fileName))
        }
    }

    private fun openCountingOutputStream(uri: Uri, block: (OutputStream) -> Unit): Long {
        val rawStream = context.contentResolver.openOutputStream(uri)
            ?: throw IOException("无法打开输出流: $uri")
        val counting = CountingOutputStream(rawStream)
        counting.use(block)
        return counting.bytesWritten
    }

    internal fun writeCsvTo(output: OutputStream, results: List<CrawlResult>, config: ExportConfig) {
        val writer = OutputStreamWriter(output, StandardCharsets.UTF_8)
        // UTF-8 BOM，确保 Excel/WPS 正确识别中文
        writer.write("\uFEFF")

        val selectedFields = config.resolveFields(getAllFields(results))
        writer.write(selectedFields.joinToString(",") { escapeCsv(it) })
        writer.write("\r\n")

        for (result in results) {
            val row = selectedFields.map { field ->
                val value = result.data[field]?.toString() ?: ""
                escapeCsv(value)
            }
            writer.write(row.joinToString(","))
            writer.write("\r\n")
        }
        writer.flush()
    }

    internal fun writeJsonTo(output: OutputStream, results: List<CrawlResult>, config: ExportConfig) {
        val writer = OutputStreamWriter(output, StandardCharsets.UTF_8)
        val selectedFields = config.resolveFields(getAllFields(results)).toSet()
        writer.write("[\n")
        for (i in results.indices) {
            val result = results[i]
            val filtered = result.data.filterKeys { it in selectedFields }
            val jsonObj = JsonObject(filtered.mapValues { (_, v) -> v.toJsonElement() })
            val jsonStr = json.encodeToString(jsonObj)
            writer.write("  ")
            writer.write(jsonStr)
            if (i < results.lastIndex) {
                writer.write(",")
            }
            writer.write("\n")
        }
        writer.write("]")
        writer.flush()
    }

    internal fun writeExcelTo(output: OutputStream, results: List<CrawlResult>, config: ExportConfig) {
        val workbook = SXSSFWorkbook(100) // 窗口大小 100 行，防止 OOM
        try {
            val sheet = workbook.createSheet("Crawl Results")
            val headerStyle = workbook.createCellStyle().apply {
                val font = workbook.createFont().apply { bold = true }
                setFont(font)
            }

            val selectedFields = config.resolveFields(getAllFields(results))
            val maxColumnChars = IntArray(selectedFields.size) { idx ->
                selectedFields[idx].length.coerceAtLeast(8)
            }

            val headerRow = sheet.createRow(0)
            selectedFields.forEachIndexed { index, field ->
                val cell = headerRow.createCell(index)
                cell.setCellValue(field)
                cell.cellStyle = headerStyle
            }

            results.forEachIndexed { rowIndex, result ->
                val row = sheet.createRow(rowIndex + 1)
                selectedFields.forEachIndexed { colIndex, field ->
                    val value = result.data[field]?.toString() ?: ""
                    val cell = row.createCell(colIndex)
                    cell.setCellValue(value)
                    if (value.length > maxColumnChars[colIndex]) {
                        maxColumnChars[colIndex] = value.length
                    }
                }
            }

            // 避免在 Android 上调用 SXSSFSheet.autoSizeColumn()（会触发 java.awt FontRenderContext 缺失及未跟踪列异常）
            selectedFields.indices.forEach { colIndex ->
                val widthChars = (maxColumnChars[colIndex] + 2).coerceIn(10, 60)
                sheet.setColumnWidth(colIndex, widthChars * 256)
            }

            workbook.write(output)
        } finally {
            workbook.dispose()
            workbook.close()
        }
    }

    internal fun getAllFields(results: List<CrawlResult>): List<String> {
        return results.flatMap { it.data.keys }.distinct().sorted()
    }

    internal fun countSensitiveFieldsRemoved(results: List<CrawlResult>, config: ExportConfig): Int {
        if (!config.excludeSensitiveFields) return 0
        val allFields = getAllFields(results)
        val withoutFilter = config.copy(excludeSensitiveFields = false).resolveFields(allFields)
        val withFilter = config.resolveFields(allFields)
        return (withoutFilter.size - withFilter.size).coerceAtLeast(0)
    }

    internal fun escapeCsv(value: String): String {
        // 防 CSV 公式注入：以 =、+、-、@、\t、\r 开头的单元格加单引号前缀
        val sanitized = if (value.isNotEmpty() && value[0] in charArrayOf('=', '+', '-', '@', '\t', '\r')) {
            "'$value"
        } else {
            value
        }
        if (sanitized.contains(',') || sanitized.contains('"') || sanitized.contains('\n') || sanitized.contains('\r')) {
            return "\"${sanitized.replace("\"", "\"\"")}\""
        }
        return sanitized
    }

    private class CountingOutputStream(private val delegate: OutputStream) : OutputStream() {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            bytesWritten++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            bytesWritten += len
        }

        override fun flush() = delegate.flush()
        override fun close() = delegate.close()
    }
}
