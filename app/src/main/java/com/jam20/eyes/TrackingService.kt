package com.jam20.eyes

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.room.withTransaction
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import java.time.LocalDate

internal data class TrackerView(val cycle: Cycle, val options: Options)
internal enum class BreakAction { ATTEND, SKIP, COMPLETE }

internal object TrackerRuntime {
    val state = MutableStateFlow<TrackerView?>(null)
    var command: ((String, BreakAction) -> Unit)? = null
}

private data class Stamp(val elapsed: Long, val wall: Long) {
    companion object {
        fun now() = Stamp(SystemClock.elapsedRealtime(), System.currentTimeMillis())
    }
}

private sealed interface Signal {
    data class Screen(val on: Boolean, val at: Stamp) : Signal
    data class Configure(val options: Options) : Signal
    data class Break(val id: String, val action: BreakAction, val at: Stamp) : Signal
    data object Tick : Signal
}

class TrackingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val inbox = Channel<Signal>(Channel.UNLIMITED)
    private val database by lazy { TrackerDatabase.get(this) }
    private val dao get() = database.tracker()
    private val notifications by lazy { Reminders(this) }
    private val settings by lazy { SettingsStore(this) }
    private val analytics by lazy { UsageReader(this) }
    private val power by lazy { getSystemService(PowerManager::class.java) }

    private lateinit var cycle: Cycle
    private lateinit var options: Options
    private var ticker: Job? = null
    private var archive: Job? = null
    private var archiveDate: LocalDate? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            inbox.trySend(Signal.Screen(intent.action == Intent.ACTION_SCREEN_ON, Stamp.now()))
        }
    }

    override fun onCreate() {
        super.onCreate()
        ServiceCompat.startForeground(
            this, Reminders.SERVICE, notifications.persistent(),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        ContextCompat.registerReceiver(
            this, screenReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        TrackerRuntime.command = { id, action -> inbox.trySend(Signal.Break(id, action, Stamp.now())) }
        scope.launch {
            try {
                options = settings.options.first()
                val start = Stamp.now()
                recover(start, power.isInteractive)
                if (!options.enabled) {
                    stopTracking(Stamp.now())
                    return@launch
                }
                if (cycle.pending && cycle.attendingUntil == 0L) {
                    publish()
                    notifications.restoreBreak(cycle, options)
                }
                scope.launch { settings.options.collect { inbox.send(Signal.Configure(it)) } }
                for (signal in inbox) {
                    val at = when (signal) {
                        is Signal.Screen -> signal.at
                        is Signal.Break -> signal.at
                        else -> Stamp.now()
                    }
                    when (signal) {
                        is Signal.Screen -> {
                            if (at.elapsed < start.elapsed) continue
                            screen(signal.on, at)
                        }
                        is Signal.Configure -> {
                            options = signal.options
                            if (!options.enabled) {
                                stopTracking(at)
                                break
                            }
                        }
                        is Signal.Break -> handleBreak(signal)
                        Signal.Tick -> if (power.isInteractive != cycle.isScreenOn) {
                            screen(power.isInteractive, at)
                        }
                    }
                    evaluate(at)
                    publish()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.e("JAM20", "Tracking failed", error)
                stopSelf()
            }
        }
    }

    private suspend fun recover(at: Stamp, interactive: Boolean) {
        val boot = Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, 0)
        val stored = dao.cycle()
        cycle = stored ?: Cycle(bootCount = boot)
        val sameBoot = cycle.bootCount == boot && cycle.checkpointElapsed <= at.elapsed
        if (cycle.pending && (!sameBoot || !options.enabled || cycle.attendingUntil > 0 || at.elapsed >= cycle.pendingUntil)) {
            resolve(false, Stamp(cycle.checkpointElapsed, cycle.checkpointWall))
        }
        if (!sameBoot || !options.enabled) {
            val old = cycle
            cycle = Cycle(bootCount = boot, checkpointElapsed = at.elapsed, checkpointWall = at.wall)
            database.withTransaction {
                old.sessionId?.let { dao.updateSession(it, old.checkpointWall, true) }
                dao.saveCycle(cycle)
            }
        } else if (stored != null) {
            val saved = cycle
            val events = if (at.wall >= saved.checkpointWall && options.enabled) {
                analytics.screenChanges(saved.checkpointWall, at.wall)
            } else null
            if (events != null && (events.isNotEmpty() || saved.isScreenOn == interactive) &&
                kotlin.math.abs((at.wall - saved.checkpointWall) - (at.elapsed - saved.checkpointElapsed)) < 5 * SECOND
            ) {
                for ((wall, on) in events) {
                    val elapsed = (at.elapsed - (at.wall - wall)).coerceIn(saved.checkpointElapsed, at.elapsed)
                    screen(on, Stamp(elapsed, wall))
                }
                checkpoint(at)
            } else if (saved.isScreenOn) {
                screen(false, Stamp(saved.checkpointElapsed, saved.checkpointWall))
            }
        }
        screen(options.enabled && interactive, at)
    }

    private suspend fun checkpoint(at: Stamp) {
        cycle = cycle.copy(
            used = accumulate(cycle.used, cycle.checkpointElapsed, at.elapsed, cycle.isScreenOn, cycle.pending),
            checkpointElapsed = maxOf(cycle.checkpointElapsed, at.elapsed),
            checkpointWall = at.wall,
        )
        database.withTransaction {
            cycle.sessionId?.let { dao.updateSession(it, at.wall, false) }
            dao.saveCycle(cycle)
        }
    }

    private suspend fun screen(on: Boolean, stamp: Stamp, endLabel: String = "Screen OFF") {
        if (on == cycle.isScreenOn) return
        val at = if (stamp.elapsed < cycle.checkpointElapsed) {
            Stamp(cycle.checkpointElapsed, cycle.checkpointWall)
        } else stamp
        val prior = cycle
        val sessionId = if (on) java.util.UUID.randomUUID().toString() else null
        cycle = prior.copy(
            used = accumulate(prior.used, prior.checkpointElapsed, at.elapsed, prior.isScreenOn, prior.pending),
            sessionId = sessionId, checkpointElapsed = at.elapsed, checkpointWall = at.wall,
        )
        database.withTransaction {
            if (on && sessionId != null) {
                dao.saveSession(ScreenSession(sessionId, at.wall, at.wall))
                dao.addEvent(TimelineEvent("$sessionId:on", at.wall, "Screen ON"))
            } else if (prior.sessionId != null) {
                dao.updateSession(prior.sessionId, at.wall, true)
                dao.addEvent(TimelineEvent("${prior.sessionId}:off", at.wall, endLabel))
            }
            dao.saveCycle(cycle)
        }
        if (!on && cycle.attendingUntil > 0) resolve(false, at)
    }

    private suspend fun evaluate(at: Stamp) {
        if (cycle.pending) {
            val timeout = if (cycle.attendingUntil > 0) cycle.attendingUntil + 2 * SECOND else cycle.pendingUntil
            if (at.elapsed >= timeout) resolve(false, at)
        }
        if (cycle.isScreenOn && !cycle.pending) {
            val used = accumulate(cycle.used, cycle.checkpointElapsed, at.elapsed, true, false)
            when (threshold(used, options.warningMs, options.workMs, cycle.warned)) {
                Threshold.BREAK -> {
                    cycle = cycle.copy(
                        used = used, checkpointElapsed = at.elapsed, checkpointWall = at.wall,
                        pendingUntil = at.elapsed + MINUTE, restMs = options.restMs,
                    )
                    database.withTransaction {
                        dao.addBreak(BreakRecord(cycle.id, at.wall))
                        dao.addEvent(TimelineEvent("${cycle.id}:trigger", at.wall, "Break Triggered"))
                        dao.saveCycle(cycle)
                    }
                    publish()
                    notifications.breakReady(cycle, options)
                }
                Threshold.WARNING -> {
                    cycle = cycle.copy(warned = true)
                    val label = if (notifications.alertsEnabled(options)) "Warning Notification" else "Warning due · alerts off"
                    database.withTransaction {
                        dao.addEvent(TimelineEvent("${cycle.id}:warning", at.wall, label))
                        dao.saveCycle(cycle)
                    }
                    notifications.warn(cycle.id, options)
                }
                Threshold.NONE -> Unit
            }
        }
        if (cycle.isScreenOn && at.elapsed - cycle.checkpointElapsed >= 30 * SECOND) checkpoint(at)
        val today = LocalDate.now()
        if (today != archiveDate) {
            archiveDate = today
            archive?.cancel()
            archive = scope.launch {
                analytics.read(today.minusDays(1))
                analytics.read(today.minusDays(2))
            }
        }
        schedule()
    }

    private fun schedule() {
        ticker?.cancel()
        val next = when {
            cycle.pending && cycle.attendingUntil > 0 -> cycle.attendingUntil + 2 * SECOND
            cycle.pending -> cycle.pendingUntil
            cycle.isScreenOn -> {
                val boundary = if (cycle.warned) options.workMs else options.warningMs
                minOf(cycle.checkpointElapsed + (boundary - cycle.used), cycle.checkpointElapsed + 30 * SECOND)
            }
            else -> return
        }
        ticker = scope.launch {
            delay((next - SystemClock.elapsedRealtime()).coerceAtLeast(1))
            inbox.send(Signal.Tick)
        }
    }

    private suspend fun handleBreak(signal: Signal.Break) {
        if (cycle.id != signal.id || !cycle.pending) return
        when (signal.action) {
            BreakAction.ATTEND -> if (cycle.attendingUntil == 0L && cycle.isScreenOn &&
                power.isInteractive && signal.at.elapsed < cycle.pendingUntil
            ) {
                cycle = cycle.copy(attendingUntil = signal.at.elapsed + cycle.restMs)
                dao.saveCycle(cycle)
                notifications.clearAlerts()
            }
            BreakAction.SKIP -> resolve(false, signal.at)
            BreakAction.COMPLETE -> if (cycle.attendingUntil > 0 && signal.at.elapsed >= cycle.attendingUntil &&
                cycle.isScreenOn && power.isInteractive
            ) {
                resolve(true, signal.at)
            }
        }
    }

    private suspend fun resolve(attended: Boolean, stamp: Stamp) {
        val prior = cycle
        val at = if (attended) {
            Stamp(prior.attendingUntil, stamp.wall - (stamp.elapsed - prior.attendingUntil))
        } else stamp
        cycle = Cycle(
            bootCount = prior.bootCount, checkpointElapsed = at.elapsed, checkpointWall = at.wall,
            sessionId = prior.sessionId,
        )
        val restTime = when {
            attended -> prior.restMs
            prior.attendingUntil == 0L -> 0
            else -> (at.elapsed - (prior.attendingUntil - prior.restMs)).coerceIn(0, prior.restMs - 1)
        }
        database.withTransaction {
            dao.finishBreak(prior.id, at.wall, if (attended) "ATTENDED" else "SKIPPED", restTime)
            dao.addEvent(TimelineEvent("${prior.id}:end", at.wall, if (attended) "Break Attended" else "Break Skipped"))
            dao.saveCycle(cycle)
        }
        notifications.clearAlerts()
    }

    private fun publish() {
        TrackerRuntime.state.value = TrackerView(cycle, options)
    }

    private suspend fun stopTracking(at: Stamp) {
        if (cycle.pending) resolve(false, at)
        screen(false, at, "Tracking stopped")
        cycle = Cycle(bootCount = cycle.bootCount, checkpointElapsed = at.elapsed, checkpointWall = at.wall)
        dao.saveCycle(cycle)
        TrackerRuntime.state.value = null
        notifications.clearAlerts()
        stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        unregisterReceiver(screenReceiver)
        TrackerRuntime.command = null
        TrackerRuntime.state.value = null
        notifications.clearAlerts()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, TrackingService::class.java))
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val result = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val options = SettingsStore(context).options.first()
                if (options.enabled && options.boot) TrackingService.start(context)
            } catch (error: Exception) {
                Log.w("JAM20", "Android did not restore background tracking", error)
            } finally {
                result.finish()
            }
        }
    }
}
