package com.crawler.domain.scheduler

import com.crawler.domain.model.ScheduleConfig
import com.cronutils.model.CronType
import com.cronutils.model.definition.CronDefinitionBuilder
import com.cronutils.model.time.ExecutionTime
import com.cronutils.parser.CronParser
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.time.Duration.Companion.seconds

/**
 * 纯函数化的下一次执行时间计算器，同时支持 5 段 UNIX Cron 与 6/7 段 Quartz Cron。
 */
object CronScheduleCalculator {

    private val unixParser by lazy {
        CronParser(CronDefinitionBuilder.instanceDefinitionFor(CronType.UNIX))
    }

    private val quartzParser by lazy {
        CronParser(CronDefinitionBuilder.instanceDefinitionFor(CronType.QUARTZ))
    }

    /**
     * 解析 Cron 表达式并计算 [now] 之后的下一次触发时刻；无效表达式返回 `null`。
     */
    fun nextCronExecution(
        expression: String,
        now: Instant = Clock.System.now(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Instant? {
        val trimmed = expression.trim()
        if (trimmed.isEmpty()) return null
        val fieldCount = trimmed.split(Regex("\\s+")).size
        val parsers = if (fieldCount == 5) listOf(unixParser, quartzParser) else listOf(quartzParser, unixParser)
        val zonedNow = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(now.toEpochMilliseconds()), zoneId)
        for (parser in parsers) {
            val parsed = runCatching { parser.parse(trimmed) }.getOrNull() ?: continue
            val next = runCatching { ExecutionTime.forCron(parsed).nextExecution(zonedNow).orElse(null) }.getOrNull()
            if (next != null) {
                return Instant.fromEpochMilliseconds(next.toInstant().toEpochMilli())
            }
        }
        return null
    }

    /**
     * 计算任务配置的下次执行时间；未配置有效时间时返回 `null`。
     */
    fun nextRun(
        config: ScheduleConfig,
        now: Instant = Clock.System.now(),
        timeZone: TimeZone = TimeZone.currentSystemDefault(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Instant? {
        if (!config.enabled) return null
        return when {
            config.timeOfDay != null -> {
                val today = now.toLocalDateTime(timeZone)
                val targetToday = LocalDateTime(today.date, config.timeOfDay)
                if (targetToday > today) {
                    targetToday.toInstant(timeZone)
                } else {
                    LocalDateTime(today.date.plus(1, DateTimeUnit.DAY), config.timeOfDay)
                        .toInstant(timeZone)
                }
            }
            !config.cronExpression.isNullOrBlank() -> {
                nextCronExecution(config.cronExpression, now, zoneId)
            }
            else -> null
        }
    }

    /**
     * 计算距离下一次触发的毫秒延迟；解析失败或未指定时回退到 [fallbackDelaySeconds]。
     */
    fun initialDelayMs(
        config: ScheduleConfig,
        now: Instant = Clock.System.now(),
        fallbackDelaySeconds: Long = 60L,
        timeZone: TimeZone = TimeZone.currentSystemDefault(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Long {
        val target = nextRun(config, now, timeZone, zoneId) ?: now.plus(fallbackDelaySeconds.seconds)
        return (target.toEpochMilliseconds() - now.toEpochMilliseconds()).coerceAtLeast(0L)
    }
}
