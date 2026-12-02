package com.crawler.data.entity

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.TypeConverters
import com.crawler.data.converter.Converters
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalTime
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.util.UUID

object DayOfWeekSerializer : KSerializer<DayOfWeek> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("DayOfWeek", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: DayOfWeek) {
        encoder.encodeString(value.name)
    }

    override fun deserialize(decoder: Decoder): DayOfWeek {
        return DayOfWeek.valueOf(decoder.decodeString())
    }
}

@Serializable
@Entity(tableName = "crawl_tasks")
@TypeConverters(Converters::class)
data class CrawlTaskEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String,
    val baseUrls: List<String>,
    @Embedded(prefix = "urlPatterns_") val urlPatterns: UrlPatternsEntity,
    val extractionRules: List<ExtractionRuleEntity>,
    @Embedded(prefix = "requestConfig_") val requestConfig: RequestConfigEntity,
    @Embedded(prefix = "scheduleConfig_") val scheduleConfig: ScheduleConfigEntity?,
    @Embedded(prefix = "jsRenderingConfig_") val jsRenderingConfig: JsRenderingConfigEntity?,
    @Embedded(prefix = "syncConfig_") val syncConfig: SyncConfigEntity?,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(tableName = "crawl_results")
@TypeConverters(Converters::class)
data class CrawlResultEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val taskId: String,
    val url: String,
    val extractedData: String,
    val status: ResultStatus,
    val errorMessage: String?,
    val crawledAt: Long = System.currentTimeMillis(),
    val syncedAt: Long? = null
)

@Serializable
enum class ResultStatus {
    SUCCESS, PARTIAL, ERROR
}

@Serializable
data class UrlPatternsEntity(
    val includePatterns: List<String> = emptyList(),
    val excludePatterns: List<String> = emptyList(),
    val maxDepth: Int = 3,
    val maxPages: Int = 1000
)

@Serializable
data class ExtractionRuleEntity(
    val fieldName: String,
    val selectorType: SelectorType,
    val expression: String,
    val attribute: String? = "text",
    val multiple: MultipleStrategy = MultipleStrategy.FIRST,
    val joinDelimiter: String = ", ",
    val postProcessors: List<PostProcessorEntity> = emptyList()
)

@Serializable
enum class SelectorType {
    CSS, XPATH, REGEX
}

@Serializable
enum class MultipleStrategy {
    FIRST, ALL_ARRAY, JOIN
}

@Serializable
sealed interface PostProcessorEntity {
    @Serializable
    data class Trim(val enabled: Boolean = true) : PostProcessorEntity

    @Serializable
    data class RegexReplace(val pattern: String, val replacement: String) : PostProcessorEntity

    @Serializable
    data class TypeConversion(val targetType: DataType) : PostProcessorEntity

    @Serializable
    enum class DataType { STRING, INTEGER, LONG, DOUBLE, BOOLEAN, DATE }
}

@Serializable
data class RequestConfigEntity(
    val method: HttpMethod = HttpMethod.GET,
    val headers: Map<String, String> = emptyMap(),
    val cookies: Map<String, String> = emptyMap(),
    val body: String? = null,
    val bodyType: BodyType = BodyType.NONE,
    val timeoutSeconds: Int = 30,
    val followRedirects: Boolean = true,
    val maxRedirects: Int = 10,
    val userAgent: String? = null
)

@Serializable
enum class HttpMethod {
    GET, POST, PUT, PATCH, DELETE
}

@Serializable
enum class BodyType {
    NONE, FORM, JSON, MULTIPART
}

@Serializable
data class ScheduleConfigEntity(
    val type: ScheduleType,
    val cronExpression: String? = null,
    val timeOfDay: LocalTime? = null,
    @Serializable(with = DayOfWeekSerializer::class)
    val dayOfWeek: DayOfWeek? = null,
    val dayOfMonth: Int? = null,
    val enabled: Boolean = true
)

@Serializable
enum class ScheduleType {
    ONCE, DAILY, WEEKLY, MONTHLY, CUSTOM
}

@Serializable
data class JsRenderingConfigEntity(
    val enabled: Boolean = false,
    val waitCondition: WaitCondition = WaitCondition.NETWORK_IDLE,
    val waitSelector: String? = null,
    val waitScript: String? = null,
    val timeoutSeconds: Int = 30,
    val blockResources: Set<String> = setOf("image", "stylesheet", "font", "media")
)

@Serializable
enum class WaitCondition {
    NETWORK_IDLE, SELECTOR, SCRIPT, TIMEOUT
}

@Serializable
data class SyncConfigEntity(
    val enabled: Boolean = false,
    val endpoint: String = "",
    val authType: AuthType = AuthType.BEARER,
    @Embedded(prefix = "credentials_") val credentials: EncryptedCredentialsEntity = EncryptedCredentialsEntity("", ""),
    val payloadFormat: PayloadFormat = PayloadFormat.JSON,
    val syncOnComplete: Boolean = true
)

@Serializable
enum class AuthType {
    BEARER, API_KEY, BASIC
}

@Serializable
enum class PayloadFormat {
    JSON, FORM
}

@Serializable
data class EncryptedCredentialsEntity(
    val username: String,
    val password: String
)

@Entity(tableName = "app_settings")
data class AppSettingsEntity(
    @PrimaryKey val id: Int = 1,
    val defaultUserAgent: String = "CrawlerApp/1.0",
    val defaultTimeoutSeconds: Int = 30,
    val defaultMaxRedirects: Int = 10,
    val defaultConcurrency: Int = 5,
    val globalRateLimitPerSecond: Double = 10.0,
    val robotsTxtCompliance: Boolean = true,
    val jsRenderingDefaultEnabled: Boolean = false,
    val jsRenderingDefaultTimeout: Int = 30
)
