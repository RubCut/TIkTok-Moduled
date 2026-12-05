package dev.moduled.manager.ui

import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.*
import org.junit.Test

class TikTokThemeTest {
    @Test fun usesExactOledCanvasAndPinkAccentWithReadableButtonText() {
        assertEquals(0xFF000000.toInt(), TikTokColors.background.toArgb())
        assertEquals(0xFF000000.toInt(), TikTokColors.surface.toArgb())
        assertEquals(0xFFF92D54.toInt(), TikTokColors.primary.toArgb())
        assertTrue((TikTokColors.primary.luminance() + .05f) / (TikTokColors.onPrimary.luminance() + .05f) >= 4.5f)
        assertTrue((TikTokColors.onSurface.luminance() + .05f) / (TikTokColors.surface.luminance() + .05f) >= 7f)
    }
}
