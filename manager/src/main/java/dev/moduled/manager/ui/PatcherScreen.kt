package dev.moduled.manager.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import dev.moduled.manager.ui.ExpressiveLinearProgressIndicator as LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import dev.moduled.manager.ui.ExpressiveOutlinedButton as OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import dev.moduled.manager.ui.ExpressiveButton as Button
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.moduled.patcher.ApkAnalysis
import dev.moduled.patcher.PatchOutcome
import dev.moduled.ui.Clipboard
import dev.moduled.manager.apkmirror.ApkMirrorClient

/**
 * Content-only Material 3 patcher tab. The host owns the toolbar, insets and
 * persistent bottom navigation; this screen only owns its scrollable content.
 */
@Composable
fun PatcherScreen(
    modifier: Modifier = Modifier,
    viewModel: PatcherViewModel = rememberPatcherViewModel()
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val apkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let(viewModel::selectApk)
    }
    val keystorePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it == null) viewModel.cancelSigningImport() else viewModel.importSigningKeystore(it)
    }
    val apkExport = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(PatchedApkExport.MIME_TYPE)
    ) { viewModel.saveApk(it) }
    val bundleExport = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { viewModel.saveApk(it) }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is PatcherEffect.SaveApk -> try {
                    if (effect.name.endsWith(".apks")) bundleExport.launch(effect.name)
                    else apkExport.launch(effect.name)
                } catch (_: android.content.ActivityNotFoundException) {
                    viewModel.apkExportUnavailable()
                } catch (_: SecurityException) {
                    viewModel.apkExportUnavailable()
                }
                is PatcherEffect.ShareApk -> try {
                    startActivity(context, effect.intent)
                } catch (_: android.content.ActivityNotFoundException) {
                    viewModel.apkExportUnavailable()
                } catch (_: SecurityException) {
                    viewModel.apkExportUnavailable()
                }
                is PatcherEffect.Toast -> Toast.makeText(
                    context, effect.message, Toast.LENGTH_LONG
                ).show()
                is PatcherEffect.StartActivity -> try {
                    startActivity(context, effect.intent)
                } catch (_: android.content.ActivityNotFoundException) {
                    viewModel.installerUnavailable()
                }
                is PatcherEffect.OpenSettings -> {
                    try {
                        startActivity(context, effect.primary)
                    } catch (_: android.content.ActivityNotFoundException) {
                        if (effect.fallback == null) {
                            Toast.makeText(
                                context,
                                stringResourceText(context, effect.failureMessage),
                                Toast.LENGTH_LONG
                            ).show()
                        } else effect.fallback.let {
                            try {
                                startActivity(context, it)
                            } catch (_: android.content.ActivityNotFoundException) {
                                Toast.makeText(
                                    context,
                                    stringResourceText(context, effect.failureMessage),
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                }
            }
        }
    }

    PatcherPasswordDialog(state, viewModel)
    PatcherAliasDialog(state, viewModel)
    PatcherUnknownSourcesDialog(state, viewModel)
    PatcherAllFilesDialog(state, viewModel)
    PatcherInstallErrorDialog(state.installError, viewModel::dismissInstallError, context)

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                start = ModuledSpacing.screen, end = ModuledSpacing.screen,
                top = ModuledSpacing.section, bottom = ModuledSpacing.section + LocalScreenBottomPadding.current,
            ),
        verticalArrangement = Arrangement.spacedBy(ModuledSpacing.section)
    ) {
        ApkSourceCard(state, viewModel, apkPicker)
        if (state.progress.visible) {
            ProgressCard(state.progress)
        }
        if (state.analysis != null) {
            Button(enabled = !state.busy && state.payloadReady &&
                (state.signing == SigningUiState.DEFAULT || state.signing == SigningUiState.EXTERNAL),
                onClick = viewModel::startPatch, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Build, null)
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(dev.moduled.manager.R.string.patcher_fab_patch))
            }
        }
        state.analysis?.let {
            AnalysisCard(it)
            if (state.splitCount > 0) Text(stringResource(dev.moduled.manager.R.string.patcher_bundle_members, state.splitCount))
        }
        state.error?.let { ErrorCard(it, state.errorDetailsExpanded, viewModel, apkPicker, state.busy, context) }
        state.outcome?.let { OutcomeCard(it, viewModel, context, state.busy, state.restoredApk) }
        LogCard(state, viewModel)
        SigningCard(state, viewModel, keystorePicker)
    }
}

@Composable
private fun ApkSourceCard(state: PatcherUiState, viewModel: PatcherViewModel,
                          apkPicker: androidx.activity.result.ActivityResultLauncher<Array<String>>) {
    val context = LocalContext.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    ) {
        Column(Modifier.padding(ModuledSpacing.hero), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Default.Build, null)
                Text(
                     stringResource(dev.moduled.manager.R.string.patcher_source_eyebrow),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            Text(
                stringResource(dev.moduled.manager.R.string.patcher_source_title),
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                stringResource(dev.moduled.manager.R.string.patcher_source_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(stringResource(dev.moduled.manager.R.string.patcher_mirror_vpn),
                style = MaterialTheme.typography.labelLarge)
            ActionFlow {
                Button(enabled = !state.busy, onClick = viewModel::downloadLatestApk) {
                    Icon(Icons.Default.Download, null, Modifier.size(ExpressiveActionDefaults.iconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(dev.moduled.manager.R.string.patcher_mirror_download))
                }
                OutlinedButton(enabled = !state.busy, onClick = {
                    try { apkPicker.launch(arrayOf("*/*")) }
                    catch (_: android.content.ActivityNotFoundException) { apkPicker.launch(arrayOf("*/*")) }
                }, colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onPrimaryContainer)) {
                    Text(stringResource(dev.moduled.manager.R.string.patcher_fab_pick))
                }
                if (state.downloadingApk) TextButton(onClick = viewModel::cancelApkDownload,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onPrimaryContainer)) {
                    Text(stringResource(dev.moduled.manager.R.string.action_cancel))
                }
                if (state.error?.technical?.startsWith("MIRROR_DOWNLOAD") == true) {
                    TextButton(onClick = {
                        try { startActivity(context, Intent(Intent.ACTION_VIEW, android.net.Uri.parse(ApkMirrorClient.LISTING))) }
                        catch (_: android.content.ActivityNotFoundException) {
                            Toast.makeText(context, dev.moduled.manager.R.string.patcher_mirror_no_browser, Toast.LENGTH_LONG).show()
                        }
                    }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onPrimaryContainer)) {
                        Text(stringResource(dev.moduled.manager.R.string.patcher_mirror_browser))
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberPatcherViewModel(): PatcherViewModel {
    val application = LocalContext.current.applicationContext as Application
    return remember(application) { PatcherSession.get(application) }
}

private fun startActivity(context: Context, intent: Intent) {
    if (context is Activity) {
        context.startActivity(intent)
    } else {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

private fun stringResourceText(context: Context, id: Int): String = context.getString(id)

@Composable
private fun ProgressCard(progress: PatcherProgress) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(ModuledSpacing.card), verticalArrangement = Arrangement.spacedBy(ModuledSpacing.item)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(dev.moduled.manager.R.string.patcher_progress_title),
                    style = MaterialTheme.typography.labelLarge
                )
                Spacer(Modifier.width(12.dp))
                Text(progress.stage, modifier = Modifier.weight(1f),
                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                    style = MaterialTheme.typography.labelMedium)
            }
            if (progress.indeterminate) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(
                    progress = { progress.value / 100f },
                    modifier = Modifier.fillMaxWidth(),
                    color = if (progress.error) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.primary,
                    trackColor = if (progress.error) MaterialTheme.colorScheme.errorContainer
                    else MaterialTheme.colorScheme.surfaceContainerHighest
                )
            }
        }
    }
}

@Composable
private fun AnalysisCard(analysis: ApkAnalysis) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(ModuledSpacing.card), verticalArrangement = Arrangement.spacedBy(ModuledSpacing.item)) {
            Text(
                stringResource(dev.moduled.manager.R.string.patcher_analysis_eyebrow),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(dev.moduled.manager.R.string.patcher_analysis_title),
                    style = MaterialTheme.typography.titleMedium
                )
                Spacer(Modifier.weight(1f))
                Text("APK", style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary)
            }
            InfoRow(stringResource(dev.moduled.manager.R.string.patcher_info_package), analysis.packageId)
            InfoRow(
                stringResource(dev.moduled.manager.R.string.patcher_info_version),
                "${analysis.versionName} (${analysis.versionCode})"
            )
            InfoRow(
                stringResource(dev.moduled.manager.R.string.patcher_info_abi),
                analysis.abis.ifEmpty { setOf("—") }.joinToString(", ")
            )
            InfoRow(
                stringResource(dev.moduled.manager.R.string.patcher_info_size),
                dev.moduled.ui.Formatters.sizeWithBytes(LocalContext.current, analysis.sizeBytes)
            )
            if (analysis.looksLikeSplit) {
                Text(
                    stringResource(dev.moduled.manager.R.string.patcher_apk_format_note),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
}

@Composable
private fun ErrorCard(
    error: PatcherError,
    detailsExpanded: Boolean,
    viewModel: PatcherViewModel,
    apkPicker: androidx.activity.result.ActivityResultLauncher<Array<String>>,
    busy: Boolean,
    context: Context
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        )
    ) {
        Column(Modifier.padding(ModuledSpacing.card), verticalArrangement = Arrangement.spacedBy(ModuledSpacing.item)) {
            Text(
                stringResource(if (error.technical.startsWith("MIRROR_DOWNLOAD"))
                    dev.moduled.manager.R.string.patcher_mirror_stopped else dev.moduled.manager.R.string.patcher_failed),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Text(error.summary, color = MaterialTheme.colorScheme.onErrorContainer)
            if (error.technical.isNotEmpty()) {
                TextButton(
                    onClick = { viewModel.setErrorDetailsExpanded(!detailsExpanded) },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer),
                ) {
                    Text(stringResource(
                        if (detailsExpanded) dev.moduled.manager.R.string.patcher_details_hide
                        else dev.moduled.manager.R.string.patcher_details_show
                    ))
                }
                if (detailsExpanded) {
                    SelectionContainer {
                        Text(error.technical, fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                ActionFlow {
                    OutlinedButton(onClick = {
                        Clipboard.copyText(context, "patcher-error", error.technical)
                    }, colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer)) {
                        Text(stringResource(dev.moduled.manager.R.string.patcher_copy_error))
                    }
                    TextButton(enabled = !busy, onClick = {
                        try {
                            apkPicker.launch(arrayOf("*/*"))
                        } catch (_: android.content.ActivityNotFoundException) {
                            apkPicker.launch(arrayOf("*/*"))
                        }
                    }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer)) {
                        Text(stringResource(dev.moduled.manager.R.string.patcher_fab_pick))
                    }
                }
            }
        }
    }
}

@Composable
private fun OutcomeCard(outcome: PatchOutcome, viewModel: PatcherViewModel, context: Context,
                        busy: Boolean, restored: Boolean) {
    val path = outcome.output?.absolutePath.orEmpty()
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    ) {
        Column(Modifier.padding(ModuledSpacing.card), verticalArrangement = Arrangement.spacedBy(ModuledSpacing.item)) {
            Text(
                stringResource(if (restored) dev.moduled.manager.R.string.patcher_previous_apk
                    else dev.moduled.manager.R.string.patcher_ready_to_install),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            InfoRow(stringResource(dev.moduled.manager.R.string.patcher_info_output), path)
            InfoRow(
                stringResource(dev.moduled.manager.R.string.patcher_info_sha256),
                dev.moduled.ui.Formatters.groupedHash(outcome.sha256)
            )
            if (outcome.checks.isNotEmpty()) {
                InfoRow(
                    stringResource(dev.moduled.manager.R.string.patcher_info_installer_check),
                    stringResource(dev.moduled.manager.R.string.patcher_check_passed, outcome.checks.size)
                )
            }
            ActionFlow {
                Button(enabled = !busy, onClick = viewModel::installApk) {
                    Text(stringResource(dev.moduled.manager.R.string.patcher_install))
                }
                OutlinedButton(enabled = !busy, onClick = viewModel::requestApkExport) {
                    Text(stringResource(dev.moduled.manager.R.string.patcher_save_apk))
                }
                OutlinedButton(enabled = !busy, onClick = viewModel::shareApk) {
                    Text(stringResource(dev.moduled.manager.R.string.patcher_share_apk))
                }
                TextButton(onClick = {
                    Clipboard.copyText(context, "patcher-output", path)
                }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onPrimaryContainer)) {
                    Text(stringResource(dev.moduled.manager.R.string.patcher_copy_path))
                }
            }
        }
    }
}

@Composable
private fun LogCard(state: PatcherUiState, viewModel: PatcherViewModel) {
    InfoCard(
        title = stringResource(dev.moduled.manager.R.string.patcher_log_title),
        action = {
            IconButton(onClick = { viewModel.setLogExpanded(!state.logExpanded) }) {
                Icon(
                    if (state.logExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = stringResource(if (state.logExpanded) dev.moduled.manager.R.string.action_collapse else dev.moduled.manager.R.string.action_expand),
                )
            }
        },
    ) {
        if (state.logExpanded) {
            SelectionContainer {
                Text(
                    state.log.joinToString("\n").ifEmpty {
                        stringResource(dev.moduled.manager.R.string.patcher_log_empty)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SigningCard(
    state: PatcherUiState,
    viewModel: PatcherViewModel,
    keystorePicker: androidx.activity.result.ActivityResultLauncher<Array<String>>
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(ModuledSpacing.card), verticalArrangement = Arrangement.spacedBy(ModuledSpacing.item)) {
            Text(stringResource(dev.moduled.manager.R.string.patcher_section_signing),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary)
            val signingText = when (state.signing) {
                SigningUiState.LOADING -> stringResource(dev.moduled.manager.R.string.patcher_signing_loading)
                SigningUiState.DEFAULT -> stringResource(dev.moduled.manager.R.string.patcher_signing_ready_default)
                SigningUiState.EXTERNAL -> stringResource(dev.moduled.manager.R.string.patcher_signing_ready_external)
                SigningUiState.UNAVAILABLE -> stringResource(dev.moduled.manager.R.string.patcher_signing_unavailable)
            }
            Text(signingText, style = MaterialTheme.typography.bodyLarge)
            if (state.payloadChecked) {
                Text(
                    stringResource(
                        if (state.payloadReady) dev.moduled.manager.R.string.patcher_payload_ready
                        else dev.moduled.manager.R.string.patcher_payload_missing
                    ),
                    color = if (state.payloadReady) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            Text(stringResource(dev.moduled.manager.R.string.patcher_signature_note),
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton(enabled = !state.busy, onClick = {
                viewModel.beginSigningImport()
                try {
                    keystorePicker.launch(arrayOf("*/*"))
                } catch (error: android.content.ActivityNotFoundException) {
                    viewModel.keystorePickerUnavailable(error.message)
                }
            }) {
                Text(stringResource(dev.moduled.manager.R.string.patcher_signing_import))
            }
            Text(stringResource(dev.moduled.manager.R.string.patcher_output_note),
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ModuledSpacing.section)) {
        Text(label, modifier = Modifier.weight(0.42f), style = MaterialTheme.typography.labelMedium,
            color = LocalContentColor.current)
        Text(value, modifier = Modifier.weight(0.58f), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun PatcherPasswordDialog(state: PatcherUiState, viewModel: PatcherViewModel) {
    if (!state.passwordDialog) return
    key("keystore-passwords") {
        var storePassword by remember { mutableStateOf("") }
        var keyPassword by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = viewModel::cancelPasswordDialog,
            title = { Text(stringResource(dev.moduled.manager.R.string.patcher_keystore_password_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(dev.moduled.manager.R.string.patcher_keystore_password_note))
                    OutlinedTextField(
                        value = storePassword, onValueChange = { storePassword = it },
                        label = { Text(stringResource(dev.moduled.manager.R.string.patcher_keystore_password)) },
                        visualTransformation = PasswordVisualTransformation(), singleLine = true
                    )
                    OutlinedTextField(
                        value = keyPassword, onValueChange = { keyPassword = it },
                        label = { Text(stringResource(dev.moduled.manager.R.string.patcher_key_password)) },
                        visualTransformation = PasswordVisualTransformation(), singleLine = true
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::cancelPasswordDialog) {
                    Text(stringResource(dev.moduled.manager.R.string.action_cancel))
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.submitKeystorePasswords(storePassword, keyPassword) }) {
                    Text(stringResource(dev.moduled.manager.R.string.action_ok))
                }
            }
        )
    }
}

@Composable
private fun PatcherAliasDialog(state: PatcherUiState, viewModel: PatcherViewModel) {
    if (state.aliasCount <= 0) return
    AlertDialog(
        onDismissRequest = viewModel::cancelAliasDialog,
        title = { Text(stringResource(dev.moduled.manager.R.string.patcher_keystore_key_title)) },
        text = {
            Column {
                repeat(state.aliasCount) { index ->
                    TextButton(onClick = { viewModel.chooseAlias(index) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(dev.moduled.manager.R.string.patcher_keystore_key_option, index + 1))
                    }
                }
            }
        },
        confirmButton = {}
    )
}

@Composable
private fun PatcherUnknownSourcesDialog(state: PatcherUiState, viewModel: PatcherViewModel) {
    if (!state.unknownSourcesHint) return
    AlertDialog(
        onDismissRequest = viewModel::dismissUnknownSources,
        title = { Text(stringResource(dev.moduled.manager.R.string.patcher_install_title)) },
        text = { Text(stringResource(dev.moduled.manager.R.string.patcher_unknown_sources)) },
        dismissButton = {
            TextButton(onClick = viewModel::dismissUnknownSources) {
                Text(stringResource(dev.moduled.manager.R.string.action_cancel))
            }
        },
        confirmButton = {
            TextButton(onClick = viewModel::openUnknownSources) {
                Text(stringResource(dev.moduled.manager.R.string.action_ok))
            }
        }
    )
}

@Composable
private fun PatcherAllFilesDialog(state: PatcherUiState, viewModel: PatcherViewModel) {
    if (!state.allFilesHint) return
    AlertDialog(
        onDismissRequest = viewModel::dismissAllFilesHint,
        title = { Text(stringResource(dev.moduled.manager.R.string.patcher_save_title)) },
        text = { Text(stringResource(dev.moduled.manager.R.string.patcher_all_files_hint)) },
        dismissButton = {
            TextButton(onClick = viewModel::dismissAllFilesHint) {
                Text(stringResource(dev.moduled.manager.R.string.action_cancel))
            }
        },
        confirmButton = {
            TextButton(onClick = viewModel::openAllFilesSettings) {
                Text(stringResource(dev.moduled.manager.R.string.patcher_all_files_hint_action))
            }
        }
    )
}

@Composable
private fun PatcherInstallErrorDialog(
    error: PatcherError?, onDismiss: () -> Unit, context: Context
) {
    if (error == null) return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(error.summary) },
        text = { SelectionContainer { Text(error.technical) } },
        dismissButton = {
            TextButton(onClick = {
                Clipboard.copyText(context, "patcher-error", error.technical)
            }) {
                Text(stringResource(dev.moduled.manager.R.string.patcher_copy_error))
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(dev.moduled.manager.R.string.action_ok))
            }
        }
    )
}
