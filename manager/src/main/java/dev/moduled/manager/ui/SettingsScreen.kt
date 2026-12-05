package dev.moduled.manager.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.outlined.BrightnessAuto
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.moduled.manager.R
import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.notifications.ManagerNotifications
import dev.moduled.manager.notifications.UpdateCheckService
import dev.moduled.manager.storage.SettingsStore
import dev.moduled.ui.ThemeApplier
import dev.moduled.ui.ThemeMode

/** Native settings index and focused sections. Navigation and titles belong to the host. */
@Composable
internal fun SettingsScreen(
    section: SettingsSection?,
    onOpenSection: (SettingsSection) -> Unit,
    onOpenDiagnostics: () -> Unit,
    onThemeChanged: () -> Unit,
    updateState: UpdateUiState,
    onCheckUpdates: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as TModulesApplication
    val settings = app.settings()
    var saveError by remember { mutableStateOf(false) }

    fun saveToggle(key: String, enabled: Boolean, update: (Boolean) -> Unit, reschedule: Boolean = false) {
        val result = settings.setBoolean(key, enabled)
        saveError = !result.isOk
        if (result.isOk) {
            update(enabled)
            if (reschedule) UpdateCheckService.schedule(context)
        }
    }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        ScreenColumn {
            if (saveError) MessageCard(stringResource(R.string.settings_save_failed), true)
            when (section) {
                null -> {
                    SupportingText(stringResource(R.string.settings_index_note))
                    Card(colors = CardDefaults.cardColors()) {
                        SettingsSection.entries.forEachIndexed { index, item ->
                            SettingsDestination(
                                title = stringResource(item.title),
                                supporting = stringResource(item.summary),
                                icon = when (item) {
                                    SettingsSection.APPEARANCE -> Icons.Outlined.Palette
                                    SettingsSection.BEHAVIOR -> Icons.Outlined.PlayArrow
                                    SettingsSection.UPDATES -> Icons.Outlined.SystemUpdate
                                    SettingsSection.NOTIFICATIONS -> Icons.Outlined.Notifications
                                    SettingsSection.LOGS -> Icons.Outlined.BugReport
                                    SettingsSection.ACCESS -> Icons.Outlined.Security
                                },
                                onClick = { onOpenSection(item) },
                            )
                            if (index < SettingsSection.entries.lastIndex) {
                                HorizontalDivider(Modifier.padding(start = 56.dp), color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(Icons.Outlined.Extension, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        SupportingText(stringResource(R.string.settings_manager_version, updateState.installedVersion))
                    }
                }

                SettingsSection.APPEARANCE -> {
                    var theme by remember {
                        mutableStateOf(ThemeMode.fromStorage(settings.getString(SettingsStore.KEY_THEME, ThemeMode.SYSTEM.name)))
                    }
                    InfoCard(title = stringResource(R.string.settings_theme)) {
                        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(
                                Triple(ThemeMode.SYSTEM, R.string.settings_theme_system, R.string.settings_theme_system_description),
                                Triple(ThemeMode.LIGHT, R.string.settings_theme_light, R.string.settings_theme_light_description),
                                Triple(ThemeMode.DARK, R.string.settings_theme_dark, R.string.settings_theme_dark_description),
                                Triple(ThemeMode.TIKTOK, R.string.settings_theme_tiktok, R.string.settings_theme_oled_description),
                                Triple(ThemeMode.DYNAMIC, R.string.settings_theme_dynamic, R.string.settings_theme_dynamic_description),
                            ).forEach { (mode, label, description) ->
                                SettingChoice(
                                    label = stringResource(label),
                                    supporting = stringResource(description),
                                    selected = theme == mode,
                                    icon = when (mode) {
                                        ThemeMode.SYSTEM -> Icons.Outlined.BrightnessAuto
                                        ThemeMode.LIGHT -> Icons.Outlined.LightMode
                                        ThemeMode.DARK, ThemeMode.TIKTOK -> Icons.Outlined.DarkMode
                                        ThemeMode.DYNAMIC -> Icons.Outlined.Palette
                                    },
                                    onClick = {
                                        if (theme != mode) {
                                            val result = settings.setString(SettingsStore.KEY_THEME, mode.name)
                                            saveError = !result.isOk
                                            if (result.isOk) {
                                                theme = mode
                                                ThemeApplier.apply(app, mode)
                                                onThemeChanged()
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                    InfoCard(title = stringResource(R.string.settings_language)) {
                        SupportingText(stringResource(R.string.settings_language_note))
                        if (Build.VERSION.SDK_INT >= 33) {
                            TextButton(onClick = {
                                try {
                                    context.startActivity(Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.parse("package:${context.packageName}")))
                                } catch (_: ActivityNotFoundException) {
                                    Toast.makeText(context, R.string.settings_language_unavailable, Toast.LENGTH_LONG).show()
                                }
                            }) { Text(stringResource(R.string.settings_language_choose)) }
                        }
                    }
                }

                SettingsSection.BEHAVIOR -> {
                    var startScreen by remember { mutableStateOf(settings.startScreen()) }
                    var restartAfterApply by remember { mutableStateOf(settings.restartAfterApply()) }
                    InfoCard(title = stringResource(R.string.settings_start_screen)) {
                        SupportingText(stringResource(R.string.settings_start_screen_note))
                        Column(Modifier.selectableGroup()) {
                            listOf(
                                SettingsStore.StartScreen.HOME to R.string.screen_main,
                                SettingsStore.StartScreen.MODULES to R.string.screen_modules,
                                SettingsStore.StartScreen.PATCHER to R.string.screen_patcher,
                            ).forEach { (screen, label) ->
                                SettingChoice(stringResource(label), selected = startScreen == screen, onClick = {
                                    val result = settings.setString(SettingsStore.KEY_START_SCREEN, screen.name)
                                    saveError = !result.isOk
                                    if (result.isOk) startScreen = screen
                                })
                            }
                        }
                    }
                    InfoCard(title = stringResource(R.string.settings_apply)) {
                        SettingToggle(
                            title = stringResource(R.string.settings_restart_after_apply),
                            supporting = stringResource(R.string.settings_restart_after_apply_note),
                            checked = restartAfterApply,
                            onChange = { saveToggle(SettingsStore.KEY_RESTART_AFTER_APPLY, it, { restartAfterApply = it }) },
                        )
                    }
                }

                SettingsSection.UPDATES -> {
                    var autoUpdates by remember { mutableStateOf(settings.autoCheckUpdates()) }
                    var autoCatalog by remember { mutableStateOf(settings.autoRefreshCatalog()) }
                    InfoCard(title = stringResource(R.string.settings_manager_updates)) {
                        SupportingText(stringResource(R.string.settings_manager_version, updateState.installedVersion))
                        SettingsDestination(
                            title = stringResource(R.string.update_screen_title),
                            supporting = stringResource(R.string.settings_manual_updates_description),
                            icon = Icons.Outlined.SystemUpdate,
                            onClick = onCheckUpdates,
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingToggle(
                            title = stringResource(R.string.settings_auto_updates),
                            supporting = stringResource(R.string.update_auto_check_note),
                            checked = autoUpdates,
                            onChange = { saveToggle(SettingsStore.KEY_AUTO_CHECK_UPDATES, it, { autoUpdates = it }, reschedule = true) },
                        )
                    }
                    InfoCard(title = stringResource(R.string.screen_catalog)) {
                        SettingToggle(
                            title = stringResource(R.string.settings_auto_catalog),
                            supporting = stringResource(R.string.settings_auto_catalog_note),
                            checked = autoCatalog,
                            onChange = { saveToggle(SettingsStore.KEY_AUTO_REFRESH_CATALOG, it, { autoCatalog = it }) },
                        )
                    }
                    SupportingText(stringResource(R.string.settings_updates_independent_note))
                }

                SettingsSection.NOTIFICATIONS -> {
                    var moduleUpdates by remember { mutableStateOf(settings.notifyModuleUpdates()) }
                    var tikTokUpdates by remember { mutableStateOf(settings.notifyTikTokUpdates()) }
                    var notificationsEnabled by remember { mutableStateOf(ManagerNotifications.enabled(context)) }
                    val lifecycle = LocalLifecycleOwner.current.lifecycle
                    DisposableEffect(lifecycle) {
                        val observer = LifecycleEventObserver { _, event ->
                            if (event == Lifecycle.Event.ON_RESUME) {
                                val enabled = ManagerNotifications.enabled(context)
                                if (enabled && !notificationsEnabled) {
                                    context.getSharedPreferences("background-update-checks", 0).edit().remove("lastAttempt").apply()
                                    UpdateCheckService.schedule(context, true)
                                }
                                notificationsEnabled = enabled
                            }
                        }
                        lifecycle.addObserver(observer)
                        onDispose { lifecycle.removeObserver(observer) }
                    }
                    InfoCard(title = stringResource(R.string.settings_notification_permission)) {
                        SupportingText(stringResource(R.string.settings_notification_permission_description))
                        if (!notificationsEnabled) MessageCard(stringResource(R.string.notifications_disabled), false)
                        else SupportingText(stringResource(R.string.settings_notifications_enabled))
                        TextButton(onClick = {
                            context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                        }) { Text(stringResource(R.string.notifications_system_settings)) }
                    }
                    InfoCard(title = stringResource(R.string.settings_update_alerts)) {
                        SettingToggle(
                            title = stringResource(R.string.notifications_modules),
                            supporting = stringResource(R.string.notifications_modules_note),
                            checked = moduleUpdates,
                            onChange = { saveToggle(SettingsStore.KEY_NOTIFY_MODULE_UPDATES, it, { moduleUpdates = it }, reschedule = true) },
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        SettingToggle(
                            title = stringResource(R.string.notifications_tiktok),
                            supporting = stringResource(R.string.notifications_tiktok_note),
                            checked = tikTokUpdates,
                            onChange = { saveToggle(SettingsStore.KEY_NOTIFY_TIKTOK_UPDATES, it, { tikTokUpdates = it }, reschedule = true) },
                        )
                        SupportingText(stringResource(R.string.settings_notifications_note))
                    }
                }

                SettingsSection.LOGS -> {
                    Card(colors = CardDefaults.cardColors()) {
                        SettingsDestination(
                            title = stringResource(R.string.screen_diagnostics),
                            supporting = stringResource(R.string.settings_diagnostics_description),
                            icon = Icons.Outlined.BugReport,
                            onClick = onOpenDiagnostics,
                        )
                    }
                    InfoCard(title = stringResource(R.string.settings_log_privacy)) {
                        SupportingText(stringResource(R.string.settings_log_privacy_unavailable))
                        val privacy = settings.logPrivacy()
                        Column(Modifier.selectableGroup()) {
                            listOf(
                                SettingsStore.LogPrivacy.MINIMAL to R.string.settings_privacy_minimal,
                                SettingsStore.LogPrivacy.NORMAL to R.string.settings_privacy_normal,
                                SettingsStore.LogPrivacy.VERBOSE to R.string.settings_privacy_verbose,
                            ).forEach { (level, label) ->
                                SettingChoice(stringResource(label), selected = privacy == level, enabled = false, onClick = {})
                            }
                        }
                    }
                    InfoCard(title = stringResource(R.string.settings_reports)) {
                        SettingToggle(
                            title = stringResource(R.string.settings_auto_copy_crash),
                            supporting = stringResource(R.string.settings_auto_copy_unavailable),
                            checked = settings.autoCopyCrashReport(),
                            enabled = false,
                            onChange = {},
                        )
                    }
                }

                // Access has its existing, fully functional native destination in MainActivity.
                SettingsSection.ACCESS -> Unit
            }
        }
    }
}

@Composable
private fun SettingToggle(
    title: String,
    supporting: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            SupportingText(supporting)
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = null)
    }
}

@Composable
private fun SettingChoice(
    label: String,
    selected: Boolean,
    supporting: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
            )
            if (supporting != null) SupportingText(supporting)
        }
        Spacer(Modifier.width(12.dp))
        RadioButton(selected = selected, enabled = enabled, onClick = null)
    }
}

@Composable
private fun SettingsDestination(title: String, supporting: String, icon: ImageVector, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(supporting) },
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.ArrowForward, null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick),
    )
}
