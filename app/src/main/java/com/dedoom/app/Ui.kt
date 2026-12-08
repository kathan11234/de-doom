package com.dedoom.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

val Accent = Color(0xFFFFC857)
val Good = Color(0xFF6FD08C)
val Bad = Color(0xFFFF6B6B)

private val Colors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF1A1400),
    background = Color(0xFF101014),
    surface = Color(0xFF101014),
    surfaceVariant = Color(0xFF1C1C22),
)

@Composable
fun DeDoomTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = Colors, content = content)

/** Re-reads state every second so countdowns and statuses stay fresh. */
@Composable
fun rememberTicker(periodMs: Long = 1000): Int {
    var t by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(periodMs)
            t++
        }
    }
    return t
}

@Composable
fun InfoCard(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            content()
        }
    }
}
