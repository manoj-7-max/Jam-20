package com.jam20.eyes

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale

private enum class PeriodFilter(val label: String) {
    TODAY("Today"), SEVEN("Last 7 Days"), THIRTY("Last 30 Days"),
    WEEK("Calendar week"), MONTH("Calendar month"), CUSTOM("Custom Date Range");

    val calendar get() = this == WEEK || this == MONTH

    fun period(today: LocalDate, offset: Int): ReportingPeriod = when (this) {
        TODAY, CUSTOM -> ReportingPeriod(today, today)
        SEVEN -> ReportingPeriod(today.minusDays(6), today)
        THIRTY -> ReportingPeriod(today.minusDays(29), today)
        WEEK -> {
            val first = today.with(TemporalAdjusters.previousOrSame(WeekFields.of(Locale.getDefault()).firstDayOfWeek))
                .plusWeeks(offset.toLong())
            ReportingPeriod(first, minOf(today, first.plusDays(6)))
        }
        MONTH -> {
            val first = today.withDayOfMonth(1).plusMonths(offset.toLong())
            ReportingPeriod(first, minOf(today, first.with(TemporalAdjusters.lastDayOfMonth())))
        }
    }
}

private data class RecordedAnalytics(
    val sessions: List<ScreenSession>,
    val breaks: List<BreakRecord>,
    val events: List<TimelineEvent>,
) {
    fun report(period: ReportingPeriod, zone: ZoneId, now: Long, live: TrackerView?) =
        analyticsReport(period, zone, sessions, breaks, events, now, live)
}

@Composable
internal fun AnalyticsDashboard(
    padding: PaddingValues, today: LocalDate, zone: ZoneId, now: Long, live: TrackerView?, downloads: ReportDownloads,
) {
    val context = LocalContext.current
    val database = remember(context) { TrackerDatabase.get(context) }
    val dao = database.tracker()
    val scope = rememberCoroutineScope()
    val messages = remember { SnackbarHostState() }
    var filter by rememberSaveable { mutableStateOf(PeriodFilter.TODAY) }
    var offset by rememberSaveable { mutableIntStateOf(0) }
    var start by rememberSaveable { mutableStateOf<String?>(null) }
    var end by rememberSaveable { mutableStateOf<String?>(null) }
    var dateEditor by rememberSaveable { mutableStateOf(false) }
    var showFormats by rememberSaveable { mutableStateOf(false) }
    var pendingSave by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    val download by downloads.state.collectAsStateWithLifecycle()

    val period = if (filter == PeriodFilter.CUSTOM && start != null && end != null) {
        val last = minOf(LocalDate.parse(end), today)
        ReportingPeriod(minOf(LocalDate.parse(start), last), last)
    } else filter.period(today, offset)
    val range = remember(period, zone) { period.range(zone) }
    val recorded by key(range) {
        remember(range) {
            combine(dao.sessions(range.start, range.end), dao.breaks(range.start, range.end),
                dao.reminders(range.start, range.end), ::RecordedAnalytics)
        }.collectAsStateWithLifecycle(initialValue = null)
    }
    val report = remember(recorded, period, zone, now / SECOND, live) {
        recorded?.report(period, zone, now, live)
    }

    fun share(uri: Uri, format: ReportFormat) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = format.mime
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(context.contentResolver, "JAM 20 report", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            context.startActivity(Intent.createChooser(intent, "Share JAM 20 report"))
        } catch (_: android.content.ActivityNotFoundException) {
            scope.launch { messages.showSnackbar("No sharing app is available.") }
        }
    }

    LaunchedEffect(download.message) {
        val message = download.message ?: return@LaunchedEffect
        val file = download.last.takeIf { message.startsWith("Report saved") }
        val action = messages.showSnackbar(message, actionLabel = file?.let { "Share" })
        downloads.consumeMessage(message)
        if (action == SnackbarResult.ActionPerformed && file != null) share(file.uri, file.format)
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val request = pendingSave
        pendingSave = null
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null && request != null) {
            downloads.save(
                ReportFormat.valueOf(request[0]), ReportingPeriod(LocalDate.parse(request[1]), LocalDate.parse(request[2])),
                ZoneId.of(request[3]), uri)
        }
    }

    Box(Modifier.fillMaxSize().padding(padding)) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 72.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Text("Analytics", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                Text("Screen time and eye break trends", color = Muted)
            }
            item {
                JamCard {
                    var expanded by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton(onClick = { expanded = true }) { Text("${filter.label}  ▾") }
                        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                            PeriodFilter.entries.forEach { option ->
                                DropdownMenuItem(text = { Text(option.label) }, onClick = {
                                    expanded = false
                                    if (option == PeriodFilter.CUSTOM) dateEditor = true
                                    else {
                                        filter = option
                                        offset = 0
                                    }
                                })
                            }
                        }
                    }
                    Text(if (period.start == period.end) dateTitle(period.start)
                        else "${dateTitle(period.start)} – ${dateTitle(period.end)}", color = Muted)
                    if (filter.calendar) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = { offset-- }, enabled = period.start.year > 1900) { Text("‹ Previous") }
                            TextButton(onClick = { offset++ }, enabled = offset < 0) { Text("Next ›") }
                        }
                    }
                    Button(
                        onClick = { showFormats = true }, enabled = !download.busy && report != null && pendingSave == null,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (download.busy) "Saving report…" else "Download Report") }
                    download.last?.let { file ->
                        TextButton(onClick = { share(file.uri, file.format) }) { Text("Share last report") }
                    }
                }
            }
            if (report == null) {
                item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            } else {
                val totals = report.totals
                item {
                    JamCard {
                        Text("ACTIVE SCREEN TIME", color = Accent, style = MaterialTheme.typography.labelLarge)
                        Text(duration(totals.screen), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                        Text("Daily average  ${duration(totals.screen / period.days)}", color = Muted)
                    }
                }
                item { MetricPair("Completed breaks", "${totals.completed}", "Skipped breaks", "${totals.skipped}") }
                item { MetricPair("Breaks triggered", "${totals.triggered}", "Warning reminders", "${totals.reminders}") }
                item {
                    JamCard {
                        Text("Break completion", color = Muted)
                        SectionTitle(report.completion?.let { "$it%" } ?: "—")
                        LinearProgressIndicator(progress = { (report.completion ?: 0) / 100f },
                            modifier = Modifier.fillMaxWidth(), color = Accent, trackColor = Outline)
                        val activeDays = report.daily.count { it.completed > 0 }
                        Text("Completed on $activeDays of ${period.days} days", color = Muted)
                        Text("Based on completed and skipped breaks.", color = Muted,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                item { ScreenTrend(report.daily) }
                item { SectionTitle("Daily breakdown") }
                items(report.daily.asReversed(), key = { "day:${it.date}" }) { day ->
                    JamCard {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(dateTitle(day.date), Modifier.weight(1f), fontWeight = FontWeight.Medium)
                            Text(duration(day.screen), color = Accent)
                        }
                        Text("${day.completed} completed · ${day.skipped} skipped · ${day.reminders} warnings", color = Muted)
                    }
                }
                item { SectionTitle("Eye break history") }
                if (report.breaks.isEmpty()) item { Text("No eye breaks recorded for this period.", color = Muted) }
                items(report.breaks, key = { "break:${it.id}" }) { row ->
                    JamCard {
                        Text(when (row.status) {
                            "ATTENDED" -> "Completed"
                            "SKIPPED" -> "Skipped"
                            else -> "Pending"
                        }, color = Accent, fontWeight = FontWeight.SemiBold)
                        Text("Triggered ${localTimestamp(row.triggered, zone)}", color = Muted)
                        row.finished?.let { Text("Resolved ${localTimestamp(it, zone)}", color = Muted) }
                    }
                }
            }
        }
        SnackbarHost(messages, Modifier.align(Alignment.BottomCenter))
    }

    if (showFormats) {
        AlertDialog(
            onDismissRequest = { showFormats = false },
            title = { Text("Download Report") },
            text = {
                Column {
                    Text(if (Build.VERSION.SDK_INT >= 29) "Save this period to Downloads."
                    else "Choose Downloads in the Android file picker.")
                    ReportFormat.entries.forEach { format ->
                        TextButton(onClick = {
                            showFormats = false
                            if (Build.VERSION.SDK_INT >= 29) downloads.save(format, period, zone)
                            else {
                                pendingSave = arrayListOf(format.name, period.start.toString(), period.end.toString(), zone.id)
                                val filename = "JAM20-${period.start}-to-${period.end}.${format.extension}"
                                try {
                                    filePicker.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                        addCategory(Intent.CATEGORY_OPENABLE)
                                        type = format.mime
                                        putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                                        putExtra(Intent.EXTRA_TITLE, filename)
                                        putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildRootUri(
                                            "com.android.providers.downloads.documents", "downloads"))
                                    })
                                } catch (_: android.content.ActivityNotFoundException) {
                                    pendingSave = null
                                    scope.launch { messages.showSnackbar("Android’s file picker is unavailable.") }
                                }
                            }
                        }) { Text(format.label) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showFormats = false }) { Text("Cancel") } },
        )
    }
    if (dateEditor) {
        ReportDateDialog(period, today, onClose = { dateEditor = false }) {
            start = it.start.toString()
            end = it.end.toString()
            filter = PeriodFilter.CUSTOM
            dateEditor = false
        }
    }
}

@Composable
private fun ScreenTrend(days: List<AnalyticsDay>) {
    val size = ((days.size + 29) / 30).coerceAtLeast(1)
    val values = remember(days) { days.chunked(size).map { bucket -> bucket.sumOf { it.screen } / bucket.size } }
    val max = (values.maxOrNull() ?: 0).coerceAtLeast(1)
    JamCard {
        SectionTitle("Screen usage trend")
        if (values.all { it == 0L }) {
            Text("No screen time recorded for this period.", color = Muted)
        } else {
            Text("Peak ${duration(max)}", color = Muted)
            Canvas(Modifier.fillMaxWidth().height(108.dp)) {
                val width = this.size.width / values.size
                drawLine(Outline, Offset(0f, this.size.height - 1f), Offset(this.size.width, this.size.height - 1f))
                values.forEachIndexed { index, value ->
                    val height = this.size.height * value / max
                    if (height > 0) {
                        drawRoundRect(Accent, Offset(index * width + width * .13f, this.size.height - height),
                            Size(width * .74f, height), CornerRadius(3.dp.toPx()))
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val label = DateTimeFormatter.ofPattern("MMM d")
                Text(days.first().date.format(label), color = Muted)
                if (days.size > 1) Text(days.last().date.format(label), color = Muted)
            }
            if (size > 1) Text("Bars show daily averages across up to $size days.", color = Muted)
        }
    }
}

@Composable
private fun ReportDateDialog(
    initial: ReportingPeriod, today: LocalDate, onClose: () -> Unit, onSelect: (ReportingPeriod) -> Unit,
) {
    var first by rememberSaveable { mutableStateOf(initial.start.toString()) }
    var last by rememberSaveable { mutableStateOf(initial.end.toString()) }
    var editingStart by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val start = LocalDate.parse(first)
    val end = LocalDate.parse(last)
    val valid = start <= end && end <= today
    if (editingStart != null) {
        HistoryPicker(if (editingStart == true) start else end, today, onDismiss = { editingStart = null }) {
            if (editingStart == true) first = it.toString() else last = it.toString()
            editingStart = null
        }
    } else {
        AlertDialog(
            onDismissRequest = onClose,
            title = { Text("Custom Date Range") },
            text = {
                Column {
                    TextButton(onClick = { editingStart = true }) { Text("From ${dateTitle(start)}") }
                    TextButton(onClick = { editingStart = false }) { Text("Through ${dateTitle(end)}") }
                    if (!valid) Text("Choose an end date on or after the start date.", color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = { TextButton(onClick = { onSelect(ReportingPeriod(start, end)) }, enabled = valid) { Text("Apply") } },
            dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
        )
    }
}

private fun localTimestamp(epoch: Long, zone: ZoneId): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .format(Instant.ofEpochMilli(epoch).atZone(zone))
