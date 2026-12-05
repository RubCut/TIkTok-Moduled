package dev.moduled.manager.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import dev.moduled.manager.ui.ExpressiveButton as Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import dev.moduled.manager.ui.ExpressiveTonalButton as FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import dev.moduled.manager.ui.ExpressiveLinearProgressIndicator as LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.moduled.manager.R
import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.storage.ModuleRecord

/** Main module management content. The host owns toolbar, tabs and navigation. */
@Composable
fun ModulesScreen(
    onOpenCatalog: () -> Unit,
    onOpenModule: (String) -> Unit,
    onOpenDiagnostics: () -> Unit = {},
    onApplyChanges: () -> Unit,
    applying: Boolean,
) {
    val context = LocalContext.current
    val application = context.applicationContext as TModulesApplication
    val model: ModulesViewModel = viewModel()
    val state by model.state.collectAsState()
    var pendingTrust by remember { mutableStateOf<ModuleRecord?>(null) }
    var showDisableAll by remember { mutableStateOf(false) }

    LaunchedEffect(application) { model.attach(application) }
    LaunchedEffect(applying) { if (!applying) model.refresh() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.installUri(context.contentResolver, uri)
    }

    val visible = state.records.filter {
        when (state.filter) {
            ModulesFilter.ALL -> true
            ModulesFilter.ENABLED -> it.state.enabled
            ModulesFilter.DISABLED -> !it.state.enabled
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = ModuledSpacing.screen, end = ModuledSpacing.screen,
            top = ModuledSpacing.section, bottom = ModuledSpacing.section + LocalScreenBottomPadding.current,
        ),
        verticalArrangement = Arrangement.spacedBy(ModuledSpacing.section),
    ) {
        if (state.message != null || state.error != null) {
            item { MessageCard(state.message ?: state.error.orEmpty(), state.error != null) }
        }
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(),
            ) {
                Column(Modifier.padding(ModuledSpacing.card), verticalArrangement = Arrangement.spacedBy(ModuledSpacing.item)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        TonalIcon(Icons.Default.Extension, prominent = true)
                        Text(
                            stringResource(R.string.main_your_modules),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleLarge,
                        )
                    }
                    Text(
                        stringResource(R.string.modules_action_note),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ActionFlow {
                        Button(
                            onClick = { picker.launch(arrayOf("application/zip", "application/octet-stream")) },
                            enabled = !state.busy && !applying,
                        ) {
                            Icon(Icons.Default.FolderOpen, null, Modifier.size(ExpressiveActionDefaults.iconSize))
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.modules_install_file))
                        }
                    }
                    ActionFlow {
                        FilledTonalButton(
                            onClick = onApplyChanges,
                            enabled = !state.busy && !applying,
                        ) {
                            Icon(Icons.Default.Build, null, Modifier.size(ExpressiveActionDefaults.iconSize))
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                            Text(stringResource(if (applying) R.string.apply_in_progress else R.string.apply_changes))
                        }
                        TextButton(onClick = onOpenCatalog) { Text(stringResource(R.string.screen_catalog)) }
                        TextButton(
                            onClick = { showDisableAll = true },
                            enabled = !state.busy && !applying,
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            contentPadding = ButtonDefaults.TextButtonWithIconContentPadding,
                        ) {
                            Icon(Icons.Default.Delete, null, Modifier.size(ButtonDefaults.IconSize))
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.modules_disable_all))
                        }
                    }
                }
            }
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(ModuledSpacing.item),
            ) {
                listOf(
                    ModulesFilter.ALL to R.string.modules_filter_all,
                    ModulesFilter.ENABLED to R.string.modules_filter_enabled,
                    ModulesFilter.DISABLED to R.string.modules_filter_disabled,
                ).forEach { (filter, label) ->
                    FilterChip(
                        selected = state.filter == filter,
                        onClick = { model.setFilter(filter) },
                        label = { Text(stringResource(label)) },
                        leadingIcon = if (state.filter == filter) {
                            { Icon(Icons.Default.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }
                        } else null,
                    )
                }
            }
            Text(
                stringResource(R.string.modules_count, state.records.size, visible.size),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (visible.isEmpty() && !state.loading) item { EmptyModules(onOpenCatalog) }
        items(visible, key = { it.id() }) { record ->
            ModuleRow(
                record = record,
                generation = state.generation,
                busy = state.busy || applying,
                onToggle = { enabled ->
                    if (enabled && !record.state.trustConfirmed) pendingTrust = record
                    else model.setEnabled(record, enabled)
                },
                onOpen = { onOpenModule(record.id()) },
            )
        }
    }

    pendingTrust?.let { record ->
        AlertDialog(
            onDismissRequest = { pendingTrust = null },
            title = { Text(stringResource(R.string.modules_enable_title, record.manifest.name)) },
            text = { Text(stringResource(dev.moduled.ui.R.string.moduled_warning_trusted_dex)) },
            dismissButton = { TextButton(onClick = { pendingTrust = null }) { Text(stringResource(R.string.action_cancel)) } },
            confirmButton = {
                TextButton(onClick = {
                    pendingTrust = null
                    model.setEnabled(record, true, trustConfirmed = true)
                }) { Text(stringResource(R.string.modules_enable_confirm)) }
            }
        )
    }
    if (showDisableAll) {
        AlertDialog(
            onDismissRequest = { showDisableAll = false },
            title = { Text(stringResource(R.string.modules_disable_all)) },
            text = { Text(stringResource(R.string.modules_confirm_disable_all)) },
            dismissButton = { TextButton(onClick = { showDisableAll = false }) { Text(stringResource(R.string.action_cancel)) } },
            confirmButton = {
                TextButton(
                    onClick = { showDisableAll = false; model.disableAll() },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.action_ok)) }
            }
        )
    }
    state.installPrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = model::dismissPendingInstall,
            title = { Text(stringResource(R.string.modules_replace_title)) },
            text = {
                Text(
                    stringResource(R.string.modules_replace_note, prompt.details)
                )
            },
            dismissButton = { TextButton(onClick = model::dismissPendingInstall) { Text(stringResource(R.string.action_cancel)) } },
            confirmButton = {
                TextButton(onClick = model::confirmPendingInstall) {
                    Text(stringResource(if (prompt.keyChanged) R.string.modules_trust_new_key else R.string.catalog_reinstall))
                }
            }
        )
    }
}

@Composable
private fun ModuleRow(
    record: ModuleRecord,
    generation: Long,
    busy: Boolean,
    onToggle: (Boolean) -> Unit,
    onOpen: () -> Unit
) {
    val broken = record.dexSha256.isNullOrEmpty()
    val toggleDescription = record.manifest.name
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        ),
    ) {
        Column(Modifier.padding(ModuledSpacing.card), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TonalIcon(
                    icon = if (record.state.enabled) Icons.Default.Extension else Icons.Default.Code,
                    prominent = record.state.enabled,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(record.manifest.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        buildString {
                            append(record.id()).append(" · ").append(record.manifest.version)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Switch(
                    checked = record.state.enabled,
                    onCheckedChange = onToggle,
                    enabled = !busy,
                    modifier = Modifier.semantics { contentDescription = toggleDescription },
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusBadge(
                        text = stringResource(
                            if (broken) R.string.modules_state_broken
                            else if (record.state.enabled) R.string.modules_state_enabled
                            else R.string.modules_state_disabled,
                        ),
                        tone = when {
                            broken -> StatusTone.ERROR
                            record.state.enabled -> StatusTone.POSITIVE
                            else -> StatusTone.NEUTRAL
                        },
                    )
                    if (record.pendingApply(generation)) {
                        Text(
                            stringResource(R.string.modules_pending_apply),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                IconButton(onClick = onOpen, enabled = !busy) {
                    Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.screen_module_card))
                }
            }
        }
    }
}

@Composable
private fun EmptyModules(onOpenCatalog: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(ModuledSpacing.card), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Default.Extension, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.modules_empty_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.modules_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            Button(onClick = onOpenCatalog) { Text(stringResource(R.string.modules_empty_action)) }
        }
    }
}

@Composable
internal fun MessageCard(message: String, error: Boolean) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (error) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.secondaryContainer,
            contentColor = if (error) MaterialTheme.colorScheme.onErrorContainer
            else MaterialTheme.colorScheme.onSecondaryContainer,
        )
    ) {
        Text(message, Modifier.padding(ModuledSpacing.card), style = MaterialTheme.typography.bodyMedium)
    }
}
