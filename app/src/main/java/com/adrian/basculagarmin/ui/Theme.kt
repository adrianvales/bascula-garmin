package com.adrian.basculagarmin.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Bg = Color(0xFF0F1115)
val CardBg = Color(0xFF181B22)
val Line = Color(0xFF262A33)
val Txt = Color(0xFFE8E9EC)
val Mute = Color(0xFF8B909C)
val Acc = Color(0xFF2B9BF4)
val Ok = Color(0xFF3CC47C)
val Warn = Color(0xFFF0A23B)
val Bad = Color(0xFFEF5A5A)

private val Scheme = darkColorScheme(
    primary = Acc, onPrimary = Color.White,
    secondary = Ok, onSecondary = Color.Black,
    background = Bg, onBackground = Txt,
    surface = Bg, onSurface = Txt,
    surfaceVariant = CardBg, onSurfaceVariant = Mute,
    surfaceContainer = CardBg, surfaceContainerHigh = Color(0xFF20242C), surfaceContainerHighest = Color(0xFF262A33),
    outline = Line, outlineVariant = Line,
    error = Bad,
)

@Composable
fun AppTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = Scheme, content = content)
