package com.easyaprs.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.easyaprs.MainActivity
import com.easyaprs.R

/** User-facing notifications other than the foreground-service one. */
class Notifier(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)

    /** The conversation currently on screen while the app is in the foreground, if any. */
    @Volatile
    var visibleConversation: String? = null

    fun contactHeard(callsign: String, title: String, text: String) {
        if (!allowed()) return
        ensureChannel(CHANNEL_CONTACTS, "Contacts on the air", NotificationManager.IMPORTANCE_DEFAULT)
        val notification = NotificationCompat.Builder(context, CHANNEL_CONTACTS)
            .setSmallIcon(R.drawable.ic_stat_radio)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openApp(null))
            .build()
        // One notification per contact: a newer one replaces the older.
        post(CONTACT_ID_BASE + idFor(callsign), notification)
    }

    /**
     * Shows the unread messages from [peer] ([texts], oldest first) as one notification per conversation.
     * Nothing is shown while that conversation is open on screen.
     */
    fun messagesReceived(peer: String, title: String, texts: List<String>) {
        if (texts.isEmpty() || !allowed() || visibleConversation == peer) return
        ensureChannel(CHANNEL_MESSAGES, "Messages", NotificationManager.IMPORTANCE_HIGH)
        val builder = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_stat_radio)
            .setContentTitle(title)
            .setContentText(texts.last())
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openApp(peer))
        if (texts.size > 1) {
            builder.setNumber(texts.size)
            builder.setStyle(
                NotificationCompat.InboxStyle()
                    .setSummaryText("${texts.size} new messages")
                    .also { style -> texts.takeLast(6).forEach { style.addLine(it) } },
            )
        } else {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(texts.last()))
        }
        post(MESSAGE_ID_BASE + idFor(peer), builder.build())
    }

    /**
     * Shown after the phone restarts when "start after reboot" is on. Android doesn't let an app turn on
     * the microphone by itself at boot, so one tap on this starts the radio.
     */
    fun startRadioPrompt() {
        if (!allowed()) return
        ensureChannel(CHANNEL_AUTOSTART, "Start radio after restart", NotificationManager.IMPORTANCE_HIGH)
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_START_RADIO, true)
        val pending = PendingIntent.getActivity(context, START_PROMPT_ID, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, CHANNEL_AUTOSTART)
            .setSmallIcon(R.drawable.ic_stat_radio)
            .setContentTitle("Start EasyAPRS radio")
            .setContentText("The phone restarted. Tap to start the radio.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        post(START_PROMPT_ID, notification)
    }

    fun cancelStartRadioPrompt() = manager.cancel(START_PROMPT_ID)

    /** A request arrived on the public emergency page and waits for the operator's approval. */
    fun emsRequest(emergency: Boolean, title: String, text: String, pending: Int) {
        if (!allowed()) return
        ensureChannel(CHANNEL_EMS, "Emergency message requests", NotificationManager.IMPORTANCE_HIGH)
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_OPEN_EMS, true)
        val pendingIntent = PendingIntent.getActivity(context, EMS_ID, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(context, CHANNEL_EMS)
            .setSmallIcon(R.drawable.ic_stat_radio)
            .setContentTitle(if (emergency) "EMERGENCY: $title" else title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSubText(if (pending > 1) "$pending waiting for approval" else null)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        post(EMS_ID, notification)
    }

    fun cancelEms() = manager.cancel(EMS_ID)

    /** Callers check [allowed] first; the catch covers the permission being revoked in between. */
    @SuppressLint("MissingPermission")
    private fun post(id: Int, notification: Notification) {
        try {
            manager.notify(id, notification)
        } catch (e: SecurityException) {
            Log.w("EasyAPRS", "Notification permission missing", e)
        }
    }

    fun cancelMessages(peer: String) {
        manager.cancel(MESSAGE_ID_BASE + idFor(peer))
    }

    private fun allowed(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun ensureChannel(id: String, name: String, importance: Int) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(id) == null) nm.createNotificationChannel(NotificationChannel(id, name, importance))
    }

    private fun openApp(peer: String?): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (peer != null) intent.putExtra(EXTRA_OPEN_CONVERSATION, peer)
        return PendingIntent.getActivity(
            context,
            if (peer != null) idFor(peer) else 0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun idFor(callsign: String) = callsign.hashCode() and 0xFFFF

    companion object {
        const val EXTRA_OPEN_CONVERSATION = "com.easyaprs.OPEN_CONVERSATION"
        const val EXTRA_START_RADIO = "com.easyaprs.START_RADIO"
        const val EXTRA_OPEN_EMS = "com.easyaprs.OPEN_EMS"
        private const val CHANNEL_EMS = "ems"
        private const val EMS_ID = 400_000
        private const val CHANNEL_AUTOSTART = "autostart"
        private const val START_PROMPT_ID = 300_000
        private const val CHANNEL_CONTACTS = "contacts"
        private const val CHANNEL_MESSAGES = "messages"
        private const val CONTACT_ID_BASE = 100_000
        private const val MESSAGE_ID_BASE = 200_000
    }
}
