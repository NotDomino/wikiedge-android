package com.dom.wikiedge.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val WikiEdgeDarkColorScheme = darkColorScheme(
    primary = Color(0xFF7DD3FC),
    onPrimary = Color(0xFF003547),
    primaryContainer = Color(0xFF004D66),
    onPrimaryContainer = Color(0xFFC4E7FF),
    secondary = Color(0xFFA7F3D0),
    onSecondary = Color(0xFF063A2B),
    secondaryContainer = Color(0xFF145240),
    onSecondaryContainer = Color(0xFFD1FAE5),
    tertiary = Color(0xFFFDE68A),
    onTertiary = Color(0xFF3F2E00),
    tertiaryContainer = Color(0xFF4A3800),
    onTertiaryContainer = Color(0xFFFEF3C7),
    background = Color(0xFF0E1116),
    onBackground = Color(0xFFE6EDF3),
    surface = Color(0xFF161B22),
    onSurface = Color(0xFFE6EDF3),
    surfaceVariant = Color(0xFF21262D),
    onSurfaceVariant = Color(0xFF9BA7B4),
    outline = Color(0xFF3B434D),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF4F0004),
    errorContainer = Color(0xFF7A151B),
    onErrorContainer = Color(0xFFFFDAD6),
)

@Composable
fun WikiEdgeTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = WikiEdgeDarkColorScheme,
        typography = Typography(),
        content = content,
    )
}
