package com.crawler.data.entity

import com.crawler.domain.model.*

fun CrawlTaskEntity.toDomain(): CrawlTask {
    return CrawlTask(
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

fun ExtractionRuleEntity.toDomain(): ExtractionRule {
    return ExtractionRule(
        fieldName = fieldName,
        selectorType = com.crawler.domain.model.SelectorType.valueOf(selectorType.name),
        expression = expression,
        attribute = attribute,
        multiple = com.crawler.domain.model.MultipleStrategy.valueOf(multiple.name),
        joinDelimiter = joinDelimiter,
        postProcessors = postProcessors.map { it.toDomain() }
    )
}

fun PostProcessorEntity.toDomain(): PostProcessor {
    return when (this) {
        is PostProcessorEntity.Trim -> PostProcessor.Trim(enabled)
        is PostProcessorEntity.RegexReplace -> PostProcessor.RegexReplace(pattern, replacement)
        is PostProcessorEntity.TypeConversion -> PostProcessor.TypeConversion(
            PostProcessor.DataType.valueOf(targetType.name)
        )
    }
}

fun RequestConfigEntity.toDomain(): RequestConfig {
    return RequestConfig(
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

fun ScheduleConfigEntity.toDomain(): ScheduleConfig {
    return ScheduleConfig(
        type = com.crawler.domain.model.ScheduleType.valueOf(type.name),
        cronExpression = cronExpression,
        timeOfDay = timeOfDay,
        dayOfWeek = dayOfWeek,
        dayOfMonth = dayOfMonth,
        enabled = enabled
    )
}

fun JsRenderingConfigEntity.toDomain(): JsRenderingConfig {
    return JsRenderingConfig(
        enabled = enabled,
        waitCondition = com.crawler.domain.model.WaitCondition.valueOf(waitCondition.name),
        waitSelector = waitSelector,
        waitScript = waitScript,
        timeoutSeconds = timeoutSeconds,
        blockResources = blockResources
    )
}

fun SyncConfigEntity.toDomain(): SyncConfig {
    return SyncConfig(
        enabled = enabled,
        endpoint = endpoint,
        authType = com.crawler.domain.model.AuthType.valueOf(authType.name),
        credentials = EncryptedCredentials(credentials.username, credentials.password),
        payloadFormat = com.crawler.domain.model.PayloadFormat.valueOf(payloadFormat.name),
        syncOnComplete = syncOnComplete
    )
}

fun CrawlResultEntity.toDomain(): CrawlResult {
    val data = try {
        val root = kotlinx.serialization.json.Json.parseToJsonElement(extractedData)
        if (root is kotlinx.serialization.json.JsonObject) {
            root.mapValues { (_, value) ->
                // 字符串取内容本身，否则会带上 JSON 的引号；其余类型保持 JSON 文本。
                if (value is kotlinx.serialization.json.JsonPrimitive && value.isString) value.content else value.toString()
            }
        } else {
            emptyMap<String, Any>()
        }
    } catch (e: Exception) {
        emptyMap<String, Any>()
    }
    return CrawlResult(
        id = id,
        taskId = taskId,
        url = url,
        data = data,
        status = com.crawler.domain.model.ResultStatus.valueOf(status.name),
        errorMessage = errorMessage,
        crawledAt = kotlinx.datetime.Instant.fromEpochMilliseconds(crawledAt),
        syncedAt = syncedAt?.let { kotlinx.datetime.Instant.fromEpochMilliseconds(it) }
    )
}

fun CrawlTask.toEntity(): CrawlTaskEntity {
    return CrawlTaskEntity(
        id = id,
        name = name,
        baseUrls = baseUrls,
        urlPatterns = UrlPatternsEntity(
            includePatterns = urlPatterns.includePatterns,
            excludePatterns = urlPatterns.excludePatterns,
            maxDepth = urlPatterns.maxDepth,
            maxPages = urlPatterns.maxPages
        ),
        extractionRules = extractionRules.map { it.toEntity() },
        requestConfig = requestConfig.toEntity(),
        scheduleConfig = scheduleConfig?.toEntity(),
        jsRenderingConfig = jsRenderingConfig?.toEntity(),
        syncConfig = syncConfig?.toEntity(),
        createdAt = createdAt.toEpochMilliseconds(),
        updatedAt = updatedAt.toEpochMilliseconds()
    )
}

fun ExtractionRule.toEntity(): ExtractionRuleEntity {
    return ExtractionRuleEntity(
        fieldName = fieldName,
        selectorType = SelectorType.valueOf(selectorType.name),
        expression = expression,
        attribute = attribute,
        multiple = MultipleStrategy.valueOf(multiple.name),
        joinDelimiter = joinDelimiter,
        postProcessors = postProcessors.map { it.toEntity() }
    )
}

fun PostProcessor.toEntity(): PostProcessorEntity {
    return when (this) {
        is PostProcessor.Trim -> PostProcessorEntity.Trim(enabled)
        is PostProcessor.RegexReplace -> PostProcessorEntity.RegexReplace(pattern, replacement)
        is PostProcessor.TypeConversion -> PostProcessorEntity.TypeConversion(
            PostProcessorEntity.DataType.valueOf(targetType.name)
        )
    }
}

fun RequestConfig.toEntity(): RequestConfigEntity {
    return RequestConfigEntity(
        method = HttpMethod.valueOf(method.name),
        headers = headers,
        cookies = cookies,
        body = body,
        bodyType = BodyType.valueOf(bodyType.name),
        timeoutSeconds = timeoutSeconds,
        followRedirects = followRedirects,
        maxRedirects = maxRedirects,
        userAgent = userAgent
    )
}

fun ScheduleConfig.toEntity(): ScheduleConfigEntity {
    return ScheduleConfigEntity(
        type = ScheduleType.valueOf(type.name),
        cronExpression = cronExpression,
        timeOfDay = timeOfDay,
        dayOfWeek = dayOfWeek,
        dayOfMonth = dayOfMonth,
        enabled = enabled
    )
}

fun JsRenderingConfig.toEntity(): JsRenderingConfigEntity {
    return JsRenderingConfigEntity(
        enabled = enabled,
        waitCondition = WaitCondition.valueOf(waitCondition.name),
        waitSelector = waitSelector,
        waitScript = waitScript,
        timeoutSeconds = timeoutSeconds,
        blockResources = blockResources
    )
}

fun SyncConfig.toEntity(): SyncConfigEntity {
    return SyncConfigEntity(
        enabled = enabled,
        endpoint = endpoint,
        authType = AuthType.valueOf(authType.name),
        credentials = EncryptedCredentialsEntity(credentials.username, credentials.password),
        payloadFormat = PayloadFormat.valueOf(payloadFormat.name),
        syncOnComplete = syncOnComplete
    )
}
/** 把引擎产出的一条结果转成可落库的实体；提取数据序列化为 JSON 对象文本。 */
fun ExtractedData.toEntity(taskId: String): CrawlResultEntity {
    return CrawlResultEntity(
        taskId = taskId,
        url = url,
        extractedData = data.toJsonElement().toString(),
        status = ResultStatus.valueOf(status.name),
        errorMessage = errorMessage
    )
}

internal fun Any?.toJsonElement(): kotlinx.serialization.json.JsonElement = when (this) {
    null -> kotlinx.serialization.json.JsonNull
    is kotlinx.serialization.json.JsonElement -> this
    is Boolean -> kotlinx.serialization.json.JsonPrimitive(this)
    is Number -> kotlinx.serialization.json.JsonPrimitive(this)
    is String -> kotlinx.serialization.json.JsonPrimitive(this)
    is Map<*, *> -> kotlinx.serialization.json.JsonObject(
        entries.associate { (k, v) -> k.toString() to v.toJsonElement() }
    )
    is Iterable<*> -> kotlinx.serialization.json.JsonArray(map { it.toJsonElement() })
    is Array<*> -> kotlinx.serialization.json.JsonArray(map { it.toJsonElement() })
    else -> kotlinx.serialization.json.JsonPrimitive(toString())
}
