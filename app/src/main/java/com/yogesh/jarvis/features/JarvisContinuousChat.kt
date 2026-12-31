package com.yogesh.jarvis.features

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import com.yogesh.jarvis.service.JarvisHandsService
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

object JarvisContinuousChat {
    private const val PREFS = "jarvis_ultra_prefs"
    private const val KEY_ENABLED = "continuous_chat_enabled"

    private val epoch = AtomicInteger(0)
    private val sessionPaused = AtomicBoolean(false)

    private val STOP_PHRASES = setOf(
        "bas", "bas karo", "bye", "bye jarvis", "ok bye", "okay bye",
        "good night", "chup", "chup ho jao", "shant ho jao", "ruko", "stop",
        "thank you bye", "thanks bye", "bas itna hi", "bus", "बस", "बाय", "चुप"
    )

    fun isEnabled(context: Context): Boolean {
        return try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)
        } catch (_: Throwable) {
            true
        }
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ENABLED, enabled)
                .apply()
        } catch (_: Throwable) {}
        if (!enabled) {
            epoch.incrementAndGet()
            sessionPaused.set(true)
        } else {
            sessionPaused.set(false)
        }
    }

    fun isStopPhrase(text: String): Boolean {
        val q = text.lowercase(Locale.ROOT).replace(Regex("""[^\p{L}\p{Nd}\s]"""), " ").replace(Regex("""\s+"""), " ").trim()
        return q in STOP_PHRASES
    }

    fun pauseCurrentSession() {
        epoch.incrementAndGet()
        sessionPaused.set(true)
    }

    fun onUserSpoke(spokenText: String) {
        epoch.incrementAndGet()
        if (isStopPhrase(spokenText)) {
            sessionPaused.set(true)
        } else {
            sessionPaused.set(false)
        }
    }

    private fun shouldSkipAutoListenForReply(replyText: String): Boolean {
        val r = replyText.lowercase(Locale.ROOT)
        val skipKeys = listOf(
            "spotify par", "youtube par", "chala raha hoon", "call laga raha",
            "camera khol", "photo click kar raha", "selfie click kar raha",
            "screen lock kar di", "khol raha hoon", "focus mode on",
            "continuous mode band", "jab zaroorat ho", "bye", "good night",
            "http 40", "http 429", "api key", "internet connection nahi"
        )
        return skipKeys.any { r.contains(it) }
    }

    fun scheduleAfterReply(
        context: Context,
        replyText: String,
        uiHandler: Handler,
        startMic: () -> Unit
    ) {
        val appCtx = context.applicationContext
        if (!isEnabled(appCtx) || sessionPaused.get() || !JarvisMasterControl.isEnabled(appCtx)) return
        if (replyText.isBlank() || shouldSkipAutoListenForReply(replyText)) return

        val myEpoch = epoch.incrementAndGet()
        Thread {
            try {
                // Estimate speech time + wait for ElevenLabs / TTS audio stream to finish cleanly
                val estMinWait = (replyText.length * 46L).coerceIn(1700L, 4200L)
                Thread.sleep(estMinWait)
                if (epoch.get() != myEpoch || sessionPaused.get()) return@Thread

                val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                var waited = 0
                while (am?.isMusicActive == true && waited < 7500) {
                    Thread.sleep(300L)
                    waited += 300
                    if (epoch.get() != myEpoch || sessionPaused.get()) return@Thread
                }

                Thread.sleep(450L)
                if (epoch.get() != myEpoch || sessionPaused.get()) return@Thread
                if (!JarvisMasterControl.isEnabled(appCtx) || !isEnabled(appCtx)) return@Thread

                // Only auto-open mic if user is still inside JARVIS app (don't hijack Instagram/YouTube/etc.)
                val curPkg = try { JarvisHandsService.instance?.getCurrentAppPackage() ?: "" } catch (_: Throwable) { "" }
                if (curPkg.isNotBlank() && curPkg != appCtx.packageName) return@Thread

                uiHandler.post {
                    if (epoch.get() == myEpoch && !sessionPaused.get()) {
                        try { startMic() } catch (_: Throwable) {}
                    }
                }
            } catch (_: Throwable) {}
        }.start()
    }
}
