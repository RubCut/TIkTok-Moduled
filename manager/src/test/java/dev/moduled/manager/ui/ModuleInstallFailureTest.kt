package dev.moduled.manager.ui

import android.net.Uri
import android.os.Looper
import dev.moduled.manager.TModulesApplication
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A broken/revoked document grant must become a normal install error, not a process crash. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = TModulesApplication::class)
class ModuleInstallFailureTest {

    private fun await(condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return true
            Thread.sleep(10)
        }
        return false
    }

    @Test
    fun revokedContentGrantIsReportedInsteadOfCrashing() {
        val app = RuntimeEnvironment.getApplication() as TModulesApplication
        val model = ModulesViewModel()
        model.attach(app)

        val resolver = app.contentResolver
        val uri = Uri.parse("content://revoked/module.zip")
        shadowOf(resolver).registerInputStreamSupplier(uri) {
            throw SecurityException("permission revoked")
        }

        model.installUri(resolver, uri)

        assertTrue("state=${model.state.value}",
            await { !model.state.value.busy && model.state.value.error != null })
        assertTrue(model.state.value.error.orEmpty().startsWith("INSTALL_READ_FAILED"))
        assertNull(model.state.value.installPrompt)
    }
}
