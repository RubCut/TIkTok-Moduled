package dev.moduled.manager.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import dev.moduled.manager.ui.ExpressiveButton as Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import dev.moduled.manager.ui.ExpressiveLoadingIndicator as CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.moduled.manager.R
import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.storage.ModuleRecord
import dev.moduled.manager.storage.ModuleState
import dev.moduled.ui.Formatters

/** Module detail content. All navigation is delegated to the host callbacks. */
@Composable
fun ModuleDetailScreen(
    moduleId: String,
    onBack: () -> Unit,
    onEditConfig: (String) -> Unit
) {
    val context = LocalContext.current
    val application = context.applicationContext as TModulesApplication
    val model: ModuleDetailViewModel = viewModel(key = "module-detail-$moduleId")
    val state by model.state.collectAsState()
    var errorsExpanded by remember { mutableStateOf(false) }
    var showRemove by remember { mutableStateOf(false) }
    val bottomPadding = LocalScreenBottomPadding.current

    LaunchedEffect(application, moduleId) { model.attach(application, moduleId) }
    LaunchedEffect(state.removed) {
        if (state.removed) {
            model.acknowledgeRemoval()
            onBack()
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = ModuledSpacing.screen)) {
        if (state.loading) {
            Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Spacer(Modifier.height(10.dp))
                Text(stringResource(R.string.card_loading))
            }
        } else if (state.record == null) {
            ErrorCard(state.error ?: stringResource(R.string.card_not_found), onRetry = model::reload)
        } else {
            val record = state.record!!
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(ModuledSpacing.section),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(top = ModuledSpacing.section, bottom = ModuledSpacing.section + bottomPadding)
            ) {
                item { DetailHero(record) }
                item { DetailInfo(record) }
                item {
                    OutlinedCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(ModuledSpacing.card)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.ErrorOutline, null)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.card_errors), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                                TextButton(onClick = { errorsExpanded = !errorsExpanded }) {
                                    Text(stringResource(if (errorsExpanded) R.string.card_close_errors else R.string.card_open_errors))
                                }
                            }
                            if (errorsExpanded) Text(state.errors, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                        }
                    }
                }
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(ModuledSpacing.card), verticalArrangement = Arrangement.spacedBy(ModuledSpacing.item)) {
                            Button(
                                onClick = { onEditConfig(record.id()) },
                                modifier = Modifier.fillMaxWidth(),
                                prominent = true,
                            ) {
                                Icon(Icons.Default.Settings, null, Modifier.size(ExpressiveActionDefaults.prominentIconSize))
                                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                Text(stringResource(R.string.card_open_editor))
                            }
                            Text(stringResource(R.string.card_updates_note), style = MaterialTheme.typography.bodySmall)
                            TextButton(
                                onClick = { showRemove = true },
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = ButtonDefaults.TextButtonWithIconContentPadding,
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            ) {
                                Icon(Icons.Default.Delete, null, Modifier.size(ButtonDefaults.IconSize))
                                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                Text(stringResource(R.string.card_uninstall))
                            }
                        }
                    }
                }
                if (state.message != null || state.error != null) item {
                    MessageCard(state.message ?: state.error.orEmpty(), state.error != null)
                }
            }
        }
    }

    if (showRemove) {
        AlertDialog(
            onDismissRequest = { showRemove = false },
            title = { Text(stringResource(R.string.card_remove_title, moduleId)) },
            text = { Text(stringResource(R.string.card_remove_note)) },
            confirmButton = {
                TextButton(onClick = { showRemove = false; model.uninstall(true) }) { Text(stringResource(R.string.card_keep_config)) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { showRemove = false; model.uninstall(false) }) { Text(stringResource(R.string.card_delete_all)) }
                    TextButton(onClick = { showRemove = false }) { Text(stringResource(R.string.action_cancel)) }
                }
            }
        )
    }
}

@Composable
private fun DetailHero(record: ModuleRecord) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    )) {
        Column(Modifier.padding(ModuledSpacing.card), verticalArrangement = Arrangement.spacedBy(ModuledSpacing.item)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Extension, null, modifier = Modifier.padding(end = 12.dp))
                Column {
                    Text(record.manifest.name, style = MaterialTheme.typography.titleLarge)
                    Text(record.id(), style = MaterialTheme.typography.labelMedium)
                }
            }
            Text(
                stringResource(if (record.dexSha256.isNullOrEmpty()) R.string.modules_state_broken else if (record.state.enabled) R.string.modules_state_enabled else R.string.modules_state_disabled),
                style = MaterialTheme.typography.labelLarge
            )
            if (!record.manifest.description.isNullOrEmpty()) Text(record.manifest.description)
        }
    }
}

@Composable
private fun DetailInfo(record: ModuleRecord) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(ModuledSpacing.card), verticalArrangement = Arrangement.spacedBy(ModuledSpacing.item)) {
            Text(stringResource(R.string.card_details_eyebrow), style = MaterialTheme.typography.titleMedium)
            DetailLine(Icons.Default.Info, stringResource(R.string.card_version_label), stringResource(R.string.card_version_value, record.manifest.version, record.manifest.versionCode))
            val trust = when {
                !record.state.trustConfirmed -> stringResource(R.string.card_trust_unconfirmed)
                record.state.origin == ModuleState.Origin.REPOSITORY &&
                    dev.moduled.manager.repo.OfficialRepository.isOfficial(record.state.sourceUrl) ->
                    stringResource(R.string.card_trust_official)
                else -> stringResource(R.string.card_trust_value, Formatters.shortHash(record.state.authorKeyFingerprint))
            }
            DetailLine(Icons.Default.Security, stringResource(R.string.card_trust_label), trust)
            DetailLine(Icons.Default.Info, stringResource(R.string.card_size_label), Formatters.sizeWithBytes(LocalContext.current, record.configBytes))
            DetailLine(Icons.Default.Info, stringResource(R.string.card_source_label), sourceText(record.state))
            HashLine("Archive SHA-256", record.state.archiveSha256)
            HashLine("DEX SHA-256", record.dexSha256)
            HashLine("Config SHA-256", record.configSha256)
        }
    }
}

@Composable
private fun DetailLine(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, value: String) {
    Row(verticalAlignment = Alignment.Top, modifier = Modifier.fillMaxWidth()) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.padding(start = 10.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun HashLine(label: String, hash: String) {
    Text("$label: ${Formatters.groupedHash(hash)}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun sourceText(state: ModuleState): String = when (state.origin) {
    ModuleState.Origin.REPOSITORY -> stringResource(R.string.card_source_repository, state.sourceUrl)
    else -> stringResource(R.string.card_source_file)
}

@Composable
private fun ErrorCard(message: String, onRetry: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(ModuledSpacing.card), verticalArrangement = Arrangement.spacedBy(ModuledSpacing.item)) {
            Text(stringResource(R.string.state_error), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.error)
            Text(message)
            Button(onClick = onRetry) { Text(stringResource(R.string.action_retry)) }
        }
    }
}
