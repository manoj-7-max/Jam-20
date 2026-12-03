package com.jam20.eyes

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

internal data class UsageDay(val applications: List<AppDay>, val unlocks: Int?)
internal data class DayRange(val start: Long, val end: Long)

internal fun LocalDate.range(zone: ZoneId = ZoneId.systemDefault()) = DayRange(
    atStartOfDay(zone).toInstant().toEpochMilli(),
    plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(),
)

internal class UsageReader(private val context: Context) {
    private val usage get() = context.getSystemService(UsageStatsManager::class.java)
    private val db get() = TrackerDatabase.get(context)
    private val dao get() = db.tracker()

    @Suppress("DEPRECATION")
    fun allowed(): Boolean =
        context.getSystemService(AppOpsManager::class.java).checkOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName,
        ) == AppOpsManager.MODE_ALLOWED

    suspend fun screenChanges(start: Long, end: Long): List<Pair<Long, Boolean>>? = withContext(Dispatchers.IO) {
        if (!allowed()) return@withContext null
        if (end <= start) return@withContext emptyList()
        runCatching {
            val events = usage.queryEvents(start, end)
            buildList {
                val event = UsageEvents.Event()
                while (events.getNextEvent(event)) {
                    when (event.eventType) {
                        UsageEvents.Event.SCREEN_INTERACTIVE -> add(event.timeStamp to true)
                        UsageEvents.Event.SCREEN_NON_INTERACTIVE -> add(event.timeStamp to false)
                    }
                }
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    suspend fun read(day: LocalDate, zone: ZoneId = ZoneId.systemDefault()): UsageDay = withContext(Dispatchers.IO) {
        val key = day.toString()
        val range = day.range(zone)
        val cached = UsageDay(dao.appDays(key, zone.id), dao.unlockDay(key, zone.id)?.count)
        if (!allowed()) return@withContext cached
        val end = minOf(range.end, System.currentTimeMillis())
        if (end <= range.start) return@withContext cached

        val foreground = mutableMapOf<String, MutableSet<String>>()
        val totals = mutableMapOf<String, Long>()
        var interactive = true
        var keyguard = false
        var unlocks = 0
        var eventCount = 0
        var openAt = range.start
        val events = try {
            usage.queryEvents(range.start - 6 * 60 * MINUTE, end)
        } catch (_: SecurityException) {
            return@withContext cached
        } ?: return@withContext cached

        fun account(until: Long) {
            if (interactive && !keyguard && until > openAt) {
                for (packageName in foreground.keys) {
                    totals[packageName] = (totals[packageName] ?: 0) + until - openAt
                }
            }
            openAt = maxOf(openAt, until)
        }

        val event = UsageEvents.Event()
        while (events.getNextEvent(event)) {
            if (event.timeStamp >= range.start) eventCount++
            account(event.timeStamp.coerceIn(range.start, end))
            when (event.eventType) {
                UsageEvents.Event.MOVE_TO_FOREGROUND -> event.packageName?.let { name ->
                    foreground.getOrPut(name) { mutableSetOf() }.add(event.className.orEmpty())
                }
                UsageEvents.Event.MOVE_TO_BACKGROUND -> event.packageName?.let { name ->
                    val activities = foreground[name]
                    if (event.className == null) {
                        foreground.remove(name)
                    } else if (activities != null) {
                        activities.remove(event.className)
                        if (activities.isEmpty()) foreground.remove(name)
                    }
                }
                UsageEvents.Event.SCREEN_INTERACTIVE -> interactive = true
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> interactive = false
                UsageEvents.Event.KEYGUARD_SHOWN -> keyguard = true
                UsageEvents.Event.KEYGUARD_HIDDEN -> {
                    keyguard = false
                    if (event.timeStamp >= range.start) unlocks++
                }
                26, 27 -> { // DEVICE_SHUTDOWN / DEVICE_STARTUP, hidden constants on some SDKs.
                    foreground.clear()
                    interactive = false
                    keyguard = true
                }
            }
        }
        if (eventCount == 0 && cached.unlocks != null) return@withContext cached
        // Usage events are retained by Android for a limited period.
        if (eventCount == 0 && day < LocalDate.now(zone).minusDays(2)) return@withContext cached
        account(end)

        val rows = totals.entries.sortedByDescending { it.value }.map { (pkg, duration) ->
            val label = try {
                context.packageManager.getApplicationInfo(pkg, 0).loadLabel(context.packageManager).toString()
            } catch (_: PackageManager.NameNotFoundException) {
                pkg
            }
            AppDay(key, zone.id, pkg, label, duration)
        }
        databaseWrite(key, zone.id, rows, unlocks)
        UsageDay(rows, unlocks)
    }

    private suspend fun databaseWrite(day: String, zone: String, rows: List<AppDay>, unlocks: Int) {
        db.withTransaction {
            dao.deleteAppDay(day, zone)
            dao.saveAppDays(rows)
            dao.saveUnlockDay(UnlockDay(day, zone, unlocks))
        }
    }
}
