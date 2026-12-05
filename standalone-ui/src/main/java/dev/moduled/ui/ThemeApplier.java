package dev.moduled.ui;

import android.app.Application;
import androidx.appcompat.app.AppCompatDelegate;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.color.DynamicColorsOptions;

/**
 * Применение темы ко всем самостоятельным приложениям платформы (ТЗ §21.1).
 * Вызывается из {@code Application#onCreate}; runtime и module-api этот класс
 * не используют.
 */
public final class ThemeApplier {

    private static volatile boolean dynamicColorsEnabled;
    private static Application dynamicColorsApplication;

    private ThemeApplier() {
    }

    public static void apply(Application application, ThemeMode mode) {
        ThemeMode effective = mode != null ? mode : ThemeMode.SYSTEM;
        dynamicColorsEnabled = effective.allowsDynamicColors();
        switch (effective) {
            case LIGHT:
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO);
                break;
            case DARK:
            case TIKTOK:
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES);
                break;
            case SYSTEM:
            case DYNAMIC:
            default:
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
                break;
        }
        registerDynamicColorsIfNeeded(application);
    }

    private static synchronized void registerDynamicColorsIfNeeded(Application application) {
        if (dynamicColorsApplication != application) {
            // The precondition tracks the current selection, so callbacks registered earlier
            // cannot reapply a dynamic overlay after switching to a non-dynamic mode.
            DynamicColors.applyToActivitiesIfAvailable(application,
                    new DynamicColorsOptions.Builder()
                            .setPrecondition((activity, theme) -> dynamicColorsEnabled)
                            .build());
            dynamicColorsApplication = application;
        }
    }
}
