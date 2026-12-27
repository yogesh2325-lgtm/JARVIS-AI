package com.yogesh.jarvis.features

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.StatusBarNotification
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

data class ReplyableNotif(
    val sender: String,
    val appPkg: String,
    val appName: String,
    val text: String,
    val timestamp: Long,
    val action: Notification.Action,
    val remoteInput: RemoteInput
)

object JarvisNotificationReplyManager {
    private val recent = CopyOnWriteArrayList<ReplyableNotif>()

    fun captureNotification(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        if (pkg.contains("yogesh.jarvis")) return
        val notif = sbn.notification ?: return
        val actions = notif.actions ?: return

        var replyAction: Notification.Action? = null
        var replyInput: RemoteInput? = null
        for (act in actions) {
            val inputs = act.remoteInputs
            if (inputs != null && inputs.isNotEmpty() && act.actionIntent != null) {
                replyAction = act
                replyInput = inputs[0]
                break
            }
        }
        if (replyAction == null || replyInput == null) return

        val extras = notif.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val body = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (title.isBlank()) return

        val appLabel = when {
            pkg.contains("whatsapp") -> "WhatsApp"
            pkg.contains("instagram") -> "Instagram"
            pkg.contains("telegram") -> "Telegram"
            pkg.contains("snapchat") -> "Snapchat"
            pkg.contains("orca") -> "Messenger"
            else -> "Messages"
        }

        recent.removeAll { it.sender.equals(title, ignoreCase = true) && it.appPkg == pkg }
        recent.add(0, ReplyableNotif(title, pkg, appLabel, body, System.currentTimeMillis(), replyAction, replyInput))
        while (recent.size > 15) {
            recent.removeAt(recent.size - 1)
        }
    }

    fun tryHandleReplyVoice(context: Context, spokenText: String): String? {
        val raw = spokenText.trim()
        val q = raw.lowercase(Locale.getDefault())

        val isReplyIntent = listOf("reply", "रिप्लाई", "jawab do", "जवाब दो").any { q.contains(it) }
        val isLastMsgQuery = (q.contains("last") || q.contains("aakhiri") || q.contains("kiska")) &&
            (q.contains("notification") || q.contains("message") || q.contains("msg") || q.contains("मैसेज"))

        if (isLastMsgQuery) {
            val top = recent.firstOrNull()
                ?: return "Abhi koi recent replyable notification nahi aaya hai."
            return "${top.appName} par ${top.sender} ka message aaya tha: ${top.text}"
        }

        if (!isReplyIntent) return null
        if (recent.isEmpty()) return null

        val now = System.currentTimeMillis()
        val activeList = recent.filter { now - it.timestamp < 30 * 60_000L }
        if (activeList.isEmpty()) return null

        var target = activeList.firstOrNull { entry ->
            val firstWord = entry.sender.lowercase(Locale.getDefault()).split(" ").firstOrNull().orEmpty()
            q.contains(entry.sender.lowercase(Locale.getDefault())) ||
                (firstWord.length >= 3 && q.contains(firstWord))
        } ?: activeList.first()

        var msg = raw
            .replace(Regex("(?i)^(?:hey|ok|hi)?\\s*(?:jarvis|jarvish)?\\s*"), "")
            .replace(Regex("(?i).*?(?:reply\\s*karo|reply\\s*kar\\s*do|reply\\s*bhejo|reply\\s*to\\s*\\S+|रिप्लाई\\s*करो|जवाब\\s*दो)\\s*(?:ki|that|:)?\\s*"), "")
            .trim()

        if (msg.isBlank() || msg.equals(raw, ignoreCase = true)) {
            val afterWord = raw.substringAfter("reply", "").substringAfter("रिप्लाई", "").trim()
                .removePrefix("karo").removePrefix("kar do").removePrefix("bhejo").trim()
            msg = afterWord
        }
        if (msg.isBlank()) return "Kya reply bhejna hai? Jaise bolo: 'Reply karo main abhi busy hoon'."

        return try {
            val fillIntent = Intent()
            val bundle = Bundle()
            bundle.putCharSequence(target.remoteInput.resultKey, msg)
            RemoteInput.addResultsToIntent(arrayOf(target.remoteInput), fillIntent, bundle)
            target.action.actionIntent.send(context, 0, fillIntent)
            "Done! ${target.appName} par ${target.sender} ko bina app khole reply bhej diya: $msg"
        } catch (_: Exception) {
            null
        }
    }
}
