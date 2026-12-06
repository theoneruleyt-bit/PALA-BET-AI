package com.palasoftware.palabetai

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

@Composable
internal fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = surface),
        border = androidx.compose.foundation.BorderStroke(1.dp, line.copy(alpha = .6f))) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

@Composable
internal fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(Locale("tr", "TR")), style = MaterialTheme.typography.labelSmall, modifier = modifier)
}

@Composable
internal fun MessageCard(title: String, detail: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
    Panel {
        Text(title, color = white, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        Spacer(Modifier.height(6.dp))
        Text(detail, color = muted, fontSize = 13.sp)
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onAction, shape = RoundedCornerShape(10.dp)) { Text(actionLabel, color = mint) }
        }
    }
}

@Composable
internal fun EmptyState(icon: ImageVector, title: String, detail: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(vertical = 36.dp, horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(64.dp).clip(CircleShape).background(surface2), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = mint, modifier = Modifier.size(30.dp))
        }
        Spacer(Modifier.height(14.dp))
        Text(title, color = white, fontWeight = FontWeight.Bold, fontSize = 16.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(detail, color = muted, fontSize = 13.sp, textAlign = TextAlign.Center)
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(14.dp))
            Button(onClick = onAction, shape = RoundedCornerShape(12.dp)) { Text(actionLabel) }
        }
    }
}

private val badgeColors = listOf(Color(0xFF2E7D6B), Color(0xFF5B4BB7), Color(0xFFB0473F), Color(0xFF2F6DB5),
    Color(0xFFB7791F), Color(0xFF8A3FA0), Color(0xFF3D8B3D), Color(0xFF9C4668), Color(0xFF2B8A9E), Color(0xFF6B6F2A))

internal fun teamInitials(name: String) =
    name.split(" ", "-", ".").filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1) }.uppercase(Locale.ROOT).ifBlank { "?" }

@Composable
internal fun TeamBadge(name: String, size: Dp = 40.dp) {
    val color = badgeColors[(nameKey(name).hashCode() and 0x7fffffff) % badgeColors.size]
    Box(Modifier.size(size).clip(CircleShape).background(color.copy(alpha = .28f)).border(1.5.dp, color, CircleShape),
        contentAlignment = Alignment.Center) {
        Text(teamInitials(name), color = white, fontWeight = FontWeight.Black, fontSize = (size.value * .36f).sp)
    }
}

/** One horizontal bar split into home / draw / away shares. */
@Composable
internal fun ProbBar(home: Double, draw: Double, away: Double, modifier: Modifier = Modifier, height: Dp = 8.dp) {
    val total = (home + draw + away).takeIf { it > 0 && !it.isNaN() } ?: return
    Row(modifier.fillMaxWidth().height(height).clip(CircleShape)) {
        Box(Modifier.weight((home / total).toFloat().coerceAtLeast(.01f)).fillMaxHeight().background(mint))
        Spacer(Modifier.width(2.dp))
        Box(Modifier.weight((draw / total).toFloat().coerceAtLeast(.01f)).fillMaxHeight().background(muted))
        Spacer(Modifier.width(2.dp))
        Box(Modifier.weight((away / total).toFloat().coerceAtLeast(.01f)).fillMaxHeight().background(purple))
    }
}

@Composable
internal fun ProbLegend(home: Double, draw: Double, away: Double, big: Boolean = false) {
    val size = if (big) 18.sp else 12.sp
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("1  ${pct0(home)}", color = mint, fontSize = size, fontWeight = FontWeight.Bold)
        Text("X  ${pct0(draw)}", color = muted, fontSize = size, fontWeight = FontWeight.Bold)
        Text("2  ${pct0(away)}", color = purple, fontSize = size, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun Pill(text: String, color: Color, modifier: Modifier = Modifier, filled: Boolean = false) {
    Text(text, color = if (filled) bg else color, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1,
        modifier = modifier.clip(RoundedCornerShape(8.dp)).background(if (filled) color else color.copy(alpha = .15f))
            .padding(horizontal = 8.dp, vertical = 3.dp))
}

@Composable
internal fun ProbabilityTile(title: String, value: Double, color: Color, modifier: Modifier = Modifier) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(surface2).padding(vertical = 12.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, color = muted, fontSize = 11.sp, maxLines = 1)
        Text(percentage(value), color = color, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun BarLine(title: String, value: Double, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 5.dp)) {
        Text(title, color = white, fontSize = 13.sp, modifier = Modifier.width(92.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        LinearProgressIndicator(progress = { if (value.isNaN()) 0f else value.toFloat().coerceIn(0f, 1f) },
            modifier = Modifier.weight(1f).height(8.dp).clip(CircleShape), color = color, trackColor = surface2,
            drawStopIndicator = {}, gapSize = 0.dp)
        Text(percentage(value), color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(48.dp), textAlign = TextAlign.End)
    }
}

@Composable
internal fun KeyValue(label: String, value: String, valueColor: Color = white) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, color = muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(value, color = valueColor, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}
