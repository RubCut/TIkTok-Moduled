package dev.moduled.manager.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material3.AlertDialog
import dev.moduled.manager.ui.ExpressiveButton as Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.InputChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import dev.moduled.manager.ui.ExpressiveLinearProgressIndicator as LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.R
import dev.moduled.manager.repo.OfficialRepository

private data class CatalogInstallSelection(
    val item: CatalogItemUi,
    val choice: CatalogSourceChoice
)

/** Catalog content hosted inside the Modules tab; no nested navigation chrome. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CatalogScreen(
    onBack: () -> Unit,
    onOpenModule: (String) -> Unit
) {
    val context = LocalContext.current
    val application = context.applicationContext as TModulesApplication
    val model: CatalogViewModel = viewModel()
    val state by model.state.collectAsState()
    var showSources by remember { mutableStateOf(false) }
    var showAddSource by remember { mutableStateOf(false) }
    var sourceToRemove by remember { mutableStateOf<CatalogSourceUi?>(null) }
    var sourceChoice by remember { mutableStateOf<CatalogItemUi?>(null) }
    var selection by remember { mutableStateOf<CatalogInstallSelection?>(null) }
    var newSource by remember { mutableStateOf("") }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    var showSort by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<CatalogItemUi?>(null) }
    val bottomPadding = LocalScreenBottomPadding.current
    val chooseInstall: (CatalogItemUi, CatalogSourceChoice) -> Unit = { item, choice ->
        if (OfficialRepository.isOfficial(choice.source.url)) model.requestInstall(item, choice)
        else selection = CatalogInstallSelection(item, choice)
    }

    LaunchedEffect(application) { model.attach(application) }

    Column(
        Modifier.fillMaxSize().padding(horizontal = ModuledSpacing.screen)
            .padding(top = ModuledSpacing.section)
    ) {
        TextField(
            value = state.query,
            onValueChange = model::setQuery,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (state.query.isNotEmpty()) {
                        IconButton(onClick = { model.setQuery("") }) {
                            Icon(Icons.Default.Close, stringResource(R.string.catalog_search_clear))
                        }
                    }
                    IconButton(onClick = { showSources = true }) {
                        Icon(Icons.Default.Link, stringResource(R.string.catalog_sources))
                    }
                }
            },
            placeholder = { Text(stringResource(R.string.catalog_search_metadata)) },
            shape = MaterialTheme.shapes.extraLarge,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { showFilters = true }) {
                Icon(Icons.Default.FilterList, null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.catalog_filters))
                val count = listOf(state.filters.author, state.filters.status).count { it.isNotEmpty() }
                if (count > 0) Text(" ($count)")
            }
            Spacer(Modifier.weight(1f))
            Column {
                TextButton(onClick = { showSort = true }) {
                    Icon(Icons.Default.Sort, null)
                    Spacer(Modifier.width(8.dp))
                    Text(catalogSortLabel(state.sort), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                DropdownMenu(expanded = showSort, onDismissRequest = { showSort = false }) {
                    CatalogSort.entries.forEach { sort ->
                        DropdownMenuItem(
                            text = { Text(catalogSortLabel(sort)) },
                            leadingIcon = if (sort == state.sort) { { Icon(Icons.Default.CheckCircle, null) } } else null,
                            onClick = { model.setSort(sort); showSort = false },
                        )
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = state.filters.category.isEmpty(),
                onClick = { model.setFilters(state.filters.copy(category = "")) },
                label = { Text(stringResource(R.string.catalog_all_categories)) })
            state.categories.forEach { facet ->
                FilterChip(
                    selected = state.filters.category == facet.key,
                    onClick = { model.setFilters(state.filters.copy(category = if (state.filters.category == facet.key) "" else facet.key)) },
                    label = { Text("${catalogCategoryLabel(facet.key)} · ${facet.count}") },
                )
            }
        }
        if (state.filters.author.isNotEmpty() || state.filters.status.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.filters.author.isNotEmpty()) InputChip(
                    selected = true, onClick = { model.setFilters(state.filters.copy(author = "")) },
                    label = { Text(state.filters.author) }, trailingIcon = { Icon(Icons.Default.Close, stringResource(R.string.catalog_remove_filter)) },
                )
                if (state.filters.status.isNotEmpty()) InputChip(
                    selected = true, onClick = { model.setFilters(state.filters.copy(status = "")) },
                    label = { Text(catalogStatusLabel(state.filters.status)) }, trailingIcon = { Icon(Icons.Default.Close, stringResource(R.string.catalog_remove_filter)) },
                )
            }
        }
        if (state.busy && !state.refreshing) {
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.padding(end = 8.dp).width(18.dp).height(18.dp), strokeWidth = 2.dp)
                Text(state.busyLabel, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = model::cancel) { Text(stringResource(R.string.action_cancel)) }
            }
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        state.notice?.let { MessageCard(it, false) }
        state.error?.let { MessageCard(it, true) }
        Text(
            stringResource(R.string.catalog_result_count, state.items.size, state.totalCount),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp)
        )
        PullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = { if (!state.busy) model.refreshSources() },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = ModuledSpacing.section, bottom = ModuledSpacing.section + bottomPadding)
            ) {
                if (state.items.isEmpty()) item {
                    CatalogEmpty(state.query.isNotBlank() || state.filters != CatalogFilters(), onClear = model::clearFilters)
                }
                items(state.items, key = { it.id }) { item ->
                    CatalogItemCard(
                        item = item,
                        onInstall = {
                            if (item.sources.size == 1) chooseInstall(item, item.sources.first())
                            else sourceChoice = item
                        },
                        onOpenModule = { onOpenModule(item.id) },
                        onDetails = { details = item },
                        enabled = !state.busy,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                if (state.notes.isNotEmpty()) item { CatalogNotes(state.notes) }
            }
        }
    }

    if (showFilters) ModalBottomSheet(
        onDismissRequest = { showFilters = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.catalog_filters), style = MaterialTheme.typography.headlineSmall)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.catalog_filter_author), style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = state.filters.author.isEmpty(), onClick = { model.setFilters(state.filters.copy(author = "")) }, label = { Text(stringResource(R.string.catalog_filter_any)) })
                    state.authors.forEach { facet ->
                        FilterChip(selected = state.filters.author == facet.key,
                            onClick = { model.setFilters(state.filters.copy(author = if (state.filters.author == facet.key) "" else facet.key)) },
                            label = { Text("${facet.label} · ${facet.count}") })
                    }
                }
                Text(stringResource(R.string.catalog_filter_status), style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = state.filters.status.isEmpty(), onClick = { model.setFilters(state.filters.copy(status = "")) }, label = { Text(stringResource(R.string.catalog_filter_any)) })
                    state.statuses.forEach { facet ->
                        FilterChip(selected = state.filters.status == facet.key,
                            onClick = { model.setFilters(state.filters.copy(status = if (state.filters.status == facet.key) "" else facet.key)) },
                            label = { Text("${catalogStatusLabel(facet.key)} · ${facet.count}") })
                    }
                }
            }
            Text(stringResource(R.string.catalog_result_count, state.items.size, state.totalCount), style = MaterialTheme.typography.bodyMedium)
            ActionFlow {
                Button(onClick = { showFilters = false }) { Text(stringResource(R.string.catalog_done)) }
                TextButton(onClick = model::clearFilters) { Text(stringResource(R.string.catalog_reset_filters)) }
            }
        }
    }

    details?.let { item ->
        ModalBottomSheet(onDismissRequest = { details = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(item.name, style = MaterialTheme.typography.headlineSmall)
                Text(item.id, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(listOfNotNull(catalogCategoryLabel(item.category), item.authorName.takeIf { it.isNotBlank() }, item.version.takeIf { it.isNotBlank() }).joinToString(" · "))
                if (item.summary.isNotBlank() && item.summary != item.description) Text(item.summary)
                if (item.description.isNotBlank()) Text(item.description)
                if (item.tags.isNotEmpty()) Text(item.tags.joinToString(" · "), style = MaterialTheme.typography.labelLarge)
                if (item.testingAndLimitations.isNotBlank()) {
                    Text(stringResource(R.string.catalog_testing), style = MaterialTheme.typography.titleMedium)
                    Text(item.testingAndLimitations)
                }
                ActionFlow {
                    Button(enabled = !state.busy, onClick = {
                        details = null
                        if (item.sources.size == 1) chooseInstall(item, item.sources.first()) else sourceChoice = item
                    }) { Text(stringResource(if (item.installed) R.string.catalog_reinstall else R.string.catalog_install)) }
                    if (item.sourceUrl.isNotBlank()) TextButton(onClick = { openUrl(context, item.sourceUrl) }) { Text(stringResource(R.string.catalog_source_code)) }
                    item.sources.forEach { source ->
                        TextButton(onClick = { openUrl(context, source.manifestUrl) }) {
                            Text(if (item.sources.size == 1) stringResource(R.string.catalog_descriptor) else source.source.name.ifBlank { source.source.url })
                        }
                    }
                }
            }
        }
    }

    sourceChoice?.let { item ->
        AlertDialog(
            onDismissRequest = { sourceChoice = null },
            title = { Text(stringResource(R.string.catalog_choose_source)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    item.sources.forEach { choice ->
                        TextButton(
                            onClick = {
                                sourceChoice = null
                                chooseInstall(item, choice)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(choice.source.name.ifBlank { choice.source.url }, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { sourceChoice = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
    selection?.let { selected ->
        AlertDialog(
            onDismissRequest = { selection = null },
            title = { Text(stringResource(R.string.catalog_install_title, selected.item.name)) },
            text = {
                Text(stringResource(R.string.catalog_install_verification))
            },
            dismissButton = { TextButton(onClick = { selection = null }) { Text(stringResource(R.string.action_cancel)) } },
            confirmButton = {
                TextButton(onClick = { selection = null; model.requestInstall(selected.item, selected.choice) }) { Text(stringResource(R.string.catalog_install)) }
            }
        )
    }
    state.installPrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = model::dismissPendingInstall,
            title = { Text(stringResource(R.string.catalog_replace_title, prompt.moduleId)) },
            text = {
                Text(stringResource(R.string.catalog_replace_note, prompt.message) +
                    if (prompt.keyChanged) "\n\n" + stringResource(R.string.catalog_key_changed_note) else "")
            },
            dismissButton = { TextButton(onClick = model::dismissPendingInstall) { Text(stringResource(R.string.action_cancel)) } },
            confirmButton = { TextButton(onClick = model::confirmPendingInstall) { Text(stringResource(R.string.catalog_reinstall)) } }
        )
    }
    if (showSources) {
        AlertDialog(
            onDismissRequest = { showSources = false },
            title = { Text(stringResource(R.string.catalog_sources)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(ModuledSpacing.item),
                ) {
                    if (state.sources.isEmpty()) Text(stringResource(R.string.catalog_no_sources))
                    state.sources.forEach { source ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(source.name.ifBlank { source.url }, style = MaterialTheme.typography.titleSmall)
                                Text(source.url, style = MaterialTheme.typography.bodySmall)
                                if (source.lastError.isNotBlank()) Text(source.lastError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(
                                checked = source.enabled,
                                onCheckedChange = { model.setSourceEnabled(source, it) },
                                modifier = Modifier.semantics { contentDescription = source.name.ifBlank { source.url } },
                            )
                            IconButton(onClick = { sourceToRemove = source }) { Icon(Icons.Default.Delete, stringResource(R.string.catalog_remove_source)) }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showAddSource = true }) { Text(stringResource(R.string.action_add)) } },
            dismissButton = { TextButton(onClick = { showSources = false }) { Text(stringResource(R.string.action_close)) } }
        )
    }
    if (showAddSource) {
        AlertDialog(
            onDismissRequest = { showAddSource = false },
            title = { Text(stringResource(R.string.catalog_add_source)) },
            text = { TextField(value = newSource, onValueChange = { newSource = it }, singleLine = true, placeholder = { Text("https://example.org/catalog.json") }) },
            confirmButton = {
                TextButton(onClick = { showAddSource = false; showSources = true; model.addSource(newSource); newSource = "" }) { Text(stringResource(R.string.action_add)) }
            },
            dismissButton = { TextButton(onClick = { showAddSource = false }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
    sourceToRemove?.let { source ->
        AlertDialog(
            onDismissRequest = { sourceToRemove = null },
            title = { Text(stringResource(R.string.catalog_remove_source_title)) },
            text = { Text(stringResource(R.string.catalog_remove_source_note, source.url)) },
            confirmButton = { TextButton(onClick = { sourceToRemove = null; model.removeSource(source) }) { Text(stringResource(R.string.action_delete)) } },
            dismissButton = { TextButton(onClick = { sourceToRemove = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
}

@Composable
private fun CatalogItemCard(
    item: CatalogItemUi,
    onInstall: () -> Unit,
    onOpenModule: () -> Unit,
    onDetails: () -> Unit,
    enabled: Boolean,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color.Transparent,
    ) {
        Column(Modifier.padding(vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(ModuledSpacing.item)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TonalIcon(if (item.installed) Icons.Default.CheckCircle else Icons.Default.Download, prominent = item.installed)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOf(catalogCategoryLabel(item.category), item.authorName).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (item.installed) StatusBadge(text = stringResource(R.string.catalog_installed), tone = StatusTone.POSITIVE)
            if (item.summary.isNotBlank() || item.description.isNotBlank()) Text(
                item.summary.ifBlank { item.description },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            val date = remember(item.updatedAt) {
                try { java.time.Instant.parse(item.updatedAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString() }
                catch (_: Exception) { "" }
            }
            Text(listOfNotNull(item.version.takeIf { it.isNotBlank() }, date.takeIf { it.isNotBlank() }, catalogStatusLabel(item.status)).joinToString(" · "),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (item.sources.size > 1) Text(stringResource(R.string.catalog_meta_multiple, item.id, item.sources.size), style = MaterialTheme.typography.bodySmall)
            ActionFlow {
                Button(onClick = onInstall, enabled = enabled) { Text(stringResource(if (item.installed) R.string.catalog_reinstall else R.string.catalog_install)) }
                TextButton(onClick = onDetails) { Text(stringResource(R.string.catalog_details)) }
                if (item.installed) TextButton(onClick = onOpenModule) { Text(stringResource(R.string.catalog_open_module)) }
            }
        }
    }
}

@Composable
private fun catalogSortLabel(sort: CatalogSort): String = stringResource(when (sort) {
    CatalogSort.UPDATED -> R.string.catalog_sort_updated
    CatalogSort.NAME_ASC -> R.string.catalog_sort_name
    CatalogSort.NAME_DESC -> R.string.catalog_sort_name_desc
})

@Composable
private fun catalogStatusLabel(status: String): String = when (status) {
    "listed" -> stringResource(R.string.catalog_status_listed)
    "archived" -> stringResource(R.string.catalog_status_archived)
    "unlisted" -> stringResource(R.string.catalog_status_unlisted)
    else -> status
}

@Composable
private fun CatalogEmpty(searching: Boolean, onClear: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(ModuledSpacing.card), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Default.Explore, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(if (searching) R.string.catalog_empty_search_title else R.string.catalog_empty_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(if (searching) R.string.catalog_empty_search_body else R.string.catalog_empty_body))
            if (searching) {
                Spacer(Modifier.height(8.dp))
                Button(onClick = onClear) { Text(stringResource(R.string.catalog_reset_filters)) }
            }
        }
    }
}

@Composable
private fun CatalogNotes(notes: List<String>) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(ModuledSpacing.card)) {
            Text(stringResource(R.string.catalog_sources_state), style = MaterialTheme.typography.titleSmall)
            notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 5.dp)) }
        }
    }
}

private fun openUrl(context: android.content.Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: ActivityNotFoundException) {
        android.widget.Toast.makeText(context, R.string.catalog_no_browser, android.widget.Toast.LENGTH_SHORT).show()
    }
}
