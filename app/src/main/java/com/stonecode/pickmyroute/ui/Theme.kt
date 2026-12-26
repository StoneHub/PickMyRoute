package com.stonecode.pickmyroute.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Roads you picked. */
val Picked = Color(0xFFF26A1B)
/** Roads that connect them. */
val Linked = Color(0xFF5B6472)
val LinkedDark = Color(0xFFA9B4C2)
/** Your finger while drawing, and the way back when you're off the line. */
val NightRoad = Color(0xFF7F8CAB)
val Ink = Color(0xFF7A5AF8)
val Here = Color(0xFF1F6FEB)

private val Light = lightColorScheme(
    primary = Color(0xFFBF4708),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE3D3),
    onPrimaryContainer = Color(0xFF4A1A00),
    secondaryContainer = Color(0xFFE9E3FF),
    onSecondaryContainer = Color(0xFF2B1A78),
    surface = Color.White,
    onSurface = Color(0xFF1B1F24),
    surfaceVariant = Color(0xFFF1F2F4),
    onSurfaceVariant = Color(0xFF4A525E),
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White,
    outline = Color(0xFF8A929E),
    outlineVariant = Color(0xFFD9DCE1),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFFF9A5C),
    onPrimary = Color(0xFF3A1500),
    primaryContainer = Color(0xFF6B2A05),
    onPrimaryContainer = Color(0xFFFFE3D3),
    secondaryContainer = Color(0xFF3B2F7A),
    onSecondaryContainer = Color(0xFFE9E3FF),
    surface = Color(0xFF171A1E),
    onSurface = Color(0xFFF1F2F4),
    surfaceVariant = Color(0xFF262B31),
    onSurfaceVariant = Color(0xFFBAC2CD),
    surfaceContainerLow = Color(0xFF171A1E),
    surfaceContainer = Color(0xFF1D2126),
    surfaceContainerHigh = Color(0xFF22272D),
    outline = Color(0xFF7D8693),
    outlineVariant = Color(0xFF363D46),
)

@Composable
fun PickMyRouteTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
