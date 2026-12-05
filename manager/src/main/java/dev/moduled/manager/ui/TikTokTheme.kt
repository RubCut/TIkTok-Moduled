package dev.moduled.manager.ui

import android.app.Activity
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import dev.moduled.manager.R
import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.storage.SettingsStore
import dev.moduled.ui.ThemeMode

/** Pure black canvas; surfaces keep a small luminance step for visible controls. */
internal val TikTokColors = darkColorScheme(
    primary = Color(0xFFF92D54),
    onPrimary = Color.Black,
    primaryContainer = Color(0xFF3B0B17),
    onPrimaryContainer = Color(0xFFFFD9E0),
    inversePrimary = Color(0xFFAD1235),
    secondary = Color(0xFFF92D54),
    onSecondary = Color.Black,
    secondaryContainer = Color(0xFF3B0B17),
    onSecondaryContainer = Color(0xFFFFD9E0),
    tertiary = Color(0xFFF92D54),
    onTertiary = Color.Black,
    tertiaryContainer = Color(0xFF3B0B17),
    onTertiaryContainer = Color(0xFFFFD9E0),
    background = Color.Black,
    onBackground = Color(0xFFF9F6F7),
    surface = Color.Black,
    onSurface = Color(0xFFF9F6F7),
    surfaceDim = Color.Black,
    surfaceBright = Color(0xFF262124),
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0B0B0D),
    surfaceContainer = Color(0xFF121214),
    surfaceContainerHigh = Color(0xFF1B191C),
    surfaceContainerHighest = Color(0xFF252125),
    surfaceVariant = Color(0xFF252125),
    onSurfaceVariant = Color(0xFFD4C5CB),
    inverseSurface = Color(0xFFF4EDEF),
    inverseOnSurface = Color(0xFF21191D),
    outline = Color(0xFF9A818B),
    outlineVariant = Color(0xFF413139),
    surfaceTint = Color(0xFFF92D54),
    primaryFixed = Color(0xFFFFD9E0),
    primaryFixedDim = Color(0xFFFFB1C1),
    onPrimaryFixed = Color(0xFF3D0010),
    onPrimaryFixedVariant = Color(0xFF6D0C28),
    secondaryFixed = Color(0xFFFFD9E0),
    secondaryFixedDim = Color(0xFFFFB1C1),
    onSecondaryFixed = Color(0xFF3D0010),
    onSecondaryFixedVariant = Color(0xFF6D0C28),
    tertiaryFixed = Color(0xFFFFD9E0),
    tertiaryFixedDim = Color(0xFFFFB1C1),
    onTertiaryFixed = Color(0xFF3D0010),
    onTertiaryFixedVariant = Color(0xFF6D0C28),
)

/** Keep the window behind Compose black during Activity transitions. */
internal fun Activity.applyManagerWindowTheme() {
    val settings = (application as TModulesApplication).settings()
    if (ThemeMode.fromStorage(settings.getString(SettingsStore.KEY_THEME, ThemeMode.SYSTEM.name)) == ThemeMode.TIKTOK) {
        setTheme(R.style.Theme_Moduled_TikTok)
    }
}
