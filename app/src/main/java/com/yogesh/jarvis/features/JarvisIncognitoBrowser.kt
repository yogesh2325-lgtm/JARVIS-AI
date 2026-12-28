package com.yogesh.jarvis.features

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import com.yogesh.jarvis.service.JarvisHandsService
import java.util.Locale
import kotlin.concurrent.thread

object JarvisIncognitoBrowser {

    fun tryHandle(context: Context, spokenText: String, onReply: (String) -> Unit): Boolean {
        val raw = spokenText.trim()
        val q = raw.lowercase(Locale.ROOT)
        if (!listOf("incognito", "in cognito", "private tab", "private mode", "गुप्त टैब", "इनकॉग्निटो").any { q.contains(it) }) {
            return false
        }

        val svc = JarvisHandsService.instance
        if (svc == null) {
            onReply("JARVIS Accessibility Service (JARVIS Hands) band hai Yogesh! Use ON karo tab Chrome Incognito mein auto-search chalega.")
            return true
        }

        // Extract search query cleanly
        val query = extractSearchQuery(raw)
        onReply(
            if (query.isNotBlank()) "Chrome Incognito mode on karke '$query' search kar raha hoon Yogesh..."
            else "Chrome mein Incognito mode on kar raha hoon Yogesh..."
        )

        thread(start = true) {
            try {
                // Step 1: Launch Chrome
                val launch = context.packageManager.getLaunchIntentForPackage("com.android.chrome")
                if (launch == null) {
                    onReply("Phone mein Google Chrome install nahi mila.")
                    return@thread
                }
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                Thread.sleep(2200)

                // Step 2: Open New Incognito Tab if not already on one
                if (!isAlreadyIncognito(svc)) {
                    val rootMenu = svc.rootInActiveWindow
                    val menuBtn = if (rootMenu != null) findNode(rootMenu) { n ->
                        val id = (n.viewIdResourceName ?: "").lowercase(Locale.ROOT)
                        val d = (n.contentDescription?.toString() ?: "").lowercase(Locale.ROOT)
                        id.contains("menu_button") || d == "more options" || d.contains("more options") || d.contains("अधिक विकल्प")
                    } else null

                    if (menuBtn != null) {
                        clickNodeOrBounds(svc, menuBtn)
                    } else {
                        val dm = svc.resources.displayMetrics
                        tapPoint(svc, dm.widthPixels * 0.94f, dm.heightPixels * 0.075f)
                    }
                    Thread.sleep(1100)

                    val rootPopup = svc.rootInActiveWindow
                    val incogItem = if (rootPopup != null) findNode(rootPopup) { n ->
                        val t = (n.text?.toString() ?: "").lowercase(Locale.ROOT)
                        val d = (n.contentDescription?.toString() ?: "").lowercase(Locale.ROOT)
                        t.contains("new incognito") || d.contains("new incognito") ||
                            t.contains("incognito tab") || t.contains("गुप्त टैब")
                    } else null

                    if (incogItem != null) {
                        clickNodeOrBounds(svc, incogItem)
                        Thread.sleep(1800)
                    }
                }

                if (query.isBlank()) {
                    onReply("Incognito tab khol diya hai Yogesh!")
                    return@thread
                }

                // Step 3: Find & Focus Address / Search Bar
                var editNode = findChromeUrlBar(svc)
                if (editNode == null) {
                    val dm = svc.resources.displayMetrics
                    tapPoint(svc, dm.widthPixels * 0.45f, dm.heightPixels * 0.085f)
                    Thread.sleep(900)
                    editNode = findChromeUrlBar(svc)
                }

                if (editNode != null) {
                    clickNodeOrBounds(svc, editNode)
                    Thread.sleep(700)
                    // Re-fetch active editable node after click (Chrome switches fake box -> url_bar)
                    editNode = findChromeUrlBar(svc) ?: editNode
                }

                if (editNode == null) {
                    onReply("Incognito mode khul gaya hai Yogesh, par Chrome ka search bar screen par nahi mila.")
                    return@thread
                }

                // Step 4: Set search query (ACTION_SET_TEXT with Clipboard Paste fallback)
                editNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query)
                }
                val typed = editNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                if (!typed) {
                    copyToClipboard(context, query)
                    Thread.sleep(300)
                    editNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                }
                Thread.sleep(900)

                // Step 5: Submit Search (IME Enter -> First Suggestion -> Keyboard Go Key)
                var submitted = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    try {
                        submitted = editNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                    } catch (_: Throwable) {}
                }
                Thread.sleep(800)

                // Check if Omnibox suggestion list is still visible and tap first suggestion
                val rootAfter = svc.rootInActiveWindow
                if (rootAfter != null) {
                    val dm = svc.resources.displayMetrics
                    val sugg = findNode(rootAfter) { n ->
                        val id = (n.viewIdResourceName ?: "").lowercase(Locale.ROOT)
                        val t = (n.text?.toString() ?: "").lowercase(Locale.ROOT)
                        val r = Rect()
                        n.getBoundsInScreen(r)
                        val inSuggArea = r.top > (dm.heightPixels * 0.11f) && r.bottom < (dm.heightPixels * 0.55f) && r.width() > 200
                        inSuggArea && (id.contains("line_1") || id.contains("omnibox_suggestion") ||
                            (t.contains(query.lowercase(Locale.ROOT).take(8)) && n.className?.toString() != "android.widget.EditText"))
                    }
                    if (sugg != null) {
                        clickNodeOrBounds(svc, sugg)
                        submitted = true
                    } else if (!submitted) {
                        // Tap keyboard bottom-right Search / Go key
                        tapPoint(svc, dm.widthPixels * 0.91f, dm.heightPixels * 0.93f)
                    }
                }

                onReply("Incognito mode mein '$query' search kar diya hai Yogesh!")
            } catch (e: Throwable) {
                onReply("Incognito search mein dikkat aayi: ${e.message?.take(55)}")
            }
        }
        return true
    }

    private fun extractSearchQuery(raw: String): String {
        val afterKarke = Regex("(?i)(?:karke|kar\\s*ke|and|aur|mein|me|par|pe)\\s+(.+)").find(raw)
        var candidate = if (afterKarke != null) afterKarke.groupValues[1] else raw
        candidate = candidate
            .replace(Regex("(?i)\\b(jarvis|chrome|google|browser|par|pe|mein|me|incognito|in cognito|mode|private|tab|on|kholo|khol|karo|karke|kar ke|search|karna|hai|do|ko|please|pls|गुप्त|टैब|इनकॉग्निटो|सर्च|करो)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim { it in " ,.-?!" }
        return candidate
    }

    private fun isAlreadyIncognito(svc: AccessibilityService): Boolean {
        val root = svc.rootInActiveWindow ?: return false
        return findNode(root) { n ->
            val t = (n.text?.toString() ?: "").lowercase(Locale.ROOT)
            val d = (n.contentDescription?.toString() ?: "").lowercase(Locale.ROOT)
            t.contains("gone incognito") || t.contains("you've gone incognito") ||
                t.contains("you’ve gone incognito") || d.contains("close incognito") ||
                t.contains("गुप्त मोड")
        } != null
    }

    private fun findChromeUrlBar(svc: AccessibilityService): AccessibilityNodeInfo? {
        val root = svc.rootInActiveWindow ?: return null
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && (focused.isEditable || focused.className?.toString() == "android.widget.EditText")) {
            return focused
        }
        return findNode(root) { n ->
            val id = (n.viewIdResourceName ?: "").lowercase(Locale.ROOT)
            val t = (n.text?.toString() ?: "").lowercase(Locale.ROOT)
            id.contains("url_bar") || id.contains("search_box_text") ||
                n.className?.toString() == "android.widget.EditText" || n.isEditable ||
                t.contains("search or type") || t.contains("वेब पता")
        }
    }

    private fun copyToClipboard(context: Context, text: String) {
        Handler(Looper.getMainLooper()).post {
            try {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("jarvis_search", text))
            } catch (_: Throwable) {}
        }
    }

    private fun findNode(root: AccessibilityNodeInfo, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 420) {
            val node = queue.removeFirst()
            visited++
            if (predicate(node)) return node
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun clickNodeOrBounds(svc: AccessibilityService, node: AccessibilityNodeInfo) {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 4) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            cur = cur.parent
            depth++
        }
        val r = Rect()
        node.getBoundsInScreen(r)
        if (!r.isEmpty) tapPoint(svc, r.exactCenterX(), r.exactCenterY())
    }

    private fun tapPoint(svc: AccessibilityService, x: Float, y: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 80)
        svc.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }
}
