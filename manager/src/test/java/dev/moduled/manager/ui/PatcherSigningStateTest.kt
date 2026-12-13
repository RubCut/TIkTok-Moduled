package dev.moduled.manager.ui

import android.os.Looper
import dev.moduled.manager.TModulesApplication
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Cancelling a keystore import must never disable the signing key already in use. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = TModulesApplication::class)
class PatcherSigningStateTest {

    private fun modelAwaitingDefaultKey(): PatcherViewModel {
        val app = RuntimeEnvironment.getApplication() as TModulesApplication
        // AGP adds this permission to the merged manifest; Config.NONE does not.
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val model = PatcherViewModel(app)
        await { model.state.value.signing == SigningUiState.DEFAULT }
        return model
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Signing state did not settle")
    }

    @Test
    fun cancellingPasswordDialogRestoresTheDefaultKey() {
        val model = modelAwaitingDefaultKey()

        model.beginSigningImport()
        assertEquals(SigningUiState.LOADING, model.state.value.signing)

        model.cancelPasswordDialog()

        assertEquals(SigningUiState.DEFAULT, model.state.value.signing)
    }

    @Test
    fun cancellingAliasDialogRestoresTheDefaultKey() {
        val model = modelAwaitingDefaultKey()

        model.beginSigningImport()
        model.cancelAliasDialog()

        assertEquals(SigningUiState.DEFAULT, model.state.value.signing)
    }

    @Test
    fun cancellingThePickerKeepsTheDefaultKey() {
        val model = modelAwaitingDefaultKey()

        model.beginSigningImport()
        model.cancelSigningImport()

        assertEquals(SigningUiState.DEFAULT, model.state.value.signing)
    }
}
