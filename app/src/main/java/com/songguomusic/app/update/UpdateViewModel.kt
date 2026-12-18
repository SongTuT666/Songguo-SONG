package com.songguomusic.app.update

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.player.FluidLiveUpdateCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class UpdateUiState(
    val checking: Boolean = false,
    val hasCheckedOnce: Boolean = false,
    val status: String = "",
    val release: UpdateManifest? = null,
    val fullReleaseNotes: String? = null,
    val loadingFullNotes: Boolean = false,
    val installBlockReason: String? = null,
    val dialogVisible: Boolean = false,
    val notesDialogVisible: Boolean = false,
    val progress: Int? = null,
    val readyToInstall: Boolean = false,
    val preparingInstall: Boolean = false,
    val error: String? = null,
    val backupReason: UpdateFallbackReason? = null,
) {
    val effectiveReleaseNotes: String
        get() = fullReleaseNotes?.takeIf { it.isNotBlank() } ?: release?.releaseNotes.orEmpty()
}

@HiltViewModel
class UpdateViewModel @Inject constructor(
    private val repository: AppUpdateRepository,
    private val fluidLiveUpdates: FluidLiveUpdateCoordinator,
) : ViewModel() {
    private val mutableState = MutableStateFlow(UpdateUiState())
    val state = mutableState.asStateFlow()
    private var automaticAttempted = false
    private var revealAutomaticUpdate = false
    private var manualCheckRequested = false
    private var downloadJob: Job? = null
    private val downloadGeneration = AtomicLong(0L)
    private var notesJob: Job? = null
    private var downloaded: File? = null

    fun check(manual: Boolean, showDialog: Boolean = false) {
        val current = mutableState.value
        if (current.checking) {
            if (manual) {
                manualCheckRequested = true
                if (showDialog) {
                    revealAutomaticUpdate = false
                    mutableState.update { it.copy(dialogVisible = true) }
                }
            }
            return
        }
        if (downloadJob?.isCompleted == false || current.preparingInstall) {
            if (manual && showDialog) mutableState.update { it.copy(dialogVisible = true) }
            return
        }
        if (!manual) {
            if (automaticAttempted || current.dialogVisible) return
            automaticAttempted = true
        }
        revealAutomaticUpdate = !manual
        val openDialog = manual && showDialog
        mutableState.update {
            it.copy(
                checking = true,
                dialogVisible = openDialog || it.dialogVisible,
                status = "正在检查 GitHub 更新…",
                error = null,
                backupReason = null,
            )
        }
        viewModelScope.launch {
            val result = try {
                repository.check(manual)
            } catch (cancelled: CancellationException) {
                mutableState.update { it.copy(checking = false) }
                throw cancelled
            } catch (error: Exception) {
                ensureActive()
                val reason = UpdateFallbackPolicy.checkFailure(error)
                val message = if (reason != null) "GitHub 检查失败，可使用蓝奏云下载" else error.userMessage()
                finishCheck(message, manual = manual, failed = true, backupReason = reason)
                return@launch
            }
            when (result) {
                UpdateCheckResult.Throttled -> {
                    if (!manual && manualCheckRequested) {
                        manualCheckRequested = false
                        mutableState.update { it.copy(checking = false) }
                        check(manual = true, showDialog = mutableState.value.dialogVisible)
                        return@launch
                    }
                    manualCheckRequested = false
                    finishCheck("本次未发起 GitHub 检查，请重试", manual = manual, failed = true)
                }
                UpdateCheckResult.NotPublished -> finishCheck(
                    "GitHub 暂无更新清单，可使用蓝奏云下载",
                    manual = manual,
                    failed = true,
                    backupReason = UpdateFallbackPolicy.checkResult(result),
                )
                UpdateCheckResult.UpToDate -> {
                    downloaded = null
                    notesJob?.cancel()
                    fluidLiveUpdates.clearUpdateDownload()
                    mutableState.update { cur ->
                        cur.copy(
                            checking = false,
                            hasCheckedOnce = manual || cur.hasCheckedOnce,
                            release = null,
                            fullReleaseNotes = null,
                            loadingFullNotes = false,
                            installBlockReason = null,
                            readyToInstall = false,
                            progress = null,
                            notesDialogVisible = false,
                            status = if (manual || cur.dialogVisible) "当前已是最新版本" else cur.status,
                            error = null,
                            backupReason = null,
                        )
                    }
                }
                is UpdateCheckResult.Available -> {
                    val cachedApk = repository.verifiedDownloadOrNull(result.release)
                    if (cachedApk != null) downloaded = cachedApk
                    val sameVersion = mutableState.value.release?.versionName == result.release.versionName
                    val keptNotes = if (sameVersion) mutableState.value.fullReleaseNotes else null
                    mutableState.update { cur ->
                        val show = cur.dialogVisible || (revealAutomaticUpdate && result.installBlockReason == null)
                        cur.copy(
                            checking = false,
                            hasCheckedOnce = manual || cur.hasCheckedOnce,
                            status = "发现新版本 v${result.release.versionName}",
                            release = result.release,
                            fullReleaseNotes = keptNotes,
                            installBlockReason = result.installBlockReason,
                            readyToInstall = cachedApk != null,
                            dialogVisible = show,
                            error = null,
                            backupReason = null,
                        )
                    }
                    if (keptNotes == null) fetchFullNotesInBackground(result.release.versionName)
                }
            }
        }
    }

    private fun fetchFullNotesInBackground(versionName: String) {
        notesJob?.cancel()
        notesJob = viewModelScope.launch {
            mutableState.update { it.copy(loadingFullNotes = true) }
            try {
                val body = repository.fetchReleaseNotesBody(versionName)
                mutableState.update { cur ->
                    if (cur.release?.versionName == versionName) {
                        cur.copy(fullReleaseNotes = body ?: cur.fullReleaseNotes, loadingFullNotes = false)
                    } else cur.copy(loadingFullNotes = false)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                mutableState.update { it.copy(loadingFullNotes = false) }
            }
        }
    }

    private fun finishCheck(
        message: String,
        manual: Boolean,
        failed: Boolean = false,
        backupReason: UpdateFallbackReason? = null,
    ) {
        mutableState.update { current ->
            val visible = manual || current.dialogVisible
            current.copy(
                checking = false,
                hasCheckedOnce = manual || current.hasCheckedOnce,
                status = if (visible) message else current.status,
                error = if (failed && visible) message else null,
                backupReason = backupReason,
            )
        }
    }

    fun openNotesDialog() {
        val release = mutableState.value.release ?: return
        mutableState.update { it.copy(notesDialogVisible = true) }
        if (mutableState.value.fullReleaseNotes == null && !mutableState.value.loadingFullNotes) {
            fetchFullNotesInBackground(release.versionName)
        }
    }

    fun dismissNotesDialog() {
        mutableState.update { it.copy(notesDialogVisible = false) }
    }

    fun download() {
        val current = mutableState.value
        val release = current.release ?: return
        if (current.checking || current.installBlockReason != null || downloadJob?.isActive == true) return
        val previousJob = downloadJob
        mutableState.update {
            it.copy(
                progress = 0,
                status = "正在下载 0%",
                error = null,
                readyToInstall = false,
                backupReason = null,
            )
        }
        val generation = downloadGeneration.incrementAndGet()
        fluidLiveUpdates.onUpdateDownloadProgress(release.versionName, 0)
        downloadJob = viewModelScope.launch {
            try {
                previousJob?.join()
                if (downloadGeneration.get() != generation) return@launch
                val apkFile = repository.download(release) { progress ->
                    if (downloadGeneration.get() != generation) return@download
                    fluidLiveUpdates.onUpdateDownloadProgress(release.versionName, progress)
                    mutableState.update {
                        it.copy(
                            progress = progress,
                            status = if (progress >= 100) "正在校验安装包…" else "正在下载 $progress%",
                        )
                    }
                }
                downloaded = apkFile
                if (downloadGeneration.get() != generation) return@launch
                val directIntent = runCatching { repository.installIntent(apkFile, release) }.getOrNull()
                fluidLiveUpdates.onUpdateReadyToInstall(release.versionName, directIntent)
                mutableState.update {
                    it.copy(
                        progress = null,
                        readyToInstall = true,
                        status = "v${release.versionName} 下载完成，点击安装",
                    )
                }
            } catch (cancel: CancellationException) {
                fluidLiveUpdates.clearUpdateDownload()
                throw cancel
            } catch (error: Exception) {
                ensureActive()
                if (downloadGeneration.get() != generation) return@launch
                fluidLiveUpdates.clearUpdateDownload()
                if (repository.wasLastDownloadCancelledByUser()) {
                    mutableState.update {
                        it.copy(
                            progress = null,
                            status = "已取消下载，可重新下载 v${release.versionName}",
                            error = "下载已取消，可重新下载",
                            backupReason = null,
                        )
                    }
                    return@launch
                }
                val msg = error.userMessage()
                mutableState.update {
                    it.copy(
                        progress = null,
                        status = msg,
                        error = msg,
                        backupReason = UpdateFallbackPolicy.downloadFailure(error),
                    )
                }
            }
        }
    }

    fun dismiss() {
        revealAutomaticUpdate = false
        mutableState.update { it.copy(dialogVisible = false) }
    }

    fun cancelDownload() {
        downloadGeneration.incrementAndGet()
        downloadJob?.cancel()
        repository.cancelDownload()
        fluidLiveUpdates.clearUpdateDownload()
        val version = mutableState.value.release?.versionName
        mutableState.update {
            it.copy(
                progress = null,
                status = if (version != null) "已取消下载，可重新下载 v$version" else "下载已取消，可重新下载",
                error = "下载已取消，可重新下载",
                backupReason = null,
            )
        }
    }

    fun install(onIntent: (Intent) -> Unit) {
        val release = mutableState.value.release ?: return
        val file = downloaded ?: return
        if (mutableState.value.preparingInstall) return
        mutableState.update { it.copy(preparingInstall = true, status = "正在校验安装包…", error = null, backupReason = null) }
        viewModelScope.launch {
            try {
                val intent = try {
                    repository.installIntent(file, release)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    // Only discard the cached APK when file/signature verification itself fails.
                    downloaded = null
                    val msg = error.userMessage()
                    mutableState.update { it.copy(status = msg, error = msg, readyToInstall = false) }
                    return@launch
                }
                fluidLiveUpdates.clearUpdateDownload()
                onIntent(intent)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                // Keep the verified APK when launching the system installer UI fails so the user can retry without re-downloading.
                val msg = error.userMessage()
                mutableState.update { it.copy(status = msg, error = msg) }
            } finally {
                mutableState.update { cur ->
                    cur.copy(
                        preparingInstall = false,
                        status = if (cur.error != null) cur.error
                            else if (cur.readyToInstall) "v${release.versionName} 下载完成，点击安装"
                            else cur.status,
                    )
                }
            }
        }
    }

    fun installationPermissionNeeded() {
        mutableState.update {
            it.copy(
                status = "请允许安装应用，返回后再次点击安装",
                error = "请允许安装应用；返回后再次点击安装。",
            )
        }
    }

    fun installationSettingsUnavailable() {
        mutableState.update {
            it.copy(
                status = "请在系统设置中允许安装应用",
                error = "请在系统设置中允许松果SONG安装应用，然后重试。",
            )
        }
    }

    override fun onCleared() {
        notesJob?.cancel()
        repository.cancelDownload()
        super.onCleared()
    }

    private fun Exception.userMessage(): String = when (this) {
        is UpdateNetworkException -> "GitHub 连接失败，可重试或使用蓝奏云下载"
        is javax.net.ssl.SSLException -> "更新连接安全校验失败，已停止。请检查设备时间与网络后重试"
        is IllegalArgumentException, is IllegalStateException -> message ?: "更新信息校验失败，请稍后重试"
        is IOException -> "网络或文件读取失败，请检查网络与剩余空间后重试"
        else -> "暂时无法完成更新，请稍后重试"
    }
}
