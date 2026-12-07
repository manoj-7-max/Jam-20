package com.jam20.eyes

import android.app.Application
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.ZoneId

internal data class SavedReport(val uri: Uri, val format: ReportFormat)

internal data class DownloadState(
    val busy: Boolean = false,
    val last: SavedReport? = null,
    val message: String? = null,
)

internal class ReportDownloads(private val app: Application) : AndroidViewModel(app) {
    private val status = MutableStateFlow(DownloadState())
    val state = status.asStateFlow()

    fun consumeMessage(message: String) {
        status.update { if (it.message == message) it.copy(message = null) else it }
    }

    fun save(format: ReportFormat, period: ReportingPeriod, zone: ZoneId, destination: Uri? = null) {
        if (status.value.busy) return
        status.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                val uri = withContext(Dispatchers.IO) {
                    val database = TrackerDatabase.get(app)
                    val dao = database.tracker()
                    val span = period.range(zone)
                    val report = database.withTransaction {
                        analyticsReport(
                            period, zone, dao.reportSessions(span.start, span.end),
                            dao.reportBreaks(span.start, span.end), dao.reportReminders(span.start, span.end),
                            System.currentTimeMillis(), TrackerRuntime.state.value,
                        )
                    }
                    val exporter = ReportExport(report, format)
                    when {
                        destination != null -> destination.also { exporter.write(app, it) }
                        Build.VERSION.SDK_INT >= 29 -> exporter.saveToDownloads(app)
                        else -> throw IOException("A destination is required")
                    }
                }
                status.value = DownloadState(
                    last = SavedReport(uri, format),
                    message = if (destination == null) "Report saved to Downloads." else "Report saved.",
                )
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (destination != null) {
                    withContext(Dispatchers.IO) {
                        runCatching { DocumentsContract.deleteDocument(app.contentResolver, destination) }
                    }
                }
                status.update {
                    it.copy(busy = false, message = "Could not save the report. Check available storage and try again.")
                }
            }
        }
    }
}
