package com.yogesh.jarvis.features

import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.yogesh.jarvis.service.JarvisHandsService
import java.util.Locale

object JarvisWhatsAppLocalActions {
    private val WA_PKGS = setOf("com.whatsapp", "com.whatsapp.w4b")

    private fun hasAny(s: String, vararg keys: String): Boolean = keys.any { s.contains(it) }

    fun tryHandle(context: Context, rawQuery: String, onReply: (String) -> Unit): Boolean {
        val q = rawQuery.lowercase(Locale.ROOT).trim()
        if (q.isEmpty()) return false

        val wantsClearChat = hasAny(
            q,
            "clear chat", "chat clear", "chat saaf", "chat saf",
            "chat delete", "delete chat", "clear this chat", "is chat ko clear",
            "sab message clear", "sab msg clear", "all chat clear",
            "चैट क्लियर", "चैट साफ", "चैट साफ़", "चैट डिलीट", "चैट मिटा"
        )
        if (!wantsClearChat) return false

        onReply("WhatsApp chat clear kar raha hoon Yogesh...")
        Thread {
            val result = performClearChat(context.applicationContext)
            onReply(result)
        }.start()
        return true
    }

    private fun isWhatsAppForeground(): Boolean {
        val svcPkg = try { JarvisHandsService.instance?.getCurrentAppPackage() ?: "" } catch (_: Throwable) { "" }
        if (svcPkg in WA_PKGS) return true
        if (JarvisShizukuHelper.hasPermission()) {
            val dump = JarvisShizukuHelper.exec("dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity' | head -n 3") ?: ""
            if (dump.contains("com.whatsapp")) return true
        }
        return false
    }

    private fun bringWhatsAppToFront(context: Context) {
        if (isWhatsAppForeground()) return
        try {
            val li = context.packageManager.getLaunchIntentForPackage("com.whatsapp")
                ?: context.packageManager.getLaunchIntentForPackage("com.whatsapp.w4b")
            if (li != null) {
                li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(li)
                Thread.sleep(1100)
            }
        } catch (_: Throwable) {}
    }

    private fun performClearChat(context: Context): String {
        val svc = JarvisHandsService.instance
        if (svc == null && !JarvisShizukuHelper.hasPermission()) {
            return "WhatsApp clear chat ke liye JARVIS Hands (Accessibility) ya Shizuku ON hona chahiye."
        }

        bringWhatsAppToFront(context)
        try { Thread.sleep(450) } catch (_: Throwable) {}

        // Step 1: Tap 3-dots "More options" at top-right
        val tappedOverflow = findAndTapNode(
            svc,
            descOrTextKeys = listOf("more options", "अधिक विकल्प", "ज्यादा विकल्प"),
            idKeys = listOf("menuitem_overflow", "overflow")
        ) || run {
            if (JarvisShizukuHelper.hasPermission()) {
                val dm = Resources.getSystem().displayMetrics
                JarvisShizukuHelper.tap((dm.widthPixels * 0.94f).toInt(), (dm.heightPixels * 0.068f).toInt())
                true
            } else {
                false
            }
        }

        if (!tappedOverflow) {
            return "WhatsApp chat screen par 3-dots menu nahi mila — pehle chat khol kar dubara bolo."
        }

        try { Thread.sleep(800) } catch (_: Throwable) {}

        // Step 2: Check if "Clear chat" is directly visible; otherwise tap "More"
        var tappedClearItem = findAndTapNode(
            svc,
            descOrTextKeys = listOf("clear chat", "चैट साफ़ करें", "चैट साफ करें", "चैट मिटाएँ", "चैट मिटाएं")
        )
        if (!tappedClearItem) {
            val tappedMore = findAndTapNode(
                svc,
                exactTexts = listOf("more", "अधिक", "और")
            ) || findAndTapNode(
                svc,
                descOrTextKeys = listOf("more", "अधिक")
            )
            if (!tappedMore && JarvisShizukuHelper.hasPermission()) {
                JarvisShizukuVision.findAndTapTarget(context, "the menu item labeled 'More' or 'अधिक' in the WhatsApp dropdown menu")
            }
            try { Thread.sleep(800) } catch (_: Throwable) {}

            tappedClearItem = findAndTapNode(
                svc,
                descOrTextKeys = listOf("clear chat", "चैट साफ़ करें", "चैट साफ करें", "चैट मिटाएँ", "चैट मिटाएं")
            )
            if (!tappedClearItem && JarvisShizukuHelper.hasPermission()) {
                JarvisShizukuVision.findAndTapTarget(context, "the menu item labeled 'Clear chat' or 'चैट साफ़ करें'")
                tappedClearItem = true
            }
        }

        if (!tappedClearItem) {
            return "Menu mein 'Clear chat' option nahi mila — check karo ki chat screen khuli hui hai."
        }

        try { Thread.sleep(900) } catch (_: Throwable) {}

        // Step 3: Tap final confirmation button ("Clear chat" / "CLEAR" / android:id/button1)
        val confirmed = tapDialogConfirmButton(svc) || run {
            if (JarvisShizukuHelper.hasPermission()) {
                JarvisShizukuVision.findAndTapTarget(
                    context,
                    "the green/bottom-right confirmation button labeled 'Clear chat' or 'CLEAR' inside the popup dialog"
                )
                true
            } else {
                false
            }
        }

        return if (confirmed) "WhatsApp chat clear kar di hai Yogesh!"
        else "Clear chat popup khul gaya hai, bas final Clear button tap kar do."
    }

    private fun tapDialogConfirmButton(svc: JarvisHandsService?): Boolean {
        val root = try { svc?.rootInActiveWindow } catch (_: Throwable) { null } ?: return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var bestNode: AccessibilityNodeInfo? = null
        var bestBottom = -1
        var visited = 0

        while (queue.isNotEmpty() && visited < 220) {
            val n = queue.removeFirst()
            visited++
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
            if (!n.isVisibleToUser) continue

            val id = (n.viewIdResourceName ?: "").lowercase(Locale.ROOT)
            val txt = (n.text?.toString() ?: "").lowercase(Locale.ROOT).trim()
            val cls = (n.className?.toString() ?: "").lowercase(Locale.ROOT)

            if (id.endsWith(":id/button1") || id.endsWith("/positive_button")) {
                return clickNode(n)
            }

            val isConfirmText = txt in setOf("clear chat", "clear", "साफ़ करें", "साफ करें", "मिटाएँ", "मिटाएं")
            if (isConfirmText && (cls.contains("button") || n.isClickable)) {
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.bottom > bestBottom) {
                    bestBottom = r.bottom
                    bestNode = n
                }
            }
        }
        return bestNode?.let { clickNode(it) } ?: false
    }

    private fun findAndTapNode(
        svc: JarvisHandsService?,
        exactTexts: List<String> = emptyList(),
        descOrTextKeys: List<String> = emptyList(),
        idKeys: List<String> = emptyList()
    ): Boolean {
        val root = try { svc?.rootInActiveWindow } catch (_: Throwable) { null } ?: return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0

        while (queue.isNotEmpty() && visited < 260) {
            val n = queue.removeFirst()
            visited++
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
            if (!n.isVisibleToUser) continue

            val t = (n.text?.toString() ?: "").lowercase(Locale.ROOT).trim()
            val d = (n.contentDescription?.toString() ?: "").lowercase(Locale.ROOT).trim()
            val id = (n.viewIdResourceName ?: "").lowercase(Locale.ROOT)

            val matched = (exactTexts.isNotEmpty() && (t in exactTexts || d in exactTexts)) ||
                (descOrTextKeys.isNotEmpty() && descOrTextKeys.any { t.contains(it) || d.contains(it) }) ||
                (idKeys.isNotEmpty() && idKeys.any { id.contains(it) })

            if (matched && clickNode(n)) return true
        }
        return false
    }

    private fun clickNode(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var hops = 0
        while (cur != null && hops < 4) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            cur = cur.parent
            hops++
        }
        val r = Rect()
        node.getBoundsInScreen(r)
        if (!r.isEmpty && JarvisShizukuHelper.hasPermission()) {
            return JarvisShizukuHelper.tap(r.centerX(), r.centerY())
        }
        return false
    }
}
