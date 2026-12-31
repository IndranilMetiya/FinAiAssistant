package com.spenyo.app

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.content.edit
import androidx.core.view.WindowCompat

/** Light or dark, as chosen in Settings. */
enum class Look(val label: String, val night: Int?) {
    PHONE("Same as phone", null), LIGHT("Light", Configuration.UI_MODE_NIGHT_NO), DARK("Dark", Configuration.UI_MODE_NIGHT_YES);

    companion object {
        private fun store(context: Context) = context.getSharedPreferences("app", Context.MODE_PRIVATE)

        fun of(context: Context): Look = store(context).getString("look", null).let { name -> entries.firstOrNull { it.name == name } } ?: PHONE

        fun save(context: Context, look: Look) = store(context).edit(commit = true) { putString("look", look.name) }
    }
}

@Composable
@ReadOnlyComposable
fun shade(light: Long, dark: Long) = Color(if (isSystemInDarkTheme()) dark else light)

// The same in light and dark.
val DeepGreen = Color(0xFF0D3D32)
val BrandGreen = Color(0xFF087C65)

// The light colours are the ones of the FinPilot website.
val Green @Composable @ReadOnlyComposable get() = shade(0xFF087C65, 0xFF4FC3A1)
val PaleGreen @Composable @ReadOnlyComposable get() = shade(0xFFE7F3EE, 0xFF1D3A31)
val OnPaleGreen @Composable @ReadOnlyComposable get() = shade(0xFF08634F, 0xFF9FE3CB)
val Good @Composable @ReadOnlyComposable get() = shade(0xFF087953, 0xFF5FD0A6)
val GoodTile @Composable @ReadOnlyComposable get() = shade(0xFFE4F4EC, 0xFF1C3B30)
val Red @Composable @ReadOnlyComposable get() = shade(0xFFA84534, 0xFFF0907F)
val RedTile @Composable @ReadOnlyComposable get() = shade(0xFFFBECE8, 0xFF40241F)
val Page @Composable @ReadOnlyComposable get() = shade(0xFFF5F7F6, 0xFF101614)
val Card @Composable @ReadOnlyComposable get() = shade(0xFFFFFFFF, 0xFF18211E)
val Ink @Composable @ReadOnlyComposable get() = shade(0xFF202B27, 0xFFE6EDE9)
val Muted @Composable @ReadOnlyComposable get() = shade(0xFF5F6E66, 0xFFA1B0A8)
val Line @Composable @ReadOnlyComposable get() = shade(0xFFE4EAE6, 0xFF2A3531)
val Border @Composable @ReadOnlyComposable get() = shade(0xFFDCE5DF, 0xFF35423D)
val Tile @Composable @ReadOnlyComposable get() = shade(0xFFEDF2EF, 0xFF26312D)
val OnTile @Composable @ReadOnlyComposable get() = shade(0xFF547264, 0xFF9DB3AA)

/** Keeps the time and the battery readable: white on dark pages, black on light ones. */
@Composable
fun BarIcons(onDark: Boolean) {
    val view = LocalView.current
    SideEffect {
        (view.context as? Activity)?.window?.let { WindowCompat.getInsetsController(it, view) }?.run {
            isAppearanceLightStatusBars = !onDark
            isAppearanceLightNavigationBars = !onDark
        }
    }
}

@Composable
fun SpenyoTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = if (isSystemInDarkTheme()) darkColorScheme(
        primary = Green, onPrimary = Color(0xFF06281F), primaryContainer = PaleGreen, onPrimaryContainer = OnPaleGreen,
        secondary = Green, onSecondary = Color(0xFF06281F), secondaryContainer = PaleGreen, onSecondaryContainer = OnPaleGreen,
        background = Page, onBackground = Ink, surface = Page, onSurface = Ink, surfaceVariant = Tile, onSurfaceVariant = Muted,
        surfaceContainerLowest = Page, surfaceContainerLow = Card, surfaceContainer = Card, surfaceContainerHigh = Card, surfaceContainerHighest = Line,
        inverseSurface = Ink, inverseOnSurface = Page, inversePrimary = BrandGreen,
        outline = Color(0xFF7F8F87), outlineVariant = Line, error = Red, onError = Color(0xFF3A0D06),
    ) else lightColorScheme(
        primary = Green, onPrimary = Color.White, primaryContainer = PaleGreen, onPrimaryContainer = OnPaleGreen,
        secondaryContainer = PaleGreen, onSecondaryContainer = OnPaleGreen,
        background = Page, onBackground = Ink, surface = Page, onSurface = Ink,
        onSurfaceVariant = Muted, surfaceContainer = Card, surfaceContainerLow = Card, surfaceContainerHigh = Card,
        outlineVariant = Line, error = Red,
    ),
    content = content,
)
