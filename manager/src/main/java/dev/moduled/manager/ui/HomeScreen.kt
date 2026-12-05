package dev.moduled.manager.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.WarningAmber
import dev.moduled.manager.ui.ExpressiveButton as Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.moduled.core.BridgeContract
import dev.moduled.core.CatalogIndex
import dev.moduled.core.JsonParser
import dev.moduled.core.Result
import dev.moduled.manager.R
import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.storage.ModuleRecord
import dev.moduled.manager.storage.ModuleStore
import dev.moduled.manager.storage.RepositoryStore
import dev.moduled.manager.storage.SnapshotStore
import dev.moduled.ui.Formatters
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.LinkedHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

private const val PROJECT_REPOSITORY_URL = "https://github.com/RubCut/TIkTok-Moduled"
private const val SNAPSHOT_STALE_AFTER_MS = 24L * 60L * 60L * 1000L
private const val NEW_MODULE_WINDOW_MS = 7L * 24L * 60L * 60L * 1000L
private const val REFRESH_INTERVAL_MS = 30_000L

/** Compose home content. The host owns the app bar and top-level navigation. */
@Composable
fun HomeScreen(
    onOpenModules: () -> Unit,
    onOpenPatcher: () -> Unit,
    onOpenCatalog: () -> Unit,
) {
    val context = LocalContext.current
    val application = remember(context) {
        context.applicationContext as TModulesApplication
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    var homeData by remember(application) { mutableStateOf<HomeData?>(null) }

    // Loading is tied to RESUMED rather than composition: returning to the Home
    // tab refreshes immediately, and no storage work continues while it is hidden.
    LaunchedEffect(application, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            do {
                homeData = withContext(Dispatchers.IO) {
                    readHomeData(application, System.currentTimeMillis())
                }
                delay(REFRESH_INTERVAL_MS)
            } while (isActive)
        }
    }

    val data = homeData
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        ScreenColumn {
            TikTokStatusCard(
                status = data?.tikTokStatus,
                onOpenModules = onOpenModules,
                onOpenPatcher = onOpenPatcher,
            )
            SummaryCard(data)
            NewModulesCard(data?.newModules.orEmpty())
            StatusCard(data)
            LinksCard(context, onOpenCatalog)
        }
    }
}

@Composable
private fun TikTokStatusCard(
    status: PatchedTikTokStatus.State?,
    onOpenModules: () -> Unit,
    onOpenPatcher: () -> Unit,
) {
    val installed = status == PatchedTikTokStatus.State.INSTALLED
    val title = when (status) {
        PatchedTikTokStatus.State.INSTALLED -> R.string.main_tiktok_installed
        PatchedTikTokStatus.State.MISSING -> R.string.main_tiktok_missing
        PatchedTikTokStatus.State.UNKNOWN -> R.string.main_tiktok_unknown
        null -> R.string.main_tiktok_checking
    }
    val description = when (status) {
        PatchedTikTokStatus.State.INSTALLED -> R.string.main_tiktok_installed_note
        PatchedTikTokStatus.State.MISSING -> R.string.main_tiktok_missing_note
        PatchedTikTokStatus.State.UNKNOWN -> R.string.main_tiktok_unknown_note
        null -> R.string.main_tiktok_checking_note
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = if (installed) MaterialTheme.colorScheme.secondaryContainer
                else MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = if (installed) MaterialTheme.colorScheme.onSecondaryContainer
                else MaterialTheme.colorScheme.onTertiaryContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(ModuledSpacing.card)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(if (installed) Icons.Default.CheckCircle else Icons.Default.WarningAmber, null)
                Text(
                    text = stringResource(title),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(description),
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(20.dp))
            ActionFlow {
                if (installed) {
                    Button(onClick = onOpenModules, prominent = true) {
                        Icon(Icons.Default.Extension, null, Modifier.size(ExpressiveActionDefaults.prominentIconSize))
                        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.main_open_modules))
                    }
                } else {
                    Button(onClick = onOpenPatcher, prominent = true) {
                        Icon(Icons.Default.Build, null, Modifier.size(ExpressiveActionDefaults.prominentIconSize))
                        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                        Text(stringResource(if (status == PatchedTikTokStatus.State.MISSING) {
                            R.string.main_patch_tiktok
                        } else {
                            R.string.main_open_patcher
                        }))
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryCard(data: HomeData?) {
    val enabled = if (data?.stateAvailable == true) data.active.size.toString() else "—"
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(24.dp))
            Spacer(Modifier.size(12.dp))
            Text(
                text = stringResource(R.string.main_metric_enabled),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = enabled,
                style = MaterialTheme.typography.headlineMedium,
            )
        }
    }
}

@Composable
private fun NewModulesCard(entries: List<CatalogIndex.Entry>) {
    Column(verticalArrangement = Arrangement.spacedBy(ModuledSpacing.item)) {
        SectionHeading(stringResource(R.string.main_new_title))
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            ),
        ) {
            if (entries.isEmpty()) {
                Row(
                    Modifier.padding(ModuledSpacing.card),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.AutoAwesome, null)
                    Text(stringResource(R.string.main_new_empty), style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                Column(modifier = Modifier.padding(ModuledSpacing.card)) {
                    entries.forEachIndexed { index, entry ->
                        if (index > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = ModuledSpacing.item),
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                modifier = Modifier.size(32.dp),
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.tertiary,
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.AutoAwesome, null, tint = MaterialTheme.colorScheme.onTertiary)
                                }
                            }
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 8.dp),
                            ) {
                                Text(
                                    text = entry.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                )
                                Text(
                                    text = entry.id,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusCard(data: HomeData?) {
    val context = LocalContext.current
    val stateAvailable = data?.stateAvailable == true
    val bridgeReady = stateAvailable && data.bridgeAvailable
    val snapshotText = when {
        data == null -> stringResource(R.string.main_state_unavailable)
        data.snapshotErrorCode != null -> if (data.snapshotErrorCode == "SNAPSHOT_MISSING") {
            stringResource(R.string.main_snapshot_none)
        } else {
            stringResource(R.string.state_error) + ": " + data.snapshotErrorCode
        }
        data.snapshotGeneration != null && data.snapshotAgeMs != null -> {
            if (data.snapshotAgeMs > SNAPSHOT_STALE_AFTER_MS) {
                stringResource(
                    R.string.main_snapshot_stale,
                    Formatters.humanAge(context, data.snapshotAgeMs),
                )
            } else {
                stringResource(
                    R.string.main_snapshot_age,
                    Formatters.humanAge(context, data.snapshotAgeMs),
                )
            }
        }
        else -> stringResource(R.string.main_state_unavailable)
    }
    val pendingText = if (!stateAvailable || (data?.snapshotGeneration ?: 0L) <= 0L) {
        stringResource(R.string.main_state_unavailable)
    } else if (data?.pending == true) {
        stringResource(R.string.main_pending_restart)
    } else {
        stringResource(R.string.main_no_pending)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(),
    ) {
        Column(modifier = Modifier.padding(ModuledSpacing.card)) {
            Column(verticalArrangement = Arrangement.spacedBy(ModuledSpacing.item)) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.main_bridge_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    StatusBadge(
                        text = when {
                            !stateAvailable -> stringResource(R.string.diagnostics_empty)
                            bridgeReady -> stringResource(R.string.main_bridge_badge)
                            else -> stringResource(R.string.main_bridge_unknown)
                        },
                        tone = if (bridgeReady) StatusTone.POSITIVE else StatusTone.ATTENTION,
                    )
                }
                Text(
                    text = when {
                        !stateAvailable -> stringResource(R.string.main_state_unavailable)
                        bridgeReady -> stringResource(R.string.main_bridge_ready, BridgeContract.AUTHORITY)
                        else -> stringResource(R.string.main_bridge_unknown)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = ModuledSpacing.section))
            Text(
                text = snapshotText,
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = pendingText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LinksCard(context: Context, onOpenCatalog: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        ),
    ) {
        Column {
            ListItem(
                headlineContent = { Text(stringResource(R.string.main_project_link)) },
                leadingContent = { Icon(Icons.Default.Code, null) },
                trailingContent = { Icon(Icons.AutoMirrored.Filled.OpenInNew, null) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
                modifier = Modifier.clickable { openExternal(context, PROJECT_REPOSITORY_URL) },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            ListItem(
                headlineContent = { Text(stringResource(R.string.main_catalog_link)) },
                leadingContent = { Icon(Icons.Default.Public, null) },
                trailingContent = { Icon(Icons.AutoMirrored.Filled.ArrowForward, null) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
                modifier = Modifier.clickable(onClick = onOpenCatalog),
            )
        }
    }
}

private fun openExternal(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: RuntimeException) {
        // A missing browser is non-fatal; the home screen remains usable.
    }
}

private data class HomeData(
    val installed: List<ModuleRecord>,
    val active: List<ModuleRecord>,
    val newModules: List<CatalogIndex.Entry>,
    val stateAvailable: Boolean,
    val snapshotGeneration: Long?,
    val snapshotAgeMs: Long?,
    val snapshotErrorCode: String?,
    val pending: Boolean,
    val bridgeAvailable: Boolean,
    val tikTokStatus: PatchedTikTokStatus.State,
)

private fun readHomeData(application: TModulesApplication, nowMs: Long): HomeData {
    val installed = ArrayList<ModuleRecord>()
    val active = ArrayList<ModuleRecord>()
    val modules = ModuleStore(application.modulesRoot())
    val snapshots = SnapshotStore(application.storageRoot())

    val listed: Result<List<ModuleRecord>>? = try {
        modules.list()
    } catch (_: RuntimeException) {
        null
    }
    val stateAvailable = listed?.isOk() == true
    val snapshotResult = try {
        snapshots.active()
    } catch (_: RuntimeException) {
        null
    }
    var generation = 0L
    var pending = false
    if (listed?.isOk() == true) {
        installed.addAll(listed?.value().orEmpty())
        installed.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { displayName(it) })
        active.addAll(installed.filter { it.state.enabled })
        generation = snapshotResult?.let { result ->
            if (result.isOk()) result.value().generation else 0L
        } ?: 0L
        installed.forEach { record ->
            if (record.pendingApply(generation)) {
                pending = true
            }
        }
    }
    active.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { displayName(it) })

    val snapshot = snapshotResult?.let { result ->
        if (result.isOk()) result.value() else null
    }
    val snapshotErrorCode = if (snapshot == null) {
        snapshotResult?.errorCode() ?: "SNAPSHOT_MISSING"
    } else {
        null
    }
    val snapshotAgeMs = snapshot?.let {
        maxOf(0L, nowMs - it.createdWallMs)
    }
    val bridgeRegistered = try {
        application.packageManager.resolveContentProvider(BridgeContract.AUTHORITY, 0) != null
    } catch (_: RuntimeException) {
        false
    }
    val tikTokStatus = PatchedTikTokStatus.read(application)
    val bridgeAvailable = stateAvailable && application.startupError() == null
        && bridgeRegistered && tikTokStatus == PatchedTikTokStatus.State.INSTALLED
    val newModules = try {
        readNewCatalogModules(application, nowMs)
    } catch (_: RuntimeException) {
        emptyList()
    }

    return HomeData(
        installed = installed,
        active = active,
        newModules = newModules,
        stateAvailable = stateAvailable,
        snapshotGeneration = snapshot?.generation,
        snapshotAgeMs = snapshotAgeMs,
        snapshotErrorCode = snapshotErrorCode,
        pending = pending,
        bridgeAvailable = bridgeAvailable,
        tikTokStatus = tikTokStatus,
    )
}

/** Reads validated cached catalogs and only accepts an explicit recent updatedAt. */
private fun readNewCatalogModules(
    application: TModulesApplication,
    nowMs: Long,
): List<CatalogIndex.Entry> {
    val store = RepositoryStore(application.repositoryRoot())
    val found = LinkedHashMap<String, CatalogIndex.Entry>()
    val threshold = nowMs - NEW_MODULE_WINDOW_MS
    for (source in store.sources()) {
        if (!source.enabled) {
            continue
        }
        val cached = try {
            store.cachedCatalog(source.url)
        } catch (_: RuntimeException) {
            continue
        }
        if (!cached.isOk()) {
            continue
        }
        val publishedAt = readPublishedAt(store, source.url)
        if (publishedAt <= 0L || publishedAt < threshold || publishedAt > nowMs) {
            continue
        }
        for (entry in cached.value().index.modules) {
            found.putIfAbsent(entry.id, entry)
        }
    }
    return found.values.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
}

/** RepositoryStore validates the catalog; this safely reads its optional freshness field. */
private fun readPublishedAt(store: RepositoryStore, url: String): Long {
    val cache = File(File(store.directoryForTest(), "cache"), cacheFileName(url))
    if (!cache.isFile) {
        return 0L
    }
    return try {
        val parsed = JsonParser.parse(
            String(Files.readAllBytes(cache.toPath()), StandardCharsets.UTF_8),
        )
        if (parsed !is Map<*, *>) {
            0L
        } else {
            when (val value = parsed["updatedAt"]) {
                is Long -> value
                is String -> try {
                    Instant.parse(value).toEpochMilli()
                } catch (_: DateTimeParseException) {
                    LocalDate.parse(value).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
                }
                else -> 0L
            }
        }
    } catch (_: IOException) {
        0L
    } catch (_: RuntimeException) {
        0L
    }
}

/** Mirrors RepositoryStore's stable cache filename without changing that storage class. */
private fun cacheFileName(url: String): String {
    var key = Integer.toHexString(url.hashCode()) + "-" + url.replace(Regex("[^A-Za-z0-9._-]"), "_")
    if (key.length > 120) {
        key = key.substring(0, 120)
    }
    return "$key.json"
}

private fun displayName(record: ModuleRecord): String {
    val name = record.manifest.name
    return if (name.isNullOrEmpty()) record.id() else name
}
