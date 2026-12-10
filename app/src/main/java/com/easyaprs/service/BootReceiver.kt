package com.easyaprs.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.easyaprs.AppGraph

/**
 * After the phone restarts, offers to start the radio when "start after reboot" is on.
 * The radio needs the microphone, which Android does not allow an app to start on its own at boot,
 * so this posts a notification that starts it with one tap.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (AppGraph.settings.settings.value.autoStartOnBoot) AppGraph.notifier.startRadioPrompt()
    }
}
