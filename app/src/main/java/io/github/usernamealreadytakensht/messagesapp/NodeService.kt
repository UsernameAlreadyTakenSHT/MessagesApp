package io.github.usernamealreadytakensht.messagesapp

import kotlinx.coroutines.flow.drop
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Keeps the app alive while it is off screen, so that this device stays reachable and messages
 * arrive. Android only lets a process run on in the background if it says so with a permanent
 * notification, which is this service's; it also announces the messages that come in meanwhile.
 *
 * The network itself belongs to [MessagesApplication]: the service only holds the process up.
 */
class NodeService : Service() {
    private val app get() = application as MessagesApplication
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private var watching: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        nameChannels()
        // Locked with a PIN or password and not opened since the app started: nothing it
        // stores can be read, so nothing can be received. The notification says so.
        val sealed = !app.lock.unsealed.value
        val running = running(sealed)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(RUNNING_ID, running, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
            } else {
                startForeground(RUNNING_ID, running)
            }
        } catch (e: RuntimeException) {
            // Android refuses when the app is not allowed to go on from where it stands.
            Log.w(TAG, "Cannot stay in the background", e)
            stopSelf()
            return
        }
        watching = app.scope.launch {
            // Passing for something else, or no longer: said under that name from then on.
            launch {
                app.disguise.drop(1).collect {
                    nameChannels()
                    notifications.notify(RUNNING_ID, running(!app.lock.unsealed.value))
                }
            }
            if (sealed) {
                app.lock.unsealed.first { it }
                notifications.notify(RUNNING_ID, running(sealed = false))
            }
            launch { announceRequests() }
            announceIncoming()
        }
    }

    /** Whether the app passes for something else, which its notifications then say nothing against. */
    private val plain get() = app.disguise.value != Disguise.NONE

    private val smallIcon get() = if (plain) R.drawable.ic_notification_plain else R.drawable.ic_notification

    /** Names the two sorts of notifications, as the phone's settings list them. A name can change; the rest stays. */
    private fun nameChannels() {
        notifications.createNotificationChannel(
            NotificationChannel(
                CHANNEL_RUNNING,
                getString(if (plain) R.string.channel_plain_running else R.string.channel_running),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { setShowBadge(false) }
        )
        notifications.createNotificationChannel(
            NotificationChannel(
                CHANNEL_MESSAGES,
                getString(if (plain) R.string.channel_plain_messages else R.string.channel_messages),
                NotificationManager.IMPORTANCE_HIGH,
            )
        )
    }

    private fun running(sealed: Boolean): Notification {
        val name = getString(app.disguise.value.label)
        val text = when {
            plain -> R.string.running_plain_text
            sealed -> R.string.running_locked_text
            else -> R.string.running_text
        }
        return Notification.Builder(this, CHANNEL_RUNNING)
            .setSmallIcon(smallIcon)
            .setContentTitle(getString(if (sealed) R.string.lock_title else R.string.running_title, name))
            .setContentText(getString(text))
            .setContentIntent(openApp())
            .setOngoing(true)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // No intent: Android brought the service back after ending the process. Nothing runs yet.
        if (intent == null) app.startTransports()
        return START_STICKY
    }

    override fun onDestroy() {
        watching?.cancel()
        super.onDestroy()
    }

    /** Shows a notification for each message that arrives while the app is off screen. */
    private suspend fun announceIncoming() {
        var known: Set<Pair<String, String>>? = null
        app.node.messages.collect { all ->
            // Told apart one by one: counting them would miss one that arrives as another goes.
            val received = HashSet<Pair<String, String>>()
            for ((peerId, messages) in all) for (message in messages) if (!message.outgoing) received += peerId to message.id
            // What was already there when the service started is not news.
            val before = known
            known = received
            if (before == null || app.isVisible) return@collect
            if (app.messageNotifications.value == MessageNotifications.OFF) return@collect
            if (received.any { it !in before }) announce()
        }
    }

    /** Shows a notification when someone new asks to be a contact while the app is off screen. */
    private suspend fun announceRequests() {
        var known: Set<String>? = null
        app.node.peers.collect { peers ->
            val asking = peers.values.filter { it.isRequest }.map { it.id }.toSet()
            val before = known
            known = asking
            if (before == null || app.isVisible) return@collect
            if (app.messageNotifications.value == MessageNotifications.OFF) return@collect
            if ((asking - before).isNotEmpty()) announce(R.string.new_request)
        }
    }

    /**
     * Says that a message arrived, and nothing more: neither who wrote nor what, which anyone
     * holding the phone could read on a locked screen. One notification stands for them all.
     */
    private fun announce(text: Int = R.string.new_message) {
        val notification = Notification.Builder(this, CHANNEL_MESSAGES)
            .setSmallIcon(smallIcon)
            .setContentTitle(getString(app.disguise.value.label))
            .setContentText(getString(if (plain) R.string.new_plain else text))
            .setShowWhen(true)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()
        // Without the permission Android simply drops it.
        notifications.notify(MESSAGE_ID, notification)
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, AppActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        private const val TAG = "NodeService"
        private const val CHANNEL_RUNNING = "running"
        private const val CHANNEL_MESSAGES = "messages"
        private const val RUNNING_ID = 1
        private const val MESSAGE_ID = 2

        /** Starts the service; to be called while the app is on screen, when Android allows it. */
        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, NodeService::class.java))
            } catch (e: RuntimeException) {
                Log.w(TAG, "Cannot start the service", e)
            }
        }

        /** Removes the message notifications: the user is looking at the app. */
        fun clearMessages(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.cancel(MESSAGE_ID)
        }
    }
}
