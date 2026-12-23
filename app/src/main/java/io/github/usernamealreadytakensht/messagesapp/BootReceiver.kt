package io.github.usernamealreadytakensht.messagesapp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts the app with the phone, for someone who asked for it in the options. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        (context.applicationContext as MessagesApplication).onBoot()
    }
}
