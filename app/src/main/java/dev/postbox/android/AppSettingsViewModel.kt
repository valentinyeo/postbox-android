package dev.postbox.android

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.postbox.android.notifications.PostboxNotifier
import dev.postbox.android.sync.PostboxLiveSyncService
import dev.postbox.android.sync.PostboxSyncScheduler
import dev.postbox.android.sync.SyncSettings
import dev.postbox.android.update.AppUpdater
import dev.postbox.android.update.UpdateManifest
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface UpdateStatus {
    data object Idle : UpdateStatus

    data object Checking : UpdateStatus

    data object DebugBuild : UpdateStatus

    data class UpToDate(val versionName: String) : UpdateStatus

    data class Available(val manifest: UpdateManifest) : UpdateStatus

    data class Downloading(val manifest: UpdateManifest, val progress: Float) : UpdateStatus

    data class NeedsInstallPermission(val manifest: UpdateManifest) : UpdateStatus

    data class Failed(val message: String, val manifest: UpdateManifest? = null) : UpdateStatus
}

data class SettingsUiState(
    val versionName: String = "",
    val notificationsAllowed: Boolean = true,
    val backgroundSync: Boolean = true,
    val liveConnection: Boolean = false,
    val update: UpdateStatus = UpdateStatus.Idle,
)

class SettingsActions(
    val onAllowNotifications: () -> Unit = {},
    val onToggleBackgroundSync: (Boolean) -> Unit = {},
    val onToggleLiveConnection: (Boolean) -> Unit = {},
    val onCheckForUpdate: () -> Unit = {},
    val onInstallUpdate: (UpdateManifest) -> Unit = {},
)

interface SettingsPlatform {
    fun notificationsAllowed(): Boolean

    fun applyBackgroundSync(enabled: Boolean)

    fun applyLiveConnection(enabled: Boolean)

    fun canInstallPackages(): Boolean

    fun openInstallPermission()

    fun install(apk: File)
}

class AndroidSettingsPlatform(context: Context) : SettingsPlatform {
    private val app = context.applicationContext

    override fun notificationsAllowed(): Boolean = PostboxNotifier.permissionGranted(app)

    override fun applyBackgroundSync(enabled: Boolean) = PostboxSyncScheduler.apply(app, enabled)

    override fun applyLiveConnection(enabled: Boolean) = PostboxLiveSyncService.apply(app, enabled)

    override fun canInstallPackages(): Boolean = AppUpdater.canInstall(app)

    override fun openInstallPermission() {
        runCatching { app.startActivity(AppUpdater.installPermissionIntent(app)) }
    }

    override fun install(apk: File) {
        runCatching { app.startActivity(AppUpdater.installIntent(app, apk)) }
    }
}

class AppSettingsViewModel(
    private val settings: SyncSettings,
    private val updater: AppUpdater,
    private val platform: SettingsPlatform,
    private val versionName: String,
    private val updatesEnabled: Boolean,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val mutableState = MutableStateFlow(
        SettingsUiState(
            versionName = versionName,
            notificationsAllowed = platform.notificationsAllowed(),
            backgroundSync = settings.backgroundSync,
            liveConnection = settings.liveConnection,
            update = if (updatesEnabled) UpdateStatus.Idle else UpdateStatus.DebugBuild,
        ),
    )
    val state: StateFlow<SettingsUiState> = mutableState.asStateFlow()

    init {
        platform.applyBackgroundSync(settings.backgroundSync)
        if (settings.liveConnection) platform.applyLiveConnection(true)
        onCheckForUpdate()
    }

    fun actions(onAllowNotifications: () -> Unit): SettingsActions = SettingsActions(
        onAllowNotifications = onAllowNotifications,
        onToggleBackgroundSync = ::onToggleBackgroundSync,
        onToggleLiveConnection = ::onToggleLiveConnection,
        onCheckForUpdate = ::onCheckForUpdate,
        onInstallUpdate = ::onInstallUpdate,
    )

    fun refreshPermissions() {
        mutableState.update { it.copy(notificationsAllowed = platform.notificationsAllowed()) }
    }

    fun onToggleBackgroundSync(enabled: Boolean) {
        settings.backgroundSync = enabled
        platform.applyBackgroundSync(enabled)
        mutableState.update { it.copy(backgroundSync = enabled) }
    }

    fun onToggleLiveConnection(enabled: Boolean) {
        settings.liveConnection = enabled
        platform.applyLiveConnection(enabled)
        mutableState.update { it.copy(liveConnection = enabled) }
    }

    fun onCheckForUpdate() {
        if (!updatesEnabled || busy()) return
        setUpdate(UpdateStatus.Checking)
        viewModelScope.launch {
            val checked = withContext(io) { updater.check() }
            setUpdate(
                checked.fold(
                    onSuccess = { found -> found?.let { UpdateStatus.Available(it) } ?: UpdateStatus.UpToDate(versionName) },
                    onFailure = { UpdateStatus.Failed(it.message ?: "Could not check for updates") },
                ),
            )
        }
    }

    fun onInstallUpdate(manifest: UpdateManifest) {
        if (!updatesEnabled || mutableState.value.update is UpdateStatus.Downloading) return
        if (!platform.canInstallPackages()) {
            setUpdate(UpdateStatus.NeedsInstallPermission(manifest))
            platform.openInstallPermission()
            return
        }
        setUpdate(UpdateStatus.Downloading(manifest, 0f))
        viewModelScope.launch {
            val downloaded = withContext(io) {
                updater.download(manifest) { progress -> setUpdate(UpdateStatus.Downloading(manifest, progress)) }
            }
            downloaded.onSuccess { apk ->
                setUpdate(UpdateStatus.Available(manifest))
                platform.install(apk)
            }.onFailure { setUpdate(UpdateStatus.Failed(it.message ?: "Download failed", manifest)) }
        }
    }

    private fun busy(): Boolean = when (mutableState.value.update) {
        UpdateStatus.Checking, is UpdateStatus.Downloading -> true
        else -> false
    }

    private fun setUpdate(status: UpdateStatus) {
        mutableState.update { it.copy(update = status) }
    }
}
