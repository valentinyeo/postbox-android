package dev.postbox.android.sync

import android.content.Context
import android.content.SharedPreferences
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.postbox.android.data.PostboxGraph
import dev.postbox.android.data.PostboxRuntime
import dev.postbox.android.data.SyncReducer
import dev.postbox.android.data.ThemePreferences
import dev.postbox.android.notifications.NotificationLedger
import dev.postbox.android.notifications.NotificationSink
import dev.postbox.android.notifications.NotificationSync
import dev.postbox.android.notifications.PostboxNotifier
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class SyncSettings(private val prefs: SharedPreferences) {
    var backgroundSync: Boolean
        get() = prefs.getBoolean(KEY_BACKGROUND_SYNC, true)
        set(value) {
            prefs.edit().putBoolean(KEY_BACKGROUND_SYNC, value).apply()
        }

    var liveConnection: Boolean
        get() = prefs.getBoolean(KEY_LIVE_CONNECTION, false)
        set(value) {
            prefs.edit().putBoolean(KEY_LIVE_CONNECTION, value).apply()
        }

    companion object {
        private const val KEY_BACKGROUND_SYNC = "background_sync"
        private const val KEY_LIVE_CONNECTION = "live_connection"

        fun create(context: Context): SyncSettings =
            SyncSettings(context.getSharedPreferences(ThemePreferences.PREFS_NAME, Context.MODE_PRIVATE))
    }
}

enum class BackgroundSyncOutcome { Synced, NotConnected, Retry }

object BackgroundSync {
    suspend fun run(
        runtime: PostboxRuntime,
        ledger: NotificationLedger,
        sink: NotificationSink,
        clock: () -> Long = { System.currentTimeMillis() / 1000 },
    ): BackgroundSyncOutcome {
        val refreshed = runtime.refreshHub()
        refreshed.exceptionOrNull()?.let { error ->
            return if (SyncReducer.isFatal(error)) BackgroundSyncOutcome.NotConnected else BackgroundSyncOutcome.Retry
        }
        val notified = runtime.notificationLock.withLock {
            NotificationSync(runtime.repository, ledger, sink, clock).run()
        }
        return if (notified.isSuccess) BackgroundSyncOutcome.Synced else BackgroundSyncOutcome.Retry
    }
}

class PostboxSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        val outcome = BackgroundSync.run(
            runtime = PostboxGraph.runtime(app),
            ledger = NotificationLedger.create(app),
            sink = PostboxNotifier(app),
        )
        when (outcome) {
            BackgroundSyncOutcome.Synced, BackgroundSyncOutcome.NotConnected -> Result.success()
            BackgroundSyncOutcome.Retry -> Result.retry()
        }
    }
}

object PostboxSyncScheduler {
    const val UNIQUE_WORK = "postbox-background-sync"
    const val INTERVAL_MINUTES = 15L

    fun periodicRequest(): PeriodicWorkRequest =
        PeriodicWorkRequestBuilder<PostboxSyncWorker>(INTERVAL_MINUTES, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()

    fun apply(context: Context, enabled: Boolean) {
        val work = WorkManager.getInstance(context.applicationContext)
        if (enabled) {
            work.enqueueUniquePeriodicWork(UNIQUE_WORK, ExistingPeriodicWorkPolicy.KEEP, periodicRequest())
        } else {
            work.cancelUniqueWork(UNIQUE_WORK)
        }
    }
}
