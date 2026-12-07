package com.jam20.eyes

import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

internal data class ReportingPeriod(val start: LocalDate, val end: LocalDate) {
    fun range(zone: ZoneId) = DayRange(start.range(zone).start, end.range(zone).end)
    val days: Long get() = ChronoUnit.DAYS.between(start, end) + 1
}

internal data class AnalyticsDay(
    val date: LocalDate,
    val screen: Long = 0,
    val completed: Int = 0,
    val skipped: Int = 0,
    val triggered: Int = 0,
    val reminders: Int = 0,
)

internal data class AnalyticsReport(
    val period: ReportingPeriod,
    val zone: ZoneId,
    val daily: List<AnalyticsDay>,
    val breaks: List<BreakRecord>,
    val reminders: List<TimelineEvent>,
) {
    val totals = AnalyticsDay(
        period.start, daily.sumOf { it.screen }, daily.sumOf { it.completed },
        daily.sumOf { it.skipped }, daily.sumOf { it.triggered }, daily.sumOf { it.reminders },
    )
    val completion: Int? get() = (totals.completed + totals.skipped).takeIf { it > 0 }
        ?.let { kotlin.math.round(totals.completed * 100.0 / it).toInt() }
}

private fun localDay(at: Long, zone: ZoneId): LocalDate =
    java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate()

internal fun analyticsReport(
    period: ReportingPeriod,
    zone: ZoneId,
    sessions: List<ScreenSession>,
    breaks: List<BreakRecord>,
    events: List<TimelineEvent>,
    now: Long,
    live: TrackerView?,
): AnalyticsReport {
    val reminders = events.filter { it.kind == "Warning Notification" }
    val byBreakDay = breaks.groupBy { localDay(it.triggered, zone) }
    val byReminderDay = reminders.groupingBy { localDay(it.at, zone) }.eachCount()
    val screenByDay = mutableMapOf<LocalDate, Long>()

    for (session in sessions) {
        val end = if (!session.closed && live?.cycle?.sessionId == session.id) {
            maxOf(session.ended, now)
        } else session.ended
        if (end <= session.started) continue
        var date = maxOf(period.start, localDay(session.started, zone))
        val last = minOf(period.end, localDay(end - 1, zone))
        while (date <= last) {
            val range = date.range(zone)
            val screen = overlap(session.started, end, range.start, range.end)
            screenByDay[date] = (screenByDay[date] ?: 0) + screen
            date = date.plusDays(1)
        }
    }
    val daily = generateSequence(period.start) { day ->
        day.plusDays(1).takeIf { it <= period.end }
    }.map { day ->
        val records = byBreakDay[day].orEmpty()
        AnalyticsDay(
            day, screenByDay[day] ?: 0, records.count { it.status == "ATTENDED" },
            records.count { it.status == "SKIPPED" }, records.size, byReminderDay[day] ?: 0,
        )
    }.toList()
    return AnalyticsReport(period, zone, daily, breaks, reminders)
}
