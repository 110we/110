package com.crawler.domain.scheduler

import com.crawler.domain.model.ScheduleConfig
import com.crawler.domain.model.ScheduleType
import com.google.common.truth.Truth.assertThat
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.jupiter.api.Test
import java.time.ZoneOffset

class CronScheduleCalculatorTest {

    private val fixedNow = Instant.parse("2026-06-15T08:30:00Z")

    @Test
    fun `parses 5-field UNIX cron expression`() {
        val next = CronScheduleCalculator.nextCronExecution("0 9 * * *", fixedNow, ZoneOffset.UTC)
        assertThat(next).isEqualTo(Instant.parse("2026-06-15T09:00:00Z"))
    }

    @Test
    fun `parses 6-field Quartz cron expression`() {
        val next = CronScheduleCalculator.nextCronExecution("0 0 9 * * ?", fixedNow, ZoneOffset.UTC)
        assertThat(next).isEqualTo(Instant.parse("2026-06-15T09:00:00Z"))
    }

    @Test
    fun `invalid cron expression returns null and falls back in initialDelayMs`() {
        val config = ScheduleConfig(type = ScheduleType.CUSTOM, cronExpression = "not a cron", enabled = true)
        assertThat(CronScheduleCalculator.nextRun(config, fixedNow, TimeZone.UTC, ZoneOffset.UTC)).isNull()
        val delay = CronScheduleCalculator.initialDelayMs(
            config,
            now = fixedNow,
            fallbackDelaySeconds = 90L,
            timeZone = TimeZone.UTC,
            zoneId = ZoneOffset.UTC
        )
        assertThat(delay).isEqualTo(90_000L)
    }

    @Test
    fun `disabled schedule returns null nextRun`() {
        val config = ScheduleConfig(type = ScheduleType.CUSTOM, cronExpression = "0 9 * * *", enabled = false)
        assertThat(CronScheduleCalculator.nextRun(config, fixedNow, TimeZone.UTC, ZoneOffset.UTC)).isNull()
    }

    @Test
    fun `timeOfDay rolls over to next day when already passed`() {
        val futureToday = ScheduleConfig(type = ScheduleType.DAILY, timeOfDay = LocalTime(10, 0), enabled = true)
        val pastToday = ScheduleConfig(type = ScheduleType.DAILY, timeOfDay = LocalTime(7, 0), enabled = true)

        assertThat(CronScheduleCalculator.nextRun(futureToday, fixedNow, TimeZone.UTC, ZoneOffset.UTC))
            .isEqualTo(Instant.parse("2026-06-15T10:00:00Z"))
        assertThat(CronScheduleCalculator.nextRun(pastToday, fixedNow, TimeZone.UTC, ZoneOffset.UTC))
            .isEqualTo(Instant.parse("2026-06-16T07:00:00Z"))
    }
}
