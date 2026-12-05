package dev.moduled.manager.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.AlertDialog
import dev.moduled.manager.ui.ExpressiveButton as Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import dev.moduled.manager.ui.ExpressiveOutlinedButton as OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.moduled.core.Limits
import dev.moduled.core.ConfigValidator
import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.R
import dev.moduled.manager.storage.ModuleStore
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Opaque UTF-8 config editor with bounded SAF import/export and atomic saves. */
@Composable
fun ConfigEditorScreen(
    moduleId: String,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val application = context.applicationContext as TModulesApplication
    val draft: ConfigDraftViewModel = viewModel(key = "config-draft-$moduleId")
    val scope = rememberCoroutineScope()
    var text by rememberSaveable(moduleId) { mutableStateOf(draft.draft()) }
    var loading by remember { mutableStateOf(!draft.isLoaded()) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var showDiscard by remember { mutableStateOf(false) }
    var showReset by remember { mutableStateOf(false) }

    fun updateText(value: String) {
        text = value
        draft.setDraft(value)
    }

    LaunchedEffect(application, moduleId) {
        if (!draft.isLoaded()) {
            val result = withContext(Dispatchers.IO) { ModuleStore(application.modulesRoot()).readConfig(moduleId) }
            if (result.isOk()) {
                val saved = String(result.value(), StandardCharsets.UTF_8)
                draft.setBaseline(saved)
                text = draft.draft()
                error = null
            } else {
                error = "${result.errorCode()}: ${result.errorMessage()}"
            }
        } else {
            text = draft.draft()
        }
        loading = false
    }

    fun save() {
        val value = text
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        val validation = ConfigValidator.validate(bytes)
        if (!validation.isOk()) {
            error = "${validation.errorCode()}: ${validation.errorMessage()}"
            return
        }
        saving = true
        scope.launch(Dispatchers.IO) {
            val store = ModuleStore(application.modulesRoot())
            val written = store.writeConfig(moduleId, bytes)
            if (written.isOk()) {
                withContext(Dispatchers.Main.immediate) {
                    draft.markSaved(value)
                    saving = false
                    message = context.getString(R.string.editor_saved)
                    error = null
                }
            } else {
                withContext(Dispatchers.Main.immediate) {
                    saving = false
                    error = context.getString(R.string.editor_write_failed, "${written.errorCode()}: ${written.errorMessage()}")
                }
            }
        }
    }

    fun resetConfig() {
        saving = true
        scope.launch(Dispatchers.IO) {
            val result = ModuleStore(application.modulesRoot()).resetConfig(moduleId)
            withContext(Dispatchers.Main.immediate) {
                saving = false
                if (result.isOk()) {
                    text = String(result.value(), StandardCharsets.UTF_8)
                    draft.markSaved(text)
                    message = context.getString(R.string.editor_config_reset)
                    error = null
                } else {
                    error = context.getString(
                        R.string.editor_write_failed,
                        "${result.errorCode()}: ${result.errorMessage()}",
                    )
                }
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            try {
                val imported = context.contentResolver.openInputStream(uri).use { input ->
                    if (input == null) throw IOException("Content resolver returned null")
                    readBounded(input, Limits.MAX_CONFIG_BYTES.toLong())
                }
                val valid = ConfigValidator.validate(imported)
                if (!valid.isOk()) throw IOException("${valid.errorCode()}: ${valid.errorMessage()}")
                val importedText = String(imported, StandardCharsets.UTF_8)
                withContext(Dispatchers.Main.immediate) {
                    updateText(importedText)
                    message = context.getString(R.string.editor_imported)
                    error = null
                }
            } catch (e: IOException) {
                withContext(Dispatchers.Main.immediate) { error = context.getString(R.string.editor_import_failed, e.message) }
            }
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val value = text
        scope.launch(Dispatchers.IO) {
            try {
                context.contentResolver.openOutputStream(uri).use { output ->
                    if (output == null) throw IOException("Could not open the file for writing")
                    output.write(value.toByteArray(StandardCharsets.UTF_8))
                }
                withContext(Dispatchers.Main.immediate) { message = context.getString(R.string.editor_exported); error = null }
            } catch (e: IOException) {
                withContext(Dispatchers.Main.immediate) { error = context.getString(R.string.editor_export_failed, e.message) }
            }
        }
    }

    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())
            .padding(
                start = ModuledSpacing.screen, end = ModuledSpacing.screen,
                top = ModuledSpacing.section, bottom = ModuledSpacing.section + LocalScreenBottomPadding.current,
            ),
        verticalArrangement = Arrangement.spacedBy(ModuledSpacing.item),
    ) {
        if (message != null) MessageCard(message.orEmpty(), false)
        if (error != null) MessageCard(error.orEmpty(), true)
        if (loading) {
            Column(Modifier.fillMaxWidth().padding(30.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                ExpressiveLoadingIndicator()
                Spacer(Modifier.height(10.dp))
                Text(stringResource(R.string.editor_loading))
            }
        } else {
            OutlinedTextField(
                value = text,
                onValueChange = ::updateText,
                enabled = !saving,
                modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp, max = 320.dp),
                minLines = 8,
                maxLines = 14,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                placeholder = { Text(stringResource(R.string.editor_placeholder)) },
            )
            SupportingText(stringResource(R.string.editor_bytes_note))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { importLauncher.launch(arrayOf("text/*", "application/octet-stream")) },
                    modifier = Modifier.weight(1f),
                    enabled = !saving,
                ) {
                    Icon(Icons.Default.FileOpen, null, Modifier.size(ExpressiveActionDefaults.iconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.editor_import))
                }
                OutlinedButton(
                    onClick = { exportLauncher.launch("$moduleId-config.txt") },
                    modifier = Modifier.weight(1f),
                    enabled = !saving,
                ) {
                    Icon(Icons.Default.Download, null, Modifier.size(ExpressiveActionDefaults.iconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.editor_export))
                }
            }
            if (draft.isDirty()) {
                TextButton(
                    onClick = { showDiscard = true },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !saving,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Text(stringResource(R.string.editor_discard_changes))
                }
            }
            OutlinedButton(
                onClick = { showReset = true },
                modifier = Modifier.fillMaxWidth(),
                enabled = !saving,
            ) {
                Icon(Icons.Default.RestartAlt, null, Modifier.size(ExpressiveActionDefaults.iconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.editor_reset_config))
            }
            Button(
                onClick = ::save,
                modifier = Modifier.fillMaxWidth(),
                enabled = !saving,
                prominent = true,
            ) {
                if (saving) CircularProgressIndicator(
                    Modifier.width(18.dp).height(18.dp),
                    color = LocalContentColor.current,
                    strokeWidth = 2.dp,
                )
                else Icon(Icons.Default.Save, null, Modifier.size(ExpressiveActionDefaults.prominentIconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.editor_save))
            }
        }
    }

    if (showDiscard) {
        AlertDialog(
            onDismissRequest = { showDiscard = false },
            title = { Text(stringResource(R.string.editor_discard_title)) },
            text = { Text(stringResource(R.string.editor_discard_note)) },
            confirmButton = {
                TextButton(onClick = {
                    showDiscard = false
                    text = draft.baseline()
                    draft.setDraft(text)
                    message = context.getString(R.string.editor_draft_reset)
                    error = null
                }) { Text(stringResource(R.string.editor_discard_changes)) }
            },
            dismissButton = {
                TextButton(onClick = { showDiscard = false }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
    if (showReset) {
        AlertDialog(
            onDismissRequest = { showReset = false },
            title = { Text(stringResource(R.string.editor_reset_title)) },
            text = { Text(stringResource(R.string.editor_reset_note)) },
            confirmButton = {
                TextButton(onClick = {
                    showReset = false
                    resetConfig()
                }) { Text(stringResource(R.string.editor_reset)) }
            },
            dismissButton = {
                TextButton(onClick = { showReset = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

private fun readBounded(input: InputStream, limit: Long): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    var total = 0L
    while (true) {
        val count = input.read(buffer)
        if (count == -1) break
        if (count == 0) continue
        total += count
        if (total > limit) throw IOException("File exceeds the limit of $limit bytes")
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}
