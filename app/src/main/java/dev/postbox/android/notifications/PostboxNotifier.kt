package dev.postbox.android.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import dev.postbox.android.R
import dev.postbox.android.data.ThreadHelpers

class PostboxNotifier(context: Context) : NotificationSink {
    private val context = context.applicationContext

    override fun post(notification: ChatNotification, quiet: Boolean): Boolean {
        if (notification.lines.isEmpty()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return false
        ensureChannels(context)
        return try {
            manager.notify(notification.key.notificationId, build(notification, quiet))
            true
        } catch (denied: SecurityException) {
            false
        }
    }

    override fun cancel(key: ChatKey) {
        NotificationManagerCompat.from(context).cancel(key.notificationId)
    }

    fun build(notification: ChatNotification, quiet: Boolean = false): Notification {
        val key = notification.key
        val me = Person.Builder().setKey(ME_KEY).setName("You").build()
        val style = NotificationCompat.MessagingStyle(me)
            .setConversationTitle(notification.title)
            .setGroupConversation(notification.isGroup)
        notification.lines.forEach { line ->
            val sender = if (line.fromMe) null else Person.Builder().setKey(line.senderKey).setName(line.senderName).build()
            style.addMessage(NotificationCompat.MessagingStyle.Message(line.text, line.timeMillis, sender))
        }
        val last = notification.lines.last()
        return NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat_postbox)
            .setContentTitle(notification.title)
            .setContentText(last.text)
            .setSubText(notification.subText)
            .setStyle(style)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setWhen(last.timeMillis)
            .setShowWhen(true)
            .setNumber(notification.unreadCount)
            .setAutoCancel(true)
            .setOnlyAlertOnce(quiet)
            .setContentIntent(openIntent(key))
            .addAction(replyAction(key, notification.latestIncomingId))
            .addAction(markReadAction(key, notification.latestIncomingId))
            .build()
    }

    private fun openIntent(key: ChatKey): PendingIntent = PendingIntent.getActivity(
        context,
        key.notificationId,
        ChatDeepLink.intent(context, key),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun replyAction(key: ChatKey, latestIncomingId: String?): NotificationCompat.Action {
        val input = RemoteInput.Builder(KEY_REPLY_TEXT).setLabel("Reply").build()
        val intent = key.writeTo(Intent(context, DirectReplyReceiver::class.java).setAction(ACTION_REPLY))
            .putExtra(EXTRA_CLIENT_ID, ThreadHelpers.newClientId())
            .putExtra(EXTRA_LATEST_MSG_ID, latestIncomingId)
        val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pending = PendingIntent.getBroadcast(
            context,
            key.notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or mutable,
        )
        return NotificationCompat.Action.Builder(R.drawable.ic_stat_postbox, ACTION_REPLY_LABEL, pending)
            .addRemoteInput(input)
            .setAllowGeneratedReplies(true)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .build()
    }

    private fun markReadAction(key: ChatKey, latestIncomingId: String?): NotificationCompat.Action {
        val intent = key.writeTo(Intent(context, MarkReadReceiver::class.java).setAction(ACTION_MARK_READ))
            .putExtra(EXTRA_LATEST_MSG_ID, latestIncomingId)
        val pending = PendingIntent.getBroadcast(
            context,
            key.notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Action.Builder(R.drawable.ic_stat_postbox, ACTION_MARK_READ_LABEL, pending)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()
    }

    companion object {
        const val CHANNEL_MESSAGES = "postbox_messages"
        const val CHANNEL_LIVE = "postbox_live"
        const val KEY_REPLY_TEXT = "postbox_reply_text"
        const val ACTION_REPLY = "dev.postbox.android.action.REPLY"
        const val ACTION_MARK_READ = "dev.postbox.android.action.MARK_READ"
        const val ACTION_REPLY_LABEL = "Reply"
        const val ACTION_MARK_READ_LABEL = "Mark as read"
        const val EXTRA_CLIENT_ID = "client_id"
        const val EXTRA_LATEST_MSG_ID = "latest_msg_id"
        const val LIVE_NOTIFICATION_ID = 0x504F5354
        private const val ME_KEY = "me"

        fun runtimePermissionGranted(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

        fun permissionGranted(context: Context): Boolean =
            runtimePermissionGranted(context) && NotificationManagerCompat.from(context).areNotificationsEnabled()

        fun ensureChannels(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val messages = NotificationChannel(CHANNEL_MESSAGES, "Messages", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "New WhatsApp, Slack, Telegram and Signal messages"
            }
            val live = NotificationChannel(CHANNEL_LIVE, "Live connection", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Shown while Postbox keeps a live Hub connection"
                setShowBadge(false)
            }
            manager.createNotificationChannels(listOf(messages, live))
        }

        fun liveNotification(context: Context): Notification =
            NotificationCompat.Builder(context, CHANNEL_LIVE)
                .setSmallIcon(R.drawable.ic_stat_postbox)
                .setContentTitle("Postbox is connected")
                .setContentText("Live sync with your Hub is on")
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setOngoing(true)
                .setShowWhen(false)
                .setContentIntent(
                    PendingIntent.getActivity(
                        context,
                        LIVE_NOTIFICATION_ID,
                        context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent(),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
                .build()
    }
}
