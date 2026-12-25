package dev.postbox.android.sync

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import dev.postbox.android.data.PostboxGraph
import dev.postbox.android.data.SseSyncCoordinator
import dev.postbox.android.notifications.NotificationLedger
import dev.postbox.android.notifications.NotificationSync
import dev.postbox.android.notifications.PostboxNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

class PostboxLiveSyncService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val promoted = promote()
        if (!promoted || !SyncSettings.create(this).liveConnection) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (job?.isActive != true) job = scope.launch { runLive() }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun promote(): Boolean = runCatching {
        PostboxNotifier.ensureChannels(this)
        val notification = PostboxNotifier.liveNotification(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                PostboxNotifier.LIVE_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING,
            )
        } else {
            startForeground(PostboxNotifier.LIVE_NOTIFICATION_ID, notification)
        }
    }.isSuccess

    private suspend fun runLive() {
        val runtime = PostboxGraph.runtime(applicationContext)
        if (runtime.ensureHub().isFailure) {
            stopSelf()
            return
        }
        val notifications = NotificationSync(
            runtime.repository,
            NotificationLedger.create(applicationContext),
            PostboxNotifier(applicationContext),
        )
        SseSyncCoordinator(
            repository = runtime.repository,
            onChanged = { runtime.notificationLock.withLock { notifications.run() } },
            onStatus = {},
        ).run()
        stopSelf()
    }

    companion object {
        fun apply(context: Context, enabled: Boolean) {
            val intent = Intent(context, PostboxLiveSyncService::class.java)
            if (enabled) {
                runCatching { ContextCompat.startForegroundService(context, intent) }
            } else {
                context.stopService(intent)
            }
        }
    }
}
