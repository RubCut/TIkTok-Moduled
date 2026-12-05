package dev.moduled.manager.ui

import android.os.Looper
import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.repo.HttpFetcher
import dev.moduled.manager.storage.SettingsStore
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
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
class UpdateScreenStateTest {
    private class Transport : HttpFetcher {
        val calls = AtomicInteger()
        var gate: CountDownLatch? = null
        var failure = false
        var response = "[]"
        override fun fetch(url: String, maxBytes: Long, timeoutMs: Int, maxRedirects: Int, cancel: BooleanArray?): ByteArray {
            calls.incrementAndGet()
            gate?.let { check(it.await(5, TimeUnit.SECONDS)) }
            if (failure) throw IOException("offline")
            return response.toByteArray()
        }
        override fun fetchToFile(url: String, target: File, maxBytes: Long, timeoutMs: Int, maxRedirects: Int, cancel: BooleanArray?): Long =
            throw AssertionError("Checking must not download")
    }
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Update state did not settle")
    }

    @Test fun manualActivityCanCheckWhenAutomaticChecksAreDisabledAndRetryAnError() {
        val app = RuntimeEnvironment.getApplication() as TModulesApplication
        app.settings().setBoolean(SettingsStore.KEY_AUTO_CHECK_UPDATES, false)
        val transport = Transport().apply { failure = true }
        val model = UpdateViewModel(transport)
        model.attach(app, automaticChecks = false)
        assertEquals(0, transport.calls.get())
        model.check()
        await { !model.state.value.busy && model.state.value.error != null }
        assertEquals("offline", model.state.value.error)
        transport.failure = false
        model.check()
        await { model.state.value.checked && !model.state.value.busy }
        assertNull(model.state.value.error)
        assertNull(model.state.value.release)
        assertFalse(model.state.value.openUpdater)
    }

    @Test fun cancelClearsBusyStateAndLateResponseCannotOverwriteIt() {
        val transport = Transport().apply { gate = CountDownLatch(1) }
        val model = UpdateViewModel(transport)
        model.attach(RuntimeEnvironment.getApplication() as TModulesApplication, automaticChecks = false)
        try {
            model.check()
            await { transport.calls.get() == 1 }
            model.check()
            assertEquals(1, transport.calls.get())
            model.cancel()
            assertFalse(model.state.value.busy)
        } finally { transport.gate!!.countDown() }
        transport.gate = null
        model.check()
        await { transport.calls.get() == 2 && model.state.value.checked && !model.state.value.busy }
        assertNull(model.state.value.error)
    }

    @Test fun cancellingDownloadIgnoresLateProgressDeletesTheFileAndAllowsRetry() {
        val gate = CountDownLatch(1)
        val transfers = AtomicInteger()
        val targets = java.util.concurrent.CopyOnWriteArrayList<File>()
        val transport = object : HttpFetcher {
            override fun fetch(url: String, maxBytes: Long, timeoutMs: Int, maxRedirects: Int, cancel: BooleanArray?) =
                """[{"draft":false,"prerelease":false,"tag_name":"v999","assets":[{"name":"tmoduled-manager-999.apk","state":"uploaded","size":3,"digest":"sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad","browser_download_url":"https://github.com/RubCut/TIkTok-Moduled/releases/download/v999/tmoduled-manager-999.apk"}]}]""".toByteArray()

            override fun fetchToFile(url: String, target: File, maxBytes: Long, timeoutMs: Int, maxRedirects: Int, cancel: BooleanArray?): Long =
                throw AssertionError("Expected progress-aware download")

            override fun fetchToFile(url: String, target: File, maxBytes: Long, timeoutMs: Int, maxRedirects: Int,
                                     cancel: AtomicBoolean, progress: HttpFetcher.ProgressListener?): Long {
                targets += target
                target.writeText("a")
                progress?.onProgress(1)
                if (transfers.incrementAndGet() == 1) check(gate.await(5, TimeUnit.SECONDS))
                target.writeText("abc")
                progress?.onProgress(3)
                return 3
            }
        }
        val model = UpdateViewModel(transport)
        model.attach(RuntimeEnvironment.getApplication() as TModulesApplication, automaticChecks = false)
        model.check()
        await { model.state.value.checked && !model.state.value.busy }
        try {
            model.download()
            await { transfers.get() == 1 && model.state.value.bytesDownloaded == 1L }
            model.cancel()
            assertFalse(model.state.value.busy)
            assertEquals(0L, model.state.value.bytesDownloaded)
        } finally { gate.countDown() }
        await { targets.size == 1 && !targets[0].exists() }
        assertEquals(0L, model.state.value.bytesDownloaded)
        assertNull(model.state.value.error)
        model.download()
        await { transfers.get() == 2 && !model.state.value.busy && model.state.value.error != null }
        await { targets.all { !it.exists() } }
        assertFalse(model.state.value.downloaded)
    }
}
