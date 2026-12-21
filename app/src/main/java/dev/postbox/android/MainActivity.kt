package dev.postbox.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.postbox.android.data.HubCredentialStore
import dev.postbox.android.data.NativePostboxRepository
import dev.postbox.android.data.ThemePreferences
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val viewModel: PostboxViewModel by viewModels {
        viewModelFactory {
            initializer {
                val context = applicationContext
                PostboxViewModel(
                    repository = NativePostboxRepository(context.getDatabasePath(DB_NAME).absolutePath),
                    credentials = HubCredentialStore.create(context),
                    themes = ThemePreferences.create(context),
                )
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { PostboxApp(viewModel) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.runLiveSync() }
        }
    }

    companion object {
        const val DB_NAME = "postbox.db"
    }
}
