package dev.moduled.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Форматирование значений экрана: честные числа, без фиктивных процентов. */
public class FormattersTest {

    @Test
    public void formatsAge() {
        assertEquals("unknown", Formatters.humanAge(-1));
        assertEquals("just now", Formatters.humanAge(0));
        assertEquals("42 s ago", Formatters.humanAge(42_000));
        assertEquals("5 min ago", Formatters.humanAge(5 * 60_000));
        assertEquals("3 h ago", Formatters.humanAge(3 * 3600_000L));
        assertEquals("2 d ago", Formatters.humanAge(2 * 24 * 3600_000L));
    }

    @Test
    public void formatsSizeAndKeepsExactBytes() {
        assertEquals("512 B", Formatters.humanSize(512));
        assertEquals("1.0 KiB", Formatters.humanSize(1024));
        assertEquals("1.0 MiB", Formatters.humanSize(1024 * 1024));
        assertEquals("1.0 MiB (1048576 bytes)", Formatters.sizeWithBytes(1024 * 1024));
        assertEquals("unknown", Formatters.humanSize(-5));
    }

    @Test
    public void formatsHashes() {
        String hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        assertEquals("ba7816bf…f20015ad", Formatters.shortHash(hash));
        assertEquals("—", Formatters.shortHash(null));
        assertEquals("—", Formatters.shortHash("short"));
        String grouped = Formatters.groupedHash(hash);
        assertTrue(grouped.contains(" "));
        assertEquals(hash.length() + hash.length() / 8 - 1, grouped.length());
        assertEquals("—", Formatters.groupedHash(""));
    }

    @Test
    public void pendingRestartIsExplicit() {
        assertEquals("Applies after restart", Formatters.pendingRestart(true));
        assertEquals("", Formatters.pendingRestart(false));
    }

    /** §7.5: проценты только из реального числа шагов. */
    @Test
    public void progressReflectsRealSteps() {
        assertEquals("Analyzing APK — 50% (2/4)", Formatters.progress(2, 4, "Analyzing APK"));
        assertEquals("Preparing", Formatters.progress(0, 0, "Preparing"));
        assertEquals("Done — 100% (4/4)", Formatters.progress(4, 4, "Done"));
    }

    @Test
    public void formattingStaysEnglishWithNonEnglishDeviceLocale() {
        java.util.Locale previous = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ru-RU"));
            assertEquals("1.0 KiB", Formatters.humanSize(1024));
            assertEquals("5 min ago", Formatters.humanAge(5 * 60_000));
            assertEquals("Applies after restart", Formatters.pendingRestart(true));
        } finally {
            java.util.Locale.setDefault(previous);
        }
    }

    @Test
    public void themeModeIsRecoveredFromStorage() {
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStorage(null));
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStorage("nonsense"));
        assertEquals(ThemeMode.DARK, ThemeMode.fromStorage("DARK"));
        assertEquals(ThemeMode.TIKTOK, ThemeMode.fromStorage("TIKTOK"));
        assertFalse(ThemeMode.TIKTOK.allowsDynamicColors());
        assertTrue(ThemeMode.DYNAMIC.allowsDynamicColors());
        assertFalse(ThemeMode.SYSTEM.allowsDynamicColors());
    }
}
