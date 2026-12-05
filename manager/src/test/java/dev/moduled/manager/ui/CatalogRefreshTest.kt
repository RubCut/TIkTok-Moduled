package dev.moduled.manager.ui

import android.os.Looper
import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.repo.HttpFetcher
import dev.moduled.manager.repo.OfficialRepository
import dev.moduled.manager.storage.RepositoryStore
import dev.moduled.manager.storage.SettingsStore
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = TModulesApplication::class)
class CatalogRefreshTest {
    private class Transport : HttpFetcher {
        val calls = AtomicInteger()
        @Volatile var offline = false
        var gate: CountDownLatch? = null
        var requestedUrl = ""
        var data = """{"schemaVersion":1,"name":"Test","modules":[{"id":"dev.test.catalog","name":"Fresh module","description":"From network","manifestUrl":"https://example.com/module.json"}]}"""
        override fun fetch(url: String, maxBytes: Long, timeoutMs: Int, maxRedirects: Int, cancel: BooleanArray?): ByteArray {
            calls.incrementAndGet()
            requestedUrl = url
            gate?.let { check(it.await(5, TimeUnit.SECONDS)) }
            if (offline) throw IOException("offline")
            return data.toByteArray()
        }
        override fun fetchToFile(url: String, target: File, maxBytes: Long, timeoutMs: Int, maxRedirects: Int, cancel: BooleanArray?): Long =
            throw AssertionError("Refreshing must not download or install modules")
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Catalog refresh did not complete")
    }

    @Test fun refreshesOnEachEntryAndKeepsVerifiedCacheWhenOffline() {
        val app = RuntimeEnvironment.getApplication() as TModulesApplication
        val transport = Transport()
        val model = CatalogViewModel(transport)
        model.attach(app)
        await { transport.calls.get() == 1 && model.state.value.items.size == 1 && !model.state.value.busy }
        assertEquals("Fresh module", model.state.value.items.single().name)
        assertNull(model.state.value.notice)
        transport.offline = true
        model.attach(app)
        await { transport.calls.get() == 2 && !model.state.value.busy }
        assertEquals("dev.test.catalog", model.state.value.items.single().id)
        assertFalse(model.state.value.refreshing)
        assertTrue(model.state.value.notice.orEmpty().contains("cache"))
    }

    @Test fun repeatedRefreshDoesNotStartParallelRequestsAndSpinnerFinishes() {
        val transport = Transport()
        val gate = CountDownLatch(1)
        transport.gate = gate
        val model = CatalogViewModel(transport)
        model.attach(RuntimeEnvironment.getApplication() as TModulesApplication)
        try {
            await { transport.calls.get() == 1 }
            assertTrue(model.state.value.refreshing)
            model.refreshSources()
            assertEquals(1, transport.calls.get())
        } finally {
            gate.countDown()
        }
        await { !model.state.value.busy && model.state.value.items.size == 1 }
        assertFalse(model.state.value.refreshing)
        model.refreshSources()
        await { transport.calls.get() == 2 && !model.state.value.busy }
    }

    @Test fun enteringCatalogRespectsDisabledSources() {
        val app = RuntimeEnvironment.getApplication() as TModulesApplication
        assertTrue(RepositoryStore(app.repositoryRoot()).setEnabled(OfficialRepository.CATALOG_URL, false).isOk)
        val transport = Transport()
        val model = CatalogViewModel(transport)
        model.attach(app)
        await { model.state.value.sources.size == 1 && !model.state.value.sources.single().enabled && !model.state.value.busy }
        assertEquals(0, transport.calls.get())
        assertFalse(model.state.value.refreshing)
    }

    @Test fun disablingAutomaticRefreshStillAllowsManualRefreshAndKeepsCachedItems() {
        val app = RuntimeEnvironment.getApplication() as TModulesApplication
        app.settings().setBoolean(SettingsStore.KEY_AUTO_REFRESH_CATALOG, false)
        val transport = Transport()
        val model = CatalogViewModel(transport)
        model.attach(app)
        await { model.state.value.sources.size == 1 && !model.state.value.busy }
        assertEquals(0, transport.calls.get())
        model.refreshSources()
        await { transport.calls.get() == 1 && model.state.value.items.size == 1 && !model.state.value.busy }
        model.attach(app)
        await { model.state.value.sources.size == 1 && !model.state.value.busy }
        assertEquals(1, transport.calls.get())
        assertEquals("Fresh module", model.state.value.items.single().name)
    }

    @Test fun richMetadataSurvivesOfflineEntryAndSortPersistsIndependently() {
        val app = RuntimeEnvironment.getApplication() as TModulesApplication
        val transport = Transport()
        transport.data = transport.data.replace("\"description\":\"From network\"", """"description":"From network","summary":"Short summary","type":"Интерфейс","author":{"name":"Ada"},"tags":["badges"],"status":"listed","updatedAt":"2026-12-04T12:00:00Z"""")
        val model = CatalogViewModel(transport)
        model.attach(app)
        await { model.state.value.items.size == 1 && !model.state.value.busy }
        assertEquals(OfficialRepository.PRESENTATION_URL, transport.requestedUrl)
        assertEquals("Short summary", model.state.value.items.single().summary)
        model.setSort(CatalogSort.NAME_DESC)
        model.setFilters(CatalogFilters(category = "interface", author = "Ada", status = "listed"))
        model.setQuery("badges")
        assertEquals(1, model.state.value.items.size)
        model.clearFilters()
        assertEquals(CatalogSort.NAME_DESC, model.state.value.sort)
        transport.offline = true
        val reopened = CatalogViewModel(transport)
        reopened.attach(app)
        await { reopened.state.value.items.size == 1 && !reopened.state.value.busy }
        assertEquals("Ada", reopened.state.value.items.single().authorName)
        assertEquals("interface", reopened.state.value.items.single().category)
        assertEquals(CatalogSort.NAME_DESC, reopened.state.value.sort)
    }

    @Test fun finishingRefreshCannotRestoreADeletedSource() {
        val app = RuntimeEnvironment.getApplication() as TModulesApplication
        val transport = Transport().apply { gate = CountDownLatch(1) }
        val model = CatalogViewModel(transport)
        model.attach(app)
        try {
            await { transport.calls.get() == 1 }
            assertTrue(RepositoryStore(app.repositoryRoot()).removeSource(OfficialRepository.CATALOG_URL).isOk)
        } finally { transport.gate!!.countDown() }
        await { !model.state.value.busy && model.state.value.sources.isEmpty() }
        assertTrue(model.state.value.items.isEmpty())
        assertTrue(RepositoryStore(app.repositoryRoot()).sources().isEmpty())
    }
}
