package com.jam20.eyes

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.net.toUri
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

class MainActivity : ComponentActivity() {
    private val settings by lazy { SettingsStore(this) }
    private val dao by lazy { TrackerDatabase.get(this).tracker() }
    private val usage by lazy { UsageReader(this) }
    private var refresh by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { JamTheme { App() } }
    }

    override fun onResume() {
        super.onResume()
        refresh++
    }

    private fun showBreak(id: String, autoAttend: Boolean) {
        startActivity(Intent(this, BreakActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(BreakActivity.CYCLE_ID, id)
            .putExtra(BreakActivity.AUTO_ATTEND, autoAttend))
    }

    private fun openSettings(action: String, packageData: Boolean = false): Boolean {
        val intent = Intent(action)
        if (packageData) intent.data = "package:$packageName".toUri()
        return try {
            startActivity(intent)
            true
        } catch (_: android.content.ActivityNotFoundException) {
            false
        }
    }

    @Composable
    private fun App() {
        val scope = rememberCoroutineScope()
        val snackbar = remember { SnackbarHostState() }
        val options by settings.options.collectAsStateWithLifecycle(initialValue = null)
        val live by TrackerRuntime.state.collectAsStateWithLifecycle()
        var page by rememberSaveable { mutableStateOf(Page.Home) }
        var presentedBreak by rememberSaveable { mutableStateOf<String?>(null) }
        val ready = live?.cycle?.takeIf { it.pending && it.attendingUntil == 0L }
        LaunchedEffect(ready?.id) {
            if (ready != null && presentedBreak != ready.id && lifecycle.currentState == Lifecycle.State.RESUMED) {
                presentedBreak = ready.id
                showBreak(ready.id, autoAttend = true)
            }
        }
        val current = options
        var askedForNotifications by rememberSaveable { mutableStateOf(false) }
        val requestNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            refresh++
        }

        fun launchSettings(action: String, packageData: Boolean = false) {
            if (!openSettings(action, packageData)) scope.launch { snackbar.showSnackbar("This settings screen is unavailable on this device.") }
        }

        fun enable() {
            scope.launch {
                try {
                    settings.change { it.copy(enabled = true, onboarded = true) }
                    TrackingService.start(this@MainActivity)
                } catch (_: IllegalStateException) {
                    settings.change { it.copy(enabled = false) }
                    snackbar.showSnackbar("Android could not start tracking. Try again with JAM 20 open.")
                } catch (_: SecurityException) {
                    settings.change { it.copy(enabled = false) }
                    snackbar.showSnackbar("Android denied background tracking on this device.")
                }
            }
        }

        fun change(transform: (Options) -> Options) {
            scope.launch { settings.change(transform) }
        }

        fun permissions(): PermissionActions = PermissionActions(
            notification = getSystemService(NotificationManager::class.java).areNotificationsEnabled() &&
                (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED),
            usage = usage.allowed(),
            fullScreen = Build.VERSION.SDK_INT < 34 || getSystemService(NotificationManager::class.java).canUseFullScreenIntent(),
            battery = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName),
            onNotification = {
                if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                    (!askedForNotifications || shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))
                ) {
                    askedForNotifications = true
                    requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    startActivity(intent)
                }
            },
            onUsage = { launchSettings(Settings.ACTION_USAGE_ACCESS_SETTINGS) },
            onFullScreen = { if (Build.VERSION.SDK_INT >= 34) launchSettings(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, true) },
            onBattery = { launchSettings(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) },
        )

        Scaffold(
            containerColor = Ink,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (current?.onboarded == true) NavigationBar(containerColor = Panel) {
                    Page.entries.forEach { item ->
                        NavigationBarItem(
                            selected = item == page, onClick = { page = item },
                            icon = { PageIcon(item, item == page) }, label = { Text(item.name) },
                        )
                    }
                }
            },
        ) { padding ->
            if (current == null) {
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                return@Scaffold
            }
            val permissions = remember(refresh) { permissions() }
            if (!current.onboarded) {
                LazyColumn(Modifier.padding(padding), contentPadding = PaddingValues(22.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    item {
                        Text("JAM 20", color = Accent, style = MaterialTheme.typography.labelLarge, letterSpacing = 4.sp)
                        Spacer(Modifier.height(14.dp))
                        Text("Rest your eyes.\nBuild a better rhythm.", style = MaterialTheme.typography.headlineLarge)
                        Text("JAM 20 reminds you to look 20 feet away for 20 seconds after 20 minutes of screen-on time.", color = Muted)
                    }
                    item { PermissionCards(permissions) }
                    item {
                        Button(onClick = { change { it.copy(onboarded = true) } }, modifier = Modifier.fillMaxWidth()) {
                            Text("Continue to JAM 20")
                        }
                    }
                }
                return@Scaffold
            }
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(refresh) {
                while (true) {
                    now = System.currentTimeMillis()
                    delay(250)
                }
            }
            val zone = ZoneId.systemDefault()
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            when (page) {
                Page.Home -> DailyPage(
                    padding, today, zone, now, live, current, permissions, refresh, false,
                    onStart = { enable() }, onStop = { change { it.copy(enabled = false) } },
                )
                Page.Analytics -> AnalyticsPage(padding, today, zone, now, live)
                Page.History -> DailyPage(padding, today, zone, now, live, current, permissions, refresh, true)
                Page.Settings -> SettingsPage(padding, current, live != null, permissions, { enable() }, ::change)
            }
        }
    }

    @Composable
    private fun DailyPage(
        padding: PaddingValues, today: LocalDate, zone: ZoneId, now: Long, live: TrackerView?,
        options: Options, permissions: PermissionActions, refresh: Int, history: Boolean,
        onStart: () -> Unit = {}, onStop: () -> Unit = {},
    ) {
        var selected by rememberSaveable { mutableStateOf<String?>(null) }
        var picker by remember { mutableStateOf(false) }
        val date = if (history) selected?.let(LocalDate::parse) ?: today else today
        val range = remember(date, zone) { date.range(zone) }
        val sessions by remember(range) { dao.sessions(range.start, range.end) }.collectAsStateWithLifecycle(emptyList())
        val breaks by remember(range) { dao.breaks(range.start, range.end) }.collectAsStateWithLifecycle(emptyList())
        val events by remember(range) { dao.events(range.start, range.end) }.collectAsStateWithLifecycle(emptyList())
        val usageData by produceState(UsageDay(emptyList(), null), date, zone, refresh, today) {
            value = UsageDay(emptyList(), null)
            do {
                value = usage.read(date, zone)
                if (date == today) delay(MINUTE)
            } while (date == today)
        }
        val summary = summarize(range, sessions, breaks, now, live)
        val opened = live?.cycle
        val elapsed = SystemClock.elapsedRealtime()
        val measured = opened?.let { accumulate(it.used, it.checkpointElapsed, elapsed, it.isScreenOn, it.pending) } ?: 0
        val left = (options.workMs - measured).coerceAtLeast(0)

        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(13.dp),
        ) {
            item {
                if (history) {
                    Text("History", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                    TextButton(onClick = { picker = true }, contentPadding = PaddingValues(0.dp)) { Text("${dateTitle(date)}  ▾") }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("JAM 20", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                        Surface(color = if (live != null) Color(0xFF352419) else Panel, shape = RoundedCornerShape(18.dp)) {
                            Text(if (live != null) "● ACTIVE" else "○ STOPPED", Modifier.padding(vertical = 8.dp, horizontal = 11.dp),
                                color = if (live != null) Accent else Muted, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Text("Your Digital Eye Care Companion", color = Muted)
                }
            }
            if (!history) item {
                JamCard {
                    Text("NEXT EYE BREAK", color = Accent, style = MaterialTheme.typography.labelMedium, letterSpacing = 1.8.sp)
                    Text(
                        when {
                            live == null -> "—"
                            opened?.pending == true -> "Break ready"
                            else -> clock(left)
                        },
                        fontSize = if (opened?.pending == true) 39.sp else 58.sp, lineHeight = 62.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    LinearProgressIndicator(
                        progress = { if (live == null) 0f else (measured.toFloat() / options.workMs).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(5.dp), color = Accent, trackColor = Outline,
                    )
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(if (live == null) "Enable tracking to begin" else "Screen-on time only", color = Muted,
                            modifier = Modifier.weight(1f))
                        TextButton(onClick = if (live != null) onStop else onStart) {
                            Text(if (live != null) "Stop tracking" else if (options.enabled) "Resume tracking" else "Start tracking")
                        }
                    }
                    if (opened?.pending == true) {
                        Button(onClick = {
                            showBreak(opened.id, autoAttend = false)
                        }) { Text("Open eye break") }
                    }
                }
            }
            item {
                SectionTitle(if (history) "Daily summary" else "Today")
                if (!history) Text(dateTitle(today), color = Muted)
            }
            item {
                MetricPair("Screen time", duration(summary.screen), "Breaks triggered", breaks.size.toString())
            }
            item { MetricPair("Attended", summary.attended.toString(), "Skipped", summary.skipped.toString()) }
            item { MetricPair("Total break time", duration(summary.rest), "Screen-on sessions", summary.sessions.toString()) }
            item {
                MetricPair("Average session", duration(if (summary.sessions == 0) 0 else summary.screen / summary.sessions),
                    "Screen unlocks", usageData.unlocks?.toString() ?: "—")
            }
            item {
                JamCard {
                    Text("Most-used application", color = Muted)
                    Text(usageData.applications.firstOrNull()?.label ?: "—", style = MaterialTheme.typography.titleLarge)
                    Text("App usage estimates foreground visibility while the screen is interactive and unlocked.", color = Muted)
                    if (!permissions.usage && usageData.applications.isEmpty()) {
                        TextButton(onClick = permissions.onUsage, contentPadding = PaddingValues(0.dp)) { Text("Grant Usage Access") }
                    }
                }
            }
            if (usageData.applications.isNotEmpty()) item { SectionTitle("App usage") }
            items(if (history) usageData.applications else usageData.applications.take(5), key = { it.packageName }) { app ->
                JamCard {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(app.label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(duration(app.duration), color = Accent)
                    }
                }
            }
            item { SectionTitle("Activity timeline") }
            if (events.isEmpty()) item { Text("No activity recorded for this date.", color = Muted) }
            items(if (history) events else events.take(12), key = { it.id }) { event ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("●", color = Accent, fontSize = 9.sp)
                    Spacer(Modifier.width(10.dp))
                    Text(event.kind, Modifier.weight(1f))
                    Text(timeTitle(event.at, zone), color = Muted)
                }
            }
            if (history && breaks.isNotEmpty()) {
                item { SectionTitle("Break records") }
                items(breaks, key = { it.id }) { event ->
                    JamCard {
                        Text(event.status.lowercase().replaceFirstChar { it.titlecase() }, color = Accent)
                        Text("Triggered ${timeTitle(event.triggered, zone)}", color = Muted)
                        event.finished?.let { Text("Finished ${timeTitle(it, zone)}", color = Muted) }
                        if (event.duration > 0) {
                            val spent = duration(event.duration)
                            Text(if (event.status == "ATTENDED") spent else "Partial break · $spent")
                        }
                    }
                }
            }
        }

        if (picker) HistoryPicker(date, today, onDismiss = { picker = false }, onSelect = {
            selected = it.toString()
            picker = false
        })
    }

    @Composable
    private fun AnalyticsPage(padding: PaddingValues, today: LocalDate, zone: ZoneId, now: Long, live: TrackerView?) {
        var monthly by rememberSaveable { mutableStateOf(false) }
        var offset by rememberSaveable { mutableIntStateOf(0) }
        val weekday = java.time.temporal.WeekFields.of(java.util.Locale.getDefault()).firstDayOfWeek
        val weekStart = today.with(java.time.temporal.TemporalAdjusters.previousOrSame(weekday))
        val first = if (monthly) today.withDayOfMonth(1).plusMonths(offset.toLong()) else weekStart.plusWeeks(offset.toLong())
        val end = if (monthly) first.plusMonths(1) else first.plusWeeks(1)
        val span = DayRange(first.range(zone).start, end.range(zone).start)
        val sessions by remember(span) { dao.sessions(span.start, span.end) }.collectAsStateWithLifecycle(emptyList())
        val breaks by remember(span) { dao.breaks(span.start, span.end) }.collectAsStateWithLifecycle(emptyList())
        val dates = remember(first, end) { generateSequence(first) { it.plusDays(1).takeIf { next -> next < end } }.toList() }
        val days = dates.map { day -> summarize(day.range(zone), sessions, emptyList(), now, live).screen }
        val elapsedDays = dates.count { it <= today }.coerceAtLeast(1)
        val attended = breaks.count { it.status == "ATTENDED" }
        val skipped = breaks.count { it.status == "SKIPPED" }
        val decided = attended + skipped

        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item { Text("Analytics", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilterChip(!monthly, {
                        monthly = false
                        offset = 0
                    }, label = { Text("Weekly") })
                    FilterChip(monthly, {
                        monthly = true
                        offset = 0
                    }, label = { Text("Monthly") })
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { offset-- }) { Text("‹ Previous") }
                    Text(
                        if (monthly) first.format(DateTimeFormatter.ofPattern("MMMM yyyy")) else
                            "${first.format(DateTimeFormatter.ofPattern("MMM d"))} – ${end.minusDays(1).format(DateTimeFormatter.ofPattern("MMM d"))}",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    TextButton(onClick = { offset++ }, enabled = offset < 0) { Text("Next ›") }
                }
            }
            item { MetricPair("Screen time", duration(days.sum()), "Breaks attended", attended.toString()) }
            item {
                if (monthly) MetricPair("Breaks skipped", skipped.toString(), "Average daily", duration(days.sum() / elapsedDays))
                else JamCard { Text("Breaks skipped", color = Muted); SectionTitle(skipped.toString()) }
            }
            if (monthly) item {
                JamCard {
                    Text("Break attendance", color = Muted)
                    SectionTitle(if (decided == 0) "—" else "${100 * attended / decided}%")
                    Text("Attended out of completed and skipped breaks", color = Muted)
                }
            }
            item {
                JamCard {
                    SectionTitle("Daily screen time")
                    val peak = (days.maxOrNull() ?: 0).coerceAtLeast(1)
                    dates.zip(days).forEach { (date, total) ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(date.format(DateTimeFormatter.ofPattern(if (monthly) "d MMM" else "EEE")), Modifier.width(48.dp), color = Muted)
                            LinearProgressIndicator(
                                progress = { total.toFloat() / peak }, modifier = Modifier.weight(1f).height(7.dp),
                                color = Accent, trackColor = Outline,
                            )
                            Text(duration(total), Modifier.width(78.dp), maxLines = 1, color = Muted)
                        }
                    }
                }
            }
        }
    }
}

internal enum class Page { Home, Analytics, History, Settings }

@Composable
private fun PageIcon(page: Page, selected: Boolean) {
    val color = if (selected) Accent else Muted
    Canvas(Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val stroke = 1.7.dp.toPx()
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(color, Offset(x1 * w, y1 * h), Offset(x2 * w, y2 * h), stroke)
        when (page) {
            Page.Home -> {
                line(.12f, .45f, .5f, .12f)
                line(.5f, .12f, .88f, .45f)
                line(.22f, .39f, .22f, .86f)
                line(.78f, .39f, .78f, .86f)
                line(.22f, .86f, .78f, .86f)
            }
            Page.Analytics -> {
                line(.16f, .85f, .86f, .85f)
                line(.29f, .72f, .29f, .48f)
                line(.51f, .72f, .51f, .18f)
                line(.73f, .72f, .73f, .34f)
            }
            Page.History -> {
                drawRect(color, Offset(.17f * w, .23f * h), Size(.66f * w, .63f * h), style = Stroke(stroke))
                line(.17f, .43f, .83f, .43f)
                line(.35f, .12f, .35f, .33f)
                line(.65f, .12f, .65f, .33f)
            }
            Page.Settings -> {
                drawCircle(color, .34f * w, style = Stroke(stroke))
                drawCircle(color, .11f * w, style = Stroke(stroke))
                line(.5f, .04f, .5f, .17f)
                line(.5f, .83f, .5f, .96f)
                line(.04f, .5f, .17f, .5f)
                line(.83f, .5f, .96f, .5f)
            }
        }
    }
}

internal data class Summary(val screen: Long, val sessions: Int, val attended: Int, val skipped: Int, val rest: Long)

internal fun summarize(span: DayRange, sessions: List<ScreenSession>, breaks: List<BreakRecord>, now: Long, live: TrackerView?): Summary {
    val segments = sessions.map {
        val end = if (!it.closed && live?.cycle?.sessionId == it.id) maxOf(now, it.ended) else it.ended
        overlap(it.started, end, span.start, span.end)
    }
    return Summary(
        segments.sum(), segments.count { it > 0 }, breaks.count { it.status == "ATTENDED" },
        breaks.count { it.status == "SKIPPED" }, breaks.sumOf { it.duration },
    )
}

internal fun dateTitle(day: LocalDate): String = day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG))
private fun timeTitle(at: Long, zone: ZoneId): String =
    Instant.ofEpochMilli(at).atZone(zone).format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))

@Composable
private fun MetricPair(a: String, first: String, b: String, second: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        JamCard(Modifier.weight(1f)) {
            Text(a, color = Muted, style = MaterialTheme.typography.labelMedium)
            Text(first, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        }
        JamCard(Modifier.weight(1f)) {
            Text(b, color = Muted, style = MaterialTheme.typography.labelMedium)
            Text(second, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HistoryPicker(selected: LocalDate, today: LocalDate, onDismiss: () -> Unit, onSelect: (LocalDate) -> Unit) {
    val state = rememberDatePickerState(
        initialSelectedDateMillis = selected.range(ZoneOffset.UTC).start,
        yearRange = minOf(1900, today.year)..today.year,
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= today.range(ZoneOffset.UTC).start
        },
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                state.selectedDateMillis?.let { onSelect(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
            }, enabled = state.selectedDateMillis != null) { Text("View date") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    ) { DatePicker(state) }
}
