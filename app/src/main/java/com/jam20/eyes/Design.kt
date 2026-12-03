package com.jam20.eyes

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale

internal val Accent = Color(0xFFFFAB74)
internal val Ink = Color(0xFF080808)
internal val Panel = Color(0xFF171614)
internal val Muted = Color(0xFFB9B2AA)
internal val Outline = Color(0xFF3A3530)

@Composable
internal fun JamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent, onPrimary = Color(0xFF231104), background = Ink, onBackground = Color.White,
            surface = Panel, onSurface = Color(0xFFF8F4EF), surfaceVariant = Color(0xFF27231F),
            onSurfaceVariant = Muted, outline = Outline, secondaryContainer = Color(0xFF332218),
            onSecondaryContainer = Accent,
        ),
        content = content,
    )
}

@Composable
internal fun JamCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier.fillMaxWidth(), RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
internal fun SectionTitle(title: String) {
    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
}

internal fun clock(milliseconds: Long): String {
    val seconds = displayedSeconds(milliseconds)
    return String.format(Locale.getDefault(), "%02d:%02d", seconds / 60, seconds % 60)
}

internal fun duration(milliseconds: Long): String {
    val seconds = milliseconds.coerceAtLeast(0) / SECOND
    val hours = seconds / 3600
    val minutes = (seconds / 60) % 60
    return when {
        hours > 0 -> "${hours}h ${minutes}m"
        minutes > 0 -> "${minutes}m ${seconds % 60}s"
        else -> "${seconds}s"
    }
}
