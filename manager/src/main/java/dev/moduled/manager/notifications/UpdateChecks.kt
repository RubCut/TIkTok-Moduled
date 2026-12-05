package dev.moduled.manager.notifications

import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.repo.CatalogClient
import dev.moduled.manager.repo.HttpFetcher
import dev.moduled.manager.repo.OfficialRepository
import dev.moduled.manager.repo.UrlFetcher
import dev.moduled.manager.storage.ModuleRecord
import dev.moduled.manager.storage.ModuleState
import dev.moduled.manager.storage.ModuleStore
import dev.moduled.manager.storage.RepositoryStore
import dev.moduled.manager.update.UpdateClient
import java.util.concurrent.atomic.AtomicBoolean

class UpdateChecks(private val app: TModulesApplication,
                   private val fetcher: HttpFetcher = UrlFetcher()) {
    /** Returns whether a failed source needs a later retry. Independent checks do not suppress each other. */
    fun run(cancel: AtomicBoolean): Boolean {
        var retry = false
        if (app.settings().autoCheckUpdates() && !cancel.get()) {
            try {
                val code = app.packageManager.getPackageInfo(app.packageName, 0).longVersionCode
                val release = UpdateClient(fetcher).check(code, cancel)
                if (!cancel.get() && app.settings().autoCheckUpdates()) {
                    if (release != null) ManagerNotifications.managerUpdate(app, release)
                    app.getSharedPreferences("manager-updates", 0).edit().putLong("lastSuccessfulCheck", System.currentTimeMillis()).apply()
                }
            } catch (_: Exception) { retry = true }
        }
        if (app.settings().notifyModuleUpdates() && !cancel.get()) {
            try { if (checkModules(cancel)) retry = true } catch (_: Exception) { retry = true }
        }
        return retry
    }

    private fun checkModules(cancel: AtomicBoolean): Boolean {
        val local = ModuleStore(app.modulesRoot()).list()
        if (!local.isOk) return true
        val installed = local.value().associateBy { it.id() }
        if (installed.isEmpty()) return false
        val client = CatalogClient(fetcher)
        val sources = RepositoryStore(app.repositoryRoot()).sources().filter { it.enabled }
        var retry = false
        for (source in sources) {
            if (cancel.get() || !app.settings().notifyModuleUpdates()) break
            val index = client.fetchCatalog(source.url, cancel)
            if (!index.isOk) { retry = true; continue }
            for (entry in index.value().modules) {
                if (cancel.get()) break
                val module = installed[entry.id] ?: continue
                if (!sourceMatches(module, source.url, sources.size)) continue
                // Minimal custom indexes have no version metadata; descriptors are authoritative.
                if (entry.versionCode > 0 && entry.versionCode <= module.manifest.versionCode) continue
                val remote = client.fetchDescriptor(entry.manifestUrl, cancel)
                if (!remote.isOk) { retry = true; continue }
                val manifest = remote.value().manifest
                if (manifest.id != module.id() || manifest.versionCode <= module.manifest.versionCode) continue
                // Reload immediately before notifying: a source/module may change while the network request runs.
                val stillEnabled = RepositoryStore(app.repositoryRoot()).sources().any { it.url == source.url && it.enabled }
                val current = ModuleStore(app.modulesRoot()).get(module.id())
                if (!cancel.get() && app.settings().notifyModuleUpdates() && stillEnabled && current.isOk &&
                    sourceMatches(current.value(), source.url, sources.size) && manifest.versionCode > current.value().manifest.versionCode) {
                    ManagerNotifications.moduleUpdate(app, manifest.id, manifest.name, manifest.version, manifest.versionCode)
                }
            }
        }
        return retry
    }

    companion object {
        internal fun sourceMatches(module: ModuleRecord, source: String, enabledSources: Int): Boolean =
            if (module.state.origin == ModuleState.Origin.REPOSITORY && module.state.sourceUrl.isNotEmpty())
                module.state.sourceUrl == source
            else OfficialRepository.isOfficial(source) || enabledSources == 1

    }
}
