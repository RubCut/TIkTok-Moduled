package dev.moduled.manager.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.luminance
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.moduled.manager.R
import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.storage.SettingsStore
import dev.moduled.ui.ThemeMode

/** A separate native destination; its ViewModel keeps transfers through rotation. */
class UpdateActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        applyManagerWindowTheme()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as TModulesApplication
        val mode = ThemeMode.fromStorage(app.settings().getString(SettingsStore.KEY_THEME, ThemeMode.SYSTEM.name))
        setContent {
            val model: UpdateViewModel = viewModel()
            val state by model.state.collectAsState()
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            val installer = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
            val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
                model.dismissPermission()
                if (packageManager.canRequestPackageInstalls()) model.install()
            }
            LaunchedEffect(model) {
                model.attach(app, automaticChecks = false)
                if (!model.state.value.checked && !model.state.value.busy) model.check()
            }
            LaunchedEffect(model, lifecycle) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    model.installs.collect { intent ->
                        try { installer.launch(intent) }
                        catch (_: ActivityNotFoundException) { model.installFailed(getString(R.string.update_no_installer)) }
                        catch (_: SecurityException) { model.installFailed(getString(R.string.update_no_installer)) }
                    }
                }
            }
            BackHandler(enabled = state.verifying) { }
            ModuledTheme(mode) {
                val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
                }
                ModuledExpressiveTheme {
                    UpdateScreen(
                        state = state,
                        onBack = { if (!state.verifying) { model.cancel(); finish() } },
                        onCheck = { model.check() },
                        onDownload = model::download,
                        onInstall = model::install,
                        onCancel = model::cancel,
                        onPermission = {
                            try {
                                permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                            } catch (_: ActivityNotFoundException) {
                                model.installFailed(getString(R.string.update_no_installer))
                            } catch (_: SecurityException) {
                                model.installFailed(getString(R.string.update_no_installer))
                            }
                        },
                    )
                }
            }
        }
    }
}
