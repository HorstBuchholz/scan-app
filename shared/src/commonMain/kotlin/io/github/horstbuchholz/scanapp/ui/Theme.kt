package io.github.horstbuchholz.scanapp.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val lightColors = lightColorScheme(
    primary = Color(0xFF0B5C6B),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCDEBF1),
    onPrimaryContainer = Color(0xFF00313A),
    secondary = Color(0xFF4A6268),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE9EC),
    onSecondaryContainer = Color(0xFF152B30),
    tertiary = Color(0xFF8A5100),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE3C2),
    onTertiaryContainer = Color(0xFF3A2100),
    background = Color(0xFFF6F8F9),
    onBackground = Color(0xFF171C1E),
    surface = Color(0xFFF6F8F9),
    onSurface = Color(0xFF171C1E),
    surfaceVariant = Color(0xFFDFE6E8),
    onSurfaceVariant = Color(0xFF465054),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFECF0F1),
    surfaceContainerHigh = Color(0xFFE6EBEC),
    surfaceContainerHighest = Color(0xFFDFE5E7),
    outline = Color(0xFF758185),
    outlineVariant = Color(0xFFCCD5D8),
)

private val darkColors = darkColorScheme(
    primary = Color(0xFF82D3E3),
    onPrimary = Color(0xFF00363F),
    primaryContainer = Color(0xFF0E4954),
    onPrimaryContainer = Color(0xFFCDEBF1),
    secondary = Color(0xFFB2CBD1),
    onSecondary = Color(0xFF1D3338),
    secondaryContainer = Color(0xFF2B4147),
    onSecondaryContainer = Color(0xFFDCE9EC),
    tertiary = Color(0xFFFFB968),
    onTertiary = Color(0xFF4A2800),
    tertiaryContainer = Color(0xFF5B3A10),
    onTertiaryContainer = Color(0xFFFFE3C2),
    background = Color(0xFF101416),
    onBackground = Color(0xFFE0E4E6),
    surface = Color(0xFF101416),
    onSurface = Color(0xFFE0E4E6),
    surfaceVariant = Color(0xFF3C4548),
    onSurfaceVariant = Color(0xFFBDC8CB),
    surfaceContainerLowest = Color(0xFF0B0F10),
    surfaceContainerLow = Color(0xFF1A2022),
    surfaceContainer = Color(0xFF1E2426),
    surfaceContainerHigh = Color(0xFF282F31),
    surfaceContainerHighest = Color(0xFF333A3C),
    outline = Color(0xFF87939A),
    outlineVariant = Color(0xFF3C4548),
)

@Composable
fun ScanTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = if (dark) darkColors else lightColors,
    shapes = Shapes(
        small = RoundedCornerShape(10.dp),
        medium = RoundedCornerShape(16.dp),
        large = RoundedCornerShape(24.dp),
    ),
    content = content,
)
