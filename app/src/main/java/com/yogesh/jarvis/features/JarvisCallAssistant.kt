package com.yogesh.jarvis.features

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.Settings
import android.provider.Telephony
import android.speech.tts.TextToSpeech
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.yogesh.jarvis.JarvisMiniListenActivity
import com.yogesh.jarvis.MainActivity
import com.yogesh.jarvis.service.JarvisHandsService
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

object JarvisCallAssistant {
    private const val PREFS = "jarvis_call_assistant_prefs"
    private const val KEY_BUSY_MODE = "busy_mode_on"
    private const val KEY_PENDING_NUM = "pending_missed_num"
    private const val KEY_PENDING_NAME = "pending_missed_name"
    private const val KEY_PENDING_TIME = "pending_missed_time"
    private const val KEY_ACTIVE_NUM = "active_followup_num"
    private const val KEY_ACTIVE_NAME = "active_followup_name"
    private const val KEY_ACTIVE_TIME = "active_followup_time"
    private const val KEY_SUMMARIES = "call_summaries_json"
    private const val KEY_UNREAD_SUMMARY = "has_unread_summary"
    private const val BRIDGE_URL = "https://jarvis-cloud-bridge-9hu8.onrender.com/jarvis"
    private const val BRIDGE_TOKEN = "yogesh123"
    private const val CHANNEL_ID = "jarvis_call_summary_ch"

    @Volatile private var wasRinging = false
    @Volatile private var wasAnswered = false
    @Volatile private var lastIncomingNumber = ""
    @Volatile private var dynamicRegistered = false

    private val busyCallerIntroSent = mutableMapOf<String, Long>()
    private val busyCallerAiReplied = mutableMapOf<String, Int>()
    private var alertTts: TextToSpeech? = null

    fun ensureCallPermissions(activity: Activity) {
        try {
            val needed = mutableListOf(
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.READ_CALL_LOG,
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.CALL_PHONE,
                Manifest.permission.SEND_SMS,
                Manifest.permission.RECEIVE_SMS
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            val missing = needed.filter {
                ContextCompat.checkSelfPermission(activity, it) != PackageManager.PERMISSION_GRANTED
            }
            if (missing.isNotEmpty()) {
                ActivityCompat.requestPermissions(activity, missing.toTypedArray(), 512)
            }
        } catch (_: Throwable) {}
    }

    @SuppressLint("BatteryLife")
    fun requestIgnoreBatteryOptimizations(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return "Is Android version mein battery exemption ki zaroorat nahi hai."
        }
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            if (pm.isIgnoringBatteryOptimizations(context.packageName)) {
                "Battery optimization pehle se unrestricted hai Yogesh! Bas Recent Apps mein JARVIS ko Lock kar dena."
            } else {
                val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(i)
                "Background Battery Permission popup khol diya hai — Allow daba do!"
            }
        } catch (_: Throwable) {
            try {
                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                "Battery settings khol di hain, yahan JARVIS ko Unrestricted par set karo."
            } catch (_: Throwable) {
                "Phone Settings → Battery → JARVIS AI → Unrestricted on kar lo."
            }
        }
    }

    fun registerDynamicReceivers(context: Context) {
        if (dynamicRegistered) return
        dynamicRegistered = true
        val appCtx = context.applicationContext
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
            addAction(Telephony.Sms.Intents.SMS_RECEIVED_ACTION)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_USER_PRESENT -> onDeviceUnlocked(ctx)
                    TelephonyManager.ACTION_PHONE_STATE_CHANGED -> {
                        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
                        @Suppress("DEPRECATION")
                        val num = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER) ?: ""
                        onPhoneStateChanged(ctx, state, num)
                    }
                    Telephony.Sms.Intents.SMS_RECEIVED_ACTION -> handleIncomingSmsIntent(ctx, intent)
                }
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                appCtx.registerReceiver(receiver, filter)
            }
        } catch (_: Throwable) {
            dynamicRegistered = false
        }
    }

    fun isBusyMode(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_BUSY_MODE, false)

    fun setBusyMode(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_BUSY_MODE, enabled).apply()
        if (!enabled) busyCallerAiReplied.clear()
    }

    fun onPhoneStateChanged(context: Context, state: String, incomingNumber: String) {
        if (incomingNumber.isNotBlank()) lastIncomingNumber = incomingNumber
        when (state) {
            TelephonyManager.EXTRA_STATE_RINGING -> {
                wasRinging = true
                wasAnswered = false
            }
            TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                wasAnswered = true
            }
            TelephonyManager.EXTRA_STATE_IDLE -> {
                if (wasRinging && !wasAnswered) {
                    val savedNum = lastIncomingNumber
                    wasRinging = false
                    wasAnswered = false
                    lastIncomingNumber = ""
                    Handler(Looper.getMainLooper()).postDelayed({
                        processMissedCall(context.applicationContext, savedNum)
                    }, 1500L)
                } else {
                    wasRinging = false
                    wasAnswered = false
                    lastIncomingNumber = ""
                }
            }
        }
    }

    private fun processMissedCall(context: Context, initialNumber: String) {
        val number = initialNumber.ifBlank { fetchLatestMissedNumberFromLog(context) }
        if (number.isBlank()) return
        val name = resolveContactName(context, number)
        val now = System.currentTimeMillis()
        val timeStr = SimpleDateFormat("hh:mm a", Locale.US).format(Date(now))

        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        sp.edit()
            .putString(KEY_PENDING_NUM, number)
            .putString(KEY_PENDING_NAME, name)
            .putLong(KEY_PENDING_TIME, now)
            .apply()

        if (isBusyMode(context)) {
            val norm = normalizePhone(number)
            val lastSent = busyCallerIntroSent[norm] ?: 0L
            if (now - lastSent > 15 * 60 * 1000L && norm.length >= 10) {
                busyCallerIntroSent[norm] = now
                busyCallerAiReplied[norm] = 0
                val intro = "Namaste, main Yogesh ka AI Assistant JARVIS bol raha hoon. Yogesh abhi kaam mein busy hain. Jo bhi zaroori baat ho isi SMS par likh dijiye, main unhe summary bhej dunga."
                val sent = sendSms(context, number, intro)
                addSummaryEntry(
                    context,
                    "📞 $timeStr | $name ($number): Missed call aaya (Busy Mode ON). ${if (sent) "Auto-SMS bhej diya hai, reply ka intezar hai." else "SMS permission nahi thi, sirf missed call note kiya."}"
                )
            }
        } else {
            addSummaryEntry(context, "📞 $timeStr | $name ($number): Missed call aaya.")
        }
    }

    fun onDeviceUnlocked(context: Context) {
        val appCtx = context.applicationContext
        val sp = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val num = sp.getString(KEY_PENDING_NUM, "") ?: ""
        val name = sp.getString(KEY_PENDING_NAME, "") ?: ""
        val ts = sp.getLong(KEY_PENDING_TIME, 0L)

        if (num.isBlank() || (System.currentTimeMillis() - ts) > 12 * 60 * 60 * 1000L) return

        sp.edit()
            .remove(KEY_PENDING_NUM)
            .remove(KEY_PENDING_NAME)
            .putString(KEY_ACTIVE_NUM, num)
            .putString(KEY_ACTIVE_NAME, name.ifBlank { num })
            .putLong(KEY_ACTIVE_TIME, System.currentTimeMillis())
            .apply()

        val display = name.ifBlank { num }
        val promptLine = "Yogesh, $display ka missed call aaya tha. Call wapas karu ya rehne du?"

        Handler(Looper.getMainLooper()).postDelayed({
            speakQuick(appCtx, promptLine) {
                Handler(Looper.getMainLooper()).postDelayed({
                    try {
                        val launchCtx = JarvisHandsService.instance ?: appCtx
                        val i = Intent(launchCtx, JarvisMiniListenActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        }
                        launchCtx.startActivity(i)
                    } catch (_: Throwable) {}
                }, 400L)
            }
        }, 900L)
    }

    fun handleIncomingSmsIntent(context: Context, intent: Intent) {
        try {
            val msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
            if (msgs.isEmpty()) return
            val sender = msgs[0].originatingAddress ?: return
            val fullBody = msgs.joinToString("") { it.messageBody ?: "" }.trim()
            if (fullBody.isBlank()) return
            onIncomingSms(context.applicationContext, sender, fullBody)
        } catch (_: Throwable) {}
    }

    private fun onIncomingSms(context: Context, sender: String, body: String) {
        if (!isBusyMode(context)) return
        val norm = normalizePhone(sender)
        if (norm.length < 10) return
        val introTs = busyCallerIntroSent[norm] ?: return
        if (System.currentTimeMillis() - introTs > 45 * 60 * 1000L) return

        val callerName = resolveContactName(context, sender)
        val timeStr = SimpleDateFormat("hh:mm a", Locale.US).format(Date())

        thread(start = true) {
            try {
                val conn = (URL(BRIDGE_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 25000
                    readTimeout = 35000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("X-Jarvis-Token", BRIDGE_TOKEN)
                }
                val payload = JSONObject()
                    .put("token", BRIDGE_TOKEN)
                    .put("mode", "busy_reply")
                    .put("caller_name", callerName)
                    .put("command", body)
                    .toString()
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

                val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
                val respText = BufferedReader(InputStreamReader(stream)).use { it.readText() }
                val json = JSONObject(respText)
                val smsReply = json.optString("sms_reply", "").trim()
                val summary = json.optString("summary", body).trim()

                val count = busyCallerAiReplied[norm] ?: 0
                if (smsReply.isNotBlank() && count < 1) {
                    busyCallerAiReplied[norm] = count + 1
                    sendSms(context, sender, smsReply)
                }

                addSummaryEntry(context, "📝 $timeStr | $callerName: $summary (Msg: \"$body\")")
                showSummaryNotification(context, callerName, summary)
            } catch (_: Throwable) {
                addSummaryEntry(context, "📝 $timeStr | $callerName ne reply bheja: \"$body\"")
                showSummaryNotification(context, callerName, body)
            }
        }
    }

    fun hasActiveFollowup(context: Context): Boolean {
        val sp = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val num = sp.getString(KEY_ACTIVE_NUM, "") ?: ""
        val ts = sp.getLong(KEY_ACTIVE_TIME, 0L)
        return num.isNotBlank() && (System.currentTimeMillis() - ts) < 150_000L
    }

    fun getActiveFollowup(context: Context): Pair<String, String> {
        val sp = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return (sp.getString(KEY_ACTIVE_NAME, "") ?: "") to (sp.getString(KEY_ACTIVE_NUM, "") ?: "")
    }

    fun clearActiveFollowup(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY_ACTIVE_NUM).remove(KEY_ACTIVE_NAME).remove(KEY_ACTIVE_TIME).apply()
    }

    fun sendBusyIntroToActive(context: Context): String {
        val (name, num) = getActiveFollowup(context)
        clearActiveFollowup(context)
        if (num.isBlank()) return "Koi recent missed call number nahi mila."
        val norm = normalizePhone(num)
        busyCallerIntroSent[norm] = System.currentTimeMillis()
        busyCallerAiReplied[norm] = 0
        setBusyMode(context, true)
        val sent = sendSms(
            context, num,
            "Namaste, main Yogesh ka AI Assistant JARVIS bol raha hoon. Yogesh abhi kaam mein busy hain. Jo bhi zaroori baat ho isi SMS par likh dijiye, main unhe bata dunga."
        )
        return if (sent) "$name ko busy message bhej diya hai Yogesh! Unka reply aate hi summary chat mein aa jayegi."
        else "SMS permission nahi hai Yogesh, Settings mein JARVIS ko SMS permission allow karo."
    }

    fun findContactByName(context: Context, spokenName: String): Pair<String, String>? {
        val target = spokenName.trim().lowercase(Locale.ROOT)
        if (target.length < 2) return null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        var bestPartial: Pair<String, String>? = null
        try {
            val cursor = context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null, null, null
            )
            cursor?.use {
                while (it.moveToNext()) {
                    val name = it.getString(0)?.trim() ?: continue
                    val num = it.getString(1)?.trim() ?: continue
                    val low = name.lowercase(Locale.ROOT)
                    if (low == target) return name to num
                    if (bestPartial == null && (low.contains(target) || target.contains(low))) {
                        bestPartial = name to num
                    }
                }
            }
        } catch (_: Throwable) {}
        return bestPartial
    }

    @SuppressLint("MissingPermission")
    fun placeSim1Call(context: Context, number: String): Boolean {
        val cleanNum = number.filter { it.isDigit() || it == '+' }
        if (cleanNum.isBlank()) return false

        val hasCallPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val hasPhoneState = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        val uri = Uri.parse("tel:${Uri.encode(cleanNum)}")

        if (!hasCallPerm) {
            try {
                context.startActivity(Intent(Intent.ACTION_DIAL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Throwable) {}
            return false
        }

        var sim1Handle: PhoneAccountHandle? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && hasPhoneState) {
            try {
                val tm = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                val accounts = tm?.callCapablePhoneAccounts
                if (!accounts.isNullOrEmpty()) {
                    sim1Handle = accounts[0]
                }
            } catch (_: Throwable) {}
        }

        // Method 1: TelecomManager.placeCall directly on SIM 1 (skips dial pad & SIM picker)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && sim1Handle != null) {
            try {
                val tm = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                val extras = Bundle().apply {
                    putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, sim1Handle)
                }
                tm?.placeCall(uri, extras)
                return true
            } catch (_: Throwable) {}
        }

        // Method 2: ACTION_CALL with SIM 1 slot extras (Vivo/Android dual-SIM support)
        return try {
            val i = Intent(Intent.ACTION_CALL, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && sim1Handle != null) {
                    putExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, sim1Handle)
                }
                putExtra("com.android.phone.force.slot", true)
                putExtra("Cdma_Supp", true)
                putExtra("com.android.phone.extra.slot", 0)
                putExtra("simSlot", 0)
                putExtra("slot", 0)
                putExtra("slot_id", 0)
                putExtra("simnum", 1)
                putExtra("phone", 0)
                putExtra("extra_asus_dial_use_dualsim", 1)
            }
            context.startActivity(i)
            true
        } catch (_: Throwable) { false }
    }

    fun placeDirectCall(context: Context, number: String): Boolean = placeSim1Call(context, number)

    fun addSummaryEntry(context: Context, entry: String) {
        val sp = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val arr = try { JSONArray(sp.getString(KEY_SUMMARIES, "[]")) } catch (_: Throwable) { JSONArray() }
        val next = JSONArray()
        next.put(entry)
        for (i in 0 until minOf(arr.length(), 14)) {
            next.put(arr.getString(i))
        }
        sp.edit()
            .putString(KEY_SUMMARIES, next.toString())
            .putBoolean(KEY_UNREAD_SUMMARY, true)
            .apply()
    }

    fun getSummariesFormatted(context: Context): String {
        val sp = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        sp.edit().putBoolean(KEY_UNREAD_SUMMARY, false).apply()
        val arr = try { JSONArray(sp.getString(KEY_SUMMARIES, "[]")) } catch (_: Throwable) { JSONArray() }
        if (arr.length() == 0) {
            return "Abhi tak koi missed call ya Busy Mode summary record nahi hui hai Yogesh."
        }
        val sb = StringBuilder("📋 JARVIS Call & Busy Summary:\n\n")
        for (i in 0 until minOf(arr.length(), 8)) {
            sb.append("${i + 1}. ${arr.getString(i)}\n")
        }
        return sb.toString().trim()
    }

    private fun sendSms(context: Context, number: String, text: String): Boolean {
        return try {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
                return false
            }
            val smsManager: SmsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            }
            val parts = smsManager.divideMessage(text)
            if (parts.size > 1) {
                smsManager.sendMultipartTextMessage(number, null, parts, null, null)
            } else {
                smsManager.sendTextMessage(number, null, text, null, null)
            }
            true
        } catch (_: Throwable) { false }
    }

    private fun fetchLatestMissedNumberFromLog(context: Context): String {
        return try {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
                return ""
            }
            val cursor = context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE),
                "${CallLog.Calls.TYPE} = ?",
                arrayOf(CallLog.Calls.MISSED_TYPE.toString()),
                "${CallLog.Calls.DATE} DESC"
            )
            cursor?.use {
                if (it.moveToFirst()) {
                    val date = it.getLong(2)
                    if (System.currentTimeMillis() - date < 60_000L) {
                        return it.getString(0) ?: ""
                    }
                }
            }
            ""
        } catch (_: Throwable) { "" }
    }

    private fun resolveContactName(context: Context, number: String): String {
        return try {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                return number
            }
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
            val c = context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
            c?.use {
                if (it.moveToFirst()) {
                    val n = it.getString(0)
                    if (!n.isNullOrBlank()) return n
                }
            }
            number
        } catch (_: Throwable) { number }
    }

    private fun normalizePhone(num: String): String {
        val digits = num.filter { it.isDigit() }
        return if (digits.length > 10) digits.takeLast(10) else digits
    }

    private fun speakQuick(context: Context, text: String, onDone: () -> Unit) {
        try {
            var finished = false
            val finishOnce = {
                if (!finished) {
                    finished = true
                    onDone()
                }
            }
            Handler(Looper.getMainLooper()).postDelayed({ finishOnce() }, 5200L)
            alertTts?.shutdown()
            alertTts = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    try {
                        alertTts?.language = Locale("hi", "IN")
                        alertTts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                            override fun onStart(id: String?) {}
                            override fun onDone(id: String?) { finishOnce() }
                            @Deprecated("Deprecated")
                            override fun onError(id: String?) { finishOnce() }
                        })
                        alertTts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "missed_call_alert")
                    } catch (_: Throwable) { finishOnce() }
                } else finishOnce()
            }
        } catch (_: Throwable) { onDone() }
    }

    private fun showSummaryNotification(context: Context, callerName: String, summary: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(CHANNEL_ID, "JARVIS Call Summaries", NotificationManager.IMPORTANCE_HIGH)
                nm.createNotificationChannel(ch)
            }
            val openIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val pi = PendingIntent.getActivity(
                context, 515, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notif = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("📞 JARVIS Summary: $callerName")
                .setContentText(summary)
                .setStyle(NotificationCompat.BigTextStyle().bigText(summary))
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify((System.currentTimeMillis() % 10000).toInt(), notif)
        } catch (_: Throwable) {}
    }
}
