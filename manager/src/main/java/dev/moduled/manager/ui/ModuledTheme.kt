package dev.moduled.manager.ui

import android.content.res.Configuration
import android.os.Build
import androidx.annotation.ColorRes
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.moduled.manager.R
import dev.moduled.ui.ThemeMode

/** Material 3 spacing on a 4 dp grid; controls keep their 48 dp touch targets. */
internal object ModuledSpacing {
    val screen = 16.dp
    val card = 16.dp
    val section = 16.dp
    val item = 8.dp
    val hero = 24.dp
    val contentWidth = 840.dp
}

// Keep the baseline M3 type scale, including its weights, tracking and line heights.
private val ModuledTypography = Typography()

private val ModuledShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** Preserve the compact navigation rail's motion; redesigned destinations use Expressive motion. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private object NavigationMotionScheme : MotionScheme by MotionScheme.standard() {
    override fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = tween(100)
    override fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = tween(100)
}

/** Shared palette and baseline shell for the adaptive navigation rail. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModuledTheme(mode: ThemeMode = ThemeMode.SYSTEM, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val systemDark = isSystemInDarkTheme()
    val useDark = when (mode) {
        ThemeMode.DARK, ThemeMode.TIKTOK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM, ThemeMode.DYNAMIC -> systemDark
    }
    val colors = if (mode == ThemeMode.TIKTOK) {
        TikTokColors
    } else if (mode == ThemeMode.DYNAMIC && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (useDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        remember(context, configuration, useDark) {
            // Resolve the requested palette even before AppCompat recreates the Activity.
            val paletteConfiguration = Configuration(configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    if (useDark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
            val paletteContext = context.createConfigurationContext(paletteConfiguration)
            fun color(@ColorRes id: Int) = Color(paletteContext.resources.getColor(id, paletteContext.theme))
            val base = if (useDark) darkColorScheme() else lightColorScheme()
            base.copy(
                primary = color(R.color.moduled_primary),
                onPrimary = color(R.color.moduled_on_primary),
                primaryContainer = color(R.color.moduled_primary_container),
                onPrimaryContainer = color(R.color.moduled_on_primary_container),
                inversePrimary = color(R.color.moduled_inverse_primary),
                secondary = color(R.color.moduled_secondary),
                onSecondary = color(R.color.moduled_on_secondary),
                secondaryContainer = color(R.color.moduled_secondary_container),
                onSecondaryContainer = color(R.color.moduled_on_secondary_container),
                tertiary = color(R.color.moduled_tertiary),
                onTertiary = color(R.color.moduled_on_tertiary),
                tertiaryContainer = color(R.color.moduled_tertiary_container),
                onTertiaryContainer = color(R.color.moduled_on_tertiary_container),
                error = color(R.color.moduled_error),
                onError = color(R.color.moduled_on_error),
                errorContainer = color(R.color.moduled_error_container),
                onErrorContainer = color(R.color.moduled_on_error_container),
                background = color(R.color.moduled_background),
                onBackground = color(R.color.moduled_on_background),
                surface = color(R.color.moduled_surface),
                onSurface = color(R.color.moduled_on_surface),
                surfaceVariant = color(R.color.moduled_surface_variant),
                onSurfaceVariant = color(R.color.moduled_on_surface_variant),
                surfaceTint = color(R.color.moduled_primary),
                inverseSurface = color(R.color.moduled_inverse_surface),
                inverseOnSurface = color(R.color.moduled_inverse_on_surface),
                outline = color(R.color.moduled_outline),
                outlineVariant = color(R.color.moduled_outline_variant),
                scrim = color(R.color.moduled_scrim),
                surfaceDim = color(R.color.moduled_surface_dim),
                surfaceBright = color(R.color.moduled_surface_bright),
                surfaceContainerLowest = color(R.color.moduled_surface_container_lowest),
                surfaceContainerLow = color(R.color.moduled_surface_container_low),
                surfaceContainer = color(R.color.moduled_surface_container),
                surfaceContainerHigh = color(R.color.moduled_surface_container_high),
                surfaceContainerHighest = color(R.color.moduled_surface_container_highest),
            )
        }
    }
    MaterialTheme(
        colorScheme = colors,
        motionScheme = NavigationMotionScheme,
        typography = ModuledTypography,
        shapes = ModuledShapes,
        content = content,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val ExpressiveTypography = Typography().let { baseline ->
    baseline.copy(
        headlineMedium = baseline.headlineMediumEmphasized,
        headlineSmall = baseline.headlineSmallEmphasized,
        titleLarge = baseline.titleLargeEmphasized,
        titleMedium = baseline.titleMediumEmphasized,
        labelLarge = baseline.labelLargeEmphasized,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val ExpressiveShapes = Shapes().let { baseline ->
    baseline.copy(medium = baseline.largeIncreased, large = baseline.extraLarge)
}

internal val LocalExpressiveContent = staticCompositionLocalOf { false }

/** Expressive styling for destination scaffolds, dialogs and floating navigation. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ModuledExpressiveTheme(content: @Composable () -> Unit) {
    MaterialExpressiveTheme(
        colorScheme = MaterialTheme.colorScheme,
        motionScheme = MotionScheme.expressive(),
        typography = ExpressiveTypography,
        shapes = ExpressiveShapes,
    ) {
        CompositionLocalProvider(LocalExpressiveContent provides true, content = content)
    }
}
