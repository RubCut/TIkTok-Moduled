package dev.moduled.manager.ui

import android.content.Intent
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.repo.UrlFetcher
import dev.moduled.manager.repo.HttpFetcher
import dev.moduled.manager.update.UpdateApkVerifier
import dev.moduled.manager.update.UpdateClient
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class UpdateUiState(
    val installedVersion: String = "",
    val checking: Boolean = false,
    val downloading: Boolean = false,
    val verifying: Boolean = false,
    val checked: Boolean = false,
    val release: UpdateClient.Release? = null,
    val downloaded: Boolean = false,
    val openUpdater: Boolean = false,
    val bytesDownloaded: Long = 0,
    val permissionRequired: Boolean = false,
    val error: String? = null,
) {
    val busy: Boolean get() = checking || downloading || verifying
}

/** Activity-scoped: checking/downloading and the update prompt survive navigation/rotation. */
class UpdateViewModel(private val fetcher: HttpFetcher = UrlFetcher()) : ViewModel() {
    private val mutableState = MutableStateFlow(UpdateUiState())
    val state = mutableState.asStateFlow()
    private val installIntents = Channel<Intent>(Channel.BUFFERED)
    val installs = installIntents.receiveAsFlow()
    private var app: TModulesApplication? = null
    private var installedCode = 0L
    private var apk: File? = null
    private var token = AtomicBoolean(false)

    fun attach(application: TModulesApplication, automaticChecks: Boolean = true) {
        if (app != null) return
        app = application
        val installed = application.packageManager.getPackageInfo(application.packageName, 0)
        installedCode = installed.longVersionCode
        mutableState.value = state.value.copy(installedVersion = installed.versionName.orEmpty())
        val lastCheck = preferences().getLong("lastSuccessfulCheck", 0)
        val elapsed = System.currentTimeMillis() - lastCheck
        if (automaticChecks && (elapsed < 0 || elapsed >= 6 * 60 * 60 * 1000L)) check(automatic = true)
    }

    private fun preferences() = requireNotNull(app).getSharedPreferences("manager-updates", 0)

    fun check(automatic: Boolean = false) {
        if (app == null || state.value.busy) return
        if (automatic && !requireNotNull(app).settings().autoCheckUpdates()) return
        mutableState.value = state.value.copy(checking = true, error = null)
        val operation = AtomicBoolean(false).also { token.set(true); token = it }
        viewModelScope.launch {
            try {
                val release = withContext(Dispatchers.IO) { UpdateClient(fetcher).check(installedCode, operation) }
                if (operation.get()) return@launch
                preferences().edit().putLong("lastSuccessfulCheck", System.currentTimeMillis()).apply()
                // A different release invalidates the previously verified download.
                if (release?.sha256 != state.value.release?.sha256) {
                    apk?.delete()
                    apk = null
                }
                mutableState.value = state.value.copy(
                    checking = false, checked = true, release = release,
                    downloaded = apk != null, openUpdater = automatic && release != null,
                    permissionRequired = false,
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (!operation.get()) mutableState.value = state.value.copy(
                    checking = false, error = if (automatic) null else error.message ?: "Update check failed",
                )
            }
        }
    }

    fun download() {
        val application = app ?: return
        val release = state.value.release ?: return
        if (state.value.busy) return
        mutableState.value = state.value.copy(downloading = true, bytesDownloaded = 0, error = null)
        val operation = AtomicBoolean(false).also { token.set(true); token = it }
        viewModelScope.launch {
            var downloaded: File? = null
            try {
                val verifiedDownload = withContext(Dispatchers.IO) {
                    UpdateClient(fetcher).download(
                        release, File(application.cacheDir, "updates"), operation,
                    ) { bytes ->
                        mutableState.update { current ->
                            if (operation.get() || operation !== token) current else current.copy(bytesDownloaded = bytes)
                        }
                    }.also { downloaded = it }
                }
                if (operation.get()) return@launch
                mutableState.value = state.value.copy(downloading = false, verifying = true)
                withContext(Dispatchers.IO) { UpdateApkVerifier.verify(application, verifiedDownload, release) }
                if (operation.get()) return@launch
                apk?.delete()
                apk = verifiedDownload
                mutableState.value = state.value.copy(downloading = false, verifying = false, downloaded = true)
                install()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (!operation.get()) mutableState.value = state.value.copy(downloading = false, verifying = false, error = error.message ?: "Update download failed")
            } finally {
                if (downloaded !== apk) downloaded?.delete()
            }
        }
    }

    fun install() {
        val application = app ?: return
        val file = apk ?: return
        val release = state.value.release ?: return
        if (state.value.busy) return
        if (!application.packageManager.canRequestPackageInstalls()) {
            mutableState.value = state.value.copy(permissionRequired = true)
            return
        }
        mutableState.value = state.value.copy(verifying = true, permissionRequired = false, error = null)
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { UpdateApkVerifier.verify(application, file, release) }
                val uri = FileProvider.getUriForFile(application, "${application.packageName}.fileprovider", file)
                installIntents.send(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                mutableState.value = state.value.copy(verifying = false)
            } catch (error: CancellationException) {
                throw error
            } catch (error: IOException) {
                file.delete()
                apk = null
                mutableState.value = state.value.copy(verifying = false, downloaded = false, error = error.message)
            } catch (error: RuntimeException) {
                mutableState.value = state.value.copy(verifying = false, error = error.message)
            }
        }
    }

    fun installFailed(message: String) {
        mutableState.value = state.value.copy(error = message)
    }

    fun dismissPermission() {
        mutableState.value = state.value.copy(permissionRequired = false)
    }

    fun acknowledgeAvailable() {
        mutableState.value = state.value.copy(openUpdater = false)
    }

    fun cancel() {
        if (state.value.verifying) return
        token.set(true)
        mutableState.value = state.value.copy(checking = false, permissionRequired = false, downloading = false, bytesDownloaded = 0)
    }

    override fun onCleared() {
        token.set(true)
        super.onCleared()
    }
}
