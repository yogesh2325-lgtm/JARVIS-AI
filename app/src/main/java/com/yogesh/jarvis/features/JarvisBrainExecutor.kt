package com.yogesh.jarvis.features

import android.content.Context
import android.content.Intent
import com.yogesh.jarvis.service.JarvisHandsService
import org.json.JSONArray
import java.util.Locale

object JarvisBrainExecutor {

    private fun loadSavedMemoryNotes(context: Context): List<String> {
        return try {
            val raw = context.getSharedPreferences("jarvis_memory_vault", Context.MODE_PRIVATE)
                .getString("saved_notes_json", "[]") ?: "[]"
            val arr = JSONArray(raw)
            val list = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val item = arr.optString(i, "").trim()
                if (item.isNotEmpty()) list.add(item)
            }
            list
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun handleWithBrain(
        context: Context,
        spokenText: String,
        onReply: (String) -> Unit,
        onOfflineFallback: () -> Boolean
    ) {
        val appCtx = context.applicationContext
        Thread {
            try {
                val curPkg = try { JarvisHandsService.instance?.getCurrentAppPackage() ?: "" } catch (_: Throwable) { "" }
                val notes = loadSavedMemoryNotes(appCtx)

                val (decision, apiRes) = JarvisOnDeviceVisionBrain.routeUserCommand(
                    appCtx,
                    spokenText,
                    curPkg,
                    notes
                )

                if (decision == null) {
                    val handledOffline = try { onOfflineFallback() } catch (_: Throwable) { false }
                    if (!handledOffline) {
                        onReply(apiRes.errorMessage)
                    }
                    return@Thread
                }

                val mode = decision.optString("mode", "CHAT").uppercase(Locale.ROOT).trim()
                val reply = decision.optString("reply", "").trim()
                val appName = decision.optString("app_name", "").trim()
                val goal = decision.optString("goal", "").trim()
                val contact = decision.optString("contact", "").trim()

                when (mode) {
                    "CAMERA" -> {
                        if (!JarvisCameraHelper.tryHandleOffline(appCtx, spokenText, onReply)) {
                            JarvisCameraHelper.openCameraApp(appCtx, false)
                            onReply(reply.ifBlank { "Camera khol diya hai Yogesh." })
                        }
                    }

                    "CALL" -> {
                        val target = contact.ifBlank {
                            spokenText.replace(
                                Regex("""(?i)\b(jarvis|sim\s*1|se|ko|call|karo|lagao|phone)\b"""),
                                " "
                            ).trim()
                        }
                        val found = JarvisCallAssistant.findContactByName(appCtx, target)
                        if (found != null) {
                            val ok = JarvisCallAssistant.placeSim1Call(appCtx, found.second)
                            onReply(
                                if (ok) reply.ifBlank { "SIM 1 se ${found.first} ko call laga raha hoon." }
                                else "Phone call permission allow karo taaki direct call lag sake."
                            )
                        } else {
                            onReply("'$target' naam ka contact phone mein nahi mila Yogesh.")
                        }
                    }

                    "OPEN_APP" -> {
                        val lookup = appName.ifBlank { spokenText }.lowercase(Locale.ROOT)
                        val found = JarvisUniversalAgent.findMentionedApp(appCtx, lookup)
                        if (found != null) {
                            val li = appCtx.packageManager.getLaunchIntentForPackage(found.first)
                            if (li != null) {
                                li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                try { appCtx.startActivity(li) } catch (_: Throwable) {}
                                onReply(reply.ifBlank { "${found.second} khol raha hoon Yogesh." })
                                return@Thread
                            }
                        }
                        if (!onOfflineFallback()) {
                            onReply("Ye app phone mein nahi mila Yogesh.")
                        }
                    }

                    "AGENT" -> {
                        if (reply.isNotBlank()) onReply(reply)
                        val finalGoal = goal.ifBlank { spokenText }
                        JarvisUniversalAgent.runGoalBlocking(appCtx, appName, finalGoal, onReply)
                    }

                    else -> {
                        onReply(reply.ifBlank { "Samajh gaya Yogesh, ek baar thoda aur clear bolo." })
                    }
                }
            } catch (e: Throwable) {
                val handledOffline = try { onOfflineFallback() } catch (_: Throwable) { false }
                if (!handledOffline) {
                    onReply("On-device AI chalane mein dikkat aayi (${e.javaClass.simpleName}).")
                }
            }
        }.start()
    }
}
