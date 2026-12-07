package com.jam20.eyes

import android.content.ContentValues
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class ReportFormat(val label: String, val extension: String, val mime: String) {
    PDF("PDF report", "pdf", "application/pdf"),
    CSV("Excel-compatible CSV", "csv", "text/csv"),
}

internal data class ReportExport(val report: AnalyticsReport, val format: ReportFormat) {
    val filename = "JAM20-${report.period.start}-to-${report.period.end}.${format.extension}"

    @RequiresApi(29)
    fun saveToDownloads(context: Context): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
            put(MediaStore.MediaColumns.MIME_TYPE, format.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Downloads is unavailable")
        try {
            write(context, uri)
            val published = resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null)
            if (published != 1) throw IOException("Could not publish the file")
            return uri
        } catch (error: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw error
        }
    }

    fun write(context: Context, uri: Uri) {
        val output = context.contentResolver.openOutputStream(uri, "wt")
            ?: throw IOException("Could not open the report file")
        output.use {
            when (format) {
                ReportFormat.PDF -> writePdf(report, it)
                ReportFormat.CSV -> writeCsv(report, it)
            }
        }
    }
}

private fun AnalyticsReport.timestamp(epoch: Long): String =
    DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(Instant.ofEpochMilli(epoch).atZone(zone))

internal fun writeCsv(report: AnalyticsReport, stream: OutputStream) {
    val writer = stream.bufferedWriter(Charsets.UTF_8)
    writer.write("\uFEFF")
    fun row(vararg values: Any?) {
        writer.write(values.joinToString(",") { value ->
            "\"" + (value?.toString() ?: "").replace("\"", "\"\"") + "\""
        })
        writer.write("\r\n")
    }
    row("record_type", "date", "screen_seconds", "completed_breaks", "skipped_breaks",
        "breaks_triggered", "warning_reminders", "completion_percent", "status",
        "event_timestamp", "outcome_timestamp", "break_seconds", "period_start", "period_end", "time_zone")
    val total = report.totals
    row("Summary", null, total.screen / 1000, total.completed, total.skipped, total.triggered,
        total.reminders, report.completion, null, null, null, null, report.period.start, report.period.end, report.zone.id)
    for (day in report.daily) {
        val decided = day.completed + day.skipped
        row("Daily", day.date, day.screen / 1000, day.completed, day.skipped, day.triggered,
            day.reminders, if (decided == 0) null else kotlin.math.round(100.0 * day.completed / decided).toInt(),
            null, null, null, null, null, null, null)
    }
    for (event in report.reminders) {
        row("Reminder", null, null, null, null, null, null, null, "Warning notification",
            report.timestamp(event.at), null, null, null, null, null)
    }
    for (record in report.breaks) {
        row("Break", null, null, null, null, null, null, null, record.status,
            report.timestamp(record.triggered), record.finished?.let { report.timestamp(it) },
            record.duration / 1000, null, null, null)
    }
    writer.flush()
}

private fun writePdf(report: AnalyticsReport, output: OutputStream) {
    val document = PdfDocument()
    try {
        ReportPages(document, report).render()
        document.writeTo(output)
    } finally {
        document.close()
    }
}

private class ReportPages(private val document: PdfDocument, private val report: AnalyticsReport) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = Color.rgb(36, 32, 29)
    private val muted = Color.rgb(90, 82, 74)
    private val orange = Color.rgb(172, 73, 28)
    private val pale = Color.rgb(249, 240, 233)
    private lateinit var page: PdfDocument.Page
    private val canvas: Canvas get() = page.canvas
    private var number = 0
    private var y = 0f

    fun render() {
        startPage()
        val totals = report.totals
        text("Screen time", 44f, y, 12f, muted)
        text(duration(totals.screen), 44f, y + 27, 25f, ink, true)
        text("Break completion", 325f, y, 12f, muted)
        text(report.completion?.let { "$it%" } ?: "No decided breaks", 325f, y + 27, 19f, ink, true)
        y += 62
        tableRow(listOf("Completed", "Skipped", "Breaks triggered", "Warnings sent"), listOf(44f, 171f, 274f, 420f), true)
        tableRow(listOf(totals.completed, totals.skipped, totals.triggered, totals.reminders).map(Int::toString),
            listOf(44f, 171f, 274f, 420f))
        y += 16
        chart()
        breakChart()

        val dailyColumns = listOf(44f, 157f, 280f, 367f, 433f, 495f)
        section("Daily analytics", listOf("Date", "Screen time", "Completed", "Skipped", "Breaks", "Warnings"), dailyColumns,
            report.daily.map { listOf(it.date.toString(), duration(it.screen), "${it.completed}", "${it.skipped}", "${it.triggered}", "${it.reminders}") })
        val history = (
            report.reminders.map { it.at to listOf(dateTime(it.at), "Warning notification", "") } +
                report.breaks.map { record ->
                    record.triggered to listOf(dateTime(record.triggered), record.status.lowercase(Locale.ROOT)
                        .replaceFirstChar { it.titlecase(Locale.ROOT) }, record.finished?.let(::dateTime).orEmpty())
                }
            ).sortedBy { it.first }.map { it.second }
        section("Reminder and eye break history", listOf("Triggered at", "Event or outcome", "Resolved at"),
            listOf(44f, 243f, 404f), history)
        finishPage()
    }

    private fun chart() {
        text("Screen usage trend", 44f, y, 15f, ink, true)
        val bucketSize = ((report.daily.size + 23) / 24).coerceAtLeast(1)
        val values = report.daily.chunked(bucketSize).map { rows -> rows.sumOf { it.screen } / rows.size }
        val max = (values.maxOrNull() ?: 0).coerceAtLeast(1)
        val baseline = y + 106
        val width = 507f / values.size
        values.forEachIndexed { index, value ->
            val x = 44f + index * width
            val height = 77f * value / max
            rect(x + width * .17f, baseline - height, x + width * .83f, baseline, orange)
        }
        rect(44f, baseline, 551f, baseline + 1, muted)
        text(report.period.start.toString(), 44f, baseline + 16, 9f, muted)
        val end = report.period.end.toString()
        text(end, 551f - 55, baseline + 16, 9f, muted)
        if (values.all { it == 0L }) text("No recorded screen time", 205f, baseline - 34, 11f, muted)
        y = baseline + 37
        text(
            if (bucketSize == 1) "Each bar represents one day."
            else "Each bar shows average daily screen time across up to $bucketSize days.",
            44f, y, 9f, muted,
        )
        y += 27
    }

    private fun breakChart() {
        text("Eye break consistency", 44f, y, 15f, ink, true)
        val skippedColor = Color.rgb(116, 108, 100)
        val bucketSize = ((report.daily.size + 23) / 24).coerceAtLeast(1)
        val buckets = report.daily.chunked(bucketSize)
        val baseline = y + 86
        val peak = (buckets.maxOfOrNull { rows -> rows.sumOf { it.completed + it.skipped } } ?: 0).coerceAtLeast(1)
        val width = 507f / buckets.size
        buckets.forEachIndexed { index, rows ->
            val x = 44f + index * width
            val attended = 60f * rows.sumOf { it.completed } / peak
            val skipped = 60f * rows.sumOf { it.skipped } / peak
            rect(x + width * .17f, baseline - attended, x + width * .83f, baseline, orange)
            rect(x + width * .17f, baseline - attended - skipped, x + width * .83f, baseline - attended, skippedColor)
        }
        rect(44f, baseline, 551f, baseline + 1, muted)
        if (report.totals.completed + report.totals.skipped == 0) {
            text("No completed or skipped breaks", 185f, baseline - 34, 11f, muted)
        }
        text("Completed", 44f, baseline + 16, 10f, orange, true)
        text("Skipped", 124f, baseline + 16, 10f, skippedColor, true)
        text(if (bucketSize == 1) "One bar per day" else "Up to $bucketSize days per bar",
            410f, baseline + 16, 9f, muted)
        y = baseline + 46
    }

    private fun section(title: String, labels: List<String>, columns: List<Float>, rows: List<List<String>>) {
        fun heading(continued: Boolean) {
            text(if (continued) "$title (continued)" else title, 44f, y, 15f, ink, true)
            y += 22
            tableRow(labels, columns, true)
        }
        if (y > 723) newPage()
        heading(false)
        if (rows.isEmpty()) tableRow(listOf("No recorded events during this period"), columns)
        for (row in rows) {
            if (y > 770) {
                newPage()
                heading(true)
            }
            tableRow(row, columns)
        }
        y += 25
    }

    private fun tableRow(values: List<String>, columns: List<Float>, heading: Boolean = false) {
        if (heading) rect(40f, y - 13, 555f, y + 6, pale)
        values.forEachIndexed { index, value ->
            text(value, columns[index], y, if (heading) 10f else 10.5f, if (heading) orange else ink, heading)
        }
        y += 21
    }

    private fun startPage() {
        number++
        page = document.startPage(PdfDocument.PageInfo.Builder(595, 842, number).create())
        rect(0f, 0f, 595f, 8f, orange)
        text("JAM 20  /  EYE BREAK REMINDER", 44f, 47f, 12f, orange, true)
        text("Analytics Report", 44f, 83f, 28f, ink, true)
        text("${report.period.start}  to  ${report.period.end}  |  ${report.zone.id}", 44f, 108f, 11f, muted)
        y = 146f
    }

    private fun finishPage() {
        rect(44f, 796f, 551f, 797f, pale)
        text("Completion = completed breaks divided by completed and skipped breaks.", 44f, 817f, 9f, muted)
        text("$number", 540f, 817f, 9f, muted)
        document.finishPage(page)
    }

    private fun newPage() {
        finishPage()
        startPage()
    }

    private fun dateTime(epoch: Long) = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        .format(Instant.ofEpochMilli(epoch).atZone(report.zone))

    private fun text(value: String, x: Float, baseline: Float, size: Float, color: Int, bold: Boolean = false) {
        paint.color = color
        paint.textSize = size
        paint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        canvas.drawText(value, x, baseline, paint)
    }

    private fun rect(left: Float, top: Float, right: Float, bottom: Float, color: Int) {
        paint.color = color
        canvas.drawRect(left, top, right, bottom, paint)
    }
}
