package com.yogesh.jarvis.features

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import java.util.Locale

object JarvisMasterRouter {

    fun tryHandle(context: Context, spokenText: String, onReply: (String) -> Unit): Boolean {
        return try {
            val raw = spokenText.trim()
            if (raw.isEmpty()) return false
            val q = raw.lowercase(Locale.ROOT)
            val trackedReply: (String) -> Unit = { msg ->
                JarvisConversationMemory.recordTurn(raw, msg)
                onReply(msg)
            }

            // 1. Instant Zero-Latency Local Controls (Stop Agent / Missed Call Reply / Diagnostics)
            if (JarvisUniversalAgent.handleStopIfRunning(q, trackedReply)) return true
            if (JarvisNextLevelSuite.tryHandleFast(context, raw, trackedReply)) return true
            if (JarvisDeviceStatsHelper.tryHandle(context, raw, trackedReply)) return true
            if (JarvisCameraHelper.tryHandleOffline(context, raw, trackedReply)) return true
            if (JarvisWhatsAppLocalActions.tryHandle(context, raw, trackedReply)) return true
            if (JarvisShizukuCommands.tryHandle(context, q, trackedReply)) return true

            if (JarvisCallAssistant.hasActiveFollowup(context)) {
                val (cName, cNum) = JarvisCallAssistant.getActiveFollowup(context)
                if (hasAny(q, "haan", "ha ", "han", "yes", "call karo", "kar do", "kardo", "laga do", "wapas call", "हाँ", "कॉल करो")) {
                    JarvisCallAssistant.clearActiveFollowup(context)
                    val ok = JarvisCallAssistant.placeSim1Call(context, cNum)
                    trackedReply(if (ok) "Theek hai Yogesh, SIM 1 se $cName ko direct call laga raha hoon!" else "Phone permission allow karo taaki direct call lage.")
                    return true
                }
                if (hasAny(q, "rehne do", "rahne do", "nahi", "nhi", "mat karo", "no", "cancel", "chhodo", "रहने दो", "नहीं")) {
                    JarvisCallAssistant.clearActiveFollowup(context)
                    trackedReply("Theek hai Yogesh, $cName ko call nahi kar raha hoon.")
                    return true
                }
                if (hasAny(q, "busy", "kaam kar", "message bhej", "baat karo")) {
                    trackedReply(JarvisCallAssistant.sendBusyIntroToActive(context))
                    return true
                }
            }

            if (q.contains("crash report") || q.contains("last crash")) {
                val log = JarvisCrashGuard.getLastCrash(context)
                trackedReply(if (log.isBlank()) "Koi naya crash record nahi hua hai Yogesh!" else "Last crash log:\n$log")
                return true
            }
            if (hasAny(q, "call summary", "missed call", "kiska call aaya", "kisne call kiya", "summary dikhao")) {
                trackedReply(JarvisCallAssistant.getSummariesFormatted(context))
                return true
            }
            if (hasAny(q, "background permission", "battery optimization", "permission fix")) {
                trackedReply(JarvisCallAssistant.requestIgnoreBatteryOptimizations(context))
                return true
            }

            // 2. EVERYTHING ELSE -> TRUE AI BRAIN ORCHESTRATOR (Analyzes intent + multi-step actions!)
            JarvisBrainExecutor.handleWithBrain(context, raw, trackedReply) {
                tryOfflineFallback(context, raw, q, trackedReply)
            }
            true
        } catch (e: Throwable) {
            trackedReply("Command chalate waqt error aaya (${e.javaClass.simpleName}). Dobara bolo Yogesh!")
            true
        }
    }

    private fun tryOfflineFallback(context: Context, raw: String, q: String, onReply: (String) -> Unit): Boolean {
        if (JarvisCameraHelper.tryHandleOffline(context, raw, onReply)) return true
        if (JarvisIncognitoBrowser.tryHandle(context, raw, onReply)) return true
        if (JarvisYouTubeCommenter.tryHandle(context, raw, onReply)) return true

        if (hasAny(q, "torch", "flashlight", "टॉर्च", "फ्लैश")) {
            val turnOff = hasAny(q, "off", "band", "बंद")
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val mgr = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                    val camId = mgr.cameraIdList.firstOrNull { id ->
                        mgr.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                    }
                    if (camId != null) {
                        mgr.setTorchMode(camId, !turnOff)
                        onReply(if (turnOff) "Flashlight band kar di hai." else "Flashlight on kar di hai.")
                        return true
                    }
                }
            } catch (_: Throwable) {}
        }

        if (hasAny(q, "call karo", "call lagao", "phone karo", "कॉल करो") && !q.contains("whatsapp")) {
            val target = raw.replace(Regex("(?i)\\b(jarvis|sim\\s*1|se|ko|call|karo|lagao|phone|कॉल|करो|को)\\b"), " ").trim()
            val found = JarvisCallAssistant.findContactByName(context, target)
            if (found != null) {
                JarvisCallAssistant.placeSim1Call(context, found.second)
                onReply("Offline mode: SIM 1 se ${found.first} ko call laga raha hoon.")
                return true
            }
        }

        if (hasAny(q, "kholo", "open ", "launch ")) {
            val found = JarvisUniversalAgent.findMentionedApp(context, q)
            if (found != null) {
                val li = context.packageManager.getLaunchIntentForPackage(found.first)
                if (li != null) {
                    li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try { context.startActivity(li) } catch (_: Throwable) {}
                    onReply("${found.second} khol raha hoon.")
                    return true
                }
            }
        }
        return false
    }

    private fun hasAny(text: String, vararg keys: String): Boolean = keys.any { text.contains(it) }
}
