package dev.moduled.manager.ui

import androidx.annotation.StringRes
import dev.moduled.manager.R

/** The settings index, app-bar titles and back stack share the same destinations. */
internal enum class SettingsSection(
    val route: String,
    @StringRes val title: Int,
    @StringRes val summary: Int,
) {
    APPEARANCE("appearance", R.string.settings_section_appearance, R.string.settings_section_appearance_summary),
    BEHAVIOR("behavior", R.string.settings_section_behavior, R.string.settings_section_behavior_summary),
    UPDATES("updates", R.string.settings_section_updates, R.string.settings_section_updates_summary),
    NOTIFICATIONS("notifications", R.string.settings_notifications, R.string.settings_section_notifications_summary),
    LOGS("logs", R.string.settings_section_logs, R.string.settings_section_logs_summary),
    ACCESS("access", R.string.settings_section_access, R.string.settings_section_access_summary);

    companion object {
        fun fromRoute(route: String): SettingsSection? = entries.firstOrNull { it.route == route }
    }
}

internal object SettingsNavigation {
    const val ROOT = "settings"
    const val DIAGNOSTICS = "diagnostics"
    const val LOG_DIAGNOSTICS = "logs/diagnostics"

    fun parent(route: String): String =
        if (route == LOG_DIAGNOSTICS) SettingsSection.LOGS.route else ROOT

    fun depth(route: String): Int = when (route) {
        ROOT -> 0
        LOG_DIAGNOSTICS -> 2
        else -> 1
    }

    @StringRes
    fun title(route: String): Int = when (route) {
        DIAGNOSTICS, LOG_DIAGNOSTICS -> R.string.screen_diagnostics
        else -> SettingsSection.fromRoute(route)?.title ?: R.string.screen_settings
    }
}
