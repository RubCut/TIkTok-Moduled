package dev.moduled.manager.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.moduled.manager.R
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UpdateScreen(
    state: UpdateUiState,
    onBack: () -> Unit,
    onCheck: () -> Unit,
    onDownload: () -> Unit,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
    onPermission: () -> Unit,
) {
    val release = state.release
    Scaffold(
        topBar = {
            TopAppBar(
                title = { ScreenTitle(stringResource(R.string.update_screen_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !state.verifying) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.update_back))
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = ModuledSpacing.contentWidth).fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                        Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            TonalIcon(if (state.checked && release == null && state.error == null) Icons.Outlined.CheckCircle else Icons.Outlined.SystemUpdate, prominent = true)
                            Text(
                                stringResource(when {
                                    state.checking -> R.string.update_checking
                                    release != null -> R.string.update_new_version
                                    state.error != null -> R.string.update_check_failed
                                    state.checked -> R.string.update_current
                                    else -> R.string.update_screen_title
                                }),
                                style = MaterialTheme.typography.headlineMedium,
                            )
                            if (release != null) Text(release.versionName, style = MaterialTheme.typography.displaySmall)
                            Text(stringResource(R.string.update_installed_version, state.installedVersion), style = MaterialTheme.typography.bodyMedium)
                            if (release != null) Text(stringResource(R.string.update_package_size, updateSize(release.sizeBytes)))
                        }
                    }
                }
                if (state.busy) item {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(when {
                            state.downloading -> R.string.update_downloading
                            state.verifying -> R.string.update_verifying
                            else -> R.string.update_checking
                        }), style = MaterialTheme.typography.titleMedium)
                        if (state.downloading && release != null) {
                            ExpressiveLinearProgressIndicator(
                                progress = { (state.bytesDownloaded.toFloat() / release.sizeBytes).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(stringResource(R.string.update_progress, updateSize(state.bytesDownloaded), updateSize(release.sizeBytes)), style = MaterialTheme.typography.bodySmall)
                        } else ExpressiveLinearProgressIndicator(Modifier.fillMaxWidth())
                        if (!state.verifying) TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
                    }
                }
                state.error?.let { message -> item { MessageCard(message, true) } }
                if (state.permissionRequired) item {
                    InfoCard(title = stringResource(R.string.update_install_permission)) {
                        Text(stringResource(R.string.update_install_permission_note))
                        ExpressiveButton(onClick = onPermission) { Text(stringResource(R.string.update_open_settings)) }
                    }
                }
                if (!state.busy && !state.permissionRequired) item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (release != null) {
                            ExpressiveButton(
                                onClick = if (state.downloaded) onInstall else onDownload,
                                modifier = Modifier.fillMaxWidth(), prominent = true,
                            ) { Text(stringResource(if (state.downloaded) R.string.update_install else R.string.update_download_install)) }
                        }
                        TextButton(onClick = onCheck, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.update_check)) }
                    }
                }
                if (release != null && release.notes.isNotBlank()) item {
                    InfoCard(title = stringResource(R.string.update_release_notes)) {
                        Text(release.notes, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                item {
                    InfoCard(title = stringResource(R.string.update_verified_install)) {
                        Icon(Icons.Outlined.Security, null, tint = MaterialTheme.colorScheme.primary)
                        SupportingText(stringResource(R.string.update_verification_note))
                    }
                }
            }
        }
    }
}

private fun updateSize(bytes: Long): String = String.format(Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024.0))
