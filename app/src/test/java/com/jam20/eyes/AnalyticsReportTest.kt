package com.jam20.eyes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneId

class AnalyticsReportTest {
    private val zone = ZoneId.of("America/New_York")
    private val first = LocalDate.of(2026, 3, 7)
    private val second = first.plusDays(1)
    private val midnight = second.range(zone).start
    private val period = ReportingPeriod(first, second)

    @Test fun calculatesDailyUsageAcrossLocalMidnightAndCountsBreakOutcomes() {
        val report = analyticsReport(
            period, zone,
            listOf(ScreenSession("screen", midnight - 10 * MINUTE, midnight + 15 * MINUTE, true)),
            listOf(
                BreakRecord("complete", midnight - 1, midnight + 20 * SECOND, "ATTENDED", 20 * SECOND),
                BreakRecord("skip", midnight + MINUTE, midnight + MINUTE + 1, "SKIPPED"),
                BreakRecord("pending", midnight + 2 * MINUTE),
            ),
            listOf(TimelineEvent("warning", midnight - MINUTE, "Warning Notification"),
                TimelineEvent("off", midnight + 1, "Warning due · alerts off")),
            midnight + 15 * MINUTE, null,
        )

        assertEquals(listOf(10 * MINUTE, 15 * MINUTE), report.daily.map { it.screen })
        assertEquals(listOf(1, 0), report.daily.map { it.completed })
        assertEquals(3, report.totals.triggered)
        assertEquals(1, report.totals.reminders)
        assertEquals(50, report.completion)
    }

    @Test fun csvIncludesPeriodDailyRowsAndRecordedEventsWithLocalTimestamps() {
        val report = analyticsReport(
            period, zone, emptyList(),
            listOf(BreakRecord("pending", midnight + MINUTE)),
            listOf(TimelineEvent("reminder", midnight, "Warning Notification")),
            midnight + MINUTE, null,
        )
        val buffer = ByteArrayOutputStream()
        writeCsv(report, buffer)
        val csv = buffer.toString("UTF-8")

        assertNull(report.completion)
        assertTrue(csv.startsWith("\uFEFF\"record_type\""))
        assertEquals(2, csv.lineSequence().count { it.startsWith("\"Daily\",") })
        assertTrue(csv.contains("\"Summary\",") && csv.contains("\"Break\","))
        assertTrue(csv.contains("\"PENDING\""))
        assertTrue(csv.contains("\"2026-03-08T00:00:00-05:00\""))
        assertFalse(csv.contains("ATTENDED"))
    }
}
