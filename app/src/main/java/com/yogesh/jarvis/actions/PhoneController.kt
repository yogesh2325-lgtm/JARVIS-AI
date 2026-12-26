package com.yogesh.jarvis.actions

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.ContextCompat
import java.net.URLEncoder

class PhoneController(private val context: Context) {

    fun setFlashlight(turnOn: Boolean): String {
        return try {
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                cameraManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return "Is phone mein flashlight nahi mili."
            cameraManager.setTorchMode(cameraId, turnOn)
            if (turnOn) "Flashlight on kar di hai." else "Flashlight band kar di hai."
        } catch (e: Exception) {
            "Flashlight control nahi ho payi: ${e.localizedMessage}"
        }
    }

    fun adjustVolume(direction: String): String {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return when (direction) {
            "UP" -> {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
                "Volume badha diya hai."
            }
            "DOWN" -> {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
                "Volume kam kar diya hai."
            }
            "MUTE" -> {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                "Phone mute kar diya hai."
            }
            else -> "Volume adjust kar diya hai."
        }
    }

    fun getBatteryLevel(): Int {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    }

    fun getBatteryInfo(): String {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.isCharging
        val status = if (charging) "aur phone charge ho raha hai" else "aur charger connected nahi hai"
        return "Abhi battery $level percent hai, $status."
    }

    fun hasCallPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun callPhoneNumber(phoneNumber: String, label: String = ""): String {
        val digits = phoneNumber.replace(Regex("[^0-9+]"), "")
        if (digits.length < 3) return "Call karne ke liye valid number nahi mila."

        // Fix Indian 12-digit numbers (91xxxxxxxxxx -> +91xxxxxxxxxx) so carrier never rejects call
        val dialable = when {
            digits.startsWith("+") -> digits
            digits.length == 12 && digits.startsWith("91") -> "+$digits"
            else -> digits
        }

        return try {
            val uri = Uri.fromParts("tel", dialable, null)
            val action = if (hasCallPermission()) Intent.ACTION_CALL else Intent.ACTION_DIAL
            val intent = Intent(action, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            val targetText = label.ifBlank { dialable }
            if (action == Intent.ACTION_CALL) "$targetText ko call laga raha hoon."
            else "$targetText ka number dialer mein khol diya hai, Call dabao."
        } catch (_: Exception) {
            try {
                val fallback = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", dialable, null)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
                "${label.ifBlank { dialable }} ka dialer khol diya hai."
            } catch (_: Exception) {
                "Call dialer open nahi ho paya."
            }
        }
    }

    fun openCamera(): String {
        return try {
            val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Camera khol raha hoon."
        } catch (_: Exception) {
            "Camera nahi khul paya."
        }
    }

    fun openSettings(type: String): String {
        val intent = when (type) {
            "WIFI" -> Intent(Settings.Panel.ACTION_WIFI)
            "BLUETOOTH" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            else -> Intent(Settings.ACTION_SETTINGS)
        }.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

        return try {
            context.startActivity(intent)
            when (type) {
                "WIFI" -> "Wi-Fi panel khol diya hai."
                "BLUETOOTH" -> "Bluetooth settings khol di hai."
                else -> "Phone settings khol di hai."
            }
        } catch (_: Exception) {
            "Settings nahi khul payi."
        }
    }

    fun setTimer(minutes: Int): String {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, minutes * 60)
                putExtra(AlarmClock.EXTRA_MESSAGE, "JARVIS Timer")
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "$minutes minute ka timer set kar raha hoon."
        } catch (_: Exception) {
            "Timer app nahi mila."
        }
    }

    fun openAlarmApp(): String {
        return try {
            val intent = Intent(AlarmClock.ACTION_SHOW_ALARMS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Alarm khol raha hoon."
        } catch (_: Exception) {
            "Alarm app nahi khul paya."
        }
    }

    fun startStudyMode(minutes: Int = 25): String {
        try {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        } catch (_: Exception) {}
        setTimer(minutes)
        return "Study mode active! Media mute aur $minutes minute ka focus timer laga raha hoon."
    }

    fun startNightMode(): String {
        setFlashlight(false)
        try {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        } catch (_: Exception) {}
        return "Night mode on! Flashlight band aur volume mute kar diya hai. Good night Yogesh!"
    }

    fun searchInYouTube(query: String): String {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) return openAppByName("youtube")
        return try {
            val ytSearch = Intent(Intent.ACTION_SEARCH).apply {
                setPackage("com.google.android.youtube")
                putExtra("query", cleanQuery)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(ytSearch)
            } catch (_: Exception) {
                val encoded = URLEncoder.encode(cleanQuery, "UTF-8")
                val ytUrl = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$encoded")).apply {
                    setPackage("com.google.android.youtube")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    context.startActivity(ytUrl)
                } catch (_: Exception) {
                    val webFallback = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$encoded")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(webFallback)
                }
            }
            "YouTube par $cleanQuery search kar raha hoon."
        } catch (_: Exception) {
            "YouTube par search nahi ho paya."
        }
    }

    fun searchInChrome(query: String): String {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) return openAppByName("chrome")
        return try {
            val encoded = URLEncoder.encode(cleanQuery, "UTF-8")
            val url = "https://www.google.com/search?q=$encoded"
            val chromeIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                setPackage("com.android.chrome")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(chromeIntent)
            } catch (_: Exception) {
                val fallback = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
            }
            "Chrome par $cleanQuery search kar raha hoon."
        } catch (_: Exception) {
            "Chrome par search nahi ho paya."
        }
    }

    fun openAppByName(rawName: String): String {
        val hindiMap = mapOf(
            "युटुब" to "youtube", "यूट्यूब" to "youtube", "यूटुब" to "youtube", "यू ट्यूब" to "youtube",
            "इंस्टाग्राम" to "instagram", "इंस्टा" to "instagram",
            "व्हाट्सएप" to "whatsapp", "व्हाट्सऐप" to "whatsapp",
            "क्रोम" to "chrome", "गूगल" to "google",
            "टेलीग्राम" to "telegram", "स्पॉटिफाई" to "spotify",
            "गैलरी" to "gallery", "फोटो" to "photos", "कैलकुलेटर" to "calculator"
        )
        var target = rawName.lowercase().trim()
        hindiMap.forEach { (hi, en) ->
            if (target.contains(hi)) target = en
        }

        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(mainIntent, 0)

        val match = apps.firstOrNull { info ->
            val label = info.loadLabel(pm).toString().lowercase()
            label.contains(target) || target.contains(label)
        }

        return if (match != null) {
            val launchIntent = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                "${match.loadLabel(pm)} khol raha hoon."
            } else {
                "$rawName open nahi ho paya."
            }
        } else {
            "Phone mein $rawName app nahi mila."
        }
    }
}
