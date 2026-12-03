package com.jam20.eyes

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

internal data class PermissionActions(
    val notification: Boolean, val usage: Boolean, val fullScreen: Boolean, val battery: Boolean,
    val onNotification: () -> Unit, val onUsage: () -> Unit, val onFullScreen: () -> Unit, val onBattery: () -> Unit,
)

@Composable
internal fun PermissionCards(permissions: PermissionActions) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PermissionCard(
            "Notifications", "Allow the advance warning, break alert, and persistent tracking notification.",
            permissions.notification, permissions.onNotification,
        )
        PermissionCard(
            "Usage Access", "Enable app usage estimates, unlock counts, and recovery of screen state after process loss.",
            permissions.usage, permissions.onUsage,
        )
        PermissionCard(
            "Full-screen alerts", "Android may open the break screen automatically. The break alert also opens it with one tap.",
            permissions.fullScreen, permissions.onFullScreen,
        )
        PermissionCard(
            "Battery optimization", "Optional. If your phone stops tracking in the background, review JAM 20 in Android battery settings.",
            permissions.battery, permissions.onBattery,
        )
        Text(
            "Background tracking uses an Android foreground service. Automatic startup after reboot is controlled in Settings.",
            color = Muted, style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun PermissionCard(title: String, detail: String, allowed: Boolean, open: () -> Unit) {
    JamCard {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(detail, color = Muted)
        if (allowed) Text("Enabled", color = Accent, style = MaterialTheme.typography.labelMedium)
        else TextButton(onClick = open, contentPadding = PaddingValues(0.dp)) { Text("Open settings") }
    }
}

@Composable
internal fun SettingsPage(
    padding: PaddingValues, options: Options, active: Boolean, permissions: PermissionActions,
    enable: () -> Unit, change: ((Options) -> Options) -> Unit,
) {
    LazyColumn(
        Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item { Text("Settings", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold) }
        item {
            JamCard {
                Toggle("Screen tracking", options.enabled) { enabled ->
                    if (enabled) enable() else change { it.copy(enabled = false) }
                }
                if (options.enabled && !active) {
                    TextButton(onClick = enable) { Text("Resume background tracking") }
                }
                HorizontalDivider(color = Outline)
                Toggle("Start after reboot", options.boot) { checked -> change { it.copy(boot = checked) } }
            }
        }
        item {
            SectionTitle("Break schedule")
            JamCard {
                NumberSetting("Work interval", options.work, "minutes", 2..120) { n -> change { it.copy(work = n) } }
                HorizontalDivider(color = Outline)
                NumberSetting("Break duration", options.rest, "seconds", 5..120) { n -> change { it.copy(rest = n) } }
                HorizontalDivider(color = Outline)
                NumberSetting("Warning lead time", options.notice, "minutes", 1 until options.work) { n -> change { it.copy(notice = n) } }
            }
        }
        item {
            SectionTitle("Reminder alerts")
            JamCard {
                Toggle("Alarm sound", options.sound) { checked -> change { it.copy(sound = checked) } }
                HorizontalDivider(color = Outline)
                Toggle("Vibration", options.vibration) { checked -> change { it.copy(vibration = checked) } }
            }
        }
        item { SectionTitle("Android permissions") }
        item { PermissionCards(permissions) }
    }
}

@Composable
private fun Toggle(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f))
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
private fun NumberSetting(title: String, amount: Int, unit: String, bounds: IntRange, onChange: (Int) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(title, Modifier.weight(1f))
        TextButton(onClick = { editing = true }) { Text("$amount $unit") }
    }
    if (editing) {
        var input by remember { mutableStateOf(amount.toString()) }
        val parsed = input.toIntOrNull()
        val valid = parsed != null && parsed in bounds
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(title) },
            text = {
                OutlinedTextField(
                    value = input, onValueChange = { input = it }, singleLine = true,
                    label = { Text("${bounds.first}–${bounds.last} $unit") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (parsed != null && valid) {
                        onChange(parsed)
                        editing = false
                    }
                }, enabled = valid) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } },
        )
    }
}
