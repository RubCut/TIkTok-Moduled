package dev.moduled.manager.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import dev.moduled.manager.ui.ExpressiveButton as Button
import androidx.compose.material3.MaterialTheme
import dev.moduled.manager.ui.ExpressiveOutlinedButton as OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.moduled.core.BridgeContract
import dev.moduled.manager.R
import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.storage.ModuleRecord
import dev.moduled.manager.storage.ModuleStore
import dev.moduled.ui.Clipboard
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/**
 * Access and trust boundary screen. It deliberately keeps module capabilities,
 * host permissions and manifest changes as separate sections.
 */
@Composable
fun AccessScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = remember { context.applicationContext as TModulesApplication }
    var modules by remember(app.modulesRoot()) { mutableStateOf<List<ModuleRecord>?>(null) }
    LaunchedEffect(app.modulesRoot()) {
        modules = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val result = ModuleStore(app.modulesRoot()).list()
            if (result.isOk()) result.value() else emptyList()
        }
    }
    val emptyDiff = stringResource(R.string.diagnostics_empty)
    var diff by remember(app.storageRoot()) { mutableStateOf(emptyDiff) }
    LaunchedEffect(app.storageRoot()) {
        diff = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            readPatchReport(app)
        }
    }
    var showDiff by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
    ) {
        ScreenColumn {
            InfoCard(title = stringResource(R.string.access_warning_title)) {
                SupportingText(stringResource(R.string.access_dex_warning))
                SupportingText(stringResource(R.string.access_shizuku_note))
                SupportingText(stringResource(R.string.access_legend))
            }

            InfoCard(
                title = stringResource(R.string.access_host_permissions_title),
                eyebrow = stringResource(R.string.access_eyebrow_host),
            ) {
                SupportingText(stringResource(R.string.access_host_permissions_note))
                MonoText(
                    "android.permission.INTERNET\n" +
                        "TModules bridge: patched package + platform marker verification",
                )
            }

            InfoCard(
                title = stringResource(R.string.access_capabilities_title),
                eyebrow = stringResource(R.string.access_eyebrow_module),
            ) {
                SupportingText(stringResource(R.string.access_capabilities_note))
                when (val records = modules) {
                    null -> SupportingText(stringResource(R.string.state_loading))
                    else -> if (records.isEmpty()) {
                        SupportingText(stringResource(R.string.access_no_modules))
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(ModuledSpacing.item)) {
                            records.forEach { record -> ModuleCapability(record) }
                        }
                    }
                }
            }

            InfoCard(
                title = stringResource(R.string.access_manifest_diff_title),
                eyebrow = stringResource(R.string.access_eyebrow_patch),
            ) {
                SupportingText(stringResource(R.string.access_manifest_diff_note))
                TextButton(
                    enabled = diff != stringResource(R.string.diagnostics_empty),
                    onClick = { showDiff = !showDiff },
                ) {
                    Text(
                        stringResource(
                            if (showDiff) R.string.access_hide_diff
                            else R.string.access_show_diff,
                        ),
                    )
                }
                AnimatedVisibility(visible = showDiff) {
                    Column {
                        MonoText(diff)
                        Row(modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(onClick = {
                                Clipboard.copyText(context, "manifest-diff", diff)
                            }) {
                                Text(stringResource(R.string.diagnostics_copy))
                            }
                        }
                    }
                }
            }

            Button(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.action_close))
            }
        }
    }
}

@Composable
private fun ModuleCapability(record: ModuleRecord) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 4.dp),
    ) {
        Text(record.manifest.name, style = MaterialTheme.typography.titleMedium)
        MonoText(
            record.id() + " · api " + record.manifest.apiVersion + " · " +
                if (record.state.enabled) {
                    stringResource(R.string.modules_state_enabled)
                } else {
                    stringResource(R.string.modules_state_disabled)
                },
        )
        SupportingText(stringResource(R.string.access_target_packages, record.manifest.targetPackages.toString()))
    }
}

private fun readPatchReport(app: TModulesApplication): String {
    val report = java.io.File(app.storageRoot(), "last-patch-report.txt")
    if (!report.isFile) return app.getString(R.string.diagnostics_empty)
    return try {
        String(Files.readAllBytes(report.toPath()), StandardCharsets.UTF_8)
    } catch (error: java.io.IOException) {
        app.getString(R.string.diagnostics_empty) + ": " + error.message
    }
}
