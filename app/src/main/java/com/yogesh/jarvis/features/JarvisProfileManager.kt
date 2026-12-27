package com.yogesh.jarvis.features

import android.content.Context
import android.speech.tts.TextToSpeech

object JarvisProfileManager {
    private const val PREFS = "jarvis_ultra_prefs"

    @Volatile var cachedUserName: String = "Yogesh"
    @Volatile var cachedAiName: String = "J.A.R.V.I.S"

    fun refreshCache(context: Context) {
        cachedUserName = getUserName(context)
        cachedAiName = getAiName(context)
    }

    fun getUserName(context: Context): String {
        val v = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("custom_user_name", "Yogesh")?.trim()
        return if (v.isNullOrBlank()) "Yogesh" else v
    }

    fun getAiName(context: Context): String {
        val v = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("custom_ai_name", "J.A.R.V.I.S")?.trim()
        return if (v.isNullOrBlank()) "J.A.R.V.I.S" else v
    }

    fun getFooterCredit(context: Context): String {
        val v = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("custom_footer_credit", "MADE BY YOGESH")?.trim()
        return if (v.isNullOrBlank()) "MADE BY ${getUserName(context).uppercase()}" else v
    }

    fun saveProfile(context: Context, userName: String, aiName: String, footer: String) {
        val u = userName.trim().ifBlank { "Yogesh" }
        val a = aiName.trim().ifBlank { "J.A.R.V.I.S" }
        val f = footer.trim().ifBlank { "MADE BY ${u.uppercase()}" }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("custom_user_name", u)
            .putString("custom_ai_name", a)
            .putString("custom_footer_credit", f)
            .apply()
        cachedUserName = u
        cachedAiName = a
    }

    fun isBestFriendIdleEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("best_friend_idle_on", true)
    }

    fun setBestFriendIdleEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("best_friend_idle_on", enabled)
            .apply()
    }

    fun getVoiceSpeed(context: Context): Float {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getFloat("custom_voice_speed", 1.06f).coerceIn(0.65f, 1.6f)
    }

    fun getVoicePitch(context: Context): Float {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getFloat("custom_voice_pitch", 1.0f).coerceIn(0.6f, 1.5f)
    }

    fun saveVoiceTuning(context: Context, speed: Float, pitch: Float) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat("custom_voice_speed", speed.coerceIn(0.65f, 1.6f))
            .putFloat("custom_voice_pitch", pitch.coerceIn(0.6f, 1.5f))
            .putBoolean("custom_voice_tuned", true)
            .apply()
    }

    fun applyCustomSpeedPitch(context: Context, tts: TextToSpeech?) {
        if (tts == null) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean("custom_voice_tuned", false)) {
            try {
                tts.setSpeechRate(getVoiceSpeed(context))
                tts.setPitch(getVoicePitch(context))
            } catch (_: Exception) {}
        }
    }
}
