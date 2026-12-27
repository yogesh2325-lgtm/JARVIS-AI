package com.yogesh.jarvis.service

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class JarvisNotificationService : NotificationListenerService() {

    companion object {
        @Volatile var lastSender: String = ""
        @Volatile var lastText: String = ""
        @Volatile var lastAppLabel: String = ""
        @Volatile private var lastReplyIntent: PendingIntent? = null
        @Volatile private var lastRemoteInput: RemoteInput? = null
        @Volatile private var lastSpokenKey: String = ""
        @Volatile private var lastSpokenTime: Long = 0L

        fun isPermissionGranted(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            return enabled.contains(context.packageName)
        }

        fun isReaderOn(context: Context): Boolean {
            return context.getSharedPreferences("jarvis_ultra_prefs", Context.MODE_PRIVATE)
                .getBoolean("notif_reader_enabled", false)
        }

        fun setReaderOn(context: Context, enabled: Boolean) {
            context.getSharedPreferences("jarvis_ultra_prefs", Context.MODE_PRIVATE)
                .edit().putBoolean("notif_reader_enabled", enabled).apply()
        }

        fun replyToLast(context: Context, replyText: String): Pair<Boolean, String> {
            val pi = lastReplyIntent
            val ri = lastRemoteInput
            if (pi == null || ri == null || lastSender.isBlank()) {
                return false to "Abhi koi reply karne layak recent message nahi mila."
            }
            return try {
                val fillIntent = Intent()
                val bundle = Bundle().apply { putCharSequence(ri.resultKey, replyText) }
                RemoteInput.addResultsToIntent(arrayOf(ri), fillIntent, bundle)
                pi.send(context, 0, fillIntent)
                true to "$lastSender ko reply bhej diya hai:$replyText"
            } catch (_: Exception) {
                false to "Notification se direct reply nahi ja paya."
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        com.yogesh.jarvis.features.JarvisNotificationReplyManager.captureNotification(sbn)
        if (sbn == null) return
        val pkg = sbn.packageName?.lowercase() ?: return
        val isMessagingApp = pkg.contains("whatsapp") || pkg.contains("messaging") || pkg.contains("mms") || pkg.contains("sms")
        if (!isMessagingApp) return

        val notif = sbn.notification ?: return
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = notif.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: ""
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim() ?: ""
        if (title.isBlank() || text.isBlank()) return
        if (text.contains("new messages", true) || text.contains("checking for", true)) return

        val appLabel = if (pkg.contains("whatsapp")) "WhatsApp" else "SMS"
        lastSender = title
        lastText = text
        lastAppLabel = appLabel

        // Capture RemoteInput for instant voice reply
        notif.actions?.forEach { action ->
            val ri = action.remoteInputs?.firstOrNull()
            if (ri != null && action.actionIntent != null) {
                lastRemoteInput = ri
                lastReplyIntent = action.actionIntent
            }
        }

        if (!isReaderOn(this)) return

        val dedupeKey = "$title|$text"
        val now = System.currentTimeMillis()
        if (dedupeKey == lastSpokenKey && (now - lastSpokenTime) < 4000L) return
        lastSpokenKey = dedupeKey
        lastSpokenTime = now

        val spoken = "$title ka $appLabel message aaya hai:$text"
        val svc = Intent(this, JarvisOverlayService::class.java).apply {
            action = JarvisOverlayService.ACTION_SPEAK_NOTIF
            putExtra("NOTIF_TEXT", spoken)
        }
        try {
            if (JarvisOverlayService.isRunning) {
                startService(svc)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svc)
            } else {
                startService(svc)
            }
        } catch (_: Exception) {}
    }
}
