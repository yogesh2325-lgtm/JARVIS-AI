package com.yogesh.jarvis.features

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.telephony.TelephonyManager

class JarvisCallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            TelephonyManager.ACTION_PHONE_STATE_CHANGED -> {
                val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
                @Suppress("DEPRECATION")
                val num = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER) ?: ""
                JarvisCallAssistant.onPhoneStateChanged(context, state, num)
            }
            Telephony.Sms.Intents.SMS_RECEIVED_ACTION -> {
                JarvisCallAssistant.handleIncomingSmsIntent(context, intent)
            }
            Intent.ACTION_USER_PRESENT -> {
                JarvisCallAssistant.onDeviceUnlocked(context)
            }
        }
    }
}
