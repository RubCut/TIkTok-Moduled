package dev.moduled.manager.ui

import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import dev.moduled.core.Limits
import dev.moduled.manager.AppExecutors
import dev.moduled.manager.TModulesApplication
import dev.moduled.manager.apkmirror.ApkMirrorClient
import dev.moduled.manager.apkmirror.OriginalApkVerifier
import dev.moduled.manager.notifications.PatcherTaskService
import dev.moduled.patcher.AbiSupport
import dev.moduled.patcher.ApkAnalysis
import dev.moduled.patcher.ApkAnalyzer
import dev.moduled.patcher.ApkSet
import dev.moduled.patcher.CompatibilityProfile
import dev.moduled.patcher.PatchOutcome
import dev.moduled.patcher.PatcherEngine
import dev.moduled.patcher.RuntimePayload
import dev.moduled.patcher.SigningKeys
import dev.moduled.patcher.SigningProfile
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Arrays
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** State holder for the embedded patcher tab. It never retains an Activity. */
class PatcherViewModel(application: Application) : AndroidViewModel(application) {

    private companion object {
        const val MAX_LOG_LINES = 4000
        const val REQUEST_INSTALL_RESULT = "dev.moduled.manager.action.INSTALL_RESULT"
    }

    private val app = application.applicationContext as TModulesApplication
    private val executors = AppExecutors.get()
    private val log = PatcherDiagnostics.BoundedLog(MAX_LOG_LINES, 512 * 1024)
    private val _state = MutableStateFlow(PatcherUiState())
    private val eventChannel = Channel<PatcherEffect>(Channel.BUFFERED)
    private val installReceiver: BroadcastReceiver
    private var selectedApk: File? = null
    private var selectedSet: ApkSet? = null
    private var selectedSource: File? = null
    private var payloadDex: File? = null
    private var payloadNativeRoot: File? = null
    private var signingKey: SigningKeys.Loaded? = null
    private var signingGeneration = 0
    private var apkGeneration = 0
    private var patchGeneration = 0
    private var cleared = false
    private var lastStage = ""
    private var allFilesHintShown = false
    private var importedKeystore: File? = null
    private var pendingStorePassword: CharArray? = null
    private var pendingKeyPassword: CharArray? = null
    private var pendingAliases: List<String> = emptyList()
    private var downloadToken = AtomicBoolean(false)
    private var foregroundTask: String? = null
    private var pendingApkExport: PatchOutcome? = null
    private val sessionStartedAt = System.currentTimeMillis()

    val state: StateFlow<PatcherUiState> = _state.asStateFlow()
    val effects: Flow<PatcherEffect> = eventChannel.receiveAsFlow()

    init {
        installReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                onInstallResult(intent)
            }
        }
        ContextCompat.registerReceiver(
            app, installReceiver, IntentFilter(REQUEST_INSTALL_RESULT),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        initializeDefaultSigningKey()
        preparePayload()
        restorePreviousApk()
    }

    fun pickApkRequested() {
        // The Activity Result launcher is owned by the Compose host. This method
        // is intentionally only a hook for future analytics/state restoration.
    }

    fun beginSigningImport() {
        signingGeneration++
        signingKey = null
        update { it.copy(signing = SigningUiState.LOADING, aliasCount = 0) }
    }

    fun cancelSigningImport() {
        if (signingKey == null) initializeDefaultSigningKey()
    }

    fun keystorePickerUnavailable(detail: String?) {
        cancelSigningImport()
        fail("KEYSTORE_PICKER", detail)
    }

    fun installerUnavailable() {
        failProgress(app.getString(dev.moduled.manager.R.string.patcher_installer_missing))
        emit(PatcherEffect.Toast(app.getString(
            dev.moduled.manager.R.string.patcher_installer_missing)))
    }

    fun setLogExpanded(expanded: Boolean) {
        update { it.copy(logExpanded = expanded) }
    }

    fun selectApk(uri: Uri) {
        if (state.value.busy) return
        clearSelectedInput()
        val generation = ++apkGeneration
        patchGeneration++
        lastStage = ""
        log.clear()
        update {
            it.copy(
                analysis = null,
                splitCount = 0,
                outcome = null,
                restoredApk = false,
                error = null,
                errorDetailsExpanded = false,
                busy = true,
                progress = PatcherProgress.indeterminate(app.getString(
                    dev.moduled.manager.R.string.patcher_progress_started)),
                log = emptyList()
            )
        }
        appendLog("Copying the selected APK…")
        executors.background {
            val work = File(app.storageRoot(), "patcher-input")
            if (!work.isDirectory && !work.mkdirs()) {
                onMainIfCurrent({ generation == apkGeneration }) {
                    fail("WORKSPACE", "Working directory unavailable")
                }
                return@background
            }
            var partial: File? = null
            var copy: File? = null
            try {
                partial = File.createTempFile("input-", ".apk.part", work)
                val partialName = partial.name
                copy = File(work, partialName.removeSuffix(".part"))
                copyUri(uri, partial, Limits.MAX_APK_SET_FILE_BYTES)
                if (!partial.renameTo(copy)) {
                    throw IOException("Could not finish copying the APK to internal storage")
                }
            } catch (error: IOException) {
                partial?.delete()
                copy?.delete()
                onMainIfCurrent({ generation == apkGeneration }) {
                    fail("READ_APK", "Could not read the file: ${error.message}")
                }
                return@background
            }
            onMainIfCurrent({ generation == apkGeneration }) {
                appendLog("File copied to internal storage")
                setProgressIndeterminate(app.getString(dev.moduled.manager.R.string.patcher_stage_analyzing))
            }
            val inputCopy = copy ?: return@background
            val analyzed = ApkSet.open(inputCopy, work)
            val copiedApk = inputCopy
            executors.main {
                if (cleared || generation != apkGeneration) {
                    if (analyzed.isOk()) analyzed.value().close()
                    copiedApk.delete()
                    return@main
                }
                if (!analyzed.isOk()) {
                    copiedApk.delete()
                    fail(analyzed.errorCode(), analyzed.errorMessage())
                    return@main
                }
                val input = analyzed.value()
                selectedSet = input
                selectedSource = copiedApk
                selectedApk = input.base.file
                val value = input.base
                update {
                    it.copy(
                        busy = false,
                        analysis = value,
                        splitCount = input.members.size - 1,
                        outcome = null,
                        error = null,
                        progress = PatcherProgress.complete(app.getString(dev.moduled.manager.R.string.patcher_analysis_title))
                    )
                }
                appendLog("APK read: ${value.packageId} ${value.versionName}")
                if (input.isBundle) appendLog("Bundle: base + ${input.members.size - 1} splits; ABIs: ${input.abis}")
                rememberOriginalVersion(value)
                appendLog("ABI entries: ${value.abis.size}, .so: ${value.nativeLibraries.size}, DEX: ${value.dexEntries.size}")
            }
        }
    }

    fun downloadLatestApk() {
        if (state.value.busy) return
        val generation = ++apkGeneration
        val operation = AtomicBoolean(false).also { downloadToken.set(true); downloadToken = it }
        patchGeneration++
        lastStage = ""
        clearSelectedInput()
        log.clear()
        update { it.copy(busy = true, downloadingApk = true, analysis = null, splitCount = 0, outcome = null,
            restoredApk = false,
            error = null, errorDetailsExpanded = false, log = emptyList(),
            progress = PatcherProgress.indeterminate(app.getString(dev.moduled.manager.R.string.patcher_mirror_resolving))) }
        startForegroundTask(app.getString(dev.moduled.manager.R.string.patcher_mirror_downloading), ::cancelApkDownload) {
            executors.background {
                var downloaded: File? = null
                var prepared: ApkSet? = null
                try {
                    val mirror = ApkMirrorClient()
                    val apk = mirror.resolve(Build.SUPPORTED_ABIS.toList(), Build.VERSION.SDK_INT, operation)
                    onMainIfCurrent({ generation == apkGeneration && !operation.get() }) {
                        appendLog("APKMirror: TikTok ${apk.variant.version} · ${apk.variant.abis.joinToString()}")
                        setProgressIndeterminate(app.getString(dev.moduled.manager.R.string.patcher_mirror_downloading))
                    }
                    downloaded = mirror.download(apk, File(app.storageRoot(), "patcher-input"), operation) { bytes ->
                        onMainIfCurrent({ generation == apkGeneration && !operation.get() }) {
                            val stage = app.getString(dev.moduled.manager.R.string.patcher_mirror_bytes,
                                dev.moduled.ui.Formatters.humanSize(bytes), dev.moduled.ui.Formatters.humanSize(apk.size))
                            updateProgress((bytes * 100 / apk.size).coerceAtMost(100).toInt(), stage)
                        }
                    }
                    onMainIfCurrent({ generation == apkGeneration && !operation.get() }) {
                        setProgressIndeterminate(app.getString(dev.moduled.manager.R.string.patcher_mirror_verifying))
                    }
                    val result = ApkSet.open(downloaded, File(app.storageRoot(), "patcher-input"))
                    if (!result.isOk) throw IOException("${result.errorCode()}: ${result.errorMessage()}")
                    val input = result.value().also { prepared = it }
                    val analysis = input.base
                    if (apk.variant.bundle) OriginalApkVerifier.verifyBundle(input, apk)
                    else OriginalApkVerifier.verify(downloaded, apk, analysis, Build.VERSION.SDK_INT)
                    if (operation.get()) throw IOException("Download cancelled")
                    val ready = downloaded
                    downloaded = null
                    prepared = null
                    executors.main {
                        if (cleared || generation != apkGeneration || operation.get()) { input.close(); ready?.delete(); return@main }
                        selectedSource = ready
                        selectedSet = input
                        selectedApk = analysis.file
                        rememberOriginalVersion(analysis)
                        update { it.copy(busy = false, downloadingApk = false, analysis = analysis,
                            splitCount = input.members.size - 1, error = null,
                            progress = PatcherProgress.complete(app.getString(dev.moduled.manager.R.string.patcher_mirror_ready))) }
                        appendLog("Verified original APK: ${analysis.packageId} ${analysis.versionName}; SHA-256 and TikTok signer match")
                        finishForegroundTask(app.getString(dev.moduled.manager.R.string.patcher_mirror_ready))
                    }
                } catch (error: Exception) {
                    prepared?.close()
                    downloaded?.delete()
                    onMainIfCurrent({ generation == apkGeneration && !operation.get() }) {
                        fail("MIRROR_DOWNLOAD", error.message)
                    }
                }
            }
        }
    }

    fun cancelApkDownload() {
        if (!state.value.downloadingApk) return
        downloadToken.set(true)
        apkGeneration++
        update { it.copy(busy = false, downloadingApk = false,
            progress = PatcherProgress(), error = null) }
        appendLog(app.getString(dev.moduled.manager.R.string.patcher_mirror_cancelled))
        finishForegroundTask(app.getString(dev.moduled.manager.R.string.patcher_mirror_cancelled), notify = false)
    }

    private fun rememberOriginalVersion(analysis: ApkAnalysis) {
        if (analysis.packageId == ApkMirrorClient.PACKAGE) app.getSharedPreferences("original-tiktok", 0)
            .edit().putString("selectedVersion", analysis.versionName).apply()
    }

    private fun clearSelectedInput() {
        selectedSet?.close()
        selectedSet = null
        selectedSource?.delete()
        selectedSource = null
        selectedApk?.delete()
        selectedApk = null
    }

    fun startPatch() {
        if (state.value.busy) return
        val currentAnalysis = state.value.analysis ?: return
        val apk = selectedApk ?: return
        val input = selectedSet
        val key = signingKey
        if (key == null) {
            fail("SIGNING", app.getString(dev.moduled.manager.R.string.patcher_signing_missing))
            return
        }
        if (payloadDex == null) {
            fail("PAYLOAD", app.getString(dev.moduled.manager.R.string.patcher_payload_missing))
            return
        }
        maybeOfferAllFilesAccess()
        val generation = ++patchGeneration
        setBusy(true)
        log.clear()
        lastStage = ""
        update { it.copy(log = emptyList(), error = null) }
        setProgressIndeterminate(app.getString(dev.moduled.manager.R.string.patcher_stage_preparing))
        appendLog("Starting patch: ${currentAnalysis.packageId} ${currentAnalysis.versionName}")
        val interrupted = AtomicBoolean(false)
        var started = false
        startForegroundTask(app.getString(dev.moduled.manager.R.string.notification_patching_title), interrupted = {
            interrupted.set(true)
            if (started) setProgressIndeterminate(app.getString(dev.moduled.manager.R.string.patcher_task_stopping))
            else fail("BACKGROUND_TASK", null)
        }) {
          started = true
          executors.background {
           try {
             if (interrupted.get()) throw IOException("Patch interrupted")
            val engine = PatcherEngine(
                payload(), File(app.storageRoot(), "patcher-work")
            )
            val planned = if (input != null) input.plan(
                engine, profileFor(currentAnalysis), selectedAbis(currentAnalysis), null, key.fingerprint
            ) else engine.plan(
                apk, profileFor(currentAnalysis), selectedAbis(currentAnalysis),
                null, key.fingerprint, null
            )
            if (!planned.isOk()) {
                onMainIfCurrent({ generation == patchGeneration }) {
                    setBusy(false)
                    fail(planned.errorCode(), planned.errorMessage())
                }
                return@background
            }
             val plan = planned.value()
             if (interrupted.get()) throw IOException("Patch interrupted")
            onMainIfCurrent({ generation == patchGeneration }) {
                appendLog("Plan: ${if (plan.canProceed()) "ready to patch" else "blocked"}")
            }
            if (!plan.canProceed()) {
                onMainIfCurrent({ generation == patchGeneration }) {
                    setBusy(false)
                    fail("PLAN", plan.blockers.joinToString("\n"))
                }
                return@background
            }
            val publicDir = publicOutputDir()
            onMainIfCurrent({ generation == patchGeneration }) {
                appendLog("Output directory: $publicDir")
            }
            val version = currentAnalysis.versionName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(120)
            val extension = if (input?.isBundle == true) "apks" else "apk"
            val outputName = "${currentAnalysis.packageId}-tmoduled-v$version.$extension"
            val listener = PatcherEngine.ProgressListener { percent, stage ->
                 if (interrupted.get()) throw IOException("Patch interrupted")
                 onMainIfCurrent({ generation == patchGeneration && !interrupted.get() }) {
                     updateProgress(percent, localizedPatchStage(stage))
                 }
             }
            val patched = if (input != null) input.patch(engine, plan, key, outputName, publicDir, listener)
                else engine.patch(plan, apk, key, outputName, publicDir, listener)
             if (interrupted.get()) throw IOException("Patch interrupted")
             onMainIfCurrent({ generation == patchGeneration }) {
                 setBusy(false)
                 if (interrupted.get()) {
                     fail("BACKGROUND_TASK", null)
                     return@onMainIfCurrent
                 }
                if (!patched.isOk()) {
                    fail(patched.errorCode(), patched.errorMessage())
                    return@onMainIfCurrent
                }
                val outcome = patched.value()
                saveLastPatchReport(outcome)
                if (!outcome.succeeded()) {
                    fail("VERIFY", outcome.blockers.joinToString("\n"))
                    return@onMainIfCurrent
                }
                updateProgress(100, app.getString(dev.moduled.manager.R.string.patcher_stage_done))
                update { it.copy(progress = it.progress.copy(active = false), outcome = outcome,
                    restoredApk = false, error = null) }
                appendLog("Patched APK: ${outcome.output}")
                appendLog("SHA-256: ${outcome.sha256}")
                outcome.checks.forEach { appendLog("Check: $it") }
                emit(PatcherEffect.Toast(app.getString(dev.moduled.manager.R.string.patcher_ready_to_install)))
                finishForegroundTask(app.getString(dev.moduled.manager.R.string.patcher_ready_to_install))
            }
           } catch (error: Exception) {
               onMainIfCurrent({ generation == patchGeneration }) {
                   fail(if (interrupted.get()) "BACKGROUND_TASK" else "PATCH_FAILED", error.message)
               }
           }
          }
        }
    }

    fun submitKeystorePasswords(storePassword: String, keyPassword: String) {
        val keystore = importedKeystore ?: return
        val store = storePassword.toCharArray()
        val key = if (keyPassword.isEmpty()) store.copyOf() else keyPassword.toCharArray()
        update { it.copy(passwordDialog = false) }
        clearPendingPasswords()
        val generation = signingGeneration
        executors.background {
            val aliases = SigningKeys.aliases(keystore, store)
            onMainIfCurrent({ generation == signingGeneration }) {
                if (!aliases.isOk()) {
                    Arrays.fill(store, '\u0000')
                    Arrays.fill(key, '\u0000')
                    fail(aliases.errorCode(), aliases.errorMessage())
                    return@onMainIfCurrent
                }
                pendingStorePassword = store
                pendingKeyPassword = key
                pendingAliases = aliases.value()
                if (pendingAliases.size == 1) {
                    loadImportedKey(keystore, pendingAliases[0], generation)
                } else {
                    update { it.copy(aliasCount = pendingAliases.size) }
                }
            }
        }
    }

    fun cancelPasswordDialog() {
        update { it.copy(passwordDialog = false) }
        clearPendingPasswords()
    }

    fun chooseAlias(index: Int) {
        if (index !in pendingAliases.indices) return
        val keystore = importedKeystore ?: return
        loadImportedKey(keystore, pendingAliases[index], signingGeneration)
    }

    fun cancelAliasDialog() {
        update { it.copy(aliasCount = 0) }
        clearPendingPasswords()
    }

    fun installApk() {
        if (state.value.busy) return
        val output = state.value.outcome?.output
        if (output == null || !output.isFile) {
            emit(PatcherEffect.Toast(app.getString(dev.moduled.manager.R.string.patcher_installer_missing)))
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            && !app.packageManager.canRequestPackageInstalls()
        ) {
            update { it.copy(unknownSourcesHint = true) }
            return
        }
        installThroughSession(output)
    }

    fun requestApkExport() {
        if (state.value.busy) return
        val outcome = state.value.outcome
        val apk = outcome?.output
        if (apk == null || !apk.isFile) {
            apkExportUnavailable()
            return
        }
        pendingApkExport = outcome
        emit(PatcherEffect.SaveApk(apk.name))
    }

    fun saveApk(uri: Uri?) {
        val outcome = pendingApkExport ?: return
        pendingApkExport = null
        if (uri == null || state.value.busy) return
        val saving = app.getString(dev.moduled.manager.R.string.patcher_export_saving)
        update { it.copy(busy = true, progress = PatcherProgress.indeterminate(saving)) }
        executors.background {
            try {
                app.contentResolver.openOutputStream(uri, "w").use { output ->
                    if (output == null) throw IOException("Could not open the destination for writing")
                    PatchedApkExport.copy(outcome.output, outcome.sizeBytes, outcome.sha256, output)
                }
                onMain {
                    val saved = app.getString(dev.moduled.manager.R.string.patcher_export_saved)
                    update { it.copy(busy = false, progress = PatcherProgress.complete(saved)) }
                    appendLog(saved)
                    emit(PatcherEffect.Toast(saved))
                }
            } catch (error: Exception) {
                // The CreateDocument destination is a new export; retain the original patch result.
                runCatching { android.provider.DocumentsContract.deleteDocument(app.contentResolver, uri) }
                onMain {
                    val message = app.getString(dev.moduled.manager.R.string.patcher_export_failed,
                        error.message ?: error.javaClass.simpleName)
                    update { it.copy(busy = false, progress = it.progress.failed(message)) }
                    appendLog(message)
                    emit(PatcherEffect.Toast(message))
                }
            }
        }
    }

    fun shareApk() {
        if (state.value.busy) return
        val apk = state.value.outcome?.output
        if (apk == null || !apk.isFile) {
            apkExportUnavailable()
            return
        }
        try {
            val uri = androidx.core.content.FileProvider.getUriForFile(app,
                "${app.packageName}.fileprovider", apk)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = PatchedApkExport.mimeType(apk)
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = android.content.ClipData.newRawUri(apk.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            emit(PatcherEffect.ShareApk(Intent.createChooser(send,
                app.getString(dev.moduled.manager.R.string.patcher_share_apk))))
        } catch (_: IllegalArgumentException) {
            apkExportUnavailable()
        } catch (_: SecurityException) {
            apkExportUnavailable()
        }
    }

    fun apkExportUnavailable() {
        pendingApkExport = null
        val message = app.getString(dev.moduled.manager.R.string.patcher_export_unavailable)
        appendLog(message)
        emit(PatcherEffect.Toast(message))
    }

    fun dismissUnknownSources() {
        update { it.copy(unknownSourcesHint = false) }
    }

    fun openUnknownSources() {
        update { it.copy(unknownSourcesHint = false) }
        emit(
            PatcherEffect.OpenSettings(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${app.packageName}")), null,
                dev.moduled.manager.R.string.patcher_installer_missing
            )
        )
    }

    fun dismissAllFilesHint() {
        update { it.copy(allFilesHint = false) }
    }

    fun openAllFilesSettings() {
        update { it.copy(allFilesHint = false) }
        emit(
            PatcherEffect.OpenSettings(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${app.packageName}")),
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
                dev.moduled.manager.R.string.patcher_all_files_hint_settings_missing
            )
        )
    }

    fun dismissInstallError() {
        update { it.copy(installError = null) }
    }

    fun setErrorDetailsExpanded(expanded: Boolean) {
        update { it.copy(errorDetailsExpanded = expanded) }
    }

    fun clearError() {
        update { it.copy(error = null) }
    }

    override fun onCleared() {
        downloadToken.set(true)
        finishForegroundTask(app.getString(dev.moduled.manager.R.string.patcher_task_interrupted))
        cleared = true
        signingGeneration++
        apkGeneration++
        patchGeneration++
        clearSelectedInput()
        clearPendingPasswords()
        try {
            app.unregisterReceiver(installReceiver)
        } catch (_: IllegalArgumentException) {
            // Already unregistered.
        }
        eventChannel.close()
        super.onCleared()
    }

    private fun preparePayload() {
        executors.background {
            // A process killed mid-download cannot run finally; discard its private input files on the next session.
            File(app.storageRoot(), "patcher-input").listFiles()?.filter {
                it.isFile && it.lastModified() < sessionStartedAt &&
                    (it.name.startsWith("input-") || it.name.startsWith("tiktok-"))
            }?.forEach { it.delete() }
            File(app.storageRoot(), "patcher-input").listFiles()?.filter {
                it.isDirectory && it.name.startsWith("apkset-") && it.lastModified() < sessionStartedAt
            }?.forEach { it.deleteRecursively() }
            val dir = File(app.storageRoot(), "payload")
            val dex = File(dir, "runtime-classes.dex")
            val ok = copyAsset("tmoduled/runtime-classes.dex", dex)
            val nativeRoot = File(dir, "native")
            copyAsset("tmoduled/native/arm64-v8a/libtmoduled-hook.so",
                File(nativeRoot, "arm64-v8a/libtmoduled-hook.so"))
            copyAsset("tmoduled/native/armeabi-v7a/libtmoduled-hook.so",
                File(nativeRoot, "armeabi-v7a/libtmoduled-hook.so"))
            onMain {
                if (ok) {
                    payloadDex = dex
                    payloadNativeRoot = nativeRoot
                    update { it.copy(payloadReady = true, payloadChecked = true) }
                } else {
                    update { it.copy(payloadReady = false, payloadChecked = true) }
                    fail("PAYLOAD", app.getString(dev.moduled.manager.R.string.patcher_payload_missing))
                }
            }
        }
    }

    private fun initializeDefaultSigningKey() {
        val generation = signingGeneration
        executors.background {
            val result = SigningKeys.loadOrCreate(
                File(app.storageRoot(), "keys"), SigningKeys.DEFAULT_ALIAS,
                SigningProfile.Kind.DEVELOPMENT_SELF_SIGNED
            )
            onMainIfCurrent({ generation == signingGeneration }) {
                if (!result.isOk()) {
                    update { it.copy(signing = SigningUiState.UNAVAILABLE) }
                    fail(result.errorCode(), result.errorMessage())
                    return@onMainIfCurrent
                }
                if (signingKey == null) {
                    signingKey = result.value()
                    update { it.copy(signing = SigningUiState.DEFAULT) }
                }
            }
        }
    }

    fun importSigningKeystore(uri: Uri) {
        val generation = signingGeneration
        executors.background {
            val keyDir = File(app.storageRoot(), "keys")
            val target = File(keyDir, "imported-signing-keystore")
            var temporary: File? = null
            try {
                if (!keyDir.isDirectory && !keyDir.mkdirs()) {
                    throw IOException("Could not create the internal signing key directory")
                }
                temporary = File.createTempFile("imported-signing-keystore-", ".tmp", keyDir)
                copyUri(uri, temporary, 64L * 1024 * 1024)
                val copied = temporary ?: throw IOException("Could not save the keystore")
                onMainIfCurrent({ generation == signingGeneration }) {
                    if (target.isFile && !target.delete()) {
                        copied.delete()
                        fail("KEYSTORE_IMPORT", "Could not replace the previously imported keystore")
                        return@onMainIfCurrent
                    }
                    if (!copied.renameTo(target)) {
                        copied.delete()
                        fail("KEYSTORE_IMPORT", "Could not save the keystore to internal storage")
                        return@onMainIfCurrent
                    }
                    importedKeystore = target
                    update { it.copy(passwordDialog = true) }
                }
            } catch (error: IOException) {
                temporary?.delete()
                onMainIfCurrent({ generation == signingGeneration }) {
                    fail("KEYSTORE_IMPORT", error.message)
                }
            }
        }
    }

    private fun loadImportedKey(keystore: File, alias: String, generation: Int) {
        val store = pendingStorePassword ?: return
        val key = pendingKeyPassword ?: return
        update { it.copy(aliasCount = 0) }
        executors.background {
            val loaded = try {
                SigningKeys.loadExternal(keystore, store, alias, key)
            } finally {
                Arrays.fill(store, '\u0000')
                Arrays.fill(key, '\u0000')
            }
            onMainIfCurrent({ generation == signingGeneration }) {
                pendingStorePassword = null
                pendingKeyPassword = null
                pendingAliases = emptyList()
                if (!loaded.isOk()) {
                    fail(loaded.errorCode(), loaded.errorMessage())
                    return@onMainIfCurrent
                }
                signingKey = loaded.value()
                update { it.copy(signing = SigningUiState.EXTERNAL) }
                appendLog("Custom signing key loaded")
            }
        }
    }

    private fun clearPendingPasswords() {
        pendingStorePassword?.let { Arrays.fill(it, '\u0000') }
        pendingKeyPassword?.let { Arrays.fill(it, '\u0000') }
        pendingStorePassword = null
        pendingKeyPassword = null
        pendingAliases = emptyList()
    }

    private fun installThroughSession(apk: File) {
        val expectedHash = state.value.outcome?.sha256
        update { it.copy(busy = true, progress = PatcherProgress.indeterminate(
            app.getString(dev.moduled.manager.R.string.patcher_install_copying))) }
        executors.background {
            var failure: String? = null
            var sessionId: Int? = null
            var committed = false
            var verifiedForInstall = false
            var input: ApkSet? = null
            val installer = app.packageManager.packageInstaller
            try {
                val actualHash = FileInputStream(apk).use {
                    dev.moduled.core.Hashing.sha256Hex(it, Limits.MAX_APK_SET_FILE_BYTES)
                }
                if (expectedHash != null && actualHash != expectedHash) throw IOException("Patched output changed after verification")
                val prepared = ApkSet.open(apk, File(app.cacheDir, "patcher-install"))
                if (!prepared.isOk) throw IOException(prepared.errorMessage())
                input = prepared.value()
                input.members.forEach { ApkSet.signerFingerprints(it.file) }
                verifiedForInstall = true
                val size = input.members.sumOf { it.sizeBytes }
                val params = android.content.pm.PackageInstaller.SessionParams(
                    android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL
                )
                params.setSize(size)
                params.setAppPackageName(input.base.packageId)
                val id = installer.createSession(params).also { sessionId = it }
                val result = Intent(REQUEST_INSTALL_RESULT).setPackage(app.packageName)
                var flags = PendingIntent.FLAG_UPDATE_CURRENT
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) flags = flags or PendingIntent.FLAG_MUTABLE
                val pending = PendingIntent.getBroadcast(app, id, result, flags)
                val session = installer.openSession(id)
                try {
                    var copied = 0L
                    var displayedPercent = -1
                    for ((index, member) in input.members.withIndex()) {
                      val name = if (index == 0) "base.apk" else "split-$index.apk"
                      val digest = java.security.MessageDigest.getInstance("SHA-256")
                      session.openWrite(name, 0, member.sizeBytes).use { output ->
                        FileInputStream(member.file).use { source ->
                            val buffer = ByteArray(256 * 1024)
                            var memberBytes = 0L
                            while (true) {
                                val read = source.read(buffer)
                                if (read <= 0) break
                                memberBytes += read
                                if (memberBytes > member.sizeBytes) throw IOException("APK size changed during installation")
                                digest.update(buffer, 0, read)
                                output.write(buffer, 0, read)
                                copied += read
                                val percent = (100L * copied / maxOf(1L, size)).toInt()
                                if (percent != displayedPercent) {
                                    displayedPercent = percent
                                    onMain { updateProgress(percent, app.getString(dev.moduled.manager.R.string.patcher_install_copying)) }
                                }
                            }
                            val hash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                            if (memberBytes != member.sizeBytes || hash != member.sha256) throw IOException("APK changed during installation")
                            output.flush()
                            session.fsync(output)
                        }
                      }
                    }
                    onMain { setProgressIndeterminate(app.getString(dev.moduled.manager.R.string.patcher_stage_waiting_installer)) }
                    session.commit(pending.intentSender)
                    committed = true
                } finally {
                    session.close()
                }
            } catch (error: Exception) {
                failure = error.javaClass.simpleName +
                    (error.message?.let { ": $it" } ?: "")
            } finally {
                input?.close()
                if (!committed) sessionId?.let { runCatching { installer.abandonSession(it) } }
                onMain { update { it.copy(busy = false) } }
            }
            val error = failure ?: return@background
            onMain {
                appendLog(app.getString(
                    dev.moduled.manager.R.string.patcher_install_session_failed,
                    PatcherDiagnostics.redactSensitiveDetail(error)))
                if (verifiedForInstall && !apk.name.endsWith(".apks")) installThroughIntent(apk)
                else {
                    failProgress(app.getString(dev.moduled.manager.R.string.patcher_install_failed_title))
                    update { it.copy(installError = PatcherError(
                        app.getString(dev.moduled.manager.R.string.patcher_install_failed_title),
                        PatcherDiagnostics.redactSensitiveDetail(error))) }
                }
            }
        }
    }

    private fun installThroughIntent(apk: File) {
        try {
            val uri = androidx.core.content.FileProvider.getUriForFile(
                app, "${app.packageName}.fileprovider", apk
            )
            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(
                uri, "application/vnd.android.package-archive"
            ).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            emit(PatcherEffect.StartActivity(intent))
            update { it.copy(progress = PatcherProgress.complete(app.getString(dev.moduled.manager.R.string.patcher_stage_opened_installer))) }
        } catch (_: IllegalArgumentException) {
            failProgress(app.getString(dev.moduled.manager.R.string.patcher_installer_missing))
            emit(PatcherEffect.Toast(app.getString(dev.moduled.manager.R.string.patcher_installer_missing)))
        }
    }

    private fun onInstallResult(intent: Intent) {
        val status = intent.getIntExtra(
            android.content.pm.PackageInstaller.EXTRA_STATUS,
            android.content.pm.PackageInstaller.STATUS_FAILURE
        )
        val message = intent.getStringExtra(android.content.pm.PackageInstaller.EXTRA_STATUS_MESSAGE)
        when (status) {
            android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                setProgressIndeterminate(app.getString(dev.moduled.manager.R.string.patcher_stage_confirm_install))
                val raw: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (raw != null) emit(PatcherEffect.StartActivity(raw.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)))
            }
            android.content.pm.PackageInstaller.STATUS_SUCCESS -> {
                update { it.copy(progress = PatcherProgress.complete(
                    app.getString(dev.moduled.manager.R.string.patcher_install_done))) }
                appendLog(app.getString(dev.moduled.manager.R.string.patcher_install_done))
                emit(PatcherEffect.Toast(app.getString(dev.moduled.manager.R.string.patcher_install_done)))
            }
            else -> {
                val detail = if (message.isNullOrEmpty()) {
                    app.getString(dev.moduled.manager.R.string.patcher_install_status_unknown, status)
                } else message
                failProgress(app.getString(dev.moduled.manager.R.string.patcher_install_failed_title))
                appendLog(app.getString(dev.moduled.manager.R.string.patcher_install_failed,
                    PatcherDiagnostics.redactSensitiveDetail(detail)))
                update { it.copy(installError = PatcherError(
                    app.getString(dev.moduled.manager.R.string.patcher_install_failed_title),
                    PatcherDiagnostics.redactSensitiveDetail(detail)
                )) }
            }
        }
    }

    private fun maybeOfferAllFilesAccess() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || allFilesHintShown
            || Environment.isExternalStorageManager()
        ) return
        val shared = File(Environment.getExternalStorageDirectory(), "tmoduled")
        if (isWritableDirectory(shared)) return
        allFilesHintShown = true
        update { it.copy(allFilesHint = true) }
    }

    private fun publicOutputDir(): File {
        val shared = File(Environment.getExternalStorageDirectory(), "tmoduled")
        if (isWritableDirectory(shared)) return shared
        val appSpecific = app.getExternalFilesDir("tmoduled")
        if (appSpecific != null && isWritableDirectory(appSpecific)) return appSpecific
        val internal = File(app.storageRoot(), "out")
        isWritableDirectory(internal)
        return internal
    }

    private fun isWritableDirectory(directory: File?): Boolean {
        if (directory == null) return false
        return try {
            if (!directory.isDirectory && !directory.mkdirs()) return false
            val probe = File(directory, ".write-probe-${System.nanoTime()}")
            FileOutputStream(probe).use { it.write(0) }
            probe.delete()
            true
        } catch (_: IOException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun restorePreviousApk() {
        val generation = apkGeneration
        executors.background {
            try {
                val previous = PatchedApkExport.findPrevious(
                    File(app.storageRoot(), "last-patch-report.txt"), listOfNotNull(
                        File(Environment.getExternalStorageDirectory(), "tmoduled"),
                        app.getExternalFilesDir("tmoduled"), File(app.storageRoot(), "out")
                    )
                ) ?: return@background
                val hash = FileInputStream(previous).use {
                    dev.moduled.core.Hashing.sha256Hex(it, Limits.MAX_APK_SET_FILE_BYTES)
                }
                val outcome = PatchOutcome.builder().output(previous).sizeBytes(previous.length())
                    .sha256(hash).build()
                onMainIfCurrent({ generation == apkGeneration && state.value.analysis == null &&
                    state.value.outcome == null && !state.value.busy }) {
                    update { it.copy(outcome = outcome, restoredApk = true) }
                }
            } catch (_: IOException) {
                // Missing, removed or unreadable previous results do not block a new patch.
            } catch (_: SecurityException) {
                // Shared storage may be unavailable; the user can still select a new input.
            }
        }
    }

    private fun saveLastPatchReport(outcome: PatchOutcome) {
        try {
            File(app.storageRoot(), "last-patch-report.txt").writeText(
                PatcherDiagnostics.redactSensitiveDetail(outcome.toReportText())
            )
        } catch (_: IOException) {
            // The report is diagnostic only and does not change patch success.
        }
    }

    private fun fail(code: String?, detail: String?) {
        val summary = localizedErrorSummary(code)
        val technical = if (code.isNullOrEmpty()) detail.orEmpty()
        else code + if (detail.isNullOrEmpty()) "" else ": $detail"
        val safe = PatcherDiagnostics.redactSensitiveDetail(technical)
        finishForegroundTask(summary)
        appendLog("ERROR: $safe")
        update {
            it.copy(
                error = PatcherError(summary, safe),
                outcome = null,
                progress = if (it.progress.active) it.progress.failed(
                    if (code == "MIRROR_DOWNLOAD") {
                        app.getString(dev.moduled.manager.R.string.patcher_mirror_stopped)
                    } else if (it.progress.indeterminate) {
                        app.getString(dev.moduled.manager.R.string.patcher_failed)
                    } else {
                        app.getString(dev.moduled.manager.R.string.patcher_stopped_at,
                            it.progress.value)
                    }
                ) else it.progress.copy(visible = false),
                busy = false,
                downloadingApk = false
            )
        }
    }

    private fun failProgress(stage: String) {
        update { it.copy(progress = it.progress.failed(stage), busy = false) }
    }

    private fun localizedErrorSummary(code: String?): String = when {
        code == "MIRROR_DOWNLOAD" -> app.getString(dev.moduled.manager.R.string.patcher_mirror_failed)
        code == "BACKGROUND_TASK" -> app.getString(dev.moduled.manager.R.string.patcher_task_interrupted)
        code == "APK_CHANGED" -> app.getString(dev.moduled.manager.R.string.patcher_error_apk_changed)
        code == "APK_ENTRY_CORRUPT" -> app.getString(dev.moduled.manager.R.string.patcher_error_apk_corrupt)
        code == "APK_ENTRY_UNREADABLE" || code == "APK_UNSUPPORTED_COMPRESSION" ->
            app.getString(dev.moduled.manager.R.string.patcher_error_apk_entry_unreadable)
        code == "APK_MANIFEST_UNREADABLE" || code == "APK_NO_MANIFEST" || code == "APK_NO_PACKAGE" ->
            app.getString(dev.moduled.manager.R.string.patcher_error_apk_manifest)
        code == "SIGN_FAILED" -> app.getString(dev.moduled.manager.R.string.patcher_error_sign_failed)
        code == "VERIFY_STRUCTURE" -> app.getString(dev.moduled.manager.R.string.patcher_error_verify_structure)
        code == "PATCH_OUTPUT_CORRUPT" -> app.getString(dev.moduled.manager.R.string.patcher_error_output_corrupt)
        code == "PATCH_OUTPUT_UNWRITABLE" || code == "PATCH_NO_OUTDIR" ->
            app.getString(dev.moduled.manager.R.string.patcher_error_output_unwritable)
        code?.startsWith("APK_") == true -> app.getString(dev.moduled.manager.R.string.patcher_error_apk_invalid)
        else -> app.getString(dev.moduled.manager.R.string.patcher_error_generic)
    }

    private fun localizedPatchStage(stage: String): String = when (stage) {
        "Checking input APK" -> app.getString(dev.moduled.manager.R.string.patcher_stage_checking)
        "Packing APK" -> app.getString(dev.moduled.manager.R.string.patcher_stage_packing)
        "Signing APK" -> app.getString(dev.moduled.manager.R.string.patcher_stage_signing)
        "Verifying signature and structure" -> app.getString(dev.moduled.manager.R.string.patcher_stage_verifying)
        "Publishing result" -> app.getString(dev.moduled.manager.R.string.patcher_stage_publishing)
        "Signing bundle splits" -> app.getString(dev.moduled.manager.R.string.patcher_stage_splits)
        "Packing APK set" -> app.getString(dev.moduled.manager.R.string.patcher_stage_apkset)
        "Done" -> app.getString(dev.moduled.manager.R.string.patcher_stage_done)
        else -> if (stage.startsWith("Packing entries: ")) app.getString(
            dev.moduled.manager.R.string.patcher_stage_entries, stage.removePrefix("Packing entries: ")) else stage
    }

    private fun profileFor(analysis: ApkAnalysis): CompatibilityProfile {
        val abis = selectedAbis(analysis)
        val abiName = AbiSupport.name(abis[0])
        return CompatibilityProfile.builder("${analysis.packageId}-$abiName")
            .packageId(analysis.packageId)
            .versionCodes(analysis.versionCode)
            .abiName(abiName)
            .baseApkOnly(true)
            .note("Profile created from analysis of the selected APK")
            .supportedAbis(*(if (analysis.abis.isEmpty()) emptyArray() else abis.toTypedArray()))
            .build()
    }

    private fun selectedAbis(analysis: ApkAnalysis): List<Int> {
        val abis = mutableListOf<Int>()
        val architectures = selectedSet?.abis ?: analysis.abis
        if (architectures.contains("arm64-v8a")) abis += AbiSupport.ARM64_V8A
        if (architectures.contains("armeabi-v7a")) abis += AbiSupport.ARMEABI_V7A
        if (architectures.contains("x86_64")) abis += AbiSupport.X86_64
        if (abis.isEmpty()) abis += AbiSupport.ARM64_V8A
        return abis
    }

    private fun payload(): RuntimePayload {
        val builder = RuntimePayload.builder()
            .dex(payloadDex)
            .runtimeVersion(TModulesApplication.VERSION)
            .adapterName("tiktok-generic")
        payloadNativeRoot?.let { root ->
            File(root, "arm64-v8a/libtmoduled-hook.so").takeIf { it.isFile() }
                ?.let { builder.nativeLibrary("arm64-v8a", it) }
            File(root, "armeabi-v7a/libtmoduled-hook.so").takeIf { it.isFile() }
                ?.let { builder.nativeLibrary("armeabi-v7a", it) }
        }
        return builder.build()
    }

    private fun copyAsset(path: String, target: File): Boolean {
        return try {
            val parent = target.parentFile
            if (parent != null && !parent.isDirectory && !parent.mkdirs()) return false
            app.assets.open(path).use { input ->
                FileOutputStream(target).use { output -> input.copyTo(output, 8192) }
            }
            target.length() > 0
        } catch (_: IOException) {
            false
        }
    }

    private fun copyUri(uri: Uri, target: File, maxBytes: Long) {
        val expectedSize = queryDocumentSize(uri)
        if (expectedSize > maxBytes) {
            throw IOException("File exceeds the limit of $maxBytes bytes (source reports $expectedSize bytes)")
        }
        val source = try {
            app.contentResolver.openInputStream(uri)
        } catch (error: RuntimeException) {
            throw IOException("Cannot access the selected document: ${error.message}", error)
        } ?: throw IOException("Content resolver returned null")
        try {
            source.use { input ->
                FileOutputStream(target).use { output ->
                    DocumentCopySupport.copy(input, output, expectedSize, maxBytes)
                }
            }
        } catch (error: RuntimeException) {
            throw IOException("Could not read the selected document: ${error.message}", error)
        }
    }

    private fun queryDocumentSize(uri: Uri): Long {
        return try {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (!cursor.moveToFirst()) {
                        -1L
                    } else {
                        val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (index >= 0 && !cursor.isNull(index)) cursor.getLong(index) else -1L
                    }
                } ?: -1L
        } catch (_: RuntimeException) {
            -1L
        }
    }

    private fun setBusy(value: Boolean) {
        update { it.copy(busy = value) }
    }

    private fun setProgressIndeterminate(stage: String) {
        lastStage = ""
        update { it.copy(progress = PatcherProgress.indeterminate(stage)) }
        recordProgressStage(stage)
        PatcherTaskService.progress(foregroundTask, stage)
    }

    private fun updateProgress(percent: Int, stage: String) {
        update { it.copy(progress = it.progress.copy(
            visible = true, active = true, indeterminate = false,
            value = percent.coerceIn(0, 100), stage = stage, error = false
        )) }
        recordProgressStage(stage)
        PatcherTaskService.progress(foregroundTask, stage, percent)
    }

    private fun recordProgressStage(stage: String) {
        val key = PatcherDiagnostics.stageKey(stage)
        if (key != lastStage) {
            lastStage = key
            appendLog(stage)
        }
    }

    private fun startForegroundTask(title: String, cancel: (() -> Unit)? = null,
                                    interrupted: (() -> Unit)? = null, start: () -> Unit) {
        try {
            foregroundTask = PatcherTaskService.submit(app, title, interrupted = interrupted ?: {
                downloadToken.set(true)
                apkGeneration++
                patchGeneration++
                fail("BACKGROUND_TASK", null)
            }, cancel = cancel, start = {
                val progress = state.value.progress
                PatcherTaskService.progress(foregroundTask, progress.stage,
                    if (progress.indeterminate) null else progress.value)
                start()
            })
        } catch (error: RuntimeException) { fail("BACKGROUND_TASK", error.message) }
    }

    private fun finishForegroundTask(message: String, notify: Boolean = true) {
        PatcherTaskService.finish(foregroundTask, message, notify)
        foregroundTask = null
    }

    private fun appendLog(message: String) {
        if (message.isEmpty()) return
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
        log.append(stamp, message)
        update { it.copy(log = log.snapshot()) }
    }

    private fun update(transform: (PatcherUiState) -> PatcherUiState) {
        _state.value = transform(_state.value)
    }

    private fun onMain(block: () -> Unit) {
        executors.main { if (!cleared) block() }
    }

    private fun onMainIfCurrent(isCurrent: () -> Boolean, block: () -> Unit) {
        executors.main { if (!cleared && isCurrent()) block() }
    }

    private fun emit(effect: PatcherEffect) {
        eventChannel.trySend(effect)
    }
}

data class PatcherUiState(
    val analysis: ApkAnalysis? = null,
    val splitCount: Int = 0,
    val outcome: PatchOutcome? = null,
    val restoredApk: Boolean = false,
    val error: PatcherError? = null,
    val errorDetailsExpanded: Boolean = false,
    val payloadReady: Boolean = false,
    val payloadChecked: Boolean = false,
    val signing: SigningUiState = SigningUiState.LOADING,
    val busy: Boolean = false,
    val downloadingApk: Boolean = false,
    val progress: PatcherProgress = PatcherProgress(),
    val log: List<String> = emptyList(),
    val logExpanded: Boolean = false,
    val passwordDialog: Boolean = false,
    val aliasCount: Int = 0,
    val unknownSourcesHint: Boolean = false,
    val allFilesHint: Boolean = false,
    val installError: PatcherError? = null,
)

data class PatcherError(val summary: String, val technical: String)

enum class SigningUiState { LOADING, DEFAULT, EXTERNAL, UNAVAILABLE }

data class PatcherProgress(
    val visible: Boolean = false,
    val active: Boolean = false,
    val indeterminate: Boolean = false,
    val value: Int = 0,
    val stage: String = "",
    val error: Boolean = false
) {
    companion object {
        fun indeterminate(stage: String) = PatcherProgress(true, true, true, 0, stage, false)
        fun complete(stage: String) = PatcherProgress(true, false, false, 100, stage, false)
    }

    fun failed(stage: String): PatcherProgress = copy(
        visible = true, active = false, indeterminate = false, stage = stage, error = true
    )
}

sealed interface PatcherEffect {
    data class Toast(val message: String) : PatcherEffect
    data class StartActivity(val intent: Intent) : PatcherEffect
    data class SaveApk(val name: String) : PatcherEffect
    data class ShareApk(val intent: Intent) : PatcherEffect
    data class OpenSettings(
        val primary: Intent,
        val fallback: Intent?,
        val failureMessage: Int
    ) : PatcherEffect
}
