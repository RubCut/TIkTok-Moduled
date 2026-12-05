package dev.moduled.manager.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import dev.moduled.manager.ui.ExpressiveButton as Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import dev.moduled.manager.ui.ExpressiveOutlinedButton as OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.moduled.core.BridgeContract
import dev.moduled.core.CrashReports
import dev.moduled.core.Result
import dev.moduled.core.Snapshot
import dev.moduled.manager.R
import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.storage.SnapshotStore
import dev.moduled.ui.Clipboard
import dev.moduled.ui.Formatters
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SNAPSHOT_STALE_AFTER_MS = 24L * 60L * 60L * 1000L

private data class DiagnosticData(
    val snapshot: String,
    val runtimeLog: String,
    val bridgeLog: String,
    val crashReports: List<CrashReportData>,
    val b001: String,
)

private data class CrashReportData(val name: String, val text: String)

private data class ExportPayload(val name: String, val text: String)

/** Compose diagnostics content, including local reports, logs, snapshot and SAF export. */
@Composable
fun DiagnosticsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = remember { context.applicationContext as TModulesApplication }
    val scope = rememberCoroutineScope()
    var exportPayload by remember { mutableStateOf<ExportPayload?>(null) }
    var clearTarget by remember { mutableStateOf<String?>(null) }
    var expanded by remember { mutableStateOf(setOf<String>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var reloadToken by remember { mutableStateOf(0) }

    var refreshedData by remember(app.storageRoot()) { mutableStateOf<DiagnosticData?>(null) }
    LaunchedEffect(app.storageRoot(), reloadToken) {
        refreshedData = withContext(Dispatchers.IO) { loadDiagnostics(app) }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val payload = exportPayload
        exportPayload = null
        if (uri != null && payload != null) {
            scope.launch(Dispatchers.IO) {
                try {
                    context.contentResolver.openOutputStream(uri)?.use { output ->
                        output.write(payload.text.toByteArray(StandardCharsets.UTF_8))
                    } ?: throw IOException("Could not open the file for writing")
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, R.string.diagnostics_exported, Toast.LENGTH_SHORT).show()
                    }
                } catch (failure: IOException) {
                    withContext(Dispatchers.Main) {
                        error = context.getString(R.string.diagnostics_export_failed, payload.name, failure.message)
                    }
                }
            }
        }
    }

    if (clearTarget != null) {
        AlertDialog(
            onDismissRequest = { clearTarget = null },
            title = { Text(stringResource(R.string.diagnostics_clear_title)) },
            text = { Text(stringResource(R.string.diagnostics_clear_note)) },
            confirmButton = {
                TextButton(onClick = {
                    val target = clearTarget
                    if (target != null) {
                        clearTarget = null
                        scope.launch(Dispatchers.IO) {
                            clearDiagnostics(app, target)
                            withContext(Dispatchers.Main) {
                                reloadToken++
                                Toast.makeText(context, R.string.diagnostics_cleared, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }) { Text(stringResource(R.string.action_clear)) }
            },
            dismissButton = { TextButton(onClick = { clearTarget = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (error != null) {
        AlertDialog(
            onDismissRequest = { error = null },
            title = { Text(stringResource(R.string.state_error)) },
            text = { Text(error.orEmpty()) },
            confirmButton = { TextButton(onClick = { error = null }) { Text(stringResource(R.string.action_ok)) } },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
    ) {
        ScreenColumn {
            val startupError = app.startupError()
            if (startupError != null) {
                InfoCard(title = stringResource(R.string.diagnostics_startup_error)) { MonoText(startupError) }
            }

            InfoCard(title = stringResource(R.string.diagnostics_crash_coverage)) {
                SupportingText(stringResource(R.string.diagnostics_crash_coverage))
            }

            val loaded = refreshedData
            if (loaded == null) {
                InfoCard(title = stringResource(R.string.screen_diagnostics)) {
                    SupportingText(stringResource(R.string.state_loading))
                }
            } else {
                DiagnosticAccordion(
                    id = "bridge",
                    title = stringResource(R.string.diagnostics_bridge_info),
                    text = "authority: ${BridgeContract.AUTHORITY}\n" +
                        "permission: none (exported provider with caller validation)\n" +
                        "caller verification: UID/package + TModules APK markers\n" +
                        "file paths: internal registry only",
                    expanded = expanded,
                    onToggle = { expanded = toggle(expanded, "bridge") },
                    onCopy = { copy(context, "bridge-info", it) },
                    onExport = { exportPayload = ExportPayload("bridge-info.txt", it); exportLauncher.launch("bridge-info.txt") },
                )
                DiagnosticAccordion(
                    id = "snapshot",
                    title = stringResource(R.string.diagnostics_snapshot),
                    text = loaded.snapshot,
                    expanded = expanded,
                    onToggle = { expanded = toggle(expanded, "snapshot") },
                    onCopy = { copy(context, "snapshot", it) },
                    onExport = { exportPayload = ExportPayload("snapshot.txt", it); exportLauncher.launch("snapshot.txt") },
                )
                DiagnosticAccordion(
                    id = "runtime-log",
                    title = stringResource(R.string.diagnostics_runtime_log),
                    text = loaded.runtimeLog,
                    expanded = expanded,
                    onToggle = { expanded = toggle(expanded, "runtime-log") },
                    onCopy = { copy(context, "runtime-log", it) },
                    onExport = { exportPayload = ExportPayload("runtime-log.txt", it); exportLauncher.launch("runtime-log.txt") },
                    onClear = { clearTarget = "runtime" },
                )
                DiagnosticAccordion(
                    id = "bridge-log",
                    title = stringResource(R.string.diagnostics_bridge_events),
                    text = loaded.bridgeLog,
                    expanded = expanded,
                    onToggle = { expanded = toggle(expanded, "bridge-log") },
                    onCopy = { copy(context, "bridge-events", it) },
                    onExport = { exportPayload = ExportPayload("bridge-events.txt", it); exportLauncher.launch("bridge-events.txt") },
                    onClear = { clearTarget = "bridge" },
                )
                InfoCard(title = stringResource(R.string.diagnostics_crash_reports)) {
                    if (loaded.crashReports.isEmpty()) {
                        SupportingText(stringResource(R.string.diagnostics_empty))
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(ModuledSpacing.section)) {
                            loaded.crashReports.forEach { report ->
                                Column {
                                    Text(report.name, style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
                                    MonoText(report.text)
                                    ReportActions(
                                        text = report.text,
                                        name = report.name,
                                        context = context,
                                        onExport = { exportPayload = ExportPayload(report.name, report.text); exportLauncher.launch(report.name) },
                                    )
                                }
                            }
                        }
                        TextButton(onClick = { clearTarget = "crashes" }) { Text(stringResource(R.string.diagnostics_clear_reports)) }
                    }
                }
                DiagnosticAccordion(
                    id = "b001",
                    title = stringResource(R.string.diagnostics_b001),
                    text = loaded.b001,
                    expanded = expanded,
                    onToggle = { expanded = toggle(expanded, "b001") },
                    onCopy = { copy(context, "b001", it) },
                    onExport = { exportPayload = ExportPayload("b001.txt", it); exportLauncher.launch("b001.txt") },
                )
            }
            Button(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.action_close))
            }
        }
    }
}

@Composable
private fun DiagnosticAccordion(
    id: String,
    title: String,
    text: String,
    expanded: Set<String>,
    onToggle: () -> Unit,
    onCopy: (String) -> Unit,
    onExport: (String) -> Unit,
    onClear: (() -> Unit)? = null,
) {
    InfoCard(
        title = title,
        action = {
            IconButton(onClick = onToggle) {
                Icon(
                    if (id in expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = stringResource(if (id in expanded) R.string.action_collapse else R.string.action_expand),
                )
            }
        },
    ) {
        AnimatedVisibility(id in expanded) {
            Column {
                MonoText(text)
                ReportActions(text, id, LocalContext.current, onExport, onCopy, onClear)
            }
        }
    }
}

@Composable
private fun ReportActions(
    text: String,
    name: String,
    context: android.content.Context,
    onExport: (String) -> Unit,
    onCopy: (String) -> Unit = { copy(context, name, it) },
    onClear: (() -> Unit)? = null,
) {
    ActionFlow {
        OutlinedButton(onClick = { onCopy(text) }) { Text(stringResource(R.string.diagnostics_copy)) }
        OutlinedButton(onClick = { onExport(text) }) { Text(stringResource(R.string.diagnostics_export)) }
        if (onClear != null) TextButton(onClick = onClear) { Text(stringResource(R.string.action_clear)) }
    }
}

private fun toggle(current: Set<String>, id: String): Set<String> =
    if (id in current) current - id else current + id

private fun copy(context: android.content.Context, label: String, text: String) {
    Clipboard.copyText(context, label, text)
}

private fun loadDiagnostics(app: TModulesApplication): DiagnosticData {
    val snapshotStore = SnapshotStore(app.storageRoot())
    val active: Result<Snapshot> = snapshotStore.active()
    val snapshot = if (active.isOk()) {
        val value = active.value()
        val age = System.currentTimeMillis() - value.createdWallMs
        "generation: ${snapshotStore.currentGeneration()}\n" +
            "age: ${Formatters.humanAge(age)}" +
            (if (age > SNAPSHOT_STALE_AFTER_MS) " (stale)" else "") +
            "\nmodules in snapshot: ${value.modules.size}"
    } else {
        app.getString(R.string.main_snapshot_none)
    }
    val runtime = readTail(File(app.logsRoot(), "runtime.log"), 200, app)
    val bridge = readTail(File(app.logsRoot(), "bridge-events.log"), 200, app)
    val reports = app.crashReports().reports().map { file ->
        CrashReportData(file.name, app.crashReports().read(file) ?: app.getString(R.string.diagnostics_empty))
    }
    val installed = CrashReports.verifyHandlerStillInstalled(app.crashHandler())
    val b001 = "TModules diagnostics handler: " +
        (if (installed) "installed" else "not installed (or replaced by the host)") +
        "\nChecks for write failures and host handler replacement run at startup."
    return DiagnosticData(snapshot, runtime, bridge, reports, b001)
}

private fun readTail(file: File, maxLines: Int, app: TModulesApplication): String {
    if (!file.isFile) return app.getString(R.string.diagnostics_empty)
    return try {
        val lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)
        lines.takeLast(maxLines).joinToString("\n")
    } catch (error: IOException) {
        app.getString(R.string.state_error) + ": " + error.message
    }
}

private fun clearDiagnostics(app: TModulesApplication, target: String) {
    when (target) {
        "runtime" -> File(app.logsRoot(), "runtime.log").delete()
        "bridge" -> File(app.logsRoot(), "bridge-events.log").delete()
        "crashes" -> app.crashReports().reports().forEach { it.delete() }
    }
}
