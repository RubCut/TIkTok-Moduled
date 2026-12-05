package dev.moduled.manager.notifications

import android.content.pm.PackageManager
import android.os.Build
import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.apkmirror.ApkMirrorClient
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
                   private val fetcher: HttpFetcher = UrlFetcher(),
                   private val mirror: ApkMirrorClient = ApkMirrorClient()) {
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
        if (app.settings().notifyTikTokUpdates() && !cancel.get()) {
            try {
                val latest = mirror.latest(cancel)
                val preferences = app.getSharedPreferences("original-tiktok", 0)
                val observed = preferences.getString("observedVersion", null)
                val installed = try { app.packageManager.getPackageInfo(ApkMirrorClient.PACKAGE, 0).versionName }
                    catch (_: PackageManager.NameNotFoundException) { null }
                val selected = preferences.getString("selectedVersion", null)
                val baseline = listOfNotNull(observed, installed, selected).maxWithOrNull(ApkMirrorClient::compareVersions)
                if (!cancel.get() && app.settings().notifyTikTokUpdates()) {
                    if (baseline == null) preferences.edit().putString("observedVersion", latest.version).apply()
                    else if (ApkMirrorClient.compareVersions(latest.version, baseline) > 0) {
                        // Version ordering uses dotted numbers, not APKMirror's per-variant versionCode.
                        val key = versionKey(latest.version)
                        if (ManagerNotifications.originalUpdate(app, latest.version, key)) {
                            preferences.edit().putString("observedVersion", latest.version).apply()
                        }
                    }
                }
            } catch (_: Exception) { retry = true }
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

        internal fun versionKey(version: String): Long = version.split('.').take(4)
            .let { parts -> (0..3).fold(0L) { result, index -> result * 10000 + (parts.getOrNull(index)?.toLongOrNull() ?: 0).coerceIn(0, 9999) } }
    }
}
