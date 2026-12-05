package dev.moduled.manager.storage

import android.app.NotificationManager
import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.notifications.UpdateChecks
import dev.moduled.manager.repo.HttpFetcher
import dev.moduled.manager.repo.OfficialRepository
import dev.moduled.manager.update.UpdateClient
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = TModulesApplication::class)
class BackgroundUpdatesTest {
    private val app get() = RuntimeEnvironment.getApplication() as TModulesApplication

    private class Transport : HttpFetcher {
        val requests = mutableListOf<String>()
        var beforeDescriptor: (() -> Unit)? = null
        var failManager = false
        override fun fetch(url: String, maxBytes: Long, timeoutMs: Int, maxRedirects: Int, cancel: BooleanArray?): ByteArray {
            requests += url
            return when {
                url.contains("api.github.com") || url == UpdateClient.LATEST_PAGE_URL -> {
                    if (failManager) throw IOException("offline")
                    "[]"
                }
                url == OfficialRepository.PRESENTATION_URL -> """{"schemaVersion":1,"name":"Test","modules":[{"id":"sample.module","name":"Sample","description":"Test","manifestUrl":"https://example.com/module.json"}]}"""
                url == "https://example.com/module.json" -> {
                    beforeDescriptor?.invoke()
                    TestModulePackage.manifest("sample.module", "2.0", 2, 1, "Example", "com.zhiliaoapp.musically")
                        .removeSuffix("}") + ",\"downloadUrl\":\"https://example.com/module.zip\",\"archiveSha256\":\"${"a".repeat(64)}\"}"
                }
                else -> throw AssertionError("Unexpected request: $url")
            }.toByteArray()
        }
        override fun fetchToFile(url: String, target: File, maxBytes: Long, timeoutMs: Int, maxRedirects: Int, cancel: BooleanArray?): Long =
            throw AssertionError("Background checks must never download executable code")
    }

    private fun installModule() {
        val packages = File(app.cacheDir, "fixtures").also { it.mkdirs() }
        val archive = TestModulePackage.buildValid(packages, "module.zip", "sample.module", "1.0", 1)
        assertTrue(ModuleStore(app.modulesRoot()).install(InstallRequest.fromRepository(archive,
            OfficialRepository.CATALOG_URL).trustConfirmed(true).build()).isOk)
    }

    @Test fun minimalCatalogUsesDescriptorAndNotifiesOnlyNewInstalledVersionsWithoutDownloading() {
        installModule()
        val transport = Transport()
        assertFalse(UpdateChecks(app, transport).run(AtomicBoolean(false)))
        assertTrue(transport.requests.contains("https://example.com/module.json"))
        assertEquals(1, shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.size)
        assertEquals(1L, ModuleStore(app.modulesRoot()).get("sample.module").value().manifest.versionCode)
        assertFalse(UpdateChecks(app, transport).run(AtomicBoolean(false)))
        assertEquals(1, shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.size)
    }

    @Test fun disabledOrRemovedSourceCannotProduceALateNotification() {
        for (remove in listOf(false, true)) {
            if (remove) RepositoryStore(app.repositoryRoot()).setEnabled(OfficialRepository.CATALOG_URL, true)
            installIfNeeded()
            app.settings().setBoolean(SettingsStore.KEY_AUTO_CHECK_UPDATES, false)
            val transport = Transport().apply { beforeDescriptor = {
                val store = RepositoryStore(app.repositoryRoot())
                if (remove) store.removeSource(OfficialRepository.CATALOG_URL) else store.setEnabled(OfficialRepository.CATALOG_URL, false)
            } }
            UpdateChecks(app, transport).run(AtomicBoolean(false))
            assertTrue(shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.isEmpty())
        }
    }

    private fun installIfNeeded() {
        if (!ModuleStore(app.modulesRoot()).get("sample.module").isOk) installModule()
    }

    @Test fun moduleUpdatesStillNotifyOnceWhenManagerCheckFails() {
        installModule()
        val transport = Transport().apply { failManager = true }
        val checks = UpdateChecks(app, transport)
        assertTrue(checks.run(AtomicBoolean(false)))
        assertEquals(1, shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.size)
        assertTrue(checks.run(AtomicBoolean(false)))
        assertEquals(1, shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.size)
    }

    @Test fun cancellationAndDisabledChecksMakeNoRequests() {
        val transport = Transport()
        assertFalse(UpdateChecks(app, transport).run(AtomicBoolean(true)))
        assertTrue(transport.requests.isEmpty())
        app.settings().setBoolean(SettingsStore.KEY_AUTO_CHECK_UPDATES, false)
        app.settings().setBoolean(SettingsStore.KEY_NOTIFY_MODULE_UPDATES, false)
        // An enabled preference left by an older release must not trigger any requests or retries.
        app.settings().setBoolean(SettingsStore.KEY_NOTIFY_TIKTOK_UPDATES, true)
        val legacy = app.getSharedPreferences("original-tiktok", 0)
        legacy.edit().putString("observedVersion", "48.1.3").putString("selectedVersion", "48.0.4").commit()
        assertFalse(UpdateChecks(app, transport).run(AtomicBoolean(false)))
        assertTrue(transport.requests.isEmpty())
        assertTrue(app.settings().notifyTikTokUpdates())
        assertEquals("48.1.3", legacy.getString("observedVersion", null))
        assertEquals("48.0.4", legacy.getString("selectedVersion", null))
    }
}
