package com.yogesh.jarvis.features

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class JarvisReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            JarvisReminderManager.rescheduleAll(context)
            return
        }

        val id = intent.getIntExtra("REMINDER_ID", 101)
        val msg = intent.getStringExtra("REMINDER_MSG") ?: "Reminder ka time ho gaya hai!"
        JarvisReminderManager.markFired(context, id)

        // Show High-Priority Notification
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val chId = "jarvis_talking_reminders"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(chId, "JARVIS Talking Reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                    enableVibration(true)
                }
                nm.createNotificationChannel(ch)
            }
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(context, chId)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(context)
            }
            val notif = builder
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("⏰ JARVIS Reminder")
                .setContentText(msg)
                .setAutoCancel(true)
                .build()
            nm.notify(id, notif)
        } catch (_: Exception) {}

        // Speak Reminder Aloud via TTS
        val pending = goAsync()
        val done = AtomicBoolean(false)
        var tts: TextToSpeech? = null
        val handler = Handler(Looper.getMainLooper())
        val finishNow = Runnable {
            if (done.compareAndSet(false, true)) {
                try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
                try { pending.finish() } catch (_: Exception) {}
            }
        }
        handler.postDelayed(finishNow, 9200L)

        try {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    try {
                        tts?.language = Locale("hi", "IN")
                        tts?.setSpeechRate(1.0f)
                        tts?.speak("Yogesh, reminder hai! $msg", TextToSpeech.QUEUE_FLUSH, null, "j_rem_$id")
                        handler.postDelayed(finishNow, 6500L)
                    } catch (_: Exception) {
                        handler.post(finishNow)
                    }
                } else {
                    handler.post(finishNow)
                }
            }
        } catch (_: Exception) {
            handler.post(finishNow)
        }
    }
}
