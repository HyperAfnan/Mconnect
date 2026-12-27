package dev.desx.update

import android.content.Context
import android.os.Build
import android.util.Log
import dev.desx.service.UpdateCheckWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

enum class UpdateCheckTrigger {
    STARTUP,
    PERIODIC,
    MANUAL
}

sealed interface UpdateCheckStatus {
    data object Idle : UpdateCheckStatus
    data object Checking : UpdateCheckStatus
    data object UpToDate : UpdateCheckStatus
    data class UpdateAvailable(val info: UpdateInfo) : UpdateCheckStatus
    data object NoReleases : UpdateCheckStatus
    data class Error(val message: String) : UpdateCheckStatus
}

sealed interface UpdateDownloadState {
    data object Idle : UpdateDownloadState
    data class Downloading(val progress: Float?) : UpdateDownloadState
    data object Verifying : UpdateDownloadState
    data class Ready(val file: File) : UpdateDownloadState
    data class Error(val message: String) : UpdateDownloadState
}

/**
 * Orchestrates GitHub release checks, notification de-duplication, APK
 * download/verification, and install handoff requests.
 */
class UpdateManager(
    context: Context,
    private val scope: CoroutineScope,
    private val api: UpdateApi,
    private val preferences: UpdatePreferences,
    private val downloader: ApkDownloader,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val appContext = context.applicationContext
    private val checkMutex = Mutex()

    @Volatile
    private var isAppForeground = false

    val autoCheck: StateFlow<Boolean> = preferences.autoCheck
    val autoInstall: StateFlow<Boolean> = preferences.autoInstall
    val updateNotifications: StateFlow<Boolean> = preferences.updateNotifications
    val lastCheckedAt: StateFlow<Long> = preferences.lastCheckedAt

    private val _checkStatus = MutableStateFlow<UpdateCheckStatus>(UpdateCheckStatus.Idle)
    val checkStatus: StateFlow<UpdateCheckStatus> = _checkStatus.asStateFlow()

    private val _availableUpdate = MutableStateFlow<UpdateInfo?>(null)
    val availableUpdate: StateFlow<UpdateInfo?> = _availableUpdate.asStateFlow()

    private val _latestRelease = MutableStateFlow<UpdateInfo?>(preferences.getCachedRelease())
    val latestRelease: StateFlow<UpdateInfo?> = _latestRelease.asStateFlow()

    private val _downloadState = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    val downloadState: StateFlow<UpdateDownloadState> = _downloadState.asStateFlow()

    private val _installRequests = MutableSharedFlow<File>(extraBufferCapacity = 4)
    val installRequests: SharedFlow<File> = _installRequests.asSharedFlow()

    init {
        val cached = preferences.getCachedRelease()
        if (cached != null) {
            _latestRelease.value = cached
            if (UpdatePolicy.isUpdateAvailable(
                    cached,
                    installedVersionName(),
                    installedVersionCode()
                )
            ) {
                _availableUpdate.value = cached
                _checkStatus.value = UpdateCheckStatus.UpdateAvailable(cached)
                readyApkFor(cached)?.let { file ->
                    _downloadState.value = UpdateDownloadState.Ready(file)
                }
            } else {
                _checkStatus.value = UpdateCheckStatus.UpToDate
            }
        } else if (preferences.lastCheckedAt.value > 0L) {
            // A successful check always records lastCheckedAt; no cached release means it saw none.
            _checkStatus.value = UpdateCheckStatus.NoReleases
        }
    }

    suspend fun checkForUpdate(trigger: UpdateCheckTrigger): UpdateCheckStatus {
        if (trigger != UpdateCheckTrigger.MANUAL && !preferences.autoCheck.value) {
            return _checkStatus.value
        }
        if (trigger == UpdateCheckTrigger.STARTUP && !startupCheckAllowed()) {
            return _checkStatus.value
        }
        return checkMutex.withLock {
            if (trigger == UpdateCheckTrigger.STARTUP && !startupCheckAllowed()) {
                return@withLock _checkStatus.value
            }
            val previousStatus = _checkStatus.value
            _checkStatus.value = UpdateCheckStatus.Checking
            try {
                val releases = api.fetchReleases()
                preferences.setLastCheckedAt(clockMs())
                val installedName = installedVersionName()
                val installedCode = installedVersionCode()
                val latest = UpdatePolicy.selectLatestRelease(releases, installedName)
                _latestRelease.value = latest
                when {
                    latest == null -> {
                        preferences.setCachedRelease(null)
                        clearAvailableState()
                        _checkStatus.value = UpdateCheckStatus.NoReleases
                        UpdateCheckStatus.NoReleases
                    }
                    UpdatePolicy.isUpdateAvailable(latest, installedName, installedCode) -> {
                        preferences.setCachedRelease(latest)
                        _availableUpdate.value = latest
                        _checkStatus.value = UpdateCheckStatus.UpdateAvailable(latest)
                        handleUpdateAvailable(latest)
                        UpdateCheckStatus.UpdateAvailable(latest)
                    }
                    else -> {
                        preferences.setCachedRelease(latest)
                        clearAvailableState()
                        _checkStatus.value = UpdateCheckStatus.UpToDate
                        UpdateCheckStatus.UpToDate
                    }
                }
            } catch (e: CancellationException) {
                _checkStatus.value = previousStatus
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Update check failed (trigger=$trigger)", e)
                if (trigger == UpdateCheckTrigger.MANUAL) {
                    val message = e.message?.takeIf { it.isNotBlank() } ?: "Could not check for updates"
                    _checkStatus.value = UpdateCheckStatus.Error(message)
                    UpdateCheckStatus.Error(message)
                } else {
                    _checkStatus.value = previousStatus
                    previousStatus
                }
            }
        }
    }

    fun installUpdate(info: UpdateInfo? = _availableUpdate.value) {
        val target = info ?: return
        scope.launch {
            val ready = readyApkFor(target)
            if (ready != null) {
                _downloadState.value = UpdateDownloadState.Ready(ready)
                UpdateNotifier.cancel(appContext)
                _installRequests.emit(ready)
                return@launch
            }
            if (!canAutoInstall(target)) {
                _downloadState.value = UpdateDownloadState.Error("No signed APK available for this release")
                return@launch
            }
            downloadAndPrepare(target, emitInstall = true)
        }
    }

    fun setAutoCheck(enabled: Boolean) {
        preferences.setAutoCheck(enabled)
        if (enabled) {
            UpdateCheckWorker.schedule(appContext)
            scope.launch { checkForUpdate(UpdateCheckTrigger.STARTUP) }
        } else {
            UpdateCheckWorker.cancel(appContext)
        }
    }

    fun setAutoInstall(enabled: Boolean) {
        preferences.setAutoInstall(enabled)
        if (!enabled) return
        val info = _availableUpdate.value ?: return
        scope.launch {
            val ready = readyApkFor(info)
            if (ready != null) {
                _downloadState.value = UpdateDownloadState.Ready(ready)
                UpdateNotifier.cancel(appContext)
                _installRequests.emit(ready)
            } else if (canAutoInstall(info)) {
                downloadAndPrepare(info, emitInstall = false)
            }
        }
    }

    fun setUpdateNotifications(enabled: Boolean) {
        preferences.setUpdateNotifications(enabled)
        if (!enabled) {
            preferences.setLastNotifiedTag(null)
            UpdateNotifier.cancel(appContext)
        }
    }

    fun notifyAppForeground(foreground: Boolean) {
        isAppForeground = foreground
    }

    /**
     * Called from the foreground Activity on start so an APK downloaded while the
     * app was backgrounded can immediately continue into the installer.
     */
    fun requestInstallIfReady() {
        if (!preferences.autoInstall.value) return
        val info = _availableUpdate.value ?: return
        val ready = readyApkFor(info) ?: return
        _downloadState.value = UpdateDownloadState.Ready(ready)
        UpdateNotifier.cancel(appContext)
        _installRequests.tryEmit(ready)
    }

    fun onPackageReplaced() {
        val cached = preferences.getCachedRelease()
        if (cached != null &&
            !UpdatePolicy.isUpdateAvailable(cached, installedVersionName(), installedVersionCode())
        ) {
            _availableUpdate.value = null
            _downloadState.value = UpdateDownloadState.Idle
            preferences.setLastNotifiedTag(null)
        }
        preferences.setReadyApk(null, null)
        downloader.pruneStale(keep = null)
        UpdateNotifier.cancel(appContext)
    }

    private fun startupCheckAllowed(): Boolean =
        UpdatePolicy.shouldRunStartupCheck(
            autoCheck = preferences.autoCheck.value,
            lastCheckedAt = preferences.lastCheckedAt.value,
            now = clockMs()
        )

    private suspend fun handleUpdateAvailable(info: UpdateInfo) {
        if (!preferences.autoInstall.value) {
            notifyUpdateAvailableOnce(info)
            return
        }
        val ready = readyApkFor(info)
        if (ready != null) {
            _downloadState.value = UpdateDownloadState.Ready(ready)
            promptInstallOrNotify(info, ready)
            return
        }
        if (canAutoInstall(info)) {
            downloadAndPrepare(info, emitInstall = false)
        } else {
            _downloadState.value = UpdateDownloadState.Error("No signed APK available for auto-install")
            notifyUpdateAvailableOnce(info)
        }
    }

    private suspend fun downloadAndPrepare(info: UpdateInfo, emitInstall: Boolean) {
        _downloadState.value = UpdateDownloadState.Downloading(null)
        try {
            val checksumText = api.fetchChecksumText(info.checksumUrl)
            val file = downloader.downloadAndVerify(
                info = info,
                checksumText = checksumText,
                onProgress = { progress ->
                    _downloadState.value = UpdateDownloadState.Downloading(progress)
                },
                onVerifying = { _downloadState.value = UpdateDownloadState.Verifying }
            )
            preferences.setReadyApk(file.absolutePath, info.versionName)
            preferences.setLastNotifiedTag(null)
            _downloadState.value = UpdateDownloadState.Ready(file)
            if (emitInstall) {
                UpdateNotifier.cancel(appContext)
                _installRequests.emit(file)
            } else {
                promptInstallOrNotify(info, file)
            }
        } catch (e: CancellationException) {
            _downloadState.value = UpdateDownloadState.Idle
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Update download failed", e)
            val message = e.message?.takeIf { it.isNotBlank() } ?: "Could not download update"
            _downloadState.value = UpdateDownloadState.Error(message)
            preferences.setReadyApk(null, null)
            downloader.pruneStale(keep = null)
            notifyUpdateAvailableOnce(info)
        }
    }

    private fun promptInstallOrNotify(info: UpdateInfo, file: File) {
        if (isAppForeground && _installRequests.subscriptionCount.value > 0) {
            UpdateNotifier.cancel(appContext)
            _installRequests.tryEmit(file)
        } else if (preferences.updateNotifications.value) {
            UpdateNotifier.notifyInstallReady(appContext, info)
        }
    }

    private fun notifyUpdateAvailableOnce(info: UpdateInfo) {
        if (!preferences.updateNotifications.value) return
        if (preferences.getLastNotifiedTag() == info.tagName) return
        val posted = UpdateNotifier.notifyUpdateAvailable(appContext, info)
        if (posted) preferences.setLastNotifiedTag(info.tagName)
    }

    private fun clearAvailableState() {
        _availableUpdate.value = null
        _downloadState.value = UpdateDownloadState.Idle
        preferences.setLastNotifiedTag(null)
        preferences.setReadyApk(null, null)
        downloader.pruneStale(keep = null)
        UpdateNotifier.cancel(appContext)
    }

    private fun readyApkFor(info: UpdateInfo): File? {
        val path = preferences.getReadyApkPath() ?: return null
        val version = preferences.getReadyApkVersion() ?: return null
        if (version != info.versionName) return null
        val file = File(path)
        return file.takeIf { it.exists() && it.length() > 0L }
    }

    private fun canAutoInstall(info: UpdateInfo): Boolean =
        info.apkUrl.isNotBlank() && info.checksumUrl.isNotBlank() && info.apkName.isNotBlank()

    private fun installedVersionName(): String = runCatching {
        @Suppress("DEPRECATION")
        appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: "0.1.0"

    private fun installedVersionCode(): Long = runCatching {
        val packageInfo = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            packageInfo.versionCode.toLong()
        }
    }.getOrNull() ?: 1L

    companion object {
        private const val TAG = "UpdateManager"
    }
}
