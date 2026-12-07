package com.jam20.eyes

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

internal const val SECOND = 1_000L
internal const val MINUTE = 60 * SECOND

data class Options(
    val enabled: Boolean = false,
    val boot: Boolean = true,
    val work: Int = 20,
    val rest: Int = 20,
    val notice: Int = 1,
    val sound: Boolean = true,
    val vibration: Boolean = true,
    val onboarded: Boolean = false,
) {
    val workMs get() = work * MINUTE
    val warningMs get() = (work - notice) * MINUTE
    val restMs get() = rest * SECOND
}

private val Context.preferences by preferencesDataStore("options")

class SettingsStore(private val context: Context) {
    private val enabled = booleanPreferencesKey("enabled")
    private val boot = booleanPreferencesKey("boot")
    private val work = intPreferencesKey("work")
    private val rest = intPreferencesKey("rest")
    private val notice = intPreferencesKey("notice")
    private val sound = booleanPreferencesKey("sound")
    private val vibration = booleanPreferencesKey("vibration")
    private val onboarded = booleanPreferencesKey("onboarded")

    private fun read(p: Preferences): Options {
        val interval = (p[work] ?: 20).coerceIn(2, 120)
        return Options(
            p[enabled] ?: false, p[boot] ?: true, interval, (p[rest] ?: 20).coerceIn(5, 120),
            (p[notice] ?: 1).coerceIn(1, interval - 1), p[sound] ?: true,
            p[vibration] ?: true, p[onboarded] ?: false,
        )
    }

    val options = context.preferences.data.map(::read)

    suspend fun change(transform: (Options) -> Options) {
        context.preferences.edit { p ->
            val o = transform(read(p))
            p[enabled] = o.enabled
            p[boot] = o.boot
            p[work] = o.work
            p[rest] = o.rest
            p[notice] = o.notice.coerceIn(1, o.work - 1)
            p[sound] = o.sound
            p[vibration] = o.vibration
            p[onboarded] = o.onboarded
        }
    }
}

@Entity
data class Cycle(
    @PrimaryKey val key: Int = 0,
    val bootCount: Int = -1,
    val id: String = UUID.randomUUID().toString(),
    val used: Long = 0,
    val checkpointElapsed: Long = 0,
    val checkpointWall: Long = 0,
    val sessionId: String? = null,
    val warned: Boolean = false,
    val pendingUntil: Long = 0,
    val attendingUntil: Long = 0,
    val restMs: Long = 20 * SECOND,
) {
    val isScreenOn get() = sessionId != null
    val pending get() = pendingUntil != 0L
}

@Entity(indices = [Index("started")])
data class ScreenSession(
    @PrimaryKey val id: String,
    val started: Long,
    val ended: Long,
    val closed: Boolean = false,
)

@Entity(indices = [Index("triggered")])
data class BreakRecord(
    @PrimaryKey val id: String,
    val triggered: Long,
    val finished: Long? = null,
    val status: String = "PENDING",
    val duration: Long = 0,
)

@Entity(indices = [Index("at")])
data class TimelineEvent(@PrimaryKey val id: String, val at: Long, val kind: String)

@Entity(primaryKeys = ["day", "zone", "packageName"])
data class AppDay(
    val day: String,
    val zone: String,
    val packageName: String,
    val label: String,
    val duration: Long,
)

@Entity(primaryKeys = ["day", "zone"])
data class UnlockDay(val day: String, val zone: String, val count: Int)

private const val SESSIONS_IN_RANGE =
    "SELECT * FROM ScreenSession WHERE started < :end AND (ended >= :start OR closed = 0) ORDER BY started"
private const val BREAKS_IN_RANGE =
    "SELECT * FROM BreakRecord WHERE triggered >= :start AND triggered < :end ORDER BY triggered DESC"
private const val REMINDERS_IN_RANGE =
    "SELECT * FROM TimelineEvent WHERE at >= :start AND at < :end AND kind = 'Warning Notification' ORDER BY at DESC"

@Dao
interface TrackerDao {
    @Query("SELECT * FROM Cycle WHERE `key` = 0") suspend fun cycle(): Cycle?
    @Upsert suspend fun saveCycle(cycle: Cycle)
    @Upsert suspend fun saveSession(session: ScreenSession)
    @Query("UPDATE ScreenSession SET ended = MAX(started, :at), closed = :closed WHERE id = :id")
    suspend fun updateSession(id: String, at: Long, closed: Boolean)
    @Query(SESSIONS_IN_RANGE)
    fun sessions(start: Long, end: Long): Flow<List<ScreenSession>>
    @Query(SESSIONS_IN_RANGE)
    suspend fun reportSessions(start: Long, end: Long): List<ScreenSession>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun addBreak(record: BreakRecord)
    @Query("UPDATE BreakRecord SET finished = :at, status = :status, duration = :duration WHERE id = :id AND status = 'PENDING'")
    suspend fun finishBreak(id: String, at: Long, status: String, duration: Long)
    @Query(BREAKS_IN_RANGE)
    fun breaks(start: Long, end: Long): Flow<List<BreakRecord>>
    @Query(BREAKS_IN_RANGE)
    suspend fun reportBreaks(start: Long, end: Long): List<BreakRecord>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun addEvent(event: TimelineEvent)
    @Query("SELECT * FROM TimelineEvent WHERE at >= :start AND at < :end ORDER BY at DESC, kind")
    fun events(start: Long, end: Long): Flow<List<TimelineEvent>>
    @Query(REMINDERS_IN_RANGE)
    fun reminders(start: Long, end: Long): Flow<List<TimelineEvent>>
    @Query(REMINDERS_IN_RANGE)
    suspend fun reportReminders(start: Long, end: Long): List<TimelineEvent>
    @Query("SELECT * FROM AppDay WHERE day = :day AND zone = :zone ORDER BY duration DESC")
    suspend fun appDays(day: String, zone: String): List<AppDay>
    @Query("DELETE FROM AppDay WHERE day = :day AND zone = :zone")
    suspend fun deleteAppDay(day: String, zone: String)
    @Upsert suspend fun saveAppDays(rows: List<AppDay>)
    @Query("SELECT * FROM UnlockDay WHERE day = :day AND zone = :zone")
    suspend fun unlockDay(day: String, zone: String): UnlockDay?
    @Upsert suspend fun saveUnlockDay(row: UnlockDay)
}

@Database(
    entities = [Cycle::class, ScreenSession::class, BreakRecord::class, TimelineEvent::class, AppDay::class, UnlockDay::class],
    version = 1,
)
abstract class TrackerDatabase : RoomDatabase() {
    abstract fun tracker(): TrackerDao

    companion object {
        @Volatile private var instance: TrackerDatabase? = null

        fun get(context: Context): TrackerDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext, TrackerDatabase::class.java, "jam20.db",
            ).build().also { instance = it }
        }
    }
}
