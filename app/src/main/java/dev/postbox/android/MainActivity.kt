package dev.postbox.android

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.postbox.android.data.HubCredentialStore
import dev.postbox.android.data.PostboxGraph
import dev.postbox.android.data.ThemePreferences
import dev.postbox.android.notifications.ChatDeepLink
import dev.postbox.android.notifications.PostboxNotifier
import dev.postbox.android.sync.SyncSettings
import dev.postbox.android.update.AppUpdater
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val viewModel: PostboxViewModel by viewModels {
        viewModelFactory {
            initializer {
                val context = applicationContext
                PostboxViewModel(
                    repository = PostboxGraph.runtime(context).repository,
                    credentials = HubCredentialStore.create(context),
                    themes = ThemePreferences.create(context),
                )
            }
        }
    }

    private val settingsViewModel: AppSettingsViewModel by viewModels {
        viewModelFactory {
            initializer {
                val context = applicationContext
                AppSettingsViewModel(
                    settings = SyncSettings.create(context),
                    updater = AppUpdater(
                        cacheDir = context.cacheDir,
                        currentVersionCode = BuildConfig.VERSION_CODE.toLong(),
                        manifestUrl = BuildConfig.UPDATE_MANIFEST_URL,
                    ),
                    platform = AndroidSettingsPlatform(context),
                    versionName = BuildConfig.VERSION_NAME,
                    updatesEnabled = !BuildConfig.DEBUG,
                )
            }
        }
    }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            settingsViewModel.refreshPermissions()
            if (!granted && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
                openNotificationSettings()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        PostboxNotifier.ensureChannels(this)
        setContent {
            val settings by settingsViewModel.state.collectAsState()
            val settingsActions = remember(settingsViewModel) {
                settingsViewModel.actions(onAllowNotifications = ::requestNotifications)
            }
            PostboxApp(viewModel, settings, settingsActions)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.runLiveSync() }
        }
        if (savedInstanceState == null) openDeepLink(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openDeepLink(intent)
    }

    override fun onResume() {
        super.onResume()
        settingsViewModel.refreshPermissions()
    }

    private fun openDeepLink(intent: Intent?) {
        ChatDeepLink.fromIntent(intent)?.let(viewModel::onOpenDeepLink)
    }

    private fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !PostboxNotifier.runtimePermissionGranted(this)) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            openNotificationSettings()
        }
    }

    private fun openNotificationSettings() {
        val settings = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        runCatching { startActivity(settings) }
    }
}
