package com.palasoftware.palabetai

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

internal val bg = Color(0xFF07111E)
internal val surface = Color(0xFF111F2E)
internal val surface2 = Color(0xFF1B3044)
internal val line = Color(0xFF243B52)
internal val mint = Color(0xFF34D6A1)
internal val purple = Color(0xFFB375F5)
internal val gold = Color(0xFFFFCB56)
internal val danger = Color(0xFFFF6B6B)
internal val muted = Color(0xFF8FA3B3)
internal val white = Color(0xFFF5F8FC)

private val typography = Typography(
    headlineMedium = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold, color = white),
    titleLarge = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.Bold, color = white),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = white),
    bodyMedium = TextStyle(fontSize = 14.sp, color = white),
    bodySmall = TextStyle(fontSize = 12.sp, color = muted),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp, color = mint),
)

@Composable
internal fun PalaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = mint, onPrimary = bg, secondary = mint, tertiary = purple,
            background = bg, onBackground = white, surface = surface, onSurface = white,
            surfaceVariant = surface2, onSurfaceVariant = muted, outline = line, error = danger,
            surfaceContainer = surface, surfaceContainerHigh = surface2, surfaceContainerLow = surface,
        ),
        typography = typography,
        content = content,
    )
}
