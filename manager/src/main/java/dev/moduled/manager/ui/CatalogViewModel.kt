package dev.moduled.manager.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.moduled.core.CatalogIndex
import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.R
import dev.moduled.manager.repo.CatalogClient
import dev.moduled.manager.repo.OfficialRepository
import dev.moduled.manager.repo.UrlFetcher
import dev.moduled.manager.repo.HttpFetcher
import dev.moduled.manager.storage.InstallRequest
import dev.moduled.manager.storage.ModuleStore
import dev.moduled.manager.storage.RepositoryStore
import dev.moduled.ui.Formatters
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class CatalogSourceUi(
    val url: String,
    val name: String,
    val enabled: Boolean,
    val lastUpdatedMs: Long,
    val lastError: String
)

data class CatalogSourceChoice(
    val source: CatalogSourceUi,
    val manifestUrl: String
)

data class CatalogItemUi(
    val id: String,
    val name: String,
    val description: String,
    val sources: List<CatalogSourceChoice>,
    val installed: Boolean,
    val summary: String = "",
    val category: String = "other",
    val authorName: String = "",
    val status: String = "listed",
    val tags: List<String> = emptyList(),
    val updatedAt: String = "",
    val version: String = "",
    val sourceUrl: String = "",
    val testingAndLimitations: String = "",
)

data class CatalogInstallPrompt(
    val moduleId: String,
    val sourceUrl: String,
    val message: String,
    val keyChanged: Boolean
)

data class CatalogUiState(
    val items: List<CatalogItemUi> = emptyList(),
    val sources: List<CatalogSourceUi> = emptyList(),
    val notes: List<String> = emptyList(),
    val query: String = "",
    val filters: CatalogFilters = CatalogFilters(),
    val sort: CatalogSort = CatalogSort.UPDATED,
    val categories: List<CatalogFacet> = emptyList(),
    val authors: List<CatalogFacet> = emptyList(),
    val statuses: List<CatalogFacet> = emptyList(),
    val totalCount: Int = 0,
    val busy: Boolean = false,
    val refreshing: Boolean = false,
    val busyLabel: String = "",
    val sourceCount: Int = 0,
    val notice: String? = null,
    val error: String? = null,
    val installPrompt: CatalogInstallPrompt? = null
)

private data class CatalogSourceEntry(
    val source: RepositoryStore.Source,
    val entry: CatalogIndex.Entry,
    val category: String,
)

/** Repository/cache/install state for the catalog embedded in Modules. */
class CatalogViewModel(private val fetcher: HttpFetcher = UrlFetcher()) : ViewModel() {
    companion object {
        const val DEFAULT_CATALOG_URL =
            OfficialRepository.CATALOG_URL
    }

    private val _state = MutableStateFlow(CatalogUiState())
    val state: StateFlow<CatalogUiState> = _state.asStateFlow()
    private val merged = linkedMapOf<String, MutableList<CatalogSourceEntry>>()
    private val installed = mutableSetOf<String>()
    private var app: TModulesApplication? = null
    private var operation = AtomicBoolean(false)
    private var pendingDownload: CatalogClient.DownloadedModule? = null
    private var pendingChoice: CatalogSourceEntry? = null

    fun attach(application: TModulesApplication) {
        if (app == null) {
            val stored = application.getSharedPreferences("catalog-browser", 0).getString("sort", null)
            _state.value = _state.value.copy(sort = CatalogSort.entries.firstOrNull { it.name == stored } ?: CatalogSort.UPDATED)
        }
        app = application
        loadLocalState(refreshAfterLoad = application.settings().autoRefreshCatalog())
    }

    fun setQuery(query: String) {
        _state.value = _state.value.copy(query = query)
        render()
    }

    fun setFilters(filters: CatalogFilters) {
        _state.value = _state.value.copy(filters = filters)
        render()
    }

    fun clearFilters() {
        _state.value = _state.value.copy(query = "", filters = CatalogFilters())
        render()
    }

    fun setSort(sort: CatalogSort) {
        app?.getSharedPreferences("catalog-browser", 0)?.edit()?.putString("sort", sort.name)?.apply()
        _state.value = _state.value.copy(sort = sort)
        render()
    }

    fun clearNotice() {
        _state.value = _state.value.copy(notice = null, error = null)
    }

    fun cancel() {
        operation.set(true)
        _state.value = _state.value.copy(notice = app?.getString(R.string.catalog_cancelled), busy = false, refreshing = false, busyLabel = "")
    }

    fun refreshSources() {
        val application = app ?: return
        if (_state.value.busy) {
            _state.value = _state.value.copy(notice = application.getString(R.string.catalog_busy))
            return
        }
        val token = beginOperation()
        _state.value = _state.value.copy(busy = true, refreshing = true, busyLabel = application.getString(R.string.catalog_refreshing), notice = null, error = null)
        viewModelScope.launch(Dispatchers.IO) {
            var success = 0
            var problem: String? = null
            try {
                val store = RepositoryStore(application.repositoryRoot())
                val client = CatalogClient(fetcher)
                store.sources().forEach { source ->
                    if (!source.enabled || token.get()) return@forEach
                    val result = client.fetchCatalog(source.url, token)
                    if (token.get()) return@forEach
                    // A source may be disabled/deleted while its request is in flight.
                    val current = RepositoryStore(application.repositoryRoot())
                    if (current.sources().none { it.url == source.url && it.enabled }) return@forEach
                    if (result.isOk()) {
                        val saved = current.cacheCatalog(source.url, result.value().toJsonBytes())
                        if (saved.isOk()) success++
                        else { current.recordError(source.url, saved.errorMessage()); problem = saved.errorCode() }
                    } else {
                        current.recordError(source.url, "${result.errorCode()}: ${result.errorMessage()}")
                        if (problem == null) problem = result.errorCode()
                    }
                }
            } catch (t: Throwable) {
                problem = problem ?: t.toString()
            }
            withContext(Dispatchers.Main.immediate) {
                if (token != operation) return@withContext
                _state.value = _state.value.copy(
                    busy = false, refreshing = false, busyLabel = "",
                    notice = when {
                        token.get() -> application.getString(R.string.catalog_cancelled)
                        success == 0 && problem != null -> application.getString(R.string.catalog_refresh_failed)
                        else -> null
                    },
                    error = null
                )
                loadLocalState()
            }
        }
    }

    fun requestInstall(item: CatalogItemUi, choice: CatalogSourceChoice) {
        if (item.sources.size > 1) {
            // The screen chooses a source before calling this method. This guard
            // keeps accidental implicit source selection impossible in the VM.
        }
        if (_state.value.busy) return
        download(item.id, choice)
    }

    fun confirmPendingInstall() {
        val application = app ?: return
        val download = pendingDownload ?: return
        val choice = pendingChoice ?: return
        val prompt = _state.value.installPrompt ?: return
        val token = operation
        _state.value = _state.value.copy(busy = true, busyLabel = application.getString(R.string.catalog_installing_module, prompt.moduleId))
        viewModelScope.launch(Dispatchers.IO) {
            installDownloaded(
                download,
                choice,
                confirmReplace = true,
                confirmNewKey = prompt.keyChanged,
                token = token
            )
        }
    }

    fun dismissPendingInstall() {
        pendingDownload?.archive?.delete()
        pendingDownload = null
        pendingChoice = null
        _state.value = _state.value.copy(installPrompt = null)
    }

    fun setSourceEnabled(source: CatalogSourceUi, enabled: Boolean) {
        val application = app ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val result = RepositoryStore(application.repositoryRoot()).setEnabled(source.url, enabled)
            withContext(Dispatchers.Main.immediate) {
                if (!result.isOk()) _state.value = _state.value.copy(error = result.errorMessage())
                loadLocalState()
            }
        }
    }

    fun removeSource(source: CatalogSourceUi) {
        val application = app ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val result = RepositoryStore(application.repositoryRoot()).removeSource(source.url)
            withContext(Dispatchers.Main.immediate) {
                _state.value = _state.value.copy(
                    notice = if (result.isOk()) application.getString(R.string.catalog_source_removed) else null,
                    error = if (result.isOk()) null else result.errorMessage()
                )
                loadLocalState()
            }
        }
    }

    fun addSource(url: String) {
        val application = app ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val result = RepositoryStore(application.repositoryRoot()).addSource(url.trim(), url.trim())
            withContext(Dispatchers.Main.immediate) {
                _state.value = _state.value.copy(
                    notice = if (result.isOk()) application.getString(R.string.catalog_source_added) else null,
                    error = if (result.isOk()) null else "${result.errorCode()}: ${result.errorMessage()}"
                )
                loadLocalState()
            }
        }
    }

    private fun download(itemId: String, choice: CatalogSourceChoice) {
        val application = app ?: return
        val token = beginOperation()
        _state.value = _state.value.copy(busy = true, busyLabel = application.getString(R.string.catalog_downloading_module, itemId), error = null)
        viewModelScope.launch(Dispatchers.IO) {
            val sourceEntry = merged[itemId]?.firstOrNull {
                it.source.url == choice.source.url && it.entry.manifestUrl == choice.manifestUrl
            }
            if (sourceEntry == null) {
                finishFailure(token, "CATALOG_SOURCE_MISSING", "Source no longer available")
                return@launch
            }
            val client = CatalogClient(fetcher)
            val descriptor = client.fetchDescriptor(choice.manifestUrl, token)
            if (!descriptor.isOk()) {
                finishFailure(token, descriptor.errorCode(), descriptor.errorMessage())
                return@launch
            }
            if (descriptor.value().manifest.id != itemId) {
                finishFailure(token, "CATALOG_ID_MISMATCH", "Descriptor does not match the selected module")
                return@launch
            }
            val downloaded = client.downloadModule(descriptor.value(), application.downloadsRoot(), token)
            if (!downloaded.isOk()) {
                finishFailure(token, downloaded.errorCode(), downloaded.errorMessage())
                return@launch
            }
            if (token.get() || token !== operation) {
                downloaded.value().archive.delete()
                return@launch
            }
            installDownloaded(downloaded.value(), sourceEntry, false, false, token)
        }
    }

    private suspend fun installDownloaded(
        downloaded: CatalogClient.DownloadedModule,
        source: CatalogSourceEntry,
        confirmReplace: Boolean,
        confirmNewKey: Boolean,
        token: AtomicBoolean = operation
    ) {
        val application = app ?: return
        val request = InstallRequest.fromRepository(
            downloaded.archive,
            source.source.url
        ).archiveSha256(downloaded.archiveSha256)
            .trustConfirmed(OfficialRepository.trustsDownload(source.source.url, source.entry.manifestUrl, downloaded))
            .authorKeyFingerprint(downloaded.descriptor.authorKeyFingerprint)
            .confirmReplace(confirmReplace)
            .confirmNewKey(confirmNewKey)
            .build()
        val result = ModuleStore(application.modulesRoot()).install(request)
        withContext(Dispatchers.Main.immediate) {
            if (token !== operation) return@withContext
            if (result.isOk()) {
                downloaded.archive.delete()
                pendingDownload = null
                pendingChoice = null
                _state.value = _state.value.copy(
                    busy = false, busyLabel = "", installPrompt = null,
                    notice = application.getString(if (result.value().record.state.enabled) R.string.modules_updated_enabled
                        else R.string.modules_new_installed_disabled), error = null
                )
                loadLocalState()
            } else if (result.errorCode() == "INSTALL_REQUIRES_CONFIRMATION" ||
                result.errorCode() == "INSTALL_KEY_CHANGED"
            ) {
                pendingDownload = downloaded
                pendingChoice = source
                _state.value = _state.value.copy(
                    busy = false, busyLabel = "",
                    installPrompt = CatalogInstallPrompt(
                        downloaded.manifest.id,
                        source.source.url,
                        result.errorMessage(),
                        result.errorCode() == "INSTALL_KEY_CHANGED"
                    )
                )
            } else {
                downloaded.archive.delete()
                _state.value = _state.value.copy(
                    busy = false, busyLabel = "",
                    error = "${result.errorCode()}: ${result.errorMessage()}"
                )
            }
        }
    }

    private suspend fun finishFailure(token: AtomicBoolean, code: String, message: String) {
        withContext(Dispatchers.Main.immediate) {
            if (token !== operation) return@withContext
            _state.value = _state.value.copy(busy = false, busyLabel = "", error = "$code: $message")
        }
    }

    private fun beginOperation(): AtomicBoolean {
        operation.set(true)
        return AtomicBoolean(false).also { operation = it }
    }

    private fun loadLocalState(refreshAfterLoad: Boolean = false) {
        val application = app ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val localMerged = linkedMapOf<String, MutableList<CatalogSourceEntry>>()
            val localNotes = mutableListOf<String>()
            val localInstalled = mutableSetOf<String>()
            var count = 0
            try {
                val store = RepositoryStore(application.repositoryRoot())
                seedDefaultSourceIfNeeded(store, application)
                val sources = store.sources()
                count = sources.size
                val now = System.currentTimeMillis()
                sources.forEach { source ->
                    val label = source.name.ifEmpty { source.url }
                    val cached = store.cachedCatalog(source.url)
                    if (source.enabled && cached.isOk()) {
                        cached.value().index.modules.forEach { entry ->
                            localMerged.getOrPut(entry.id) { mutableListOf() }
                                .add(CatalogSourceEntry(source, entry, CatalogCategories.key(entry.type, cached.value().index.categories)))
                        }
                        localNotes += application.getString(R.string.catalog_source_cache, label,
                            Formatters.humanAge(application, now - cached.value().updatedMs))
                    } else {
                        localNotes += application.getString(R.string.catalog_source_never, label)
                    }
                    if (source.lastError.isNotEmpty()) {
                        localNotes += application.getString(R.string.catalog_source_error, source.lastError)
                    }
                }
                val modules = ModuleStore(application.modulesRoot()).list()
                if (modules.isOk()) modules.value().forEach { localInstalled += it.id() }
            } catch (t: Throwable) {
                localNotes += application.getString(R.string.catalog_local_error) + ": $t"
            }
            withContext(Dispatchers.Main.immediate) {
                merged.clear()
                merged.putAll(localMerged)
                installed.clear()
                installed.addAll(localInstalled)
                _state.value = _state.value.copy(
                    sources = localMergedSources(application),
                    notes = localNotes,
                    sourceCount = count
                )
                render()
                if (refreshAfterLoad && !_state.value.busy) refreshSources()
            }
        }
    }

    private fun localMergedSources(application: TModulesApplication): List<CatalogSourceUi> {
        return try {
            RepositoryStore(application.repositoryRoot()).sources().map {
                CatalogSourceUi(it.url, it.name, it.enabled, it.lastUpdatedMs, it.lastError)
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun seedDefaultSourceIfNeeded(store: RepositoryStore, application: TModulesApplication) {
        store.initializeOfficialSource(application.settings())
    }

    private fun render() {
        val candidates = merged.flatMap { (id, sources) -> sources.map { variant ->
            val entry = variant.entry
            CatalogItemUi(
                id = id,
                name = entry.name,
                description = entry.description,
                sources = listOf(variant).map {
                    CatalogSourceChoice(
                        CatalogSourceUi(
                            it.source.url,
                            it.source.name,
                            it.source.enabled,
                            it.source.lastUpdatedMs,
                            it.source.lastError
                        ),
                        it.entry.manifestUrl
                    )
                },
                installed = installed.contains(id),
                summary = entry.summary,
                category = variant.category,
                authorName = entry.authorName,
                status = entry.status,
                tags = entry.tags,
                updatedAt = entry.updatedAt,
                version = entry.version,
                sourceUrl = entry.sourceUrl,
                testingAndLimitations = entry.testingAndLimitations,
            )
        } }
        val state = _state.value
        val presentation = presentCatalog(candidates, state.query, state.filters, state.sort)
        _state.value = state.copy(items = presentation.items, categories = presentation.categories,
            authors = presentation.authors, statuses = presentation.statuses, totalCount = presentation.total)
    }

    override fun onCleared() {
        operation.set(true)
        pendingDownload?.archive?.delete()
        super.onCleared()
    }
}
